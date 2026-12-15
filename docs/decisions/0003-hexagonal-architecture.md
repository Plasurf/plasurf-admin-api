# 0003. 헥사고날 아키텍처를 쓴다

- 상태: 채택
- 날짜: 2026-12-11

## 맥락

관리자 API는 세션·초대 링크·역할 변경·노출 조치처럼 상태를 확인하고 바꾸는 규칙이 많고, 같은 트랜잭션에서 감사 이벤트를 남겨야 한다. 바깥에는 PostgreSQL(Exposed R2DBC), SES, SGIS, Cloud Storage가 붙는다. 업무 규칙이 이 기술들과 섞이면 규칙만 따로 테스트하기 어렵고, 트랜잭션 설정(Exposed와 Spring 트랜잭션의 결합)처럼 아직 정하지 않은 기술 선택이 업무 코드로 번진다.

## 결정

헥사고날 아키텍처(포트와 어댑터)를 쓴다. 도메인 단위로 패키지를 나누고, 각 도메인 안을 `adapter`(`inbound`, `outbound`), `application`(`port/inbound`, `port/outbound`, `service`), `domain`으로 나눈다. 의존은 바깥에서 안쪽으로만 향한다. 상세 규칙은 [아키텍처](../architecture.md#의존-규칙)에 있다. 여러 도메인이 함께 쓰는 `shared`는 이 구조를 따르지 않고 기능 모듈로 나눈다([ADR 0007](0007-shared-modules.md)).

## 결과

- 업무 규칙과 유스케이스를 DB와 외부 서비스 없이 테스트할 수 있다.
- 트랜잭션·메일·지오코딩 구현을 바꿔도 포트 뒤에서 끝난다.
- DTO, 도메인 객체, 테이블 행 사이의 변환 코드가 늘어난다. 단순 조회도 포트를 거치므로 파일 수가 많아진다.
- 의존 규칙은 리뷰로만 지키면 무너지기 쉬워 ArchUnit 테스트(`src/test/kotlin/com/plasurf/adminapi/architecture/ArchitectureTest.kt`)로 검사한다. `./gradlew check`에 포함된다.
