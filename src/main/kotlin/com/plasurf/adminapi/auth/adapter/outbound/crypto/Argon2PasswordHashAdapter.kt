package com.plasurf.adminapi.auth.adapter.outbound.crypto

import com.plasurf.adminapi.auth.application.port.outbound.PasswordHashPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.stereotype.Component
import java.util.UUID

/**
 * Argon2id 비밀번호 해시. 매개변수를 담은 인코딩 문자열(`$argon2id$v=19$m=19456,t=2,p=1$...`)을 `password_hash`에 저장한다.
 * 근거: plasurf-docs design/authentication.md "비밀번호 설정과 재설정" (19 MiB, 2회, 병렬 1, 솔트 16바이트, 출력 32바이트)
 *
 * plasurf-api `PasswordHasher`와 같은 구현(Spring Security, Bouncy Castle)과 매개변수다. 두 백엔드의 해시 형식을 맞춘다.
 * 한 번에 수십 ms 동안 CPU를 쓰므로 이벤트 루프가 아닌 [Dispatchers.Default]에서 실행한다 (REVIEW.md R-09).
 */
@Component
class Argon2PasswordHashAdapter : PasswordHashPort {
    private val encoder = Argon2PasswordEncoder(SALT_BYTES, HASH_BYTES, PARALLELISM, MEMORY_KIB, ITERATIONS)

    /** 해시가 없을 때 비교할 값. 앱 시작 때 임의 값으로 한 번 만들고, 어떤 입력과도 맞지 않는다. */
    private val dummyHash: String = encoder.encode(UUID.randomUUID().toString())!!

    override suspend fun hash(password: String): String = withContext(Dispatchers.Default) { encoder.encode(password)!! }

    // Argon2PasswordEncoder는 해시가 null이면 검증 없이 바로 false라, 더미 해시로 같은 비용을 치르게 한다.
    override suspend fun matches(
        password: String,
        encoded: String?,
    ): Boolean =
        withContext(Dispatchers.Default) {
            if (encoded == null) {
                encoder.matches(password, dummyHash)
                false
            } else {
                encoder.matches(password, encoded)
            }
        }

    private companion object {
        const val SALT_BYTES = 16
        const val HASH_BYTES = 32
        const val PARALLELISM = 1

        /** Argon2PasswordEncoder의 메모리 단위는 KiB다. 19 MiB = 19 * 1024 KiB */
        const val MEMORY_KIB = 19 * 1024
        const val ITERATIONS = 2
    }
}
