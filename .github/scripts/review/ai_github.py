"""GitHub API access and exact commit binding for optional reviews."""

import re
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode

from ai_model import Unavailable, json_request
from review_paths import valid_path

BOT = "github-actions[bot]"
SHA = re.compile(r"[a-f0-9]{40}\Z")
REPO = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+\Z")


class Stale(Exception):
    """The review target no longer matches the checked version."""


class GitHubRequestError(RuntimeError):
    def __init__(self, method, endpoint, *, status=None):
        self.status = status
        path = endpoint.partition("?")[0]
        reason = f"HTTP {status}" if status is not None else "请求未完成"
        super().__init__(f"GitHub API {method} {path} 失败（{reason}）")


class GitHub:
    def __init__(self, repository, token):
        if not REPO.fullmatch(repository) or not token:
            raise ValueError("Missing review repository or token")
        self.root = f"https://api.github.com/repos/{repository}"
        self.headers = {
            "Authorization": f"Bearer {token}", "Accept": "application/vnd.github+json",
            "Content-Type": "application/json", "X-GitHub-Api-Version": "2022-11-28",
        }

    def call(self, method, endpoint, payload=None):
        try:
            return json_request(self.root + endpoint, self.headers, method=method, payload=payload)
        except HTTPError as error:
            error.close()
            raise GitHubRequestError(method, endpoint, status=error.code) from None
        except (URLError, OSError, UnicodeError, ValueError, Unavailable):
            raise GitHubRequestError(method, endpoint) from None

    def pages(self, endpoint, max_pages=10):
        for page in range(1, max_pages + 1):
            separator = "&" if "?" in endpoint else "?"
            items = self.call("GET", f"{endpoint}{separator}per_page=100&page={page}")
            if not isinstance(items, list):
                raise Unavailable("列表格式无法识别。")
            yield from items
            if len(items) < 100:
                return
        raise Unavailable("记录过多，无法检查完整上下文。")


def positive_number(value):
    if isinstance(value, bool) or not re.fullmatch(r"[1-9]\d{0,11}", str(value)):
        raise ValueError("Expected a GitHub resource number")
    return int(value)


def valid_sha(value):
    return isinstance(value, str) and SHA.fullmatch(value) is not None


def public_repository(repo, repository=None):
    return isinstance(repo, dict) and repo.get("private") is False and (
        repository is None or str(repo.get("full_name", "")).lower() == repository.lower()
    )


def trusted_author(item):
    return item.get("author_association") == "OWNER" and (item.get("user") or {}).get("type") == "User"


def manual_allowed(github, event, *, actor, triggering_actor, ref):
    if ref != f"refs/heads/{event['repository']['default_branch']}" or not actor or not triggering_actor:
        return False
    for login in {actor, triggering_actor}:
        permission = github.call("GET", f"/collaborators/{quote(login, safe='')}/permission")
        if permission.get("role_name", permission.get("permission")) not in {"admin", "maintain"}:
            return False
    return True


def read_pull(github, number, repository, branch, *, head=None, base=None):
    pull = github.call("GET", f"/pulls/{number}")
    current_head = (pull.get("head") or {}).get("sha")
    current_base = (pull.get("base") or {}).get("sha")
    if (pull.get("state") != "open" or pull["base"].get("ref") != branch
            or not valid_sha(current_head) or not valid_sha(current_base)
            or (head is not None and current_head != head) or (base is not None and current_base != base)
            or not public_repository(pull["base"].get("repo"), repository)):
        raise Stale
    return pull


CI_PATH = ".github/workflows/ci.yml"
METADATA_PATH = ".github/workflows/pr-metadata.yml"


def workflow_path(run):
    return run.get("path", "").partition("@")[0]


def resolve_workflow_pull(github, run, repository, branch):
    """Resolve trusted GitHub metadata. Forks may omit pull_requests on a run."""
    head = run.get("head_sha")
    if workflow_path(run) not in {CI_PATH, METADATA_PATH} or run.get("event") != "pull_request" or not valid_sha(head):
        return None
    refs = run.get("pull_requests") or []
    if len(refs) == 1:
        return read_pull(github, positive_number(refs[0].get("number")), repository, branch, head=head)
    if refs:
        return None
    origin = run.get("head_repository") or {}
    login = (origin.get("owner") or {}).get("login")
    source = run.get("head_branch")
    if (not public_repository(origin) or not isinstance(login, str) or not login
            or not isinstance(source, str) or not source):
        return None
    query = urlencode({"state": "open", "base": branch, "head": f"{login}:{source}", "per_page": 10})
    candidates = github.call("GET", f"/pulls?{query}")
    if not isinstance(candidates, list) or len(candidates) >= 10:
        return None
    matching = [item for item in candidates if (item.get("head") or {}).get("sha") == head
                and public_repository(item["head"].get("repo"), origin.get("full_name"))]
    if len(matching) != 1:
        return None
    return read_pull(github, positive_number(matching[0].get("number")), repository, branch, head=head)


def exact_association(run, pull):
    if (workflow_path(run) != CI_PATH
            or run.get("event") != "pull_request" or run.get("status") != "completed"
            or run.get("head_sha") != pull["head"]["sha"]):
        return False
    references = run.get("pull_requests") or []
    exact = [ref for ref in references if ref.get("number") == pull.get("number")
             and (ref.get("head") or {}).get("sha") == pull["head"]["sha"]
             and (ref.get("base") or {}).get("sha") == pull["base"]["sha"]]
    return len(exact) == 1


def latest_ci(github, pull):
    runs = github.call("GET", f"/actions/workflows/ci.yml/runs?event=pull_request&head_sha={pull['head']['sha']}&per_page=20")
    return next((item for item in runs.get("workflow_runs", [])
                 if any(ref.get("number") == pull.get("number") for ref in item.get("pull_requests") or [])), None)


def same_run(run, other):
    return bool(other and other.get("id") == run.get("id") and other.get("run_attempt") == run.get("run_attempt"))


def passed_ci(github, run):
    if run.get("conclusion") != "success":
        return False
    run_id = positive_number(run.get("id"))
    attempt = positive_number(run.get("run_attempt"))
    jobs = github.call("GET", f"/actions/runs/{run_id}/attempts/{attempt}/jobs?per_page=100")
    gates = [job for job in jobs.get("jobs", []) if job.get("name") == "Native checks"]
    return len(gates) == 1 and gates[0].get("conclusion") == "success"


def changed_files(github, pull):
    count = pull.get("changed_files")
    if type(count) is not int or not 0 < count <= 3000:
        raise Unavailable("GitHub 无法提供完整的改动文件清单。")
    changes = list(github.pages(f"/pulls/{positive_number(pull['number'])}/files", max_pages=count // 100 + 1))
    if len(changes) != count:
        raise Unavailable("改动文件清单不完整，交由 Codex 检查。")
    paths = []
    for change in changes:
        paths.append(change.get("filename"))
        if change.get("previous_filename") is not None:
            paths.append(change["previous_filename"])
    if not all(valid_path(path) for path in paths):
        raise Unavailable("改动清单含无法核对的文件路径。")
    return changes, paths
