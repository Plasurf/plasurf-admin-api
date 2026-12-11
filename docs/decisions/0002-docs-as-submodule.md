# 0002. plasurf-docs를 git 서브모듈로 둔다

- 상태: 채택 (`plasurf-infra` 보류 부분은 [ADR 0006](0006-infra-submodule.md)으로 대체)
- 날짜: 2026-12-11

## 맥락

관리자 API의 계약, 정책, 데이터 모델은 별도 저장소 `plasurf-docs`가 원본이다. 지금까지는 작업공간의 형제 폴더(`../plasurf-docs`)로 읽었는데, 이 방식은 코드가 어느 버전의 문서를 기준으로 구현됐는지 남지 않는다.

`plasurf-infra`도 서브모듈 후보였지만 마이그레이션이 아직 없어 이 저장소에서 쓸 내용이 없다.

## 결정

`plasurf-docs`를 `plasurf-docs/` 경로에 `main` 브랜치를 추적하는 서브모듈로 둔다. `plasurf-infra`는 마이그레이션을 테스트에 쓸 필요가 생기면 다시 검토한다.

## 결과

- 각 커밋이 참조한 문서 버전이 서브모듈 포인터로 남는다.
- 문서가 바뀌어도 포인터를 갱신하기 전까지는 이전 버전을 본다. 계약 변경을 반영할 때 `git submodule update --remote plasurf-docs` 후 포인터 변경을 함께 커밋한다.
- clone 후 `git submodule update --init`이 필요하다. 저장소가 비공개라면 CI에서 서브모듈을 받을 자격 증명이 필요하다.
- 서브모듈 안에서는 수정하지 않는다. 문서 수정은 `plasurf-docs` 저장소에서 한다.
