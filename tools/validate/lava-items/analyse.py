"""The lava-fall and item-light validation's measurements, from the stills and logs game.sh leaves in results/<label>.

    python analyse.py motion <label>            how far the fall's pattern moved between the held clock's stills, and which way
    python analyse.py same <label> <other>      how far each still of one run is from the same still of another (of 255)
    python analyse.py items <label>             the light the dropped items give their rooms, and the thrown torch's light moving
    python analyse.py figures <label>...        the bench and report lines of each run, side by side

Reads with -I safe inputs only (PNG stills and the game's own log lines).
"""
import os
import re
import sys

import numpy as np
from PIL import Image

RESULTS = os.path.join(os.environ.get("GAME", "E:/Repos/aetheris-run-lava"), "results")


def still(label, name):
    path = os.path.join(RESULTS, label, "lava-" + name + ".png")
    return np.asarray(Image.open(path).convert("RGB"), dtype=np.float64) if os.path.exists(path) else None


def luminance(image):
    return image @ np.array([0.299, 0.587, 0.114])


def lava_mask(image):
    """Pixels of glowing lava: bright and orange (red well over blue)."""
    r, g, b = image[..., 0], image[..., 1], image[..., 2]
    return (r > 90) & (r > b * 1.6) & (r >= g)


def vertical_shift(a, b, mask, most=48):
    """For strips of columns over the lava, the shift down the screen (pixels, + down) that best lays a's pattern on b's."""
    la, lb = luminance(a), luminance(b)
    rows = np.where(mask.any(axis=1))[0]
    cols = np.where(mask.any(axis=0))[0]
    if len(rows) < 3 * most or len(cols) < 40:
        return []
    top, bottom = rows.min() + most, rows.max() - most
    shifts = []
    for left in range(cols.min(), cols.max() - 32, 32):
        strip = slice(left, left + 32)
        if mask[top:bottom, strip].mean() < 0.8:
            continue
        reference = la[top:bottom, strip]
        best, best_error = 0, None
        for dy in range(-most, most + 1):
            moved = lb[top + dy:bottom + dy, strip]
            error = np.mean((moved - reference) ** 2)
            if best_error is None or error < best_error:
                best, best_error = dy, error
        # how much better the best shift is than none: a pattern that only changes in place has no clear best
        still_error = np.mean((lb[top:bottom, strip] - reference) ** 2)
        shifts.append((left, best, best_error, still_error))
    return shifts


def motion(label):
    first = still(label, "motion-6000")
    mask = lava_mask(first)
    print(f"{label}: lava covers {mask.mean() * 100:.1f}% of the near still")
    for later in (6005, 6010, 6020):
        image = still(label, f"motion-{later}")
        found = vertical_shift(first, image, mask)
        if not found:
            print(f"  {later - 6000} ticks: too little lava in view to measure")
            continue
        best = np.array([s[1] for s in found])
        gain = np.array([1 - s[2] / max(s[3], 1e-9) for s in found])
        print(f"  {(later - 6000) / 20:.2f} s: shift down the screen, pixels, median {np.median(best):+.0f} (strips {len(best)}, "
            f"down {np.mean(best > 0) * 100:.0f}%, up {np.mean(best < 0) * 100:.0f}%, spread {best.min():+d} to {best.max():+d}); "
            f"the best shift explains {np.median(gain) * 100:.0f}% of the change")


def same(label, other):
    names = sorted(f[5:-4] for f in os.listdir(os.path.join(RESULTS, label)) if f.startswith("lava-") and f.endswith(".png"))
    for name in names:
        a, b = still(label, name), still(other, name)
        if a is None or b is None or a.shape != b.shape:
            print(f"  {name}: not in both")
            continue
        d = np.abs(a - b).max(axis=2)
        print(f"  {name}: most {d.max():.0f}, mean {d.mean():.3f}, pixels over 2: {np.mean(d > 2) * 100:.3f}%")


def items(label):
    empty = still(label, "room0")
    if empty is None:
        print("no room stills")
        return
    base = luminance(empty)
    for i, what in [(1, "torch"), (2, "sea lantern"), (3, "soul torch"), (4, "10 items"), (5, "50 items"), (6, "200 items")]:
        image = still(label, f"room{i}")
        if image is None:
            continue
        lit = luminance(image) - base
        region = lit > 4
        rgb = (image - empty)[region]
        colour = rgb.mean(axis=0) if region.any() else np.zeros(3)
        print(f"  room {i} ({what}): {region.mean() * 100:.1f}% of the picture brighter than the empty room; mean rise "
            f"{lit[region].mean() if region.any() else 0:.1f}; its added colour r {colour[0]:.1f} g {colour[1]:.1f} b {colour[2]:.1f} "
            f"(blue over red {colour[2] / max(colour[0], 1e-6):.2f})")
    a, b, c = still(label, "thrown-a"), still(label, "thrown-b"), still(label, "thrown-c")
    if a is not None and b is not None:
        def centre(image):
            light = luminance(image)
            weight = np.clip(light - np.percentile(light, 90), 0, None)
            ys, xs = np.indices(light.shape)
            return (xs * weight).sum() / weight.sum(), (ys * weight).sum() / weight.sum()
        for name, image in (("a", a), ("b", b), ("c", c)):
            if image is not None:
                x, y = centre(image)
                print(f"  thrown torch, still {name}: the brightest tenth's centre at x {x:.0f}, y {y:.0f}")


def figures(*labels):
    rows = {}
    for label in labels:
        path = os.path.join(RESULTS, label, "log.txt")
        if not os.path.exists(path):
            continue
        for line in open(path, encoding="utf-8", errors="replace"):
            m = re.search(r"bench=(\S+) frames=\d+ avgFps=(\S+) low1Fps=(\S+) p99Ms=(\S+) medianMs=(\S+) cpuMs=(\S+) gpuMs=(\S+)", line)
            if m:
                rows.setdefault(m.group(1), {})[label] = (f"{float(m.group(2)):7.1f} fps, 1% low {float(m.group(3)):6.1f}, median {float(m.group(5)):6.2f} ms, "
                    f"p99 {float(m.group(4)):6.2f} ms, CPU {float(m.group(6)):5.2f} ms, GPU {float(m.group(7)):5.2f} ms")
    for name, by in rows.items():
        print(name)
        for label in labels:
            print(f"  {label}: {by.get(label, '-')}")


if __name__ == "__main__":
    what, args = sys.argv[1], sys.argv[2:]
    {"motion": motion, "same": same, "items": items, "figures": figures}[what](*args)
