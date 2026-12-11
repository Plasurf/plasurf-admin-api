# 아키텍처

이 저장소의 코드 구조와 요청 처리 흐름을 정리한다. 서비스 사이의 경계와 저장소 선택은 [시스템 아키텍처](../plasurf-docs/design/system-architecture.md)를 따른다.

헥사고날 아키텍처(포트와 어댑터)를 쓴다. 업무 규칙은 Spring, Exposed, HTTP를 모르는 안쪽에 두고, 바깥 기술은 포트를 구현하는 어댑터로 붙인다. [ADR 0003](decisions/0003-hexagonal-architecture.md)

## 패키지 구조

도메인 단위로 먼저 나누고, 각 도메인 안을 `adapter`·`application`·`domain` 세 패키지로 나눈다. 루트 패키지는 `com.plasurf.adminapi`다.

```
com.plasurf.adminapi
├── AdminApiApplication.kt
├── config/                      Spring 빈 조립(보안, DB, 어댑터 연결)
├── shared/                      여러 도메인이 함께 쓰는 코드
│   ├── domain/                  공통 값 객체·도메인 예외
│   └── adapter/
│       ├── inbound/web/         요청 ID 필터, 공통 오류 응답, 커서 페이지
│       └── outbound/persistence/ 트랜잭션 실행, audit_outbox 기록
└── <도메인>/                    auth, account, dashboard, moderation, place, taxonomy
    ├── domain/                  엔티티, 값 객체, 도메인 규칙
    ├── application/
    │   ├── port/
    │   │   ├── inbound/         유스케이스 인터페이스와 명령·결과 타입
    │   │   └── outbound/        저장소·외부 서비스 인터페이스
    │   └── service/             유스케이스 구현
    └── adapter/
        ├── inbound/web/         컨트롤러, 요청·응답 DTO
        └── outbound/
            ├── persistence/     Exposed 테이블·쿼리
            └── <외부 서비스>/   mail(SES), geocoding(SGIS), storage(GCS)
```

Kotlin에서 `in`은 예약어라 패키지명에 `inbound`·`outbound`를 쓴다.

| 도메인 | 범위 |
|---|---|
| `auth` | 관리자 로그인·로그아웃·세션, 초대 수락, 비밀번호 재설정, 링크 사전 확인 |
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
- 위 규칙과 DTO 위치·이름 규칙은 `ArchitectureTest`(ArchUnit)가 `./gradlew check`에서 검사한다. 검사하는 것: `domain`의 프레임워크·바깥 계층 의존, `application`의 어댑터·인프라 의존(Spring은 stereotype만 허용), inbound 어댑터의 서비스 구현·outbound 직접 사용, 도메인 사이의 `port/inbound` 외 의존, `shared`의 도메인 의존, `Request`·`Response`·`View`와 `Command`·`Query`·`Result`의 위치, 최상위 패키지 순환. `config`는 빈을 조립하므로 도메인 사이 규칙에서 뺀다.
- 트랜잭션 경계는 유스케이스(서비스) 단위다. 서비스는 `port/outbound`의 트랜잭션 포트로 경계를 열고, 구현은 `shared/adapter/outbound/persistence`가 Exposed `suspendTransaction`으로 맡는다.

## 현재 구성

| 파일 | 역할 |
|---|---|
| `AdminApiApplication.kt` | Spring Boot 진입점 |
| `config/DatabaseConfig.kt` | Spring의 R2DBC `ConnectionFactory`(연결 풀)로 Exposed `R2dbcDatabase` 빈 생성. 트랜잭션 자동 재시도 끔. 풀로 감싼 연결에서는 Exposed가 드라이버를 알아내지 못해 `postgresql`을 직접 지정 |
| `config/ClockConfig.kt` | 현재 시각의 유일한 출처인 `Clock.systemUTC()` 빈 |
| `config/WebConfig.kt` | 모든 `@RestController`를 `/api/v1` 아래로 매핑. 상태 확인(`/actuator/health`)에는 붙이지 않아 로드밸런서 경로(`/api/` 아래) 밖에 남김 |
| `config/SecurityConfig.kt` | 상태 확인 경로만 허용하고 나머지 요청은 모두 거부. 기본 로그인·로그아웃·HTTP Basic 끔. 인증 실패와 접근 거절(CSRF 포함)을 공통 오류 본문으로 응답 |
| `shared/adapter/inbound/web/RequestIdFilter.kt` | 가장 먼저 실행되는 필터. 요청마다 UUID를 발급해 `X-Request-Id` 응답 헤더와 exchange 속성(`plasurf.requestId`)에 넣음 |
| `shared/application/port/outbound/TransactionPort.kt`, `shared/adapter/outbound/persistence/ExposedTransactionAdapter.kt` | 유스케이스의 트랜잭션 경계(포트)와 Exposed `suspendTransaction` 구현 |
| `shared/domain/InputNormalization.kt` | 공통 입력 기준(앞뒤 공백 제거, NFC, 코드 포인트 길이, 이메일 정규화) |
| `shared/domain/DomainException.kt` | 업무 오류 예외와 `ErrorKind`, `FieldError`. HTTP를 모른다 |
| `shared/adapter/inbound/web/ApiErrorHandler.kt` 외 | 공통 오류 처리. `ApiErrorHandler`(예외 → 오류 본문), `SessionUnavailableEntryPoint`·`ForbiddenAccessDeniedHandler`(보안 필터 401·403), `ErrorResponseWriter`(본문·헤더 작성), `CommonError`(공통 코드), `ErrorResponse`·`FieldErrorView`(본문) |
| `resources/application.yaml` | DB 연결·풀, 포트, 상태 확인, 허용 출처(`plasurf.security.allowed-origin`, 아직 미사용) 설정 |

