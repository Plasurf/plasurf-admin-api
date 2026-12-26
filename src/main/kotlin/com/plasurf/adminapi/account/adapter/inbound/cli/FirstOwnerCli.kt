package com.plasurf.adminapi.account.adapter.inbound.cli

import com.plasurf.adminapi.account.adapter.inbound.web.AdminEmailInput
import com.plasurf.adminapi.account.application.port.inbound.FirstOwnerOutcome
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerCommand
import com.plasurf.adminapi.account.application.port.inbound.IssueFirstOwnerUseCase
import com.plasurf.adminapi.shared.error.ValidationFailedException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component

/**
 * 최초 OWNER 발급 명령. 결과를 로그와 종료 코드로 알린다. 이메일은 로그에 남기지 않고 계정 ID로만 가리킨다.
 * 근거: plasurf-docs infrastructure/initial-setup.md
 */
@Component
class FirstOwnerCli(
    private val issueFirstOwner: IssueFirstOwnerUseCase,
    private val emails: AdminEmailInput,
    @Value("\${plasurf.first-owner.email}") private val approvedEmail: String,
) {
    /** @return 종료 코드. 수신자가 쓸 링크가 있거나 이미 활성화했으면 0, 운영자가 확인할 일이 남았으면 1 */
    suspend fun run(reissue: Boolean): Int {
        val email =
            try {
                emails.normalize(approvedEmail)
            } catch (_: ValidationFailedException) {
                log.error("최초 OWNER 발급 중단: 승인된 이메일(ADMIN_FIRST_OWNER_EMAIL)이 비었거나 이메일 형식이 아니다")
                return FAILURE
            }
        val result = issueFirstOwner.issue(IssueFirstOwnerCommand(email, reissue))
        val (exitCode, message) = reportOf(result.outcome)
        val line = "최초 OWNER 발급: {} (결과={}, 관리자 계정={})"
        if (exitCode == SUCCESS) {
            log.info(line, message, result.outcome, result.adminId)
        } else {
            log.error(line, message, result.outcome, result.adminId)
        }
        return exitCode
    }

    private fun reportOf(outcome: FirstOwnerOutcome): Pair<Int, String> =
        when (outcome) {
            FirstOwnerOutcome.INVITATION_SENT -> {
                SUCCESS to "초대 메일이 접수됐다. 링크는 24시간 동안 유효하다"
            }

            FirstOwnerOutcome.LINK_STILL_VALID -> {
                SUCCESS to "이미 보낸 링크가 유효해 다시 보내지 않았다. 다시 보내려면 --reissue로 실행한다"
            }

            FirstOwnerOutcome.ALREADY_ACTIVE -> {
                SUCCESS to "이미 활성화한 OWNER라 할 일이 없다"
            }

            FirstOwnerOutcome.DELIVERY_IN_PROGRESS -> {
                FAILURE to "앞선 발송의 결과를 기다리는 중이라 보내지 않았다. 1분 뒤 다시 실행한다"
            }

            FirstOwnerOutcome.DELIVERY_FAILED -> {
                FAILURE to "초대 메일을 보내지 못했다. 메일 설정과 원인을 확인한 뒤 다시 실행하면 새 링크를 보낸다"
            }

            FirstOwnerOutcome.DELIVERY_UNKNOWN -> {
                FAILURE to "초대 메일의 접수를 확인하지 못해 링크를 활성화하지 않았다. 원인을 확인한 뒤 다시 실행하면 새 링크를 보낸다"
            }

            FirstOwnerOutcome.LINK_NOT_ACTIVATED -> {
                FAILURE to "메일은 접수됐지만 링크를 활성화하지 않았다. 계정과 링크 상태를 확인한 뒤 다시 실행한다"
            }

            FirstOwnerOutcome.OWNER_IS_ANOTHER_ACCOUNT -> {
                FAILURE to "다른 이메일의 계정이 이미 OWNER라 중단했다. 대상 환경과 승인된 이메일을 확인한다"
            }

            FirstOwnerOutcome.EMAIL_IN_USE -> {
                FAILURE to "승인된 이메일을 OWNER가 아닌 관리자 계정이 쓰고 있어 중단했다"
            }
        }

    private companion object {
        const val SUCCESS = 0
        const val FAILURE = 1
        val log = LoggerFactory.getLogger(FirstOwnerCli::class.java)
    }
}
