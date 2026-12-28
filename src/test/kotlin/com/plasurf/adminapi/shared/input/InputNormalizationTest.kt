package com.plasurf.adminapi.shared.input

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.text.Normalizer
import java.util.Locale

// 근거: plasurf-docs policies/product-policy.md "공통 입력 기준", "비밀번호와 로그인 실패",
// design/authentication.md "이메일 확인과 발송"
// 보이지 않는 문자와 분해된 문자는 뜻이 드러나도록 유니코드 이스케이프로 쓴다.
class InputNormalizationTest {
    @Test
    @DisplayName("텍스트는 탭과 줄바꿈을 포함한 앞뒤 공백을 지우고 내부 공백과 줄바꿈은 보존한다")
    fun textStripsOuterWhitespaceAndKeepsInner() {
        assertThat(InputNormalization.text("\t\n  첫 줄\n둘째  줄 \r\n")).isEqualTo("첫 줄\n둘째  줄")
    }

    @Test
    @DisplayName("텍스트는 NFC로 정규화해 분해된 한글과 결합 문자를 한 글자로 합친다")
    fun textNormalizesToNfc() {
        val decomposedHangul = "\u1100\u1161" // 초성 ㄱ + 중성 ㅏ
        val decomposedE = "e\u0301" // e + 결합 양음 부호

        assertThat(InputNormalization.text(decomposedHangul)).isEqualTo("\uAC00") // 가
        assertThat(InputNormalization.text(decomposedE)).isEqualTo("\u00E9") // é
        assertThat(InputNormalization.codePointLength(InputNormalization.text(decomposedE))).isEqualTo(1)
    }

    @Test
    @DisplayName("공백 판정은 plasurf-api의 strip()과 같아 줄바꿈 없는 공백(U+00A0)은 지우지 않고 EM SPACE는 지운다")
    fun textUsesJavaStripWhitespaceRule() {
        // Java String.strip()은 Character.isWhitespace 기준이라 U+00A0을 지우지 않는다. Kotlin trim()은 지운다.
        assertThat(InputNormalization.text("\u00A0이름\u00A0")).isEqualTo("\u00A0이름\u00A0")
        assertThat(InputNormalization.text("\u2003이름\u2003")).isEqualTo("이름")
    }

    @Test
    @DisplayName("길이는 코드 포인트 수로 세어 보충 문자는 1, 조합 이모지는 구성 코드 포인트 수만큼 센다")
    fun lengthCountsCodePoints() {
        val thumbsUp = "\uD83D\uDC4D" // 엄지 이모지(U+1F44D)
        val thumbsUpWithSkinTone = "\uD83D\uDC4D\uD83C\uDFFD" // 엄지 + 피부색 수정자

        assertThat(thumbsUp.length).isEqualTo(2)
        assertThat(InputNormalization.codePointLength(thumbsUp)).isEqualTo(1)
        assertThat(InputNormalization.codePointLength(thumbsUpWithSkinTone)).isEqualTo(2)
        assertThat(InputNormalization.codePointLength("가 나")).isEqualTo(3)
    }

    @Test
    @DisplayName("선택 텍스트는 정리한 결과가 비면 null로, 아니면 정리한 값으로 돌려준다")
    fun optionalTextBecomesNullWhenBlank() {
        assertThat(InputNormalization.optionalText(null)).isNull()
        assertThat(InputNormalization.optionalText(" \t\n ")).isNull()
        assertThat(InputNormalization.optionalText("  소개 ")).isEqualTo("소개")
    }

    @Test
    @DisplayName("비밀번호는 앞뒤 공백을 보존하고 NFC 정규화만 한다")
    fun passwordKeepsOuterWhitespace() {
        assertThat(InputNormalization.password("  e\u0301 비밀번호 ")).isEqualTo("  \u00E9 비밀번호 ")
    }

    @Test
    @DisplayName("널 문자와 짝이 없는 서로게이트는 저장할 수 없는 문자로 판정한다")
    fun detectsUnstorableCharacters() {
        assertThat(InputNormalization.hasUnstorableCharacter("이름\u0000")).isTrue()
        assertThat(InputNormalization.hasUnstorableCharacter("끝에 상위만 \uD83D")).isTrue() // 하위 서로게이트 없음
        assertThat(InputNormalization.hasUnstorableCharacter("\uD83D중간")).isTrue() // 상위 뒤에 일반 문자
        assertThat(InputNormalization.hasUnstorableCharacter("\uDC4D하위만")).isTrue() // 앞에 상위 없음
        assertThat(InputNormalization.hasUnstorableCharacter("\uDC4D\uD83D")).isTrue() // 순서가 뒤바뀐 쌍
    }

    @Test
    @DisplayName("이모지 같은 보충 평면 문자와 일반 텍스트는 저장할 수 있는 문자로 판정하고 입력을 바꾸지 않는다")
    fun allowsSupplementaryCharactersAndPlainText() {
        val thumbsUpWithSkinTone = "\uD83D\uDC4D\uD83C\uDFFD" // 엄지 + 피부색 수정자
        val raw = "관리자 메모 $thumbsUpWithSkinTone\n두 번째 줄"

        assertThat(InputNormalization.hasUnstorableCharacter(raw)).isFalse()
        assertThat(InputNormalization.hasUnstorableCharacter("")).isFalse()
        assertThat(raw).isEqualTo("관리자 메모 $thumbsUpWithSkinTone\n두 번째 줄")
    }

    @Test
    @DisplayName("이메일은 앞뒤 공백을 지우고 서버 로케일과 관계없이 소문자로 바꾼다")
    fun emailIsTrimmedAndLowercasedWithRootLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertThat(InputNormalization.email("  Admin.ID@Example.COM\n")).isEqualTo("admin.id@example.com")
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    @DisplayName("주소는 NFC로 바꾸고 유니코드 White_Space 구간을 일반 공백 한 칸으로 줄이며 앞뒤 공백을 지운다")
    fun normalizesAddress() {
        assertThat(InputNormalization.address("\u00a0서울\u0085\u3000중구\n")).isEqualTo("서울 중구")
        assertThat(InputNormalization.address(Normalizer.normalize("서울", Normalizer.Form.NFD))).isEqualTo("서울")
        assertThat(InputNormalization.address("\u001c서울")).isEqualTo("\u001c서울")
        assertThat(InputNormalization.address(" \u00a0 ")).isEmpty()
    }
}
