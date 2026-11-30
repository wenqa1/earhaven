"""Post a SHA-bound review policy status from the repository's trusted branch."""

import json
import os
import re
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import Request, urlopen

from review_paths import affects_security, valid_path

CONTEXT = "EarHaven / review policy"
SHA = re.compile(r"[0-9a-f]{40}\Z")
REPO = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+\Z")


class GitHub:
    def __init__(self, repository: str, token: str):
        if not REPO.fullmatch(repository) or not token:
            raise ValueError("GitHub repository or workflow token is missing")
        self.path = f"https://api.github.com/repos/{repository}"
        self.headers = {"Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json",
                        "Content-Type": "application/json", "X-GitHub-Api-Version": "2022-11-28"}

    def call(self, method, endpoint, payload=None):
        data = None if payload is None else json.dumps(payload).encode("utf-8")
        request = Request(self.path + endpoint, headers=self.headers, method=method, data=data)
        try:
            with urlopen(request, timeout=20) as response:
                return json.load(response)
        except HTTPError as error:
            raise RuntimeError(f"GitHub API returned HTTP {error.code}") from None


def paths_for_pull(github, number, expected_count):
    if not isinstance(expected_count, int) or not 0 < expected_count <= 3000:
        raise ValueError("GitHub did not provide a complete changed-file count")
    changes = []
    for page in range(1, (expected_count + 99) // 100 + 1):
        response = github.call("GET", f"/pulls/{number}/files?per_page=100&page={page}")
        if not isinstance(response, list):
            raise ValueError("GitHub returned an invalid file listing")
        changes.extend(response)
    if len(changes) != expected_count:
        raise ValueError("Changed-file listing is incomplete")
    paths = []
    for change in changes:
        paths.append(change.get("filename"))
        if change.get("previous_filename") is not None:
            paths.append(change["previous_filename"])
    if not all(valid_path(path) for path in paths):
        raise ValueError("Changed-file listing contains an invalid path")
    return paths


def confirmation_description(number, base_sha):
    return f"Maintainer confirmed PR {number} at base {base_sha}"


def already_confirmed(github, sha, number, base_sha):
    statuses = github.call("GET", f"/commits/{sha}/statuses?per_page=100")
    return any(status.get("context") == CONTEXT
               and status.get("state") == "success"
               and status.get("description") == confirmation_description(number, base_sha)
               and (status.get("creator") or {}).get("login") == "github-actions[bot]"
               for status in statuses)


def matches_version(pull, branch, head, base):
    return (pull.get("state") == "open" and pull["base"]["ref"] == branch
            and pull["head"]["sha"] == head and pull["base"]["sha"] == base)


def evaluate(github, event, event_name, actor, ref, repository, run_id, *, triggering_actor=None):
    default_branch = event["repository"]["default_branch"]
    manual = event_name == "workflow_dispatch"
    if manual:
        if ref != f"refs/heads/{default_branch}":
            raise ValueError("Manual confirmation must run on the default branch")
        for login in {actor, triggering_actor or actor}:
            permission = github.call("GET", f"/collaborators/{quote(login, safe='')}/permission")
            if permission.get("permission") != "admin" and permission.get("role_name") != "maintain":
                raise PermissionError("Only a repository maintainer can confirm the review policy")
        number_text = event["inputs"]["pr_number"]
        expected_sha = event["inputs"]["head_sha"]
        expected_base = event["inputs"]["base_sha"]
    else:
        number_text = event.get("number")
        expected_sha = event["pull_request"]["head"]["sha"]
        expected_base = event["pull_request"]["base"]["sha"]
    if (not re.fullmatch(r"[1-9][0-9]*", str(number_text)) or not SHA.fullmatch(expected_sha)
            or not SHA.fullmatch(expected_base)):
        raise ValueError("Expected a PR number and full head and base SHAs")
    number = int(number_text)
    pull = github.call("GET", f"/pulls/{number}")
    if not matches_version(pull, default_branch, expected_sha, expected_base):
        if manual:
            raise ValueError("PR is closed, or its head or target branch changed")
        return "stale"
    paths = paths_for_pull(github, number, pull.get("changed_files"))
    sensitive = any(affects_security(path) for path in paths)
    if manual or (sensitive and already_confirmed(github, expected_sha, number, expected_base)):
        state, description = "success", confirmation_description(number, expected_base)
    elif sensitive:
        state, description = "failure", "Review or permission changes require maintainer confirmation"
    else:
        state, description = "success", "Review policy passed for this commit"
    latest = github.call("GET", f"/pulls/{number}")
    if not matches_version(latest, default_branch, expected_sha, expected_base):
        if manual:
            raise ValueError("PR changed during confirmation")
        return "stale"
    github.call("POST", f"/statuses/{expected_sha}", {
        "context": CONTEXT, "state": state, "description": description,
        "target_url": f"https://github.com/{repository}/actions/runs/{run_id}",
    })
    return state


def main():
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as stream:
        event = json.load(stream)
    repository = os.environ["GITHUB_REPOSITORY"]
    status = evaluate(GitHub(repository, os.environ["GH_TOKEN"]), event, os.environ["GITHUB_EVENT_NAME"],
                      os.environ["GITHUB_ACTOR"], os.environ["GITHUB_REF"], repository, os.environ["GITHUB_RUN_ID"],
                      triggering_actor=os.environ.get("GITHUB_TRIGGERING_ACTOR"))
    print(f"Trusted review policy result: {status}")
    return 1 if status == "failure" else 0


if __name__ == "__main__":
    raise SystemExit(main())
