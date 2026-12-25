package com.plasurf.adminapi.auth.adapter.outbound.persistence

import com.plasurf.adminapi.auth.application.port.outbound.LoginThrottlePort
import com.plasurf.adminapi.auth.domain.LoginThrottleKeys
import com.plasurf.adminapi.auth.domain.LoginThrottleRule
import com.plasurf.adminapi.auth.domain.LoginThrottleRules
import com.plasurf.adminapi.auth.domain.LoginThrottleScope
import com.plasurf.adminapi.shared.time.toUtcOffset
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.BasicBinaryColumnType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.springframework.stereotype.Component
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant

/**
 * `login_throttles`의 `ADMIN` 행. 근거: plasurf-docs design/authentication.md "로그인 실패 제한", design/data-model.md `login_throttles`
 *
 * 실패 누적은 plasurf-api `LoginThrottleRepository`와 같은 `INSERT ... ON CONFLICT DO UPDATE` 한 문장이다. 행을 읽고 계산해 쓰면
 * 동시 실패가 서로를 덮는다. 관리자 백엔드는 `ADMIN` 행만 쓴다 (plasurf-docs infrastructure/postgresql.md "접근과 권한").
 */
@Component
class LoginThrottlePersistenceAdapter(
    private val rules: LoginThrottleRules,
) : LoginThrottlePort {
    /** 대상별 실패 누적 문장. 기준 수치는 설정에서 온 정수라 문장에 넣고, 요청마다 바뀌는 값만 바인딩한다. */
    private val recordFailureSql = LoginThrottleScope.entries.associateWith { recordFailureSql(rules.of(it)) }

    // 트랜잭션 advisory lock. 늘 ACCOUNT → SOURCE 순서로 잡아 교착을 막는다.
    override suspend fun lock(keys: LoginThrottleKeys) {
        LoginThrottleScope.entries.forEach { scope ->
            TransactionManager
                .current()
                .exec(
                    "SELECT 1 FROM pg_advisory_xact_lock(?)",
                    listOf(LongColumnType() to lockKey(scope, keys.of(scope))),
                    StatementType.SELECT,
                ) {
                    it.get(0)
                }?.collect()
        }
    }

    override suspend fun latestBlockEnd(
        keys: LoginThrottleKeys,
        now: Instant,
    ): Instant? =
        LoginThrottlesTable
            .select(LoginThrottlesTable.blockedUntil)
            .where {
                (LoginThrottlesTable.realm eq REALM) and
                    (LoginThrottlesTable.blockedUntil greater now.toUtcOffset()) and
                    (
                        (
                            (LoginThrottlesTable.scopeType eq LoginThrottleScope.ACCOUNT.name) and
                                (LoginThrottlesTable.scopeKey eq keys.account)
                        ) or
                            (
                                (LoginThrottlesTable.scopeType eq LoginThrottleScope.SOURCE.name) and
                                    (LoginThrottlesTable.scopeKey eq keys.source)
                            )
                    )
            }.toList()
            .mapNotNull { it[LoginThrottlesTable.blockedUntil]?.toInstant() }
            .maxOrNull()

    // 순서는 ACCOUNT → SOURCE. 여러 요청이 같은 두 행을 다른 순서로 잠그면 교착된다.
    override suspend fun recordFailure(
        keys: LoginThrottleKeys,
        now: Instant,
    ) {
        val at = now.toUtcOffset()
        LoginThrottleScope.entries.forEach { scope ->
            TransactionManager.current().exec(
                recordFailureSql.getValue(scope),
                listOf(
                    TextColumnType() to scope.name,
                    BasicBinaryColumnType() to keys.of(scope),
                    JavaOffsetDateTimeColumnType() to at,
                    JavaOffsetDateTimeColumnType() to at,
                    JavaOffsetDateTimeColumnType() to now.plus(LoginThrottleRules.RETENTION).toUtcOffset(),
                ),
                StatementType.INSERT,
            )
        }
    }

    override suspend fun clearAccount(keys: LoginThrottleKeys) {
        LoginThrottlesTable.deleteWhere {
            (LoginThrottlesTable.realm eq REALM) and
                (LoginThrottlesTable.scopeType eq LoginThrottleScope.ACCOUNT.name) and
                (LoginThrottlesTable.scopeKey eq keys.account)
        }
    }

    private companion object {
        /** `login_throttles.realm`. 관리자 백엔드는 이 값의 행만 쓴다. */
        const val REALM = "ADMIN"

        /**
         * plasurf-api `LoginThrottleRepository.RECORD_FAILURE`와 같은 규칙이다. 갱신식은 모두 갱신 전 행(t)을 보고,
         * 이번 시도 시각은 `EXCLUDED.last_failed_at`, 그 시각 + 보관 기간은 `EXCLUDED.expires_at`으로 읽는다.
         * - 만료된 행(`expires_at <= 지금`)은 정리된 것과 같게 보고 처음부터 센다(만료 행 정리 작업이 아직 없다).
         * - 구간 `[시작, 시작 + window)`가 지나면 이번 실패로 구간과 횟수를 새로 시작한다.
         * - 차단되면 횟수를 0으로 돌리고 단계를 하나 올린다. 대기는 첫 대기 × 2^단계, 최대 대기까지(지수는 20에서 멈춰 넘침을 막는다).
         * - 차단 시작과 `last_failed_at`, `expires_at`은 뒤로 가지 않는다. 동시 요청이 잡은 시각과 다른 순서로 반영될 수 있어서다.
         * - 차단 중인 시도는 집계하지 않는다(WHERE).
         */
        fun recordFailureSql(rule: LoginThrottleRule): String {
            val now = "EXCLUDED.last_failed_at"
            val expired = "t.expires_at <= $now"
            val restarts = "($expired OR t.window_started_at + make_interval(secs => ${rule.window.seconds}) <= $now)"
            val count = "(CASE WHEN $restarts THEN 1 ELSE t.failure_count + 1 END)"
            val blocks = "($count >= ${rule.threshold})"
            val penalty = "(CASE WHEN $expired THEN 0 ELSE t.penalty_level END)"
            val blockEnd =
                "(GREATEST(t.last_failed_at, $now) + make_interval(secs => " +
                    "LEAST(${rule.firstWait.seconds} * power(2, LEAST($penalty, 20)), ${rule.maxWait.seconds})))"
            val blockedUntil = "(CASE WHEN $blocks THEN $blockEnd WHEN $expired THEN NULL ELSE t.blocked_until END)"
            return """
                INSERT INTO login_throttles AS t (realm, scope_type, scope_key, window_started_at, failure_count, penalty_level,
                        blocked_until, last_failed_at, expires_at)
                VALUES ('$REALM', ?, ?, ?, 1, 0, NULL, ?, ?)
                ON CONFLICT (realm, scope_type, scope_key) DO UPDATE SET
                    window_started_at = CASE WHEN $restarts THEN $now ELSE t.window_started_at END,
                    failure_count = CASE WHEN $blocks THEN 0 ELSE $count END,
                    penalty_level = CASE WHEN $blocks THEN $penalty + 1 ELSE $penalty END,
                    blocked_until = $blockedUntil,
                    last_failed_at = GREATEST(t.last_failed_at, $now),
                    expires_at = GREATEST(t.expires_at, EXCLUDED.expires_at, $blockedUntil)
                WHERE t.blocked_until IS NULL OR t.blocked_until <= $now
                """.trimIndent()
        }

        /** 잠금 키: 용도·대상 이름과 집계 키의 SHA-256 앞 8바이트. 겹쳐도 다른 키 둘이 서로 기다릴 뿐 결과는 틀리지 않는다. */
        fun lockKey(
            scope: LoginThrottleScope,
            scopeKey: ByteArray,
        ): Long {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update("login_throttles:$REALM:${scope.name}:".toByteArray(Charsets.UTF_8))
            return ByteBuffer.wrap(digest.digest(scopeKey)).long
        }
    }
}
