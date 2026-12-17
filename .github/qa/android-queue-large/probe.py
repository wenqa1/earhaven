"""Opt-in native queue proof: real DocumentsUI, a clean offline AVD and no app hooks."""
import csv
import io
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile
import time
from urllib.parse import quote

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "android-api29-import"))
from probe import APP, APK, BOUNDS, DOCS, adb, appearance_frame, foreground, labels, launch
from probe import process_pid, sha, sh, snapshot, tap, wait
from android_api29_locale_smoke import effective_font_scale
from android_locale_smoke import check_override
from android_saved_video_smoke import clock

SIZE = (540, 1200)
MIN_TOUCH = 72  # 48 dp at 240 dpi
FIRST = (160, 1.0)
LARGE = (240, 2.0)
TITLES = {
    "Cedar Rain above the Still Water": 71,
    "Distant Waves against the Quiet Coast": 102,
    "Harbor Lights under the Morning Mist": 133,
}
FILES = tuple(title + ".wav" for title in TITLES)
REPORT = "Added: 3 · Already in library: 0 · Failed: 0"
SUFFIX = " from the queue"
PARTS = ("Move {}.wav up", "Move {}.wav down", "Remove {}.wav" + SUFFIX)
OUT = "eh-queue-large"


def require(condition):
    if not condition:
        raise RuntimeError("Queue gate observation did not match")


def stage_name(value):
    require(re.fullmatch(r"[a-z0-9-]{1,48}", value))
    return value + "\n"


def read(predicate, seconds=24):
    return wait(predicate, quiet=False, seconds=seconds)


def box(node):
    match = BOUNDS.fullmatch(node.get("bounds", ""))
    if match:
        l, t, r, b = map(int, match.groups())
        if 0 <= l < r <= SIZE[0] and 0 <= t < b <= SIZE[1]:
            return l, t, r, b
    return None


def hits(nodes, name, pkg=APP):
    return [n for n in nodes if n.get("package") == pkg and
            name in (n.get("text"), n.get("content-desc")) and box(n)]


def single(nodes, name):
    found = hits(nodes, name)
    return box(found[0]) if len(found) == 1 else None


