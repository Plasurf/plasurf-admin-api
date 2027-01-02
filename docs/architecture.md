# 아키텍처

이 저장소의 코드 구조와 요청 처리 흐름을 정리한다. 서비스 사이의 경계와 저장소 선택은 [시스템 아키텍처](../plasurf-docs/design/system-architecture.md)를 따른다.

헥사고날 아키텍처(포트와 어댑터)를 쓴다. 업무 규칙은 Spring, Exposed, HTTP를 모르는 안쪽에 두고, 바깥 기술은 포트를 구현하는 어댑터로 붙인다. [ADR 0003](decisions/0003-hexagonal-architecture.md)

## 패키지 구조

도메인 단위로 먼저 나누고, 각 도메인 안을 `adapter`·`application`·`domain` 세 패키지로 나눈다. 여러 도메인이 함께 쓰는 `shared`는 업무 도메인이 아니어서 계층 대신 기능 모듈로 나눈다([shared](#shared), [ADR 0007](decisions/0007-shared-modules.md)). 루트 패키지는 `com.plasurf.adminapi`다.

```
com.plasurf.adminapi
├── AdminApiApplication.kt
├── config/                      Spring 빈 조립(보안, DB, 어댑터 연결)
├── shared/                      여러 도메인이 함께 쓰는 기능 모듈 (아래 "shared")
│   ├── error/                   DomainException·ErrorKind·FieldError, web/에 공통 오류 처리
│   ├── input/                   공통 입력 정규화
│   ├── persistence/             TransactionPort, exposed/에 구현
│   ├── web/                     요청 ID·Origin 필터, API 기본 경로
│   ├── page/                    커서 페이지, web/에 커서 만들기·읽기
│   ├── token/                   이메일 일회용 링크 토큰 형식과 해시(발급 account, 확인 auth)
│   ├── mail/                    메일 발송 포트·제한 시간 발송기, smtp/에 SMTP, resend/에 Resend 발송
│   └── auth/                    인증된 관리자·역할·권한 검사 (소유: auth)
└── <도메인>/                    auth, audit, account, dashboard, moderation, place, taxonomy
    ├── domain/                  엔티티, 값 객체, 도메인 규칙
    ├── application/
    │   ├── port/
    │   │   ├── inbound/         유스케이스 인터페이스와 명령·결과 타입
    │   │   └── outbound/        저장소·외부 서비스 인터페이스
    │   └── service/             유스케이스 구현
    └── adapter/
        ├── inbound/web/         컨트롤러, 요청·응답 DTO
        ├── inbound/cli/         웹 서버 없이 한 번 실행하는 명령([ADR 0008](decisions/0008-one-off-commands.md))
        └── outbound/
            ├── persistence/     Exposed 테이블·쿼리
            └── <외부 서비스>/   mail(Resend), geocoding(SGIS), storage(GCS)
```

Kotlin에서 `in`은 예약어라 패키지명에 `inbound`·`outbound`를 쓴다.

| 도메인 | 범위 |
|---|---|
| `auth` | 관리자 로그인·로그아웃·세션, 초대 수락, 비밀번호 재설정, 링크 사전 확인 |
| `audit` | 보안 감사 이벤트 기록(`audit_outbox`). 다른 도메인이 `port/inbound`의 `RecordAuditEventUseCase`를 자기 트랜잭션 안에서 부른다 |
| `account` | 관리자 목록·상세·초대·역할 부여·해제·역할 이력 |
| `dashboard` | 홈 운영 요약 |
| `moderation` | 신고·증빙 조회, 노출 제한·해제 |
| `place` | 장소 검색·등록·수정, 공용 사진 업로드 |
| `taxonomy` | 카테고리·레이블 |

## 의존 규칙

```mermaid
flowchart LR
    inweb["adapter/inbound/web"] --> portin["port/inbound"]
    svc["application/service"] -. 구현 .-> portin
    svc --> portout["port/outbound"]
    svc --> domain["domain"]
    outpers["adapter/outbound/*"] -. 구현 .-> portout
    outpers --> domain
```

- `domain`은 다른 계층과 프레임워크에 의존하지 않는다. Kotlin 표준 라이브러리만 쓴다.
- `application`은 `domain`과 자기 포트에만 의존한다. Spring 어노테이션은 서비스 빈 등록(`@Service`)까지만 허용한다. Exposed, WebFlux, Jackson 타입을 쓰지 않는다.
- 어댑터는 포트를 통해서만 안쪽과 만난다. 컨트롤러는 서비스 구현이 아니라 `port/inbound`의 유스케이스에 의존한다.
- 요청·응답 DTO와 Exposed 테이블 행을 도메인 객체로 쓰지 않는다. 변환은 어댑터에서 한다.
- 도메인끼리는 상대 도메인의 `port/inbound`만 호출한다. 다른 도메인의 `domain` 내부나 어댑터를 직접 쓰지 않는다.
- 업무 도메인의 `domain`·`application`은 `shared`의 순수 부분(기술 이름 패키지 밖)만 쓴다. 어댑터와 `config`는 `shared` 어디든 쓸 수 있다.
- 위 규칙과 DTO 위치·이름 규칙은 `ArchitectureTest`(ArchUnit)가 `./gradlew check`에서 검사한다. 검사하는 것: `domain`의 프레임워크·바깥 계층 의존, `application`의 어댑터·인프라 의존(Spring은 stereotype만 허용), inbound 어댑터의 서비스 구현·outbound 직접 사용, 도메인 사이의 `port/inbound` 외 의존, `shared`의 도메인 의존, `shared` 규칙(아래), `Request`·`Response`·`View`와 `Command`·`Query`·`Result`의 위치, 최상위 패키지 순환, 테스트 메서드 반환 타입. `config`는 빈을 조립하므로 도메인 사이 규칙에서 뺀다.
- 트랜잭션 경계는 유스케이스(서비스) 단위다. 서비스는 `shared/persistence`의 `TransactionPort`로 경계를 열고, 구현은 `shared/persistence/exposed`가 Exposed `suspendTransaction`으로 맡는다.

## shared

`shared`에는 업무 규칙이 없다. 헥사고날 계층으로 나누면 기능이 흩어져(예외는 `domain`, 처리기는 `adapter`) 기능 모듈로 나누고, 프레임워크 코드는 모듈 안의 기술 이름 패키지에만 둔다. [ADR 0007](decisions/0007-shared-modules.md)

| 모듈 | 순수 부분 | 기술 이름 패키지 |
|---|---|---|
| `error` | `DomainException`, `ErrorKind`, `FieldError`, `ValidationFailedException`(`VALIDATION_FAILED`) | `web/`: `ApiErrorHandler`, `ErrorResponseWriter`, `CommonError`, `ErrorResponse`·`FieldErrorView`, 보안 401·403 응답 |
| `input` | `InputNormalization`, `canonicalUuidOf`(표준형 UUID) | `web/`: `RequestBodyErrors`(요청 본문의 형식 오류와 값 오류 모음) |
| `persistence` | `TransactionPort` | `exposed/`: `ExposedTransactionAdapter`, `CodePointOrder`(코드 포인트 순 정렬 식). `micrometer/`: `MeasuredConnectionFactory`(연결을 얻기까지 걸린 시간과 시간 초과 횟수) |
| `log` | `RequestLogFields`(로그에 붙이는 값의 이름) | `logback/`: `CloudLoggingFormatter`(Cloud Logging이 읽는 한 줄 JSON) |
| `web` | 없음 | 모듈 전체: `RequestIdFilter`, `RequestLogContext`(요청 ID와 추적 ID를 코루틴의 로그에 붙임), `OriginVerificationFilter`, `ApiPaths`, `PRIVATE_NO_STORE`(응답 `Cache-Control`) |
| `time` | `Clock.nowInMicros`(DB 정밀도의 현재 시각), `Instant.toUtcOffset`(`timestamptz`에 쓸 값) | 없음 |
| `token` | `RandomToken`(형식·해시. 세션 토큰도 쓴다), `OneTimeToken`, `IssuedOneTimeToken` | 없음 |
| `mail` | `SendMailPort`, `MailMessage`, `MailDeliveryStatus`, `MailTransport`, `TimeLimitedMailSender`(발송 대기 제한), `MailMetricsPort`. 메일 없이 접수로 답하는 발송기는 운영 코드에 두지 않는다 | `smtp/`: `SmtpMailTransport`(로컬), `resend/`: `ResendMailTransport`(운영). 둘 다 접수·실패·미확인을 판정한다. 어느 발송기를 쓸지는 `config/MailConfig`. `micrometer/`: `MailMetricsAdapter`(메일 지표) |
| `storage` | 없음 | `gcs/`: `CloudStorageUrlSigner`(Cloud Storage HMAC 키로 V4 서명 URL 계산). `CloudStorageAccountUrlSigner`(서비스 계정의 RSA 서명으로 계산). `iam/`: `IamBlobSigner`(IAM `signBlob` 호출). 버킷·유효시간·포트는 쓰는 도메인이 정한다 |
| `metrics` | 없음 | `google/`: `GoogleMetricsSender`(OTLP 지표를 Google Telemetry API로 전송) |
| `google` | 없음 | `metadata/`: `MetadataAccessToken`(메타데이터 서버에서 실행 계정의 액세스 토큰을 받는다) |
| `page` | `PageLimit`, `PageSlice`, `TimeIdPosition`, `TimeKindIdPosition`(종류가 다른 대상을 모은 목록), `CursorKey`(정렬 위치 ↔ 커서 `k`)와 `TimeIdCursorKey`·`TimeKindIdCursorKey`, `CursorScope`, `InvalidCursorException` | `web/`: `CursorCodec`(커서 봉투 만들기·읽기, 모든 목록이 하나를 쓴다), `PageResponse` |
| `auth` (소유: auth) | `AuthenticatedAdmin`, `AdminRole`, `AdminPermission`(권한 검사) | 없음 |

- 프레임워크(Spring, Exposed, Jackson, R2DBC, Reactor, Jakarta Mail, Micrometer, Logback)는 기술 이름 패키지 가운데 `web`, `exposed`, `smtp`, `resend`, `iam`, `metadata`, `micrometer`, `logback`, `metrics/google`에서만 쓴다. `gcs`는 JDK만 쓴다. 새 기술을 들이면 기술 이름 패키지를 만들고 `ArchitectureTest`의 `SHARED_TECH_PACKAGES`에, 프레임워크도 쓰면 `SHARED_FRAMEWORK_PACKAGES`에 더한다.
- 업무 도메인의 `domain`·`application`은 기술 이름 패키지를 쓰지 않는다.
- `...Port`는 업무 도메인 서비스가 바깥에 닿으려고 의존하는 인터페이스이고 순수 부분에 둔다. `...Adapter`는 그 포트를 구현하고 기술 이름 패키지에 둔다. 업무 도메인의 포트·어댑터와 같은 뜻이다. 포트와 무관한 프레임워크 코드(`ApiErrorHandler`, `RequestIdFilter`)는 역할 이름만 쓴다.
- `shared`는 업무 도메인에 의존하지 않고, 모듈끼리 순환하지 않는다(`error/web` → `web`은 허용).
- 여러 도메인이 쓰는 업무 개념을 어디에 둘지는 쓰는 계층으로 정한다.
  - 다른 도메인의 `application`에서만 쓰면 소유 도메인의 `port/inbound`로 내준다. 예: 감사 이벤트 기록은 `audit` 도메인의 `RecordAuditEventUseCase`와 명령·details 타입.
  - 다른 도메인의 `domain` 계층까지 필요하면 `shared`에 소유 도메인을 밝힌 모듈로 둔다. `domain` 계층은 다른 도메인을 참조할 수 없어서다. 예: `shared/auth`의 `AdminRole`(`account`의 OWNER 보호 규칙이 쓴다)과 그와 묶인 `AuthenticatedAdmin`·권한 검사.
  - `shared`의 업무 개념 모듈에는 하류가 실제로 쓰는 작고 안정된 것만 넣는다. 세션·토큰·로그인 제한처럼 소유 도메인 안에서만 쓰는 것은 소유 도메인에 둔다.

## 현재 구성

| 파일 | 역할 |
|---|---|
| `AdminApiApplication.kt` | Spring Boot 진입점 |
| `config/DatabaseConfig.kt` | Spring의 R2DBC `ConnectionFactory`(연결 풀)로 Exposed `R2dbcDatabase` 빈 생성. 트랜잭션 자동 재시도 끔. 풀로 감싼 연결에서는 Exposed가 드라이버를 알아내지 못해 `postgresql`을 직접 지정 |
| `config/MetricsConfig.kt` | 지표 전송을 켰을 때만 Spring Boot의 OTLP 전송기를 `GoogleMetricsSender`로 바꾼다. 보낼 지표 이름, 간격, 리소스 속성은 `application.yaml`의 `management`에 있고, 거기 적지 않은 지표는 만들지 않는다 |
| `config/ClockConfig.kt` | 현재 시각의 유일한 출처인 `Clock.systemUTC()` 빈 |
| `config/WebConfig.kt` | 모든 `@RestController`를 `/api/v1` 아래로 매핑. 상태 확인(`/actuator/health`)에는 붙이지 않아 로드밸런서 경로(`/api/` 아래) 밖에 남김 |
| `config/SecurityConfig.kt` | 보안 필터 순서(요청 출처 확인 → 세션 확인 → 인가)와 세션 없이 여는 경로(상태 확인, 로그인, 일회용 링크 경로). 나머지는 관리자 세션 필요. Spring CSRF·기본 로그인·로그아웃·HTTP Basic·WebSession 보안 컨텍스트 끔. 인증 실패와 접근 거절을 공통 오류 본문으로 응답 |
| `config/AdminSecurityProperties.kt` | `plasurf.security.allowed-origin`. 브라우저 `Origin` 직렬화 형식이 아니면 시작할 때 실패 |
| `shared/web/OriginVerificationFilter.kt` | `GET`·`HEAD`·`OPTIONS`·`TRACE`가 아닌 요청의 `Origin`을 허용 출처와 문자열로 비교. 일회용 링크 경로는 제외. 없거나 다르거나 여러 개면 `403` |
| `auth/` | 관리자 로그인(`SignInAdminUseCase`), 세션 확인(`AuthenticateAdminUseCase`), 로그아웃(`SignOutAdminUseCase`). 쿠키 필터(`AdminSessionAuthenticationFilter`)가 세션 확인 유스케이스를 불러 보안 컨텍스트에 `AuthenticatedAdmin`을 넣고, 컨트롤러는 `@AuthenticationPrincipal`로 받는다. 세션 토큰은 32바이트 base64url이고 DB에는 SHA-256만 저장. 비밀번호는 `adapter/outbound/crypto`의 Argon2id(plasurf-api와 같은 구현·매개변수)로 `Dispatchers.Default`에서 확인 |
| `auth/` 로그인 실패 제한 | 로그인은 동시 로그인 자리(`LoginConcurrencyLimiter`)를 얻은 뒤 한 트랜잭션에서 이메일·출처 advisory lock → 차단 확인 → Argon2id 검증 → 실패 기록이나 `ACCOUNT` 집계 삭제를 한다. 집계(`login_throttles`의 `ADMIN` 행)는 `LoginThrottlePersistenceAdapter`의 `INSERT ... ON CONFLICT DO UPDATE` 한 문장으로 누적하고, 이 문장이 새 차단의 시작을 알려 주면 커밋한 뒤 `LoginMetricsPort`로 센다. 키는 `HmacLoginThrottleKeyAdapter`의 HMAC이다. 출처는 `SourceAddress`가 `X-Forwarded-For` 끝에서 두 번째 값으로 정한다 |
| `account/` 조회 | 관리자 목록·상세·역할 이력(`ListAdminAccountsUseCase`, `GetAdminAccountUseCase`, `ListAdminRoleAssignmentsUseCase`). 모두 `MANAGE_ADMINS` 권한을 대상 확인보다 먼저 본다. 목록은 한 페이지를 읽은 뒤 역할·초대 링크·관리자 참조를 ID 묶음으로 한 번씩 읽는다. `admin_accounts` 등은 `account` 자기 Exposed 정의로 읽는다(auth와 공유하지 않음) |
| `account/` 역할 부여·해제 | `GrantAdminRoleUseCase`, `RevokeAdminRoleUseCase`. 대상 범위 규칙은 `account/domain/AdminRoleChangeRules`(순수)에 둔다. 서비스는 행위자와 대상 계정 행을 ID 순서로 잠그고 둘의 역할을 다시 읽어 판정한 뒤, 역할 행·초대 링크 폐기·감사 이벤트를 한 트랜잭션에서 쓴다 |
| `account/` 초대·재발급 | `InviteAdminUseCase`, `ReissueAdminInvitationUseCase`(`AdminInvitationService`). 첫 트랜잭션에서 행위자(와 대상) 행을 잠그고 계정·역할·미활성 링크·`PENDING`·감사 이벤트를 쓰고, `InvitationSender`가 트랜잭션 밖에서 `InvitationMailPort`(→ `SendMailPort`)로 보내고 시도 저장부터 5초까지만 기다린 뒤(시한이 이미 지났으면 보내지 않고 `FAILED`), 두 번째 트랜잭션에서 대상·발급자 행을 잠그고 `AdminInvitationRules.settle`(최근 시도·계정 상태·발급자 권한·확인 시한)대로 링크 활성화와 발송 결과를 쓴다. 최초 비밀번호 해시는 auth의 `HashPasswordUseCase` |
| `account/` 최초 OWNER 발급 | `IssueFirstOwnerUseCase`(`FirstOwnerIssuanceService`). `issue-first-owner` 명령이 `adapter/inbound/cli/FirstOwnerCli`로 부른다. 발급끼리 권고 잠금으로 줄 세우고 계정 행을 잠근 뒤 `FirstOwnerRules`(재실행 규칙)로 할 일을 정한다. 발송과 반영은 초대와 같은 `InvitationSender`이고, 부여자·발급자가 없어 발급자 권한 확인을 생략한다 |
| `auth/` 링크 사전 확인·초대 수락 | `ValidateAdminLinkUseCase`(`AdminLinkValidationService`), `AcceptAdminInvitationUseCase`(`AdminInvitationAcceptanceService`). 링크 찾기와 사용 가능 확인은 `AdminLinkFinder`가 초대와 재설정을 함께 맡는다. 토큰은 `shared/token/OneTimeToken`으로 형식을 보고 SHA-256으로 찾는다. 수락은 링크 확인 → 비밀번호 정책(`AdminPasswordPolicy`, 차단 목록 `password-blocklist.txt`) → 해시(트랜잭션 밖) → 대상·발급자 계정 행을 잠그고 `InvitationLinkRules.usable`로 다시 확인 → 비밀번호·`ACTIVE`·링크 소비·다른 미사용 초대 링크 폐기·`ADMIN_ACTIVATED`를 한 트랜잭션에서 쓴다 |
| `auth/` 비밀번호 재설정 요청 | `RequestAdminPasswordResetUseCase`(`AdminPasswordResetRequestService`). 한 트랜잭션에서 출처 advisory lock → 60분 집계 확인 → 기록, 이메일도 같은 순서로 한다. 출처 한도를 넘으면 `429`, 이메일 한도를 넘으면 출처 기록만 커밋하고 발송을 생략한다. 두 경우 모두 `plasurf.mail.rate_limited`를 센다. 집계 키는 `HmacPasswordResetRequestKeyAdapter`(전용 키, `config/PasswordResetConfig.kt`). 계정 조회·링크 발급·발송은 응답 시간으로 계정 존재가 드러나지 않게 `AdminPasswordResetMailer`가 백그라운드에서 하고 응답은 기다리지 않는다. 작업자 2개가 각자 크기 50인 대기열을 처리하고, 같은 이메일은 같은 작업자가 순서대로 맡으며(인스턴스 하나 안에서만. 인스턴스끼리는 순서를 맞추지 않는다), 대기열이 차면 계정 조회 전에 버린다. 앱이 끝날 때 하던 발송을 6초까지 기다린다 |
| `auth/` 비밀번호 재설정 | `ResetAdminPasswordUseCase`(`AdminPasswordResetService`). 초대 수락과 같은 순서로, 계정 행을 잠근 트랜잭션에서 비밀번호 저장·링크 소비·모든 세션 폐기·`ADMIN_PASSWORD_RESET`을 쓴다. 로그인은 비밀번호 검증 뒤 같은 계정 행을 잠가 비밀번호가 그대로인지 다시 보므로(`LoadAdminCredentialPort.lockUnchanged`) 재설정과 겹쳐도 옛 비밀번호의 세션이 남지 않는다 |
| `place/` 조회 | `SearchPlacesUseCase`, `GetPlaceUseCase`(`PlaceQueryService`). 모두 `OPERATE` 권한을 대상 확인보다 먼저 본다. 검색은 이름과 도로명주소를 NFC로 바꿔 `strpos`로 비교한다. 이름은 공백을 모두 지우고(`ContainsPlaceName`), 도로명주소는 내부 공백을 그대로 둔다(`ContainsText`). 이름 비교 규칙을 바꾸면 `PlaceQueryController`의 `NAME_RULE`을 올려 이전 커서를 거절한다. 정렬과 커서는 `COLLATE "C"` 이름과 ID다. 사진 URL은 `SignPlacePhotoUrlsPort`로 서명한다. 구현은 Cloud Storage HMAC 키로 서버에서 계산하는 `CloudStoragePlacePhotoUrlAdapter`이고, 키를 설정하지 않았으면 사진이 연결된 장소에서만 실패한다(`UnavailablePlacePhotoUrlAdapter`, `config/PlacePhotoStorageConfig`) |
| `place/` 등록·수정 | `CreatePlaceUseCase`, `UpdatePlaceUseCase`(`PlaceWriteService`). 본문 형식과 필드별 검사는 `adapter/inbound/web/PlaceInput`, 여러 필드나 현재 시각을 함께 보는 규칙은 `domain/PlaceChangeRules`, 저장된 값과 함께 보는 규칙(영업 상태 확인 정보, 개업일, 대표·비활성 분류)은 `domain/PlaceEditing`. 앞의 둘은 장소를 찾기 전에 검사한다. 수정은 장소 행을 잠근 뒤 버전을 비교하고, 바뀐 값이 있을 때만 버전을 올린다. 새로 부여하는 분류 행은 공유 잠금으로 잡아 비활성화와 엇갈리지 않게 한다. 응답의 사진 URL은 같은 트랜잭션에서 서명해, 서명하지 못하면 저장도 되돌린다. `photos`를 보내면 배열 전체로 사진을 바꾼다. 새 사진은 업로드 행을 잠가 확인한 뒤 객체 키를 `place_photos`로 옮기고(`SavePlacePhotosPort`), 빠진 사진의 파일은 같은 트랜잭션에서 `media_deletion_jobs`에 등록한다. 좌표가 새로 정해지면 그 시각을 `admin_location_changed_at`에 함께 저장하고(SGIS 배치가 먼저 조회할 장소), 커밋한 뒤 `PlaceRegionConfirmation`이 `FindRegionPort`(`SgisRegionAdapter`, 최대 3초)로 행정구역을 확인하고, 좌표가 그대로일 때만 편집 버전을 유지한 채 저장한다. 확인하지 못하면 비워 두고, 재시도는 plasurf-infra의 SGIS 배치가 맡는다. 인증 정보가 없으면 조회하지 않는다(`config/SgisConfig`) |
| `place/` 사진 업로드 | `IssuePlacePhotoUploadUseCase`, `GetPlacePhotoUploadUseCase`(`PlacePhotoUploadService`). 파일은 받지 않고 10분짜리 업로드 주소만 `IssuePlacePhotoUploadUrlPort`로 발급한다. 브라우저가 저장소에 직접 올리고, 변환과 상태 변경은 회원 API 저장소의 이미지 처리기가 한다. 객체 키는 `PlacePhotoUpload`에서만 만든다. 상태는 업로드를 시작한 관리자에게만 보인다 |
| `taxonomy/` 카테고리·레이블 | `List`·`Create`·`UpdatePlaceCategoryUseCase`, `List`·`Create`·`UpdatePlaceLabelUseCase`. 모두 `OPERATE` 권한을 대상 확인보다 먼저 본다. 코드 형식과 아이콘·레이블 타입 허용 목록은 `taxonomy/domain`, 필드별 오류(`VALIDATION_FAILED`·`TAXONOMY_INVALID`) 판정은 `adapter/inbound/web/TaxonomyInput`. 등록은 `ON CONFLICT DO NOTHING`으로 동시 등록도 `409`, 카테고리 비활성화는 행을 잠그고 대표 연결을 다시 센다. 코드 정렬은 `COLLATE "C"`(코드 포인트 순). 커서 정렬 위치 규칙은 `adapter/inbound/web/TaxonomyCursorKeys` |
| `moderation/` 노출 제한·해제 기록 | `RecordModerationActionUseCase`(`ModerationActionService`). 근거 정규화와 연결 가능한 신고 판정은 `ModerationActionRules`(순수). 한 트랜잭션에서 대상 종류·ID별 advisory lock → 근거 신고 공유 잠금과 보관 확인 → 제한은 대상 행을 `FOR SHARE`로 잠그고 삭제·활성 제한을 확인(글·리뷰는 소유 프로필을 `FOR KEY SHARE`로 먼저 잠근다), 해제는 대상 프로필을 `FOR KEY SHARE`로 잠근 뒤 원래 제한을 확인(회원 API의 프로필 삭제와 같은 순서라 교착하지 않는다) → 조치·원래 제한 종료(종료 + 90일 보관)·근거 연결·감사 이벤트를 쓴다(`ModerationActionWriteAdapter`) |
| `moderation/` 신고 증빙 조회 | `GetReportSnapshotUseCase`(`ModerationQueryService`). 보관 중인 신고가 하나라도 참조하는 증빙만 읽고(`ModerationSql.retainedReports`), 아니면 `404`. `payload`(jsonb)는 `SnapshotPayload`가 schemaVersion 1로 해석하고, 모르는 버전·형식은 서버 오류다. 객체 키·버전은 도메인(`SnapshotPhoto`)에만 두고 응답에는 열람 경로만 넣는다(`ReportSnapshotPersistenceAdapter`, `ReportSnapshotResponse`) |
| `moderation/` 증빙 사진 열람 | `GetEvidencePhotoUrlUseCase`(`ModerationQueryService`). 증빙 조회와 같은 조건으로 증빙을 읽고, 그 증빙에 없는 사진은 `404`다. `SignEvidencePhotoUrlPort`가 2분짜리 서명 URL을 발급하고 컨트롤러가 `302`로 보낸다. 구현은 `CloudStorageEvidencePhotoUrlAdapter`이고 저장된 객체 버전만 열리게 서명한다. 증빙 전용 서비스 계정으로 IAM `signBlob`을 호출해 서명하며(최대 5초), 서명 계정이 없으면 사진 열람만 실패한다(`config/EvidenceStorageConfig`) |
| `config/LoginThrottleConfig.kt` | 로그인 실패 제한 수치·동시 로그인 수(`plasurf.login-throttle.*`)와 HMAC 키로 빈을 만든다 |
| `config/JacksonConfig.kt` | 문자열 필드에 JSON 숫자·불리언이 오면 자동 변환하지 않고 `400 VALIDATION_FAILED`로 거절 |
| `shared/web/RequestIdFilter.kt` | 가장 먼저 실행되는 필터. 요청마다 UUID를 발급해 `X-Request-Id` 응답 헤더와 exchange 속성(`plasurf.requestId`)에 넣고, 추적 ID와 함께 이 요청의 로그에 붙인다 |
| `shared/persistence/TransactionPort.kt`, `shared/persistence/exposed/ExposedTransactionAdapter.kt` | 유스케이스의 트랜잭션 경계(포트)와 Exposed `suspendTransaction` 구현 |
| `shared/input/InputNormalization.kt` | 공통 입력 기준(앞뒤 공백 제거, NFC, 코드 포인트 길이, 이메일 정규화) |
| `shared/error/DomainException.kt` 외 | 업무 오류 예외와 `ErrorKind`, `FieldError`. HTTP를 모른다. 공통 오류는 `ValidationFailedException`, `ServiceUnavailableException` |
| `shared/error/web/ApiErrorHandler.kt` 외 | 공통 오류 처리. `ApiErrorHandler`(예외 → 오류 본문), `SessionUnavailableEntryPoint`·`ForbiddenAccessDeniedHandler`(보안 필터 401·403), `ErrorResponseWriter`(본문·헤더 작성), `CommonError`(공통 코드), `ErrorResponse`·`FieldErrorView`(본문) |
| `resources/application.yaml` | DB 연결·풀, 포트, 상태 확인, 허용 출처(`plasurf.security.allowed-origin`), 로그 형식 설정 |

만료된 `login_throttles` 행은 `plasurf-infra`의 worker가 주기적으로 지운다. 지우기 전까지는 행이 남아 있으므로, 실패 누적 SQL이 만료된 행을 정리된 것과 같게 다룬다.

## 요청 처리 흐름

```mermaid
flowchart LR
    req([요청]) --> rid[RequestIdFilter<br/>요청 ID 발급]
    rid --> sec[Security 필터<br/>세션·Origin 확인]
    sec --> ctl[inbound web 어댑터<br/>DTO 변환·형식 검증]
    ctl --> uc[유스케이스<br/>업무 규칙·역할·트랜잭션]
    uc --> out[outbound 어댑터]
    out --> db[(PostgreSQL)]
    out --> ext[Resend · SGIS · GCS]
```

- 요청 출처 확인이 세션 확인보다 먼저다. 출처가 틀린 변경 요청은 세션과 관계없이 `403`이고 DB를 조회하지 않는다. [쿠키와 요청 출처 검증](../plasurf-docs/infrastructure/deployment.md#쿠키와-요청-출처-검증)
- 세션 확인은 매 요청 `admin_sessions`, 계정 상태, 현재 역할을 쓰기 DB에서 읽고 한 트랜잭션에서 유휴 만료를 늦춘다. 실패하면 익명으로 넘겨, 세션이 필요한 경로는 인가 단계가 `401 SESSION_UNAVAILABLE`로 막고 로그인처럼 세션 없이 여는 경로는 오래된 쿠키가 있어도 처리된다. [관리자 인증](../plasurf-docs/design/authentication.md#관리자-인증과-접근-복구)
- 역할 판정은 보안 설정이 아니라 각 유스케이스가 `AuthenticatedAdmin.roles`로 한다.
- 감사 대상 변경은 업무 변경과 `audit_outbox` 기록을 한 트랜잭션에 넣는다. 외부 전송은 `plasurf-infra`의 worker가 맡는다. [감사 이벤트 전송](../plasurf-docs/design/data-lifecycle.md#감사-이벤트-전송)
- 도메인 예외는 `shared/error/web`의 공통 핸들러가 [공통 오류 형식](../plasurf-docs/design/api/README.md#오류와-재시도)으로 바꾼다.

## 데이터베이스

- 스키마는 `plasurf-infra` 저장소의 Flyway 마이그레이션이 관리한다. 이 저장소는 서브모듈 `plasurf-infra/migrations/sql`을 읽어 테이블 정의와 DB 테스트의 기준으로 삼고, 테이블을 만들거나 바꾸지 않는다. [ADR 0006](decisions/0006-infra-submodule.md)
- Exposed 테이블 정의는 각 도메인의 `adapter/outbound/persistence`에 두고 마이그레이션 결과와 일치시킨다. 테이블을 쓰는 어댑터 테스트가 `PostgresTestDatabase`(마이그레이션을 적용한 실제 DB)로 돌기 때문에 정의가 어긋나면 그 테스트가 실패한다.
- 트랜잭션은 `TransactionPort`(포트)와 `ExposedTransactionAdapter`(구현)로 관리한다. Spring 트랜잭션은 쓰지 않는다.
- 모든 연결에 시간 제한을 건다(`config/DatabaseTimeoutConfig.kt`). 운영의 연결은 인스턴스당 4개라, 제한이 없으면 풀리지 않는 잠금 하나가 관계없는 요청까지 막는다.
  - 잠금 대기 3초: 연결을 얻는 시한(5초)보다 짧게 두어, 연결을 기다리던 요청이 실패하기 전에 연결이 풀릴 수 있게 한다.
  - 문장 실행 10초: 관리자 요청에는 넉넉하고, `plasurf-infra` worker의 30초보다 짧다. Exposed가 문장마다 이 제한을 다시 정하므로 `config/DatabaseConfig.kt`에도 같은 값을 넣는다.
  - 트랜잭션을 연 채 멈춤 30초: 앱이 멈춰 잠금을 쥐고 있으면 DB가 연결을 끊는다.
  - 연결, 잠금, 문장의 시한을 넘기면 `ExposedTransactionAdapter`가 `ServiceUnavailableException`으로 바꿔 `503 SERVICE_UNAVAILABLE`로 답한다.
- admin-api 전용 DB 계정의 쓰기 범위는 [PostgreSQL 접근과 권한](../plasurf-docs/infrastructure/postgresql.md#접근과-권한)을 따른다.

## 외부 연동

| 대상 | 용도 | 어댑터 위치 | 기준 |
|---|---|---|---|
| Resend | 초대·비밀번호 재설정 메일 | 문구는 `auth`, `account`의 `adapter/outbound/mail`, 발송은 `shared/mail/resend` | [이메일 발송](../plasurf-docs/infrastructure/deployment.md#이메일-발송--resend) |
| SGIS | 장소 좌표의 행정구역 조회 | `place/adapter/outbound/geocoding` | [외부 서비스 연동](../plasurf-docs/design/external-integrations.md#장소-행정구역-조회) |
| Cloud Storage | 공용 장소 사진 업로드 URL, 증빙 사진 서명 URL | `place`, `moderation`의 `adapter/outbound/storage` | [객체 저장소](../plasurf-docs/infrastructure/deployment.md#객체-저장소--cloud-storage) |
| Google Telemetry API | 운영 지표(60초마다, 종료할 때 한 번 더) | `shared/metrics/google` | [앱에서 보내는 지표](../plasurf-docs/infrastructure/operations.md#앱에서-보내는-지표) |

외부 호출은 DB 트랜잭션 밖에서 제한 시간을 두고 수행한다.

## 컨테이너 이미지

`Dockerfile`은 두 단계로 빌드한다. JDK 이미지에서 `bootJar`를 만들고 Spring Boot 레이어(`dependencies` → `spring-boot-loader` → `snapshot-dependencies` → `application`)로 풀어, JRE 이미지에 root가 아닌 `app` 사용자로 실행한다. 포트는 Cloud Run이 주는 `PORT`를 쓰고 기본값은 8080이다. 이미지 빌드에서는 테스트와 ktlint를 실행하지 않으므로 CI에서 `./gradlew check`를 먼저 돌린다.

### 이미지 업로드

`main`에 병합된 커밋의 CI가 성공하면 `.github/workflows/image.yml`이 그 커밋으로 이미지를 빌드해 Artifact Registry에 `admin-api:<전체 커밋 SHA>`로 올린다. 배포는 [태그로 따로](deployment.md) 한다. 기준은 `plasurf-docs/infrastructure/operations.md`의 "배포와 롤백"이다.

- digest는 그 커밋의 커밋 상태 `이미지 digest`에 기록한다. 태그는 바뀔 수 있으므로 배포에는 digest를 쓴다.
- 같은 커밋의 이미지가 이미 있으면 다시 만들지 않고 그 digest를 기록한다.
- GCP 키를 저장하지 않고 GitHub OIDC로 인증한다. `main`에서 실행된 `image.yml`만 업로드 계정을 쓸 수 있으므로, 파일 이름을 바꾸면 `plasurf-infra`의 허용 목록도 바꾼다.

저장소의 Actions 설정에 아래 값이 필요하다. 비밀값은 `plasurf-infra`의 `terraform output github_actions`에서 받는다. 키는 아니지만 프로젝트 ID가 공개 로그에 찍히지 않게 비밀값으로 둔다.

| 종류 | 이름 | 값 |
|---|---|---|
| 비밀값 | `GCP_WORKLOAD_IDENTITY_PROVIDER` | GitHub 인증 공급자 |
| 비밀값 | `GCP_IMAGE_PUSH_ACCOUNT` | 이미지 업로드 계정 |
| 비밀값 | `GCP_IMAGE_REPOSITORY` | 이미지 저장소 주소 |
| 변수 | `GCP_IMAGE_PUSH` | `true`면 이미지를 올린다. 등록하기 전에는 건너뛴다 |
