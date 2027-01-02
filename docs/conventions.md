# 코드 규칙

이 저장소의 구현 규칙이다. API 응답 형식과 입력 기준은 [API 공통 계약](../plasurf-docs/design/api/README.md)이 원본이고, 여기서는 그 계약을 코드로 옮기는 방식을 정한다.

## Kotlin과 코루틴

- 컨트롤러와 서비스는 `suspend` 함수로 작성한다. `Mono`·`Flux`는 Spring이나 라이브러리 경계에서만 다룬다.
- 블로킹 호출을 이벤트 루프에서 실행하지 않는다. Argon2id 해시처럼 CPU를 오래 쓰는 작업은 별도 디스패처에서 실행한다.
- 루트 패키지는 `com.plasurf.adminapi`다. 패키지명에 밑줄을 쓰지 않는다.

## 주석

- 주석과 KDoc은 한국어로 쓴다. 식별자(클래스·함수·변수 이름)는 영어로 둔다. 백엔드 형제 저장소 plasurf-api와 같은 규칙이다.
- 무엇을 하는지보다 왜 그렇게 했는지를 적는다. 코드만 읽어도 알 수 있는 내용은 적지 않는다.
- 일부러 다른 방법을 버렸다면 무엇을 버렸고 왜인지 적는다(예: 전역 base-path 대신 컨트롤러에만 접두를 붙인 이유).
- 근거가 plasurf-docs나 이 저장소 문서에 있으면 경로와 절을 적는다(예: `plasurf-docs design/api/admin.md "관리자 세션 응답 형식"`).
- KDoc 안에 `/*`를 쓰지 않는다. Kotlin은 주석 안의 `/*`를 중첩 주석의 시작으로 읽어 컴파일 오류가 난다. 경로는 `/api/ 아래`처럼 쓴다.

## 코드 스타일 (ktlint)

- ktlint 1.8.0의 `ktlint_official` 스타일을 따른다. 들여쓰기 공백 4칸, 줄 길이 140자이며 설정은 `.editorconfig`에 있다.
- `./gradlew ktlintCheck`로 검사하고 `./gradlew ktlintFormat`으로 자동 수정한다. `./gradlew check`에 검사가 포함된다.
- 규칙을 끄려면 `.editorconfig`에 이유와 함께 적는다. 파일 안의 `@Suppress("ktlint:...")`는 꼭 필요한 곳에만 쓴다.
- ktlint는 Gradle 플러그인이 아니라 CLI를 별도 JVM으로 실행한다. 플러그인은 이 빌드의 Kotlin 2.4와 충돌한다(`build.gradle.kts` 주석 참고).

## 헥사고날 계층

