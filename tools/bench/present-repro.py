"""Reads present-repro.ps1's captures: for each mode and repeat, whether the real screen showed the view the game drew
(looking straight up) or was still showing the first view (frozen). Prints one line each.

    python tools/bench/present-repro.py
"""
import glob
import os

from PIL import Image, ImageChops, ImageStat

OUT = os.path.join(os.path.dirname(__file__), "..", "..", "run", "check-results", "present-repro")


def small(path):
    return Image.open(path).convert("RGB").resize((240, 135))


def difference(a, b):
    return sum(ImageStat.Stat(ImageChops.difference(a, b)).mean) / 3.0


first = small(os.path.join(OUT, "first-view-screen.png"))
for screen_path in sorted(glob.glob(os.path.join(OUT, "*-screen.png"))):
    name = os.path.basename(screen_path)[: -len("-screen.png")]
    if name == "first-view":
        continue
    shot_path = os.path.join(OUT, name + ".png")
    screen = small(screen_path)
    to_first = difference(screen, first)
    to_shot = difference(screen, small(shot_path)) if os.path.exists(shot_path) else float("nan")
    verdict = "FROZEN" if to_first < to_shot else "shown"
    print(f"{name:18s} {verdict:7s} screen to the game's picture {to_shot:6.1f}, to the first view {to_first:6.1f}")
