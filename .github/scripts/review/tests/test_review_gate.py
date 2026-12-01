import unittest

from review_gate import CONTEXT, confirmation_description, evaluate


HEAD = "a" * 40
OTHER = "b" * 40
BASE = "c" * 40
REPOSITORY = "wenqa1/earhaven"


class FakeGitHub:
    def __init__(self, paths, *, sha=HEAD, permission="admin", role_name="admin", statuses=None):
        self.files = paths
        self.sha = sha
        self.permission = permission
        self.role_name = role_name
        self.base = BASE
        self.statuses = statuses or []
        self.posts = []
        self.changed_files = len(paths)

    def call(self, method, endpoint, payload=None):
        if endpoint == "/pulls/17":
            return {"number": 17, "state": "open",
                    "base": {"ref": "main", "sha": self.base, "repo": {"full_name": REPOSITORY, "private": False}},
                    "head": {"sha": self.sha, "repo": {"full_name": "guest/earhaven", "private": False}},
                    "changed_files": self.changed_files}
        if endpoint.startswith("/pulls?"):
            return [self.call("GET", "/pulls/17")]
        if endpoint == "/pulls/17/files?per_page=100&page=1":
            return self.files
        if endpoint == "/collaborators/owner/permission":
            return {"permission": self.permission, "role_name": self.role_name}
        if endpoint == "/collaborators/other/permission":
            return {"permission": "write", "role_name": "write"}
        if endpoint == f"/commits/{HEAD}/statuses?per_page=100":
            return self.statuses
        if method == "POST" and endpoint == f"/statuses/{HEAD}":
            self.posts.append(payload)
            return {}
        raise AssertionError(endpoint)


