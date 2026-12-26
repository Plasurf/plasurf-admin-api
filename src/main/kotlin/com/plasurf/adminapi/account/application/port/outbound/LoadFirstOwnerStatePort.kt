package com.plasurf.adminapi.account.application.port.outbound

import java.time.Instant
import java.util.UUID

/** 최초 OWNER 발급이 볼 상태. 모두 호출하는 유스케이스가 연 트랜잭션 안에서 돈다. */
interface LoadFirstOwnerStatePort {
    /** 최초 OWNER 발급끼리 트랜잭션 끝까지 줄 세운다. 아직 잠글 계정 행이 없을 때도 한 번만 만들게 한다. */
    suspend fun lockIssuance()

    /** 지금 `OWNER` 역할을 가진 계정. DB가 하나로 제한한다(plasurf-infra V8 `uq_admin_owner_active`). */
    suspend fun activeOwnerId(): UUID?

    /** 정규화 이메일의 계정 ID. */
    suspend fun accountIdOf(email: String): UUID?

    /** 활성화했고 쓰거나 폐기하지 않은, [now]에 만료 전인 초대 링크가 있는지. */
    suspend fun hasUsableInvitation(
        adminId: UUID,
        now: Instant,
    ): Boolean
}
