package com.plasurf.adminapi.account.application.port.outbound

import com.plasurf.adminapi.account.domain.AdminAccountRecord
import com.plasurf.adminapi.account.domain.InvitationLink
import com.plasurf.adminapi.account.domain.RoleAssignmentRecord
import com.plasurf.adminapi.shared.auth.AdminRole
import com.plasurf.adminapi.shared.page.TimeIdPosition
import java.util.UUID

/** 관리자 계정 조회. 목록은 한 페이지를 읽은 뒤 역할·초대 링크·관리자 참조를 ID 묶음으로 한 번씩 읽는다(N+1 없음). */
interface LoadAdminAccountsPort {
    /**
     * 계정 생성 시각 최신순 `created_at DESC, id DESC`. 근거: plasurf-docs design/api/admin.md "관리자 목록 조회"
     *
     * @param email 정규화 이메일. 대소문자를 구분하지 않는 고유 인덱스와 같은 식으로 찾는다
     * @param after 이 위치 다음부터 읽는다
     * @param count 읽을 최대 건수
     */
    suspend fun findPage(
        email: String?,
        after: TimeIdPosition?,
        count: Int,
    ): List<AdminAccountRecord>

    suspend fun findById(adminId: UUID): AdminAccountRecord?

    /** 해제되지 않은 역할. 역할이 없는 계정은 결과에 없다. */
    suspend fun activeRolesOf(adminIds: Collection<UUID>): Map<UUID, Set<AdminRole>>

    /** 초대 계정마다 표시할 초대 링크. 근거: plasurf-docs design/api/admin.md "관리자 목록 응답 형식" */
    suspend fun displayedInvitationsOf(adminIds: Collection<UUID>): Map<UUID, InvitationLink>

    /** 관리자 ID → 이메일. 응답의 `{ id, email }` 참조를 만든다. */
    suspend fun emailsOf(adminIds: Collection<UUID>): Map<UUID, String>

    /** `granted_at DESC, id DESC`. 근거: plasurf-docs design/api/admin.md "관리자 역할 이력 조회" */
    suspend fun findRoleAssignmentPage(
        adminId: UUID,
        after: TimeIdPosition?,
        count: Int,
    ): List<RoleAssignmentRecord>
}
