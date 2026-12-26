package com.plasurf.adminapi.account.application.port.outbound

import com.plasurf.adminapi.shared.auth.AdminRole
import java.time.Instant
import java.util.UUID

/** 역할 부여·해제 쓰기. 모두 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
interface ChangeAdminRolesPort {
    /**
     * 계정 행을 ID 순서로 잠근다(교착 방지). 역할 변경과 초대 수락을 이 잠금으로 직렬화한다
     * (plasurf-docs design/data-model.md `admin_account_tokens` "수락 시 발급자의 권한 변경과 직렬화").
     *
     * @return 실제로 있는 계정 ID
     */
    suspend fun lockAccounts(adminIds: Set<UUID>): Set<UUID>

    /** 계정별 현재 활성 역할과 그 부여 이력 ID. 계약에 없는 역할 코드는 뺀다. */
    suspend fun activeAssignmentsOf(adminIds: Set<UUID>): Map<UUID, Map<AdminRole, UUID>>

    /**
     * @param grantedBy 부여한 관리자. 최초 OWNER 시스템 발급은 `null`
     * @return 새 부여 이력 ID. 재부여도 새 행이다.
     */
    suspend fun grant(
        adminId: UUID,
        role: AdminRole,
        grantedBy: UUID?,
        at: Instant,
    ): UUID

    suspend fun revoke(
        assignmentId: UUID,
        revokedBy: UUID,
        at: Instant,
    )

    /** [issuerId]가 발급한 미사용·미폐기 초대 링크(활성화 전 시도 포함)를 폐기한다. @return 폐기한 수 */
    suspend fun revokeUnusedInvitationsIssuedBy(
        issuerId: UUID,
        at: Instant,
    ): Int
}
