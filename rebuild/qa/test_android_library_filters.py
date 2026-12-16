"""Offline guards for the opt-in native Library exercise, not device proof."""
from itertools import combinations
from pathlib import Path
import re
import sys
import unittest
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "ci"))
from android_library_filters_smoke import APP, EXPECTED, LABELS, scope_frame

WAV = "Night Rain over Cedar Woods and an Open Window"
DIRS = {"en-US": "values", "en-GB": "values-en-rGB", "ja": "values-ja", "ko": "values-ko",
        "zh-Hans": "values-zh", "zh-Hant": "values-b+zh+Hant"}


def xml_node(rect, *, text="", desc="", tap=False, selected=False, enabled=True):
    l, t, r, b = rect
    return ET.Element("node", bounds=f"[{l},{t}][{r},{b}]", package=APP, text=text,
                      selected=str(selected).lower(), enabled=str(enabled).lower(),
                      clickable=str(tap).lower(), focusable="true", **{"content-desc": desc})


def box(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))


def find(nodes, label, area=lambda _: True):
    return [box(n) for n in nodes if label in (n.get("text"), n.get("content-desc")) and area(box(n))]


def fixture(tag, index=0, rows=1):
    nav, labels, anchors = LABELS[tag]
    root = xml_node((0, 0, 540, 1200))
    tree = {}
    tree["heading"] = xml_node((30, 132, 485, 205), text=nav[1])
    tree["anchor"] = xml_node((120, 550, 481, 612), text=anchors[index])
    tree["item"] = xml_node((24, 872, 430, 1004), tap=True, desc=WAV)
    regions = {
        1: ((30, 232, 128, 311), (134, 232, 330, 311), (336, 232, 510, 311)),
        2: ((30, 232, 208, 311), (214, 232, 510, 311), (30, 318, 300, 397)),
        3: ((30, 232, 510, 311), (30, 318, 510, 397), (30, 404, 510, 483)),
    }
    for i, (name, rect) in enumerate(zip(labels, regions[rows])):
        l, t, r, b = rect
        tree[f"tab-{i}"] = parent = xml_node(rect, tap=i != index, selected=i == index)
        parent.append(xml_node((l+8, t+15, r-8, b-15), text=name))
    for i, name in enumerate((*nav, EXPECTED[tag][1])):
        l = 30 + 160*i
        tree[f"nav-{i}"] = tab = xml_node((l, 1032, l+154, 1152), tap=i != 1, selected=i == 1)
        tab.append(xml_node((l+12, 1092, l+140, 1135), text=name))
    root.extend(tree.values())
    return root, tree


def exercise(root, tag, index):
    return scope_frame(list(root.iter()), tag, index, box=box, find=find, title=WAV)


class LibraryFiltersTests(unittest.TestCase):
    def test_exact_six_resource_catalogs(self):
        self.assertEqual(set(DIRS), set(LABELS))
        keys = (("listen", "library"), ("library_all", "favorites", "playlists_heading"),
                ("library_search", "empty_favorites", "playlists_empty"))
        for tag, folder in DIRS.items():
            with self.subTest(tag=tag):
                path = ROOT / "android/app/src/main/res" / folder / "strings.xml"
                strings = {child.attrib["name"]: "".join(child.itertext())
                           for child in ET.parse(path).getroot().findall("string")}
                self.assertEqual(LABELS[tag], tuple(tuple(strings[k] for k in key) for key in keys))
                self.assertEqual(EXPECTED[tag][1], strings["settings"])
                self.assertEqual(EXPECTED[tag][4], strings["pause"])

    def test_every_scope_keeps_order_and_exact_targets(self):
        for tag in DIRS:
            for rows in ((1,) if tag == "en-US" else (1, 2, 3)):
                targets = None
                for idx in range(3):
                    with self.subTest(locale=tag, rows=rows, scope=idx):
                        measured = exercise(fixture(tag, idx, rows)[0], tag, idx)
                        self.assertEqual(measured["rows"], rows)
                        if targets is None:
                            targets = measured["targets"]
                        self.assertEqual(targets, measured["targets"])
                        for a, b in combinations(targets, 2):
                            self.assertTrue(a[2] <= b[0] or a[3] <= b[1])

    def test_selected_scope_is_not_enough_to_prove_correct_body(self):
        root, tree = fixture("ko", 1, 2)
        tree["anchor"].set("text", LABELS["ko"][2][0])
        self.assertIsNone(exercise(root, "ko", 1))
        root, tree = fixture("ja", 2, 3)
        tree["item"].set("content-desc", "Other track")
        self.assertIsNone(exercise(root, "ja", 2))
        root, tree = fixture("zh-Hant", 1, 2)
        tree["tab-1"].set("selected", "false")
        self.assertIsNone(exercise(root, "zh-Hant", 1))

    def test_reject_ellipsis_overlaps_and_tiny_targets(self):
        for rect in ((100, 232, 208, 311), (220, 232, 510, 303), (220, 232, 510, 311)):
            root, content = fixture("en-GB", 0)
            l, t, r, b = rect
            content["tab-1"].set("bounds", f"[{l},{t}][{r},{b}]")
            if rect == (220, 232, 510, 311):
                list(content["tab-1"])[0].set("text", "Favourites…")
            self.assertIsNone(exercise(root, "en-GB", 0))

    def test_reject_regressed_us_stacking(self):
        with self.assertRaisesRegex(RuntimeError, "regressed"):
            exercise(fixture("en-US", 0, 3)[0], "en-US", 0)
