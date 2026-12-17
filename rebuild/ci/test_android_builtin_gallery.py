"""Negative controls for gallery-only CI. Synthetic UI trees; no adb or app access."""
import unittest
from xml.etree import ElementTree as ET

import android_builtin_gallery as g


def node(label="", *, top=100, bottom=152, **attrs):
    return ET.Element("node", package=g.APP, text=label, bounds=f"30 {top} 510 {bottom}",
                      enabled="true", **attrs)


def box(n):
    return tuple(map(int, n.get("bounds").split()))


def find(nodes, label):
    return [box(n) for n in nodes if n.get("package") == g.APP and n.get("text") == label]


def catalog(applied):
    root = node()
    for i, layout in enumerate(g.LAYOUTS):
        card = node(top=110+i*180, bottom=280+i*180, clickable="true")
        card.extend(node(text) for text in (layout, "Built in", "Preview layout",
                    "Currently applied" if layout == applied else "Not applied"))
        root.append(card)
    return root


def preview(video):
    root = node()
    for i, label in enumerate((g.AUDIO, g.VIDEO)):
        row = node(top=300+i*48, bottom=348+i*48, checkable="true",
                   checked=str(video == i).lower(), clickable=str(video != i).lower())
        row.append(node(label))
        root.append(row)
    root.append(node(g.APPLY, top=584, bottom=632, clickable="true"))
    return root


def checkpoint(staged):
    items = ["Last listening session", "First", "Last position: 0:07", "Tracks: 2",
             "Queue restored. Playback is paused." if staged else "Restore queue"]
    if staged:
        items.append("Play")
    items.extend(("First", "Second"))  # Also displayed lower in the home feed.
    return [node(label, top=100+i*60, bottom=150+i*60) for i, label in enumerate(items)]


class Gallery(unittest.TestCase):
    def test_card_state_must_belong_to_correct_preset(self):
        for layout in g.LAYOUTS:
            root = catalog(layout)
            for name in g.LAYOUTS:
                self.assertEqual(g.saved_cards(list(root.iter()), name, box), name == layout)
        for fault in ("two-applied", "missing", "misplaced", "disabled", "duplicate"):
            root = catalog(g.IMMERSIVE)
            if fault == "two-applied":
                root[1][-1].set("text", "Currently applied")
            elif fault == "missing":
                root[0].remove(root[0][1])
            elif fault == "misplaced":
                root[2].set("bounds", root[1].get("bounds"))
            elif fault == "disabled":
                root[2].set("enabled", "false")
            else:
                root.append(node(g.COMPACT))
            self.assertFalse(g.saved_cards(list(root.iter()), g.IMMERSIVE, box), fault)

    def test_both_example_radios_and_sketch_geometry(self):
        for video in (False, True):
            root = preview(video)
            self.assertEqual(g.sketch_bounds(list(root.iter()), video, box), (42, 416, 498, 564))
            self.assertIsNone(g.sketch_bounds(list(root.iter()), not video, box))
            root[1].set("checked", root[0].get("checked"))
            self.assertIsNone(g.sketch_bounds(list(root.iter()), video, box))
        for bounds in ("30 490 510 542", "30 830 510 882", "30 584 45 632"):
            root = preview(True)
            root[-1].set("bounds", bounds)
            self.assertIsNone(g.sketch_bounds(list(root.iter()), True, box))

    def test_radio_or_status_changes_are_not_sketch_changes(self):
        rect = (42, 416, 498, 564)
        dark = lambda x, y: (0, 0, 0)
        for image in (dark, lambda x, y: (255 if y < 416 else 0, 0, 0),
                      lambda x, y: (255 if y == 440 else 0, 0, 0)):
            with self.assertRaises(RuntimeError):
                g.changed_sample(dark, image, rect)
        self.assertGreater(g.changed_sample(dark, lambda x, y: (200 if y > 500 else 0, 0, 0), rect), .3)

    def test_player_order_cannot_be_inferred_from_a_card(self):
        tree = [node("Play"), node(g.SEEK, top=200, bottom=260)]
        self.assertTrue(g.player_order(tree, g.COMPACT, find))
        self.assertFalse(g.player_order(tree, g.IMMERSIVE, find))
        for s in (g.APPLY, "Pause", "Play", g.SEEK, "Open lyrics", g.CLOSE):
            self.assertFalse(g.player_order(tree+[node(s)], g.COMPACT, find), s)
        tree[0].set("bounds", "20 266 74 320")
        self.assertTrue(g.player_order(tree, g.IMMERSIVE, find))

    def test_cold_checks_need_correct_saved_identity_and_explicit_staging(self):
        for staged in (False, True):
            tree = checkpoint(staged)
            self.assertTrue(g.offered(tree, "First", 7, staged, find))
            self.assertFalse(g.offered(tree, "Second", 7, staged, find))
            self.assertFalse(g.offered(tree, "First", 0, staged, find))
            self.assertFalse(g.offered(tree, "First", 7, not staged, find))
            for s in ("Pause", g.OPTIONS, "Minimize to library"):
                self.assertFalse(g.offered(tree+[node(s)], "First", 7, staged, find), s)
            self.assertFalse(g.offered(tree[0:1]+tree[2:], "First", 7, staged, find))


if __name__ == "__main__":
    unittest.main()
