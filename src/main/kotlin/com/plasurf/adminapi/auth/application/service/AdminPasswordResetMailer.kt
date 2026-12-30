package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetMailPort
import com.plasurf.adminapi.auth.domain.PasswordResetLinkRules
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.shared.token.OneTimeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.slf4j.MDCContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.toKotlinDuration

/**
 * 재설정 링크 발급과 메일 발송을 백그라운드에서 한다. 응답은 이 작업을 기다리지 않는다. 근거: plasurf-docs design/authentication.md "관리자 비밀번호 재설정"
 *
 * - `ACTIVE` 계정이 없으면 조용히 끝낸다. 결과는 요청한 사람에게 알리지 않고 로그에 계정 ID와 상태만 남긴다.
 * - 링크를 커밋한 뒤 보낸다. 보내지 못하면 링크는 쓰이지 않은 채 만료되고, 관리자가 다시 요청한다. 자동으로 다시 보내지 않는다.
 * - 작업자와 대기열 크기를 고정한다. 대기열이 차면 계정을 조회하기 전에 버리므로 계정 존재와 관계없이 같은 결과다.
 * - 같은 이메일은 늘 같은 작업자가 받은 순서대로 처리해, 이미 폐기한 링크의 메일을 새 링크의 메일보다 늦게 보내지 않는다.
 *   이 순서는 인스턴스 하나 안에서만 지켜진다. 요청이 거의 동시에 다른 인스턴스로 가면 폐기된 링크의 메일이 나중에 도착할 수 있다.
 *   그 링크는 `404`일 뿐이고, 맞추려면 발송하는 동안 DB 잠금을 쥐어야 해서 두지 않았다.
 * - 앱이 끝날 때 하던 발송을 잠깐 기다린다. Spring은 이 빈을 이 빈이 쓰는 DB·메일 빈보다 먼저 닫는다.
 * - 저장된 대기열이 아니라서 인스턴스가 갑자기 끊기면 그 메일은 나가지 않는다.
 */
@Service
class AdminPasswordResetMailer(
    private val links: PasswordResetLinkPort,
    private val mail: PasswordResetMailPort,
    private val transactions: TransactionPort,
    private val clock: Clock,
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // 작업자마다 대기열을 하나씩 둔다. 작업자 수가 곧 동시에 쓰는 DB 연결과 메일 연결의 상한이다(연결 풀 기본 5).
    private val queues = List(WORKERS) { Channel<QueuedReset>(QUEUE_CAPACITY) }
    private val workers = queues.map { queue -> scope.launch { for (reset in queue) process(reset) } }

    /** 대기열이 차서 버렸고 아직 로그에 남기지 않은 요청 수. */
    private val dropped = AtomicLong()

    /**
     * 대기열에 넣기만 하고 바로 돌아온다. 대기열이 찼으면 버리고 관리자가 다시 요청할 수 있다.
     * 버렸을 때만 응답 전에 로그를 쓰면 응답 시간이 달라지므로, 여기서는 세기만 하고 로그는 작업자가 남긴다.
     */
    fun enqueue(email: String) {
        val accepted = queues[Math.floorMod(email.hashCode(), WORKERS)].trySend(QueuedReset(email, MDCContext())).isSuccess
        if (!accepted) dropped.incrementAndGet()
    }

    private suspend fun process(reset: QueuedReset) {
        withContext(reset.logContext) { deliverSafely(reset.email) }
        // 버린 요청은 여러 요청의 합계라 요청 ID를 붙이지 않는다.
        logDropped()
    }

    private suspend fun deliverSafely(email: String) {
        try {
            deliver(email)
        } catch (e: Throwable) {
            // 작업자가 멈추면 그 대기열의 메일이 모두 나가지 않는다. 앱이 끝나 취소된 때만 멈추고, 메일 한 통의 실패는 무엇이든 넘긴다.
            currentCoroutineContext().ensureActive()
            // 예외 메시지에 이메일이 들어 있을 수 있어 종류만 남긴다.
            log.error("비밀번호 재설정 링크를 보내지 못했다: cause={}", e.javaClass.name)
        }
    }

    private fun logDropped() {
        val count = dropped.getAndSet(0)
        if (count > 0) log.warn("비밀번호 재설정 메일 대기열이 차서 버린 요청: count={}", count)
    }

    private suspend fun deliver(email: String) {
        val token = OneTimeToken.generate()
        val target =
            transactions.inTransaction {
                links.lockActiveAccount(email)?.also {
                    val now = clock.nowInMicros()
                    links.issue(it.adminId, token.hash, issuedAt = now, expiresAt = now.plus(PasswordResetLinkRules.VALIDITY))
                }
            } ?: return
        val status = mail.send(target.email, token.value)
        if (status != MailDeliveryStatus.ACCEPTED) {
            log.warn("비밀번호 재설정 메일의 접수를 확인하지 못했다: account={}, status={}", target.adminId, status)
        }
    }

    override fun close() {
        queues.forEach { it.close() }
        val finished = runBlocking { withTimeoutOrNull(SHUTDOWN_WAIT.toKotlinDuration()) { workers.joinAll() } }
        if (finished == null) log.warn("끝나지 않은 비밀번호 재설정 메일 발송을 두고 종료한다")
        logDropped()
        scope.cancel()
    }

    /** [logContext]는 요청의 로그 값(요청 ID)이다. 응답한 뒤에 남기는 로그도 어느 요청의 것인지 알 수 있게 함께 넘긴다. */
    private class QueuedReset(
        val email: String,
        val logContext: MDCContext,
    )

    private companion object {
        const val WORKERS = 2

        /** 작업자마다 기다릴 수 있는 요청 수. */
        const val QUEUE_CAPACITY = 50

        /** 메일 접수 대기(기본 5초)보다 조금 길게 둔다. */
        val SHUTDOWN_WAIT: Duration = Duration.ofSeconds(6)
        val log = LoggerFactory.getLogger(AdminPasswordResetMailer::class.java)
    }
}
