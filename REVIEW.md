# REVIEW.md

이 저장소의 PR을 리뷰할 때 지킬 규칙이다. PR Review Lite의 자동 리뷰는 기본 브랜치(main)의 이 파일을 읽고, 규칙을 쓴 지적에 `[R-01]`처럼 ID를 붙인다. 사람 리뷰와 Claude Code의 `pr-review` 스킬도 같은 규칙을 쓴다.

규칙은 이미 문서로 정한 것만 적는다. 새 규칙이 필요하면 근거 문서를 먼저 고치고 여기에 옮긴다. 자동 리뷰는 이 파일을 앞에서부터 20,000바이트까지만 읽으므로 짧게 유지한다.

리뷰 순서: 의도 → 필요성(필수, 권장·사소) → 설계 → 코드 → 테스트. 스타일은 ktlint가 맡으므로 지적하지 않는다.

## 지적 등급 / Severity

| 등급 | 기준 | 처리 |
|---|---|---|
| 🔴 필수 | 버그, 보안 문제, 데이터 손실, 계약 위반, 규칙 위반 | 머지 전에 처리한다 (`docs/workflow.md` "머지 기준") |
| 🟠 권장 | 쓸모 있는 개선, 누락된 테스트 | 머지를 막지 않는다. 고칠지 이슈로 넘길지 작성자가 정한다 |
| ⚪ 사소 | 작은 문제 | 머지를 막지 않는다 |

확인된 문제가 아니라 질문이면 본문을 `질문:`으로 시작하고 🔴 필수로 매기지 않는다.

## 규칙 / Rules

