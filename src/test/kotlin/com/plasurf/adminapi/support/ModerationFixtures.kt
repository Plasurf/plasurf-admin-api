package com.plasurf.adminapi.support

import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.DoubleColumnType
import org.jetbrains.exposed.v1.core.IColumnType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.java.UUIDColumnType
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.javatime.JavaOffsetDateTimeColumnType
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.math.BigDecimal
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/**
 * DB 테스트용 회원 콘텐츠·신고·노출 조치. 회원 테이블과 신고는 회원 백엔드가 쓰는 자료라 이 저장소에 쓰기 코드가 없어 테스트가 직접
 * 넣는다. plasurf-infra V1~V8의 필수 열과 제약을 맞춘다.
 *
 * 테스트끼리 DB를 함께 쓰므로 ID·사용자명은 늘 새로 만든다. 장소 휴업 수처럼 DB 전체를 세는 값은 테스트가 전후 차이로 확인한다.
 */
class ModerationFixtures {
    private val database = PostgresTestDatabase.owner

    /** 활성 계정과 기본 프로필. */
    suspend fun createMember(
        nickname: String? = "닉네임",
        accountId: UUID = UUID.randomUUID(),
    ): Member {
        val profileId = UUID.randomUUID()
        val username = "u${profileId.toString().replace("-", "").take(20)}"
        execute {
            exec(
                "INSERT INTO accounts (id, status, created_at, updated_at) VALUES (?, 'ACTIVE', ?, ?) ON CONFLICT (id) DO NOTHING",
                listOf(uuid(accountId), time(BASE_TIME), time(BASE_TIME)),
            )
            // 계정의 첫 프로필만 기본 프로필이다(uq_profiles_active_default).
            exec(
                "INSERT INTO profiles (id, account_id, status, is_default, username, nickname, visibility, created_at, updated_at) " +
                    "VALUES (?, ?, 'ACTIVE', NOT EXISTS (SELECT 1 FROM profiles WHERE account_id = ? AND is_default), ?, ?, 'PUBLIC', ?, ?)",
                listOf(uuid(profileId), uuid(accountId), uuid(accountId), text(username), nullableText(nickname)) +
                    listOf(time(BASE_TIME), time(BASE_TIME)),
            )
        }
        return Member(accountId, profileId, username)
    }

    /** 같은 계정의 다른 프로필. */
    suspend fun addProfile(member: Member): Member = createMember(accountId = member.accountId)

    /** 프로필 삭제 상태(사용자명·닉네임 비움). 근거: plasurf-docs design/data-lifecycle.md "프로필 삭제" */
    suspend fun deleteProfile(profileId: UUID) {
        execute {
            exec(
                DELETE_PROFILE,
                listOf(time(BASE_TIME), uuid(profileId)),
                StatementType.UPDATE,
            )
        }
    }

    suspend fun createPlace(
        name: String = "장소",
        businessStatus: String = "OPERATING",
    ): UUID {
        val id = UUID.randomUUID()
        execute {
            exec(
                "INSERT INTO places (id, name, business_status, latitude, longitude, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                listOf(uuid(id), text(name), text(businessStatus), DoubleColumnType() to 37.5, DoubleColumnType() to 127.0) +
                    listOf(time(BASE_TIME), time(BASE_TIME)),
            )
        }
        return id
    }

    suspend fun setBusinessStatus(
        placeId: UUID,
        businessStatus: String,
    ) {
        execute {
            exec("UPDATE places SET business_status = ? WHERE id = ?", listOf(text(businessStatus), uuid(placeId)), StatementType.UPDATE)
        }
    }

    suspend fun createPost(
        author: Member,
        placeId: UUID,
    ): UUID {
        val id = UUID.randomUUID()
        execute {
            exec(
                "INSERT INTO posts (id, author_profile_id, place_id, body, created_at, updated_at) VALUES (?, ?, ?, '본문', ?, ?)",
                listOf(uuid(id), uuid(author.profileId), uuid(placeId), time(BASE_TIME), time(BASE_TIME)),
            )
        }
        return id
    }

    suspend fun deletePost(postId: UUID) {
        execute { exec("DELETE FROM posts WHERE id = ?", listOf(uuid(postId)), StatementType.DELETE) }
    }

