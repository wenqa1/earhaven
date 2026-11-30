import copy
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.parse import unquote

import ai_model
import ai_review

REPO = "wenqa1/earhaven"
HEAD = "a" * 40
BASE = "b" * 40
FRESH_HEAD = "c" * 40
PATH = "native/android/app/src/main/Song.kt"
EVENT = {"repository": {"full_name": REPO, "default_branch": "main", "private": False}}
RUN = {"id": 101, "event": "pull_request", "path": ".github/workflows/ci.yml", "head_sha": HEAD,
       "status": "completed", "conclusion": "success", "run_attempt": 1,
       "pull_requests": [{"number": 13, "head": {"sha": HEAD}, "base": {"sha": BASE}}]}
PULL = {"number": 13, "state": "open", "draft": False, "head": {"sha": HEAD, "repo": EVENT["repository"]},
        "base": {"sha": BASE, "ref": "main", "repo": EVENT["repository"]}, "author_association": "OWNER",
        "user": {"login": "owner", "type": "User"}, "title": "本地音频修复", "body": "修复列表排序。", "changed_files": 1}
ISSUE = {"number": 15, "state": "open", "title": "排序界面异常", "body": "列表应按创建顺序显示。",
         "user": {"login": "owner", "type": "User"}, "author_association": "OWNER", "updated_at": "2026-11-30T10:10:10Z"}
CHANGE = {"filename": PATH, "status": "modified", "additions": 1, "deletions": 1, "changes": 2,
          "patch": "@@ -10,2 +10,2 @@\n-old line\n+new line\n context"}
RESULT = {"summary": "调整歌曲列表。", "assessment": "仍需验收用户操作。", "risk": "medium",
          "findings": [{"path": PATH, "line": 10, "reason": "核对排序原则。"}], "tests": ["运行列表回归用例。"]}
CONFIG = {"AI_BASE_URL": "https://model.example.invalid/v1", "AI_API_KEY": "TEST_ONLY_PLACEHOLDER",
          "AI_MODEL": "mock-review", "GH_TOKEN": "TEST_ONLY_GITHUB_PLACEHOLDER", "GITHUB_RUN_ID": "123"}


class FakeGitHub:
    def __init__(self):
        self.pull = copy.deepcopy(PULL)
        self.issue = copy.deepcopy(ISSUE)
        self.run = copy.deepcopy(RUN)
        self.latest = self.run
        self.changes = [copy.deepcopy(CHANGE)]
        self.labels = set()
        self.comments = {13: [], 15: []}
        self.permission = "admin"
        self.writes = []

    def pages(self, endpoint, max_pages=10):
        if endpoint == "/pulls/13/files":
            return iter(copy.deepcopy(self.changes))
        if endpoint.endswith("/comments"):
            return iter(copy.deepcopy(self.comments[int(endpoint.split("/")[2])]))
        raise AssertionError(endpoint)

    def call(self, method, endpoint, payload=None):
        if method == "GET":
            if endpoint == "/pulls/13":
                return copy.deepcopy(self.pull)
            if endpoint == "/issues/13":
                return {"labels": [{"name": item} for item in self.labels]}
            if endpoint == "/issues/15":
                return copy.deepcopy(self.issue)
            if endpoint.startswith("/collaborators/"):
                return {"role_name": self.permission}
            if endpoint.startswith("/actions/workflows/ci.yml/runs?"):
                return {"workflow_runs": [copy.deepcopy(self.latest)]}
            if endpoint == "/actions/runs/101":
                return copy.deepcopy(self.run)
            if endpoint.startswith("/actions/runs/101/attempts/"):
                return {"jobs": [{"name": "Native checks", "conclusion": self.run["conclusion"]}]}
            if endpoint.startswith("/issues?state=all"):
                return []
            if endpoint.startswith("/actions/workflows/ai-review.yml/runs?"):
                return {"total_count": 0, "workflow_runs": []}
        if method == "POST" and endpoint.endswith("/labels"):
            self.labels.update(payload["labels"])
        elif method == "DELETE" and "/labels/" in endpoint:
            self.labels.discard(unquote(endpoint.rsplit("/", 1)[1]))
        elif method == "POST" and endpoint.endswith("/comments"):
            number = int(endpoint.split("/")[2])
            self.comments[number].append({"id": 1000 + number, "user": {"login": ai_review.BOT}, "body": payload["body"]})
        elif method == "PATCH" and endpoint.startswith("/issues/comments/"):
            number = int(endpoint.rsplit("/", 1)[1]) - 1000
            self.comments[number][0]["body"] = payload["body"]
        else:
            raise AssertionError((method, endpoint))
        self.writes.append((method, endpoint))


