"""배포 스크립트 테스트. 실제 GitHub, GCP, 이미지 저장소는 부르지 않는다.

실행: python3 -I -m unittest discover -s .github/scripts
"""

import json
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent
DIGEST = "sha256:" + "a" * 64
PROJECT = "secret-project"
TOKEN = "test-only-token"

# --jq 식까지 실제 jq로 돌려, 스크립트가 응답을 읽는 방법을 함께 확인한다.
FAKE_GH = r"""#!/usr/bin/env python3
import json, os, subprocess, sys
args = sys.argv[1:]
path = next(a for a in args[1:] if a.startswith("repos/"))
answers = json.load(open(os.environ["FAKE_ANSWERS"]))
if path not in answers:
    sys.exit("gh: Not Found (HTTP 404) " + path)
body = json.dumps(answers[path])
if "--jq" in args:
    done = subprocess.run(["jq", "-r", args[args.index("--jq") + 1]], input=body, text=True, stdout=subprocess.PIPE, check=True)
    body = done.stdout
sys.stdout.write(body)
"""

# 트래픽을 리비전 이름이나 LATEST(최신으로 준비된 리비전)에 배정하는 Cloud Run을 흉내 낸다.
# LATEST에 배정돼 있으면 새 리비전이 준비되는 즉시 트래픽이 넘어가고, --no-traffic은 그 배정을 지금 리비전에 고정한다.
FAKE_GCLOUD = r"""#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
token = open(args[args.index("--access-token-file") + 1]).read()
work = os.environ["FAKE_WORK"]
line = " ".join(args[args.index("run"):])
with open(work + "/calls", "a") as calls:
    calls.write(line + "\n")
if token != os.environ["TOKEN"] or os.environ["TOKEN"] in " ".join(args):
    sys.exit("token")
if os.environ.get("FAKE_FAIL") and os.environ["FAKE_FAIL"] in line:
    sys.exit("ERROR projects/123456/x secret-project https://svc-abc.a.run.app/path")
service = json.load(open(work + "/service"))
traffic, ready = service["traffic"], service["ready"]
if "describe" in args:
    routes = [{"percent": percent, "revisionName": ready if name == "LATEST" else name} for name, percent in traffic.items()]
    print(json.dumps({"status": {"traffic": routes, "latestCreatedRevisionName": service["created"], "latestReadyRevisionName": ready}}))
elif "update" in args:
    if "--no-traffic" in args and "LATEST" in traffic:
        traffic[ready] = traffic.pop("LATEST")
    service["created"] = "new"
    if os.environ.get("FAKE_NOT_READY") is None:
        service["ready"] = "new"
elif "--to-latest" in args and os.environ.get("FAKE_STUCK") is None:
    service["traffic"] = {"LATEST": 100}
json.dump(service, open(work + "/service", "w"))
"""

FAKE_DOCKER = r"""#!/usr/bin/env python3
import os, sys
if sys.argv[1] == "login":
    sys.exit(0 if sys.stdin.read() == os.environ["TOKEN"] else "login")
with open(os.environ["FAKE_WORK"] + "/calls", "a") as calls:
    calls.write("inspect " + sys.argv[4] + "\n")
print(os.environ["FAKE_DIGEST"])
"""


def git(cwd, *args):
    env = {"PATH": os.environ["PATH"], "HOME": str(cwd), "GIT_CONFIG_NOSYSTEM": "1"}
    for who in ("AUTHOR", "COMMITTER"):
        env |= {f"GIT_{who}_NAME": "test", f"GIT_{who}_EMAIL": "test@example.com"}
    return subprocess.run(["git", *args], cwd=cwd, env=env, check=True, text=True, stdout=subprocess.PIPE).stdout.strip()


class ScriptTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name)
        (self.work / "bin").mkdir()

    def fake(self, name, code):
        path = self.work / "bin" / name
        path.write_text(code)
        path.chmod(0o755)

    def run_script(self, name, *args, cwd=None, **env):
        self.summary = self.work / "summary"
        self.summary.write_text("")
        base = {
            "PATH": f"{self.work / 'bin'}:{os.environ['PATH']}",
            "HOME": str(self.work),
            "RUNNER_TEMP": str(self.work),
            "GITHUB_STEP_SUMMARY": str(self.summary),
            "GITHUB_OUTPUT": str(self.work / "output"),
        }
        done = subprocess.run(
            [str(SCRIPTS / name), *args], cwd=cwd or self.work, env=base | env, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT
        )
        return done.returncode, done.stdout


