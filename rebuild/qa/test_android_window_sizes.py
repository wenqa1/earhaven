"""Geometry guardrails for native window screenshots; not a substitute for an AVD."""
from pathlib import Path
import sys
import unittest
from xml.etree.ElementTree import Element, SubElement

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "ci"))
from android_window_sizes import APP, NARROW, SHALLOW, TABS, _targets


def bounds(node):
    return tuple(int(v) for v in node.get("bounds", "").split(","))


def controls(config, selected="Library", icons=False):
    root = Element("node", package=APP)
    w, h, dpi, _ = config
    margin = 12 * dpi // 160
    size = 48 * dpi // 160
    for i, label in enumerate(TABS):
        left = margin + i * size
        box = (left, h - size - margin, left + size, h - margin)
        tab = SubElement(root, "node", package=APP, clickable=str(selected != label).lower(),
                         enabled="true", focusable="true", selected=str(selected == label).lower(),
                         bounds=",".join(map(str, box)))
        SubElement(tab, "node", package=APP, **{"content-desc" if icons else "text": label})
    return root


class WindowTargetsTest(unittest.TestCase):
    def test_both_modes_accept_real_owners_at_the_threshold(self):
        for config in (NARROW, SHALLOW):
            for icons in (False, True):
                root = controls(config, icons=icons)
                tabs, _ = _targets(list(root.iter()), bounds, config, "Library")
                self.assertEqual(tuple(tabs), TABS)
                self.assertEqual(min(b[2] - b[0] for b in tabs.values()), 48 * config[2] // 160)

    def test_dense_phone_rejects_a_one_pixel_clipped_action(self):
        root = controls(NARROW)
        root[0].set("bounds", "24,1160,119,1256")
        self.assertIsNone(_targets(list(root.iter()), bounds, NARROW, "Library"))

    def test_wrong_tab_disabled_overlap_or_foreign_content_is_rejected(self):
        for key, value in (("selected", "true"), ("enabled", "false"), ("bounds", "13,260,61,308"),
                           ("package", "other")):
            root = controls(SHALLOW, icons=True)
            root[2].set(key, value)
            self.assertIsNone(_targets(list(root.iter()), bounds, SHALLOW, "Library"))
        root = controls(SHALLOW, selected="Settings")
        self.assertIsNone(_targets(list(root.iter()), bounds, SHALLOW, "Library"))


if __name__ == "__main__":
    unittest.main()
