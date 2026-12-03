"""How steady the picture is, from the stills a batch check took with -Steady (tools/bench/check.ps1): for each place,
how much the picture flickers standing still, and how many frames it takes to settle after the camera stops turning.

    python -P tools/bench/steady-compare.py batch14-before [batch14-after ...]

Flicker: the sixteen stills taken standing (<place>-steady-0 to 15). For each pixel, the standard deviation of its value
over the sixteen, for red, green and blue apart and then averaged; reported over the picture as the mean and the 99th
percentile, in 255ths. A pixel the steadying holds still has none; grain that crawls has some. (The jitter moves the
picture by part of a pixel every frame, so sharp edges flicker a little in every run: compare runs, not a run with nought.)

Settling: the stills from the frame the camera stopped turning on (<place>-settle-0 to 47, one a frame) against the one
taken once it had settled (<place>-settled). The settle count is the frames from the stop until the picture is within
2 of 255 of the settled one and stays so, measured on the mean difference over the picture; and the same on the 99th
percentile of the difference, beside the 99th percentile between two of the stills taken standing (what the jitter
alone makes of two frames), which it cannot go below. "never" is past the last still.

Reads PNGs itself with the standard library (zlib) when Pillow is not installed, and works out the figures with numpy
when numpy is there, or in plain Python on every fourth pixel each way (said in the output) when it is not; plain Python is slow
at 3840x2160, minutes a place. With both, it is a few seconds a place. Pillow and numpy are optional:
pip install pillow numpy. Run with -P so nothing is imported from the script's or the current folder (not -I, which also
leaves out the packages installed for the user alone, where Pillow and numpy may be).
"""
import re
import struct
import sys
import zlib
from pathlib import Path

try:
    import numpy as np
except ImportError:
    np = None
try:
    from PIL import Image
except ImportError:
    Image = None

RESULTS = Path(__file__).resolve().parents[2] / "run" / "check-results"
STANDING, SETTLING = 16, 48
# (without numpy, the figures are taken on every STRIDE-th pixel each way)
STRIDE = 4
WITHIN = 2.0


def read_png(path):
    """A PNG as (width, height, rows of RGB bytes), each row width * 3 bytes: 8-bit grey, RGB or RGBA, no interlacing."""
    if Image is not None:
        with Image.open(path) as image:
            image = image.convert("RGB")
            width, height = image.size
            data = image.tobytes()
        return width, height, [data[y * width * 3:(y + 1) * width * 3] for y in range(height)]
    data = path.read_bytes()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{path}: not a PNG")
    at, idat, header = 8, [], None
    while at < len(data):
        length, kind = struct.unpack(">I4s", data[at:at + 8])
        body = data[at + 8:at + 8 + length]
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", body)
        elif kind == b"IDAT":
            idat.append(body)
        elif kind == b"IEND":
            break
        at += 12 + length
    width, height, depth, colour, _, _, interlace = header
    channels = {0: 1, 2: 3, 6: 4}.get(colour)
    if depth != 8 or channels is None or interlace != 0:
        raise ValueError(f"{path}: only 8-bit grey, RGB and RGBA without interlacing are read (depth {depth}, colour type {colour})")
    raw = zlib.decompress(b"".join(idat))
    stride, step = width * channels, channels
    rows, previous = [], bytearray(stride)
    for y in range(height):
        start = y * (stride + 1)
        kind, line = raw[start], bytearray(raw[start + 1:start + 1 + stride])
        if kind == 1:
            for i in range(step, stride):
                line[i] = (line[i] + line[i - step]) & 255
        elif kind == 2:
            line = bytearray((a + b) & 255 for a, b in zip(line, previous))
        elif kind == 3:
            for i in range(stride):
                left = line[i - step] if i >= step else 0
                line[i] = (line[i] + ((left + previous[i]) >> 1)) & 255
        elif kind == 4:
            for i in range(stride):
                a = line[i - step] if i >= step else 0
                b = previous[i]
                c = previous[i - step] if i >= step else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[i] = (line[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        previous = line
        if channels == 3:
            rows.append(bytes(line))
        elif channels == 4:
            rgb = bytearray(width * 3)
            rgb[0::3], rgb[1::3], rgb[2::3] = line[0::4], line[1::4], line[2::4]
            rows.append(bytes(rgb))
        else:
            rgb = bytearray(width * 3)
            rgb[0::3] = rgb[1::3] = rgb[2::3] = line
            rows.append(bytes(rgb))
    return width, height, rows


def picture(path):
    """A still as numpy's array (height, width, 3) of floats, or without numpy a flat list of the sampled pixels' values."""
    width, height, rows = read_png(path)
    if np is not None:
        return np.frombuffer(b"".join(rows), dtype=np.uint8).reshape(height, width, 3).astype(np.float32)
    values = []
    for y in range(0, height, STRIDE):
        row = rows[y]
        for x in range(0, width, STRIDE):
            values.extend(row[x * 3:x * 3 + 3])
    return values


def percentile(values, share):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(share * (len(ordered) - 1) + 0.5))] if ordered else float("nan")