계층 구조와 의존 규칙은 [아키텍처](architecture.md#의존-규칙)를 따른다.

- 유스케이스 인터페이스 이름은 `<동사><대상>UseCase`(예: `SignInAdminUseCase`), 구현은 `<대상>Service`로 짓는다.
- 유스케이스 입력은 상태를 바꾸면 `...Command`(예: `SignInAdminCommand`), 조회면 `...Query`(예: `ListReportsQuery`)다. 출력은 `...Result`(예: `AdminSessionResult`)이고, 도메인 객체를 그대로 돌려줘도 되면 `Result`를 따로 만들지 않는다. `Command`·`Query`·`Result`는 `port/inbound`에 둔다.
- 아웃바운드 포트는 필요한 동작 기준으로 짓는다(예: `LoadAdminSessionPort`, `SendInvitationMailPort`). 어댑터는 `<기술><역할>Adapter`(예: `AdminSessionPersistenceAdapter`, `SesMailAdapter`)다.
- `shared`가 제공하는 바깥 의존(예: `TransactionPort`)도 같은 이름 규칙을 쓴다. 업무 도메인 서비스 입장에서는 자기 포트와 역할이 같기 때문이다. `shared`에서 `...Port`는 순수 부분의 인터페이스, `...Adapter`는 기술 이름 패키지에서 포트를 구현하는 클래스에만 붙인다([아키텍처](architecture.md#shared)).
- 도메인 객체는 불변 `data class`나 값 클래스로 만들고, 상태 변경은 새 객체를 반환하는 함수로 표현한다.

## API 계층 (inbound web 어댑터)

- 컨트롤러는 `@RestController`로 만들고 매핑에 `/api/v1`을 적지 않는다. `config/WebConfig.kt`가 모든 `@RestController`에 붙인다. 계약 문서의 경로(예: `GET /admins`)를 그대로 쓴다.
- DTO는 OpenAPI를 보고 직접 작성한다. [ADR 0001](decisions/0001-no-openapi-codegen.md) 이름은 OpenAPI 스키마 이름이 아니라 아래 규칙을 따른다. OpenAPI는 최상위 응답에 `...View`(예: `AdminSessionView`)를, 중첩 객체에 접미사 없는 이름(예: `AdminAccountRef`)을 쓰므로 코드와 이름이 다르다.
- 대응하는 OpenAPI 스키마를 KDoc에 적는다(예: `/** OpenAPI: AdminSessionView */`). OpenAPI에 이름 없이 인라인으로 정의된 객체는 위치를 적는다(예: `CurrentAdminView`에 `/** OpenAPI: AdminSessionView.admin */`).

  | 종류 | 이름 | 예 |
  |---|---|---|
  | 요청 본문 | `<동작><대상>Request` | `SignInAdminRequest`, `CreateModerationActionRequest` |
  | 최상위 응답 | `<대상>Response` | `AdminSessionResponse`, `ModerationActionResponse` |
  | 응답 안에만 들어가는 중첩 객체 | `<대상>View` | `InvitationDeliveryView`, `AdminRefView` |
  | 페이지 | `PageResponse<T>` | `PageResponse<ModerationActionResponse>` |

- `...Response`는 엔드포인트가 그대로 돌려주는 객체다. 페이지 항목이 단독 조회 응답과 같은 모양이면 같은 `Response`를 쓴다(예: 생성 응답과 목록 항목 모두 `ModerationActionResponse`).
- `...View`는 단독 응답이 되지 않는 부품이다. JSON 모양과 의미가 같으면 여러 응답에서 하나를 재사용한다(예: `InvitationDeliveryView`를 관리자 목록·상세·초대 재발급 응답이 함께 씀). 필드가 비슷해도 모양이 다르면 이름을 달리해 따로 만든다(예: 신고 미리보기의 `{ id, name }`은 `PlaceRefView`). 비슷하다는 이유로 큰 View를 억지로 공유하지 않는다.
- 최상위 응답끼리 필드가 겹치면 상속하지 않고 필드를 반복한다(예: `AdminAccountDetailResponse`는 `AdminAccountSummaryResponse`의 필드를 반복하고 `activatedAt`, `invitationIssuedBy`를 더한다). 계약의 JSON이 평평하기 때문이다. 겹치는 중첩 객체는 같은 View를 쓴다.
- 한 도메인에서만 쓰는 DTO는 그 도메인의 `adapter/inbound/web`에, 여러 도메인이 쓰는 DTO(`PageResponse`, 공통 View)는 `shared`의 해당 모듈 `web/` 패키지에 둔다(예: 오류 본문은 `shared/error/web`).
- `Request` → `Command`·`Query`, `Result` → `Response` 변환은 inbound web 어댑터에서 한다. `Request`·`Response`·`View`는 `application`과 `domain`에 들어가지 않는다.
- JSON 필드는 lowerCamelCase다. 선택 필드의 `null`과 생략은 계약에서 구분하는 경우가 있으므로 부분 수정 DTO에서 둘을 구분해 처리한다. [부분 갱신 규칙](../plasurf-docs/design/api/README.md#공통-형식)
- API 열거값은 소문자 카멜(`invited`, `restrictVisibility`), DB 값은 대문자 스네이크(`INVITED`)다. 변환은 inbound web 어댑터에서 한다.
- 식별자는 UUID, 시각은 `Instant`로 다루고 응답에서는 UTC ISO-8601 문자열로 내보낸다. 날짜만 있는 값은 `LocalDate`다.
- 목록은 `{ items, nextCursor }`를 반환한다. [페이지 조회](../plasurf-docs/design/api/README.md#페이지-조회)
  - `limit`는 문자열로 받아 `shared/page/PageLimit.parse`로 바꾼다(1~100, 기본 20, 그 밖은 `400 VALIDATION_FAILED`).
  - 커서는 API 개념이라 inbound web 어댑터에서 `shared/page/web/CursorCodec`으로 만들고 읽는다. 봉투 처리는 이 코덱 하나뿐이고, 목록마다 정렬 위치와 커서 `k`(문자열 필드) 사이의 변환 규칙 `CursorKey`만 둔다. 시각·ID는 `TimeIdCursorKey`, 시각·종류·ID는 `TimeKindIdCursorKey`이고, 도메인 타입의 정렬 위치는 그 도메인의 inbound web 어댑터에 둔다(예: `TaxonomyCursorKeys`). 코덱이 읽은 위치를 다시 필드로 만들어 같은지 보므로 규칙은 값을 읽기만 하면 된다. 유스케이스에는 정렬 위치(예: `TimeIdPosition`)만 넘기고, 유스케이스는 `limit + 1`건을 읽어 `PageSlice.of`로 다음 위치를 정한다.
  - 커서 범위(`CursorScope`)는 경로(경로 변수 값 포함), `limit`·`cursor`를 뺀 조회 조건(정리한 값), 현재 관리자 ID다. 하나라도 다르면 `400 INVALID_CURSOR`다.
  - 커서는 plasurf-api와 같은 base64url JSON `{ v, r, c, p, k }`이고 서명하지 않는다. 조작해도 자기 권한 밖을 읽을 수 없기 때문이다(페이지마다 권한을 다시 적용, 접근 주체 대조). 정렬 위치에 남에게 보이면 안 되는 값을 넣는 목록이 생기면 다시 판단한다. 커서 원문은 로그와 예외 메시지에 넣지 않는다.
  - 권한 검사는 대상 존재 확인보다 먼저 한다. 권한 없는 관리자에게 대상이 있는지가 `403`과 `404`의 차이로 드러나지 않게 한다.

## 인증과 요청 출처

- 모든 경로는 기본으로 관리자 세션이 필요하다. 세션 없이 여는 경로를 추가하면 `config/SecurityConfig.kt`의 경로 목록에 넣는다. 쿠키로 인증하지 않는 일회용 링크 경로만 `Origin` 검사에서 뺀다.
- 컨트롤러는 현재 관리자를 `@AuthenticationPrincipal admin: AuthenticatedAdmin`으로 받고, 유스케이스에 그대로 넘긴다. 세션 확인이 요청마다 계정 상태와 현재 역할을 새로 읽었으므로 다시 조회하지 않는다.
- 역할 판정은 유스케이스 첫머리에서 `admin.requirePermission(AdminPermission.MANAGE_ADMINS)`처럼 필요한 권한을 요구한다. 권한이 없으면 `403 FORBIDDEN`이다. 권한은 정책의 역할 표를 옮긴 `MANAGE_ADMINS`(OWNER·SUPERADMIN)와 `OPERATE`(SUPERADMIN)이고, 대상에 따라 달라지는 규칙(OWNER 계정 보호 등)은 유스케이스가 대상까지 보고 판정한다. Spring Security 권한(`hasRole`)은 쓰지 않는다.
- 보안 체인에 넣는 `WebFilter`는 빈(`@Component`)으로 만들지 않는다. WebFlux가 `WebFilter` 빈을 보안 체인 밖에도 등록해 두 번 돈다.
- 세션 토큰, 쿠키 값, 이메일이 든 객체는 `toString`에서 그 값을 뺀다(예: `AuthenticatedAdmin`). 보안 컨텍스트나 예외 메시지로 로그에 찍힐 수 있다.

## 계약 공백 표시

계약이 충돌하거나 비어 있어 임시로 구현한 코드에는 `// CONTRACT-GAP(#<번호>): <임시로 택한 동작>`을 남긴다. 번호는 이 저장소의 `contract-gap` 이슈다. 이슈 번호 없이 남기지 않는다. 절차는 [계약 차이와 공백](workflow.md#계약-차이와-공백)에 있다.

## 시각

- 현재 시각은 주입한 `java.time.Clock`에서 읽는다(`Instant.now(clock)` 등). `Instant.now()`, `LocalDateTime.now()` 같은 인자 없는 호출과 `System.currentTimeMillis()`를 쓰지 않는다. 만료 규칙을 테스트에서 경계값으로 검증하기 위해서다.
- DB에 저장하거나 저장한 값과 함께 내보낼 시각은 `shared/time`의 `clock.nowInMicros()`로 읽는다. `timestamptz`의 정밀도와 맞춰 저장 전후의 값이 같다. 조회 조건으로만 쓰는 시각은 `Instant.now(clock)`이어도 된다.
- `Clock` 빈은 `config/ClockConfig.kt`의 `Clock.systemUTC()` 하나다. 다른 곳에서 시스템 시계를 만들지 않는다.
- 테스트는 고정 시각 `Clock`(`Clock.fixed(...)`)을 생성자로 넘기거나 빈을 바꿔 쓴다.
- `ArchitectureTest`는 인자 없는 `now()`·`System.currentTimeMillis()` 호출과 `ClockConfig` 밖의 시스템 시계 생성을 검사한다. `nowInMicros()`를 썼는지는 검사하지 않으므로 리뷰에서 본다.

## 입력 검증

계약의 공통 입력 기준은 `shared/input/InputNormalization`으로만 처리한다. 기능마다 직접 `trim()`, `lowercase()`, `length`를 쓰지 않는다.

| 입력 | 함수 | 처리 |
|---|---|---|
| 일반 텍스트(필수) | `InputNormalization.text` | 앞뒤 공백(탭·줄바꿈 포함) 제거 → NFC. 내부 공백과 줄바꿈 보존 |
| 일반 텍스트(선택) | `InputNormalization.optionalText` | `text`와 같고, 결과가 비면 `null`(미입력) |
| 장소명 비교 | `InputNormalization.withoutSpaces` | 유니코드 `White_Space` 문자를 모두 제거. 비교에만 쓰고 저장하지 않음 |
| 비밀번호 | `InputNormalization.password` | 앞뒤 공백 보존, NFC만 |
| 이메일 | `InputNormalization.email` | 앞뒤 공백 제거, `Locale.ROOT` 소문자. NFC 없음 |
| 길이 | `InputNormalization.codePointLength` | 코드 포인트 수. `String.length`(UTF-16 단위)를 쓰지 않는다 |
| 저장할 수 없는 문자 | `InputNormalization.hasUnstorableCharacter` | 널 문자(U+0000), 짝이 없는 서로게이트가 있으면 `true`. 입력을 바꾸지 않는다 |

- 공백 판정은 plasurf-api(Java `String.strip()`)와 같은 `Character.isWhitespace` 기준이다. Kotlin `trim()`은 줄바꿈 없는 공백(U+00A0)까지 지워 결과가 달라진다.
- 문자열 입력(비밀번호·이메일 포함)은 정리하기 전에 `hasUnstorableCharacter`로 검사하고, 걸리면 바꾸거나 지우지 않고 입력 오류로 응답한다. 기본은 `400 VALIDATION_FAILED`이고 계약이 다른 코드를 정하면 그 코드를 쓴다(plasurf-docs `policies/product-policy.md` "공통 입력 기준"). 이모지 같은 보충 평면 문자는 허용한다.
- 정규화한 값을 저장하고, 정규화한 값으로 길이를 검사한다. 필드별 한도와 오류 코드(`TOO_LONG`, `REQUIRED` 등)는 각 기능이 계약 값으로 정한다.
- 문자열 필드에는 JSON 문자열만 받는다. 숫자·불리언을 문자열로 바꿔 주는 Jackson 기본 동작은 `config/JacksonConfig.kt`가 전역으로 끈다. 필드마다 따로 걸지 않는다.
- 필수 값 누락과 타입 오류는 `400 VALIDATION_FAILED`, 업무 규칙 위반은 API별 오류 코드(예: `MODERATION_INVALID`)를 쓴다. `VALIDATION_FAILED`는 `ValidationFailedException`으로 던진다.
- 필드별 오류 코드가 있는 요청 본문은 `JsonNode`로 받아 `shared/input/web/RequestBodyErrors`로 읽는다. 형식 오류가 값 오류보다 먼저라는 규칙을 여기서 한 번만 정한다([요청 형식과 필드 값 검증](../plasurf-docs/design/api/README.md#요청-형식과-필드-값-검증)).

## 오류 응답

- 오류 본문은 `{ code, message, fieldErrors?, details?, requestId }`다. `requestId`는 `X-Request-Id` 헤더와 같은 값이다.
- 오류는 도메인 예외로 던지고 공통 핸들러 한 곳에서 HTTP 응답으로 바꾼다. 컨트롤러에서 `ResponseEntity`로 오류를 직접 만들지 않는다.
- 기능 코드는 `ResponseStatusException`을 던지지 않는다. 공통 처리기가 상태만 보고 공통 코드로 바꾸므로 계약의 오류 코드가 사라진다. 이 규칙은 `ArchitectureTest`가 `shared` 밖에서 검사한다.
- 업무 오류는 `shared/error`의 `DomainException`(또는 그 하위 클래스)으로 던진다. 담는 것은 종류(`ErrorKind`), 계약의 오류 코드, 고정 문구, 계약에 정해진 `fieldErrors`·`details`, 시도 제한이면 `retryAfter`다. HTTP 상태는 담지 않는다.

  | `ErrorKind` | 상태 |
  |---|---|
  | `INVALID` | 400 |
  | `UNAUTHENTICATED` | 401 |
  | `FORBIDDEN` | 403 |
  | `NOT_FOUND` | 404 |
  | `CONFLICT` | 409 |
  | `RATE_LIMITED` | 429 (`Retry-After`는 초 단위 올림) |
  | `UNAVAILABLE` | 503 |

- `shared/error/web`의 `ApiErrorHandler`가 업무 예외, 라우팅·입력 오류(404·405·406·415, 본문 해석 실패), 예상하지 못한 예외를 바꾸고, 보안 필터의 인증 실패와 접근 거절은 `SessionUnavailableEntryPoint`·`ForbiddenAccessDeniedHandler`가 맡는다. 셋 다 `ErrorResponseWriter`로 쓰므로 본문, `X-Request-Id`, `Cache-Control: private, no-store`가 같다.
- 기능별 오류가 없을 때 쓰는 공통 코드는 `CommonError`에 모은다. 값은 계약의 상태별 공통 코드다(`VALIDATION_FAILED`, `SESSION_UNAVAILABLE`, `FORBIDDEN`, `NOT_FOUND`, `METHOD_NOT_ALLOWED`, `NOT_ACCEPTABLE`, `UNSUPPORTED_MEDIA_TYPE`, `SERVICE_UNAVAILABLE`, `INTERNAL_ERROR`). [오류와 재시도](../plasurf-docs/design/api/README.md#오류와-재시도) 같은 상태에 API별 코드가 정해져 있으면(예: `404 LINK_INVALID`) 그 값을 `DomainException`으로 던진다.
- `405`는 `Allow` 헤더가 필수다. 공통 처리기가 프레임워크 예외의 헤더를 그대로 옮긴다.
- 프레임워크 단계의 입력 오류(본문 해석 실패, 필수 값 누락, 타입 불일치)는 `fieldErrors` 없이 `400 VALIDATION_FAILED`로 응답한다. 필드별 코드는 계약에 정해진 업무 검증에서만 보낸다.
- 문구(`message`)는 서버가 정하는 표시 문구이고 "~습니다"로 쓴다. 웹은 `code`로 분기한다.
- `message`와 로그에 내부 원인(SQL, 스택, 외부 서비스 응답)을 노출하지 않는다.

## 트랜잭션과 동시성

- 트랜잭션 경계는 유스케이스(서비스) 함수에 둔다. 서비스는 `shared/persistence/TransactionPort`의 `inTransaction { ... }`으로만 경계를 연다. 블록이 정상으로 끝나면 커밋, 예외면 롤백한다. 이미 열린 트랜잭션 안에서 부르면 바깥 트랜잭션에 합류한다.
- 구현은 `ExposedTransactionAdapter`(Exposed `suspendTransaction`) 하나다. Spring `@Transactional`은 쓰지 않는다. 경계가 두 곳에 생기기 때문이다.
- 각 도메인의 persistence 어댑터는 이 트랜잭션 안에서 Exposed DSL을 쓴다. 격리 수준은 어댑터가 READ COMMITTED로 명시한다(PostgreSQL 기본값과 같지만 설정에 기대지 않음). 필요한 흐름은 `SELECT ... FOR UPDATE`로 행을 잠근다.
- 외부 호출(메일, 지오코딩, 스토리지)은 트랜잭션 밖에서 한다.
  - 메일은 `shared/mail/SendMailPort`로 보낸다. 늘 제한 시간(`plasurf.mail.send-timeout`, 5초) 안에 `ACCEPTED`·`FAILED`·`UNKNOWN` 중 하나로 돌아오고 예외를 던지지 않는다. `UNKNOWN`은 실제로 접수됐을 수 있으므로 자동으로 다시 보내지 않는다. 문구와 링크는 메일을 보내는 도메인이 만든다.
- 상태를 확인한 뒤 바꾸는 흐름(초대 수락, 링크 소비, 역할 변경)은 대상 행을 잠그고 같은 트랜잭션에서 다시 확인한다.
  - 권한 판정이 행위자 자신의 역할에 기대는 변경(역할 변경 등)은 행위자 계정 행도 함께 잠그고 역할을 다시 읽는다. 세션 확인은 잠금 전에 끝나므로, 그 사이 역할을 잃은 관리자를 막으려면 잠근 뒤 판정해야 한다. 여러 계정 행은 ID 오름차순으로 잠가 교착을 막는다.
- 감사 대상 변경은 `audit` 도메인의 `RecordAuditEventUseCase`를 같은 트랜잭션 안에서 불러 함께 커밋한다. 실제로 상태가 바뀐 경우에만 부르고, 이메일·비밀번호·토큰·IP·증빙 원문·조치 근거 원문은 담지 않는다(종류별 details 타입에 자리가 없다).

## 로그

- 로그 메시지는 한국어로 쓴다(예: `log.warn("장소 {} 의 행정구역을 저장하지 못했다", id, e)`). 값은 자리표시자(`{}`)로 넘긴다.
- 요청 ID와 추적 ID는 로그에 저절로 붙는다. 문장에 적지 않는다. `suspend` 컨트롤러와 거기서 부르는 코루틴은 따로 할 일이 없고, 그 밖에서는 이어 줘야 한다.
  - 필터처럼 `mono(...)`로 여는 코루틴에는 `exchange.requestLogContext()`를 넘긴다.
  - 새 스레드나 응답 뒤에 도는 작업에는 로그 값(MDC)을 함께 넘긴다(예: `TimeLimitedMailSender`, `AdminPasswordResetMailer`).
- MDC에 값을 넣어도 로그에 나오지 않는다. 필드를 늘리려면 `shared/log/logback/CloudLoggingFormatter`에 적는다. 아래 "남기지 않는 것"은 필드에도 적용한다.
- 남기지 않는 것: 비밀번호, 토큰, 쿠키 값, 이메일, 신고 증빙 원문. 필요하면 ID만 남긴다.

## 테스트

- 테스트 함수를 식 본문(`fun x() = runBlocking { ... }`)으로 쓰면 반환 타입이 `Unit`이 아니게 될 수 있고, JUnit은 그런 메서드를 실행하지 않고 넘어간다. `runBlocking<Unit>`처럼 `Unit`을 밝히거나 블록 본문으로 쓴다. `runTest`는 `Unit`을 돌려줘 괜찮다. `ArchitectureTest`가 테스트 메서드의 반환 타입을 검사한다.
- 테스트 함수 이름은 영어 lowerCamelCase로 짓고, `@DisplayName`에 무엇을 확인하는지 한국어 문장으로 쓴다. 백틱 함수 이름은 쓰지 않는다. plasurf-api와 같은 규칙이다.

  ```kotlin
  @Test
  @DisplayName("관리자 인증을 구현하기 전에는 업무 API 요청을 막고 X-Request-Id를 반환한다")
  fun adminEndpointsAreClosedUntilAuthentication() { ... }
  ```

- 계약을 검증하는 테스트는 계약의 상태 코드·오류 코드·처리 조건을 기대값으로 삼고, 테스트 위에 근거 문서를 주석으로 적는다(예: `// plasurf-docs design/api/admin.md#관리자-로그인`).
- 도메인과 유스케이스는 아웃바운드 포트를 가짜 구현으로 바꿔 DB 없이 테스트한다.
- DB가 필요한 테스트는 `src/test/.../support/PostgresTestDatabase`를 쓴다. `@SpringBootTest` 클래스의 `@DynamicPropertySource`에서 `PostgresTestDatabase.registerR2dbc(registry)`를 부르면, 테스트 JVM에서 한 번 띄운 PostgreSQL 18.7(plasurf-infra 마이그레이션 적용)에 연결된다. 동시성·롤백이 중요한 흐름은 실제 DB로 검증한다.
- 테스트의 앱은 운영과 같은 `plasurf_admin` 역할로 접속한다. 권한이 모자라면 테스트가 실패하므로, 필요한 권한은 `plasurf-infra`에 먼저 추가한다. 회원 콘텐츠처럼 이 역할이 쓸 수 없는 데이터는 픽스처가 테이블 소유자(`PostgresTestDatabase.owner`)로 준비한다. 확인하려는 운영 코드에는 `owner`를 넘기지 않는다.
- DB 테스트는 컨테이너를 함께 쓰므로 서로의 데이터에 기대지 않는다. 고유한 ID·코드로 데이터를 만들고 그 값으로만 확인한다.
- 테스트에만 필요한 비밀값(예: 로그인 제한 HMAC 키)은 `src/test/resources/config/application.yaml`에 둔다. Spring Boot가 `application.yaml`과 함께 읽고 이쪽을 우선한다. 실제 키를 넣지 않는다.
- 로그인 테스트는 접속 출처 집계가 테스트끼리 섞이지 않도록 테스트마다 다른 `X-Forwarded-For`를 보낸다.
- 관리자 계정은 테스트 픽스처로 DB에 직접 넣는다. 활성 `OWNER`처럼 DB 전체에 하나뿐인 상태를 바꾸는 테스트는 `PostgresTestDatabase.isolated(이름)`로 데이터베이스를 따로 만든다.
- 테스트의 Exposed 테이블 정의는 확인에 필요한 열만 테스트 안에 둘 수 있다. 실제 테이블 정의는 각 도메인의 persistence 어댑터에 둔다.
