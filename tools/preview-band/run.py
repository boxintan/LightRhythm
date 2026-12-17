"""Build the JVM lab using the repository's cached Gradle distribution, then train or replay."""
import argparse
from collections import Counter
import csv
from math import sqrt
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


def audit_policy(java, start, end, baseline=False):
    """Score the app's Kotlin policy without retraining or loading Python weights."""
    mode = "baseline" if baseline else "audit"
    report = OUT / f"{mode}-{start}-{end}.tsv"
    with report.open("wb") as output:
        subprocess.run([*java, "com.example.lightrhythm.restoration.MakeExamplesKt",
                        f"--{mode}", str(start), str(end)], stdout=output, check=True)
    with report.open(encoding="utf-8") as source:
        rows = list(csv.DictReader(source, delimiter="\t"))
    print("Per-scene report:", report)
    for label in ("banded", "clean"):
        group = [row for row in rows if (row["truth"] == "clean") == (label == "clean")]
        if not group:
            continue
        rms = [round(sqrt(sum(float(row[key]) for row in group) / len(group)), 4)
               for key in ("input_mse", "a_mse", "b_mse")]
        print(label, len(group), "RMS input/A/B", rms, dict(Counter(row["result"] for row in group)))
        if label == "banded":
            # The existing result column compares gains, so it can hide wrong-axis candidates.
            correct = sum(r["candidate"] == r["truth"] for r in group)
            missing = sum(r["candidate"] == "-" for r in group)
            print("correct axis / wrong axis / missing:", correct, len(group) - correct - missing, missing)
    return rows


def compare_candidates(before, after):
    """Compare the two B outputs: the unit-gain A maps can also change with the axis."""
    counts = Counter()
    for old, new in zip(before, after, strict=True):
        if any(old[key] != new[key] for key in ("seed", "kind", "truth", "input_mse")):
            raise ValueError("Mismatched audit scenes")
        previous, current = float(old["b_mse"]), float(new["b_mse"])
        if old["truth"] == "clean":
            counts["clean changed"] += current != previous
            continue
        if old["candidate"] == "-":
            counts["original misses"] += 1
            if new["candidate"] == new["truth"]:
                counts["recovered on correct axis"] += 1
                counts["recovered with lower error than input"] += current < float(new["input_mse"])
        else:
            counts["new misses"] += new["candidate"] == "-"
        counts["lower B error"] += current < previous
        counts["higher B error"] += current > previous
    print("Paired comparison:", dict(counts))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="action", required=True)
    train = commands.add_parser("train", help="Recreate synthetic data and weights in build/preview-band")
    train.add_argument("--test", action="store_true", help="Also evaluate the held-out synthetic scenes")
    commands.add_parser("train-guard", help="Train the slide-colour guard against the frozen candidate model")
    audit = commands.add_parser("audit", help="Replay synthetic seeds with the committed Kotlin policy")
    audit.add_argument("--start", type=int, default=8500, help="First seed (inclusive)")
    audit.add_argument("--end", type=int, default=10000, help="Last seed (exclusive)")
    audit.add_argument("--compare", action="store_true", help="Also replay the row-first baseline on the same scenes")
    for name in ("replay", "vivid"):
        replay = commands.add_parser(name, help="Evaluate committed Kotlin weights on local frames")
        replay.add_argument("images", type=Path, nargs="+")
    args = parser.parse_args()
    if args.action == "audit" and not 0 <= args.start < args.end <= 2**31 - 1:
        parser.error("audit expects 0 <= start < end <= 2147483647")
    OUT.mkdir(parents=True, exist_ok=True)
    java = [JAVA, "-Xmx1200m", "-Djava.awt.headless=true", "-cp", compile_lab()]
    package = "com.example.lightrhythm.restoration."
    if args.action == "audit":
        if args.compare:
            before = audit_policy(java, args.start, args.end, baseline=True)
        after = audit_policy(java, args.start, args.end)
        if args.compare:
            compare_candidates(before, after)
        return
    if args.action in ("replay", "vivid"):
        main_class = "ReplayVividKt" if args.action == "vivid" else "ReplayPreviewKt"
        subprocess.run([*java, package + main_class, *args.images], check=True)
        return

    import numpy  # Check the training dependency before generating scenes.
    print("NumPy", numpy.__version__, flush=True)
    if args.action == "train-guard":
        from train_guard import START, END
        dataset = OUT / "guard-examples.tsv"
        weights = OUT / "SlideGuardWeights.kt"
        generation = ["--guard", str(START), str(END)]
        trainer = "train_guard.py"
    else:
        dataset = OUT / "examples.tsv"
        weights = OUT / "BandWeights.kt"
        generation = ["10000"]
        trainer = "train.py"
    with dataset.open("wb") as output:
        subprocess.run([*java, package + "MakeExamplesKt", *generation], stdout=output, check=True)
    subprocess.run([sys.executable, HERE / trainer, dataset, weights,
                    *(["--test"] if getattr(args, "test", False) else [])], check=True)
    match = weights.read_bytes() == (SRC / weights.name).read_bytes()
    print("New weights:", weights)
    print("Identical to app weights:", match, "(source tree unchanged)")


if __name__ == "__main__":
    main()
