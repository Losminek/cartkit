import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import mock_open, patch

TOOLS = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("latest", TOOLS / "release_latest_json.py")
assert spec and spec.loader
latest = importlib.util.module_from_spec(spec)
spec.loader.exec_module(latest)


class ManifestTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / "latest.json"
        self.data = json.loads((TOOLS / "testdata/latest-valid.json").read_text())

    def build(self, **changes):
        args = dict(version="1.0.0", apk_sha="b" * 64, cert="a" * 64, sdk=29, released="2026-12-06",
                    notes={"cs": "Karty", "en": "Cards"})
        return latest.manifest(**(args | changes))

    def test_valid(self):
        self.assertEqual(self.data, self.build())
        latest.check(TOOLS / "testdata/latest-valid.json", "1.0.0", "b"*64, "a"*64, 29)

    def test_invalid_fixtures(self):
        for path in sorted((TOOLS / "testdata").glob("latest-invalid-*.json")):
            with self.subTest(path=path.name), self.assertRaises(ValueError):
                latest.check(path, "1.0.0", "b"*64, "a"*64, 29)

    def test_certificate_normalized(self):
        self.assertEqual("a"*64, self.build(cert=":".join(["AA"]*32))["certSha256"])

    def test_500(self):
        self.assertEqual("🛒"*500, self.build(notes={"en": "ok", "cs": "🛒"*500})["notes"]["cs"])

    def test_501(self):
        with self.assertRaises(ValueError):
            self.build(notes={"en": "ok", "cs": "🛒"*501})

    def test_control(self):
        with self.assertRaises(ValueError):
            self.build(notes={"en": "a\x85b", "cs": "ok"})

    def test_bidi(self):
        with self.assertRaises(ValueError):
            self.build(notes={"cs": "abc\u2066", "en": "ok"})

    def test_zero_sdk(self):
        with self.assertRaises(ValueError):
            self.build(sdk=0)

    def test_extra_language(self):
        with self.assertRaises(ValueError):
            self.build(notes={"en": "ok", "cs": "ok", "sk": "ok"})

    def test_malformed_root(self):
        for text in ['[]', '{"schema":1,"schema":1}', 'x'*16385]:
            self.path.write_text(text)
            with self.subTest(text=text[:15]), self.assertRaises(ValueError):
                latest.check(self.path, "1.0.0", "b"*64, "a"*64, 29)

    def test_oversize_read_bound(self):
        reader = mock_open(read_data=b"x"*32768)
        with patch.object(Path, "open", reader), self.assertRaisesRegex(ValueError, "16 KiB"):
            latest.check(self.path, "1.0.0", "b"*64, "a"*64, 29)
        reader().read.assert_called_once_with(16385)

    def test_certificate_document_utf8_in_ascii_locale(self):
        root = Path(self.temp.name)
        (root/"docs").mkdir()
        (root/"docs/distribuce.md").write_text("Otisk release certifikátu (SHA-256): "+"a"*64,
                                                encoding="utf-8")
        script = ("import runpy,sys; from pathlib import Path; "
                  "f=runpy.run_path(sys.argv[1])['recorded_certificate']; "
                  "f.__globals__['ROOT']=Path(sys.argv[2]); print(f())")
        res = subprocess.run([sys.executable, "-I", "-X", "utf8=0", "-c", script,
                              TOOLS/"release_latest_json.py", root], env=os.environ | {"LC_ALL":"C"},
                             capture_output=True)
        self.assertEqual(res.stdout.strip(), b"a"*64, res.stderr)

    def test_exact_schema(self):
        for key, value in (("schema", True), ("sample", False), ("released", "2026-02-31")):
            self.path.write_text(json.dumps(self.data | {key: value}))
            with self.subTest(key=key), self.assertRaises(ValueError):
                latest.check(self.path, "1.0.0", "b"*64, "a"*64, 29)

    def test_cli_changelog_and_deterministic_bytes(self):
        apk = self.path.with_suffix(".bin")
        apk.write_bytes(b"synthetic APK input")
        cmd = [sys.executable, "-I", str(TOOLS / "release_latest_json.py"), "build", "--apk", str(apk),
               "--version", "1.0.0", "--cert", "A"*64, "--released", "2026-12-06", "--min-sdk", "29", "--out", str(self.path)]
        subprocess.run(cmd, check=True)
        first = self.path.read_bytes()
        subprocess.run(cmd, check=True)
        self.assertEqual(first, self.path.read_bytes())
        self.assertNotEqual(json.loads(first)["notes"]["cs"], json.loads(first)["notes"]["en"])
        subprocess.run(cmd + ["--notes-cs", "Karty", "--notes-en", "Cards"], check=True)
        self.assertEqual(json.loads(self.path.read_bytes())["notes"], self.data["notes"])


if __name__ == "__main__":
    unittest.main()