class ReviewTest(unittest.TestCase):
    def setUp(self):
        self.github = FakeGitHub()

    def from_ci(self, enabled=True):
        return ai_review.prepare(self.github, {**EVENT, "workflow_run": self.github.run}, "workflow_run", REPO, enabled)

    def test_disabled_default_leaves_native_checks_and_codex(self):
        with patch.object(ai_review, "request_model") as model:
            self.assertIsNone(self.from_ci(False))
            self.assertIn("关闭状态", self.github.comments[13][0]["body"])
            self.assertIn("等待 Codex 审核", self.github.labels)
            model.assert_not_called()

    def test_failed_ci_and_draft_never_get_a_model_target(self):
        self.github.run["conclusion"] = "failure"
        self.assertIsNone(self.from_ci())
        self.assertIn("自动检查失败", self.github.labels)
        self.github.pull["draft"] = True
        self.assertIsNone(self.from_ci())
        self.assertIn("草稿 PR", self.github.comments[13][0]["body"])
        self.assertEqual(len(self.github.comments[13]), 1)

    def test_owner_report_is_reused_for_identical_version(self):
        target = self.from_ci()
        self.assertIsNotNone(target)
        with patch.object(ai_review, "request_model", return_value=RESULT) as model:
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "complete")
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "duplicate")
            model.assert_called_once()
        self.assertEqual(len(self.github.comments[13]), 1)
        self.assertIn("AI 初审完成", self.github.labels)

    def test_model_failure_is_explicit_and_same_input_does_not_rebill(self):
        target = self.from_ci()
        with patch.object(ai_review, "request_model", side_effect=ai_model.Unavailable("模型请求失败。")) as model:
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "unavailable")
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "duplicate")
            model.assert_called_once()
        self.assertIn("AI 初审不可用", self.github.labels)
        self.assertIn("等待 Codex 审核", self.github.labels)
        self.assertNotIn("AI 初审完成", self.github.labels)

    def test_untrusted_manual_trigger_and_fork(self):
        self.github.permission = "write"
        event = {**EVENT, "inputs": {"kind": "pull", "number": "13", "revision": HEAD}}
        with self.assertRaises(PermissionError):
            ai_review.prepare(self.github, event, "workflow_dispatch", REPO, True,
                              actor="external", triggering_actor="external", ref="refs/heads/main")
        self.github.run["pull_requests"] = []
        self.assertIsNone(self.from_ci())
        self.assertEqual(self.github.writes, [])
        self.github.pull["head"]["repo"] = {"full_name": "public/fork", "private": False}
        info = {**EVENT, "number": 13, "pull_request": self.github.pull, "action": "opened"}
        self.assertIsNone(ai_review.prepare(self.github, info, "pull_request_target", REPO, True))
        self.assertIn("等待 Codex 审核", self.github.labels)

    def test_stale_run_and_policy_change(self):
        self.github.changes[0]["filename"] = ".github/workflows/ci.yml"
        self.assertIsNone(self.from_ci())
        self.assertIn("风险：严重", self.github.labels)
        self.github.pull["head"]["sha"] = FRESH_HEAD
        with self.assertRaises(ai_review.Stale):
            self.from_ci()
        info = {**EVENT, "number": 13, "pull_request": self.github.pull, "action": "synchronize"}
        ai_review.prepare(self.github, info, "pull_request_target", REPO, True)
        self.assertIn(FRESH_HEAD, self.github.comments[13][0]["body"])
        self.assertIn("等待自动检查", self.github.labels)

    def test_url_audit_and_missing_patch_stop_before_network(self):
        target = self.from_ci()
        self.github.changes[0]["patch"] = None
        with patch.object(ai_review, "request_model") as model:
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "unavailable")
            model.assert_not_called()
        self.assertIn("补丁缺失", self.github.comments[13][0]["body"])
        with self.assertRaises(ai_model.Unavailable):
            ai_model.bounded_input({"comment": "Login test-person@example.invalid"})
        with self.assertRaises(ai_model.Unavailable):
            ai_model.model_endpoint("https://example.invalid/?redirect=yes")

    def test_author_supplement_and_bot_loop(self):
        event = {**EVENT, "issue": self.github.issue, "sender": {"type": "Bot"}, "comment": {"user": {"login": ai_review.BOT}}}
        self.assertIsNone(ai_review.prepare(self.github, event, "issue_comment", REPO, True))
        event["sender"] = {"type": "User", "login": "owner"}
        event["comment"]["user"]["login"] = "owner"
        target = ai_review.prepare(self.github, event, "issue_comment", REPO, True)
        result = {**RESULT, "findings": [{"path": "", "line": 0, "reason": "补充复现步骤。"}]}
        with patch.object(ai_review, "request_model", return_value=result) as model:
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "complete")
            self.github.issue["updated_at"] = "2026-11-30T10:10:11Z"
            target = ai_review.prepare(self.github, event, "issue_comment", REPO, True)
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "duplicate")
            model.assert_called_once()
        self.assertEqual(len(self.github.comments[15]), 1)

    def test_untrusted_model_output_is_inert_and_has_real_locations(self):
        result = {**RESULT, "summary": "[点击](javascript:run) @owner <img>"}
        valid = ai_model.checked_report(result, {PATH: {10}}, True)
        report = ai_review.completed_report(ai_review.target_for_pull(PULL, "medium"), valid)
        self.assertNotIn("@owner", report)
        self.assertNotIn("<img>", report)
        self.assertIn(r"\[点击\]", report)
        with self.assertRaises(ai_model.Unavailable):
            ai_model.checked_report(RESULT, {PATH: {9}}, True)
        with self.assertRaises(ai_model.Unavailable):
            ai_model.checked_report({**RESULT, "summary": "包含 TEST_ONLY_PLACEHOLDER"}, {PATH: {10}}, True,
                                    secrets=("TEST_ONLY_PLACEHOLDER",))

    def test_logs_private_paths_nas_and_unpunctuated_credentials_are_rejected(self):
        for evidence in (
            "登录密码 qA71k22p",
            "服务器地址 203.0.113.9:5021",
            "打开 /storage/emulated/0/Music/example.mp3",
            "https://github.com/user-attachments/files/1/trace.log",
            'val loginPassword = "fixturepass"',
            "FATAL EXCEPTION: main\nat android.example.run()",
        ):
            with self.subTest(evidence=evidence), self.assertRaises(ai_model.Unavailable):
                ai_model.bounded_input({"content": evidence})

    def test_same_revision_resuming_draft_does_not_leave_stale_waiting_status(self):
        target = self.from_ci()
        with patch.object(ai_review, "request_model", return_value=RESULT) as model:
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "complete")
            self.github.pull["draft"] = True
            self.from_ci()
            self.github.pull["draft"] = False
            event = {**EVENT, "number": 13, "pull_request": self.github.pull, "action": "ready_for_review"}
            ai_review.prepare(self.github, event, "pull_request_target", REPO, True)
            self.assertEqual(ai_review.review(self.github, self.from_ci(), EVENT, REPO, CONFIG), "duplicate")
            model.assert_called_once()
        self.assertNotIn("等待自动检查", self.github.labels)
        self.assertIn("等待 Codex 审核", self.github.labels)

    def test_edit_invalidates_report_and_verifies_input_before_paid_call(self):
        target = self.from_ci()
        with patch.object(ai_review, "request_model", return_value=RESULT):
            self.assertEqual(ai_review.review(self.github, target, EVENT, REPO, CONFIG), "complete")
        self.github.pull["body"] = "修改问题说明。"
        event = {**EVENT, "number": 13, "pull_request": self.github.pull, "action": "edited"}
        ai_review.prepare(self.github, event, "pull_request_target", REPO, True)
        self.assertNotIn("AI 初审完成", self.github.labels)
        self.assertIn("等待 Codex 审核", self.github.labels)
        target = self.from_ci()

        def edit_before_call(*args):
            self.github.pull["body"] = "另一条说明。"
            return True

        self.github.comments[13].clear()
        with patch.object(ai_review, "rolling_budget", side_effect=edit_before_call), patch.object(ai_review, "request_model") as model:
            with self.assertRaises(ai_review.Stale):
                ai_review.review(self.github, target, EVENT, REPO, CONFIG)
            model.assert_not_called()

    def test_http_retry_is_bounded(self):
        failure = HTTPError("https://model.example.invalid", 503, "unavailable", {}, None)
        with patch.object(ai_model, "json_request", side_effect=failure) as request, patch.object(ai_model.time, "sleep"):
            with self.assertRaises(ai_model.Unavailable):
                ai_model.request_model(CONFIG["AI_BASE_URL"], CONFIG["AI_API_KEY"], CONFIG["AI_MODEL"], "evidence")
        self.assertEqual(request.call_count, 2)


if __name__ == "__main__":
    unittest.main()
