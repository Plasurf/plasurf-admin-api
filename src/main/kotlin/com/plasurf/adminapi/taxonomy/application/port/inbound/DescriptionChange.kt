package com.plasurf.adminapi.taxonomy.application.port.inbound

/**
 * 분류 수정에서 보낸 설명. 설명은 `null`로 비울 수 있어, 생략(유지)은 이 객체가 없는 것으로 나타낸다.
 * 근거: plasurf-docs design/api/admin.md "분류 설명과 레이블 타입"
 *
 * @property value 새 설명. `null`이면 비운다
 */
data class DescriptionChange(
    val value: String?,
)