class VerifyReleaseTest(ScriptTest):
    def setUp(self):
        super().setUp()
        self.fake("gh", FAKE_GH)
        infra = self.work / "infra"
        origin = self.work / "origin"
        for repo in (infra, origin):
            repo.mkdir()
            git(repo, "init", "-q", "-b", "main")
        (infra / "migrations/sql").mkdir(parents=True)
        self.infra = infra
        self.origin = origin
        # V9 다음이 V10이라 글자 순서로 고르면 틀린다.
        self.old = self.commit("이전", self.migration("V9__a.sql"))
        self.pointer = self.migration("V10__b.sql")
        self.new = self.commit("새 기능 | `x` <b>", self.pointer)
        git(origin, "branch", "side", self.new)
        git(origin, "tag", "v1.2.3", self.new)
        self.repo = self.work / "repo"
        self.clone()
        self.answers = {
            f"repos/o/r/actions/workflows/ci.yml/runs?head_sha={self.new}&branch=main&event=push&status=success": {"total_count": 1},
            f"repos/o/r/commits/{self.new}/statuses?per_page=100": [self.status(DIGEST)],
            "repos/o/r/environments/production": {
                "can_admins_bypass": False,
                "protection_rules": [{"type": "required_reviewers", "prevent_self_review": False, "reviewers": [{"type": "User"}]}],
                "deployment_branch_policy": {"custom_branch_policies": True},
            },
            "repos/o/r/environments/production/deployment-branch-policies": {"branch_policies": [{"type": "tag", "name": "v*"}]},
            "repos/o/r/deployments?environment=production&per_page=100": [
                {"id": 2, "sha": self.new, "ref": "v1.2.2"},
                {"id": 1, "sha": self.old, "ref": "v1.2.1"},
            ],
            "repos/o/r/deployments/2/statuses?per_page=1": [{"state": "failure"}],
            "repos/o/r/deployments/1/statuses?per_page=1": [{"state": "inactive"}],
        }

    def migration(self, name):
        (self.infra / "migrations/sql" / name).write_text("")
        git(self.infra, "add", "-A")
        git(self.infra, "commit", "-qm", name)
        return git(self.infra, "rev-parse", "HEAD")

    def commit(self, message, pointer):
        git(self.origin, "update-index", "--add", "--cacheinfo", f"160000,{pointer},plasurf-infra")
        git(self.origin, "commit", "-qm", message)
        return git(self.origin, "rev-parse", "HEAD")

    def clone(self):
        git(self.work, "clone", "-q", str(self.origin), "repo")
        git(self.work, "clone", "-q", str(self.infra), "repo/plasurf-infra")

    @staticmethod
    def status(digest, login="github-actions[bot]"):
        return {"context": "이미지 digest", "state": "success", "creator": {"login": login}, "description": digest}

    def verify(self, tag="v1.2.3"):
        answers = self.work / "answers"
        answers.write_text(json.dumps(self.answers))
        return self.run_script("verify-release.sh", tag, cwd=self.repo, GITHUB_REPOSITORY="o/r", FAKE_ANSWERS=str(answers))

    def assert_stopped(self, message, tag="v1.2.3"):
        code, output = self.verify(tag)
        self.assertNotEqual(code, 0, output)
        self.assertIn(f"::error::{message}", output)
        self.assertFalse((self.work / "output").exists())

    def answer(self, prefix):
        return next(key for key in self.answers if key.startswith(prefix))

    def test_summarizes_for_approver(self):
        code, output = self.verify()
        self.assertEqual(code, 0, output)
        self.assertEqual((self.work / "output").read_text(), f"sha={self.new}\ndigest={DIGEST}\n")
        summary = self.summary.read_text()
        self.assertIn("이 커밋 V10, 직전 배포 V9", summary)
        # 실패한 배포는 건너뛰고 마지막으로 성공한 배포를 쓴다.
        self.assertIn(f"| 롤백 대상 (직전에 성공한 배포) | v1.2.1 ({self.old[:12]}) |", summary)
        self.assertIn("Cloud Run에서 지금 트래픽을 받는 리비전과 되돌릴 리비전", summary)
        self.assertIn(f"plasurf-infra `{self.pointer[:12]}` 이후의 이미지로 돌린 마이그레이션이 성공했는지", summary)
        self.assertIn("새 기능 &#124; &#96;x&#96; &lt;b&gt;", summary)

    def test_asks_to_check_migration_even_if_version_is_same(self):
        # 번호 없는 스크립트만 바뀌면 버전이 같다.
        pointer = self.migration("afterMigrate__grants.sql")
        sha = self.commit("권한만 변경", pointer)
        git(self.origin, "tag", "v1.2.4", sha)
        git(self.repo, "fetch", "-q", "--tags", "origin")
        git(self.repo / "plasurf-infra", "fetch", "-q", "origin")
        for key in [key for key in self.answers if self.new in key]:
            self.answers[key.replace(self.new, sha)] = self.answers[key]
        self.answers["repos/o/r/deployments/2/statuses?per_page=1"] = [{"state": "success"}]
        code, output = self.verify("v1.2.4")
        self.assertEqual(code, 0, output)
        self.assertIn("이 커밋 V10, 직전 배포 V10", output)
        self.assertIn(f"plasurf-infra `{pointer[:12]}` 이후의 이미지로 돌린 마이그레이션이 성공했는지", output)

    def test_first_deployment(self):
        self.answers["repos/o/r/deployments?environment=production&per_page=100"] = []
        code, output = self.verify()
        self.assertEqual(code, 0, output)
        self.assertIn("| 롤백 대상 (직전에 성공한 배포) | 없음 |", output)
        self.assertIn("마이그레이션이 성공했는지", output)

    def test_rejects_tag(self):
        for tag in ("v1.2", "v01.2.3", "v1.2.3-rc1", "1.2.3"):
            with self.subTest(tag):
                self.assert_stopped(f"{tag} 태그는 vX.Y.Z 형식이 아닙니다", tag)
        self.assert_stopped("v9.9.9 태그가 없습니다", "v9.9.9")

    def test_rejects_commit_outside_main(self):
        git(self.origin, "update-ref", "refs/heads/main", self.old)
        self.assert_stopped(f"{self.new} 커밋은 main에 없습니다")

    def test_rejects_without_ci(self):
        self.answers[self.answer("repos/o/r/actions")] = {"total_count": 0}
        self.assert_stopped(f"{self.new} 커밋에는 main에서 성공한 CI가 없습니다")

    def test_rejects_digest(self):
        key = self.answer("repos/o/r/commits")
        for statuses in ([], [self.status(DIGEST, "someone")], [self.status("sha256:abc"), self.status(DIGEST)]):
            with self.subTest(statuses):
                self.answers[key] = statuses
                self.assert_stopped(f"{self.new} 커밋에 기록된 이미지 digest가 없습니다")

    def test_rejects_unprotected_environment(self):
        key = "repos/o/r/environments/production"
        safe = self.answers[key]
        reviewers = safe["protection_rules"][0]
        self_review = "production 환경의 자기 승인 방지가 꺼져 있는지 확인하지 못했습니다"
        for change, message in (
            ({"protection_rules": []}, "production 환경에 필수 승인자가 없습니다"),
            ({"protection_rules": [{"type": "required_reviewers", "reviewers": []}]}, "production 환경에 필수 승인자가 없습니다"),
            ({"protection_rules": [reviewers | {"prevent_self_review": True}]}, self_review),
            ({"protection_rules": [reviewers | {"prevent_self_review": None}]}, self_review),
            ({"protection_rules": [{"type": "required_reviewers", "reviewers": reviewers["reviewers"]}]}, self_review),
            ({"can_admins_bypass": True}, "production 환경에서 관리자가 승인을 건너뛸 수 있습니다"),
            ({"can_admins_bypass": None}, "production 환경에서 관리자가 승인을 건너뛸 수 있습니다"),
            ({"deployment_branch_policy": None}, "production 환경을 쓸 수 있는 ref가 v* 태그로 제한되지 않았습니다"),
        ):
            with self.subTest(change):
                self.answers[key] = safe | change
                self.assert_stopped(message)
        self.answers[key] = safe
        policies = {"branch_policies": [{"type": "tag", "name": "v*"}, {"type": "branch", "name": "main"}]}
        self.answers["repos/o/r/environments/production/deployment-branch-policies"] = policies
        self.assert_stopped("production 환경은 v* 태그만 허용해야 합니다")

    def test_stops_when_lookup_fails(self):
        for key in list(self.answers):
            # 2번 배포의 상태를 못 읽으면 1번을 직전 배포로 잘못 보여 줄 수 있다.
            with self.subTest(key):
                kept = self.answers.pop(key)
                code, output = self.verify()
                self.assertNotEqual(code, 0, output)
                self.answers[key] = kept


