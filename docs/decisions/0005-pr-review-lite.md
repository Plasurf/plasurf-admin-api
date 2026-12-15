# 0005. PR 자동 리뷰는 plasurf-api와 같은 PR Review Lite를 쓴다

- 상태: 채택
- 날짜: 2026-12-11

## 맥락

처음에는 Claude Code GitHub Action(`anthropics/claude-code-action`)이 저장소의 `pr-review` 스킬을 실행해 리뷰하도록 구성했다. 에이전트가 plasurf-docs와 기존 코멘트를 직접 읽을 수 있지만, 실행마다 비용과 시간이 크고 결과 형식이 일정하지 않았다. 또 PR 체크아웃에서 리뷰 규칙과 스킬을 읽어, PR이 자기 리뷰 기준을 바꿀 수 있었다.

형제 저장소 plasurf-api는 PR Review Lite(`jha0313/skills_repo`, MIT)를 쓴다. 스크립트가 경로로 위험 점수를 계산하고, 모델을 한 번 호출해 정해진 JSON 형식으로 리뷰를 받고, 기준 브랜치의 `REVIEW.md`와 스크립트를 쓴다.

## 결정

리뷰 방식만 plasurf-api에 맞춘다. 브랜치, 커밋 형식, squash 머지는 이 저장소의 규칙을 유지한다.

- plasurf-api(dev `451c14a`)의 `review.py`와 워크플로를 가져와 위험 경로를 admin-api 도메인으로 바꾸고, 지적 등급 문구를 필수/권장/사소로 바꾼다.
- 리뷰 규칙은 루트 `REVIEW.md`에 R-번호로 둔다. `docs/review.md`는 없앴다.
- 로컬 리뷰는 `pr-review` 스킬, PR 본문은 `pr-write` 스킬로 쓴다. 두 스킬은 같은 스크립트로 위험 점수와 표를 만든다.
- 계약 차이·공백 이슈는 이 저장소에 상황별 템플릿으로 올린다.
- 커밋과 PR에 Claude 공동 작성자 표시를 넣지 않고 CI로 검사한다.

## 결과

- 리뷰가 싸고 빠르며, 위험 점수와 레이블로 사람 리뷰가 필요한 PR이 드러난다.
- PR이 리뷰 스크립트와 `REVIEW.md`를 고쳐 자기 리뷰를 바꾸지 못한다. 워크플로 파일 자체는 PR 쪽 버전이 돌므로 CI·리뷰 실행 경로(`.github/workflows/`, `.github/scripts/`, `.github/pr-review-lite/`) 변경은 위험 점수 HIGH로 사람이 본다.
- 처음에는 자동 리뷰가 plasurf-docs를 읽지 못했다. 그래서 계약이 정한 동작을 문제로 지적하고(#22, #25), 답한 지적을 push마다 다시 올렸다(#20). 2026-12-15부터 PR 본문이 근거로 든 plasurf-docs 절과 이 PR의 기존 지적·답글을 모델에 함께 넘긴다(#26). 계약 전체 대조는 여전히 로컬 `pr-review` 스킬이 맡는다.
  - plasurf-docs는 읽기 전용 deploy key(`PLASURF_DOCS_DEPLOY_KEY`)로 PR head가 고정한 커밋만 받는다. 시크릿이 없으면 계약 없이 리뷰한다.
  - 발췌한 계약 절은 diff와 함께 OpenAI로 간다(`store: false`). 비공개 계약 문서를 외부 모델에 보내는 범위가 diff에서 근거 절까지 넓어졌다.
- 새 커밋마다 전체 diff를 다시 리뷰하므로 처음 보는 지적은 다시 나올 수 있다. 답글로 이유를 남긴 지적은 모델이 반박할 근거가 있을 때만 다시 올린다.
- 다른 모델로 바꾸려면 `review.py`의 모델 호출 함수(`codex()`)를 고친다. 같은 모델 공급자 안에서는 변수 `PR_REVIEW_MODEL`로 바꾼다.
- 스크립트를 고칠 때는 plasurf-api와의 차이를 파일 머리 주석에 남겨 두 저장소를 맞추기 쉽게 한다.
- 위험 경로는 plasurf-api와 다르게 좁혔다. HIGH는 CI·리뷰 실행과 인증·보안 설정만 두고 변경 규모 점수는 뺐다. 위험 점수만 HIGH면 표 머리를 "사람 리뷰 필요"로 쓴다(2026-12-12). 처음 구성에서는 기능 작업의 절반과 계약 갱신, 의존성 변경이 모두 HIGH라 HIGH가 조심할 PR을 구분하지 못했다.