class ReviewGateTests(unittest.TestCase):
    def automatic(self, api, *, fork=False):
        run = {"path": ".github/workflows/ci.yml", "event": "pull_request", "status": "completed",
               "head_sha": HEAD, "head_branch": "doc", "pull_requests": [] if fork else [{"number": 17}],
               "head_repository": {"full_name": "guest/earhaven", "private": False, "owner": {"login": "guest"}}}
        event = {"repository": {"default_branch": "main"}, "workflow_run": run}
        return evaluate(api, event, "workflow_run", "contributor", "refs/heads/main", REPOSITORY, "100")

    def manual(self, api, *, ref="refs/heads/main", head=HEAD, triggering_actor=None):
        event = {"repository": {"default_branch": "main"}, "inputs": {"pr_number": "17", "head_sha": head, "base_sha": BASE}}
        return evaluate(api, event, "workflow_dispatch", "owner", ref, REPOSITORY, "101", triggering_actor=triggering_actor)

    def test_regular_fork_change_sets_success_on_head(self):
        api = FakeGitHub([{"filename": "README.md"}])
        self.assertEqual(self.automatic(api, fork=True), "success")
        self.assertEqual(api.posts[0]["context"], CONTEXT)

    def test_renamed_review_policy_cannot_pass_automatically(self):
        api = FakeGitHub([{"filename": "docs/policy.md", "previous_filename": ".github/workflows/ci.yml"}])
        self.assertEqual(self.automatic(api), "failure")
        self.assertEqual(api.posts[0]["state"], "failure")

    def test_maintainer_confirmation_is_bound_to_head_and_source(self):
        api = FakeGitHub([{"filename": ".github/CODEOWNERS"}])
        self.assertEqual(self.manual(api), "success")
        self.assertEqual(api.posts[0]["description"], confirmation_description(17, BASE))
        api.sha = OTHER
        with self.assertRaises(ValueError):
            self.manual(api)
        self.assertEqual(self.automatic(api), "stale")
        self.assertEqual(len(api.posts), 1)

    def test_untrusted_status_cannot_approve_a_policy_change(self):
        forged = {"context": CONTEXT, "state": "success", "description": confirmation_description(17, BASE), "creator": {"login": "contributor"}}
        api = FakeGitHub([{"filename": "SECURITY.md"}], statuses=[forged])
        self.assertEqual(self.automatic(api), "failure")
        api.statuses[0]["creator"]["login"] = "github-actions[bot]"
        self.assertEqual(self.automatic(api), "success")

    def test_unauthorized_user_and_non_default_ref_are_rejected(self):
        api = FakeGitHub([{"filename": "SECURITY.md"}], permission="write", role_name="write")
        with self.assertRaises(PermissionError):
            self.manual(api)
        with self.assertRaises(ValueError):
            self.manual(api, ref="refs/heads/codex/test")
        self.assertEqual(api.posts, [])

    def test_confirmation_for_another_pr_or_base_is_not_reused(self):
        status = {"context": CONTEXT, "state": "success", "creator": {"login": "github-actions[bot]"}}
        api = FakeGitHub([{"filename": "SECURITY.md"}], statuses=[status])
        for description in (confirmation_description(18, BASE), confirmation_description(17, OTHER)):
            status["description"] = description
            self.assertEqual(self.automatic(api), "failure")
        status["description"] = confirmation_description(17, BASE)
        api.base = OTHER
        with self.assertRaises(ValueError):
            self.manual(api)
        self.assertEqual(self.automatic(api), "failure")

    def test_maintain_role_is_accepted_when_permission_is_write(self):
        api = FakeGitHub([{"filename": "SECURITY.md"}], permission="write", role_name="maintain")
        self.assertEqual(self.manual(api), "success")

    def test_new_main_commit_invalidates_previous_confirmation(self):
        status = {"context": CONTEXT, "state": "success", "creator": {"login": "github-actions[bot]"},
                  "description": confirmation_description(17, BASE)}
        api = FakeGitHub([{"filename": "SECURITY.md"}], statuses=[status])
        api.base = OTHER
        event = {"repository": {"default_branch": "main"}, "after": OTHER}
        self.assertEqual(evaluate(api, event, "push", "owner", "refs/heads/main", REPOSITORY, "102"), "refreshed")
        self.assertEqual(api.posts[-1]["state"], "failure")

    def test_unverifiable_pr_fails_closed_without_stopping_the_rest_of_refresh(self):
        class MixedPulls(FakeGitHub):
            def call(self, method, endpoint, payload=None):
                if endpoint.startswith("/pulls?"):
                    return [self.call("GET", "/pulls/17"), self.call("GET", "/pulls/18")]
                if endpoint == "/pulls/18":
                    pull = super().call("GET", "/pulls/17")
                    return {**pull, "number": 18, "head": {**pull["head"], "sha": OTHER}, "changed_files": 1}
                if endpoint == "/pulls/18/files?per_page=100&page=1":
                    return [{"filename": "README.md"}]
                if method == "POST" and endpoint == f"/statuses/{OTHER}":
                    self.posts.append(payload)
                    return {}
                return super().call(method, endpoint, payload)

        api = MixedPulls([{"filename": "SECURITY.md"}])
        api.changed_files = 2
        event = {"repository": {"default_branch": "main"}, "after": BASE}
        with self.assertRaises(RuntimeError):
            evaluate(api, event, "push", "owner", "refs/heads/main", REPOSITORY, "102")
        self.assertEqual([post["state"] for post in api.posts], ["failure", "success"])

    def test_non_maintainer_cannot_rerun_a_manual_confirmation(self):
        api = FakeGitHub([{"filename": "SECURITY.md"}])
        with self.assertRaises(PermissionError):
            self.manual(api, triggering_actor="other")
        self.assertEqual(api.posts, [])

    def test_incomplete_file_list_has_no_success_status(self):
        api = FakeGitHub([{"filename": "README.md"}])
        api.changed_files = 2
        with self.assertRaises(ValueError):
            self.automatic(api)
        self.assertEqual(api.posts, [])
