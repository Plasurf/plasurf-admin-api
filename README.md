# Plasurf 관리자 API

Kotlin, Spring WebFlux, R2DBC, PostgreSQL, Exposed DSL을 사용하는 관리자 API의 초기 프로젝트다. 관리자 API 계약과 제품 정책은 git 서브모듈 `plasurf-docs/`가 기준이다. 코드 구조와 규칙은 [`docs/`](docs/architecture.md), 에이전트 작업 규칙은 [`AGENTS.md`](AGENTS.md)에 있다.

## 현재 구현 범위

- WebFlux, 입력 검증, Spring Security, Actuator 및 R2DBC 연결 풀 설정
- Spring의 `ConnectionFactory`를 사용하는 Exposed R2DBC 데이터베이스 빈
- 응답마다 서버에서 생성한 `X-Request-Id` 반환
- 계약의 공통 오류 응답 형식
- 관리자 세션 쿠키 확인(요청마다 DB에서 세션·계정 상태·현재 역할 확인), `GET /me`, 로그아웃(`DELETE /auth/session`)
- 상태 변경 요청의 `Origin` 검증(Spring Security CSRF 토큰 대신)
- 관리자 로그인(`POST /auth/session`, Argon2id 비밀번호 확인)과 로그인 실패 제한·동시 로그인 수 제한
- 역할 권한 검사와 감사 이벤트 기록(`audit_outbox`, 업무 변경과 같은 트랜잭션)
- 관리자 목록·상세·역할 이력 조회(`GET /admins`, `GET /admins/{adminId}`, `GET /admins/{adminId}/role-assignments`)와 역할 부여·해제(`PUT`·`DELETE /admins/{adminId}/roles/{roleCode}`)
- 관리자 초대와 초대 링크 재발급(`POST /admin-invitations`, `POST /admins/{adminId}/invitations`, 메일 접수 확인 후 링크 활성화)
- 최초 `OWNER` 발급 명령(`issue-first-owner`, 웹 서버 없이 한 번 실행하고 종료)
- 메일 발송(운영 Resend, 로컬 SMTP·Mailpit, 발송 대기 제한)
- 초대·재설정 링크 사전 확인과 초대 수락(`POST /auth/link-validations`, `POST /auth/invitation-acceptances`, 관리자 비밀번호 15~128자·흔한 비밀번호 차단)
- 비밀번호 재설정 요청과 재설정(`POST /auth/password-reset-requests`, `POST /auth/password-resets`, 60분 요청 한도, 재설정 뒤 모든 세션 폐기와 이메일 단위 로그인 제한 초기화)
- 장소 검색·상세 조회와 등록·수정(`GET`·`POST /places`, `GET`·`PATCH /places/{placeId}`). 올린 사진을 연결하고 순서를 바꾸고 뺄 수 있으며, 연결된 사진은 5분짜리 서명 URL로 보여 준다. 등록하거나 좌표를 바꾸면 SGIS로 행정구역을 확인함
- 장소 사진 업로드 주소 발급과 처리 상태 조회(`POST /place-photo-uploads`, `GET /place-photo-uploads/{uploadId}`). 변환은 회원 API 저장소의 이미지 처리기가 함
- 카테고리·레이블 관리(`/place-categories`, `/place-labels`), 신고 조회(`/report-targets`, `/reports`, `/moderation-actions`), 신고 증빙 조회(`GET /report-snapshots/{snapshotId}`)와 증빙 사진 열람(`GET /report-snapshots/{snapshotId}/photos/{photoId}`, 2분짜리 서명 URL로 이동), 노출 제한·해제 기록(`POST /moderation-actions`), 홈 운영 요약(`GET /dashboard/summary`)

