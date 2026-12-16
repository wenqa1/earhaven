"""Offline XML, position and frame guards. No emulator or screenshots generated here."""
from pathlib import Path
import sys
import unittest
from xml.etree import ElementTree as ET

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
import android_player_large as large

TITLE = "Night Rain over Cedar Woods and an Open Window"
HEART = f"Add {TITLE} to Favorites"


def box(node):
    return tuple(map(int, node.get("bounds").split()))


def find(nodes, label):
    return [box(n) for n in nodes if n.get("package") == large.APP and n.get("text") == label]


def view(**changes):
    items = {
        large.EXIT: (27, 48, 99, 120), large.MENU: (441, 48, 513, 120),
        "Paused": (193, 57, 347, 111), TITLE: (24, 367, 516, 776),
        "Local audio  ·  WAV": (24, 296, 429, 343), HEART: (444, 280, 516, 352),
        large.SEEK: (9, 776, 531, 848), "0:04": (24, 848, 94, 897),
        "Play": (213, 920, 327, 1034),
    }
    items.update(changes)
    return [ET.Element("node", package=large.APP, text=label, bounds=" ".join(map(str, rect)),
                       clickable="true", enabled="true") for label, rect in items.items() if rect]


def check(nodes, favorite=False):
    return large._window(nodes, TITLE, 4, "Paused", 20, find=find, box=box, favorite=favorite)


class TestLargePlayer(unittest.TestCase):
    def test_both_or_separate_views(self):
        self.assertTrue({"play", "favorite"} <= check(view()).keys())
        top = check(view(**{TITLE: (24, 367, 516, 1164), large.SEEK: None, "Play": None, "0:04": None}))
        self.assertIn("favorite", top)
        self.assertNotIn("play", top)
        tail = check(view(**{TITLE: (24, 132, 516, 776), HEART: None, "Local audio  ·  WAV": None}))
        self.assertIn("play", tail)
        self.assertNotIn("favorite", tail)

    def test_stale_size_clock_route_and_title(self):
        for changes in ({"Paused": (235, 66, 305, 96)}, {"0:04": None, "0:05": (24, 848, 94, 897)},
                        {"Library": (51, 1090, 160, 1161)}, {TITLE: None}, {"Pause": (213, 920, 327, 1034)},
                        {large.EXIT: (27, 48, 98, 120)}, {TITLE: (24, 367, 516, 777)}):
            with self.subTest(changes=changes):
                self.assertIsNone(check(view(**changes)))

    def test_wrong_target_and_row_collisions(self):
        for changes in ({HEART: (444, 280, 515, 352)}, {HEART: (444, 300, 516, 372)},
                        {HEART: (415, 280, 487, 352)}, {HEART: None}):
            with self.subTest(changes=changes):
                self.assertNotIn("favorite", check(view(**changes)))
        self.assertNotIn("play", check(view(Play=(213, 1100, 327, 1184))))
        self.assertNotIn("play", check(view(**{"0:04": None})))
        self.assertNotIn("play", check(view(Play=(213, 845, 327, 959))))

    def test_favorite_change_and_duplicate_rejected(self):
        remove = f"Remove {TITLE} from Favorites"
        on = view(**{HEART: None, remove: (444, 280, 516, 352)})
        self.assertEqual(check(view()), check(on, True))
        self.assertNotIn("favorite", check(on))
        self.assertNotIn("favorite", check(view(**{remove: (444, 280, 516, 352)})))
        nodes = view()
        nodes.append(next(n for n in nodes if n.get("text") == TITLE))
        self.assertIsNone(check(nodes))

    def test_clock_is_outside_sample_but_animation_is_not(self):
        fixed = lambda x, y: (0, 0, 0)
        bounds = check(view()).values()
        large._steady(fixed, lambda x, y: (255 if y < 36 else 0, 0, 0), bounds)
        with self.assertRaises(RuntimeError):
            large._steady(fixed, lambda x, y: (255 if 300 <= y <= 315 else 0, 0, 0), bounds)
