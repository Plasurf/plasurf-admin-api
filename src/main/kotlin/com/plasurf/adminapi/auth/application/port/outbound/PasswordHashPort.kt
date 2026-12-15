package com.plasurf.adminapi.auth.application.port.outbound

/**
 * 비밀번호 해시. 입력은 [com.plasurf.adminapi.shared.domain.InputNormalization.password]로 정규화한 값이다.
 * 구현은 CPU를 오래 쓰므로 이벤트 루프 밖에서 실행한다 (REVIEW.md R-09).
 */
interface PasswordHashPort {
    suspend fun hash(password: String): String

    /**
     * [encoded]가 `null`(계정이 없음)이어도 같은 비용의 검증을 한 번 하고 `false`를 돌려준다.
     * 응답 시간으로 계정 존재가 드러나지 않게 하려는 것이다 (plasurf-docs design/authentication.md "로그인 실패 제한").
     */
    suspend fun matches(
        password: String,
        encoded: String?,
    ): Boolean
}
