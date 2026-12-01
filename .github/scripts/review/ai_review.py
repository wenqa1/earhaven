"""Optional, non-authoritative review of public GitHub submissions."""

import hashlib
import json
import os
import re
import sys
import time
from datetime import datetime, timezone
from urllib.parse import quote, urlencode

from ai_github import (BOT, CI_PATH, METADATA_PATH, GitHub, GitHubRequestError, Stale, changed_files, exact_association,
                       latest_ci, manual_allowed, passed_ci, positive_number, public_repository, read_pull,
                       resolve_workflow_pull, same_run, trusted_author, valid_sha, workflow_path)
from ai_model import (RISK_NAMES, SYSTEM_PROMPT, Unavailable, bounded_input, checked_report, model_endpoint,
                      plain_markdown, request_model)
from issue_triage import related_issues
from review_paths import private_path, risk_level

TIMESTAMP = re.compile(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z\Z")
MAX_FILES = 30
REVIEW_INTERVAL_SECONDS = 600
MAX_CANDIDATE_JOBS_PER_DAY = 12
PR_STATUS = {"等待自动检查", "自动检查失败", "AI 初审完成", "AI 初审不可用", "等待 Codex 审核"}
RISK_LABELS = {"风险：" + name for name in RISK_NAMES.values()}
STAMP = re.compile(r"^<!-- earhaven:ai-review (pull|issue) ([a-zA-Z0-9:-]+) ([^- ]+) ([^ ]+)(?: ([a-f0-9]{64}))? -->$")
MEMO = re.compile(r"[a-f0-9]{64}:[0-9]{1,10}:(?:started|unavailable|complete)\Z")


def issue_number(event, name):
    issue = event.get("issue") or {}
    sender = event.get("sender") or {}
    if issue.get("pull_request") or sender.get("type") == "Bot" or sender.get("login") == BOT:
        return None
    if name == "issue_comment":
        author = (issue.get("user") or {}).get("login")
        if not author or (event.get("comment", {}).get("user") or {}).get("login") != author:
            return None
    return positive_number(issue.get("number"))


def issue_context(github, number):
    issue = github.call("GET", f"/issues/{number}")
    if issue.get("state") != "open" or issue.get("pull_request"):
        raise Stale
    author = (issue.get("user") or {}).get("login")
    comments = list(github.pages(f"/issues/{number}/comments"))
    supplements = [comment for comment in comments if author and (comment.get("user") or {}).get("login") == author]
    timestamps = [issue.get("updated_at"), *(item.get("updated_at") for item in supplements)]
    if not all(isinstance(item, str) and TIMESTAMP.fullmatch(item) for item in timestamps):
        raise Unavailable("反馈更新时间无法确认。")
    return issue, supplements, max(timestamps)


def issue_content(issue, supplements):
    return {"title": issue.get("title") or "", "body": issue.get("body") or "",
            "author_updates": [comment.get("body") or "" for comment in supplements]}


def issue_metadata(issue, supplements):
    # Bot comments and labels change updated_at, but do not change this submission.
    evidence = json.dumps(issue_content(issue, supplements), ensure_ascii=False).encode("utf-8")
    return hashlib.sha256(evidence).hexdigest()


def own_report(comments):
    for comment in comments:
        text = comment.get("body") or ""
        stamp = STAMP.fullmatch(text.split("\n", 1)[0])
        if (comment.get("user") or {}).get("login") == BOT and stamp:
            return comment, stamp
    return None, None


def read_memo(stamp):
    return stamp[4] if stamp and MEMO.fullmatch(stamp[4]) else "-"


def reports_for(github, target):
    return own_report(github.pages(f"/issues/{target['number']}/comments"))


def already_present(stamp, target):
    return bool(stamp and stamp[1] == target["kind"] and stamp[2] == target["revision"]
                and stamp[3] == (target["base_sha"] or "issue")
                and (stamp[5] or "") == target.get("metadata", ""))


def update_report(github, target, message, *, statuses=(), memo=None):
    endpoint = f"/issues/{target['number']}"
    previous, stamp = reports_for(github, target)
    if memo is None:
        memo = read_memo(stamp)
    revision, kind, base = target["revision"], target["kind"], target["base_sha"] or "issue"
    metadata = f" {target['metadata']}" if kind == "pull" else ""
    body = f"<!-- earhaven:ai-review {kind} {revision} {base} {memo}{metadata} -->\n\n{message}"
    if kind == "pull":
        selection = {*statuses, "风险：" + RISK_NAMES[target["risk"]]}
        current = {label["name"] for label in github.call("GET", endpoint).get("labels", [])}
        if selection - current:
            github.call("POST", f"{endpoint}/labels", {"labels": sorted(selection - current)})
        for label in sorted((current & (PR_STATUS | RISK_LABELS)) - selection):
            try:
                github.call("DELETE", f"{endpoint}/labels/{quote(label, safe='')}")
            except GitHubRequestError as error:
                if error.status != 404:
                    raise
    if previous is None:
        github.call("POST", f"{endpoint}/comments", {"body": body})
    elif previous.get("body") != body:
        github.call("PATCH", f"/issues/comments/{positive_number(previous['id'])}", {"body": body})


def heading(target):
    label = "当前提交" if target["kind"] == "pull" else "反馈版本"
    return f"### 自动初审状态\n\n{label} `{target['revision']}`。"


def fallback(github, target, reason, *, statuses=(), memo=None):
    update_report(github, target, f"{heading(target)}\n\n{reason}", statuses=statuses, memo=memo)


def pull_metadata(pull):
    evidence = [pull.get("title"), pull.get("body"), bool(pull.get("draft"))]
    return hashlib.sha256(json.dumps(evidence, ensure_ascii=False).encode("utf-8")).hexdigest()


def target_for_pull(pull, risk, *, run=None, manual=False):
    return {"kind": "pull", "number": positive_number(pull["number"]), "revision": pull["head"]["sha"],
            "base_sha": pull["base"]["sha"], "metadata": pull_metadata(pull), "ci_run": run["id"] if run else 0, "risk": risk, "manual": manual}


def expire_previous_reviews(github, event, repository, branch, ref):
    """Drop stale public AI reports after main advances without requesting a model."""
    base = event.get("after")
    if ref != f"refs/heads/{branch}" or not valid_sha(base):
        return
    query = urlencode({"state": "open", "base": branch})
    failures = 0
    for item in github.pages(f"/pulls?{query}"):
        try:
            number = positive_number(item.get("number"))
            head = (item.get("head") or {}).get("sha")
            if not valid_sha(head):
                continue
            pull = read_pull(github, number, repository, branch, head=head, base=base)
            target = target_for_pull(pull, "unknown")
            _, stamp = reports_for(github, target)
            if not stamp or stamp[1] != "pull" or stamp[3] == base:
                continue
            try:
                _, paths = changed_files(github, pull)
                target["risk"] = risk_level(paths)
            except Unavailable:
                pass
            latest = read_pull(github, number, repository, branch, head=head, base=base)
            if pull_metadata(latest) != target["metadata"]:
                continue
            fallback(github, target, "目标分支已更新，较早版本的初审已过期，请在 Codex 核对当前版本。",
                     statuses={"等待 Codex 审核"} if not pull.get("draft") else set())
        except Stale:
            continue
        except (RuntimeError, Unavailable, ValueError) as error:
            if isinstance(error, GitHubRequestError):
                print(error, file=sys.stderr)
            failures += 1
    if failures:
        raise RuntimeError("Some open pull request reports could not be refreshed")


def prepare(github, event, event_name, repository, enabled, *, actor="", triggering_actor="", ref=""):
    if not public_repository(event.get("repository"), repository):
        return None
    branch = event["repository"]["default_branch"]
    if event_name == "push":
        expire_previous_reviews(github, event, repository, branch, ref)
        return None
    manual = event_name == "workflow_dispatch"
    trigger = event.get("inputs") or {}
    if manual:
        if not enabled or not manual_allowed(github, event, actor=actor, triggering_actor=triggering_actor, ref=ref):
            raise PermissionError("Manual model review requires an enabled service and a maintainer on the default branch")
        if trigger.get("kind") not in {"pull", "issue"}:
            raise ValueError("Expected an Issue or PR review")
        number = positive_number(trigger.get("number"))
    if event_name in {"issues", "issue_comment"} or (manual and trigger["kind"] == "issue"):
        if not enabled:
            return None
        number = number if manual else issue_number(event, event_name)
        if number is None:
            return None
        issue, supplements, revision = issue_context(github, number)
        if manual and trigger.get("revision") != revision:
            raise Stale
        if not manual and not trusted_author(issue):
            return None
        return {"kind": "issue", "number": number, "revision": revision, "base_sha": "", "ci_run": 0,
                "risk": "unknown", "manual": manual, "metadata": issue_metadata(issue, supplements)}

    source = activity = None
    latest_run = None
    if event_name == "workflow_run":
        run = event.get("workflow_run") or {}
        source, activity = workflow_path(run), event.get("action")
        if (source not in {CI_PATH, METADATA_PATH} or activity not in {"requested", "completed"}
                or (source == METADATA_PATH and activity != "completed")):
            return None
        pull = resolve_workflow_pull(github, run, repository, branch)
        if pull is None:
            return None
        if source == CI_PATH:
            latest_run = latest_ci(github, pull)
            if latest_run and not same_run(run, latest_run):
                return None
    elif manual:
        expected = trigger.get("revision")
        if not valid_sha(expected):
            raise ValueError("Use the full PR commit SHA")
        pull = read_pull(github, number, repository, branch, head=expected)
        run = latest_ci(github, pull)
    else:
        return None
    number = positive_number(pull["number"])
    try:
        _, paths = changed_files(github, pull)
        risk = risk_level(paths)
    except Unavailable:
        risk = "unknown"
    target = target_for_pull(pull, risk, run=run, manual=manual)
    current = read_pull(github, number, repository, branch, head=target["revision"], base=target["base_sha"])
    if pull_metadata(current) != target["metadata"]:
        raise Stale

    if pull.get("draft"):
        fallback(github, target, "草稿 PR，待转为正式提交后再进入审核。")
    elif source == METADATA_PATH:
        _, stamp = reports_for(github, target)
        if not already_present(stamp, target):
            fallback(github, target, "PR 说明或草稿状态已更新，请在 GitHub 核对检查结果，并按当前说明在 Codex 审核。",
                     statuses={"等待 Codex 审核"})
    elif activity == "requested":
        _, stamp = reports_for(github, target)
        if not already_present(stamp, target) and (not latest_run or latest_run.get("status") != "completed"):
            if public_repository(pull["head"].get("repo"), repository):
                fallback(github, target, "正在等待当前提交的自动检查。", statuses={"等待自动检查"})
            else:
                fallback(github, target, "外部提交。请在 GitHub 核对当前提交的检查，并在 Codex 中审核。", statuses={"等待 Codex 审核"})
    elif run is None or not exact_association(run, pull) or (source == CI_PATH and latest_run is None):
        previous, stamp = reports_for(github, target)
        pending = "正在等待当前提交的自动检查" in (previous or {}).get("body", "")
        if not already_present(stamp, target) or pending:
            fallback(github, target, "自动检查与当前提交的关系无法确定，请在 Codex 中核对。",
                     statuses={"AI 初审不可用", "等待 Codex 审核"})
    elif not passed_ci(github, run):
        if run.get("conclusion") not in {"cancelled", "skipped"}:
            fallback(github, target, "自动检查失败或缺少原生构建的通过记录，请先查看检查结果。", statuses={"自动检查失败"})
    elif not enabled:
        fallback(github, target, "自动检查通过。可选模型初审处于关闭状态，可以在 Codex 中审核。", statuses={"等待 Codex 审核"})
    elif risk == "low":
        fallback(github, target, "仅文档或翻译改动，模型初审已跳过，可以在 Codex 中审核。", statuses={"等待 Codex 审核"})
    elif risk in {"critical", "unknown"}:
        fallback(github, target, "涉及审核、权限或范围不明的改动，请在 Codex 中复核。", statuses={"等待 Codex 审核"})
    elif not public_repository(pull["head"].get("repo")) or (not manual and not (
            trusted_author(pull) and public_repository(pull["head"].get("repo"), repository))):
        fallback(github, target, "这条提交由 Codex 审核。需要额外模型意见时，维护者可按当前版本手动触发。", statuses={"等待 Codex 审核"})
    else:
        return target
    return None


def patch_lines(patch):
    result = set()
    old = new = None
    for line in patch.splitlines():
        match = re.match(r"^@@ -(\d+)(?:,\d+)? \+(\d+)(?:,\d+)? @@", line)
        if match:
            old, new = map(int, match.groups())
        elif old is not None and line.startswith("-"):
            result.add(old)
            old += 1
        elif new is not None and line.startswith("+"):
            result.add(new)
            new += 1
        elif old is not None and new is not None and line.startswith(" "):
            result.update({old, new})
            old += 1
            new += 1
    return result


def pull_input(github, target, pull):
    if pull.get("changed_files", 0) > MAX_FILES:
        raise Unavailable("改动文件过多，交由 Codex 核对完整差异。")
    changes, paths = changed_files(github, pull)
    if risk_level(paths) != target["risk"]:
        raise Stale
    if any(private_path(path) for path in paths):
        raise Unavailable("改动含需本机核对的文件，已停止发送。")
    files = []
    locations = {}
    for change in changes:
        patch = change.get("patch")
        if isinstance(patch, str) and patch:
            rows = patch.splitlines()
            added = sum(line.startswith("+") for line in rows)
            removed = sum(line.startswith("-") for line in rows)
            if added != change.get("additions") or removed != change.get("deletions"):
                raise Unavailable("GitHub 返回的补丁不完整，交由 Codex 检查。")
        elif change.get("status") == "renamed" and change.get("changes") == 0:
            patch = ""
        else:
            raise Unavailable("GitHub 返回的补丁缺失，交由 Codex 检查。")
        locations[change["filename"]] = patch_lines(patch)
        files.append({"path": change["filename"], "previous_path": change.get("previous_filename"), "patch": patch})
    issue_refs = sorted({int(match) for match in re.findall(r"(?im)\b(?:close[sd]?|fix(?:e[sd])?|resolve[sd]?)\s+#([1-9]\d{0,9})\b", pull.get("body") or "")})
    if len(issue_refs) > 2:
        raise Unavailable("关联问题超出单次初审范围。")
    issues = []
    for number in issue_refs:
        record = github.call("GET", f"/issues/{number}")
        if not record.get("pull_request"):
            issues.append({"number": number, "title": record.get("title") or "", "body": record.get("body") or ""})
    data = {"type": "PR", "title": pull.get("title") or "", "description": pull.get("body") or "",
            "linked_issues": issues, "files": files, "risk_by_changed_paths": target["risk"]}
    return bounded_input(data), locations


def issue_input(github, issue, supplements):
    if len(supplements) > 10:
        raise Unavailable("补充记录过多，交由 Codex 核对完整问题。")
    candidates = github.call("GET", "/issues?state=all&sort=updated&direction=desc&per_page=100")
    matches = related_issues(issue, candidates)
    suggestions = [{"number": item["number"], "title": item.get("title") or ""} for item in candidates if item.get("number") in matches]
    data = {"type": "Issue", **issue_content(issue, supplements), "potentially_related": suggestions}
    return bounded_input(data), {}


def completed_report(target, result):
    lines = [heading(target), "模型意见供 Codex 和维护者复核。", f"**摘要**　{plain_markdown(result['summary'])}",
             f"**初步判断**　{plain_markdown(result['assessment'])}", f"**模型建议风险**　{RISK_NAMES[result['risk']]}"]
    for finding in result["findings"]:
        where = f"{plain_markdown(finding['path'])} 第 {finding['line']} 行，" if finding["path"] else ""
        lines.append(f"- {where}{plain_markdown(finding['reason'])}")
    if result["tests"]:
        lines += ["**下一步核查**", *(f"- {plain_markdown(item)}" for item in result["tests"])]
    return "\n\n".join(lines)


def rolling_budget(github):
    today = datetime.now(timezone.utc).date().isoformat() + "T"
    # The environment belongs exclusively to eligible model jobs. Its deployment
    # history includes this job and bypasses status-only workflow runs.
    deployments = github.call("GET", "/deployments?environment=ai-review&per_page=100")
    if not isinstance(deployments, list):
        raise Unavailable("无法确认今日模型审核用量。")
    used = sum(item.get("created_at", "").startswith(today) for item in deployments)
    return used <= MAX_CANDIDATE_JOBS_PER_DAY


def review(github, target, event, repository, config):
    branch = event["repository"]["default_branch"]
    is_pull = target["kind"] == "pull"
    waiting = {"AI 初审不可用", "等待 Codex 审核"} if is_pull else set()

    def confirm_current():
        if is_pull:
            item = read_pull(github, target["number"], repository, branch, head=target["revision"], base=target["base_sha"])
            local = public_repository(item["head"].get("repo"), repository)
            if (item.get("draft") or pull_metadata(item) != target["metadata"]
                    or not public_repository(item["head"].get("repo")) or (not target["manual"] and not local)):
                raise Stale
            return item, None
        issue, supplements, _ = issue_context(github, target["number"])
        if issue_metadata(issue, supplements) != target["metadata"]:
            raise Stale
        return issue, supplements

    item, supplements = confirm_current()
    previous_report, stamp = reports_for(github, target)
    memo = read_memo(stamp)

    def confirm_evidence():
        latest, latest_supplements = confirm_current()
        if is_pull:
            latest_text, _ = pull_input(github, target, latest)
        else:
            latest_text, _ = issue_input(github, latest, latest_supplements)
        if latest_text != public_input:
            raise Stale

    try:
        if not target["manual"] and not trusted_author(item):
            raise Unavailable("自动初审范围仅含维护者提交。")
        if is_pull:
            run = github.call("GET", f"/actions/runs/{positive_number(target['ci_run'])}")
            if not exact_association(run, item) or not same_run(run, latest_ci(github, item)) or not passed_ci(github, run):
                raise Stale
            public_input, locations = pull_input(github, target, item)
        else:
            public_input, locations = issue_input(github, item, supplements)
        endpoint = model_endpoint(config.get("AI_BASE_URL", ""))
        key = config.get("AI_API_KEY", "")
        model = config.get("AI_MODEL", "")
        if not re.fullmatch(r"[!-~]{1,512}", key) or not re.fullmatch(r"[A-Za-z0-9_.:/-]{1,128}", model):
            raise Unavailable("审核专用 Key 或模型名称尚未配置。")
        secrets = (key, config.get("GH_TOKEN", ""), config.get("AI_BASE_URL", ""))
        if any(secret and secret in public_input for secret in secrets):
            raise Unavailable("内容可能含私人信息或凭据，已停止发送。")
        identity = json.dumps([target["revision"] if is_pull else "issue", target["base_sha"], endpoint, model, SYSTEM_PROMPT, public_input], ensure_ascii=False)
        fingerprint = hashlib.sha256(identity.encode("utf-8")).hexdigest()
        old = memo.split(":")
        if old[0] == fingerprint:
            if old[-1] == "started":
                fallback(github, target, "上一次初审被中断。可以在 Codex 中核查。", statuses=waiting,
                         memo=memo.removesuffix(":started") + ":unavailable")
            elif is_pull and "正在等待当前提交的自动检查" in (previous_report or {}).get("body", ""):
                fallback(github, target, "当前版本已处理过模型审核，请在 Codex 中核对。", statuses={"等待 Codex 审核"})
            return "duplicate"
        now = int(time.time())
        if len(old) == 3 and now - int(old[1]) < REVIEW_INTERVAL_SECONDS:
            raise Unavailable("最近已尝试初审此条目，等待维护者在 Codex 中核对。")
        if not rolling_budget(github):
            raise Unavailable("今日模型审核次数已达到上限，请在 Codex 中核对。")
        confirm_evidence()
        attempt = f"{fingerprint}:{now}:started"
        # Persist the attempt before requesting the model so a rerun cannot rebill.
        fallback(github, target, "正在运行可选初审。", statuses={"等待 Codex 审核"} if is_pull else set(), memo=attempt)
        if not is_pull:
            try:
                confirm_current()
            except Stale:
                # No model call was made, so keep the previous attempt's cooldown.
                fallback(github, target, "反馈内容已更新，等待新版本的审核。", memo=memo)
                raise
        memo = attempt
        raw = request_model(endpoint, key, model, public_input, secrets=secrets)
        result = checked_report(raw, locations, is_pull, secrets=secrets)
        confirm_evidence()
        statuses = {"AI 初审完成", "等待 Codex 审核"} if is_pull else set()
        update_report(github, target, completed_report(target, result), statuses=statuses, memo=f"{fingerprint}:{now}:complete")
        return "complete"
    except Unavailable as problem:
        confirm_current()
        if memo.endswith(":started"):
            memo = memo.removesuffix(":started") + ":unavailable"
        fallback(github, target, f"初审不可用。{problem} 可在 Codex 中继续核查。", statuses=waiting, memo=memo)
        return "unavailable"


def main():
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as stream:
        event = json.load(stream)
    repository = os.environ["GITHUB_REPOSITORY"]
    github = GitHub(repository, os.environ["GH_TOKEN"])
    try:
        if sys.argv[1] == "prepare":
            target = prepare(github, event, os.environ["GITHUB_EVENT_NAME"], repository,
                             os.environ.get("AI_REVIEW_ENABLED") == "true", actor=os.environ.get("GITHUB_ACTOR", ""),
                             triggering_actor=os.environ.get("GITHUB_TRIGGERING_ACTOR", ""), ref=os.environ.get("GITHUB_REF", ""))
            if target:
                with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
                    for name, value in target.items():
                        if isinstance(value, bool):
                            value = str(value).lower()
                        output.write(f"{name}={value}\n")
            print("Review eligibility checked")
        elif sys.argv[1] == "review":
            target = {name: os.environ[f"AI_REVIEW_{name.upper()}"] for name in ("kind", "number", "revision", "base_sha", "metadata", "ci_run", "manual", "risk")}
            target["number"] = positive_number(target["number"])
            target["manual"] = target["manual"] == "true"
            if (target["kind"] not in {"pull", "issue"} or target["risk"] not in RISK_NAMES
                    or not re.fullmatch(r"[a-f0-9]{64}", target["metadata"])
                    or (target["kind"] == "pull" and not (valid_sha(target["revision"]) and valid_sha(target["base_sha"])))
                    or (target["kind"] == "issue" and not TIMESTAMP.fullmatch(target["revision"]))):
                raise ValueError("Invalid review target")
            print(f"Optional model result: {review(github, target, event, repository, os.environ)}")
    except Stale:
        print("Review target has changed or CI is not bound to the exact target")
    except GitHubRequestError as error:
        print(error, file=sys.stderr)
        return 1
    except (ValueError, PermissionError, Unavailable, KeyError, TypeError, RuntimeError):
        print("Review automation could not verify its inputs or complete its GitHub request", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
