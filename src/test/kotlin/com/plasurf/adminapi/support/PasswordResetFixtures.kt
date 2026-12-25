package com.plasurf.adminapi.support

import com.plasurf.adminapi.auth.adapter.outbound.persistence.AdminAccountTokensTable
import com.plasurf.adminapi.auth.adapter.outbound.persistence.PasswordResetRequestsTable
import com.plasurf.adminapi.shared.token.OneTimeToken
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID

/** 비밀번호 재설정 테스트가 링크와 요청 집계를 넣고 읽는 도구. */
class PasswordResetFixtures(
    private val database: R2dbcDatabase,
) {
    /** 발급된 재설정 링크 한 건. 토큰 원문을 돌려준다. */
    suspend fun createLink(
        adminId: UUID,
        expiresAt: Instant = Instant.now().plusSeconds(1_200),
        consumedAt: Instant? = null,
        revokedAt: Instant? = null,
    ): CreatedLink {
        val token = OneTimeToken.generate()
        val linkId = UUID.randomUUID()
        suspendTransaction(db = database) {
            AdminAccountTokensTable.insert {
                it[id] = linkId
                it[adminAccountId] = adminId
                it[purpose] = "PASSWORD_RESET"
                it[tokenHash] = token.hash
                it[issuedAt] = expiresAt.minusSeconds(1_800).utc()
                it[AdminAccountTokensTable.expiresAt] = expiresAt.utc()
                it[AdminAccountTokensTable.consumedAt] = consumedAt?.utc()
                it[AdminAccountTokensTable.revokedAt] = revokedAt?.utc()
            }
        }
        return CreatedLink(linkId, token.value)
    }

    /** 계정의 재설정 링크. 발급 순서대로. */
    suspend fun linksOf(adminId: UUID): List<StoredLink> =
        suspendTransaction(db = database) {
            AdminAccountTokensTable
                .selectAll()
                .where {
                    (AdminAccountTokensTable.adminAccountId eq adminId) and (AdminAccountTokensTable.purpose eq "PASSWORD_RESET")
                }.orderBy(AdminAccountTokensTable.issuedAt to SortOrder.ASC)
                .toList()
                .map {
                    StoredLink(
                        id = it[AdminAccountTokensTable.id],
                        tokenHash = it[AdminAccountTokensTable.tokenHash],
                        issuedBy = it[AdminAccountTokensTable.issuedByAdminId],
                        issuedAt = it[AdminAccountTokensTable.issuedAt].toInstant(),
                        expiresAt = it[AdminAccountTokensTable.expiresAt]?.toInstant(),
                        activatedAt = it[AdminAccountTokensTable.activatedAt]?.toInstant(),
                        consumedAt = it[AdminAccountTokensTable.consumedAt]?.toInstant(),
                        revokedAt = it[AdminAccountTokensTable.revokedAt]?.toInstant(),
                    )
                }
        }

    /** 집계 키가 [scopeKey]인 요청 기록의 (영역, 범위). */
    suspend fun requestsWith(scopeKey: ByteArray): List<Pair<String, String>> =
        suspendTransaction(db = database) {
            PasswordResetRequestsTable
                .selectAll()
                .where { PasswordResetRequestsTable.scopeKey eq scopeKey }
                .toList()
                .map { it[PasswordResetRequestsTable.realm] to it[PasswordResetRequestsTable.scopeType] }
        }

    data class CreatedLink(
        val id: UUID,
        val token: String,
    )

    data class StoredLink(
        val id: UUID,
        val tokenHash: ByteArray,
        val issuedBy: UUID?,
        val issuedAt: Instant,
        val expiresAt: Instant?,
        val activatedAt: Instant?,
        val consumedAt: Instant?,
        val revokedAt: Instant?,
    )

    private fun Instant.utc() = truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC)
}
