package com.plasurf.adminapi.auth.application.port.inbound

/**
 * 관리자 비밀번호 해시 만들기. 비밀번호 해시는 auth가 소유하고(Argon2id, 로그인 검증과 같은 매개변수), 다른 도메인은 이 포트로만
 * 만든다. 지금은 관리자 초대가 무작위 최초 비밀번호의 해시를 저장할 때 쓴다(plasurf-docs policies/product-policy.md "관리자 초대와 활성화" 1).
 *
 * CPU를 오래 쓰므로 트랜잭션 밖에서 부른다.
 */
interface HashPasswordUseCase {
    suspend fun hash(password: String): String
}
