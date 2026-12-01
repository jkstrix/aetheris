"""Makes the benchmark's two worlds, once, as pristine copies that tools/bench/bench.ps1 copies into run/saves before each pass.

  Bench World   a copy of run/saves/New World (the street, the lamps, far terrain)
  Bench Empty   a void superflat made from run/saves/New World before Create: no blocks at all, the player a spectator

    python tools/bench/make-worlds.py [--force]
"""
import shutil
import sys
from pathlib import Path

import nbtlib
from nbtlib.tag import Byte, Compound, Double, Int, List, String

ROOT = Path(__file__).resolve().parents[2]
SAVES = ROOT / "run" / "saves"
PRISTINE = ROOT / "run" / "bench-pristine"


def copy(source: str, target: str, force: bool) -> Path:
    to = PRISTINE / target
    if to.exists():
        if not force:
            print(f"{target}: already made")
            return to
        shutil.rmtree(to)
    shutil.copytree(SAVES / source, to, ignore=shutil.ignore_patterns("session.lock"))
    print(f"{target}: copied from {source}")
    return to


def make_void(world: Path) -> None:
    for name in ("region", "entities", "poi", "aetheris", "data"):
        shutil.rmtree(world / name, ignore_errors=True)
    level = nbtlib.load(world / "level.dat")
    data = level["Data"]
    data["LevelName"] = String("Bench Empty")
    overworld = data["WorldGenSettings"]["dimensions"]["minecraft:overworld"]
    overworld["generator"] = Compound({
        "type": String("minecraft:flat"),
        "settings": Compound({
            "biome": String("minecraft:the_void"),
            "features": Byte(0),
            "lakes": Byte(0),
            "layers": List[Compound]([Compound({"block": String("minecraft:air"), "height": Int(1)})]),
            "structure_overrides": List[String]([]),
        }),
    })
    player = data["Player"]
    player["Pos"] = List[Double]([Double(0.5), Double(100.0), Double(0.5)])
    player["Motion"] = List[Double]([Double(0.0), Double(0.0), Double(0.0)])
    player["Dimension"] = String("minecraft:overworld")
    player["playerGameType"] = Int(3)
    data["GameType"] = Int(3)
    data["SpawnX"], data["SpawnY"], data["SpawnZ"] = Int(0), Int(100), Int(0)
    level.save()
    print("Bench Empty: made a void superflat")


def main() -> None:
    force = "--force" in sys.argv
    PRISTINE.mkdir(parents=True, exist_ok=True)
    copy("New World", "Bench World", force)
    empty = PRISTINE / "Bench Empty"
    if force or not empty.exists():
        make_void(copy("New World before Create", "Bench Empty", True))


if __name__ == "__main__":
    main()
