package com.plasurf.adminapi.auth.application.service

import com.plasurf.adminapi.auth.application.port.inbound.HashPasswordUseCase
import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import org.springframework.stereotype.Service

/** 다른 도메인이 쓰는 비밀번호 해시. 로그인 검증과 같은 [PasswordHashPort] 구현(Argon2id)을 쓴다. */
@Service
class PasswordHashingService(
    private val passwords: PasswordHashPort,
) : HashPasswordUseCase {
    override suspend fun hash(password: String): String = passwords.hash(password)
}
