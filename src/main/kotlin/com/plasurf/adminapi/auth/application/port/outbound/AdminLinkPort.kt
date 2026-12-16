package com.plasurf.adminapi.auth.application.port.outbound

import com.plasurf.adminapi.auth.domain.InvitationLinkState
import com.plasurf.adminapi.shared.auth.AdminRole
import java.time.Instant
import java.util.UUID

/**
 * 일회용 링크 읽기와 초대 수락 쓰기. 쓰기는 호출하는 유스케이스가 연 트랜잭션 안에서 [lockAccounts]로 계정 행을 잠근 뒤 한다.
 * 근거: plasurf-docs design/data-model.md `admin_account_tokens`, `admin_accounts`
 */
interface AdminLinkPort {
    /** 토큰 해시로 초대 링크를 찾는다. 없으면 `null`. */
    suspend fun findInvitation(tokenHash: ByteArray): InvitationLinkState?

    /**
     * 계정 행을 ID 순서로 잠근다. 역할 변경(account)과 초대 발송 결과 반영(account)도 같은 행을 잠가 수락과 줄을 선다
     * (plasurf-docs design/data-model.md `admin_account_tokens` "수락 시 발급자의 권한 변경과 직렬화").
     */
    suspend fun lockAccounts(adminIds: Set<UUID>)

    /** 계약의 역할(OWNER, SUPERADMIN) 중 현재 활성 역할. */
    suspend fun activeRolesOf(adminId: UUID): Set<AdminRole>

    /**
     * 초대를 수락한다: 비밀번호 해시 저장과 `ACTIVE` 전환, 링크 소비, 같은 계정의 다른 미사용 초대 링크 폐기.
     *
     * @return 폐기한 다른 초대 링크 수
     */
    suspend fun acceptInvitation(
        adminId: UUID,
        tokenId: UUID,
        passwordHash: String,
        at: Instant,
    ): Int
}
