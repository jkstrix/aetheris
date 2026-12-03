# Lava on the move, lava in reflections, light from dropped items, warm torches: results

Built on branch `claude/lava-fall-item-lights-9a68cf` (2026-12-03), from the plan in
[2026-12-03-lava-falls-and-item-lights-plan.md](2026-12-03-lava-falls-and-item-lights-plan.md) and the owner's words while
it was built ("flowing lava should never stop being animated and it should be brighter, think of how flowing lava looks,
don't change the top though still"; "regular lanterns and torches should cast a warm colour").

The owner saw all four in their own game and approved them ("Looks good"), and made them the default ("Yes, all on").
Four switches, all on by default, each read once at the start; `=false` gives the picture as it was
(`-PdevProps=name=false` on `runClient`):

| Switch | What it does |
|---|---|
| `aetheris.lavaFall` | Lava that is not still (falls, streams, the spread at the foot of a fall) drawn hot and moving with its flow |
| `aetheris.lavaInMirrors` | Lava a traced reflection meets drawn in its own light, with its pattern |
| `aetheris.itemLights` | Light-giving blocks lying as items, and in item frames, give light |
| `aetheris.warmTorches` | Torches, wall torches, lanterns and candles give golden light, not near-white |

With all four off, every pass is the text it was (SceneFloatTest holds it), nothing is marked in the meshes, and the
stills of closed rooms match the old build to within the run-to-run noise (below).

## What was built

**Lava on the move** (commits `6158851`, `fe1dad5`, `9759c81`). The mesher marks every block of lava that is not a source
(`integration/terrain/LavaFalls.java`), with the height of the top of the fall it is part of (16 blocks looked up at
most). The G-buffer passes the mark on in the normal's spare number: for a side, where its fall begins; for a top, the
way the game turned its flowing texture to run, which is the way it flows. The lighting pass draws both with one
look, `lavaMolten` in `lib/lava.glsl`: the top's family (rolling heat, crust plates with glowing cracks, channels, gas
pockets, `lavaGlow`'s colours), hotter all over, drawn out into threads along the flow, the crust only in torn skins
and rafts, laid out in the lava's own frame so that all of it moves with the flow. A fall leaves its top at 0.5 blocks a
second, speeds up over 1.44 blocks and falls at 1.6; carried with it, the pattern stretches as it speeds up. A stream
moves at 0.7 blocks a second. Channels move faster than the body, crust slower, plates slip, pockets swell, push the
flow aside and burst. Nothing of it is ever at rest. Still lava (a lake, a pool, a tank) is drawn as before: its code is
held to the approved text by `LavaFallsTest`.

**Lava in reflections** (`b6b18fe`, flowing tops in `9759c81`). The tracer's shader is given `lib/lava.glsl`; a mirrored
ray that meets lava draws it as it is drawn straight, at its real brightness (the top's look, a fall's, or a stream's,
whose flow it works out from the quad's texture coordinates). It was lit as ground (dull orange). Push constants grew
from 80 to 112 bytes. Far terrain's lava met by a ray is lit as before.

**Item lights** (`66acb5d`, `87d1499`). Built on CreatureLights (INT-11) and the engine's lights: a dropped light-giving
block, or one in an item frame, is one of the 64 lights the lighting chooses among, with shadows, lighting terrain,
creatures and the haze, and moving with the item. Its colour is the block's (`McTerrainSource.lightColour`); glow lichen as
set down on a face; a sea pickle only in water; a redstone lamp, candle or furnace (unlit when set down) none, as in the
game. `ItemLights` chooses each frame: only lights that reach into the view, piles within a block as one light as
bright as the brightest, nearest to the edge of their reach first, at most 24; nothing allocated; the renderer told only
when something changed (an item or glow squid lying still no longer has the lights chosen again every frame). Twice
`asAdded`'s brightness, from 0.4 of a block up, so a dropped torch lights the floor about as a placed one does.
`moreCreatureLights` no longer covers items on the ground.

**Warm torches** (`659faff`). A torch, wall torch, lantern or candle (not the soul, redstone, sea or jack o' kinds) gets
`FLAME`, 1.1, 0.9, 0.66 of plain light, which the lighting makes about 1.4, 0.93, 0.36: golden, short of a campfire's.
Plain light came out the colour of the game's block light at its brightest, nearly white. The same table colours
placed, held and dropped ones.

## Validation

Scripts in `tools/validate/lava-items/` (one game at a time, its own game folder outside the repository; a scene world
with a ten-wide fall from a roof over water and polished floor at night, and seven closed rooms of dropped items). All
stills at 3840x2160, native, no DLSS, the effects clock held for comparable stills (which freezes the animation while a
test runs). Old build: `65f4329` in a worktree of its own. Stills in [2026-12-03-lava-items](2026-12-03-lava-items).

| Check | Result |
|---|---|
| Downward motion reads | Held clock a quarter of a second apart: every strip of the fall moved **down** the screen, 27 to 46 pixels (median 41), the shift explaining 75% of the change; speeds differ across the sheet. Old look: 0 to 3 pixels, explaining none of it (it circles in place). |
| Brighter, like flowing lava | [before](2026-12-03-lava-items/fall-near-before.jpg), [after](2026-12-03-lava-items/fall-near-after.jpg); the foot of the fall [before](2026-12-03-lava-items/foot-before.jpg), [after](2026-12-03-lava-items/foot-after.jpg) |
| Side coherent, corners join | The fall's faces share one pattern across x and z; its foot flows away from it |
| Top unchanged | Still lava has no mark and goes to the approved `lavaSurface`, whose text a unit test holds; [still pool](2026-12-03-lava-items/still-pool-after.jpg) |
| Switch off = before | Rooms' stills: mean difference 0.14 to 0.28 of 255. The lava stills differ by the sky's aurora and the game's own animated lava texture, which the held clock does not hold; the lighting pass's text is identical (SceneFloatTest) |
| Dropped torch lights its room | 7.7% of the picture brighter than the empty room; warm (blue over red 0.38) |
| Dropped sea lantern | 6.6% brighter; cool white (blue over red 0.71) |
| Dropped soul torch is blue | Blue over red 1.07, green-blue (the soul colour) |
| Light moves with the item | A thrown torch: the lit patch's centre moved 190 pixels between stills 0.6 s apart, then settled ([a](2026-12-03-lava-items/thrown-a.jpg), [b](2026-12-03-lava-items/thrown-b.jpg)) |
| No gameplay light changed | At the torch, sea lantern, soul torch and 200-item rooms, with item lights on: block light 0 and sky 0 on the client and the server, raw brightness 0, a monster may spawn: unchanged from the game's own. The code touches no light engine (a unit test holds it) |
| Many lights | 263 items in the world: 250 in range and view looked at, 24 given; piles merge; renderer told only on change |
| Warm torches | [placed (right) against dropped (left)](2026-12-03-lava-items/torches-placed-right-dropped-left.jpg): both golden |
| Lava in reflections | Traced reflections now draw lava in its own light; on water seen from above they are faint (water reflects 2 to 3% at that angle), stronger at a grazing angle and on the polished floor ([low view](2026-12-03-lava-items/reflection-low-after.jpg)). See the finding below about the bluish streaks on water |

## Figures, before and after (4K native, GPU ms per frame, median of 600 frames)

| Place | Old build | New, switches off | New, all on |
|---|---|---|---|
| Fall, near | 8.66 | 8.67 | 8.76 |
| Fall, far | 5.54 | 5.53 | 5.64 |
| Fall over water | 8.33 | 8.41 | 8.42 |
| Foot of the fall from above | 10.41 | 10.47 | 10.47 |
| Empty room | 5.70 | 5.75 | 5.77 |
| One dropped torch | 5.84 | 5.91 | 6.48 |
| One dropped sea lantern | 5.83 | 5.88 | 6.67 |
| One dropped soul torch | 5.72 | 5.76 | 6.03 |
| 10 dropped items (10 lights) | 5.72 | 5.74 | 8.15 |
| 50 dropped items (24 lights) | 5.76 | 5.76 | 11.85 |
| 200 dropped items (24 lights) | 5.74 | 5.79 | 13.22 |
| 24 placed torches, for comparison | | | 10.34 |

- **Lava**: about 0.1 ms at 4K for a fall filling a third of the screen. The new shader costs about what the old did.
- **Item lights** cost what the engine's lamps cost: about 0.3 to 0.8 ms for the first, depending on its reach, and about
  0.25 to 0.3 ms for each more at 4K. 24 dropped lights cost 6 to 7.5 ms, 24 placed torches 4.6 ms. Render-thread CPU:
  +0.7 ms with 200 items in view. Against the 4K 200 fps budget (5 ms) a room full of dropped lights is expensive; the
  cap (`ItemLights.MOST`, 24) is the lever: at 8 the worst case would be about 2.5 ms.
- **The check's six places** (`tools/bench/check.ps1`, old build against all switches on): frame rates within the runs'
  spread, GPU within 1.1% at each; stills match except where torches and lanterns are now golden (the street) and in
  the hills, where the whole picture is shifted by under a pixel (an outline on every edge, nothing at lava or lamps).

## Found on the way, not changed

- **Bluish-white streaks on water at night.** On the water in front of the fall the brightest marks are not the lava's
  reflection but the highlights of the lights lava is counted as (one block in four along its edge). At night the look
  multiplies every highlight on water by up to 15 (`lookMoonGlint`, meant for the moon's glint), so lamps' highlights
  blow out to white and take the water's blue. In the old build too, and for every lamp over water at night. A fix
  (the glint for the moon's highlight alone) changes the night water look, so it is for the owner to decide.
- The test game folder never logs "Aetheris is on"; the validation waits for the dev remote to answer instead.
