package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.outbound.AdminLinkPort
import com.plasurf.adminapi.auth.application.port.outbound.PasswordResetLinkPort
import com.plasurf.adminapi.auth.domain.InvitationLinkRules
import com.plasurf.adminapi.auth.domain.InvitationLinkState
import com.plasurf.adminapi.auth.domain.LinkInvalidException
import com.plasurf.adminapi.auth.domain.PasswordResetLinkRules
import com.plasurf.adminapi.auth.domain.PasswordResetLinkState
import com.plasurf.adminapi.shared.time.nowInMicros
import com.plasurf.adminapi.shared.token.OneTimeToken
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Instant

/**
 * 토큰으로 일회용 링크를 찾고 쓸 수 있는지 본다. 사전 확인과 최종 제출이 같은 검사를 쓴다
 * (plasurf-docs design/authentication.md "관리자 링크 사전 확인"). 호출하는 쪽이 연 트랜잭션 안에서 부른다.
 *
 * 만료를 판정한 시각을 링크와 함께 돌려준다([UsableLink]). 이 링크로 변경을 기록할 때는 시계를 다시 읽지 말고 그 시각을 쓴다.
 *
 * 모든 실패는 이유를 구분하지 않고 `404 LINK_INVALID`다. 형식이 틀린 토큰은 저장소를 조회하지 않는다.
 */
@Component
class AdminLinkFinder(
    private val invitations: AdminLinkPort,
    private val resets: PasswordResetLinkPort,
    private val clock: Clock,
) {
    suspend fun usableInvitation(token: String): UsableLink<InvitationLinkState> {
        val link = invitation(token)
        val issuerRoles = link.issuedBy?.let { invitations.activeRolesOf(it) }.orEmpty()
        val now = clock.nowInMicros()
        if (!InvitationLinkRules.usable(link, issuerRoles, now)) throw LinkInvalidException()
        return UsableLink(link, now)
    }

    /** 초대 링크를 찾기만 한다. 잠글 계정을 알아낼 때 쓴다. */
    suspend fun invitation(token: String): InvitationLinkState = invitations.findInvitation(hashOf(token)) ?: throw LinkInvalidException()

    suspend fun usablePasswordReset(token: String): UsableLink<PasswordResetLinkState> {
        val link = passwordReset(token)
        val now = clock.nowInMicros()
        if (!PasswordResetLinkRules.usable(link, now)) throw LinkInvalidException()
        return UsableLink(link, now)
    }

    /** 재설정 링크를 찾기만 한다. 잠글 계정을 알아낼 때 쓴다. */
    suspend fun passwordReset(token: String): PasswordResetLinkState = resets.find(hashOf(token)) ?: throw LinkInvalidException()

    private fun hashOf(token: String): ByteArray {
        if (!OneTimeToken.isWellFormed(token)) throw LinkInvalidException()
        return OneTimeToken.hashOf(token)
    }
}

/** 쓸 수 있다고 확인한 링크와, 그 판정에 쓴 시각. */
data class UsableLink<T>(
    val link: T,
    val checkedAt: Instant,
)
