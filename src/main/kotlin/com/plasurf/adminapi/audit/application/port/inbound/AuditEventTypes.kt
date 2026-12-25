package com.plasurf.adminapi.audit.application.port.inbound

import com.plasurf.adminapi.shared.auth.AdminRole
import java.util.UUID

// 감사 이벤트의 종류, 행위자·대상 유형, 종류별 details. 근거: plasurf-docs design/data-model.md "감사 이벤트 공통 형식",
// "감사 이벤트 종류와 기록 시점"

/** `audit_outbox.event_type`. 대문자 스네이크, `<대상>_<과거형 동작>`. 계정 파기 완료(`ACCOUNT_PURGED`)는 worker가 기록해 여기에 없다. */
enum class AuditEventType {
    ADMIN_INVITED,
    ADMIN_ACTIVATED,
    ADMIN_ROLE_GRANTED,
    ADMIN_ROLE_REVOKED,
    ADMIN_PASSWORD_RESET,
    ADMIN_ACCESS_RECOVERED,
    MODERATION_VISIBILITY_RESTRICTED,
    MODERATION_VISIBILITY_RELEASED,
}

/** 행위자. 초기 OWNER 발급처럼 사람이 없는 작업은 [system]이고 `id`가 없다. */
data class AuditActor(
    val type: AuditActorType,
    val id: UUID?,
) {
    companion object {
        fun admin(adminId: UUID) = AuditActor(AuditActorType.ADMIN, adminId)

        fun system() = AuditActor(AuditActorType.SYSTEM, null)
    }
}

enum class AuditActorType {
    ADMIN,
    SYSTEM,
}

data class AuditTarget(
    val type: AuditTargetType,
    val id: UUID,
) {
    companion object {
        fun adminAccount(adminId: UUID) = AuditTarget(AuditTargetType.ADMIN_ACCOUNT, adminId)
    }
}

enum class AuditTargetType {
    ADMIN_ACCOUNT,
    PROFILE,
    POST,
    REPRESENTATIVE_REVIEW,
}

/** 종류별 부가 정보. 프로퍼티 이름이 그대로 payload의 `details` 필드 이름이 된다. */
sealed interface AuditDetails {
    val type: AuditEventType

    /** 초대에 딸린 초기 역할은 역할 부여 이벤트를 따로 만들지 않고 여기에 담는다. */
    data class AdminInvited(
        val roleCodes: Set<AdminRole>,
    ) : AuditDetails {
        override val type get() = AuditEventType.ADMIN_INVITED
    }

    /** @property revokedInvitationCount 같은 계정의 다른 미사용 초대 링크를 폐기한 수 */
    data class AdminActivated(
        val revokedInvitationCount: Int,
    ) : AuditDetails {
        override val type get() = AuditEventType.ADMIN_ACTIVATED
    }

    data class AdminRoleGranted(
        val roleCode: AdminRole,
        val assignmentId: UUID,
    ) : AuditDetails {
        override val type get() = AuditEventType.ADMIN_ROLE_GRANTED
    }

    /** @property revokedInvitationCount 초대 권한을 잃어 폐기한, 대상 관리자가 발급한 미사용 초대 링크 수 */
    data class AdminRoleRevoked(
        val roleCode: AdminRole,
        val assignmentId: UUID,
        val revokedInvitationCount: Int,
    ) : AuditDetails {
        override val type get() = AuditEventType.ADMIN_ROLE_REVOKED
    }

    data class AdminPasswordReset(
        val revokedSessionCount: Int,
    ) : AuditDetails {
        override val type get() = AuditEventType.ADMIN_PASSWORD_RESET
    }

    /** 바뀐 이메일 값은 담지 않고 바뀌었는지만 담는다. */
    data class AdminAccessRecovered(
        val emailChanged: Boolean,
        val revokedSessionCount: Int,
        val revokedLinkCount: Int,
    ) : AuditDetails {
        override val type get() = AuditEventType.ADMIN_ACCESS_RECOVERED
    }

    /** 판단 근거 원문은 담지 않고 [actionId]로 가리킨다. */
    data class ModerationVisibilityRestricted(
        val actionId: UUID,
        val subjectProfileId: UUID,
        val reportIds: List<UUID>,
    ) : AuditDetails {
        override val type get() = AuditEventType.MODERATION_VISIBILITY_RESTRICTED
    }

    data class ModerationVisibilityReleased(
        val actionId: UUID,
        val reversesActionId: UUID,
        val subjectProfileId: UUID,
        val reportIds: List<UUID>,
    ) : AuditDetails {
        override val type get() = AuditEventType.MODERATION_VISIBILITY_RELEASED
    }
}
