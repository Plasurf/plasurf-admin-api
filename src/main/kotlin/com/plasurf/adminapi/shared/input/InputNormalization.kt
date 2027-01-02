package com.plasurf.adminapi.shared.input

import java.text.Normalizer
import java.util.Locale

/**
 * 계약의 공통 입력 기준을 한 곳에서 구현한다 (plasurf-docs policies/product-policy.md "공통 입력 기준", REVIEW.md R-10).
 *
 * 길이는 [codePointLength]로 센다. `String.length`는 UTF-16 단위라 이모지 같은 보충 문자를 두 글자로 세므로 쓰지 않는다.
 * 필드별 길이 한도와 오류 코드는 각 기능이 계약 값으로 검사한다.
 */
object InputNormalization {
    private val WHITE_SPACES = Regex("\\p{IsWhite_Space}+")

    /**
     * 닉네임, 소개, 판단 근거 같은 일반 텍스트를 앞뒤 공백 제거 → NFC 정규화 순서로 정리한다. 내부 공백과 줄바꿈은 보존한다.
     *
     * 공백 판정은 plasurf-api(Java `String.strip()`)와 같은 [Character.isWhitespace] 기준이다. Kotlin `trim()`은
     * 줄바꿈 없는 공백(U+00A0)까지 지워 두 백엔드의 결과가 달라지므로 쓰지 않았다.
     */
    fun text(raw: String): String = Normalizer.normalize(stripWhitespace(raw), Normalizer.Form.NFC)

    /** 선택 입력용 [text]. 정리한 결과가 비면 미입력(null)으로 본다 (계약: "처리 후 선택 입력이 비면 미입력으로 저장"). */
    fun optionalText(raw: String?): String? = raw?.let(::text)?.takeIf { it.isNotEmpty() }

    /**
     * 장소 주소. NFC로 정규화하고 앞뒤 공백을 지운 뒤 내부 공백 구간을 일반 공백 한 칸으로 바꾼다
     * (plasurf-docs policies/product-policy.md "주소 정규화").
     *
     * 공백은 유니코드 `White_Space`로 판정한다. [text]의 공백 기준과 달리 줄바꿈 없는 공백(U+00A0)을 포함하고 구분 제어
     * 문자(U+001C~U+001F)는 포함하지 않는다.
     */
    fun address(raw: String): String = Normalizer.normalize(raw, Normalizer.Form.NFC).replace(WHITE_SPACES, " ").trim(' ')

    /**
     * 장소명을 비교할 때 쓰는 값. 위치와 관계없이 유니코드 `White_Space` 문자를 모두 지운다
     * (plasurf-docs design/api/places-and-records.md "장소명 비교"). 저장하거나 응답하는 이름에는 쓰지 않는다.
     */
    fun withoutSpaces(text: String): String = text.replace(WHITE_SPACES, "")

    /** 비밀번호는 앞뒤 공백을 보존하고 NFC 정규화만 한다 (plasurf-docs policies/product-policy.md "비밀번호와 로그인 실패"). */
    fun password(raw: String): String = Normalizer.normalize(raw, Normalizer.Form.NFC)

    /**
     * 조회·집계·중복 확인에 쓰는 정규화 이메일. 앞뒤 공백을 지우고 전체를 소문자로 바꾼다
     * (plasurf-docs design/authentication.md "이메일 확인과 발송"). 계약에 없어 NFC는 적용하지 않는다.
     * 서버 언어 설정에 따라 결과가 달라지지 않도록 [Locale.ROOT]로 바꾼다(예: 터키어 로케일의 `I` → `ı`).
     */
    fun email(raw: String): String = stripWhitespace(raw).lowercase(Locale.ROOT)

    /**
     * UTF-8로 저장할 수 없는 문자(널 문자 U+0000, 짝이 없는 서로게이트)가 있는지 확인한다.
     *
     * 계약은 이런 문자를 바꾸거나 지우지 않고 입력 오류로 처리하라고 한다 (plasurf-docs policies/product-policy.md
     * "공통 입력 기준"). 그래서 정리 함수가 몰래 지우지 않고, 기능이 이 검사에 걸리면 `400`으로 응답한다.
     * 정상적인 상위·하위 서로게이트 쌍(이모지 같은 보충 평면 문자)은 허용한다. PostgreSQL `text`는 널 문자를 저장하지 못해,
     * 검사하지 않으면 저장 단계에서 서버 오류가 된다.
     */
    fun hasUnstorableCharacter(raw: String): Boolean {
        var index = 0
        while (index < raw.length) {
            val char = raw[index]
            when {
                char == '\u0000' -> {
                    return true
                }

                Character.isHighSurrogate(char) -> {
                    if (index + 1 >= raw.length || !Character.isLowSurrogate(raw[index + 1])) return true
                    index++
                }

                Character.isLowSurrogate(char) -> {
                    return true
                }
            }
            index++
        }
        return false
    }

    /** 유니코드 코드 포인트 수. 조합 이모지는 여러 코드 포인트로 센다 (계약 그대로). */
    fun codePointLength(value: String): Int = value.codePointCount(0, value.length)

    private fun stripWhitespace(raw: String): String = raw.trim { Character.isWhitespace(it) }
}
