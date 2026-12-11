<!-- 제목은 squash 커밋 메시지가 된다: type(scope): 요약  (예: feat(auth): 관리자 로그인·로그아웃과 세션 확인) -->

## 의도
<!-- 이 PR이 푸는 문제와 왜 지금 바꾸는지 한두 문장. 리뷰는 이 문장과 diff가 맞는지부터 본다. -->
<!-- 한 문장으로 쓰기 어렵다면 PR을 나누는 것을 먼저 고민한다. -->

## 작업 내용
<!-- 변경마다 근거 문서를 단다. 자동 리뷰는 plasurf-docs를 읽지 못하므로 이 근거가 계약 확인의 단서다. -->
<!-- 예: 관리자 로그인과 세션 쿠키 발급 (근거: plasurf-docs design/api/admin.md#관리자-로그인) -->
-

이번에 하지 않은 것:
-

## 계약 차이·공백
<!-- CONTRACT-GAP 표시마다 이 저장소의 이슈를 단다. 없으면 "없음". (REVIEW.md R-02) -->
- #  — 임시 구현:

## 의존하는 마이그레이션
<!-- plasurf-infra에 아직 반영되지 않은 스키마에 기대면 적는다. 없으면 "없음". (R-06) -->

## 테스트 계획
<!-- 리뷰어와 에이전트가 그대로 다시 돌릴 수 있게 명령과 결과를 적는다. -->
- [ ] `./gradlew check` 통과
- 추가하거나 바꾼 테스트:
- 직접 실행한 확인 (명령과 결과):

## 위험
<!-- 해당하는 곳에 표시한다. 규칙은 REVIEW.md "위험 경로" -->
사람 리뷰 필요 (위험 점수 HIGH):
- [ ] 인증, 보안 설정 (`auth/`, `config/`, 세션, 쿠키, Origin)
- [ ] CI, 리뷰 실행 (`.github/workflows/`, `.github/scripts/`, `.github/pr-review-lite/`, `CODEOWNERS`)

변경 담당자 확인 (MEDIUM). 보안 영향이 크면 사람 리뷰를 요청한다:
- [ ] 관리자 역할, 노출 조치 (`account/`, `moderation/`)
- [ ] plasurf-docs, plasurf-infra 기준 커밋 변경
- [ ] 리뷰 규칙, 에이전트 설정 (`REVIEW.md`, `.claude/`)
- [ ] 빌드 재료 (`build.gradle.kts`, Gradle wrapper, `Dockerfile`)

## 확인
- 기준 plasurf-docs 커밋:
- 기준 plasurf-infra 커밋:
- 확인한 것:
- 확인하지 못한 것:

## 관련 이슈
<!-- 이 PR로 이슈가 끝나면 closes #번호 (머지할 때 이슈가 닫힌다). 관련만 있으면 #번호만 적는다. -->
<!-- 계약 공백(contract-gap) 이슈는 임시 구현으로 끝나지 않으므로 closes를 쓰지 않는다. -->
closes #
