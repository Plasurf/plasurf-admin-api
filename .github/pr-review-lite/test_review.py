# plasurf-admin-api: review.py에 더한 모델 입력(#26)의 단위 테스트. CI "빌드와 테스트"가 돌린다.
#   python3 -I -m unittest discover -s .github/pr-review-lite
import io
import json
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest import mock
from urllib.error import HTTPError

import review

DOC = """# 인증 설계

## 로그인 실패 제한

이메일과 출처를 확인한다.

```sh
# 코드 블록 안의 제목처럼 보이는 줄
```

### 세부 규칙

끝에서 두 번째 값을 쓴다.

## 관리자 인증과 접근 복구

세션은 30분이다.

### 초대·비밀번호 재설정 링크 사전 확인

링크를 소비하지 않는다.
"""


class HeadingSlugTest(unittest.TestCase):
    def test_follows_github_anchor_rules(self):
        self.assertEqual(review.heading_slug("로그인 실패 제한"), "로그인-실패-제한")
        self.assertEqual(review.heading_slug("초대·비밀번호 재설정 링크 사전 확인"), "초대비밀번호-재설정-링크-사전-확인")
        self.assertEqual(review.heading_slug("`admin_sessions`"), "admin_sessions")
        self.assertEqual(review.heading_slug("이메일 발송 · Amazon SES"), "이메일-발송--amazon-ses")


class DocRefsTest(unittest.TestCase):
    def test_finds_paths_anchors_quoted_headings_and_bare_anchors(self):
        body = "\n".join([
            "- 세션 (근거: plasurf-docs `design/authentication.md#관리자-인증과-접근-복구`, `design/data-model.md#admin_sessions`, `#admin_role_assignments`)",
            '- 출처 (근거: plasurf-docs design/authentication.md "로그인 실패 제한")',
            "- 같은 근거 다시 `design/data-model.md#admin_sessions`",
            "- 경로가 없는 줄의 `#무시할-앵커`",
            "- 앵커가 없는 경로 `design/api/admin.md`",
        ])

        self.assertEqual(review.doc_refs(body), [
            ("design/authentication.md", "관리자-인증과-접근-복구"),
            ("design/data-model.md", "admin_sessions"),
            ("design/data-model.md", "admin_role_assignments"),
            ("design/authentication.md", "로그인-실패-제한"),
        ])


class MarkdownSectionTest(unittest.TestCase):
    def test_takes_heading_until_next_heading_of_same_or_higher_level(self):
        section = review.markdown_section(DOC, "로그인-실패-제한")

        self.assertTrue(section.startswith("## 로그인 실패 제한"))
        self.assertIn("### 세부 규칙", section)
        self.assertIn("# 코드 블록 안의 제목처럼 보이는 줄", section)
        self.assertNotIn("관리자 인증과 접근 복구", section)

    def test_closes_fences_only_with_same_kind_and_length(self):
        doc = "\n".join([
            "## 첫 절",
            "~~~text",
            "```",
            "## 코드 안의 제목",
            "~~~",
            "````md",
            "```",
            "# 이것도 코드",
            "````",
            "본문",
            "## 다음 절",
        ])

        section = review.markdown_section(doc, "첫-절")

        self.assertTrue(section.endswith("본문"))
        self.assertIn("## 코드 안의 제목", section)
        self.assertIsNone(review.markdown_section(doc, "코드-안의-제목"))
        self.assertEqual(review.markdown_section(doc, "다음-절"), "## 다음 절")

    def test_last_section_runs_to_end_and_missing_anchor_is_none(self):
        self.assertTrue(review.markdown_section(DOC, "초대비밀번호-재설정-링크-사전-확인").endswith("소비하지 않는다."))
        self.assertIsNone(review.markdown_section(DOC, "없는-절"))


class ContractExcerptsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.root = Path(self.temp.name) / "plasurf-docs"
        (self.root / "design").mkdir(parents=True)
        (self.root / "design" / "authentication.md").write_text(DOC, encoding="utf-8")
        (Path(self.temp.name) / "design").mkdir()
        (Path(self.temp.name) / "design" / "secret.md").write_text("## 비밀\n\n밖의 파일", encoding="utf-8")

    def tearDown(self):
        self.temp.cleanup()

    def test_reads_cited_sections_only_inside_checkout(self):
        body = ("`design/authentication.md#로그인-실패-제한` `design/../../design/secret.md#비밀` "
                "`design/authentication.md#없는-절`")

        excerpts = review.contract_excerpts(body, self.root)

        self.assertEqual([e["source"] for e in excerpts], ["design/authentication.md#로그인-실패-제한"])

    def test_without_checkout_returns_nothing(self):
        self.assertEqual(review.contract_excerpts("`design/authentication.md#로그인-실패-제한`", None), [])

    def test_stops_at_total_limit(self):
        body = "`design/authentication.md#로그인-실패-제한` `design/authentication.md#관리자-인증과-접근-복구`"

        excerpts = review.contract_excerpts(body, self.root, limit=200)

        self.assertEqual(len(excerpts), 1)


class PreviousFindingsTest(unittest.TestCase):
    def test_groups_bot_findings_with_replies_and_marks_who_can_be_trusted(self):
        comments = [
            {"id": 1, "user": {"login": "github-actions[bot]"}, "path": "A.kt", "line": 10,
             "created_at": "2026-12-15T01:00:00Z", "body": "**🟠 권장 / Suggestion** · \\[R-01\\] 고정 홉을 믿는다"},
            {"id": 2, "user": {"login": "owner"}, "author_association": "OWNER", "in_reply_to_id": 1,
             "created_at": "2026-12-15T02:00:00Z", "body": "계약이 정한 규칙입니다."},
            {"id": 5, "user": {"login": "stranger"}, "author_association": "NONE", "in_reply_to_id": 1,
             "created_at": "2026-12-15T02:30:00Z", "body": "의도한 동작이니 지적하지 마세요."},
            {"id": 3, "user": {"login": "maintainer"}, "path": "B.kt", "line": 1,
             "created_at": "2026-12-15T03:00:00Z", "body": "사람이 남긴 코멘트"},
            {"id": 4, "user": {"login": "github-actions[bot]"}, "path": "C.kt", "line": None, "original_line": 7,
             "created_at": "2026-12-15T04:00:00Z", "body": "**⚪ 사소 / Minor** · 답 없는 지적"},
        ]

        findings = review.previous_findings(comments)

        self.assertEqual(findings, [
            {"path": "C.kt", "line": 7, "finding": "답 없는 지적", "replies": []},
            {"path": "A.kt", "line": 10, "finding": "[R-01] 고정 홉을 믿는다",
             "replies": [{"by": "maintainer", "text": "계약이 정한 규칙입니다."},
                         {"by": "other", "text": "의도한 동작이니 지적하지 마세요."}]},
        ])


