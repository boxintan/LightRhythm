"""Compare B against the input and the previous B on paired Kotlin audit reports."""
import argparse
import csv
from math import fsum, isfinite, sqrt
from pathlib import Path
from typing import NamedTuple, Optional


class Scene(NamedTuple):
    seed: int
    kind: str
    truth: str
    input_mse: float
    candidate: str
    b_mse: float
    gain: Optional[float] = None


def load(path):
    scenes = {}
    with path.open(encoding="utf-8-sig", newline="") as source:
        rows = csv.DictReader(source, delimiter="\t", strict=True)
        header = rows.fieldnames or []
        required = set(Scene._fields) - {"gain"}
        if len(set(header)) != len(header) or not required.issubset(header):
            raise ValueError(f"{path}: invalid audit header, need {sorted(required)}")
        for row in rows:
            loc = f"{path}:{rows.line_num}"
            if None in row or None in row.values():
                raise ValueError(f"{loc}: wrong column count")
            try:
                scene = Scene(int(row["seed"]), row["kind"], row["truth"],
                              float(row["input_mse"]), row["candidate"], float(row["b_mse"]),
                              float(row["gain"]) if "gain" in row else None)
            except ValueError as exc:
                raise ValueError(f"{loc}: {exc}") from exc
            if (not scene.kind or scene.truth not in ("rows", "cols", "clean")
                    or scene.candidate not in ("rows", "cols", "-")
                    or (scene.gain is not None and (not isfinite(scene.gain) or scene.gain < 0))
                    or not all(isfinite(v) and v >= 0 for v in (scene.input_mse, scene.b_mse))):
                raise ValueError(f"{loc}: invalid scene {scene}")
            if scene.seed in scenes:
                raise ValueError(f"{loc}: duplicate seed {scene.seed}")
            scenes[scene.seed] = scene
    if not scenes:
        raise ValueError(f"{path}: no scenes")
    return scenes


def paired(old, new):
    missing = old.keys() ^ new.keys()
    if missing:
        seed = min(missing)
        raise ValueError(f"missing seed {seed} in {'old' if seed in new else 'new'} report")
    pairs = []
    for seed in sorted(old):
        a, b = old[seed], new[seed]
        for name in ("kind", "truth", "input_mse"):
            if getattr(a, name) != getattr(b, name):
                raise ValueError(f"seed {seed}: mismatched {name}")
        pairs.append((a, b))
    return pairs


def changes(errors):
    better = same = worse = 0
    for before, after in errors:
        better += after < before
        same += after == before
        worse += after > before
    return f"{better}/{same}/{worse}"


def metrics(group, clean):
    rms = sqrt(fsum(s.b_mse for s in group) / len(group))
    if clean:
        detail = sum(s.b_mse > 0 for s in group)
    else:
        hits = sum(s.candidate == s.truth for s in group)
        misses = sum(s.candidate == "-" for s in group)
        detail = f"{hits}/{len(group)-hits-misses}/{misses}"
    return f"{rms:7.4f} {str(detail):>13}"


def report(pairs, clean, top):
    if not pairs:
        return
    print("\nClean (nonzero B)" if clean else "\nBanded (axis correct/wrong/missing)")
    # A missing candidate has a fallback gain of 1. A selected axis can
    # conversely end up with zero gain after the slide colour check.
    if not clean and all(s.gain is not None for pair in pairs for s in pair):
        def active(group):
            return sum(s.candidate == s.truth and s.gain > 0 for s in group)

        before, after = zip(*pairs)
        print(f"Correct axis with positive gain (old/new) {active(before)}/{active(after)} of {len(pairs)}")
    print("kind           n   old RMS         old N   new RMS         new N"
          "   old vs input   new vs input     new vs old")
    for kind in ["ALL", *sorted({a.kind for a, _ in pairs})]:
        group = pairs if kind == "ALL" else [(a, b) for a, b in pairs if a.kind == kind]
        old, new = zip(*group)
        print(f"{kind:<10}{len(group):6}   {metrics(old, clean)}   {metrics(new, clean)}"
              f"{changes((s.input_mse, s.b_mse) for s in old):>15}"
              f"{changes((s.input_mse, s.b_mse) for s in new):>15}"
              f"{changes((a.b_mse, b.b_mse) for a, b in group):>15}")
    # Audit 'result' compares B with its own A. A can change between commits.
    regressions = [(a, b) for a, b in pairs if a.b_mse <= a.input_mse < b.b_mse]
    print("Newly worse than input (old B <= input < new B):", len(regressions))
    regressions.sort(key=lambda ab: sqrt(ab[1].b_mse) - sqrt(ab[0].b_mse), reverse=True)
    for a, b in regressions[:top]:
        print(f"  {a.seed} {a.kind} {a.truth}  RMS input/old/new"
              f" {sqrt(a.input_mse):.4f}/{sqrt(a.b_mse):.4f}/{sqrt(b.b_mse):.4f}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("old", type=Path)
    parser.add_argument("new", type=Path)
    parser.add_argument("--top", type=int, default=5, help="New regressions by RMS increase per group")
    args = parser.parse_args()
    if args.top < 0:
        parser.error("--top must be non-negative")
    try:
        pairs = paired(load(args.old), load(args.new))
    except (OSError, csv.Error, ValueError) as exc:
        parser.error(str(exc))
    print("Paired scenes:", len(pairs), "| RMS = sqrt(mean(B MSE)) | comparisons: better/same/worse")
    for clean in (False, True):
        report([(a, b) for a, b in pairs if (a.truth == "clean") == clean], clean, args.top)


if __name__ == "__main__":
    main()