감사 이벤트는 DB에 기록만 하고, 외부 전송은 `plasurf-infra`의 worker(`jobs/worker/audit.py`)가 맡는다. 로컬에서 로그인할 관리자 계정은 [최초 OWNER 발급](#최초-owner-발급)으로 만든다.

## 로컬 실행

JDK 21과 Docker가 필요하다. clone한 뒤 `git submodule update --init`으로 `plasurf-docs`(계약)와 `plasurf-infra`(마이그레이션)를 받는다. 두 저장소 모두 비공개라 접근 권한이 필요하다. IntelliJ에서는 Gradle JVM을 JDK 21로 지정한다.

### 로컬 DB

로컬 DB와 마이그레이션은 `plasurf-infra`의 공용 Compose(`plasurf-infra/local/compose.yaml`)로 준비한다. 이 저장소의 `plasurf-infra` 서브모듈에서 그대로 실행한다. DB 계정을 만드는 스크립트와 권한 콜백을 회원 API 저장소(`plasurf-api`)에서 읽으므로 그 저장소도 받아 둔다. 자세한 사용법은 `plasurf-infra/README.md` "로컬 Compose"에 있다.

```sh
cd plasurf-infra/local
cp .env.example .env                       # 처음 한 번. .env는 plasurf-infra에서 Git이 무시한다
```

`.env`의 저장소 경로를 서브모듈 위치에 맞게 고친다. 폴더 배치와 관계없이 동작하도록 `plasurf-api`는 절대 경로로 지정하는 것을 권한다. 상대 경로를 쓰면 `plasurf-infra/local`이 기준이라 배치가 다르면 경로가 틀어진다.

```sh
PLASURF_ADMIN_API_PATH=../..                          # 이 저장소 (서브모듈 기준 위치라 항상 같다)
PLASURF_API_PATH=/절대/경로/plasurf-api                # 권장: plasurf-api를 받은 위치의 절대 경로
# PLASURF_API_PATH=../../../plasurf-api               # plasurf-api를 이 저장소와 같은 상위 폴더에 받았을 때만
```

경로가 틀리면 `db`나 `migrate`가 바인드할 폴더를 찾지 못해 바로 실패한다. `docker compose config`로 실제로 풀린 경로를 확인할 수 있다.

```sh
docker compose run --rm migrate            # DB를 띄우고 plasurf-infra/migrations/sql 적용
docker compose --profile admin up --build  # 관리자 API까지 컨테이너로 실행 (127.0.0.1:8081)
docker compose --profile admin down        # 중지 (데이터 유지). 데이터까지 지우려면 down -v
```

이 Compose는 관리자 API용 역할(`plasurf_admin`)을 아직 만들지 않아, 관리자 API를 **로컬 전용** PostgreSQL 관리자 계정(`postgres`)으로 연결한다. 그래서 로컬 실행에서는 운영 계정의 권한 부족이 드러나지 않는다. 테스트는 `plasurf_admin`으로 접속해 확인한다. 운영에는 별도 제한 계정을 쓴다.

### IDE나 Gradle로 실행

DB만 Compose로 띄우고 앱은 직접 실행할 때는 `.env`에 환경 변수를 채운다. 앱이 `.env`를 자동으로 읽지 않으므로 셸에서 불러온다.

```sh
cp .env.example .env            # 처음 한 번. 빈 값을 채운다. 특수 문자가 있으면 작은따옴표로 감싼다
set -a; source .env; set +a     # 셸을 새로 열 때마다
./gradlew bootRun
```

### 로그 형식

- 표준 출력에 한 줄 JSON으로 남긴다. 필드는 `time`, `severity`, `message`, `logger`, `thread`이고, 요청 안에서는 `requestId`(`X-Request-Id`와 같은 값), 형식이 맞는 `traceparent` 헤더가 있으면 `logging.googleapis.com/trace`(추적 ID), 예외가 있으면 `stack_trace`가 붙는다. `message`와 `stack_trace`는 각각 40,000자에서 자른다.
- 로컬에서 텍스트 로그로 보려면 `.env`에 `LOGGING_STRUCTURED_FORMAT_CONSOLE=`처럼 값을 비워 둔다(`.env.example`에 있는 줄). 이미 만든 `.env`에는 이 줄을 직접 더한다. JSON으로 되돌릴 때는 줄을 지우고 새 셸에서 실행한다. 컨테이너로 띄울 때는 `-e LOGGING_STRUCTURED_FORMAT_CONSOLE=`을 준다.

### 로컬 메일 (Mailpit)

초대·비밀번호 재설정 메일은 로컬에서 `plasurf-infra` Compose의 Mailpit으로 받는다. 받은 메일은 `http://127.0.0.1:8025`에서 본다.

- Compose로 실행(`--profile admin up`)하면 관리자 API가 Mailpit으로 보내도록 이미 설정돼 있다. 허용 출처는 로컬 관리자 웹 주소 `http://127.0.0.1:5173`이다.
- 앱을 IDE·Gradle로 직접 실행할 때는 Mailpit만 띄운다. `.env.example`의 메일 설정이 SMTP `127.0.0.1:1025`로 보낸다.

```sh
(cd plasurf-infra/local && docker compose up -d mailpit)
```

`plasurf-infra/local/.env`를 예전에 만들었다면 `ADMIN_LOGIN_THROTTLE_HMAC_KEY`나 `ADMIN_PASSWORD_RESET_HMAC_KEY`가 없어 `--profile admin up`에서 관리자 API만 시작하지 않는다(DB·Mailpit은 뜬다). `.env.example`을 보고 빠진 키를 다른 키와 다른 32바이트 이상 값으로 더한다.

### 최초 OWNER 발급

DB와 Mailpit을 띄우고 `.env`를 불러온 셸에서 실행한다. 웹 서버를 띄우지 않고 한 번 처리한 뒤 끝난다.

```sh
ADMIN_FIRST_OWNER_EMAIL=owner@example.com ./gradlew bootRun --args='issue-first-owner'
```

Mailpit에 온 초대 메일의 링크로 관리자 웹에서 비밀번호를 설정하면 로그인할 수 있다. 이미 보낸 링크가 유효하면 다시 보내지 않으며, 다시 보내려면 `--args='issue-first-owner --reissue'`로 실행한다. 종료 코드는 초대했거나 할 일이 없으면 `0`, 확인할 일이 남았으면 `1`, 명령이나 옵션이 틀렸으면 `2`다. 운영 절차는 `plasurf-docs/infrastructure/initial-setup.md`가 기준이고, 컨테이너 이미지에는 `issue-first-owner`를 인자로 넘긴다.

### 환경 변수

- `PORT`: 서버 포트. 기본값 `8080`이며 Cloud Run에서 제공하는 값을 사용한다.
- `DB_POOL_MAX_SIZE`: 인스턴스당 최대 연결 수. 기본값 5는 초기 제안값이며 전체 서비스와 Job의 연결 예산을 확인해 조정한다.
- `DB_LOCK_TIMEOUT`(기본 `3s`), `DB_STATEMENT_TIMEOUT`(기본 `10s`), `DB_IDLE_IN_TRANSACTION_TIMEOUT`(기본 `30s`): 잠금 대기, 문장 실행, 트랜잭션을 연 채 멈춘 시간의 제한. 앞의 둘을 넘긴 요청은 `503`이 되고, 마지막을 넘기면 DB가 연결을 끊는다. `3s`, `500ms`처럼 단위를 함께 적는다. 단위를 생략하면 밀리초로 읽는다(`500`은 500밀리초). `DB_STATEMENT_TIMEOUT`은 1초 단위로만 정할 수 있다. 100ms보다 짧거나(`0` 포함) 약 24일을 넘거나 문장 제한이 1초 단위가 아니면 앱이 시작하지 않는다.
- `ADMIN_FIRST_OWNER_EMAIL`: 최초 `OWNER`로 승인된 이메일. `issue-first-owner` 명령만 쓰며, 이때는 필수다. 운영은 Secret Manager에서 넣는다. 웹 서버에는 넣지 않는다.
- `ADMIN_LOGIN_THROTTLE_HMAC_KEY`: **필수.** 로그인 실패 집계(`login_throttles`)에 이메일과 IP 대신 저장하는 HMAC의 키. 다른 용도와 나눈 전용 키로 32바이트 이상이어야 하고, 없거나 짧으면 앱이 시작하지 않는다. 운영은 Secret Manager에서 넣는다. 바꾸면 기존 집계가 이어지지 않는다.
- `ADMIN_PASSWORD_RESET_HMAC_KEY`: **필수.** 비밀번호 재설정 요청 집계(`password_reset_requests`)에 이메일과 IP 대신 저장하는 HMAC의 키. `ADMIN_LOGIN_THROTTLE_HMAC_KEY`와 다른 값으로 두고, 조건은 같다(32바이트 이상, 없거나 짧으면 시작하지 않음, 운영은 Secret Manager).
- 로그인 실패 제한 수치(`plasurf.login-throttle.*`): 기본값은 계약의 관리자 기준이다(`plasurf-docs/design/authentication.md` "로그인 실패 제한"). 같은 이메일은 15분 안에 5번 실패하면 5분부터 두 배씩 최대 30분, 같은 출처는 15분 안에 20번 실패하면 15분부터 두 배씩 최대 1시간 막힌다. 바꿀 때는 `PLASURF_LOGINTHROTTLE_ACCOUNT_THRESHOLD`처럼 Spring 환경 변수로 넣는다. 동시 로그인은 인스턴스당 2개다.
- `ADMIN_MAIL_SENDER`: 메일 발송기. 운영은 `resend`(Resend API), 로컬은 `smtp`(`ADMIN_SMTP_*`의 서버)다. 비우면 앱은 뜨지만 초대·재설정 메일은 늘 실패로 기록된다. 다른 값이거나, `smtp`인데 `ADMIN_SMTP_HOST`가 없거나, `resend`인데 `ADMIN_RESEND_API_KEY`가 없으면 앱이 시작하지 않는다. **운영 발송을 켜기 전에** 메일 링크의 `#token=`을 읽는 관리자 웹을 먼저 배포한다.
- `ADMIN_RESEND_API_KEY`: `ADMIN_MAIL_SENDER=resend`일 때 **필수**인 발송 전용 API 키. 비밀값이라 운영은 Secret Manager에서 넣는다. 공백이나 줄바꿈이 섞이면 앱이 시작하지 않는다. 발신 도메인 인증과 열람·클릭 추적 끄기는 Resend 대시보드에서 한다.
- `ADMIN_SMTP_HOST`, `ADMIN_SMTP_PORT`(기본 `587`), `ADMIN_SMTP_USERNAME`, `ADMIN_SMTP_PASSWORD`: SMTP 서버. 사용자명이 비어 있으면 인증하지 않는다. 비밀번호는 비밀값이다.
- `ADMIN_SMTP_STARTTLS`: 기본 `true`(켜고 필수). TLS가 없는 Mailpit을 쓰는 로컬에서만 `false`로 둔다.
- `ADMIN_MAIL_SEND_TIMEOUT`(기본 `5s`), `ADMIN_SMTP_TIMEOUT_MILLIS`(기본 `5000`): 발송 접수를 기다리는 시간과 SMTP 연결·읽기·쓰기 시간 제한. 기본값은 계약의 5초다. 시간 안에 답이 없으면 접수 미확인이다.
- `ADMIN_MAIL_FROM`: 발신 주소. 기본 `no-reply@plasurf.com`.
- `ADMIN_STORAGE_MEDIA_BUCKET`, `ADMIN_STORAGE_UPLOADS_BUCKET`, `ADMIN_STORAGE_HMAC_ACCESS_ID`, `ADMIN_STORAGE_HMAC_SECRET`: 장소 사진의 열람·업로드 서명 URL에 쓰는 버킷 이름과 관리자 API 전용 Cloud Storage HMAC 키. 기본값은 없다. 키가 둘 다 없으면 앱은 뜨지만 사진이 연결된 장소의 조회와 수정, 업로드 주소 발급이 실패한다. 키를 넣을 때는 넷이 모두 필요하고, 하나라도 빠지면 앱이 시작하지 않는다. 키 없이 버킷 이름만 넣는 것은 괜찮다. 키는 비밀값이라 운영은 Secret Manager에서 넣는다. 로컬에는 필요 없다.
- `ADMIN_STORAGE_EVIDENCE_BUCKET`, `ADMIN_STORAGE_EVIDENCE_SIGNER_ACCOUNT`: 신고 증빙 사진의 열람 서명 URL에 쓰는 버킷 이름과 증빙 전용 서명 서비스 계정의 이메일. 기본값은 없다. 앱의 실행 계정으로 IAM `signBlob`을 호출해 서명하므로 키는 필요 없고, 실행 계정에 그 계정을 대상으로 한 `iam.serviceAccounts.signBlob` 권한이 있어야 한다. 서명 계정이 없으면 앱은 뜨지만 증빙 사진 열람이 실패한다. 서명 계정만 있고 버킷 이름이 없으면 앱이 시작하지 않는다. 로컬에는 필요 없다.
- `ADMIN_STORAGE_EVIDENCE_SIGN_TIMEOUT`(기본 `5s`): 증빙 사진 URL의 서명을 기다리는 시간. 시간이 지나면 열람이 실패한다.
- `ADMIN_SGIS_CONSUMER_KEY`, `ADMIN_SGIS_CONSUMER_SECRET`: 장소 좌표의 행정구역을 조회하는 SGIS 서비스 ID와 보안 키. 기본값은 없다. 둘 다 없으면 앱은 뜨고 행정구역을 비워 둔다. 하나만 있으면 앱이 시작하지 않는다. 비밀값이라 운영은 Secret Manager에서 넣는다. 로컬에는 필요 없다.
- `ADMIN_SGIS_TIMEOUT`(기본 `3s`): 장소 등록·수정에 응답하기 전에 행정구역 조회를 기다리는 시간. 인증 정보가 있을 때 계약의 상한인 3초를 넘기면 앱이 시작하지 않는다. 시간이 지나면 행정구역을 비운 채 응답한다.
- `ADMIN_METRICS_ENABLED`(기본 `false`), `ADMIN_METRICS_PROJECT_ID`, `ADMIN_METRICS_LOCATION`: 운영 지표를 Google Telemetry API로 보낼지와, 지표를 받을 GCP 프로젝트 ID·앱이 도는 리전. 켤 때는 `true`, 끌 때는 `false`를 넣는다(Spring의 불리언이라 `yes`·`on`·`1`도 켜짐이다). 빈 문자열이나 불리언이 아닌 값이면 앱이 시작하지 않는다. 켰는데 프로젝트나 리전이 없으면 앱이 시작하지 않는다. 앱의 실행 계정으로 보내므로 키는 필요 없고, 그 계정에 지표 쓰기 권한이 있어야 한다. 로컬에는 필요 없다.
- `ADMIN_ALLOWED_ORIGIN`: 로그인과 상태 변경 요청에 허용하는 `Origin`이자 초대·재설정 메일 링크의 관리자 웹 주소(`{값}/invitation#token=…`, `{값}/password-reset/confirm#token=…`). 기본값 `https://admin.plasurf.com`(운영). 로컬에서 관리자 웹을 붙이면 그 주소(예: `http://127.0.0.1:3001`)로 바꾼다. 브라우저가 보내는 형식(`scheme://host[:port]`, 끝의 `/`·경로·기본 포트 없이 소문자)이 아니면 앱이 시작하지 않는다.
- 비밀번호 재설정 메일은 백그라운드에서 보내고 `202` 응답은 발송을 기다리지 않는다. Cloud Run이 요청 처리 중에만 CPU를 주는 설정이면 응답 뒤에 남은 발송이 늦어지거나 끊길 수 있으므로, 관리자 API는 CPU를 항상 할당하는 설정(인스턴스 기반 청구)으로 배포해야 한다.
- `GET /actuator/health/liveness`: 프로세스 상태 확인.
- `GET /actuator/health/readiness`: 준비 상태 확인. DB 연결 여부를 배포 환경에서 어떻게 판단할지는 별도로 검토한다.

스키마 마이그레이션은 `plasurf-infra` 저장소에서 Flyway로 관리하며, 서브모듈 `plasurf-infra/migrations/sql`에 초안(V1~V18)이 있다. 이 애플리케이션은 스키마를 생성하거나 변경하지 않는다. 로컬 DB는 위 "로컬 DB"처럼 `plasurf-infra` Compose의 `migrate`로 준비한다. 업무 트랜잭션은 `TransactionPort`를 Exposed R2DBC `suspendTransaction`으로 구현해 관리하고, Spring 트랜잭션(`@Transactional`)은 쓰지 않는다.

## 검증

```sh
./gradlew check          # ktlint 검사와 테스트
./gradlew ktlintFormat   # 코드 스타일 자동 수정
```

DB 테스트는 Testcontainers로 PostgreSQL 18.7을 띄우고 `plasurf-infra/migrations/sql`을 적용하므로 Docker와 `plasurf-infra` 서브모듈이 필요하다. API의 응답과 저장 결과, 동시 요청의 잠금, 트랜잭션 롤백을 이 DB로 확인한다.

## 작업 흐름과 리뷰

브랜치·커밋·PR 규칙과 계약 차이 처리는 [작업 흐름](docs/workflow.md), 리뷰 규칙은 [REVIEW.md](REVIEW.md)에 있다. PR마다 CI(빌드와 테스트, Co-Authored-By 검사)와 PR Review Lite 자동 리뷰가 실행된다. 자동 리뷰에는 시크릿 `PR_REVIEW_OPENAI_API_KEY`가 필요하다.

## 컨테이너 이미지

```sh
docker build -t plasurf-admin-api:local .
docker run --rm -p 8080:8080 -e DB_R2DBC_URL=... -e DB_USERNAME=... -e DB_PASSWORD=... plasurf-admin-api:local
```

이미지 빌드에서는 테스트와 ktlint를 실행하지 않는다. 구성은 [아키텍처](docs/architecture.md#컨테이너-이미지)에 있다.

`main`에 병합된 커밋의 CI가 성공하면 GitHub Actions가 이미지를 Artifact Registry에 올린다. 운영 배포는 `vX.Y.Z` 태그와 승인으로 따로 한다([운영 배포와 롤백](docs/deployment.md)). 저장소의 Actions 설정을 쓰며, 값의 뜻과 받는 곳은 [이미지 업로드](docs/architecture.md#이미지-업로드)에 있다.

- 변수 `GCP_IMAGE_PUSH`: `true`일 때만 올린다. 기본값은 없으며, 등록하지 않으면 업로드를 건너뛴다.
- 비밀값 `GCP_WORKLOAD_IDENTITY_PROVIDER`, `GCP_IMAGE_PUSH_ACCOUNT`, `GCP_IMAGE_REPOSITORY`: 기본값이 없다. `GCP_IMAGE_PUSH`가 `true`면 모두 필요하고, 빠지면 업로드가 실패한다.
- `production` 환경의 비밀값 `GCP_DEPLOY_ACCOUNT`: 운영 배포에 쓰는 GCP 서비스 계정이다. 기본값이 없고, 빠지면 배포가 실패한다. 등록 순서는 [필요한 GitHub 설정](docs/deployment.md#필요한-github-설정)에 있다.

운영 비밀값은 저장소에 넣지 않는다.
