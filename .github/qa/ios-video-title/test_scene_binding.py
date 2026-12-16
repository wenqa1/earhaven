"""Offline synthetic container checks only; never invokes Xcode or a simulator."""
import hashlib
import hmac
from pathlib import Path
import shutil
import tempfile
import unittest
from unittest.mock import patch
import uuid

import native


def uid():
    return str(uuid.uuid4()).upper()


class BindingTest(unittest.TestCase):
    def exercise(self, mode, failure=None):
        with tempfile.TemporaryDirectory() as tmp, patch.object(Path, "home", return_value=Path(tmp).resolve()):
            device = uid()
            base = Path.home() / "Library/Developer/CoreSimulator/Devices" / device
            data = base / "data/Containers/Data/Application" / uid()
            (data / "tmp").mkdir(parents=True)
            app = base / "Test.app"
            app.mkdir()
            (app / "EarHaven").write_bytes(b"app")
            (app / "EarHaven.debug.dylib").write_bytes(b"image")
            hashes = native.arm.binaries(app)
            library = data / "Library/Application Support/Audio"
            library.mkdir(parents=True)
            media = library / "Synthetic.mp4"
            sample = b"unit test only"
            media.write_bytes(sample)
            sha = hashlib.sha256(sample).hexdigest()
            checks, used = {}, set()
            self.assertTrue(native.fresh_data(device, data, used))
            challenge = native.seed_scene(media, sha, checks)
            scene = challenge, data.stat(), used
            current = data if mode == "same" else data.with_name(uid())
            if mode == "migration":
                shutil.copytree(data, current)
                shutil.rmtree(data)
            elif current != data:
                data.rename(current)
            movie = current / media.relative_to(data)
            support = movie.parent.parent
            start = support / "eh-movie-binding-entry"
            end = support / "eh-movie-binding-paused"
            seed = support / "eh-movie-binding-challenge"
            identity = f"{current.name}:{current.stat().st_ino}:{movie.stat().st_ino}".encode("ascii")
            payload = challenge + identity
            key = bytes(range(32))
            start.write_bytes(hmac.digest(key, b"entry" + payload, "sha256"))
            end.write_bytes(key + hmac.digest(key, b"paused" + payload, "sha256"))
            if mode == "different-device":
                device = uid()
            elif mode == "stale-donor":
                data.mkdir()
            elif mode == "reused":
                used.add(current.name)
            elif mode == "wrong-key":
                end.write_bytes(bytes(32) + end.read_bytes()[32:])
            elif mode == "wrong-entry":
                start.write_bytes(hmac.digest(bytes(32), b"entry" + payload, "sha256"))
            elif mode == "wrong-phase":
                start.write_bytes(end.read_bytes()[32:])
            elif mode == "missing-entry":
                start.unlink()
            elif mode == "missing-pause":
                end.unlink()
            elif mode == "oversized":
                end.write_bytes(bytes(65))
            elif mode == "symlink":
                start.rename(support / "other")
                start.symlink_to(support / "other")
            elif mode == "duplicated":
                (support / "extra").hardlink_to(end)
            elif mode == "challenge":
                seed.write_bytes(bytes(48))
            elif mode == "changed-leaf":
                current = current.rename(current.with_name(uid()))
            elif mode == "new-inode":
                movie.rename(support / "held")
                movie.write_bytes(sample)
            elif mode == "new-root":
                old = current.rename(current.with_name(uid()))
                shutil.copytree(old, current)
            elif mode == "extra":
                (movie.parent / ".extra").write_bytes(b"other")
            elif mode == "changed-media":
                movie.write_bytes(sample + b"!")
            elif mode == "changed-app":
                (app / "EarHaven.debug.dylib").write_bytes(b"replacement")
            elif mode == "system":
                scene = None

            def lookup(action, udid, bundle, kind):
                self.assertEqual((action, udid, bundle), ("get_app_container", device, native.phone.BUNDLE))
                return str({"app": app, "data": current}[kind])

            with patch.object(native.phone, "sim", side_effect=lookup):
                def run():
                    return native.verify_post_test_binding(device, data, library, media, sha, hashes, checks, scene=scene)

                if failure:
                    with self.assertRaisesRegex(RuntimeError, failure):
                        run()
                    self.assertIn(checks[failure], {"mismatch", "error"})
                else:
                    self.assertEqual(run(), current)
                    self.assertEqual(checks["movie_process_pair"], "pass")
                    self.assertEqual(checks["data_container_exact"], current == data)
                    self.assertEqual(checks["data_inode_unchanged"], mode != "migration")
            self.assertTrue(all(type(v) is bool or v in {"pass", "error", "mismatch"} for v in checks.values()))

    def test_accepted(self):
        for mode in ("same", "rename", "migration"):
            with self.subTest(mode=mode):
                self.exercise(mode)

    def test_rejected(self):
        cases = {
            "current_data": ("different-device", "reused"), "donor_retired": ("stale-donor",),
            "movie_process_pair": ("wrong-key", "wrong-entry", "wrong-phase", "missing-entry", "missing-pause",
                                   "oversized", "symlink", "duplicated", "changed-leaf", "new-inode", "new-root"),
            "challenge": ("challenge",), "sole_fixture": ("extra",), "fixture_sha256": ("changed-media",),
            "app_binary_digests": ("changed-app",), "data_container_exact": ("system",),
        }
        for failure, modes in cases.items():
            for mode in modes:
                with self.subTest(mode=mode):
                    self.exercise(mode, failure)


if __name__ == "__main__":
    unittest.main()
