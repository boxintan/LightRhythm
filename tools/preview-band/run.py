"""Build the JVM lab using the repository's cached Gradle distribution, then train or replay."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import sys

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUT = ROOT / "build" / "preview-band"
SRC = ROOT / "app/src/main/java/com/example/lightrhythm/restoration"
JAVA = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if "JAVA_HOME" in os.environ else "java"


def compile_lab():
    wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
    version = re.search(r"gradle-([0-9.]+)-bin.zip", wrapper)[1]
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    candidates = cache.glob(f"wrapper/dists/gradle-{version}-bin/*/gradle-{version}/lib")
    lib = next((p for p in candidates if any(p.glob("kotlin-compiler-embeddable-*.jar"))), None)
    if not lib:
        raise SystemExit("Run the project's gradlew --version once to cache the Gradle distribution.")
    stdlib = next(lib.glob("kotlin-stdlib-[0-9]*.jar"))
    jar = OUT / "lab.jar"
    sources = sorted(p for p in SRC.glob("*.kt") if p.name != "BitmapRestoration.kt")
    sources += [SRC.parent / "camera" / f"{name}.kt"
                for name in ("CurtainGeometry", "CurtainLocator", "VividBandTracker")]
    subprocess.run([JAVA, "-cp", str(lib / "*"), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                    "-no-stdlib", "-no-reflect", "-classpath", str(stdlib), "-d", str(jar),
                    *sources, *sorted(HERE.glob("*.kt"))], check=True)
    return os.pathsep.join((str(jar), str(stdlib)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    train = commands.add_parser("train", help="Recreate synthetic data and weights in build/preview-band")
    train.add_argument("--test", action="store_true", help="Also evaluate the held-out synthetic scenes")
    for name in ("replay", "vivid"):
        replay = commands.add_parser(name, help="Evaluate committed Kotlin weights on local frames")
        replay.add_argument("images", type=Path, nargs="+")
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    java = [JAVA, "-Xmx1200m", "-Djava.awt.headless=true", "-cp", compile_lab()]
    package = "com.example.lightrhythm.restoration."
    if args.action in ("replay", "vivid"):
        main_class = "ReplayVividKt" if args.action == "vivid" else "ReplayPreviewKt"
        subprocess.run([*java, package + main_class, *args.images], check=True)
        return

    import numpy  # Check the training dependency before generating scenes.
    print("NumPy", numpy.__version__, flush=True)
    dataset = OUT / "examples.tsv"
    weights = OUT / "BandWeights.kt"
    with dataset.open("wb") as output:
        subprocess.run([*java, package + "MakeExamplesKt", "10000"], stdout=output, check=True)
    subprocess.run([sys.executable, HERE / "train.py", dataset, weights,
                    *(["--test"] if args.test else [])], check=True)
    match = weights.read_bytes() == (SRC / weights.name).read_bytes()
    print("New weights:", weights)
    print("Identical to app weights:", match, "(source tree unchanged)")


if __name__ == "__main__":
    main()
