package com.plasurf.adminapi.shared.page

import java.time.Instant
import java.util.UUID

/**
 * 커서 페이지 한 장의 유스케이스 결과. 커서 문자열은 inbound web 어댑터가 [next]로 만든다.
 * 근거: plasurf-docs design/api/README.md "페이지 조회" (`{ items, nextCursor }`, 다음 페이지가 없으면 `null`)
 *
 * @property next 이 페이지 마지막 항목의 정렬 위치. 다음 페이지가 없으면 `null`
 */
data class PageSlice<T, K>(
    val items: List<T>,
    val next: K?,
) {
    fun <R> map(transform: (T) -> R): PageSlice<R, K> = PageSlice(items.map(transform), next)

    companion object {
        /**
         * @param fetched 정렬 순서대로 읽은 최대 `limit + 1`건. 한 건 더 읽어 다음 페이지가 있는지 안다. 따로 세지 않아,
         *   마지막 페이지에서 빈 다음 페이지를 한 번 더 부르지 않게 한다.
         */
        fun <T, K> of(
            fetched: List<T>,
            limit: PageLimit,
            positionOf: (T) -> K,
        ): PageSlice<T, K> {
            if (fetched.size <= limit.value) return PageSlice(fetched, null)
            val items = fetched.take(limit.value)
            return PageSlice(items, positionOf(items.last()))
        }
    }
}

/** 시각 내림차순, 같으면 ID 내림차순으로 정렬한 목록의 위치. 이 위치 "다음"부터 읽는다. */
data class TimeIdPosition(
    val at: Instant,
    val id: UUID,
)