도메인 패키지, 업무 API, 관리자 세션, Origin 검증, 감사 이벤트는 아직 없다. Spring Security 기본 CSRF 필터가 세션 확인보다 먼저 돌아, 세션 없는 상태 변경 요청은 계약의 401 대신 403 `FORBIDDEN`을 받는다. 관리자 인증에서 Origin 검증으로 바꿀 때 함께 고친다.

## 요청 처리 흐름

```mermaid
flowchart LR
    req([요청]) --> rid[RequestIdFilter<br/>요청 ID 발급]
    rid --> sec[Security 필터<br/>세션·Origin 확인]
    sec --> ctl[inbound web 어댑터<br/>DTO 변환·형식 검증]
    ctl --> uc[유스케이스<br/>업무 규칙·역할·트랜잭션]
    uc --> out[outbound 어댑터]
    out --> db[(PostgreSQL)]
    out --> ext[SES · SGIS · GCS]
```

- 세션 확인은 매 요청 `admin_sessions`와 현재 역할을 쓰기 DB에서 읽는다. [관리자 인증](../plasurf-docs/design/authentication.md#관리자-인증과-접근-복구)
- 감사 대상 변경은 업무 변경과 `audit_outbox` 기록을 한 트랜잭션에 넣는다. 외부 전송은 `plasurf-infra`의 worker가 맡는다. [감사 이벤트 전송](../plasurf-docs/design/data-lifecycle.md#감사-이벤트-전송)
- 도메인 예외는 `shared/adapter/inbound/web`의 공통 핸들러가 [공통 오류 형식](../plasurf-docs/design/api/README.md#오류와-재시도)으로 바꾼다.

## 데이터베이스

- 스키마는 `plasurf-infra` 저장소의 Flyway 마이그레이션이 관리한다. 이 저장소는 서브모듈 `plasurf-infra/migrations/sql`을 읽어 테이블 정의와 DB 테스트의 기준으로 삼고, 테이블을 만들거나 바꾸지 않는다. [ADR 0006](decisions/0006-infra-submodule.md)
- Exposed 테이블 정의는 각 도메인의 `adapter/outbound/persistence`에 두고 마이그레이션 결과와 일치시킨다. 테이블을 쓰는 어댑터 테스트가 `PostgresTestDatabase`(마이그레이션을 적용한 실제 DB)로 돌기 때문에 정의가 어긋나면 그 테스트가 실패한다.
- 트랜잭션은 `TransactionPort`(포트)와 `ExposedTransactionAdapter`(구현)로 관리한다. Spring 트랜잭션은 쓰지 않는다.
- admin-api 전용 DB 계정의 쓰기 범위는 [PostgreSQL 접근과 권한](../plasurf-docs/infrastructure/postgresql.md#접근과-권한)을 따른다.

## 외부 연동

| 대상 | 용도 | 어댑터 위치 | 기준 |
|---|---|---|---|
| Amazon SES | 초대·비밀번호 재설정 메일 | `auth`, `account`의 `adapter/outbound/mail` | [이메일 발송](../plasurf-docs/infrastructure/deployment.md#이메일-발송--amazon-ses) |
| SGIS | 장소 좌표의 행정구역 조회 | `place/adapter/outbound/geocoding` | [외부 서비스 연동](../plasurf-docs/design/external-integrations.md#장소-행정구역-조회) |
| Cloud Storage | 공용 장소 사진 업로드 URL, 증빙 사진 서명 URL | `place`, `moderation`의 `adapter/outbound/storage` | [객체 저장소](../plasurf-docs/infrastructure/deployment.md#객체-저장소--cloud-storage) |

외부 호출은 DB 트랜잭션 밖에서 제한 시간을 두고 수행한다.

## 컨테이너 이미지

`Dockerfile`은 두 단계로 빌드한다. JDK 이미지에서 `bootJar`를 만들고 Spring Boot 레이어(`dependencies` → `spring-boot-loader` → `snapshot-dependencies` → `application`)로 풀어, JRE 이미지에 root가 아닌 `app` 사용자로 실행한다. 포트는 Cloud Run이 주는 `PORT`를 쓰고 기본값은 8080이다. 이미지 빌드에서는 테스트와 ktlint를 실행하지 않으므로 CI에서 `./gradlew check`를 먼저 돌린다.