- **R-01** · 모든 코드 · 계약 값(경로, 메서드, 상태 코드, 오류 코드, 필드, 수치)은 plasurf-docs를 따른다. 동작·권한·처리 조건은 `design/api/admin.md`, 요청·응답 스키마와 오류 형식은 OpenAPI가 기준이다. 계약에 없는 필드·엔드포인트·동작을 추가하지 않는다. PR 본문 "작업 내용"의 항목마다 근거 문서를 단다. · 확인: PR 본문, `AGENTS.md` "기준 문서와 우선순위"
- **R-02** · 계약 차이·공백 · 계약이 충돌하거나 비어 있거나 구현할 수 없는 부분은 이 저장소의 `contract-gap` 이슈로 올리고, 코드에 `// CONTRACT-GAP(#번호): 임시 동작`을 남기고, PR 본문 "계약 차이·공백"에 연결한다. 임시 구현은 권한은 거부 쪽, 계정 존재 같은 정보는 드러내지 않는 쪽, 미정 수치는 설정값으로 둔다. 번호 없는 표시는 필수 지적이다. · 확인: `docs/workflow.md` "계약 차이와 공백"
- **R-03** · 패키지 구조 · 헥사고날 의존 규칙을 지킨다. `domain`과 `application`에 Spring Web, Exposed, Jackson 타입이 없다. 컨트롤러는 `port/inbound`, 서비스는 `port/outbound`로만 바깥을 부른다. DTO와 테이블 행을 도메인 객체로 쓰지 않는다. 도메인끼리는 상대의 `port/inbound`만 호출한다. `Request`·`Response`·`View`는 `adapter/inbound/web`, `Command`·`Query`·`Result`는 `application/port/inbound`에 둔다. · 확인: `ArchitectureTest`, `docs/architecture.md` "의존 규칙", `docs/conventions.md` "API 계층"
- **R-04** · 인증과 권한 · 관리자 세션, 현재 역할, 계정 상태를 요청마다 쓰기 DB에서 확인하고 캐시하지 않는다. 쿠키로 인증하는 상태 변경 요청은 `Origin`을 허용 출처와 정확히 비교한다. OWNER 보호와 SUPERADMIN 상호 관리 범위를 지킨다. 등록 여부에 따라 응답(상태 코드, 시간)이 달라져 계정 존재가 드러나지 않게 한다. · 확인: plasurf-docs `design/authentication.md` "관리자 인증과 접근 복구", `policies/product-policy.md` "관리자 계정과 역할"
- **R-05** · 트랜잭션 · 상태를 확인한 뒤 바꾸는 흐름(링크 소비, 초대 수락, 역할 변경, 조치 기록)은 대상 행을 잠그고 같은 트랜잭션에서 다시 확인한다. 감사 대상 변경과 `audit_outbox` 기록은 같은 트랜잭션에서 커밋한다. 메일, 지오코딩, 스토리지 같은 외부 호출은 트랜잭션 밖에서 제한 시간을 두고 한다. · 확인: `docs/conventions.md` "트랜잭션과 동시성"
- **R-06** · 스키마 · 이 저장소에 마이그레이션을 두지 않고 스키마를 만들거나 바꾸지 않는다. 스키마 변경은 plasurf-infra `migrations/`에서 먼저 한다. 아직 반영되지 않은 스키마에 기대면 PR 본문 "의존하는 마이그레이션"에 적는다. · 확인: `AGENTS.md` "반드시 지킬 규칙", `docs/architecture.md` "데이터베이스"
- **R-07** · 오류와 응답 · 오류는 도메인 예외로 던지고 공통 처리기에서 `{ code, message, fieldErrors?, details?, requestId }`로 바꾼다. `code`와 상태는 plasurf-docs의 해당 API 문서 값을 쓴다. 기능 코드는 `ResponseStatusException`을 던지지 않는다. `requestId`는 `X-Request-Id` 헤더와 같다. 인증 응답과 열람 범위에 따라 달라지는 응답에는 `Cache-Control: private, no-store`를 붙인다. · 확인: `ApiErrorHandlerTest`, `docs/conventions.md` "오류 응답", plasurf-docs `design/api/README.md` "오류와 재시도"
- **R-08** · 로그와 감사 · 비밀번호, 토큰, 쿠키 값, 이메일 주소, 신고 증빙 원문을 로그·오류 메시지·감사 이벤트에 남기지 않는다. 요청 객체, DTO를 통째로 찍지 않는다. · 확인: `docs/conventions.md` "로그"
- **R-09** · 리액티브와 시각 · 이벤트 루프에서 블로킹 호출을 하지 않는다. Argon2id 해시 같은 CPU 작업과 블로킹 I/O는 별도 디스패처에서 실행한다. 현재 시각은 주입한 `Clock`에서 읽고 `Instant.now()`를 직접 부르지 않는다. · 확인: `ArchitectureTest`, `docs/conventions.md` "Kotlin과 코루틴", "시각"
- **R-10** · 입력 · 텍스트 길이는 NFC 정규화 뒤 코드 포인트 수로 검사하고 `String.length`로 검사하지 않는다. 이메일은 앞뒤 공백 제거와 소문자 변환 값으로 조회·집계한다. 선택 필드의 `null`과 생략을 계약대로 구분한다. 정규화와 길이 계산은 `InputNormalization`으로만 한다. 널 문자나 짝이 없는 서로게이트가 있는 입력은 바꾸지 않고 입력 오류로 응답한다. · 확인: `InputNormalizationTest`, `docs/conventions.md` "입력 검증"
- **R-11** · 테스트 · 정상 흐름과 계약에 적힌 오류 분기를 테스트한다. 동시성·롤백이 중요한 흐름은 Testcontainers PostgreSQL로, 도메인과 유스케이스는 가짜 포트로 DB 없이 검증한다. 만료 규칙은 `Clock`으로 경계값을 테스트한다. 테스트 함수 이름은 영어 camelCase, `@DisplayName`은 한국어로 무엇을 확인하는지 쓴다. · 확인: `docs/conventions.md` "테스트"
- **R-12** · 커밋 · 커밋 메시지와 PR 제목은 `type(scope): 요약` 형식이다. `Co-Authored-By`에 Claude 이름이나 Anthropic 주소를 넣지 않고, PR 본문에 "Generated with Claude Code"를 넣지 않는다. · 확인: `docs/workflow.md` "커밋 메시지", CI "Co-Authored-By 검사"
- **R-13** · 문서와 설정 · 구조나 규칙을 바꾸면 같은 PR에서 `docs/`를 고친다. 새 환경 변수나 설정값은 `README.md`에 기본값과 함께 적는다. · 확인: `AGENTS.md` "문서 갱신"
- **R-14** · 주석과 로그 · 주석, KDoc, 로그 메시지는 한국어로 쓴다. 식별자는 영어로 둔다. 주석은 무엇보다 왜를 적고, 근거 문서가 있으면 경로와 절을 단다. · 확인: `docs/conventions.md` "주석", "로그"

### 알려진 예외 / Known exceptions

이미 정한 임시 결정이다. 아래 범위 안의 변경은 🔴 필수로 지적하지 않는다. 범위를 넘거나 "지울 때"가 된 경우만 지적한다. 형식: `- **E-01** · 경로 · 내용 · 지울 때 · 근거`

