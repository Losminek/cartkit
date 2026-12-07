"""Generate and verify the exact bytes/fields shared by CartKit, GitHub and the website."""
import argparse
import datetime
import hashlib
import json
import re
import sys
import unicodedata
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
PAGE = "https://www.daniel.losak.cz/cartkit"
REPO = "https://github.com/Losminek/cartkit"
VERSION = re.compile(r"(0|[1-9][0-9]{0,4})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)")
BIDI = set("\u061c\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069")


def version_code(version: str) -> int:
    parts = VERSION.fullmatch(version)
    if not parts:
        raise ValueError("versionName musí mít tvar X.Y.Z")
    major, minor, patch = map(int, parts.groups())
    code = major * 10000 + minor * 100 + patch
    if major > 20000 or code == 0:
        raise ValueError("verze mimo rozsah")
    return code


def digest(value: str) -> str:
    if not re.fullmatch(r"[a-fA-F0-9]{64}|(?:[a-fA-F0-9]{2}:){31}[a-fA-F0-9]{2}", value):
        raise ValueError("neplatný otisk SHA-256")
    return value.lower().replace(":", "")


def recorded_certificate(document: str | None = None) -> str:
    prefix = "Otisk release certifikátu (SHA-256):"
    if document is None:
        document = (ROOT / "docs/distribuce.md").read_text(encoding="utf-8")
    lines = [s for s in document.splitlines() if s.startswith(prefix)]
    if len(lines) != 1:
        raise ValueError("docs/distribuce.md musí obsahovat jediný řádek otisku")
    return digest(lines[0][len(prefix):].strip())


def manifest(version: str, apk_sha: str, cert: str, sdk: int, released: str, notes: dict) -> dict:
    if type(sdk) is not int or not 1 <= sdk <= 1000:
        raise ValueError("minSdk mimo rozsah")
    if not isinstance(released, str) or datetime.date.fromisoformat(released).isoformat() != released:
        raise ValueError("neplatné datum vydání")
    if not isinstance(notes, dict) or set(notes) != {"cs", "en"}:
        raise ValueError("notes musí obsahovat právě cs a en")
    for value in notes.values():
        if not isinstance(value, str) or not value.strip() or len(value) > 500:
            raise ValueError("poznámka musí mít 1 až 500 znaků")
        if any(c in BIDI or unicodedata.category(c) in {"Cc", "Cs"} for c in value):
            raise ValueError("nepovolený znak v poznámce")
    return dict(schema=1, versionName=version, versionCode=version_code(version), minSdk=sdk,
                released=released, pageUrl=PAGE, apkUrl=f"{REPO}/releases/download/v{version}/cartkit-{version}.apk",
                certSha256=digest(cert), sha256=digest(apk_sha), notes=notes)


def unique_object(pairs: list[tuple[str, Any]]) -> dict:
    result = dict(pairs)
    if len(result) != len(pairs):
        raise ValueError("duplicitní pole JSON")
    return result


def check(path: Path, version: str, apk_sha: str, cert: str, sdk: int) -> None:
    with path.open("rb") as stream:
        raw = stream.read(16385)
    if len(raw) > 16384:
        raise ValueError("latest.json přesahuje 16 KiB")
    data = json.loads(raw.decode("utf-8"), object_pairs_hook=unique_object)
    if not isinstance(data, dict):
        raise ValueError("očekáván objekt JSON")
    if "released" not in data or "notes" not in data:
        raise ValueError("chybí released nebo notes")
    expected = manifest(version, apk_sha, cert, sdk, data["released"], data["notes"])
    if expected.keys() != data.keys():
        raise ValueError("pole latest.json neodpovídají schématu")
    for key, value in expected.items():
        if type(data[key]) is not type(value) or data[key] != value:
            raise ValueError(f"neshoda pole {key}")


def changelog_notes(path: Path, version: str) -> dict[str, str]:
    active = False
    notes = {}
    for line in path.read_text(encoding="utf-8").split("\n"):
        if line.startswith("## "):
            active = line == f"## {version}"
        elif active and (match := re.fullmatch(r"- (cs|en): (.*)", line)):
            lang, value = match.groups()
            if lang in notes:
                raise ValueError("duplicitní poznámka v CHANGELOG")
            notes[lang] = value
    return notes


def main() -> None:
    cli = argparse.ArgumentParser(description=__doc__)
    sub = cli.add_subparsers(dest="command", required=True)
    sub.add_parser("fingerprint").add_argument("--stdin", action="store_true")
    build = sub.add_parser("build")
    verify = sub.add_parser("check")
    verify.add_argument("latest", type=Path)
    for parser in (verify, build):
        parser.add_argument("--version", required=True)
        parser.add_argument("--apk", type=Path, required=True)
        parser.add_argument("--cert", required=True)
        parser.add_argument("--min-sdk", type=int, required=True)
    build.add_argument("--released", required=True, help="YYYY-MM-DD")
    build.add_argument("--notes-cs")
    build.add_argument("--notes-en")
    build.add_argument("--changelog", type=Path, default=ROOT / "CHANGELOG.md")
    build.add_argument("--out", type=Path, required=True)
    args = cli.parse_args()
    if args.command == "fingerprint":
        print(recorded_certificate(sys.stdin.buffer.read().decode("utf-8") if args.stdin else None))
        return
    with args.apk.open("rb") as stream:
        apk_sha = hashlib.file_digest(stream, "sha256").hexdigest()
    if args.command == "check":
        check(args.latest, args.version, apk_sha, args.cert, args.min_sdk)
        return
    notes = {}
    if args.notes_cs is None or args.notes_en is None:
        notes = changelog_notes(args.changelog, args.version)
    for lang in ("cs", "en"):
        value = getattr(args, "notes_" + lang)
        if value is not None:
            notes[lang] = value
    data = manifest(args.version, apk_sha, args.cert, args.min_sdk, args.released, notes)
    args.out.write_bytes((json.dumps(data, ensure_ascii=False, indent=2) + "\n").encode())


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RecursionError) as error:
        sys.exit(f"latest.json: {error}")