class DeployTest(ScriptTest):
    def setUp(self):
        super().setUp()
        self.fake("gcloud", FAKE_GCLOUD)
        self.fake("docker", FAKE_DOCKER)

    def deploy(self, traffic=None, **env):
        service = {"traffic": traffic or {"LATEST": 100}, "created": "old", "ready": "old"}
        (self.work / "service").write_text(json.dumps(service))
        (self.work / "calls").write_text("")
        base = {
            "FAKE_WORK": str(self.work), "FAKE_DIGEST": DIGEST, "TOKEN": TOKEN, "SERVICE": "svc", "REGION": "region",
            "REPOSITORY": f"region-docker.pkg.dev/{PROJECT}/images", "TAG": "v1.2.3", "SHA": "c" * 40, "DIGEST": DIGEST,
        }
        code, output = self.run_script("deploy.sh", **(base | env))
        self.calls = (self.work / "calls").read_text()
        self.traffic = json.loads((self.work / "service").read_text())["traffic"]
        self.assertNotIn(PROJECT, output)
        self.assertNotIn(TOKEN, output)
        self.assertEqual(list(self.work.glob("deploy.*")), [])
        return code, output

    def test_deploys_digest_and_moves_traffic(self):
        # 직전 배포가 끝난 상태와, 롤백해서 이전 리비전에 고정된 상태
        for traffic, previous in (({"LATEST": 100}, "old"), ({"older": 100}, "older")):
            with self.subTest(traffic):
                code, output = self.deploy(traffic)
                self.assertEqual(code, 0, output)
                self.assertIn(f"inspect region-docker.pkg.dev/{PROJECT}/images/admin-api:{'c' * 40}\n", self.calls)
                image = f"region-docker.pkg.dev/{PROJECT}/images/admin-api@{DIGEST}"
                self.assertIn(f"run services update svc --region region --image {image} --no-traffic\n", self.calls)
                self.assertEqual(self.traffic, {"LATEST": 100})
                self.assertIn(f"--to-revisions {previous}=100", self.summary.read_text())

    def test_split_traffic_has_no_rollback_command(self):
        code, output = self.deploy({"a": 50, "b": 50})
        self.assertEqual(code, 0, output)
        self.assertNotIn("--to-revisions", output)

    def test_stops_before_deploying_other_image(self):
        code, output = self.deploy(FAKE_DIGEST="sha256:" + "b" * 64)
        self.assertNotEqual(code, 0, output)
        self.assertNotIn("run services", self.calls)

    def test_keeps_traffic_when_revision_is_not_ready(self):
        code, output = self.deploy(FAKE_NOT_READY="1")
        self.assertNotEqual(code, 0, output)
        self.assertNotIn("update-traffic", self.calls)
        self.assertEqual(self.traffic, {"old": 100})
        self.assertIn("배포 전 리비전: old", self.summary.read_text())

    def test_new_revision_gets_no_traffic_before_switch(self):
        code, output = self.deploy(FAKE_FAIL="update-traffic")
        self.assertNotEqual(code, 0, output)
        self.assertEqual(self.traffic, {"old": 100})

    def test_fails_when_traffic_did_not_move(self):
        code, output = self.deploy(FAKE_STUCK="1")
        self.assertNotEqual(code, 0, output)
        self.assertIn("트래픽 100%를 받지 않습니다", output)

    def test_redacts_failure(self):
        code, output = self.deploy(FAKE_FAIL="services update svc")
        self.assertNotEqual(code, 0, output)
        self.assertIn("projects/<project>/x <project> <url>", output)
        self.assertNotIn("123456", output)


if __name__ == "__main__":
    unittest.main()