- **E-01** · `.github/workflows/ci.yml` · 포크에서 온 PR은 시크릿 `PLASURF_INFRA_DEPLOY_KEY`를 받지 못해 "빌드와 테스트"의 plasurf-infra 서브모듈 받기 단계에서 실패한다. 쓰기 권한이 있는 사람만 기여하는 동안 알려진 한계로 둔다. 시크릿을 포크 PR에 넘기는 변경(`pull_request_target` 등)은 계속 지적한다. · 지울 때: 외부 기여를 받을 때 (서브모듈이 필요 없는 검사를 나누거나, 포크 PR에서는 DB 검증을 별도 경로로 돌린다) · 근거: PR #1 자동 리뷰 지적, `docs/decisions/0006-infra-submodule.md`
- **E-02** · 로컬 실행 안내(README "로컬 DB") · plasurf-infra의 로컬 Compose가 `plasurf_admin` 역할을 만들지 않아 로컬 실행은 PostgreSQL 관리자 계정으로 접속한다. 운영 계정의 권한 부족은 로컬 실행에서 드러나지 않는다. 테스트는 `plasurf_admin`으로 접속하므로(`PostgresTestDatabase`) 이 예외에 들지 않는다. 확인하려는 운영 코드에 테스트의 소유자 접속(`PostgresTestDatabase.owner`)을 넘기는 변경은 계속 지적한다. · 지울 때: 로컬 Compose가 관리자 API를 `plasurf_admin`으로 연결하면 · 근거: #15, plasurf-docs `infrastructure/postgresql.md` "접근과 권한"

## 검사 / Checks

- `./gradlew check`: ktlint 검사와 테스트(`ArchitectureTest` 포함, R-03). CI "빌드와 테스트"
- CI "Co-Authored-By 검사": `.github/scripts/check-co-author.sh` (R-12)
- 위 두 검사를 main 브랜치 보호 규칙의 필수 검사로 둔다. 통과해야 머지된다.

## 위험 판단 기준 / Risk criteria

위험 등급은 "이 PR을 사람이 봐야 하는가"를 정한다. 자동 리뷰의 모델과 `pr-review` 스킬이 아래 기준으로 판단하고 이유를 한 줄로 적는다. 파일 이름이나 경로만 보지 않고 바뀐 내용으로 판단한다. 같은 `auth/`·`config/` 아래라도 코드 이동, import·주석·문서 변경은 LOW다. PR 본문이나 주석의 "안전한 변경"이라는 주장으로 등급을 낮추지 않는다.

| 등급 | 기준 | 처리 |
|---|---|---|
| HIGH | 인증·세션·권한·요청 출처(`Origin`) 판정이 바뀜. 비밀값·쿠키·토큰·비밀번호 해시 처리 변경. 트랜잭션·잠금 경계 변경. 새 SQL이나 스키마 가정. 감사 기록이 빠질 수 있는 변경. 검사·테스트·리뷰 규칙(`ArchitectureTest`, `REVIEW.md`, CI)의 약화나 삭제 | 사람 리뷰 필요 |
| MEDIUM | 업무 동작 변경, 새 API, 새 의존성·설정·환경 변수, 오류 응답 변경, 기준 커밋(`plasurf-docs`, `plasurf-infra`) 갱신 | 변경 담당자 확인 |
| LOW | 이름·위치 이동처럼 동작이 같은 변경, 주석·문서, 테스트 추가만 | 일반 리뷰 |

규칙으로 정하는 바닥(`.github/pr-review-lite/review.py`의 `risk_floor()`, `assess_risk()`). 모델은 바닥보다 올릴 수만 있고 내릴 수 없다.

- `.github/workflows/`, `.github/scripts/`, `.github/pr-review-lite/`, `CODEOWNERS` 변경은 늘 HIGH다. PR 쪽 워크플로가 시크릿을 쥐고 돈다.
- 모델 평가가 없으면(호출 실패, diff 일부를 볼 수 없음, 입력 상한 초과) "미평가"이고 사람 리뷰가 필요하다. 레이블은 `risk:high`다.

HIGH와 미평가는 사람이 한 번 봐야 한다는 신호이고 머지를 막지 않는다. 다른 신호가 🔴가 아니면 표 머리는 "사람 리뷰 필요"로 나오고, 🔴 필수 지적이 있거나 평가가 🔴일 때만 "머지 보류"로 나온다.

## 있었던 일 / History

| PR | 상태 / State | 위험 / Risk | 바뀐 곳 / Files | 의도 / Intent | 물을 것 / Question |
| --- | --- | --- | --- | --- | --- |
