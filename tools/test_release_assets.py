"""Offline release integration tests; all APKs, SDK commands and GitHub replies are synthetic."""
import hashlib
import importlib.util
import json
import os
import pty
from pathlib import Path
import secrets
import select
import shutil
import signal
import subprocess
import tempfile
import termios
import textwrap
import unittest
from unittest.mock import patch

TOOLS = Path(__file__).resolve().parent
spec = importlib.util.spec_from_file_location("consumers", TOOLS / "test_release_consumers.py")
assert spec and spec.loader
consumers = importlib.util.module_from_spec(spec)
spec.loader.exec_module(consumers)

CERT = "a"*64
TAG = "v1.0.0"


class ReleaseToolsTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name) / "checkout"
        subprocess.run(["git", "init", "-q", self.root], check=True)
        self.key = Path(temp.name) / "empty-test-key"
        self.key.touch()
        self.approved = hashlib.sha256(b"synthetic unsigned payload").hexdigest()
        self.tools = self.root / "tools"
        self.tools.mkdir()
        for name in ("sign_release.sh", "check_release_version.sh", "verify_release_assets.sh", "release_latest_json.py",
                     "should_notify_web.sh"):
            shutil.copy2(TOOLS / name, self.tools / name)
        self.docs = self.root / "docs/distribuce.md"
        self.docs.parent.mkdir()
        self.pin(CERT)
        self.gradle = self.root / "androidApp/build.gradle.kts"
        self.gradle.parent.mkdir()
        self.version("1.0.0")
        (self.root / "gradle.properties").write_text("cartkitWebBase=https://www.daniel.losak.cz/cartkit\n")
        self.assets = self.root / "assets"
        self.assets.mkdir()
        self.apk = self.assets / "cartkit-1.0.0.apk"
        self.apk.write_bytes(b"synthetic unsigned bytes for fake SDK")
        self.latest = self.assets / "latest.json"
        self.data = json.loads((TOOLS/"testdata/latest-valid.json").read_text())
        self.data["sha256"] = hashlib.sha256(self.apk.read_bytes()).hexdigest()
        self.write_manifest()
        self.sdk = self.root / "build-tools/36.0.0"
        self.sdk.mkdir(parents=True)
        self.env = dict(os.environ, ANDROID_HOME=str(self.root), PATH=str(self.sdk)+":"+os.environ["PATH"],
                        TMPDIR=str(self.root), LOG=str(self.root/"calls"),
                        SIGNERS=f"Signer #1 certificate DN: CN=CartKit, C=CZ\nSigner #1 certificate SHA-256 digest: {CERT}",
                        BADGING="package: name='cz.cartkit.app' versionCode='10000' versionName='1.0.0'\nsdkVersion:'29'",
                        PERMS="package: cz.cartkit.app", GH_RESULT="true", TITLE="CartKit 1.0.0")
        self.fake("apksigner", 'echo "$1" >> "$LOG"\n[[ $1 == verify ]]\nprintf "%s\\n" "$SIGNERS"')
        self.fake("aapt2", 'case "$2" in badging) echo "$BADGING";; permissions) echo "$PERMS";; *) exit 2;; esac')
        self.fake("gh", 'echo gh >> "$LOG"\ncase "${*: -1}" in .isDraft) echo "$GH_RESULT";; .name) echo "$TITLE";; *) exit 3;; esac')
        self.fake("curl", 'echo curl >> "$LOG"\necho "${HTTP:?}"\nexit "${EXIT:-0}"')

    def git(self, *args, data=None):
        return subprocess.check_output(["git", "-C", self.root, *args], input=data).decode().strip()

    def snapshot(self, *, parent=None, ref="HEAD", tag=True):
        def tree(directory, names):
            records = []
            for name in names:
                path = directory / name
                if path.is_dir():
                    oid = tree(path, sorted(child.name for child in path.iterdir()))
                    mode = "040000 tree"
                else:
                    oid = self.git("hash-object", "-w", "--stdin", data=path.read_bytes())
                    mode = "100755 blob" if os.access(path, os.X_OK) else "100644 blob"
                records.append(f"{mode} {oid}\t{name}\n")
            return self.git("mktree", data="".join(records).encode())

        oid = tree(self.root, ["docs", "gradle.properties", "androidApp", "tools"])
        ident = "Synthetic <test@example.invalid> 1700000000 +0000"
        ancestry = f"parent {parent}\n" if parent else ""
        raw = f"tree {oid}\n{ancestry}author {ident}\ncommitter {ident}\n\nfixture\n"
        commit = self.git("hash-object", "-w", "-t", "commit", "--stdin", data=raw.encode())
        self.git("update-ref", ref, commit)
        if tag:
            self.git("update-ref", "refs/tags/"+TAG, commit)
        return commit

    def fake(self, name, body):
        file = self.sdk / name
        file.write_text("#!/usr/bin/env bash\nset -eu\n"+body+"\n")
        file.chmod(0o755)

    def pin(self, value):
        self.docs.write_text(f"Otisk release certifikátu (SHA-256): {value}\n")

    def version(self, value):
        self.gradle.write_text(f'val cartkitVersion = providers.gradleProperty("cartkitVersion").getOrElse("{value}")\n')

    def sums(self):
        (self.assets/"SHA256SUMS").write_text("".join(
            f"{hashlib.sha256(path.read_bytes()).hexdigest()}  {path.name}\n" for path in (self.apk, self.latest)))

    def write_manifest(self):
        self.latest.write_text(json.dumps(self.data))
        self.sums()

    def invoke(self, name, *args):
        return subprocess.run([self.tools/name, *args], env=self.env, cwd=self.root, capture_output=True, text=True, timeout=5)

    def verify(self, tag=TAG):
        return self.invoke("verify_release_assets.sh", self.assets, tag)

    def reject(self, expected):
        result = self.verify()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(expected, result.stderr + result.stdout)

    def test_valid(self):
        result = self.verify()
        self.assertEqual(0, result.returncode, result.stderr)

    def test_signature(self):
        self.fake("apksigner", "exit 4")
        self.assertNotEqual(0, self.verify().returncode)

    def test_unsigned_name(self):
        self.apk.rename(self.assets / "cartkit-1.0.0-unsigned.apk")
        self.reject("missing")

    def test_extra_apk(self):
        (self.assets/"other.apk").touch()
        self.reject("exactly")

    def test_mapping(self):
        (self.assets/"cartkit-1.0.0-mapping.txt").touch()
        self.reject("exactly")

    def test_apk_checksum(self):
        self.apk.write_bytes(b"changed")
        self.reject("checksum mismatch")

    def test_json_checksum(self):
        self.latest.write_text("{}")
        self.reject("checksum mismatch")

    def test_oversized_manifest_before_checksum(self):
        self.latest.write_bytes(b"x"*16385)
        self.reject("16 KiB")

    def test_duplicate_checksum(self):
        p = self.assets/"SHA256SUMS"
        p.write_text(p.read_text().splitlines(True)[0]*2)
        self.reject("inventory")

    def test_document_pin(self):
        self.pin("b"*64)
        self.reject("fingerprint mismatch")

    def test_verify_test_fingerprint_requires_opt_in(self):
        self.pin("b"*64)
        self.env.pop("CARTKIT_ALLOW_DRYRUN", None)
        result = self.invoke("verify_release_assets.sh", self.assets, TAG, "--test-fingerprint", CERT)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("expected asset directory and tag", result.stderr)

    def test_verify_test_fingerprint_must_differ_from_document_pin(self):
        self.env["CARTKIT_ALLOW_DRYRUN"] = "1"
        result = self.invoke("verify_release_assets.sh", self.assets, TAG, "--test-fingerprint", CERT)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("expected a distinct test fingerprint", result.stderr)

    def test_two_signers(self):
        self.env["SIGNERS"] += "\n" + self.env["SIGNERS"].replace("#1", "#2")
        self.reject("signer count")

    def test_signer_dn(self):
        self.env["SIGNERS"] = self.env["SIGNERS"].replace("C=CZ", "C=DE")
        self.reject("signer DN")

    def test_signer_dn_only_checked_for_production(self):
        self.env["SIGNERS"] = self.env["SIGNERS"].replace("CN=CartKit, C=CZ", "CN=CartKit Test, O=Test")
        self.reject("signer DN")
        self.pin("b"*64)
        self.env["CARTKIT_ALLOW_DRYRUN"] = "1"
        result = self.invoke("verify_release_assets.sh", self.assets, TAG, "--test-fingerprint", CERT)
        self.assertEqual(0, result.returncode, result.stderr)
        # Otisk zůstává závazný i v testovacím režimu.
        result = self.invoke("verify_release_assets.sh", self.assets, TAG, "--test-fingerprint", "c"*64)
        self.assertIn("fingerprint mismatch", result.stderr + result.stdout)

    def test_apk_id(self):
        self.env["BADGING"] = self.env["BADGING"].replace("cz.cartkit.app", "cz.cartkit.app.dev")
        self.reject("package")

    def test_apk_version_code(self):
        self.env["BADGING"] = self.env["BADGING"].replace("10000", "10001")
        self.reject("APK versionCode")

    def test_apk_version_name(self):
        self.env["BADGING"] = self.env["BADGING"].replace("1.0.0", "1.0.1")
        self.reject("APK versionName")

    def test_missing_sdk(self):
        self.env["BADGING"] = self.env["BADGING"].splitlines()[0]
        self.reject("missing APK minSdk")

    def test_badging_failure(self):
        self.fake("aapt2", 'if [[ $2 == permissions ]]; then echo "$PERMS"; else exit 3; fi')
        self.assertNotEqual(0, self.verify().returncode)

    def test_dump_permissions_failure(self):
        self.fake("aapt2", "exit 1")
        self.reject("cannot read permissions")

    def test_apk_sdk_mismatch(self):
        self.env["BADGING"] = self.env["BADGING"].replace("29", "30")
        self.reject("minSdk")

    def test_tag_mismatch(self):
        self.assertIn("Tag differs", self.verify("v1.0.1").stderr)

    def test_version_bounds(self):
        for v in ("0.0.0", "20001.0.0", "1.100.0", "1.0.01", "1.0.1-dev"):
            self.version(v)
            with self.subTest(v=v):
                self.assertNotEqual(0, self.invoke("check_release_version.sh", "v"+v).returncode)
        self.version("20000.99.99")
        self.assertEqual("v20000.99.99", self.invoke("check_release_version.sh", "--print-tag").stdout.strip())

    def sign_command(self, *args, tty=True):
        cmd = [self.tools/"sign_release.sh", *args, "--keystore", self.key, "--alias", "example"]
        master, slave = pty.openpty()
        try:
            if tty:
                # Preload the mock command's input. The interactive test starts with normal echo.
                flags = termios.tcgetattr(slave)
                flags[3] &= ~termios.ECHO
                termios.tcsetattr(slave, termios.TCSANOW, flags)
                os.write(master, b"synthetic-input\n")
            return subprocess.run(cmd, env=self.env, cwd=self.root, capture_output=True, text=True,
                                  stdin=slave if tty else subprocess.DEVNULL, timeout=5)
        finally:
            os.close(slave)
            os.close(master)

    def sign(self, *args):
        return self.sign_command("1.0.0", "--approved-sha256", self.approved, *args)

    def test_empty_pin_before_sign(self):
        self.pin("")
        self.snapshot()
        self.assertIn("SHA-256", self.sign().stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_dryrun_only_special_title(self):
        self.snapshot()
        self.env["CARTKIT_ALLOW_DRYRUN"] = "1"
        self.assertIn("production draft", self.sign().stderr)

    def test_dryrun_requires_opt_in(self):
        self.snapshot()
        self.env["TITLE"] += " (zkušební běh)"
        self.assertIn("opt-in", self.sign().stderr)

    def test_published_refused(self):
        self.snapshot()
        self.env["GH_RESULT"] = "false"
        self.assertIn("not a draft", self.sign().stderr)

    def test_upload_requires_private_mapping(self):
        self.snapshot()
        self.assertIn("archive", self.sign("--upload").stderr)

    def test_fingerprint_format(self):
        self.fake("keytool", '[[ $1 == -exportcert ]]; printf "synthetic DER"')
        res = self.sign_command("--print-fingerprint")
        self.assertEqual(hashlib.sha256(b"synthetic DER").hexdigest()+"\n", res.stdout)

    def setup_draft(self):
        (self.root/"CHANGELOG.md").write_text("## 1.0.0\n- cs: Karty\n- en: Cards\n")
        remote = self.root/"remote"
        remote.mkdir()
        unsigned = remote/"cartkit-1.0.0-unsigned.apk"
        unsigned.write_bytes(b"synthetic unsigned payload")
        (remote/"cartkit-1.0.0-mapping.txt").write_text("synthetic mapping")
        (remote/"SHA256SUMS").write_text(f"{hashlib.sha256(unsigned.read_bytes()).hexdigest()}  {unsigned.name}\n")
        self.env["REMOTE"] = str(remote)
        self.fake("zipalign", 'if [[ $1 != -c ]]; then cp -- "${@: -2:1}" "${@: -1}"; fi')
        self.fake("apksigner", 'echo "$1" >> "$LOG"\ncase "$1" in sign) cp -- "${@: -1}" "${@: -2:1}";; verify) echo "$SIGNERS";; *) exit 2;; esac')
        self.fake("gh", '''[[ $1 == release ]]
case $2 in
    view) if [[ ${*: -1} == .isDraft ]]; then echo true; else echo "$TITLE"; fi ;;
    download) mkdir "${*: -1}"; cp "$REMOTE/"* "${*: -1}/" ;;
    upload) while [[ $1 != --clobber ]]; do shift; done; shift; cp "$@" "$REMOTE/" ;;
    delete-asset) rm -- "$REMOTE/$4" ;;
    edit) [[ "$*" != *"--draft"* && -f "${*: -1}" ]] ;;
    *) exit 2 ;;
esac''')
        self.env["DER"] = "synthetic release certificate"
        self.fake("keytool", '[[ $1 == -exportcert && ! -t 0 && "${*: -2}" == "-storepass:env CARTKIT_STORE_PASS" && $CARTKIT_STORE_PASS == synthetic-input ]]; printf %s "$DER"')
        self.prod = hashlib.sha256(self.env["DER"].encode()).hexdigest()
        self.pin(self.prod)
        self.snapshot()
        self.env["SIGNERS"] = self.env["SIGNERS"].replace(CERT, self.prod)
        return remote

    def test_signer_password_terminal_and_certificate(self):
        self.setup_draft()
        passphrase = secrets.token_urlsafe(24)
        wrong_passphrase = secrets.token_urlsafe(24)
        (self.sdk/"keytool").unlink()  # Use a real PKCS12 with a disposable key pair.
        self.key = self.key.with_name("synthetic.p12")
        options = ["-keystore", self.key, "-alias", "example", "-storepass:env", "TEST_STORE_PASS"]
        env = os.environ | {"TEST_STORE_PASS": passphrase}
        subprocess.run(["keytool", "-genkeypair", *options, "-storetype", "PKCS12", "-keyalg", "EC",
                        "-dname", "CN=Synthetic", "-validity", "1"], env=env, check=True, capture_output=True)
        der = subprocess.check_output(["keytool", "-exportcert", *options], env=env)
        pin = hashlib.sha256(der).hexdigest()
        self.pin(pin)
        self.snapshot()
        self.env["SIGNERS"] = self.env["SIGNERS"].replace(self.prod, pin)
        # Only the signing command may inherit the password. Both SDK password sources
        # must be explicit, including the private key password.
        self.env["TEST_STORE_PASS_SHA256"] = hashlib.sha256(passphrase.encode()).hexdigest()
        self.fake("apksigner", """if [[ $1 == sign ]]; then
    [[ ! -t 0 && "$*" == *"--ks-pass env:CARTKIT_STORE_PASS --key-pass env:CARTKIT_STORE_PASS"* ]]
    [[ $(printf %s "$CARTKIT_STORE_PASS" | sha256sum) == "$TEST_STORE_PASS_SHA256  -" ]]
    cp -- "${@: -1}" "${@: -2:1}"
else
    [[ ! -v CARTKIT_STORE_PASS && ! -v signing_password ]]
    echo "$SIGNERS"
fi""")
        for mode in ("fingerprint", "sign", "wrong password", "SIGINT", "SIGTERM"):
            with self.subTest(mode=mode):
                args = ["1.0.0", "--approved-sha256", self.approved] if mode == "sign" else ["--print-fingerprint"]
                cmd = [self.tools/"sign_release.sh", *args, "--keystore", self.key, "--alias", "example"]
                master, slave = pty.openpty()
                try:
                    original = termios.tcgetattr(slave)
                    with subprocess.Popen(cmd, stdin=slave, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                          cwd=self.root, env=self.env, start_new_session=True) as signer:
                        try:
                            self.assertTrue(select.select([master], [], [], 5)[0], "no script password prompt")
                            terminal = os.read(master, 4096)
                            self.assertIn(b"Keystore password: ", terminal)
                            self.assertFalse(termios.tcgetattr(slave)[3] & termios.ECHO)
                            if mode in ("SIGINT", "SIGTERM"):
                                signer.send_signal(getattr(signal, mode))
                            else:
                                value = wrong_passphrase if mode == "wrong password" else passphrase
                                os.write(master, value.encode() + b"\n")
                            stdout, stderr = signer.communicate(timeout=10)
                        finally:
                            if signer.poll() is None:
                                os.killpg(signer.pid, signal.SIGKILL)
                        while select.select([master], [], [], 0)[0]:
                            terminal += os.read(master, 4096)
                        self.assertEqual(original, termios.tcgetattr(slave))
                        record = terminal + stdout + stderr
                        self.assertNotIn(passphrase.encode(), record)
                        self.assertNotIn(wrong_passphrase.encode(), record)
                        self.assertEqual(1, terminal.count(b"Keystore password: "))
                        if mode in ("fingerprint", "sign"):
                            self.assertEqual(0, signer.returncode, stderr)
                            if mode == "fingerprint":
                                self.assertEqual(pin, stdout.decode().strip())
                        elif mode == "wrong password":
                            self.assertNotEqual(0, signer.returncode)
                        else:
                            self.assertEqual(128 + getattr(signal, mode), signer.returncode)
                finally:
                    os.close(slave)
                    os.close(master)

    def test_draft_pipeline_and_verified_retry(self):
        remote = self.setup_draft()
        result = self.sign("--upload", "--drop-mapping")
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual({"cartkit-1.0.0.apk", "latest.json", "SHA256SUMS"}, {p.name for p in remote.iterdir()})
        first = {p.name: p.read_bytes() for p in remote.iterdir()}
        work = result.stdout.splitlines()[0].removeprefix("Working directory: ")
        self.assertIn("matching local signing directory", self.sign("--upload", "--drop-mapping").stderr)
        again = self.sign("--upload", "--drop-mapping", "--resume-from", work)
        self.assertEqual(0, again.returncode, again.stderr)
        self.assertEqual(first, {p.name: p.read_bytes() for p in remote.iterdir()})
        self.assertEqual(1, (self.root/"calls").read_text().splitlines().count("sign"))

    def test_resume_rejects_different_approval_or_remote_bytes(self):
        remote = self.setup_draft()
        first = self.sign("--upload", "--drop-mapping")
        self.assertEqual(0, first.returncode, first.stderr)
        work = first.stdout.splitlines()[0].removeprefix("Working directory: ")
        previous = self.approved
        self.approved = "c"*64
        self.assertIn("matching local signing directory", self.sign("--resume-from", work).stderr)
        self.approved = previous
        latest = remote/"latest.json"
        latest.write_bytes(latest.read_bytes()+b"\n")
        self.assertIn("differs from the local signing result", self.sign("--resume-from", work).stderr)
        self.assertEqual(1, (self.root/"calls").read_text().splitlines().count("sign"))

    def test_draft_hash_before_sign(self):
        remote = self.setup_draft()
        (remote/"cartkit-1.0.0-unsigned.apk").write_bytes(b"corrupt")
        self.assertIn("draft checksum mismatch", self.sign().stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_replaced_apk_and_remote_hash(self):
        remote = self.setup_draft()
        apk = remote/"cartkit-1.0.0-unsigned.apk"
        apk.write_bytes(b"synthetic replacement")
        (remote/"SHA256SUMS").write_text(f"{hashlib.sha256(apk.read_bytes()).hexdigest()}  {apk.name}\n")
        self.fake("zipalign", 'echo align >> "$LOG"')
        self.assertIn("approved APK checksum mismatch", self.sign().stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_approval_is_mandatory(self):
        self.setup_draft()
        self.assertIn("--approved-sha256", self.sign_command("1.0.0").stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_dryrun_rejects_production_alias_before_sign(self):
        self.setup_draft()
        self.env.update(CARTKIT_ALLOW_DRYRUN="1", TITLE="CartKit (zkušební běh)")
        self.assertIn("alias fingerprint mismatch", self.sign("--test-fingerprint", CERT).stderr)
        self.assertIn("distinct", self.sign("--test-fingerprint", self.prod).stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_production_rejects_test_alias_before_sign(self):
        self.setup_draft()
        self.env["DER"] = "synthetic test certificate"
        self.assertIn("alias fingerprint mismatch", self.sign().stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_dryrun_uses_separate_pin(self):
        remote = self.setup_draft()
        self.env.update(CARTKIT_ALLOW_DRYRUN="1", TITLE="CartKit (zkušební běh)", DER="synthetic test")
        test_cert = hashlib.sha256(self.env["DER"].encode()).hexdigest()
        self.env["SIGNERS"] = self.env["SIGNERS"].replace(self.prod, test_cert)
        res = self.sign("--test-fingerprint", test_cert, "--upload", "--drop-mapping")
        self.assertEqual(0, res.returncode, res.stderr)
        self.assertIn(self.prod, self.docs.read_text())
        self.assertIn("fingerprint mismatch", self.invoke("verify_release_assets.sh", remote, TAG).stderr)

    def test_keystore_in_git_or_linked_worktree(self):
        self.fake("keytool", 'echo keytool >> "$LOG"')
        external = self.key
        worktree = self.root.parent/"worktree"
        worktree.mkdir()
        (worktree/".git").write_text(f"gitdir: {self.root}/.git/worktrees/example")
        for parent in (self.root, worktree):
            real = parent/"synthetic-key"
            real.touch()
            link = external.with_name(parent.name + "-link")
            link.symlink_to(real)
            for path in (real, link):
                self.key = path
                for mode in ("1.0.0", "--print-fingerprint"):
                    with self.subTest(path=path, mode=mode):
                        self.assertIn("inside a Git repository", self.sign_command(mode).stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_signing_requires_tty(self):
        self.setup_draft()
        for args in [("--print-fingerprint",), ("1.0.0", "--approved-sha256", self.approved)]:
            self.assertIn("terminal required", self.sign_command(*args, tty=False).stderr)
        self.assertFalse((self.root/"calls").exists())

    def test_empty_certificate(self):
        self.fake("keytool", ":")
        result = self.sign_command("--print-fingerprint")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual("", result.stdout)
        self.assertIn("empty certificate", result.stderr)

    def test_head_matches_existing_tag(self):
        self.fake("git", 'case "${*: -1}" in HEAD) echo aa;; *^{commit}) echo bb;; esac')
        self.fake("keytool", 'echo keytool >> "$LOG"')
        for mode in ("1.0.0", "--print-fingerprint"):
            self.assertIn("HEAD differs", self.sign_command(mode).stderr)
        self.assertFalse((self.root/"calls").exists())

    def workflow(self, name):
        return (TOOLS.parent/f".github/workflows/{name}.yml").read_text(encoding="utf-8")

    def test_workflow_read_only_verification(self):
        workflow = self.workflow("publish")
        verify = workflow.split("  verify:\n")[1].split("\n  decision:")[0]
        self.assertIn("contents: read", verify)
        self.assertNotIn("contents: write", verify)
        download = workflow.split("  download_draft:\n")[1].split("\n  verify:")[0]
        self.assertIn("github.event_name == 'workflow_dispatch'", download)
        self.assertNotIn("actions/checkout", download)
        self.assertNotIn("tools/", download)

    def test_hook_isolated_from_tag(self):
        workflow = self.workflow("publish")
        prefix, web = workflow.split("\n  web:")
        self.assertNotIn("OSOBNI_WEB_DEPLOY_HOOK", prefix)
        self.assertIn("ref: refs/heads/main", web)
        self.assertEqual(1, web.count("HOOK: ${{ secrets.OSOBNI_WEB_DEPLOY_HOOK }}"))
        self.assertIn("run: tools/should_notify_web.sh --post", web)
        self.assertEqual(2, web.count("if: needs.decision.outputs.notify == 'true'"))
        self.assertIn("secrets.OSOBNI_WEB_DEPLOY_HOOK != ''", web)

    def test_missing_hook_configuration(self):
        step = self.workflow("publish").split("      - name: Check hook configuration\n")[1]
        command = step.split("        run: '", 1)[1].split("'\n", 1)[0]
        for configured in ("false", "true"):
            res = subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", "-c", command],
                                 env=self.env | {"CONFIGURED": configured}, capture_output=True)
            self.assertEqual(configured == "true", res.returncode == 0)

    def test_hook_and_poll_shell(self):
        workflow = self.workflow("publish")
        poll = textwrap.dedent(workflow.rsplit("        run: |\n", 1)[1])
        self.fake("curl", """[[ "$*" == *"--proto =https"* && "$*" == *"--connect-timeout 5"* ]]
if [[ "$*" == *" -X POST "* ]]; then
    [[ "$*" == *"-sS"* && -n "$HOOK" ]]
    echo post >> "$LOG"
    echo '{"success":true}' > "$RUNNER_TEMP/hook.json"
    echo "${HTTP:-200}"
else
    [[ -z ${HOOK:-} ]]
    echo poll >> "$LOG"
    case $(grep -c '^poll$' "$LOG") in
        1) echo '{"schema":1,"versionName":"1.0.0"}' ;;
        2) cat assets/latest.json; echo ;;
        *) cat assets/latest.json ;;
    esac
fi""")
        self.fake("sleep", "exit 0")
        url = "https://api.cloudflare.com/client/v4/workers/builds/deploy_hooks/synthetic"
        self.env.update(HOOK=url, RUNNER_TEMP=str(self.root))
        for status in ("200", "500"):
            self.env["HTTP"] = status
            result = self.invoke("should_notify_web.sh", "--post")
            self.assertEqual(status == "200", result.returncode == 0)
            self.assertNotIn(url, result.stderr + result.stdout)
        del self.env["HOOK"]
        expected = hashlib.sha256(self.latest.read_bytes()).hexdigest()
        result = self.shell_step(poll, TAG=TAG, EXPECTED_SHA256=expected)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(["post", "post", "poll", "poll", "poll"], (self.root/"calls").read_text().splitlines())
        self.assertIn("latest_sha256: ${{ steps.signed.outputs.latest_sha256 }}", workflow)
        self.assertIn("EXPECTED_SHA256: ${{ needs.verify.outputs.latest_sha256 }}", workflow)

    def test_unsigned_artifact_allowlist(self):
        workflow = self.workflow("release")
        paths = workflow.split("name: release-draft\n", 1)[1].split("          if-no-files-found", 1)[0]
        self.assertEqual(["path: |", "dist/cartkit-${{ steps.version.outputs.version }}-unsigned.apk",
                          "dist/cartkit-${{ steps.version.outputs.version }}-mapping.txt", "dist/SHA256SUMS"],
                         [line.strip() for line in paths.splitlines() if line.strip()])
        self.assertIn('echo "version=${TAG#v}" >> "$GITHUB_OUTPUT"', workflow)

    def test_consumers_use_versions_from_catalog(self):
        keys = ("kotlin", "coroutines", "serialization", "testng", "annotations", "jcommander", "slf4j")
        catalog = self.root / "gradle/libs.versions.toml"
        catalog.parent.mkdir()
        catalog.write_text("[versions]\n" + "".join(f'{key} = "fixture-{key}"\n' for key in keys))
        with patch.object(consumers, "ROOT", self.root), patch.dict(os.environ, JAVA_HOME="/synthetic"), \
                patch.object(consumers, "jar", return_value="/synthetic.jar") as lookup, patch.object(subprocess, "run"):
            consumers.main()
        versions = {call.args[1] for call in lookup.call_args_list}
        self.assertEqual({f"fixture-{key}" for key in keys}, versions)

    def test_release_checks_packaged_manifest_and_imports(self):
        workflow = self.workflow("release")
        self.assertIn('manifest print "$apk" > "$RUNNER_TEMP/release.xml"', workflow)
        self.assertIn('tools/ci/check_manifest.py "$RUNNER_TEMP/release.xml"', workflow)
        self.assertIn("if grep -rE '^import (java|javax|android)\\.' shared/src/commonMain", workflow)

    def draft_files(self, dist):
        sums = []
        for suffix in ("unsigned.apk", "mapping.txt"):
            name = "cartkit-1.0.0-" + suffix
            (dist/name).write_bytes(b"synthetic")
            sums.append(f"{hashlib.sha256(b'synthetic').hexdigest()}  {name}\n")
        (dist/"SHA256SUMS").write_text("".join(sums))

    def test_existing_draft_stops_create(self):
        step = textwrap.dedent(self.workflow("release").split("      - name: Create unsigned draft")[1]
                               .split("        run: |\n")[1])
        dist = self.root/"dist"
        dist.mkdir()
        self.draft_files(dist)
        self.fake("gh", 'echo "$2" >> "$LOG"; if [[ $2 == view ]]; then echo "$MSG" >&2; exit "$RC"; fi')
        for rc, msg, expected in [(0, "", ["view"]), (1, "network error", ["view"]),
                                  (1, "release not found", ["view", "create"])]:
            log = self.root/"calls"
            log.write_text("")
            env = self.env | dict(TAG=TAG, RUNNER_TEMP=str(self.root), EVENT="push", MSG=msg, RC=str(rc))
            res = subprocess.run(["bash", "-eo", "pipefail", "-c", step], env=env, cwd=self.root, capture_output=True)
            self.assertEqual(expected, log.read_text().splitlines())
            self.assertEqual("create" in expected, res.returncode == 0)

    def test_pin_must_match_document_blob(self):
        self.setup_draft()
        for dry in (False, True):
            with self.subTest(dry=dry):
                args = []
                if dry:
                    self.git("update-ref", "-d", "refs/tags/"+TAG)
                    self.env.update(CARTKIT_ALLOW_DRYRUN="1", TITLE="CartKit (zkušební běh)")
                    args = ["--test-fingerprint", self.prod]
                self.pin(CERT)
                result = self.sign(*args)
                self.assertNotEqual(0, result.returncode)
                self.assertIn("working distribution document differs", result.stderr)
                self.assertFalse((self.root/"calls").exists())

    def test_production_requires_tag_dry_run_uses_head(self):
        self.setup_draft()
        self.git("update-ref", "-d", "refs/tags/"+TAG)
        self.assertIn("requires the local release tag", self.sign().stderr)
        self.env.update(CARTKIT_ALLOW_DRYRUN="1", TITLE="CartKit (zkušební běh)", DER="test alias")
        test_cert = hashlib.sha256(self.env["DER"].encode()).hexdigest()
        self.env["SIGNERS"] = self.env["SIGNERS"].replace(self.prod, test_cert)
        res = self.sign("--test-fingerprint", test_cert)
        self.assertEqual(0, res.returncode, res.stderr)

    def workflow_step(self, workflow, name):
        step = self.workflow(workflow).split("      - name: "+name+"\n", 1)[1]
        step = step.split("\n      - ", 1)[0].split("\n\n  ", 1)[0]
        body = step.split("        run: ", 1)[1]
        return textwrap.dedent(body.split("\n", 1)[1]) if body.splitlines()[0].endswith("|") else body.strip()

    def shell_step(self, command, *, cwd=None, **extra):
        return subprocess.run(["bash", "-eo", "pipefail", "-c", command], cwd=cwd or self.root,
                              env=self.env | extra, capture_output=True, text=True, timeout=5)

    def test_publish_only_trusted_main_can_approve(self):
        self.git("symbolic-ref", "HEAD", "refs/heads/main")
        sdkmanager = self.root/"cmdline-tools/latest/bin/sdkmanager"
        sdkmanager.parent.mkdir(parents=True)
        sdkmanager.write_text("#!/bin/sh\nexit 0\n")
        sdkmanager.chmod(0o755)
        base = self.snapshot()
        self.version("1.0.1")
        self.snapshot(parent=base, tag=False)
        self.version("1.0.0")
        # First confirm the workflow accepts an older reachable tag while main advanced.
        clone = self.root.parent/"runner"
        subprocess.run(["git", "clone", "-q", "--local", self.root, clone], check=True)
        args = dict(TAG=TAG, EVENT="release", GITHUB_OUTPUT=str(self.root/"outputs"))
        gate = self.workflow_step("publish", "Check release checkout")
        good = self.shell_step(gate, cwd=clone, GITHUB_SHA=base, **args)
        self.assertEqual(0, good.returncode, good.stderr)
        verify = self.workflow_step("publish", "Verify signed release")
        shutil.copytree(self.assets, clone/"assets")
        good = self.shell_step(verify, cwd=clone, COMMIT=base, GITHUB_SHA=base, **args)
        self.assertEqual(0, good.returncode, good.stderr)
        digest = hashlib.sha256(self.latest.read_bytes()).hexdigest()
        self.assertIn("latest_sha256="+digest, (self.root/"outputs").read_text().splitlines())

        for file in ("pin", "verifier"):
            with self.subTest(file=file):
                if file == "pin":
                    self.pin("b"*64)
                else:
                    self.pin(CERT)
                    (self.tools/"verify_release_assets.sh").write_text("#!/bin/sh\nexit 0\n")
                other = self.snapshot(ref="refs/heads/side", parent=base)
                subprocess.run(["git", "-C", clone, "fetch", "-q", "origin",
                                "+refs/tags/"+TAG+":refs/tags/"+TAG], check=True)
                result = self.shell_step(gate, cwd=clone, GITHUB_SHA=other, **args)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual(self.git("rev-parse", "main"), subprocess.check_output(
                    ["git", "-C", clone, "rev-parse", "HEAD"], text=True).strip())
        workflow = self.workflow("publish")
        self.assertEqual(3, workflow.count("ref: refs/heads/main"))
        self.assertIn("needs.verify.result == 'success'", workflow)
        self.assertIn("needs.decision.result == 'success'", workflow)

    def test_draft_event_ref_and_exact_assets(self):
        workflow = self.workflow("release")
        draft = workflow.split("\n  draft:\n")[1]
        command = self.workflow_step("release", "Create unsigned draft")
        with self.subTest(source="event"):
            self.assertNotIn("needs.build.outputs.tag", draft)
            self.assertIn("TAG: ${{ github.ref_name }}", draft)
            self.assertEqual(2, workflow.count("github.ref == 'refs/heads/main'"))
        with self.subTest(paths="explicit"):
            self.assertNotIn("dist/*", command)
        dist = self.root/"dist"
        dist.mkdir()
        self.draft_files(dist)
        self.fake("gh", 'echo "$*" >> "$LOG"; if [[ $2 == view ]]; then echo "release not found" >&2; exit 1; fi')
        args = dict(TAG=TAG, RUNNER_TEMP=str(self.root), EVENT="push")
        result = self.shell_step(command, **args)
        self.assertEqual(0, result.returncode, result.stderr)
        log = self.root/"calls"
        with self.subTest(paths="create"):
            created = log.read_text().splitlines()[-1].split()
            self.assertCountEqual([arg for arg in created if arg.startswith("dist/")],
                                  ["dist/cartkit-1.0.0-unsigned.apk", "dist/cartkit-1.0.0-mapping.txt", "dist/SHA256SUMS"])
        for kind in ("extra", "dir", "symlink", "checksum-path"):
            with self.subTest(kind=kind):
                log.write_text("")
                with tempfile.TemporaryDirectory() as work:
                    cp = Path(work)/"dist"
                    shutil.copytree(dist, cp)
                    mapping = cp/"cartkit-1.0.0-mapping.txt"
                    if kind == "extra":
                        (cp/".extra").touch()
                    elif kind == "dir":
                        mapping.unlink()
                        mapping.mkdir()
                    elif kind == "symlink":
                        mapping.unlink()
                        mapping.symlink_to(dist/mapping.name)
                    else:
                        (cp/"SHA256SUMS").write_bytes((cp/"SHA256SUMS").read_bytes().replace(
                            mapping.name.encode(), str(dist/mapping.name).encode()))
                    self.assertNotEqual(0, self.shell_step(command, cwd=work, **args).returncode)
                self.assertEqual("", log.read_text())

    def test_publish_checks_metadata_before_download(self):
        command = self.workflow_step("publish", "Download draft")
        expected = ["cartkit-1.0.0.apk", "latest.json", "SHA256SUMS"]
        self.fake("gh", '''echo "$2" >> "$LOG"
case $2 in
    view) printf %s "$METADATA" ;;
    download)
        [[ "$*" == "release download $TAG --dir assets --pattern cartkit-1.0.0.apk --pattern latest.json --pattern SHA256SUMS" ]]
        for f in cartkit-1.0.0.apk latest.json SHA256SUMS; do echo synthetic > "assets/$f"; done ;;
    *) exit 2 ;;
esac''')
        for names in [expected+[".extra"], expected[:2], [*expected[:2], "latest.json"], expected]:
            with self.subTest(names=names):
                log = self.root/"calls"
                log.write_text("")
                result = self.shell_step(command, TAG=TAG, GITHUB_OUTPUT=str(self.root/"outputs"),
                                         METADATA=json.dumps({"assets": [{"name": n} for n in names]}))
                self.assertEqual(["view", "download"] if names == expected else ["view"], log.read_text().splitlines())
                self.assertEqual(names == expected, result.returncode == 0, result.stderr)
        workflow = self.workflow("publish")
        self.assertIn("run: *download_assets", workflow)
        paths = workflow.split("name: draft-assets\n", 1)[1].split("          if-no-files-found", 1)[0]
        self.assertEqual(["path: |", "assets/${{ steps.download.outputs.apk }}", "assets/latest.json",
                          "assets/SHA256SUMS"], [line.strip() for line in paths.splitlines() if line.strip()])

    def test_notify_policy(self):
        for code, rc, decision in (("200", 0, "true"), ("404", 0, "false"), ("301", 0, ""), ("500", 0, ""), ("000", 7, "")):
            self.env.update(HTTP=code, EXIT=str(rc))
            with self.subTest(code=code):
                result = self.invoke("should_notify_web.sh")
                self.assertEqual(decision, result.stdout.strip())
                self.assertEqual(bool(decision), result.returncode == 0)
                if code == "404":
                    self.assertIn("skipping", result.stderr)
        self.assertNotIn("gh", (self.root/"calls").read_text())


def manifest_mismatch(field, value):
    def test(self):
        self.data[field] = value
        self.write_manifest()
        self.reject(field)
    return test


for field, value in {"sha256": "c"*64, "certSha256": "b"*64, "versionCode": 10001, "versionName": "1.0.1",
                     "apkUrl": "https://github.com/other.apk", "pageUrl": "https://www.daniel.losak.cz/cartkit/"}.items():
    setattr(ReleaseToolsTest, "test_manifest_"+field, manifest_mismatch(field, value))


def forbidden_permission(permission):
    def test(self):
        self.env["PERMS"] += f"\nuses-permission: name='android.permission.{permission}'"
        self.reject("forbidden Android permission")
    return test


for permission in ("REQUEST_INSTALL_PACKAGES", "ACCESS_BACKGROUND_LOCATION", "SCHEDULE_EXACT_ALARM", "USE_EXACT_ALARM"):
    setattr(ReleaseToolsTest, "test_forbidden_"+permission, forbidden_permission(permission))


if __name__ == "__main__":
    unittest.main()
