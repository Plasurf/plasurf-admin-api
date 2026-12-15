package com.plasurf.adminapi.shared.page

import com.plasurf.adminapi.shared.error.DomainException
import com.plasurf.adminapi.shared.error.ErrorKind

/**
 * 형식이 잘못됐거나 다른 경로·조회 조건·접근 주체에 발급된 커서: `400 INVALID_CURSOR`. 웹은 첫 페이지부터 다시 읽는다.
 * 근거: plasurf-docs design/api/README.md "페이지 조회", openapi/common.yaml InvalidPage
 */
class InvalidCursorException :
    DomainException(
        kind = ErrorKind.INVALID,
        code = "INVALID_CURSOR",
        // 문구는 계약에 없어 plasurf-api ErrorCode.INVALID_CURSOR와 같게 했다.
        clientMessage = "목록 위치 정보가 올바르지 않습니다. 처음부터 다시 불러와 주세요.",
    )

/**
 * 커서를 쓸 수 있는 범위: 같은 경로, 같은 조회 조건, 같은 접근 주체. 하나라도 다르면 [InvalidCursorException]이다.
 *
 * @property route 경로 구분값. 경로 변수가 있으면 값까지 넣는다(예: `"admins/{id}/role-assignments:" + id`)
 * @property conditions `limit`와 `cursor`를 뺀 조회 조건. 값이 없는 조건은 넣지 않는다. 비교는 맵 비교라 순서와 관계없다
 * @property viewer 접근 주체(현재 관리자 ID). 관리자 목록은 모두 로그인이 필요해 늘 있다
 */
data class CursorScope(
    val route: String,
    val conditions: Map<String, String>,
    val viewer: String,
)
