package com.plasurf.adminapi.account.application.port.inbound

import java.util.UUID

/**
 * 최초 OWNER 발급. 운영자가 일회성 Job으로 실행하는 시스템 작업이라 행위자와 권한 확인이 없다. 웹에서 부르지 않는다.
 * 근거: plasurf-docs infrastructure/initial-setup.md
 */
interface IssueFirstOwnerUseCase {
    suspend fun issue(command: IssueFirstOwnerCommand): IssueFirstOwnerResult
}

/**
 * @property email 승인된 수신자의 정규화 이메일
 * @property reissue 유효한 초대 링크가 있어도 같은 계정에 다시 보낸다
 */
data class IssueFirstOwnerCommand(
    val email: String,
    val reissue: Boolean,
) {
    override fun toString(): String = "IssueFirstOwnerCommand(reissue=$reissue)"
}

/** @property adminId 승인된 이메일의 OWNER 계정. 발급을 중단했으면 없다 */
data class IssueFirstOwnerResult(
    val outcome: FirstOwnerOutcome,
    val adminId: UUID?,
)

enum class FirstOwnerOutcome {
    /** 초대 메일이 접수돼 링크를 활성화했다. */
    INVITATION_SENT,

    /** 초대 메일을 보내지 못했다. */
    DELIVERY_FAILED,

    /** 초대 메일의 접수를 확인하지 못했다. */
    DELIVERY_UNKNOWN,

    /** 메일은 접수됐지만 링크를 활성화하지 않았고, 쓸 수 있는 다른 링크도 없다. */
    LINK_NOT_ACTIVATED,

    /** 다른 실행이 보낸 메일의 결과를 기다리는 중이라 보내지 않았다. */
    DELIVERY_IN_PROGRESS,

    /** 이미 보낸 링크가 유효해 보내지 않았다. */
    LINK_STILL_VALID,

    /** 이미 활성화한 OWNER다. */
    ALREADY_ACTIVE,

    /** 다른 이메일의 계정이 OWNER라 중단했다. */
    OWNER_IS_ANOTHER_ACCOUNT,

    /** 승인된 이메일을 OWNER가 아닌 계정이 쓰고 있어 중단했다. */
    EMAIL_IN_USE,
}
