"""Run UpdateInfoTest and the release corpus against production Kotlin sources, using offline JARs."""
import os
from pathlib import Path
import subprocess
import tempfile
import tomllib

ROOT = Path(__file__).resolve().parents[1]
CACHE = Path(os.environ.get("GRADLE_USER_HOME", Path.home()/".gradle")) / "caches/modules-2/files-2.1"


def jar(module: str, version: str) -> str:
    matches = list(CACHE.glob(f"*/{module}/{version}/*/{module}-{version}.jar"))
    if len(matches) != 1:
        raise SystemExit(f"Expected one cached {module}-{version}.jar")
    return str(matches[0])


def main() -> None:
    with (ROOT / "gradle/libs.versions.toml").open("rb") as catalog:
        versions = tomllib.load(catalog)["versions"]
    kotlin = versions["kotlin"]
    java = str(Path(os.environ["JAVA_HOME"])/"bin/java")
    compiler = [jar(name, kotlin) for name in ("kotlin-compiler-embeddable", "kotlin-build-tools-api",
                                               "kotlin-script-runtime", "kotlin-daemon-embeddable")]
    libs = [jar(name, kotlin) for name in ("kotlin-stdlib", "kotlin-test", "kotlin-test-testng")]
    libs.extend(jar(name, versions[key]) for name, key in (
        ("annotations", "annotations"), ("kotlinx-coroutines-core-jvm", "coroutines"),
        ("kotlinx-serialization-json-jvm", "serialization"), ("kotlinx-serialization-core-jvm", "serialization"),
        ("testng", "testng"), ("jcommander", "jcommander"), ("slf4j-api", "slf4j")))
    src = ROOT/"shared/src/commonMain/kotlin/cz/cartkit/shared/update"
    files = [src/(name+".kt") for name in ("UpdateUrls", "ManifestJson", "UpdateInfo")]
    files += [ROOT/"tools/test_release_consumers.kt",
              ROOT/"shared/src/jvmTest/kotlin/cz/cartkit/shared/update/UpdateInfoTest.kt"]
    with tempfile.TemporaryDirectory() as work:
        classes = Path(work)/"classes"
        subprocess.run([java, "-cp", os.pathsep.join(compiler+libs), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-classpath", os.pathsep.join(libs), "-d", classes, *files], check=True)
        run = [java, "-cp", os.pathsep.join([str(classes), *libs])]
        subprocess.run([*run, "org.testng.TestNG", "-d", str(Path(work)/"results"), "-testclass",
                        "cz.cartkit.shared.update.UpdateInfoTest"], check=True, cwd=work)
        subprocess.run([*run, "Test_release_consumersKt", ROOT/"tools/testdata"], check=True, cwd=work)


if __name__ == "__main__":
    main()
