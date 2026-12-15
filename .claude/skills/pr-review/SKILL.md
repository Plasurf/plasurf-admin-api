---
name: pr-review
description: plasurf-admin-api의 PR이나 로컬 브랜치를 REVIEW.md 규칙으로 리뷰할 때 쓴다. "PR 리뷰해줘", "#3 봐줘", "머지해도 돼?", "이 브랜치 리뷰", PR 올리기 전 자체 점검 같은 요청이면 사용한다. 의도, 필요성, 설계, 코드, 테스트 순서로 보고 위험 등급과 🟢🟠🔴 표를 낸다. PR 본문을 쓰는 일에는 pr-write를 쓴다.
---

# PR 리뷰

사람의 시간은 의도와 설계에 쓴다. 줄 단위 지적은 짧게, 규칙 ID와 함께 남긴다. 자동 리뷰(PR Review Lite)는 diff만 보므로, 이 스킬은 plasurf-docs 계약을 직접 읽어 계약 일치(R-01, R-02)를 확인하는 데 시간을 쓴다.

## 순서

1. **대상 준비.** PR 번호면 `gh pr view N --json title,body,headRefName,baseRefName,files`와 `git fetch origin pull/N/head:pr-N`으로 받는다. 로컬 브랜치면 `origin/main...HEAD`를 본다. `REVIEW.md`를 처음부터 끝까지 읽는다.
2. **의도.** PR 본문의 "의도"와 diff가 맞는지 본다. 로컬 브랜치라 본문이 없으면 커밋 메시지로 본다.
   - 분명하고 diff와 맞으면 🟢
   - 비었거나 불분명하면 🟠. 작성자에게 의도를 다시 적어 달라고 요청하는 문장을 리뷰에 넣는다
   - 본문과 diff가 어긋나면 🔴
3. **필요성.** 지적을 🔴 필수(버그, 보안, 데이터 손실, 계약·규칙 위반)와 🟠 권장·⚪ 사소로 나눈다.
4. **계약.** "작업 내용"의 근거 문서를 `plasurf-docs/`에서 열어 경로, 상태 코드, 오류 코드, 필드, `null`과 생략 구분이 맞는지 본다(R-01). 서브모듈 포인터가 바뀌었으면 `git -C plasurf-docs diff <이전>..<새>`로 바뀐 계약에 걸리는 기존 코드도 본다. 계약 차이·공백이 있으면 `CONTRACT-GAP(#번호)` 표시와 이슈 연결을 확인한다(R-02). 이미 있는 이슈는 `gh issue list --label contract-gap --state all`로 찾는다.
5. **설계.** `REVIEW.md` 규칙(R-03 헥사고날 의존, R-04 인증과 권한, R-05 트랜잭션, R-06 스키마 경계 등)과 맞는지 본다. 반창고 코드를 찾는다: 원인을 고치지 않고 예외를 삼키거나, 특정 값만 피해 가는 분기를 덧붙이거나, 실패를 기본값으로 덮는 코드.
6. **코드.** 바뀐 줄에서 놓친 조건과 버그를 찾는다. 지적은 다섯 개 이내, 규칙을 쓴 지적은 본문을 `[R-05]`처럼 시작한다. 질문이면 `질문:`으로 시작하고 필수로 매기지 않는다. 형식과 문법은 지적하지 않는다. `REVIEW.md` "알려진 예외" 범위 안의 변경은 필수로 지적하지 않는다.
7. **테스트.** PR의 테스트 계획 명령을 다시 돌린다. 기본은 `./gradlew check`. 바뀐 규칙에 맞는 테스트가 있는지, 버그 수정이면 먼저 실패하는 테스트가 있는지 본다(R-11).
8. **의도 점검 네 칸.** 짧게 적는다.
   - 확인한 것 (known known)
   - 모른다는 것을 아는 것, 확인할 목록 (known unknown)
   - 관행이라 안 적었을 수 있는 것 (unknown known): 예: 감사 이벤트, 로그 금지 값, Origin 검증
   - 놓쳤을 수 있는 것 (unknown unknown): 위험 등급 HIGH에 해당하는 변경인데 테스트가 없는 곳
9. **표 만들기.** 리뷰를 JSON으로 `build/pr-review/review.json`에 쓴다. 모양은 `intent`, `architecture`(문자열), `risk`(`grade`: high, medium, low와 `reason_ko`, `reason_en`), `assessments.intent|architecture|tests`(`grade`: green, orange, red와 `reason_ko`, `reason_en`), `comments`(`path`, `line`, `severity`: blocking, suggestion, minor, `body`)다. `risk`는 `REVIEW.md` "위험 판단 기준"으로 바뀐 내용을 보고 정한다. 경로 이름만으로 정하지 않는다. 그다음 스크립트로 표를 만든다. 스크립트가 CI·리뷰 실행 경로 바닥(늘 HIGH)을 적용하고, `risk`가 없으면 미평가로 표시한다:
   `python3 -I .github/pr-review-lite/review.py local . --base origin/main --head HEAD --review-json build/pr-review/review.json --markdown`
   PR 번호를 볼 때는 `--head pr-N`을 쓴다.
10. **보고.** 표 전체, 🔴 필수와 🟠 권장·⚪ 사소, 네 칸 점검을 보여 준다. 표의 위험 등급이 HIGH나 미평가면 "사람 리뷰 필요"라고 적는다. 이슈가 없는 계약 차이·공백은 맞는 이슈 템플릿(`.github/ISSUE_TEMPLATE/`)과 함께 적는다.

## 완료 기준

- 위험 등급과 그 이유, 스크립트가 낸 🟢🟠🔴 표가 있다.
- 모든 지적이 🔴 필수 또는 🟠 권장·⚪ 사소로 나뉘어 있다.
- 계약을 plasurf-docs에서 직접 확인했는지, 확인하지 못했다면 그 이유가 적혀 있다.
- 테스트를 실제로 돌렸는지와 결과가 적혀 있다.

## 하지 말 것

- 사용자 승인 없이 GitHub에 리뷰나 코멘트를 게시하거나, 라벨을 붙이거나, 머지하지 않는다.
- 돌리지 않은 테스트를 돌렸다고 쓰지 않는다. CI 상태를 추정해서 쓰지 않는다. 위험 등급은 기준과 근거 없이 낮추지 않는다.
- 문서에 없는 규칙으로 막지 않는다. 필요하면 "REVIEW.md에 없는 제안"으로 따로 적는다.
- `plasurf-docs/` 안의 파일을 수정하지 않는다.
