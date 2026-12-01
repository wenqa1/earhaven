"""Keep one GitHub Actions triage comment per public Issue."""

import json
import os
import re
from urllib.error import HTTPError
from urllib.parse import quote
from urllib.request import Request, urlopen

MARKER = "<!-- earhaven:issue-triage -->"
BOT = "github-actions[bot]"
TYPE_LABELS = {
    "bug": "Bug 反馈",
    "enhancement": "功能建议",
    "question": "使用咨询",
    "documentation": "文档问题",
    "其他问题": "其他问题",
}
REQUIRED_FIELDS = {
    "bug": {
        "应用版本": ("应用版本", "项目版本", "版本", "version", "app version"),
        "设备与系统": ("设备与系统", "运行环境", "设备", "environment", "device"),
        "问题描述": ("问题描述", "发生了什么", "描述", "description", "what happened"),
        "复现步骤": ("复现步骤", "steps to reproduce", "reproduction steps", "steps"),
        "预期结果": ("预期结果", "expected result", "expected behavior"),
        "实际结果": ("实际结果", "实际行为", "actual result", "actual behavior"),
    },
    "enhancement": {
        "想解决的问题": ("想解决的问题", "你想解决什么问题", "problem"),
        "希望的用法": ("希望的用法", "你希望的用法", "proposal"),
    },
    "question": {
        "想完成的操作": ("想完成的操作", "question"),
        "已经试过的方法": ("已经试过的方法", "attempts"),
    },
    "documentation": {
        "文档位置": ("文档位置", "documentation location"),
        "文档问题": ("文档问题", "description"),
    },
    "其他问题": {"具体问题": ("具体问题", "description")},
}
PREFIXES = {
    "bug": "bug", "功能": "enhancement", "feature": "enhancement",
    "咨询": "question", "question": "question", "文档": "documentation",
    "docs": "documentation", "其他": "其他问题", "other": "其他问题",
}
STATE_LABELS = {"待处理", "等待补充", "疑似重复", "需要维护者确认"}
PRIVATE_REPORT = "https://github.com/wenqa1/earhaven/security/advisories/new"
CREDENTIAL_PATTERNS = (
    re.compile(r"\b(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|sk-[A-Za-z0-9_-]{20,})\b"),
    re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----"),
    re.compile(r"(?i)(?:authorization\s*:\s*bearer\s+)[A-Za-z0-9._/~+-]{8,}"),
    re.compile(r"(?i)https?://[^\s/@]+:[^\s/@]+@[^\s/]+"),
    re.compile(r"(?i)(?:\b(?:password|passwd|token|api[_ -]?key|secret)\b|密码|令牌|密钥|口令)\s*[=:：]\s*[`\"']?([^\s，。;,`\"']{4,})"),
    re.compile(r"(?i)(?:\bwebdav\b|服务器地址|NAS 地址)\s*[=:：]\s*[`\"']?(https?://[^\s`\"']+)"),
    re.compile(r"(?i)(?:账号|用户名|\busername\b)\s*[:：=]?\s*([^\s，。;,`\"']+)\s+(?:密码|口令|\bpassword\b)\s*[:：=]?\s*[`\"']?([^\s，。;,`\"']{4,})"),
)
REDACTIONS = {"redacted", "hidden", "masked", "example", "your_token", "your_password", "占位符", "已打码", "已删除", "已隐藏"}
EMPTY_VALUES = {"", "-", "…", "...", "待补充", "_no response_", "n/a", "na", "none", "无", "不适用"}
TITLE_PREFIX = re.compile(r"^\s*[\[【]([^\]】]+)[\]】]\s*")
FORM_HEADING = re.compile(r"^#{2,4}\s+(.+?)\s*#*\s*$")
ISSUE_ID = re.compile(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+\Z")


class GitHub:
    def __init__(self, repository, token):
        if not ISSUE_ID.fullmatch(repository) or not token:
            raise ValueError("GitHub repository or workflow token is missing")
        self.base = f"https://api.github.com/repos/{repository}"
        self.headers = {
            "Authorization": f"Bearer {token}",
            "Accept": "application/vnd.github+json",
            "Content-Type": "application/json",
            "X-GitHub-Api-Version": "2022-11-28",
        }

    def call(self, method, endpoint, payload=None):
        data = json.dumps(payload).encode("utf-8") if payload is not None else None
        request = Request(self.base + endpoint, headers=self.headers, method=method, data=data)
        try:
            with urlopen(request, timeout=12) as response:
                content = response.read()
                return json.loads(content) if content else None
        except HTTPError as error:
            raise RuntimeError(f"GitHub API returned HTTP {error.code}") from None

    def pages(self, endpoint):
        for page in range(1, 11):
            separator = "&" if "?" in endpoint else "?"
            items = self.call("GET", f"{endpoint}{separator}per_page=100&page={page}")
            yield from items
            if len(items) < 100:
                return
        raise RuntimeError("GitHub list exceeded the Issue triage pagination limit")


def event_issue_number(event, event_name):
    issue = event.get("issue") or {}
    sender = event.get("sender") or {}
    if issue.get("pull_request") or sender.get("type") == "Bot" or sender.get("login") == BOT:
        return None
    if event_name == "issues" and event.get("action") in {"opened", "edited", "reopened"}:
        return issue.get("number")
    if event_name == "issue_comment" and event.get("action") in {"created", "edited"}:
        author = (issue.get("user") or {}).get("login")
        comment = event.get("comment") or {}
        if author and author == (comment.get("user") or {}).get("login"):
            return issue.get("number")
    return None


def filled_fields(body):
    fields = set()
    current = None
    fence = None
    for line in body.splitlines():
        stripped = line.strip()
        marker = re.match(r"^(`{3,}|~{3,})", stripped)
        if marker:
            run = marker[1]
            if fence == run[0] and stripped == run:
                fence = None
            elif fence is None:
                fence = run[0]
            continue
        heading = FORM_HEADING.match(line) if fence is None else None
        if heading:
            current = heading[1].casefold().rstrip(":： ")
        elif current and stripped.casefold() not in EMPTY_VALUES:
            fields.add(current)
    return fields


def classify(title, labels, fields):
    for label in labels:
        if label in TYPE_LABELS:
            return label, False
    prefix = TITLE_PREFIX.match(title)
    if prefix and prefix[1].casefold() in PREFIXES:
        return PREFIXES[prefix[1].casefold()], True
    for label, aliases in REQUIRED_FIELDS.items():
        if sum(bool(fields.intersection(group)) for group in aliases.values()) >= min(2, len(aliases)):
            return label, True
    return "其他问题", True


def contains_private_data(text):
    for pattern in CREDENTIAL_PATTERNS:
        for match in pattern.finditer(text):
            if not match.lastindex:
                return True
            value = match[match.lastindex].rstrip("/)").casefold()
            if value in REDACTIONS or not value.strip("*x•█<>[]-_"):
                continue
            if value.startswith(("http://example.", "https://example.", "http://localhost", "https://localhost")):
                continue
            return True
    return False


def title_signature(title):
    title = TITLE_PREFIX.sub("", title).casefold()
    words = re.findall(r"[a-z0-9]{3,}", title)
    for phrase in re.findall(r"[\u3400-\u9fff]+", title):
        words.extend(phrase[index:index + 2] for index in range(len(phrase) - 1))
    return "".join(re.findall(r"[a-z0-9\u3400-\u9fff]", title)), set(words)


def related_issues(issue, candidates):
    title, words = title_signature(issue.get("title", ""))
    if len(title) < 5:
        return []
    matches = []
    for candidate in candidates:
        number = candidate.get("number")
        if candidate.get("pull_request") or not isinstance(number, int) or number <= 0 or number == issue.get("number"):
            continue
        prior, prior_words = title_signature(candidate.get("title", ""))
        shared = words & prior_words
        similarity = len(shared) / max(1, len(words | prior_words))
        if prior == title or (len(shared) >= 3 and similarity >= 0.55):
            matches.append((2 if prior == title else similarity, number))
    return [number for _, number in sorted(matches, reverse=True)[:3]]


def make_triage(issue, comments, candidates):
    title = issue.get("title") or ""
    author = (issue.get("user") or {}).get("login")
    body = issue.get("body") or ""
    follow_ups = [comment.get("body") or "" for comment in comments
                  if author and (comment.get("user") or {}).get("login") == author]
    fields = filled_fields(body)
    for follow_up in follow_ups:
        fields.update(filled_fields(follow_up))
    labels = [label["name"] for label in issue.get("labels", [])]
    kind, inferred = classify(title, labels, fields)
    missing = [name for name, aliases in REQUIRED_FIELDS[kind].items() if not fields.intersection(aliases)]
    private = any(contains_private_data(text) for text in [title, body, *follow_ups])
    unsafe = bool(re.search(r"(?i)(凭据泄漏|数据泄露|隐私泄露|丢失数据|数据丢失|文件被删|安全漏洞|data loss|data leak|credential leak)", title + "\n" + body))
    related = [] if private else related_issues(issue, candidates)
    desired = (set() if not inferred else {kind}) | ({"等待补充"} if missing else {"待处理"})
    if related:
        desired.add("疑似重复")
    if private or unsafe:
        desired.add("需要维护者确认")

    lines = [MARKER, f"已收到这条{TYPE_LABELS[kind]}。"]
    if private:
        lines.append(f"检测到可能的敏感信息。请编辑对应的反馈或留言删除相关内容。如果凭据已经公开，请在签发服务中撤销或更换，并通过[私密安全入口]({PRIVATE_REPORT})联系维护者。")
    if missing:
        lines.append("请补充以下信息，可编辑正文，或在留言中用相同的小标题补充。" + "、".join(missing) + "。")
    else:
        lines.append("表单里的必要信息已齐，维护者会结合实际情况核对。")
    if related:
        issues = "、".join(f"[#{number}](https://github.com/wenqa1/earhaven/issues/{number})" for number in related)
        lines.append("标题相近的历史反馈供对照。" + issues + "。")
    if not private:
        lines.append("可以先查阅[项目文档](https://github.com/wenqa1/earhaven/tree/main/docs)。")
    priority = "优先核查可能涉及安全、隐私或数据丢失的情况。" if private or unsafe else "建议按常规顺序处理。"
    lines.append(priority)
    return desired, "\n\n".join(lines)


def triage(github, number):
    endpoint = f"/issues/{number}"
    issue = github.call("GET", endpoint)
    if issue.get("state") != "open" or issue.get("pull_request"):
        return
    comments = list(github.pages(f"{endpoint}/comments"))
    candidates = github.call("GET", "/issues?state=all&sort=updated&direction=desc&per_page=100")
    desired, message = make_triage(issue, comments, candidates)
    current = {label["name"] for label in issue.get("labels", [])}
    if desired - current:
        github.call("POST", f"{endpoint}/labels", {"labels": sorted(desired - current)})
    for label in sorted((current & STATE_LABELS) - desired):
        github.call("DELETE", f"{endpoint}/labels/{quote(label, safe='')}")
    previous = next((comment for comment in comments if (comment.get("user") or {}).get("login") == BOT
                     and (comment.get("body") or "").startswith(MARKER)), None)
    if previous is None:
        github.call("POST", f"{endpoint}/comments", {"body": message})
    elif previous.get("body") != message:
        github.call("PATCH", f"/issues/comments/{previous['id']}", {"body": message})


def main():
    with open(os.environ["GITHUB_EVENT_PATH"], encoding="utf-8") as stream:
        event = json.load(stream)
    number = event_issue_number(event, os.environ["GITHUB_EVENT_NAME"])
    if isinstance(number, int) and number > 0:
        triage(GitHub(os.environ["GITHUB_REPOSITORY"], os.environ["GH_TOKEN"]), number)
    print("Issue triage completed")


if __name__ == "__main__":
    main()
