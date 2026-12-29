# 운영 배포와 롤백

관리자 API(`plasurf-admin-api`, `asia-northeast3`)의 배포 절차다. 정책의 기준은 `plasurf-docs/infrastructure/operations.md`의 "배포와 롤백"이다.

## 흐름

1. `main`에 병합하면 CI가 돌고, 성공하면 이미지가 올라간다([이미지 업로드](architecture.md#이미지-업로드)).
2. 배포할 `main` 커밋에 `vX.Y.Z` 태그를 붙여 push한다. `.github/workflows/deploy.yml`이 시작된다.

   ```bash
   git fetch origin
   git tag v1.0.0 <main의 커밋>
   git push origin v1.0.0
   ```

3. `verify` 작업이 `.github/scripts/verify-release.sh`로 확인한다. 하나라도 아니면 승인을 받기 전에 멈춘다.
   - 태그가 `vX.Y.Z` 형식이고 커밋이 `main`에 있다.
   - 그 커밋의 `main` push CI가 성공했다.
   - `github-actions[bot]`이 커밋 상태 `이미지 digest`를 적었다. 배포 때 새로 빌드하지 않는다.
   - `production` 환경이 있고, 필수 승인자가 있고, 자기 승인 방지와 관리자의 우회가 꺼져 있고, `v*` 태그만 허용한다. 환경이 없는 채로 배포 작업이 돌면 GitHub가 보호 없는 환경을 만들어 승인 없이 배포되기 때문이다.
4. 승인자가 요약을 보고 승인한다.
5. `deploy` 작업이 `.github/scripts/deploy.sh`로 배포한다. 이미지 저장소의 `admin-api:<커밋 SHA>`가 기록한 digest와 다르면 멈춘다. 새 리비전을 트래픽 없이 띄우고, 준비된 것을 확인한 뒤 트래픽 100%를 옮긴다. 준비되지 못하면 실패로 끝나고 이전 리비전이 계속 받는다.

배포가 도는 동안에는 관리자 API 서비스에 Terraform을 적용하지 않는다. 트래픽을 옮기는 순간에 Terraform이 리비전을 만들면, 준비를 확인한 리비전이 아니라 그 리비전이 트래픽을 받을 수 있다.

배포는 한 번에 하나만 돌고 도는 배포는 취소하지 않는다. 앞 실행이 끝나거나 거절될 때까지 다음 태그는 기다린다. GitHub는 대기 실행을 하나만 남기므로 태그를 연달아 붙이면 중간 것은 취소된다.

## 승인자가 볼 것

`verify` 작업의 요약에 태그, 커밋과 제목, CI, digest, DB 버전, 롤백 대상이 있다.

- **태그의 커밋이 `main`에 있는지**는 요약만 믿지 말고 직접 확인한다. 워크플로와 스크립트는 태그가 가리키는 커밋의 것이 돌기 때문에, `main`에 없는 커밋이면 확인 절차 자체가 바뀌었을 수 있다. 다음 명령이 `main에 있음`을 출력해야 한다.

  ```bash
  git fetch origin main tag v1.0.0
  git merge-base --is-ancestor v1.0.0 origin/main && echo "main에 있음"
  ```

- **마이그레이션의 성공**을 매번 확인한다. 요약에 적힌 plasurf-infra 커밋 이후의 이미지로 돌린 마이그레이션이 성공했어야 한다. 워크플로는 이를 자동으로 확인하지 않는다.
  - DB 버전은 태그 커밋과 직전에 성공한 배포 커밋이 가리키는 plasurf-infra의 가장 큰 마이그레이션 번호다. 번호가 같아도 확인을 건너뛰지 않는다. 번호가 없는 `afterMigrate` 스크립트만 바뀌었거나, 마이그레이션은 성공하고 앱 배포만 실패했을 수 있다.
  - 관리자 API는 시작할 때 스키마를 확인하지 않는다. 마이그레이션이 빠져도 새 리비전이 떠서 트래픽을 받고, 그 테이블이나 컬럼을 쓰는 요청이 실패한다.
- **롤백 대상**을 매번 Cloud Run에서 확인한다. 지금 트래픽을 받는 리비전과 되돌릴 리비전을 본다. 요약의 롤백 대상은 GitHub 기록에서 직전에 성공한 배포라, 손으로 롤백했거나 배포가 트래픽을 옮긴 뒤 마지막 확인에서 실패했으면 실제와 다르다. 배포 계정은 승인 뒤에만 쓸 수 있어 `verify`가 실제 리비전을 조회하지 않는다.

  ```bash
  gcloud run services describe plasurf-admin-api --region asia-northeast3 --project <운영 프로젝트> --format='yaml(status.traffic)'
  gcloud run revisions list --service plasurf-admin-api --region asia-northeast3 --project <운영 프로젝트>
  ```

## 롤백

`deploy` 작업의 요약에 롤백 대상 리비전과 명령이 있다. Cloud Run 권한이 있는 사람이 운영 프로젝트를 지정해 실행한다.

```bash
gcloud run services update-traffic plasurf-admin-api --region asia-northeast3 --to-revisions <롤백 대상>=100 --project <운영 프로젝트>
```

- 도는 배포가 없을 때 한다. 배포가 도는 중에 롤백하면 그 배포가 트래픽을 다시 새 리비전으로 옮길 수 있다.
- 배포가 중간에 끊겼으면 그 실행의 로그와 요약에 적힌 "배포 전 리비전"으로 되돌린다. 다시 실행하기 전에 적어 둔다. 다시 실행하면 그때 받는 리비전이 새 기준이 된다.
- 요약에 명령이 없으면(첫 배포, 트래픽이 나뉘어 있던 경우) `gcloud run revisions list --service plasurf-admin-api`로 대상을 고른다.
- 롤백하면 트래픽이 그 리비전에 고정된다. 배포가 트래픽을 옮기기 전에 실패해도 이전 리비전에 고정된 채 남는다. 그동안 Terraform으로 바꾼 설정은 트래픽을 받지 않으며, 다음 배포가 성공하면 다시 최신 리비전을 따른다.
- DB 마이그레이션은 되돌아가지 않는다. 이전 버전이 지금 스키마에서 동작하는지 먼저 확인한다.

## 필요한 GitHub 설정

첫 태그를 붙이기 전에 이 순서로 한다.

1. `production` 환경을 만든다. 필수 승인자를 지정하고, 자기 승인 방지는 끄고, 배포 ref는 태그 `v*` 하나만 허용한다. 관리자의 보호 규칙 우회(`Allow administrators to bypass configured protection rules`)도 끈다. 켜져 있으면 승인자가 아닌 관리자가 승인 없이 배포를 진행할 수 있다.
2. `v*` 태그 규칙을 만든다. 정한 사람만 만들 수 있고 이동과 삭제를 막는다. 배포 워크플로와 스크립트는 태그가 가리키는 커밋의 것이 돌아, 태그를 만드는 사람이 확인 절차까지 정할 수 있기 때문이다.
3. plasurf-infra에서 관리자 API를 켠 뒤 `production` 환경의 비밀값 `GCP_DEPLOY_ACCOUNT`를 등록한다.

| 이름 | 종류 | 쓰는 작업 |
|---|---|---|
| `PLASURF_INFRA_DEPLOY_KEY` | 저장소 비밀값 (CI와 같음) | `verify` |
| `GCP_WORKLOAD_IDENTITY_PROVIDER` | 저장소 비밀값 (이미지 업로드와 같음) | `deploy` |
| `GCP_IMAGE_REPOSITORY` | 저장소 비밀값 (이미지 업로드와 같음) | `deploy` |
| `GCP_DEPLOY_ACCOUNT` | `production` 환경 비밀값 | `deploy` |

## plasurf-infra에서 준비할 것

- Cloud SQL을 적용하고 마이그레이션을 실행한다.
- 비밀값을 등록한 뒤 `enable_admin_api`로 `plasurf-admin-api` 서비스를 만든다. 처음 쓸 `admin_api_image`는 이 저장소의 `image.yml`이 올린 이미지다.
- `enable_github_actions`가 켜져 있으면 배포 계정이 함께 생긴다. 값은 `terraform output github_deploy_accounts`로 본다.
- 배포 계정은 이 저장소의 `production` 환경 작업만 쓸 수 있다. 환경 이름을 바꾸면 infra의 허용 조건도 바꾼다.

## 이 워크플로가 하지 않는 것

- DB 마이그레이션. `plasurf-infra`의 마이그레이션 워크플로에서 먼저 실행한다.
- 최초 `OWNER` 발급 Job의 이미지 변경. Job은 Terraform의 `admin_api_image`를 쓰므로, 발급 전에 서비스에 배포한 것과 같은 digest를 지정한다. 절차는 `plasurf-infra/terraform/environments/production/README.md`에 있다.
