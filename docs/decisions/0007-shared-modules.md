# 0007. shared는 계층 대신 기능 모듈로 나눈다

- 상태: 채택
- 날짜: 2026-12-15
- [ADR 0003](0003-hexagonal-architecture.md)의 패키지 구조 중 `shared` 부분을 바꾼다. 업무 도메인의 헥사고날 구조는 그대로다.

## 맥락

처음에는 `shared`도 업무 도메인처럼 `domain`·`application`·`adapter`로 나눴다. 쓰다 보니 맞지 않았다.

- `shared`에는 업무 규칙이 없다. `shared/application`에는 트랜잭션 포트 하나뿐이었다.
- 기능이 계층으로 흩어졌다. 오류 처리는 `shared/domain`(예외)과 `shared/adapter/inbound/web`(처리기)에 나뉘어 있었고, 요청 ID·Origin 필터도 같은 `web` 패키지에 섞였다.
- 역할 권한 검사와 감사 이벤트 기반(#32)을 만들면서, 여러 도메인이 쓰는 업무 개념(인증된 관리자, 역할, 감사 이벤트)을 둘 자리가 `shared.domain`밖에 없었다. 그러면 `shared.domain`이 소유가 불분명한 개념을 모으는 곳이 된다.

검토한 다른 방법:

- **auth 안에 공개 패키지(`auth.api` 등)를 두고 하류 도메인이 참조하게 한다.** 소유 도메인 폴더에 남는 장점이 있지만 상류·하류와 공개 패키지라는 개념을 새로 들여야 하고 `ArchitectureTest`가 복잡해진다.
- **`shared`에 인터페이스(행위자, 권한)만 두고 auth가 구현한다.** 하류가 역할을 모르게 할 수 있지만 `shared`의 계층 문제는 그대로 남는다.

## 결정

- `shared`는 기능 모듈로 나눈다. 지금은 `error`, `input`, `persistence`, `web`이다. 업무 개념 모듈(`auth`, `audit`)은 소유 도메인을 밝히고 둔다.
- 프레임워크(Spring, Exposed, Jackson, R2DBC, Reactor, Jakarta Mail) 코드는 모듈 안의 기술 이름 패키지(`web`, `exposed`, `smtp`)에만 둔다. `smtp`는 메일 발송(#45)에서 더했다. 나머지는 순수 Kotlin이다. `adapter` 대신 기술 이름을 쓴 이유는, `shared`의 프레임워크 코드 대부분(오류 처리기, 필터)이 포트를 구현하지 않아 `adapter`라는 이름이 "프레임워크를 쓴다" 말고는 전하는 게 없어서다.
- 업무 도메인의 `domain`·`application`은 기술 이름 패키지를 쓰지 않는다.
- `...Port`·`...Adapter` 이름은 업무 도메인과 같은 뜻으로 쓴다. 업무 도메인 서비스 입장에서 `TransactionPort`는 자기 포트와 역할이 같은 바깥 의존이다.
- 위 규칙을 `ArchitectureTest`로 검사한다. 새 기술을 `shared`에 들이면 허용 목록(`SHARED_TECH_PACKAGES`)에 더해 리뷰에서 보이게 한다.

## 결과

- 기능별로 코드가 한곳에 모인다. 업무 개념을 소유가 드러나는 모듈에 둘 자리가 생긴다.
- `shared`와 업무 도메인의 패키지 이름 체계가 다르다. 이 차이는 `docs/architecture.md` "shared"와 이 문서에 적는다.
- `shared`에 업무 개념 모듈이 생기면 auth의 개념(`AuthenticatedAdmin`, `AdminRole`)이 auth 폴더 밖에 놓인다. 소유 도메인과 넣을 수 있는 범위(하류가 실제로 쓰는 작고 안정된 것)를 문서에 밝혀 보완한다.