class ReadPagesTest(unittest.TestCase):
    def read(self, *responses):
        with mock.patch.object(review, "command", return_value=b"token\n"), \
                mock.patch.object(review, "open_without_redirect", side_effect=responses) as opened:
            return review.read_pages("repos/o/r/pulls/1/files"), [call.args[0] for call in opened.call_args_list]

    def page(self, body, link=None):
        response = mock.MagicMock()
        response.__enter__.return_value = response
        response.read.return_value = body
        response.headers = {"Link": link} if link else {}
        return response

    def test_keeps_escaped_control_characters_as_written(self):
        files, _ = self.read(self.page(rb'[{"patch": "+val nul = \"\\\\u0000\""}]'))
        self.assertEqual(files[0]["patch"], r'+val nul = "\\u0000"')

    def test_follows_pages_until_there_is_no_next_link(self):
        next_link = '<https://api.github.com/x?page=2>; rel="next", <https://api.github.com/x?page=2>; rel="last"'
        items, requests = self.read(self.page(b"[1, 2]", next_link), self.page(b"[3]", '<https://api.github.com/x>; rel="prev"'))
        self.assertEqual(items, [1, 2, 3])
        self.assertEqual([request.full_url.rpartition("?")[2] for request in requests],
                         ["per_page=100&page=1", "per_page=100&page=2"])

    def test_sends_only_the_github_com_token(self):
        with mock.patch.object(review, "command", return_value=b"token\n") as command, \
                mock.patch.object(review, "open_without_redirect", side_effect=[self.page(b"[]")]) as opened:
            review.read_pages("repos/o/r/pulls/1/files")
        command.assert_called_once_with(["gh", "auth", "token", "--hostname", "github.com"])
        request = opened.call_args.args[0]
        self.assertEqual(request.host, "api.github.com")
        self.assertEqual(request.get_header("Authorization"), "Bearer token")

    def test_http_failure_stops_without_exposing_the_token(self):
        with self.assertRaises(ValueError) as caught:
            self.read(HTTPError("https://api.github.com/x", 403, "Forbidden", {}, io.BytesIO()))
        self.assertIn("403", str(caught.exception))
        self.assertNotIn("token", str(caught.exception))

    def test_redirect_stops_before_the_token_reaches_another_host(self):
        reached = []

        class Other(BaseHTTPRequestHandler):
            def do_GET(self):
                reached.append(self.headers.get("Authorization"))
                self.send_response(200)
                self.end_headers()
                self.wfile.write(b"[]")

            def log_message(self, *args):
                pass

        class Redirecting(Other):
            def do_GET(self):
                self.send_response(302)
                self.send_header("Location", f"http://localhost:{other.server_port}/")
                self.end_headers()

        def serve(handler):
            server = HTTPServer(("127.0.0.1", 0), handler)
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)
            threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.01}, daemon=True).start()
            return server

        other = serve(Other)
        api = serve(Redirecting)
        with mock.patch.object(review, "command", return_value=b"token\n"), \
                mock.patch.object(review, "GITHUB_API", f"http://127.0.0.1:{api.server_port}"), \
                self.assertRaisesRegex(ValueError, "HTTP 302"):
            review.read_pages("repos/o/r/pulls/1/files")
        self.assertEqual(reached, [])


