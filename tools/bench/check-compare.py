"""Two batch checks side by side (tools/bench/check.ps1): for each place, the stills compared pixel by pixel, the timed
runs' medians, and the key lines of the whole-frame report before and after.

    python tools/bench/check-compare.py batch1-before batch1-after

A neutral batch passes when every still's mean difference is within 2 of 255 and nothing is slower beyond the runs'
own spread. Run with -I so nothing is imported from the results folder.
"""
import re
import sys
from pathlib import Path

import numpy as np
from PIL import Image

RESULTS = Path(__file__).resolve().parents[2] / "run" / "check-results"
KEYS = [
    r"^frame [\d.]+ ms median",
    r"^whole frame",
    r"by kind",
    r"Vulkan",
    r"frame rays",
    r"sun maps",
    r"lamp",
    r"terrain stages",
]


def bench(label):
    runs = {}
    for line in (RESULTS / label / "bench.txt").read_text(encoding="utf-8").splitlines():
        fields = dict(part.split("=", 1) for part in line.split() if "=" in part)
        place = re.sub(r"-r\d+$", "", fields.get("bench", "?"))
        runs.setdefault(place, []).append(fields)
    return runs


def median(values):
    values = sorted(values)
    return values[(len(values) - 1) // 2] if values else float("nan")


def report(label):
    by_place = {}
    for line in (RESULTS / label / "report.txt").read_text(encoding="utf-8").splitlines():
        match = re.match(r"At the (\S+) picture: (.*)$", line)
        if match:
            place, text = match.groups()
            by_place.setdefault(place, []).append(text)
            last = place
        elif by_place:
            by_place[last].append(line.strip())
    return by_place


def still(label, place):
    path = RESULTS / label / f"{place}.png"
    return np.asarray(Image.open(path).convert("RGB"), dtype=np.int16) if path.exists() else None


def main(before, after):
    print(f"before: {before} ({(RESULTS / before / 'commit.txt').read_text().strip()}), after: {after} ({(RESULTS / after / 'commit.txt').read_text().strip()})")
    bench_b, bench_a = bench(before), bench(after)
    report_b, report_a = report(before), report(after)
    failed = False
    for place in report_b:
        print(f"\n== {place}")
        b, a = still(before, place), still(after, place)
        if b is None or a is None or b.shape != a.shape:
            print("  still: missing or a different size")
            failed = True
        else:
            diff = np.abs(b - a)
            mean, over = diff.mean(), (diff.max(axis=2) > 16).mean() * 100
            ok = mean <= 2.0
            failed |= not ok
            print(f"  still: mean difference {mean:.2f} of 255, max {diff.max()}, {over:.2f}% of pixels off by more than 16  {'ok' if ok else 'DIFFERS'}")
            if not ok or over > 0.5:
                heat = (np.clip(diff.max(axis=2) * 4, 0, 255)).astype(np.uint8)
                Image.fromarray(heat).save(RESULTS / after / f"{place}-diff.png")
                print(f"  (difference picture: {RESULTS / after / (place + '-diff.png')})")
        for metric in ("avgFps", "low1Fps", "p99Ms", "worstMs", "cpuMs", "gpuMs"):
            vb = [float(r[metric]) for r in bench_b.get(place, []) if metric in r and r[metric] not in ("", "NaN")]
            va = [float(r[metric]) for r in bench_a.get(place, []) if metric in r and r[metric] not in ("", "NaN")]
            if vb and va:
                mb, ma = median(vb), median(va)
                spread = (max(vb) - min(vb)) / mb * 100 if mb else 0
                change = (ma - mb) / mb * 100 if mb else 0
                print(f"  {metric:8} {mb:9.2f} -> {ma:9.2f}  {change:+6.1f}%  (spread before {spread:.1f}%)")
        for key in KEYS:
            lb = [l for l in report_b.get(place, []) if re.search(key, l)]
            la = [l for l in report_a.get(place, []) if re.search(key, l)]
            for x, y in zip(lb, la):
                if x != y:
                    print(f"  - {x[:240]}\n  + {y[:240]}")
    print("\nstills: " + ("SOME DIFFER" if failed else "all within 2 of 255"))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
