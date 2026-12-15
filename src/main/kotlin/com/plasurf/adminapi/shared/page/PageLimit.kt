package com.plasurf.adminapi.shared.page

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind

/**
 * 커서 페이지의 크기. 근거: plasurf-docs design/api/README.md "페이지 조회", design/api/openapi/common.yaml Limit
 *
 * 쿼리 값을 문자열로 받아 여기서 정수로 바꾼다. 정수가 아닌 값(빈 문자열, 소수)과 범위 밖 값을 모두 같은
 * `400 VALIDATION_FAILED`로 돌려주려는 것이다. plasurf-api `PageLimit`과 같다.
 *
 * @property value 1~100
 */
@JvmInline
value class PageLimit private constructor(
    val value: Int,
) {
    /** 다음 페이지가 있는지 알려고 한 건 더 읽는다([PageSlice.of]). */
    val fetchSize: Int get() = value + 1

    companion object {
        const val MIN = 1
        const val MAX = 100
        const val DEFAULT = 20

        /** @param raw 쿼리의 `limit` 원문. 없으면 기본값 */
        fun parse(raw: String?): PageLimit {
            val value = if (raw == null) DEFAULT else raw.toIntOrNull() ?: throw invalid()
            if (value !in MIN..MAX) throw invalid()
            return PageLimit(value)
        }

        private fun invalid() = DomainException(ErrorKind.INVALID, "VALIDATION_FAILED", "입력값을 확인해 주세요.")
    }
}
