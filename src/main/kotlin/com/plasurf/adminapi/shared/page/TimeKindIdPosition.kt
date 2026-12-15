package com.plasurf.adminapi.shared.page

import java.time.Instant
import java.util.UUID

/**
 * 시각 내림차순, 같으면 종류 오름차순, 그다음 ID 내림차순으로 정렬한 목록의 위치. 이 위치 "다음"부터 읽는다.
 * 여러 종류의 대상을 한 목록에 모아 종류와 ID가 함께 행을 가리킬 때 쓴다(예: 대상별 신고 목록의 `targetType`·`targetId`).
 * [TimeIdPosition]에는 종류를 담을 자리가 없어 따로 둔다.
 *
 * @property kind 종류 값. 목록이 정한 저장 값을 그대로 담고, 읽을 때 목록이 허용하는 값인지 다시 본다
 */
data class TimeKindIdPosition(
    val at: Instant,
    val kind: String,
    val id: UUID,
)