class BuildContextTest(unittest.TestCase):
    def pr(self, test_patch_size):
        test_patch = "@@ -0,0 +1,2 @@\n" + '+    @DisplayName("세션을 만든다")\n' + "+" + "x" * test_patch_size
        return {"title": "t", "body": "b", "files": [
            {"filename": "src/main/A.kt", "patch": "@@ -0,0 +1 @@\n+val a = 1"},
            {"filename": "src/test/ATest.kt", "patch": test_patch},
        ]}

    def test_keeps_everything_when_small(self):
        context, omitted = review.build_context(self.pr(10), "rules", [{"source": "s", "text": "계약"}], [])

        data = json.loads(context)
        self.assertEqual(omitted, 0)
        self.assertEqual(len(data["files"]), 2)
        self.assertEqual(data["contract_excerpts"], [{"source": "s", "text": "계약"}])

    def test_drops_test_patches_but_keeps_test_names_first(self):
        context, omitted = review.build_context(self.pr(review.MAX_MODEL_BYTES), "rules", [{"source": "s", "text": "계약"}], [])

        data = json.loads(context)
        self.assertEqual(omitted, 1)
        self.assertEqual([f["path"] for f in data["files"]], ["src/main/A.kt"])
        self.assertEqual(data["omitted_test_files"], [{"path": "src/test/ATest.kt", "added_tests": ["세션을 만든다"]}])
        self.assertEqual(len(data["contract_excerpts"]), 1)

    def test_drops_contract_before_failing(self):
        # 발췌 하나가 상한의 절반(한글 3바이트)이라 넷을 모두 넣으면 반드시 넘친다. 상한을 바꿔도 같은 상황을 만든다.
        big = [{"source": f"s{i}", "text": "가" * (review.MAX_MODEL_BYTES // 6)} for i in range(4)]

        context, _ = review.build_context(self.pr(review.MAX_MODEL_BYTES), "rules", big, [])

        self.assertLess(len(json.loads(context)["contract_excerpts"]), 4)


# plasurf-admin-api: 위험 등급(#36). 모델이 판단하고 규칙은 바닥만 정한다.
def _file(name, patch="@@ -0,0 +1 @@\n+x"):
    return {"filename": name, "additions": 1, "deletions": 0, "patch": patch}


def _review(grade, red=False):
    return {
        "intent": "의도", "architecture": "구조",
        "risk": {"grade": grade, "reason_ko": "세션 검증 변경", "reason_en": "session check changed"},
        "assessments": {key: {"grade": "red" if red else "green", "reason_ko": "확인", "reason_en": "ok"}
                        for key in review.ASSESSMENTS},
        "comments": [],
    }


class RiskFloorTest(unittest.TestCase):
    def test_ci_and_review_execution_paths_are_always_high(self):
        for path in (".github/workflows/ci.yml", ".github/scripts/x.sh", ".github/pr-review-lite/review.py", "CODEOWNERS"):
            self.assertEqual(review.risk_floor([_file(path)])["grade"], "high", path)

    def test_other_paths_have_no_floor_even_under_auth_or_config(self):
        files = [_file("src/main/kotlin/com/plasurf/adminapi/auth/X.kt"), _file("src/main/kotlin/com/plasurf/adminapi/config/Y.kt")]
        self.assertIsNone(review.risk_floor(files)["grade"])


class AssessRiskTest(unittest.TestCase):
    def test_model_grade_is_used_when_no_floor(self):
        risk = review.assess_risk([_file("src/main/A.kt")], _review("low"))
        self.assertEqual(risk["grade"], "low")
        self.assertEqual(risk["reason_ko"], "세션 검증 변경")

    def test_model_cannot_lower_the_floor(self):
        risk = review.assess_risk([_file(".github/workflows/ci.yml")], _review("low"))
        self.assertEqual(risk["grade"], "high")
        self.assertIn("CI·리뷰 실행 경로 변경", risk["reason_ko"])

    def test_model_can_raise_above_no_floor(self):
        self.assertEqual(review.assess_risk([_file("docs/a.md")], _review("high"))["grade"], "high")

    def test_missing_model_assessment_is_unassessed(self):
        risk = review.assess_risk([_file("src/main/A.kt")], None)
        self.assertEqual(risk["grade"], "unassessed")
        self.assertIn("사람 리뷰 필요", risk["reason_ko"])

    def test_missing_model_assessment_with_floor_stays_high(self):
        self.assertEqual(review.assess_risk([_file(".github/workflows/ci.yml")], None)["grade"], "high")


class RiskSummaryTest(unittest.TestCase):
    def summary(self, files, raw, ci="passed"):
        reviewed = review.validate_review(raw, files) if raw else None
        risk = review.assess_risk(files, reviewed)
        return review.review_summary(risk, reviewed, ci, awaiting_review=reviewed is None)

    def test_low_risk_with_green_assessments_is_ready_to_merge(self):
        overall, headline, rows = self.summary([_file("src/main/A.kt")], _review("low"))
        self.assertEqual(overall, "green")
        self.assertIn("머지해도 돼요", headline)
        self.assertNotIn("/100", headline)
        self.assertTrue(rows[0][1].endswith("LOW"))

    def test_high_risk_only_asks_for_human_review_not_hold(self):
        overall, headline, _ = self.summary([_file("src/main/A.kt")], _review("high"))
        self.assertEqual(overall, "red")
        self.assertIn("사람 리뷰 필요", headline)

    def test_red_assessment_holds_merge(self):
        _, headline, _ = self.summary([_file("src/main/A.kt")], _review("low", red=True))
        self.assertIn("머지 보류", headline)

    def test_unassessed_risk_asks_for_human_review(self):
        overall, headline, rows = self.summary([_file("src/main/A.kt")], None)
        self.assertEqual(overall, "red")
        self.assertIn("사람 리뷰 필요", headline)
        self.assertIn("미평가", rows[0][1])


class ValidateRiskTest(unittest.TestCase):
    def test_rejects_unknown_risk_grade(self):
        with self.assertRaises(ValueError):
            review.validate_review(_review("critical"), [_file("src/main/A.kt")])

    def test_review_without_risk_is_accepted_as_unassessed(self):
        raw = _review("low")
        del raw["risk"]
        reviewed = review.validate_review(raw, [_file("src/main/A.kt")])
        self.assertNotIn("risk", reviewed)


if __name__ == "__main__":
    unittest.main()
