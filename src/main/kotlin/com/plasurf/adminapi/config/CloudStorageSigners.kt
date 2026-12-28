package com.plasurf.adminapi.config

import com.plasurf.adminapi.shared.storage.gcs.CloudStorageUrlSigner

/** 환경 변수 [name]으로 받은 [value]. 설정이 잘못됐을 때 이름만 알린다. */
internal data class StorageSetting(
    val name: String,
    val value: String,
) {
    // 비밀값이 들어올 수 있어 기본 toString을 쓰지 않는다.
    override fun toString(): String = "StorageSetting(name=$name)"
}

/**
 * 서명 키가 없으면 `null`.
 *
 * plasurf-infra는 버킷 이름을 서명 키보다 먼저 넣으므로 버킷만 있는 것은 정상이다. 키가 하나만 있거나 버킷이 없으면 설정
 * 실수이므로 시작할 때 막는다. 메시지에 값을 넣지 않는다.
 */
internal fun cloudStorageSignerOf(
    accessId: StorageSetting,
    secret: StorageSetting,
    vararg buckets: StorageSetting,
): CloudStorageUrlSigner? {
    if (accessId.value.isEmpty() && secret.value.isEmpty()) return null
    require(PRINTABLE.matches(accessId.value) && PRINTABLE.matches(secret.value)) {
        "서명 키(${accessId.name}, ${secret.name})는 함께 넣고, 공백이나 줄바꿈이 없어야 한다"
    }
    require(buckets.all { BUCKET_NAME.matches(it.value) }) {
        "서명 키를 넣으면 버킷 이름(${buckets.joinToString { it.name }})도 필요하다"
    }
    return CloudStorageUrlSigner(accessId.value, secret.value)
}

private val PRINTABLE = Regex("[\\x21-\\x7e]+")
internal val BUCKET_NAME = Regex("[a-z0-9._-]+")
