package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetMailPort
import com.plasurf.adminapi.auth.domain.PasswordResetLinkRules
import com.plasurf.adminapi.shared.mail.MailDeliveryStatus
import com.plasurf.adminapi.shared.persistence.TransactionPort
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.shared.token.OneTimeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import kotlin.time.toKotlinDuration

/**
 * 재설정 링크 발급과 메일 발송을 요청의 응답과 따로 한다. 근거: plasurf-docs design/authentication.md "관리자 비밀번호 재설정"
 *
 * - `ACTIVE` 계정이 없으면 조용히 끝낸다. 결과는 요청한 사람에게 알리지 않고 로그에 계정 ID와 상태만 남긴다.
 * - 링크를 커밋한 뒤 보낸다. 보내지 못하면 링크는 쓰이지 않은 채 만료되고, 관리자가 다시 요청한다. 자동으로 다시 보내지 않는다.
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

    // 요청이 몰려도 발급이 DB 연결 풀(기본 5)을 다 차지하지 않게 한다.
    private val issueSlots = Semaphore(MAX_CONCURRENT_ISSUES)

    /** 발급과 발송을 시작만 하고 바로 돌아온다. */
    fun enqueue(email: String) {
        scope.launch {
            try {
                deliver(email)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 예외 메시지에 이메일이 들어 있을 수 있어 종류만 남긴다.
                log.error("비밀번호 재설정 링크를 보내지 못했다: cause={}", e.javaClass.name)
            }
        }
    }

    private suspend fun deliver(email: String) {
        val token = OneTimeToken.generate()
        val target =
            issueSlots.withPermit {
                transactions.inTransaction {
                    links.lockActiveAccount(email)?.also {
                        val now = clock.nowInMicros()
                        links.issue(it.adminId, token.hash, issuedAt = now, expiresAt = now.plus(PasswordResetLinkRules.VALIDITY))
                    }
                }
            } ?: return
        val status = mail.send(target.email, token.value)
        if (status != MailDeliveryStatus.ACCEPTED) {
            log.warn("비밀번호 재설정 메일의 접수를 확인하지 못했다: account={}, status={}", target.adminId, status)
        }
    }

    override fun close() {
        val finished =
            runBlocking {
                withTimeoutOrNull(SHUTDOWN_WAIT.toKotlinDuration()) {
                    scope.coroutineContext.job.children
                        .toList()
                        .joinAll()
                }
            }
        if (finished == null) log.warn("끝나지 않은 비밀번호 재설정 메일 발송을 두고 종료한다")
        scope.cancel()
    }

    private companion object {
        const val MAX_CONCURRENT_ISSUES = 2

        /** 메일 접수 대기(기본 5초)보다 조금 길게 둔다. */
        val SHUTDOWN_WAIT: Duration = Duration.ofSeconds(6)
        val log = LoggerFactory.getLogger(AdminPasswordResetMailer::class.java)
    }
}