    /** 대표 리뷰. 돌려주는 값은 신고 대상 ID인 `profile_places.review_id`다. */
    suspend fun createReview(
        author: Member,
        placeId: UUID,
        rating: BigDecimal?,
    ): UUID {
        val reviewId = UUID.randomUUID()
        execute {
            exec(
                "INSERT INTO profile_places (id, profile_id, place_id, status, review_id, review_version, rating, review, " +
                    "review_created_at, review_updated_at, created_at, updated_at) " +
                    "VALUES (?, ?, ?, 'VISITED', ?, 1, ?::numeric, '리뷰', ?, ?, ?, ?)",
                listOf(
                    uuid(UUID.randomUUID()),
                    uuid(author.profileId),
                    uuid(placeId),
                    uuid(reviewId),
                    nullableText(rating?.toPlainString()),
                ) +
                    List(4) { time(BASE_TIME) },
            )
        }
        return reviewId
    }

    /** 대표 리뷰 삭제: 리뷰 열을 비운다(장소 기록 행은 남는다). */
    suspend fun deleteReview(reviewId: UUID) {
        execute {
            exec(
                DELETE_REVIEW,
                listOf(uuid(reviewId)),
                StatementType.UPDATE,
            )
        }
    }

    /**
     * 신고 한 건. 같은 대상·버전의 스냅샷이 있으면 함께 쓴다.
     *
     * @param targetType DB 값(`PROFILE`, `POST`, `REPRESENTATIVE_REVIEW`)
     * @param retainUntil 기본 보관 기한. 생략하면 접수 후 90일
     */
    suspend fun report(
        targetType: String,
        targetId: UUID,
        owner: Member,
        reporter: Member,
        createdAt: Instant,
        version: Long = 1,
        reason: String = "SPAM",
        description: String? = null,
        retainUntil: Instant = createdAt.plus(90, ChronoUnit.DAYS),
        snapshotPayload: String = "{}",
    ): StoredReport {
        val reportId = UUID.randomUUID()
        val snapshotId =
            suspendTransaction(db = database) {
                val tx = TransactionManager.current()
                tx.exec(
                    "INSERT INTO report_snapshots (id, target_type, target_id, target_version, payload, created_at) " +
                        "VALUES (?, ?, ?, ?, ?::jsonb, ?) ON CONFLICT (target_type, target_id, target_version) DO NOTHING",
                    listOf(
                        uuid(UUID.randomUUID()),
                        text(targetType),
                        uuid(targetId),
                        LongColumnType() to version,
                        text(snapshotPayload),
                        time(createdAt),
                    ),
                    StatementType.INSERT,
                )
                tx
                    .exec(
                        "SELECT id FROM report_snapshots WHERE target_type = ? AND target_id = ? AND target_version = ?",
                        listOf(text(targetType), uuid(targetId), LongColumnType() to version),
                        StatementType.SELECT,
                    ) { it.get(0, UUID::class.java) }
                    ?.single()!!
            }
        execute {
            exec(
                "INSERT INTO reports (id, snapshot_id, owner_profile_id_at_report, owner_account_id_at_report, reporter_profile_id, " +
                    "reason_code, description, created_at, retain_until) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(
                    uuid(reportId),
                    uuid(snapshotId),
                    uuid(owner.profileId),
                    uuid(owner.accountId),
                    uuid(reporter.profileId),
                    text(reason),
                    nullableText(description),
                    time(createdAt),
                    time(retainUntil),
                ),
            )
        }
        return StoredReport(reportId, snapshotId, createdAt.truncatedTo(ChronoUnit.MICROS))
    }

    /**
     * 노출 제한 또는 해제 한 건과 근거 신고 연결.
     *
     * @param actionType DB 값(`RESTRICT_VISIBILITY`, `RELEASE_VISIBILITY`)
     */
    suspend fun action(
        targetType: String,
        targetId: UUID,
        subject: Member,
        actorAdminId: UUID,
        createdAt: Instant,
        actionType: String = "RESTRICT_VISIBILITY",
        reason: String = "판단 근거",
        reportIds: List<UUID> = emptyList(),
        reversesActionId: UUID? = null,
        endedAt: Instant? = null,
        retainUntil: Instant? = null,
    ): UUID {
        val id = UUID.randomUUID()
        execute {
            exec(
                "INSERT INTO moderation_actions (id, target_type, target_id, subject_profile_id, action_type, reason_text, " +
                    "actor_admin_id, " +
                    "reverses_action_id, created_at, ended_at, retain_until) VALUES (?, ?, ?, ?, ?, ?, ?, ?::uuid, ?, ?::timestamptz, " +
                    "?::timestamptz)",
                listOf(
                    uuid(id),
                    text(targetType),
                    uuid(targetId),
                    uuid(subject.profileId),
                    text(actionType),
                    text(reason),
                    uuid(actorAdminId),
                    nullableText(reversesActionId?.toString()),
                    time(createdAt),
                    nullableText(endedAt?.toString()),
                    nullableText(retainUntil?.toString()),
                ),
            )
            reportIds.forEach { reportId ->
                exec("INSERT INTO moderation_action_reports (action_id, report_id) VALUES (?, ?)", listOf(uuid(id), uuid(reportId)))
            }
        }
        return id
    }

    /** 제한 종료: 해제나 대상 영구 삭제로 `ended_at`과 종료 후 90일 보관 기한을 기록한다. */
    suspend fun endRestriction(
        actionId: UUID,
        endedAt: Instant,
        retainUntil: Instant = endedAt.plus(90, ChronoUnit.DAYS),
    ) {
        execute {
            exec(
                "UPDATE moderation_actions SET ended_at = ?, retain_until = ? WHERE id = ?",
                listOf(time(endedAt), time(retainUntil), uuid(actionId)),
                StatementType.UPDATE,
            )
        }
    }

    /**
     * 회원 API의 삭제 트랜잭션. 삭제와 `end_deleted_target_restriction` 호출을 함께 커밋한다. 관리자 요청과의 경합을 만들 때 쓴다.
     * 근거: plasurf-docs design/data-model.md `moderation_actions`, plasurf-api `ProfileDeletionService`(잠금 순서)
     */
    suspend fun <T> memberTransaction(block: suspend MemberDeletion.() -> T): T =
        suspendTransaction(db = database) { MemberDeletion().block() }

    class MemberDeletion internal constructor() {
        private val executor = Executor()

        suspend fun lockProfile(profileId: UUID) = select("SELECT id FROM profiles WHERE id = ? FOR UPDATE", uuid(profileId))

        suspend fun deletePost(postId: UUID) {
            executor.exec("DELETE FROM posts WHERE id = ?", listOf(uuid(postId)), StatementType.DELETE)
            endRestriction("POST", postId)
        }

        suspend fun deleteReview(reviewId: UUID) {
            executor.exec(DELETE_REVIEW, listOf(uuid(reviewId)), StatementType.UPDATE)
            endRestriction("REPRESENTATIVE_REVIEW", reviewId)
        }

        suspend fun deleteProfile(profileId: UUID) {
            executor.exec(DELETE_PROFILE, listOf(time(BASE_TIME), uuid(profileId)), StatementType.UPDATE)
            endRestriction("PROFILE", profileId)
        }

        private suspend fun endRestriction(
            targetType: String,
            targetId: UUID,
        ) = select("SELECT end_deleted_target_restriction(?, ?)", text(targetType), uuid(targetId))

        private suspend fun select(
            sql: String,
            vararg args: Pair<IColumnType<*>, Any?>,
        ) {
            TransactionManager.current().exec(sql, args.toList(), StatementType.SELECT) { it.get(0) }?.toList()
        }
    }

    private suspend fun execute(block: suspend Executor.() -> Unit) {
        suspendTransaction(db = database) { Executor().block() }
    }

    /** 현재 트랜잭션에서 쓰기 문장을 실행한다. */
    private class Executor {
        suspend fun exec(
            sql: String,
            args: List<Pair<IColumnType<*>, Any?>>,
            type: StatementType = StatementType.INSERT,
        ) {
            TransactionManager.current().exec(sql, args, type)
        }
    }

    data class Member(
        val accountId: UUID,
        val profileId: UUID,
        val username: String,
    )

    data class StoredReport(
        val id: UUID,
        val snapshotId: UUID,
        val createdAt: Instant,
    )

    private companion object {
        val BASE_TIME: Instant = Instant.parse("2026-01-01T00:00:00Z")

        const val DELETE_PROFILE =
            "UPDATE profiles SET status = 'DELETED', is_default = false, username = NULL, nickname = NULL, bio = NULL, " +
                "visibility = NULL, deleted_at = ? WHERE id = ?"
        const val DELETE_REVIEW =
            "UPDATE profile_places SET review_id = NULL, review_version = NULL, rating = NULL, review = NULL, " +
                "review_created_at = NULL, review_updated_at = NULL WHERE review_id = ?"

        fun Instant.utc() = atOffset(ZoneOffset.UTC)

        fun uuid(id: UUID): Pair<IColumnType<*>, Any?> = UUIDColumnType() to id

        fun text(value: String): Pair<IColumnType<*>, Any?> = TextColumnType() to value

        fun nullableText(value: String?): Pair<IColumnType<*>, Any?> = TextColumnType() to value

        fun time(at: Instant): Pair<IColumnType<*>, Any?> = JavaOffsetDateTimeColumnType() to at.utc()
    }
}