def flicker(stills):
    """The mean and 99th percentile over the picture of each pixel's standard deviation over the stills."""
    if np is not None:
        stack = np.stack(stills)
        each = stack.std(axis=0).mean(axis=2)
        return float(each.mean()), float(np.percentile(each, 99))
    count, deviations = len(stills), []
    for p in range(0, len(stills[0]), 3):
        total = 0.0
        for c in range(3):
            values = [still[p + c] for still in stills]
            mean = sum(values) / count
            total += (sum((v - mean) ** 2 for v in values) / count) ** 0.5
        deviations.append(total / 3)
    return sum(deviations) / len(deviations), percentile(deviations, 0.99)


def difference(a, b):
    """The mean and 99th percentile over the picture of each pixel's difference, averaged over red, green and blue."""
    if np is not None:
        each = np.abs(a - b).mean(axis=2)
        return float(each.mean()), float(np.percentile(each, 99))
    each = [(abs(a[p] - b[p]) + abs(a[p + 1] - b[p + 1]) + abs(a[p + 2] - b[p + 2])) / 3 for p in range(0, len(a), 3)]
    return sum(each) / len(each), percentile(each, 0.99)


def settled_from(figures, limit):
    """The first frame from which every figure is within the limit, or None for never."""
    for frame in range(len(figures)):
        if all(figure <= limit for figure in figures[frame:]):
            return frame
    return None


def place_report(folder, place):
    lines = []
    standing = [folder / f"{place}-steady-{i}.png" for i in range(STANDING)]
    if all(path.exists() for path in standing):
        stills = [picture(path) for path in standing]
        mean, top = flicker(stills)
        floor = difference(stills[0], stills[1])[1]
        lines.append(f"  flicker standing: mean {mean:.2f}, 99th percentile {top:.2f} (of 255)")
    else:
        stills, floor = None, None
        lines.append("  flicker standing: the sixteen stills are not all there")
    settled = folder / f"{place}-settled.png"
    settling = [folder / f"{place}-settle-{i}.png" for i in range(SETTLING)]
    if settled.exists() and all(path.exists() for path in settling):
        reference = picture(settled)
        figures = [difference(picture(path), reference) for path in settling]
        means, tops = [f[0] for f in figures], [f[1] for f in figures]
        by_mean = settled_from(means, WITHIN)
        lines.append(f"  settling after a turn: {'never' if by_mean is None else by_mean} frames to within {WITHIN:g} of 255 on the mean "
                     f"(first frames: {', '.join(f'{m:.2f}' for m in means[:6])})")
        if floor is not None:
            by_top = settled_from(tops, floor + WITHIN)
            lines.append(f"  settling on the 99th percentile: {'never' if by_top is None else by_top} frames to within {WITHIN:g} of the "
                         f"jitter's own {floor:.2f} (first frames: {', '.join(f'{t:.2f}' for t in tops[:6])})")
    else:
        lines.append("  settling after a turn: the stills are not all there")
    return lines


def main(labels):
    if np is None:
        print(f"(numpy is not installed: the figures are taken on every {STRIDE}th pixel each way, in plain Python, slowly)")
    for label in labels:
        folder = RESULTS / label
        commit = (folder / "commit.txt").read_text().strip() if (folder / "commit.txt").exists() else "?"
        print(f"\n{label} ({commit})")
        places = sorted({re.sub(r"-steady-0\.png$", "", path.name) for path in folder.glob("*-steady-0.png")})
        if not places:
            print("  no steadiness stills: run the check with -Steady")
        for place in places:
            print(f"== {place}")
            for line in place_report(folder, place):
                print(line)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    main(sys.argv[1:])
