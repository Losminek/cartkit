"""List Maven code and resource evidence from one minified Android release, offline."""

from collections.abc import Iterator
from contextlib import contextmanager
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET
from typing import IO
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile, ZipInfo


MAX_MEMBER_BYTES = 64 * 1024 * 1024
BLOCK_BYTES = 64 * 1024


@contextmanager
def unique_zip(path: Path) -> Iterator[ZipFile]:
    with ZipFile(path) as archive:
        seen: set[str] = set()
        for member in archive.infolist():
            if member.filename in seen:
                raise ValueError(f"{path}: duplicitní člen ZIPu {member.filename}")
            if member.compress_type not in (ZIP_STORED, ZIP_DEFLATED):
                raise ValueError(f"{path}: {member.filename}: nepodporovaná metoda komprese {member.compress_type}")
            seen.add(member.filename)
        yield archive


def matching_size(packaged: ZipInfo, source_size: int) -> bool:
    if max(packaged.file_size, source_size) > MAX_MEMBER_BYTES:
        raise ValueError(f"{packaged.filename}: velikost překračuje limit {MAX_MEMBER_BYTES} bajtů")
    return packaged.file_size == source_size


def same_contents(source: IO[bytes], packaged: IO[bytes]) -> bool:
    # packaged is a ZipExtFile with a checked uncompressed size.
    while block := packaged.read(BLOCK_BYTES):
        if source.read(len(block)) != block:
            return False
    return source.read(1) == b""


def mapped_classes(path: Path) -> set[str]:
    classes = set()
    with path.open(encoding="utf-8") as lines:
        for line in lines:
            if line.endswith(":\n") and not line.startswith((" ", "#")):
                classes.add(line.partition(" -> ")[0])
            elif line.startswith("    ") and "(" in line:
                # A class may survive only as an inlined method in another class.
                match = re.search(r" ([\w.$]+)\.[^ .(]+\(", line)
                if match:
                    classes.add(match[1])
    return classes


def merged_resource_sources(build: Path) -> set[Path]:
    intermediates = build / "intermediates"
    roots: dict[str, Path] = {}
    for path in intermediates.glob("*source_set_path_map/release/*/file-map.txt"):
        for line in path.read_text(encoding="utf-8").splitlines():
            key, directory = line.split(maxsplit=1)
            roots[key] = Path(directory)

    sources: set[Path] = set()
    for path in intermediates.glob("merged_res_blame_folder/release/*/out/*/*.json"):
        records = json.loads(path.read_text(encoding="utf-8"))
        if isinstance(records, dict):
            records = [entry for log in records["logs"] for entry in log["map"]]
        for record in records:
            source = record["source"]
            if Path(source).is_absolute():
                sources.add(Path(source))
            else:
                key, _, name = source.partition(":/")
                if key in roots:
                    sources.add(roots[key] / name)
    return sources


def evidence(library: ET.Element, apk: ZipFile, mapped: set[str], merged_sources: set[Path]) -> str:
    matched_classes = set()
    resources = set()
    for jar_path in library.attrib.get("jars", "").split(":"):
        if not jar_path:
            continue
        with unique_zip(Path(jar_path)) as jar:
            for entry in jar.infolist():
                name = entry.filename
                if name.endswith(".class"):
                    cls = name[:-6].replace("/", ".")
                    if cls in mapped:
                        matched_classes.add(cls)
                elif not entry.is_dir() and name in apk.NameToInfo and matching_size(apk.getinfo(name), entry.file_size):
                    with jar.open(entry) as source, apk.open(name) as packaged:
                        if same_contents(source, packaged):
                            resources.add(name)
    if folder := library.get("folder"):
        aar = Path(folder)
        for directory in ("assets", "jni", "META-INF"):
            for file in (aar / directory).rglob("*"):
                if not file.is_file():
                    continue
                name = file.relative_to(aar).as_posix()
                if directory == "jni":
                    # Packaging may strip ELF symbols. Compare the ABI and exact library name.
                    native = "lib/" + name.removeprefix("jni/")
                    if native in apk.NameToInfo:
                        resources.add(native)
                elif name in apk.NameToInfo and matching_size(apk.getinfo(name), file.stat().st_size):
                    with file.open("rb") as source, apk.open(name) as packaged:
                        if same_contents(source, packaged):
                            resources.add(name)
    if resources:
        return min(resources)
    if matched_classes:
        return "R8 " + min(matched_classes)
    if folder:
        # AAPT2 can merge, rename or discard these. Record the input for the release provenance check.
        aar = Path(folder)
        res = aar / library.attrib.get("resFolder", "res")
        inputs = sorted(file for file in res.rglob("*") if file.is_file())
        for file in inputs:
            if file.absolute() in merged_sources:
                return f"jen prostředky (sloučeno z {file.relative_to(aar).as_posix()})"
        if inputs:
            return "jen prostředky (ověřit původ res/)"
    return "-"


def main() -> None:
    build = Path("androidApp/build")
    release = build / "outputs/apk/release"
    apks = sorted(release.glob("*.apk"))
    if len(apks) != 1:
        names = ", ".join(path.name for path in apks) or "žádný"
        raise ValueError(f"{release}: očekáván právě jeden release APK, nalezeno {len(apks)} ({names})")
    (model,) = (build / "intermediates/lint_vital_report_lint_model/release").glob(
        "*/release-artifact-dependencies.xml"
    )
    packaged = {item.attrib["name"] for item in ET.parse(model).findall("package/dependency")}
    libraries = ET.parse(model.with_name("release-artifact-libraries.xml")).findall("library")
    mapped = mapped_classes(build / "outputs/mapping/release/mapping.txt")
    merged_sources = merged_resource_sources(build)
    with unique_zip(apks[0]) as apk:
        for library in sorted(libraries, key=lambda lib: lib.attrib["name"]):
            if library.attrib["name"] not in packaged or "resolved" not in library.attrib:
                continue
            print(library.attrib["resolved"], evidence(library, apk, mapped, merged_sources), sep="\t")
        # These payloads can embed additional projects that Maven doesn't identify.
        for name in sorted(apk.namelist()):
            if (name.startswith(("lib/", "assets/")) and not name.startswith("assets/licenses/")) or name.endswith((".ttf", ".otf")):
                print(name, file=sys.stderr)


if __name__ == "__main__":
    try:
        main()
    except ValueError as error:
        sys.exit(str(error))
