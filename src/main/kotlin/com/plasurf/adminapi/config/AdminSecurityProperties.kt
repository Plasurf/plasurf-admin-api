package com.plasurf.adminapi.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.net.URI

/**
 * `plasurf.security.*` 설정. 허용 출처는 환경 변수 `ADMIN_ALLOWED_ORIGIN`으로 받는다.
 *
 * @property allowedOrigin 브라우저가 `Origin`에 보내는 직렬화 형식 그대로여야 한다(`https://admin.plasurf.com`처럼 경로·끝의
 *   `/`·기본 포트 없음, 소문자). 요청 값과 문자열로 정확히 비교하므로 형식이 다르면 모든 변경 요청이 거절된다. 그래서 시작할 때 확인한다.
 */
@ConfigurationProperties("plasurf.security")
data class AdminSecurityProperties(
    val allowedOrigin: String,
) {
    init {
        require(allowedOrigin == serializedOrigin(allowedOrigin)) {
            "plasurf.security.allowed-origin은 scheme://host[:port] 형식이어야 한다(경로, 끝의 /, 기본 포트 없이 소문자): $allowedOrigin"
        }
    }

    private companion object {
        fun serializedOrigin(value: String): String? {
            val uri = runCatching { URI(value) }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase()?.takeIf { it == "https" || it == "http" } ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || !uri.rawPath.isNullOrEmpty()) return null
            val defaultPort = if (scheme == "https") 443 else 80
            val port =
                uri.port
                    .takeIf { it != -1 && it != defaultPort }
                    ?.let { ":$it" }
                    .orEmpty()
            return "$scheme://$host$port"
        }
    }
}
