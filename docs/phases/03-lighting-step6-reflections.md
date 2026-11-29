# Phase 3, step 6: reflections of what is on the screen

Status: built and run on an RTX 5090 with the reference pack, overnight, at the project owner's instruction to keep going without input. Judged from developer captures (854×480). **Not yet seen by the project owner.**

The owner asked for gold to be "shiny and reflective", with a path-traced picture as the example. Step 4 gave smooth surfaces a stand-in to mirror (sky, horizon, ground). This step lets them mirror the world as the screen shows it. It is not what the example shows in full: see the limits.

## What exists

| Area | Where | Notes |
|---|---|---|
| The search | `lib/reflection.glsl`, `sceneReflection` | The mirrored line of sight is followed out from the surface in 28 lengthening steps (50 blocks in all), asking at each whether it has gone behind the solid terrain as the screen shows it, then halved down onto the meeting point. A line that ends on the sky mirrors the sky as drawn |
| What is mirrored | `TerrainRenderer.keepHistory`, `util/copy.frag` | The picture is copied aside each frame once the solid world is relit and the blended terrain drawn. The next frame's reflections read that copy, at the place the point was on the screen then (last frame's view is kept in the frame uniforms, 2,752 bytes now) |
| Who uses it | `terrain/resolve.frag`, `terrain/forward.frag` | Solid surfaces whose roughness is below 0.6, fading out from 0.3; water and glass. Where nothing is found, the stand-in is used as before |
| Setting | `reflections` | On the video settings screen; the "Not built yet" entry is gone |
| Layer viewer | F8, "where a mirror would find something" | White where a surface, taken as a perfect mirror, finds something on the screen |

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass |
| Shaders compile, no GL errors | Dev client | None |
| The search finds what it should | The layer viewer, looking across the pool at the wall | The pool and the floor near the wall find the wall; faces turned to the camera find nothing, as they must (what they would mirror is behind the camera) |
| Levels | `tools/levels.ps1`, showcase, morning | Engine 1.06 of vanilla's mean |
| Cost | Stage timings, same scene | Resolve stage 0.032 ms GPU (0.012 before), blended 0.029 (0.020) |

**Not verified:**

- **What the reflections look like.** In the finished-picture captures the pool was cluttered with the test entities and seen from above, where water mirrors little; no reflection could be picked out by eye. The first version of the layer viewer was no evidence either: while it showed, the "last frame's picture" it read was the layer itself.
- Gold and other metals from the angles at which they can mirror something (from in front they mirror what is behind the camera, which is not on the screen).
- Movement: reflections lag a frame, and whether that shows when turning fast.
- Streaks where the line passes behind an entity (entities are in the picture but not in the depth the search uses).

## Limits, by design of the method

- Only what is on the screen, and not hidden behind something else on it, can be mirrored. A gold block seen from in front, a lake mirroring a mountain that is out of view above the screen: both fall back on the stand-in. Ray tracing has no such limit and is the end state (the owner: with ray tracing on, "we give it the full beans").
- The search runs against the engine's solid terrain only. Entities, block entities and other mods' geometry appear in reflections only by accident of being in the picture where the line meets terrain behind them.
- Reflections are as sharp on a slightly rough surface as on a polished one; they fade with roughness but do not blur.
