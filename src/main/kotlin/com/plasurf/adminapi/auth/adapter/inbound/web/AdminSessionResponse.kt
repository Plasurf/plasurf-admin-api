package com.plasurf.adminapi.auth.adapter.inbound.web

import com.plasurf.adminapi.auth.domain.AuthenticatedAdmin
import java.time.Instant
import java.util.UUID

/** OpenAPI: AdminSessionView */
data class AdminSessionResponse(
    val admin: CurrentAdminView,
    val expiresAt: Instant,
) {
    companion object {
        fun from(admin: AuthenticatedAdmin) =
            AdminSessionResponse(
                admin =
                    CurrentAdminView(
                        id = admin.adminId,
                        email = admin.email,
                        roleCodes = admin.roles.map { it.name }.sorted(),
                    ),
                expiresAt = admin.expiresAt,
            )
    }
}

/** OpenAPI: AdminSessionView.admin */
data class CurrentAdminView(
    val id: UUID,
    val email: String,
    val roleCodes: List<String>,
)
