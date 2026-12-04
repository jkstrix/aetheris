"""
A hot air balloon for the dev remote (integration.DevRemote): prints the lines that build one with commands and make it a
Sable ship, so that Aeronautics' hot-air overlay, levitite and a flying ship can be looked at and checked
(docs/engineering-work-list.md, R-10.3; docs/phases/11-upscaling.md, "an Aeronautics balloon (its overlay)").

    python -I tools/bench/balloon.py X Y Z [--no-assemble]

X Y Z is the middle of the basket's floor. Built there: a barrier platform under the basket (so the balloon stands in
the air until its hot air lifts it); a basket of planks five by five with a fence round it, a redstone block in its floor
powering the hot air burner on it (Aeronautics: a powered burner fills the balloon above it), a lantern and a block of
levitite; corner posts up to the envelope; and the envelope, a hollow sphere of red and white panels open over the burner.
Then everything but the platform made one ship (Sable's /sable assemble area).
"""
import math
import sys

def lines(x0, y0, z0, assemble=True):
    out = []
    cmd = out.append
    # room for it, and the platform it stands on until it lifts
    cmd(f"cmd fill {x0 - 6} {y0 - 1} {z0 - 6} {x0 + 6} {y0 + 16} {z0 + 6} minecraft:air")
    cmd(f"cmd fill {x0 - 3} {y0 - 1} {z0 - 3} {x0 + 3} {y0 - 1} {z0 + 3} minecraft:barrier")
    # the basket
    cmd(f"cmd fill {x0 - 2} {y0} {z0 - 2} {x0 + 2} {y0} {z0 + 2} minecraft:spruce_planks")
    cmd(f"cmd setblock {x0} {y0} {z0} minecraft:redstone_block")
    cmd(f"cmd fill {x0 - 2} {y0 + 1} {z0 - 2} {x0 + 2} {y0 + 1} {z0 + 2} minecraft:spruce_fence outline")
    cmd(f"cmd setblock {x0} {y0 + 1} {z0} aeronautics:adjustable_burner")
    cmd(f"cmd setblock {x0 - 1} {y0 + 1} {z0 - 1} minecraft:lantern")
    cmd(f"cmd setblock {x0 + 1} {y0 + 1} {z0 + 1} aeronautics:levitite")
    for dx in (-2, 2):
        for dz in (-2, 2):
            cmd(f"cmd fill {x0 + dx} {y0 + 2} {z0 + dz} {x0 + dx} {y0 + 6} {z0 + dz} minecraft:spruce_fence")
    # the envelope: a hollow sphere, red and white panels round it, open at the bottom over the burner
    cy = y0 + 10
    for dy in range(-5, 6):
        for dx in range(-5, 6):
            for dz in range(-5, 6):
                d = math.sqrt(dx * dx + dy * dy + dz * dz)
                if not 3.6 <= d <= 4.6:
                    continue
                if dy <= -3 and abs(dx) <= 1 and abs(dz) <= 1:
                    continue
                panel = int((math.atan2(dz, dx) + math.pi) / (2 * math.pi) * 8) % 2
                colour = "red" if panel == 0 and abs(dy) < 4 else "white"
                cmd(f"cmd setblock {x0 + dx} {cy + dy} {z0 + dz} aeronautics:{colour}_envelope")
    if assemble:
        cmd(f"cmd sable assemble area {x0 - 5} {y0} {z0 - 5} {x0 + 5} {cy + 5} {z0 + 5}")
    return out

if __name__ == "__main__":
    x, y, z = (int(v) for v in sys.argv[1:4])
    print("\n".join(lines(x, y, z, "--no-assemble" not in sys.argv)))