def split_role_shape(owner, icon, minimum):
    """Compose can export the icon and a role-only Button as siblings."""
    if owner.get("class") != "android.view.View" or owner.get("text") or owner.get("content-desc"):
        return "role-owner"
    roles = [child for child in owner if child.get("class") == "android.widget.Button"]
    if len(owner) != 2 or len(roles) != 1 or icon not in owner:
        return "role-children"
    role = roles[0]
    if (icon is role or any(child.get("package") != APP or len(child) or child.get("text")
                            or child.get("clickable") != "false" for child in (icon, role))
            or icon.get("class") not in ("android.view.View", "android.widget.ImageView")
            or role.get("content-desc") or role.get("resource-id")):
        return "role-children"
    bounds, label, witness = box(owner), box(icon), box(role)
    if not bounds or not label or not witness:
        return "role-bounds"
    # Pinned AVD densities (160/240): 48dp owner, 40dp Material3 face,
    # and 24dp icon. A virtual role may reuse the owner's full rectangle.
    l, t, r, b = bounds
    if (r - l, b - t) != (minimum, minimum):
        return "role-bounds"

    def centered(dp):
        inset = (minimum - minimum * dp // 48) // 2
        return l + inset, t + inset, r - inset, b - inset

    if label != centered(24) or witness not in (bounds, centered(40)):
        return "role-bounds"
    return None


def target(nodes, name, *, enabled=True, minimum=MIN_TOUCH, reject=lambda _code: None):
    """Return only the labelled action owner's hit box, never a role-only node."""
    found = [n for n in nodes if n.get("package") == APP and name in (n.get("text"), n.get("content-desc"))]
    if len(found) != 1 or not box(found[0]):
        reject("label-repeat" if len(found) > 1 else "label-no-box" if found else "label-missing")
        return None
    icon = found[0]
    if (icon.get("content-desc") != name or icon.get("text")
            or icon.get("class") not in ("android.view.View", "android.widget.ImageView", "android.widget.Button")):
        reject("label-kind")
        return None
    parents = {child: p for p in nodes for child in p}
    owner = parents.get(icon)
    for node in (icon, owner):
        if node is None or node.get("package") != APP:
            break
        if node.get("class") != "android.widget.Button":
            if node is icon or not any(c.get("class") == "android.widget.Button" for c in node):
                continue
            if failure := split_role_shape(node, icon, minimum):
                reject(failure)
                return None
        r = box(node)
        if node.get("enabled") != str(enabled).lower():
            reject("enabled")
        elif not r:
            reject("no-box")
        elif min(r[2] - r[0], r[3] - r[1]) < minimum:
            reject("small")
        elif enabled and node.get("clickable") != "true":
            reject("not-clickable")
        else:
            return r
        return None
    reject("role")
    return None


def click(rect, y_shift=0):
    l, t, r, b = rect
    x, y = (l + r) // 2, (t + b) // 2 + y_shift
    require(t < y < b)
    sh("input", "tap", str(x), str(y))


def reference_frame(nodes, current):
    """A 1x current-label height witness, not an action-row test."""
    close, label, title = (single(nodes, name) for name in ("Close queue", "Current track", current))
    if (close and label and title and 36 <= close[1] < close[3] <= label[1] < label[3] <= title[1]
            < title[3] <= SIZE[1] - 18 and 12 <= label[3] - label[1] <= 28
            and title[0] == label[0] and title[1] - label[3] <= 16):
        return {"close": close, "now_label": label, "now": title}
    return None


def queue_frame(nodes, current, order, *, large, reject=lambda _code: None):
    """Pure check of a complete dialog frame; never infer rendered text from semantics."""
    def fail(code):
        reject(code)
        return None

    def button(name, key, enabled=True):
        return target(nodes, name, enabled=enabled, minimum=mini,
                      reject=lambda code: reject(key + "-" + code))

    floor = SIZE[1] - (30 if large else 18)
    mini = MIN_TOUCH if large else 48
    close = button("Close queue", "close")
    if not close:
        return None
    label = single(nodes, "Current track")
    heading = single(nodes, current)
    if not label:
        return fail("now-label")
    if not heading:
        return fail("now-title")
    if not (35 <= close[1] < close[3] <= label[1] < label[3] <= heading[1]
            < heading[3] < floor and label[0] == heading[0]):
        return fail("now-geometry")
    next_label = single(nodes, "Next track")
    if order:
        if not next_label:
            return fail("next-label")
        if not heading[3] <= next_label[1] < next_label[3] < floor:
            return fail("next-geometry")
    elif next_label or not single(nodes, "No upcoming tracks"):
        return fail("empty-label")
    rows = []
    prev = (next_label or heading)[3]
    action_names = {part.format(title) for title in order for part in PARTS}
    visible_actions = {n.get("content-desc") for n in nodes if n.get("package") == APP and box(n) and
                       any(n.get("content-desc") == k.format(f) for f in TITLES for k in PARTS)}
    if visible_actions != action_names:
        for i, title in enumerate(order, 1):
            for part, key in zip(PARTS, ("up", "down", "remove")):
                name = part.format(title)
                if name not in visible_actions:
                    described = any(n.get("package") == APP and n.get("content-desc") == name for n in nodes)
                    reason = "label-no-box" if described else "label-kind" if hits(nodes, name) else "label-missing"
                    return fail(f"r{i}-{key}-" + reason)
        return fail("unexpected-action")
    for i, title in enumerate(order):
        row = f"r{i+1}"
        text = single(nodes, title)
        if not text:
            return fail(row + "-title")
        if not prev <= text[1] < text[3] <= floor:
            return fail(row + "-text-geometry")
        buttons = []
        for part, key, enabled in zip(PARTS, ("up", "down", "remove"), (i > 0, i < len(order) - 1, True)):
            bounds = button(part.format(title), row + "-" + key, enabled=enabled)
            if not bounds:
                return None
            buttons.append(bounds)
        up, down, remove = buttons
        if not (up[2] <= down[0] < down[2] <= remove[0]
                and max(a[1] for a in buttons) < min(a[3] for a in buttons)
                and max(a[3] for a in buttons) <= floor):
            return fail(row + "-button-geometry")
        if large and not text[3] <= min(a[1] for a in buttons):
            return fail(row + "-not-stacked")
        prev = max(text[3], up[3], down[3], remove[3])
        rows.append({"text": text, "buttons": buttons})
    if any(hits(nodes, title) for title in TITLES if title not in (current, *order)):
        return fail("unexpected-title")
    return {"close": close, "now_label": label, "now": heading, "rows": rows}


def stable(predicate, *, seconds=24):
    previous = None

    def observe(nodes):
        nonlocal previous
        got = predicate(nodes)
        same = got and got == previous
        previous = got
        return same

    read(observe, seconds=seconds)
    return previous


def receipt_identity(env):
    require(all(env.get(k) == v for k, v in (
        ("GITHUB_ACTIONS", "true"), ("RUNNER_ENVIRONMENT", "github-hosted"),
        ("GITHUB_EVENT_NAME", "push"), ("GITHUB_REPOSITORY", "wenqa1/earhaven"),
        ("GITHUB_REF", "refs/heads/6.3achonggou"))))
    commit, run, attempt = (env[k] for k in ("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT"))
    require(re.fullmatch(r"[a-f0-9]{40}", commit))
    require(all(re.fullmatch(r"[1-9][0-9]{0,19}", s) for s in (run, attempt)))
    return {"commit": commit, "run": run, "attempt": attempt}


def config(density, scale):
    require(sh("wm", "size").strip().endswith(b"size: 540x1200")
            and sh("wm", "density").strip().endswith(f"density: {density}".encode())
            and float(sh("settings", "get", "system", "font_scale").strip()) == scale)
    # The real app geometry and the measured label growth independently detect a stale viewport.
    require(sh("settings", "get", "global", "airplane_mode_on").strip() == b"1")


def locale():
    # Accept untouched hosted en-US only. No attempt to force either locale.
    q = sh("am", "get-config")
    lines = re.findall(rb"(?m)^config: ([^\r\n]+)", q)
    require(len(lines) == 1 and re.fullmatch(rb"(?:mcc\d+-)?(?:mnc\d+-)?en-rUS-ldltr-.+-v35", lines[0]))
    saved = sh("settings", "get", "system", "system_locales").strip()
    prop = sh("getprop", "persist.sys.locale").strip()
    require(saved in (b"null", b"en-US") and prop in (b"", b"en-US"))
    return saved, prop


def calibrated_locale(mark, before):
    # Android 15 persists SYSTEM_LOCALES along with FONT_SCALE. Exercise its
    # observer before the app exists; never write a locale or rebase after install.
    def absent():
        require(not sh("pm", "list", "packages", APP).strip() and process_pid(sh) is None)

    mark("preinstall-locale")
    absent()
    require(locale() == before and effective_font_scale(sh) == b"1.0")
    expected = (b"en-US", before[1])
    materialized = before[0] == b"en-US"
    for scale in ("2.0", "1.0"):
        mark("preinstall-font-" + scale[0] + "x")
        sh("settings", "put", "system", "font_scale", scale)
        deadline = time.monotonic() + 12
        stable_reads = 0
        while stable_reads < 2:
            observed = locale()
            require(observed[1] == before[1])
            if materialized:
                require(observed == expected)
            materialized = observed == expected
            live = effective_font_scale(sh)
            saved = sh("settings", "get", "system", "font_scale").strip()
            ready = observed == expected and live == saved == scale.encode()
            stable_reads = stable_reads + 1 if ready else 0
            require(time.monotonic() < deadline)
            if stable_reads < 2:
                time.sleep(.35)
        absent()
    return expected, before[0] == b"null"


def verify_install(mark, phase, baseline, digest):
    mark(phase + "-system-locale")
    saved, prop = locale()
    mark(phase + "-locale-setting")
    require(saved == baseline[0])
    mark(phase + "-locale-property")
    require(prop == baseline[1])
    mark(phase + "-app-locale")
    check_override(sh, "")
    mark(phase + "-host-apk")
    require(sha(APK.read_bytes()) == digest)
    mark(phase + "-package-path")
    # Only a single, freshly installed base APK for the exact test package.
    path = sh("pm", "path", "--user", "current", APP).strip()
    match = re.fullmatch(rb"package:(/data/app/(?:~~[A-Za-z0-9_=-]+/)?" +
                         re.escape(APP.encode()) + rb"-[A-Za-z0-9_=-]+/base[.]apk)", path)
    require(match)
    mark(phase + "-installed-apk")
    target = match[1]
    require(sh("sha256sum", shlex.quote(target.decode("ascii"))).split() == [digest.encode(), target])


def write_samples(directory):
    import wave
    result = {}
    require(re.fullmatch(r"/sdcard/Documents/EH-Queue-[1-9][0-9]{0,19}-[1-9][0-9]{0,19}", directory))
    sh("mkdir", "-p", "/sdcard/Documents")
    sh("mkdir", directory)
    with tempfile.TemporaryDirectory() as scratch:
        for filename, seconds in zip(FILES, TITLES.values()):
            path = Path(scratch) / filename
            with wave.open(str(path), "wb") as stream:
                stream.setparams((1, 2, 22050, 0, "NONE", "not compressed"))
                stream.writeframes(bytes(seconds * 22050 * 2))
            target = directory + "/" + filename
            adb("push", str(path), target)
            result[filename] = sha(path.read_bytes())

    return result


def verify_samples(directory, hashes):
    require(set(hashes) == set(FILES) and len(set(hashes.values())) == len(FILES))
    require(sorted(sh("ls", "-1A", shlex.quote(directory)).decode("ascii").splitlines()) == sorted(FILES))
    for name, expected in hashes.items():
        result = sh("sha256sum", shlex.quote(directory + "/" + name)).split()
        require(result and result[0] == expected.encode())


TREE_SOURCE = "com.android.externalstorage"
TREE_AUTHORITY = TREE_SOURCE + ".documents"
TREE_ACTION = "android.intent.action.OPEN_DOCUMENT_TREE"
TREE_HEADER = b"ACTIVITY MANAGER URI PERMISSIONS (dumpsys activity permissions)"
NO_AUTOPLAY = {"Pause", "Player options", "Open player", "Minimize to library"}
BAD_REPORT = (
    "Of those added, available for this session only:",
    "Skipped because the library is full:",
    "Not processed:",
    "Import stopped",
)


def ui_target(nodes, package, label):
    # Tap the uniquely visible, enabled owner, not a duplicate label or a
    # disabled system root. Compose or DocumentsUI may nest the label.
    variants = (label, label.upper()) if label in ("Use this folder", "Allow") else (label,)
    found = [n for n in nodes if n.get("package") == package and box(n)
             and any(n.get(k) in variants for k in ("text", "content-desc"))]
    if len(found) != 1:
        return None
    owner = found[0]
    parents = {child: parent for parent in nodes for child in parent}
    while (owner is not None and owner.get("package") == package
           and owner.get("enabled") == "true"):
        if owner.get("clickable") == "true":
            return box(owner)
        owner = parents.get(owner)
    return None


def title_count(nodes, name, package=APP):
    return len(hits(nodes, name, package))


def stable_tap(package, label, witness=lambda _n: True, *, seconds=24):
    return stable(lambda n: ui_target(n, package, label) if witness(n) else None, seconds=seconds)


def rooted_tree_invocation(raw, package):
    if package not in DOCS or not 0 < len(raw) <= 524288:
        return False
    component = re.escape(package.encode()) + rb"/[.A-Za-z0-9_$]+"
    active = re.findall(rb"(?m)^[ \t]*(?:topResumedActivity|mResumedActivity)[ \t]*[:=][ \t]*ActivityRecord\{"
                        rb"[a-f0-9]+ u0 (" + component + rb") t[0-9]+(?=\s|})", raw)
    if len(set(active)) != 1:
        return False
    target = rb"(?:^|\s)cmp=" + re.escape(active[0]) + rb"(?=\s|})"
    action = rb"(?:^|\s)act=" + re.escape(TREE_ACTION.encode()) + rb"(?=\s|})"
    return any(re.search(action, line) and re.search(target, line) for line in raw.splitlines())


def permission_state(raw, folder):
    """Parse only the target package's grant output in the disposable API35 AVD."""
    if len(raw) > 8192 or not re.fullmatch(r"EH-Queue-[1-9][0-9]{0,19}-[1-9][0-9]{0,19}", folder):
        return None
    lines = [line.strip() for line in raw.splitlines() if line.strip()]
    if lines[:1] != [TREE_HEADER]:
        return None
    if lines[1:] == [b"(nothing)"]:
        return "absent"
    if len(lines) < 6 or lines[1] != b"Granted Uri Permissions:":
        return None
    root = quote("primary:Documents/" + folder, safe="").encode()
    uri = b"content://" + TREE_AUTHORITY.encode() + b"/tree/" + root
    if not re.fullmatch(rb"\* UID [1-9][0-9]{4} holds:", lines[2]):
        return None
    if not re.fullmatch(rb"UriPermission\{[a-f0-9]+ " + re.escape(uri) + rb" \[user 0\] \[prefix\]\}", lines[3]):
        return None
    if lines[4] != ("targetUserId=0 sourcePkg=" + TREE_SOURCE + " targetPkg=" + APP).encode():
        return None
    flags = re.fullmatch(rb"mode=0x([13]) owned=0x([013]) global=0x0 persistable=0x([13])"
                         rb" persisted=0x([01])(?: persistedCreate=([1-9][0-9]*))?", lines[5])
    if flags is None or (flags[4] == b"1") != (flags[5] is not None):
        return None
    # AOSP prints an ActivityRecord for each temporary owner. Require only
    # this app; the picker may offer transient WRITE, the app must persist READ.
    owner = re.compile(rb"\* ActivityRecord\{[a-f0-9]+ u0 " + re.escape(APP.encode()) +
                       rb"/(?:" + re.escape(APP.encode()) + rb")?[.]MainActivity(?: t[0-9]+\})?")
    detail = lines[6:]
    mode, owned, offer, persisted = (int(flags[k], 16) for k in range(1, 5))
    if mode != (owned | persisted) or (owned | persisted) & ~offer:
        return None
    for key, flag in ((b"readOwners:", 1), (b"writeOwners:", 2)):
        if owned & flag:
            if len(detail) < 2 or detail[0] != key or not owner.fullmatch(detail[1]):
                return None
            detail = detail[2:]
    if detail:
        return None
    return "read-persisted" if persisted else "transient"


def tree_permission(folder, expected):
    require(permission_state(sh("dumpsys", "activity", "-p", APP, "permissions"), folder) == expected)


def picker_chain(nodes, package, leaf):
    parents = {child: node for node in nodes for child in node}
    chain = []
    node = leaf
    while node is not None and node.get("package") == package and node.get("enabled") == "true":
        chain.append(node)
        node = parents.get(node)
    return chain


def picker_child_bounds(outer, inner):
    return outer and inner and outer[0] <= inner[0] < inner[2] <= outer[2] and \
        outer[1] <= inner[1] < inner[3] <= outer[3]


def picker_row(nodes, package, label, *, root=False):
    """Find the real directory/list row, never a toolbar or an open-drawer title."""
    if package not in DOCS:
        return None
    matches = hits(nodes, label, package)
    if not root and len(matches) != 1:
        return None
    prefix = package + ":id/"
    list_id = prefix + ("roots_list" if root else "dir_list")
    found = []
    for title in matches:
        if title.get("text") != label or title.get("resource-id") != "android:id/title":
            continue
        chain = picker_chain(nodes, package, title)
        lists = [i for i, node in enumerate(chain) if node.get("resource-id") == list_id]
        if len(lists) != 1 or lists[0] < 2:
            continue
        i, = lists
        if root:
            # RootsFragment's ListView owns taps on its row children.
            if sum(node.get("resource-id") == prefix + "drawer_roots" for node in chain[i+1:]) != 1:
                continue
            row = chain[i-1]
        else:
            rows = [node for node in chain[1:i] if node.get("resource-id") == prefix + "item_root"]
            if len(rows) != 1 or rows[0].get("clickable") != "true":
                continue
            row, = rows
        target = box(row)
        if (picker_child_bounds(box(chain[i]), target) and picker_child_bounds(target, box(title))
                and min(target[2] - target[0], target[3] - target[1]) >= 32):
            found.append(target)
    return found[0] if len(found) == 1 else None


def picker_drawer_open(nodes, package):
    prefix = package + ":id/"
    witnesses = hits(nodes, "Open from", package)
    if len(witnesses) != 1 or witnesses[0].get("text") != "Open from":
        return False
    label, = witnesses
    chain = picker_chain(nodes, package, label)
    ids = [node.get("resource-id") for node in chain]
    if ids.count(prefix + "roots_toolbar") != 1 or ids.count(prefix + "drawer_roots") != 1:
        return False
    toolbar = ids.index(prefix + "roots_toolbar")
    drawer = ids.index(prefix + "drawer_roots")
    return (0 < toolbar < drawer and picker_child_bounds(box(chain[toolbar]), box(label))
            and picker_child_bounds(box(chain[drawer]), box(chain[toolbar])))


def picker_drawer_entry(nodes, package):
    if picker_drawer_open(nodes, package):
        return ("open",)
    # Do not dismiss an ambiguous Documents row/breadcrumb by hunting through
    # a new menu. The only standby route is the actual navigation button.
    if hits(nodes, "Documents", package) or hits(nodes, "Open from", package):
        return None
    roots = hits(nodes, "Show roots", package)
    if len(roots) != 1:
        return None
    control, = roots
    if control.get("content-desc") != "Show roots" or control.get("text"):
        return None
    target = ui_target(nodes, package, "Show roots")
    chain = picker_chain(nodes, package, control)
    toolbars = [node for node in chain[1:] if node.get("resource-id") == package + ":id/toolbar"]
    return ("show", target) if target and len(toolbars) == 1 and picker_child_bounds(box(toolbars[0]), target) else None


def pick_documents_directory(package, *, active, mark):
    ambiguous = False

    def actual_documents(nodes):
        nonlocal ambiguous
        rows = hits(nodes, "Documents", package)
        in_drawer = picker_drawer_open(nodes, package)
        ambiguous = bool(rows) and not in_drawer
        if not hits(nodes, "Open from", package):
            return picker_row(nodes, package, "Documents")

    mark("folder-direct-documents")
    try:
        # The API35 Google picker can start in primary storage and have no
        # drawer affordance. Observe two matching real document-list rows.
        target = stable(actual_documents, seconds=8)
        route = "direct-documents-row"
    except TimeoutError:
        # Seeing the name without a reliable row is not permission to try a
        # different control. End with a distinct diagnostic instead.
        if ambiguous:
            mark("folder-documents-row-unconfirmed")
            raise
        mark("folder-storage-roots")
        drawer = stable(lambda n: picker_drawer_entry(n, package))
        if drawer[0] == "show":
            require(active())
            click(drawer[1])
        mark("folder-internal-storage")
        # The displayed primary root comes from DEVICE_NAME on Android 15.
        raw = sh("settings", "get", "global", "device_name").decode("ascii").strip()
        storage = "Internal storage" if raw in ("", "null") else raw
        require(re.fullmatch(r"[A-Za-z0-9 ._()+-]{1,70}", storage))
        target_root = stable(lambda n: picker_row(n, package, storage, root=True)
                             if picker_drawer_open(n, package) else None)
        require(active())
        click(target_root)
        mark("folder-documents-after-drawer")
        target = stable(actual_documents)
        route = "drawer-root-then-documents-row"
    mark("folder-documents-tap")
    require(active())
    click(target)
    return route


def import_test_folder(folder, *, mark):
    # Real production menu, real system folder chooser, no indexed Downloads
    # or audio-result injection. Exact physical folder and real grant verified.
    mark("folder-grant-before")
    require(sh("am", "get-current-user").strip() == b"0")
    tree_permission(folder, "absent")
    mark("folder-open-import-menu")
    click(stable_tap(APP, "Add audio", lambda n: not labels(n) & NO_AUTOPLAY
                     and "No audio added yet" in labels(n)))
    mark("folder-open-chooser")
    click(stable_tap(APP, "Choose folder"))
    mark("folder-system-tree-intent")
    initial = read(lambda n: sum(bool(labels(n, p)) for p in DOCS) == 1)
    pkg, = [p for p in DOCS if labels(initial, p)]
    def active():
        return rooted_tree_invocation(sh("dumpsys", "activity", "activities"), pkg)

    require(active())
    route = pick_documents_directory(pkg, active=active, mark=mark)
    drawer_closed = lambda n: not hits(n, "Open from", pkg)
    mark("folder-fixture-directory")
    fixture = stable(lambda n: picker_row(n, pkg, folder) if drawer_closed(n) else None)
    require(active())
    click(fixture)
    mark("folder-system-use")
    # ACTION_OPEN_DOCUMENT_TREE does not let the user select individual files.
    # Require the exact fixture breadcrumb and visible enabled confirm control.
    click(stable_tap(pkg, "Use this folder", lambda n: drawer_closed(n) and title_count(n, folder, pkg) == 1))
    mark("folder-system-allow")
    expected_title = "Allow EarHaven to access files in " + folder + "?"
    click(stable_tap(pkg, "Allow", lambda n: title_count(n, expected_title, pkg) == 1))

    mark("folder-production-review")
    exact = {"Review folder import", "Audio files found: 3",
             "Checks this folder only, not subfolders. The files stay where they are."}
    abnormal = ("Already in this library source:", "The scan didn", "This folder can", "No supported audio")
    ready = lambda n: exact <= labels(n) and not labels(n) & NO_AUTOPLAY and not any(
        s.startswith(abnormal) for s in labels(n)) and not any(labels(n, p) for p in DOCS)
    confirmed = stable_tap(APP, "Import found audio", ready)
    foreground(APP)
    mark("folder-grant-preview")
    tree_permission(folder, "transient")
    mark("folder-production-confirm")
    require(stable_tap(APP, "Import found audio", ready) == confirmed)
    click(confirmed)

    mark("folder-import-result")
    complete = lambda n: {"Import results", REPORT} <= labels(n) and not labels(n) & NO_AUTOPLAY and not any(
        s.startswith(BAD_REPORT) for s in labels(n)) and "Review folder import" not in labels(n)
    done = stable_tap(APP, "Done", complete)
    foreground(APP)
    mark("folder-grant-after")
    tree_permission(folder, "read-persisted")
    mark("folder-report-close")
    require(stable_tap(APP, "Done", complete) == done)
    click(done)
    return route


def queue_open(nodes):
    return bool(hits(nodes, "Close queue"))


def library_frame(nodes, order):
    """At 540dp the mini-player's action label isn't visible button text."""
    count = single(nodes, "3 tracks")
    if not count or labels(nodes) & {"Pause", "Player options", "Minimize to library", "Open player"}:
        return None
    # Library text must independently prove all three original rows, in order.
    app = [n for n in nodes if n.get("package") == APP]
    rows = [count]
    for title in order:
        found = [n for n in app if n.get("text") == title]
        if len(found) != 1 or not (rect := box(found[0])) or rect[1] < rows[-1][3]:
            return None
        rows.append(rect)

    # MiniPlayerShortcut exposes the title as contentDescription instead. Find
    # the real clickable owner, separate from the adjacent Play button.
    parents = {child: node for node in app for child in node}

    def owner(node):
        while node is not None and node.get("enabled") == "true" and node.get("package") == APP:
            if node.get("clickable") == "true":
                return box(node)
            node = parents.get(node)

    shortcuts = [n for n in app if n.get("content-desc") in TITLES]
    if len(shortcuts) != 1 or shortcuts[0].get("content-desc") != order[0] or not box(shortcuts[0]):
        return None
    lead = owner(shortcuts[0])
    if not lead or lead[1] < max(860, rows[-1][3]):
        return None
    play = [b for n in hits(app, "Play") if (b := owner(n)) and abs(b[1] + b[3] - lead[1] - lead[3]) <= 6]
    if (len(play) != 1 or lead[2] > play[0][0]
            or any(min(r - l, b - t) < 48 for l, t, r, b in (lead, play[0]))):
        return None
    return rows, lead, play[0]


def visible_player(nodes, title, position=None, *, playing=False, next_title=None):
    wanted = {"Player options", "Minimize to library",
              "Pause" if playing else "Play", title}
    if not playing:
        wanted.add("Paused")
    if next_title is not None:
        wanted.add("Up next: " + next_title)
    seen = labels(nodes)
    if (not wanted <= seen or seen & {"Library", "Settings", "Listen", "Play" if playing else "Pause"}
            or queue_open(nodes)):
        return False
    stamp = clock(nodes, TITLES[title])
    return stamp >= 0 and (position is None or position == stamp)


def scroll_player_to_queue(title, stamp, next_title, *, mark=lambda _code: None):
    # A 2x title and queue can live on different player viewports. Require the
    # clock (same duration and second) and Next on real in-app views, not at once.
    need = {"Paused", "Minimize to library", "Player options"}
    got_clock = False
    for direction in (1, -1, 1):
        for tries in range(5):
            mark("large-open-player")
            tree = read(lambda n: need <= labels(n) and not queue_open(n))
            mark("large-open-paused")
            require("Pause" not in labels(tree))
            second = clock(tree, TITLES[title])
            if second >= 0:
                mark("large-open-clock-mismatch")
                require(second == stamp and "Play" in labels(tree))
                got_clock = True
            q = single(tree, "Queue")
            if (got_clock and "Up next: " + next_title in labels(tree) and q and
                    54 <= q[1] < q[3] <= SIZE[1] - 35):
                return tree
            if tries < 4:
                a, b = ("1005", "710") if direction == 1 else ("710", "1005")
                # x=26 is the scroll gutter and outside the back-gesture edge.
                sh("input", "swipe", "26", a, "26", b, "690")
    mark("large-open-clock-hidden" if not got_clock else "large-open-next-missing"
         if "Up next: " + next_title not in labels(tree) else "large-open-trigger")
    raise RuntimeError("Queue or unchanged player clock not visible")


def raster_text(rgb, rect, title, *, mark=lambda _code: None):
    """Prove complete printed synthetic ASCII title, not just an accessibility string."""
    mark("crop")
    left, top, right, bottom = rect
    require(22 <= left < right <= SIZE[0] - 22 and 45 <= top < bottom <= SIZE[1] - 35)
    w, h = right - left, bottom - top
    require(105 <= w <= 500 and 28 <= h <= 230)
    pixels = bytes((77*r + 150*g + 29*b) // 256 for y in range(top, bottom)
                   for x in range(left, right) for r, g, b in (rgb(x, y),))
    middle = sorted(pixels)[len(pixels) // 2]
    if middle < 128:
        pixels = pixels.translate(bytes(range(255, -1, -1)))
    pad = 12
    paper = b"\xff" * (w + 2 * pad)
    pgm = (f"P5\n{w + 2 * pad} {h + 2 * pad}\n255\n".encode() + paper * pad +
           b"".join(paper[:pad] + pixels[y*w:(y+1)*w] + paper[:pad] for y in range(h)) + paper * pad)
    mark("engine")
    tsv = subprocess.check_output(
        ["tesseract", "stdin", "stdout", "-l", "eng", "--psm", "6",
         "-c", "load_system_dawg=0", "-c", "load_freq_dawg=0", "tsv"],
        input=pgm, stderr=subprocess.PIPE, timeout=12)
    rows = [r for r in csv.DictReader(io.StringIO(tsv.decode()), delimiter="\t") if r["level"] == "5" and r["text"]]
    mark("words")
    require([r["text"].casefold() for r in rows] == title.casefold().split())
    mark("confidence")
    require(all(float(r["conf"]) >= 60 for r in rows))
    lines = {(r["block_num"], r["par_num"], r["line_num"]) for r in rows}
    mark("lines")
    require(len(lines) >= 2)
    mark("word-box")
    for row in rows:
        x, y, width, height = (int(row[key]) for key in ("left", "top", "width", "height"))
        require(x >= pad and y >= pad and x + width <= w + pad and y + height <= h + pad)
    return len(lines)


def shot(out, name, frame, current, order, *, mark=lambda _code: None):
    mark("large-shot-frame-before")
    check = lambda n: queue_frame(n, current, order, large=True)
    require(stable(check) == frame)
    foreground(APP)
    mark("large-shot-capture")
    png = adb("exec-out", "screencap", "-p")
    rgb = appearance_frame(png, dimensions=SIZE)
    mark("large-shot-frame-after")
    require(stable(check) == frame)
    mark("large-shot-witness")
    witness = appearance_frame(adb("exec-out", "screencap", "-p"), dimensions=SIZE)
    textboxes = [(frame["now"], current)] + [(f["text"], name) for f, name in zip(frame["rows"], order)]
    for (l, t, r, b), _ in textboxes:
        for y in range(t, b, 4):
            for x in range(l, r, 4):
                require(rgb(x, y) == witness(x, y))
    frame["lines"] = [raster_text(rgb, b, text, mark=lambda code: mark(f"large-ocr-{i}-{code}"))
                      for i, (b, text) in enumerate(textboxes)]
    frame["sha256"] = sha(png)
    (out / (name + ".png")).write_bytes(png)


def main(out, mark):
    mark("isolated-target")
    receipt = receipt_identity(os.environ)
    run, attempt = receipt["run"], receipt["attempt"]
    require(subprocess.check_output(["git", "rev-parse", "HEAD"]).strip() == receipt["commit"].encode())
    require(adb("emu", "avd", "name").splitlines()[0].strip() == f"eh-queue35-{run}-{attempt}".encode())
    for key, value in (("ro.build.version.sdk", b"35"), ("ro.product.cpu.abi", b"x86_64"),
                       ("sys.boot_completed", b"1")):
        require(sh("getprop", key).strip() == value)
    require(any(sh("getprop", k).strip() == b"1" for k in ("ro.boot.qemu", "ro.kernel.qemu")))
    require(not sh("pm", "list", "packages", APP).strip())
    boot_locale = locale()
    mark("offline-install")
    sh("cmd", "connectivity", "airplane-mode", "enable")
    sh("svc", "wifi", "disable")
    sh("svc", "data", "disable")
    sh("input", "keyevent", "82")
    sh("settings", "put", "system", "screen_off_timeout", "600000")
    start_locale, initialized = calibrated_locale(mark, boot_locale)
    mark("offline-install-apk")
    config(*FIRST)
    apk_sha = sha(APK.read_bytes())
    require(b"Success" in adb("install", "-t", str(APK), timeout=90))
    verify_install(mark, "installed", start_locale, apk_sha)
    folder = f"EH-Queue-{run}-{attempt}"
    directory = "/sdcard/Documents/" + folder
    hashes = write_samples(directory)
    verify_samples(directory, hashes)
    pid = launch()
    mark("folder-open-library")
    tap(read(lambda n: "Library" in labels(n)), "Library", bottom=True)
    folder_navigation = import_test_folder(folder, mark=mark)
    mark("folder-library-count-and-order")
    tree = read(lambda n: {"3 tracks", *TITLES} <= labels(n) and
                not labels(n) & {"Pause", "Player options", "Open player", "Minimize to library"})
    foreground(APP)
    positions = {title: single(tree, title) for title in TITLES}
    require(all(positions.values()) and len({r[1] for r in positions.values()}) == len(TITLES))
    first, second, third = sorted(TITLES, key=lambda t: positions[t][1])
    mark("explicit-play-then-pause")
    tap(tree, first)
    playing = read(lambda n: visible_player(n, first, playing=True, next_title=second) and clock(n, TITLES[first]) >= 2)
    start = clock(playing, TITLES[first])
    tap(playing, "Pause")
    current = read(lambda n: visible_player(n, first, next_title=second))
    position = clock(current, TITLES[first])
    require(2 <= start <= position <= start + 4)
    open_queue = lambda t: tap(scroll_player_to_queue(first, position, t), "Queue")
    queue = lambda order, large=True: stable(lambda n: queue_frame(n, first, order, large=large))
    mark("normal-open")
    open_queue(second)
    mark("normal-reference-label")
    config(*FIRST)
    normal = stable(lambda n: reference_frame(n, first))
    foreground(APP)
    mark("normal-close")
    click(normal["close"])
    read(lambda n: not queue_open(n) and {"Paused", "Minimize to library"} <= labels(n))

    mark("large-config")
    sh("wm", "density", "240")
    sh("settings", "put", "system", "font_scale", "2.0")
    config(*LARGE)
    mark("large-system-locale")
    require(locale() == start_locale)
    mark("large-app-locale")
    check_override(sh, "")
    entry = scroll_player_to_queue(first, position, second, mark=mark)
    mark("large-open-tap")
    tap(entry, "Queue")
    mark("large-frame")
    initial = stable(lambda n: queue_frame(n, first, (second, third), large=True,
                                          reject=lambda code: mark("large-frame-" + code)))
    mark("large-font-growth")
    normal_h = normal["now_label"][3] - normal["now_label"][1]
    require(initial["now_label"][3] - initial["now_label"][1] >= 2 * normal_h)
    shot(out, "queue", initial, first, (second, third), mark=mark)
    mark("move-third-up")
    # The pointer is inside the outer 48dp hit target, outside the small central icon.
    click(initial["rows"][1]["buttons"][0], y_shift=-32)
    moved = queue((third, second))
    click(moved["close"])
    scroll_player_to_queue(first, position, third)  # Move changes live next; paused item/time do not.
    open_queue(third)
    moved = queue((third, second))
    shot(out, "reordered", moved, first, (third, second))

    mark("remove-new-first")
    click(moved["rows"][0]["buttons"][2], y_shift=32)
    final = queue((second,))
    shot(out, "shortened", final, first, (second,))
    click(final["close"])
    scroll_player_to_queue(first, position, second)
    time.sleep(.6)
    scroll_player_to_queue(first, position, second)
    mark("library-minimize")
    tap(read(lambda n: "Minimize to library" in labels(n)), "Minimize to library")
    read(lambda n: {"Listen", "Library", "Settings"} <= labels(n) and "Minimize to library" not in labels(n))
    mark("library-normal-config")
    sh("wm", "density", "160")
    sh("settings", "put", "system", "font_scale", "1.0")
    config(*FIRST)
    mark("library-rows-and-shortcut")
    _, shortcut, _ = stable(lambda n: library_frame(n, (first, second, third)))
    foreground(APP)
    mark("library-reopen-paused")
    click(shortcut)
    read(lambda n: visible_player(n, first, position, next_title=second))
    scroll_player_to_queue(first, position, second)
    mark("library-same-process")
    foreground(APP)
    require(process_pid(lambda *args: adb("shell", *args, timeout=3)) == pid)
    verify_install(mark, "library", start_locale, apk_sha)
    mark("library-tree-grant")
    tree_permission(folder, "read-persisted")
    mark("library-source-hashes")
    verify_samples(directory, hashes)
    mark("queue-receipt")
    receipt.update({"api": 35, "abi": "x86_64", "size_px": SIZE, "density_dpi": 240,
                    "font_scale": 2.0, "language": "en-US-system-unmodified", "apk_sha256": apk_sha,
                    "preinstall_locale_materialized": initialized, "installed_apk_verified": True,
                    "import": "DocumentsUI/open-document-tree", "exact_read_only_persisted_tree": True,
                    "folder_navigation": folder_navigation,
                    "baseline_label_height": normal_h, "paused_seconds": position,
                    "same_app_process_after_move_remove": True, "library_count": 3,
                    "edge_taps_px_from_center": [-32, 32],
                    "sources_sha256": list(hashes.values()),
                    "frames": {"queue": initial, "reordered": moved, "shortened": final},
                    "scope": "Synthetic, offline debug UI only; not audio, TalkBack or physical hardware."})
    data = json.dumps(receipt, sort_keys=True, separators=(",", ":")) + "\n"
    require(len(data) < 4096)
    (out / "receipt.json").write_text(data, encoding="ascii")
    mark("passed")


if __name__ == "__main__":
    target_dir = Path(os.environ["RUNNER_TEMP"]) / OUT
    try:
        main(target_dir, lambda code: (target_dir / "stage.txt").write_text(stage_name(code), encoding="ascii"))
    except Exception:
        raise SystemExit("Queue proof incomplete; see the fixed stage marker") from None
