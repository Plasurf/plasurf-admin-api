package com.plasurf.adminapi.shared.storage.gcs

/** 정해진 서비스 계정의 키로 바이트를 RSA-SHA256 서명한다. */
fun interface BlobSigner {
    /** 서명하지 못하면 예외를 던진다. */
    suspend fun sign(bytes: ByteArray): ByteArray
}
