package com.plasurf.adminapi.account.domain

import java.time.Instant
import java.util.UUID

/**
 * 최초 OWNER 발급을 시작할 때 저장돼 있는 상태. 관련 계정 행을 잠근 뒤 읽는다.
 *
 * @property ownerId 지금 `OWNER` 역할을 가진 계정
 * @property account 승인된 이메일의 계정
 */
data class FirstOwnerState(
    val ownerId: UUID?,
    val account: Account?,
) {
    /**
     * @property delivery 최근 초대 메일의 발송 상태
     * @property hasUsableLink 활성화했고 쓰거나 폐기하지 않은, 만료 전 초대 링크가 있는지
     */
    data class Account(
        val id: UUID,
        val status: AdminAccountStatus,
        val delivery: InvitationDelivery?,
        val hasUsableLink: Boolean,
    )
}

/** 저장된 상태에서 할 일. */
sealed interface FirstOwnerStep {
    /** 계정이 없다. 만들고 초대 메일을 보낸다. */
    data object Create : FirstOwnerStep

    /** 같은 계정에 새 링크를 발급한다. */
    data class Reissue(
        val adminId: UUID,
    ) : FirstOwnerStep

    /** 이미 활성화한 OWNER다. 할 일이 없다. */
    data object AlreadyActive : FirstOwnerStep

    /** 유효한 링크가 있다. 명시적으로 재발급하지 않으면 그 링크를 쓴다. */
    data object LinkStillValid : FirstOwnerStep

    /** 진행 중인 발송이 있다. 발송을 추가하지 않는다. */
    data object DeliveryInProgress : FirstOwnerStep

    /** 다른 이메일의 계정이 OWNER다. 중단한다. */
    data object OwnerIsAnotherAccount : FirstOwnerStep

    /** 승인된 이메일의 계정이 있지만 OWNER가 아니다. 계약의 표에 없는 상태라 아무것도 바꾸지 않고 중단한다. */
    data object EmailInUse : FirstOwnerStep
}

/** 최초 OWNER 발급과 재실행 규칙. 근거: plasurf-docs infrastructure/initial-setup.md "재실행" */
object FirstOwnerRules {
    /** @param reissue 운영자가 유효한 링크가 있어도 다시 보내라고 명시했는지 */
    fun next(
        state: FirstOwnerState,
        reissue: Boolean,
        now: Instant,
    ): FirstOwnerStep {
        val account = state.account
        return when {
            state.ownerId != null && state.ownerId != account?.id -> FirstOwnerStep.OwnerIsAnotherAccount

            account == null -> FirstOwnerStep.Create

            // CONTRACT-GAP(#92): 승인된 이메일의 계정이 OWNER가 아니면 역할을 더하지 않고 중단한다.
            state.ownerId == null -> FirstOwnerStep.EmailInUse

            account.status == AdminAccountStatus.ACTIVE -> FirstOwnerStep.AlreadyActive

            // 유효한 이전 링크가 있어도, 재발급을 명시해도 진행 중인 시도의 결과를 먼저 기다린다.
            isInProgress(account.delivery, now) -> FirstOwnerStep.DeliveryInProgress

            account.hasUsableLink && !reissue -> FirstOwnerStep.LinkStillValid

            else -> FirstOwnerStep.Reissue(account.id)
        }
    }

    private fun isInProgress(
        delivery: InvitationDelivery?,
        now: Instant,
    ) = delivery != null && AdminInvitationRules.displayed(delivery, now).status == InvitationDeliveryStatus.PENDING
}
