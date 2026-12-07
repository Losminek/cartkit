from contextlib import chdir, redirect_stderr, redirect_stdout
from io import StringIO
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
from zipfile import ZIP_BZIP2, ZIP_LZMA, ZipExtFile, ZipFile

import license_inventory as inventory


class LicenseInventoryTest(unittest.TestCase):
    def setUp(self):
        temporary = TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        build = self.root / "androidApp/build"
        self.apk = build / "outputs/apk/release/release.apk"
        self.apk.parent.mkdir(parents=True)
        self.aar = self.root / "source.aar.extracted"
        self.aar.mkdir()
        self.jar = self.aar / "classes.jar"
        with ZipFile(self.apk, "w"), ZipFile(self.jar, "w"):
            pass
        model = build / "intermediates/lint_vital_report_lint_model/release/lint"
        model.mkdir(parents=True)
        (model / "release-artifact-dependencies.xml").write_text(
            '<dependencies><package><dependency name="fixture"/></package></dependencies>'
        )
        libraries = ET.Element("libraries")
        ET.SubElement(libraries, "library", name="fixture", resolved="fixture:lib:1",
                      jars=str(self.jar), folder=str(self.aar))
        ET.ElementTree(libraries).write(model / "release-artifact-libraries.xml")
        mapping = build / "outputs/mapping/release/mapping.txt"
        mapping.parent.mkdir(parents=True)
        mapping.write_text("")

    def evidence(self):
        output = StringIO()
        with chdir(self.root), redirect_stdout(output), redirect_stderr(StringIO()):
            inventory.main()
        return output.getvalue().strip().split("\t")[1]

    def test_equal_resources_are_compared_in_blocks_including_final_bytes(self):
        size = 64 * 1024
        data = b"x" * (2 * size) + b"\x00"
        reads = []
        original = ZipExtFile.read

        def bounded_read(reader, n=-1):
            self.assertTrue(0 < n <= size, f"unbounded read({n})")
            reads.append(n)
            return original(reader, n)

        for source in ("jar", "assets"):
            name = "a.bin" if source == "jar" else "assets/a.bin"
            with self.subTest(source=source):
                for equal in (True, False):
                    with ZipFile(self.apk, "w") as apk:
                        apk.writestr(name, data if equal else data[:-1] + b"!")
                    if source == "jar":
                        with ZipFile(self.jar, "w") as jar:
                            jar.writestr(name, data)
                    else:
                        file = self.aar / name
                        file.parent.mkdir(exist_ok=True)
                        file.write_bytes(data)
                    with patch.object(ZipExtFile, "read", bounded_read):
                        self.assertEqual(self.evidence(), name if equal else "-")
                    self.assertGreaterEqual(len(reads), 3)
                    reads.clear()

    def test_member_limit_applies_to_packaged_and_source_resources(self):
        name = "assets/data.bin"
        file = self.aar / name
        file.parent.mkdir()
        for source_size, apk_size in ((16, 16), (17, 16), (16, 17), (17, 17)):
            file.write_bytes(b"a" * source_size)
            with ZipFile(self.apk, "w") as apk:
                apk.writestr(name, b"a" * apk_size)
            with self.subTest(source=source_size, apk=apk_size), patch.object(
                inventory, "MAX_MEMBER_BYTES", 16, create=True
            ):
                if source_size == apk_size == 16:
                    self.assertEqual(name, self.evidence())
                else:
                    with self.assertRaisesRegex(ValueError, "data.bin.*limit"):
                        self.evidence()

    def test_duplicate_names_rejected_even_without_resource_match(self):
        for path in (self.jar, self.apk):
            with self.subTest(path=path.name), ZipFile(path, "w") as archive:
                archive.writestr("duplicate", b"a")
                with self.assertWarns(UserWarning):
                    archive.writestr("duplicate", b"b")
            with self.assertRaisesRegex(ValueError, "duplicitní člen ZIPu duplicate"):
                self.evidence()
            with ZipFile(path, "w"):
                pass

    def test_unsupported_compression_rejected_before_opening_member(self):
        for path in (self.jar, self.apk):
            for method in (ZIP_BZIP2, ZIP_LZMA):
                with self.subTest(path=path, method=method):
                    with ZipFile(path, "w", compression=method) as archive:
                        archive.writestr("payload", b"fixture")
                    with patch.object(ZipFile, "open", side_effect=AssertionError("opened member")):
                        with self.assertRaisesRegex(ValueError, "payload: nepodporovaná metoda komprese"):
                            self.evidence()
                    with ZipFile(path, "w"):
                        pass

    def test_ambiguous_apks_are_named(self):
        with ZipFile(self.apk.with_name("signed.apk"), "w"):
            pass
        with self.assertRaisesRegex(ValueError, "jeden release APK.*release.apk.*signed.apk"):
            self.evidence()

    def test_compiled_resource_input_requires_origin_check(self):
        file = self.aar / "res/values/strings.xml"
        file.parent.mkdir(parents=True)
        self.assertEqual("-", self.evidence())
        file.write_text('<resources><string name="label">Label</string></resources>')
        self.assertEqual("jen prostředky (ověřit původ res/)", self.evidence())

    def test_merge_origin_matches_the_exact_aar_path_and_resolves_build_aliases(self):
        file = self.aar / "res/drawable/icon.xml"
        file.parent.mkdir(parents=True)
        file.write_text("<shape/>")
        build = self.root / "androidApp/build/intermediates"
        path_map = build / "android_res_source_set_path_map/release/task/file-map.txt"
        path_map.parent.mkdir(parents=True)
        path_map.write_text(f"aar-0 {self.aar / 'res'}\nother-1 {self.root / 'other/res'}\n")
        out = build / "merged_res_blame_folder/release/task/out"
        single = out / "single/mergeReleaseResources.json"
        single.parent.mkdir(parents=True)
        single.write_text(json.dumps([{"source": "other-1:/drawable/icon.xml"}]))
        self.assertEqual("jen prostředky (ověřit původ res/)", self.evidence())
        single.write_text(json.dumps([{"source": "aar-0:/drawable/icon.xml"}]))
        self.assertEqual("jen prostředky (sloučeno z res/drawable/icon.xml)", self.evidence())

        single.write_text("[]")
        multi = out / "multi-v2/values.json"
        multi.parent.mkdir()
        value = self.aar / "res/values/strings.xml"
        value.parent.mkdir()
        value.write_text("<resources/>")
        multi.write_text(json.dumps({"logs": [{"map": [{"source": str(value)}]}]}))
        self.assertEqual("jen prostředky (sloučeno z res/values/strings.xml)", self.evidence())


if __name__ == "__main__":
    unittest.main()
