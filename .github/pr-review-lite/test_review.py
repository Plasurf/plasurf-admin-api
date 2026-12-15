# plasurf-admin-api: review.py에 더한 모델 입력(#26)의 단위 테스트. CI "빌드와 테스트"가 돌린다.
#   python3 -I -m unittest discover -s .github/pr-review-lite
import json
import tempfile
import unittest
from pathlib import Path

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
        big = [{"source": f"s{i}", "text": "가" * 20_000} for i in range(4)]

        context, _ = review.build_context(self.pr(review.MAX_MODEL_BYTES), "rules", big, [])

        self.assertLess(len(json.loads(context)["contract_excerpts"]), 4)


if __name__ == "__main__":
    unittest.main()
