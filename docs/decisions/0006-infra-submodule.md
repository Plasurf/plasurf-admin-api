# 0006. plasurf-infra를 git 서브모듈로 둔다

- 상태: 채택
- 날짜: 2026-12-11
- [ADR 0002](0002-docs-as-submodule.md)에서 보류한 `plasurf-infra` 서브모듈을 이 결정으로 대신한다.

## 맥락

스키마는 `plasurf-infra/migrations/sql`의 Flyway 마이그레이션(V1~V8 초안)이 원본이다. 운영에서는 migrate Job이 이 SQL을 적용하고 앱은 스키마를 바꾸지 않는다. Exposed 테이블 정의와 DB 테스트가 같은 스키마를 기준으로 하려면 이 저장소에서 마이그레이션을 읽을 수 있어야 한다. 형제 저장소 plasurf-api도 `plasurf-infra`를 서브모듈로 두고, 테스트에서 Testcontainers PostgreSQL에 같은 SQL을 Flyway로 적용한다.

## 결정

`plasurf-infra`를 `plasurf-infra/` 경로에 `main` 브랜치를 추적하는 서브모듈로 둔다. CI "빌드와 테스트"는 `plasurf-infra` 읽기 전용 deploy key(시크릿 `PLASURF_INFRA_DEPLOY_KEY`)로 이 서브모듈만 받는다. `plasurf-docs`는 빌드와 테스트에 필요 없어 CI에서 받지 않는다.

로컬 DB 환경은 `plasurf-infra`의 공용 Compose(`local/compose.yaml`)를 쓴다. `admin` 프로필이 이 저장소의 `Dockerfile`로 관리자 API를 띄운다. `5d17ed8`부터 저장소 경로를 `local/.env`로 지정할 수 있어, 이 저장소의 서브모듈에서 그대로 실행한다. DB 계정 생성 스크립트와 권한 콜백은 아직 `plasurf-api` 저장소에서 읽는다. 관리자 API용 DB 계정·권한은 아직 정의되지 않아 로컬에서는 PostgreSQL 관리자 계정을 쓰며, 정의되면 그 계정으로 바꾼다.

## 결과

- 각 커밋이 기준으로 삼은 스키마 버전이 서브모듈 포인터로 남는다. 포인터 갱신은 `chore: plasurf-infra 기준 커밋을 <커밋>으로 갱신` 커밋으로 다른 변경과 나눈다.
- 포인터 변경은 위험 등급 MEDIUM(변경 담당자 확인)이다. 처음에는 HIGH였지만 계약·스키마 갱신 PR마다 HIGH가 떠서 낮췄다. 지금은 모델이 바뀐 내용으로 판단한다(REVIEW.md "위험 판단 기준", #36).
- 포크에서 온 PR은 deploy key를 받지 못해 "빌드와 테스트"가 실패한다. 쓰기 권한이 있는 사람만 기여하는 동안 알려진 한계로 둔다.
- 마이그레이션은 아직 초안이라 이 저장소의 DB 테스트가 사실상 첫 검증이 된다. 문제를 찾으면 `plasurf-infra`를 직접 고치지 않고 알린다.
- deploy key는 저장소마다 따로 만든다. plasurf-api의 키와 공유하지 않는다.
