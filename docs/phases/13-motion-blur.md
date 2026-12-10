# Motion blur (open item O1)

Date: 2026-11-30. Open item O1 of `docs/open-items.md` ("Motion blur. No velocity buffer; the previous view is used only
for reprojection. Must follow game time (Dailies, D10)"). Built on branch `motion-blur` in two commits (3e8dcc6: the
clock, the passes and their shaders; c52f6d7: their places in the frame, the settings and the report), unit-tested, and its shaders
compiled outside the game with the shaderc the mod ships, for OpenGL 4.5. **Nothing here has run in the game**: see "Not
verified, plainly" and "To verify on the card" at the end.

Every part is behind the setting `motionBlur` (off by default). With it off no pass runs, nothing is made on the device
and no graphics state is touched, so the frame is the frame of `main` to the pixel; with the engine off (vanilla) nothing
of it is reached at all.

The item's wording is older than the upscaling work: the engine has had motion vectors since stage U2
(`shaders/upscale/motion.frag`). They are the camera's motion only (from depth); creatures, block entities, Create's and
Sable's moving parts and particles get the camera's motion and a mask, and nothing moves by itself in them. The blur is
the same: camera motion only.

## What was built

| Part | Where | What it does |
|---|---|---|
| The clock | `blur/ShutterClock.java` | Decides, once a frame, which camera the frame's streaks are measured against: the camera at the last moment of game time before this frame's (below) |
| The streaks | `shaders/blur/velocity.frag` | At the render size, at the end of the world pass: each pixel's half-streak in pixels of the window (from depth, this frame's view as drawn, the reference view without jitter, the camera's movement), held to the longest allowed, and its distance in blocks. RGBA16F, the blur's own picture |
| The hand | `shaders/blur/hand.frag` | Once the hands are drawn and before the screen's overlays: marks the hand in the streaks' picture (distance 0), from the depth the hands were drawn into |
| Tiles | `shaders/blur/tiles.frag` (twice), `neighbours.frag` | The longest streak in each tile, in two separable passes, then the longest among each tile and its eight neighbours. A tile is the window's height over 40, held between 8 and 64 pixels (54 at 2160), and is also the longest half-streak |
| The gather | `shaders/blur/gather.frag` | At the window's size, into the window's colour from a copy of it: a reconstruction filter (below). Pixels whose tile has no streak of half a pixel or more are not written |
| The passes | `blur/MotionBlur.java` | Owns the programs, pictures, uniform buffer and timers; makes nothing until the first frame that asks, lets go of everything (programs too) when the setting is off |
| The frame | `integration/MotionBlurring.java`, `AetherisClient` (`levelEnd`, `handsDrawn`, `worldFinished`, `targetRemade`), `GameRendererMixin.aetheris$handsDrawn` | Where each pass is called, the game's clock read, frame generation asked about |
| Settings | `AetherisConfig.MOTION_BLUR`, `MOTION_BLUR_SHUTTER`; `AetherisVideoScreen`; `lang/en_us.json` | "Motion Blur" (off) and "Shutter" (0 to 100%, default 50) under "Ray tracing and upscaling", after Jitter and Motion Vectors |
| Report | `MotionBlurring.describe`, `DebugOverlay` (full report, only while the setting is on), `DevScreenshots.report` | The shutter, whether halved for frame generation, whether this frame was blurred and what it was measured against, whether the hand was kept out, the tiles, the GPU time of the streaks, the hand, and the tiles and gather |
| Engine | `Engine.motionBlur()` | Made with the engine (nothing on the device), its timers polled at each frame's start, closed with the engine |
| Terrain renderer | `TerrainRenderer.mainView()` | One accessor: this frame's main view (the one the motion vectors are measured for), null before it is drawn |

## Following game time

The brief: the streak must be right for a fixed shutter in game time; high frame rates must not blur as much as low ones;
and under a Dailies export the step must be the export's, not the wall clock's.

**How the game's time reaches the renderer.** `GameRenderer.renderLevel` places the camera with
`deltaTracker.getGameTimeDeltaPartialTick(true)` (decompiled 1.21.1, `GameRenderer.java:1225`); the level's tick count is
`level.getGameTime()`. `DeltaTracker.Timer` holds the partial tick still while the game is paused
(`pausedDeltaTickResidual`). Dailies, during an export, replaces `DeltaTracker.Timer.advanceGameTime`
(`mixin/export/TimerMixin` in Dailies' `cf-1.21.1` worktree, read for this): it sets the partial tick to the export
frame's place in the recording and runs the ticks itself, so the pair (tick count, partial tick) is the export's own
clock. Neither is the wall clock.

**The shutter.** A share of each frame's step of game time. The streak is the shutter's share of how far a surface moved
on the screen over the step, centred on where it is drawn (half each way). So at a steady turn the streak at 200 frames a
second is less than a third of the streak at 60 (tested), as with a real camera at those frame rates; the default 50% is
a film camera's 180-degree shutter.

**The step.** Measured against the camera at the last moment of game time before this frame's, not simply the last frame
drawn (`ShutterClock`):

- game time moved on since the last frame (live play): the last frame;
- the same moment drawn again from the same place: the reference of the frame that first showed that moment is kept.
  Dailies draws a moment again and again while it waits for terrain before it takes a picture (`Export.takePicture`:
  `hasRenderedAllSections`, the settling frames, `throwawayFrames`), then runs a whole step of game time to the next
  picture. Measured against the last frame drawn, the picture would have no blur at all (the frame before shows the same
  moment); measured this way it has the blur of the export's step, however many times it was drawn. A paused game is the
  same case: the paused picture keeps the blur it had, steadily. Under a time map that speeds the recording up or slows
  it down, the step in game time between two pictures is longer or shorter, and so is the streak: a slowed recording
  blurs less, as a high-speed camera does;
- the same moment with the camera moved (looking round while the game's ticks are frozen, `/tick freeze`): the camera is
  not following game time, so it is measured against the last frame, and once it stands still there is no blur;
- the chain breaks (no blur that frame) at the first frame, after a frame without it, in another world, at a move of more
  than 8 blocks from the reference (a teleport), and in panoramic screenshots.

This is why the blur makes **streaks of its own** and does not read the motion vectors, although the brief expected it to
switch them on as the upscalers do. The motion vectors are measured against the last frame drawn, which is what an
upscaler and frame generation need (they mix frames as drawn), and exactly what goes wrong for a held moment: zero. The
streaks are the same arithmetic (`motion.frag`'s, tested in Java the same way) against the clock's reference, written
in the same place of the frame, at the same cost of one pass over the depth. So the blur needs nothing switched on and
switches nothing on; when the upscalers are on both passes run, about 0.06 ms each at 4K.

**Frame generation.** NVIDIA's frame generation guide (`DLSS-FG Programming Guide.pdf` in the SDK, the description of
the backbuffer input): "if motion blur is enabled, you should reduce the magnitude of the effect by half for single-frame
generation". That is the shutter's own rule: each frame is shown for half the step, so the shutter's share of the shown
frame is half the streak. While frame generation runs and no screen is open (when it shows the drawn frame alone), the
streak is halved; the report says so.

## Where it sits in the frame, and at which size

```
 world pass (render size, jittered) ──► end of renderLevel: streaks from the world's depth   (render size)
 AFTER_LEVEL stage, then the hand: depth cleared, hands drawn ──► the hand marked            (render size)
 screen overlays, Veil's first-person pass, entity outlines, post-processing
 main target bound for the interface ──► upscaler (stretch / temporal / DLSS) ──► BLUR (window size)
                                       ──► frame generation given the frame ──► interface
```

**After the upscalers, at the window's size.** NVIDIA's DLSS programming guide, section 3.1: "For best image quality place
DLSS as close to the start of post processing as possible (before any/as few effects as possible are applied to the
frame)". A temporal upscaler reprojects its history by surface motion and judges new samples against their neighbours;
fed a frame already smeared along the motion it smears again, its history ghosts and its clamp no longer recognises the
picture, and the gather's grain (a few samples a pixel, placed with noise) would be accumulated as detail. After it,
the blur works on the finished, steady picture, and its grain is the grain of one frame.

**Before frame generation.** The guide asks for the frame frame generation is given to contain the post-processing
("it should contain any post-processing effects, UI, etc."); the blur is in the frame before the interface that the
engine gives it, and halved as above.

**Measured at the render size, gathered at the window's.** The streaks need the world's depth, which the game clears
before the hand, so they are made at the end of the world pass, at the render size. The gather reads them at the nearest
render pixel for each window pixel (streaks are smooth; a render pixel's error is under one window pixel at a scale of
50), and works on the colour at the window's size. Cost: the gather is the window's size whatever the render scale.

**The hand and the interface.** The interface is drawn after `worldFinished`, so it is never in the blur. The hand is
drawn inside the render-size span and is brought up to the window's size with the world, so it is in the colour the
gather reads: it has to be told apart. It is marked between the hands and the screen's overlays
(`GameRendererMixin.aetheris$handsDrawn`, an `@Inject` before `ScreenEffectRenderer.renderScreenEffect` in
`GameRenderer.renderItemInHand`, verified in the decompiled 1.21.1 source), from the depth the hands were just drawn
into: whatever has a depth nearer than the far plane there was drawn after the game's clear. Two things decided that
place:

- **With Veil installed the hands are not drawn into the main target's depth.** Veil redirects the clear before the hand
  (`PipelineGameRendererMixin.bindFirstPerson`) to bind its first-person framebuffer, which shares the main colour but has
  its own depth, and cleared; it unbinds it after `renderItemInHand` returns. While it is bound, Veil's
  `PipelineRenderTargetMixin` makes the main target's `getDepthTextureId` return that depth. So at this point the main
  target names the hand's depth with or without Veil; at `worldFinished` it names the world's, without the hand.
- **The screen's overlays come after the hands** (the inside of water and of blocks, fire). The engine's own note in
  `AetherisClient.handDrawn` notes they can leave a depth over the whole screen; marked after them, the whole screen
  would count as hand under water.

A hand pixel is never blurred, and never smeared over the world beside it (the gather skips it as a sample; colour is
read at the nearest pixel so the hand's colour cannot leak in through a smooth read). What another mod draws with the
hands is kept out the same way.

## The gather

A reconstruction filter after McGuire, Hennessy, Bukowski and Osman ("A Reconstruction Filter for Plausible Motion
Blur", 2012), with the refinements of Guertin, McGuire and Nowrouzezahrai (2014) and Jimenez (Next-generation post
processing in Call of Duty: Advanced Warfare, 2014):

- **Tile max and neighbour max.** The longest streak in each tile, then among each tile and its neighbours, so a pixel
  samples along the longest streak that can reach it. The tile is looked up at a place moved by up to a quarter tile by
  noise, so the tiles' edges do not show; every one of the nine neighbours counts (the corner test McGuire and others use
  saves a little and risks seams).
- **Samples** along that streak, half of them along the pixel's own streak where it has one (Guertin), 4 to 20 of them
  (about one per 3 pixels of streak), each placed with interleaved gradient noise that is the same every frame, so the
  grain stands still on the screen.
- **Weights**, from what each sample can truly have put over the pixel while the shutter was open: a nearer surface where
  its own streak reaches the pixel, a farther one where the pixel's streak reaches it (the pixel's surface moved off and
  showed it), each by how long it stayed over the pixel (the inverse of its streak's length); the pixel itself likewise.
  Nearer and farther are told apart softly, at a tenth of the nearer distance. So a still post in front of a moving
  background stays sharp and the background does not bleed over it; a moving thing over a still background smears over
  it, and not beyond its streak (all tested, on the shader's arithmetic done in Java along a row).
- **Alpha** is gathered with the colour (Dailies' transparent exports carry coverage in alpha).

## Cost (estimated, not measured)

At 3840 by 2160, render scale 100, on the RTX 5090 (about 1.8 TB/s), from the bytes each pass moves:

| Pass | Reads, writes | Estimate |
|---|---|---|
| Streaks | depth 4 B, streaks 8 B a render pixel | about 0.06 ms |
| Hand | depth 4 B a render pixel, writes only the hand | about 0.02 ms |
| Tiles across, tiles, neighbours | streaks 8 B a render pixel once; the rest is tiny | about 0.04 ms |
| Copy of the window's colour | 4 B in, 4 B out a window pixel | about 0.04 ms |
| Gather, nothing moving | one tile read, nothing written | about 0.02 ms |
| Gather, the whole screen moving fast | up to 20 samples of 12 B each a window pixel, close together in memory | about 0.15 to 0.3 ms |

So about 0.2 ms standing still and 0.3 to 0.45 ms turning fast, at worst; at a render scale of 50 the first three are a
quarter of that. If the worst case is too dear on the card, `MOST_SAMPLES` in `gather.frag` is the lever. Memory at 4K
native: the streaks 66 MB, the copy 33 MB, the tiles under 1 MB. With the setting off: nothing.

**Still frames (2026-12-09).** A frame with no reference, or whose reference is this same view with the camera in the
same place, runs no pass at all (`MotionBlur.still`). Every pixel's streak is then under half a pixel, and the gather
never draws one that short. The test bounds the streak at any place and depth on the screen from the matrices the
shaders are given, and asks for under 0.2 pixels. A held reference from another camera still blurs. The report says
`this frame still, no pass run`. `-Daetheris.blurStillDrawn=true` runs every pass as before, for timing both ways.

**From the history, with no copy (2026-12-09).** With the float scene and the temporal upscaler, the upscaler copied its
history into its finished picture for the blur to draw into, and the blur copied that again to gather from. Now the
upscaler hands over the history itself, and the blur gathers from it into the finished picture (`MotionBlur.gather` with
a framebuffer, `gather.frag` with `EVERY_PIXEL`). That gather writes every pixel: where it would draw, what it draws, and
elsewhere the history's own pixel, which is what the copy held there. Two window-sized copies in floats go, and one pass
that writes every pixel takes their place. With DLSS, a stretch or the eight-bit frame, the blur works as before.

## Design decisions

- **Its own streaks, not the motion vectors**, so that the reference can be a moment of game time (above). The brief's
  "turn on the motion vectors by itself" is met in substance: nothing has to be switched on for the blur.
- **After the upscalers, before frame generation, at the window's size**, from NVIDIA's guides (above).
- **Marked hand, not a blur before the hand.** Blurring at the end of the world pass, before the hand, would need no mark
  but would put the blur before the upscalers, which is what NVIDIA's guide advises against.
- **Centred streaks.** The shutter is taken as open around the moment the frame shows, so a still frame's pixel is in the
  middle of its streak; it keeps the gather symmetric and the picture where the game drew it.
- **The tile is the longest half-streak.** 54 pixels at 2160 (2.5% of the height): a fast flick is held to that; an
  ordinary turn at 60 frames a second is well inside it.
- **Nothing made until asked, everything let go of when off**, the programs too, as frame generation's pack is.
- **Settings in one block** in `AetherisConfig`, `AetherisVideoScreen` and `en_us.json`, beside the other camera-side
  settings, so a parallel change to the same files merges easily.

## Tests

- `blur/ShutterClockTest`: live play measured against the last frame; a moment drawn again (an export's waiting frames,
  a pause) keeps the reference of the step that led to it, and the next step is measured against that moment; looking
  round with time frozen blurs the camera's own step and nothing once still; a moment held from the start has no blur;
  the chain breaks at a missed frame, another world, a teleport, and when forgotten.
- `blur/MotionBlurArithmeticTest`: `velocity.frag` in Java: at a steady turn the streak at 60 frames a second is 200/60
  of the streak at 200; it is exactly half the shutter of the movement; a held moment keeps its streak where the last
  frame would give none; nothing standing still; held to the tile; the jitter never in it; near streaks more than far
  walking forward. `gather.frag` in Java along a row: one moving surface turns an edge into a ramp and mixes only colours
  that were there; a still post in front of a moving background is untouched and the background beside it is blurred
  from the background alone; a moving thing over a still background smears over it within its streak only; the hand is
  untouched and none of its colour reaches the world beside it.
- `blur/MotionBlurTest` (fake device): nothing made or drawn until asked; one pass, then one, then five; the later passes
  only in the streaks' frame and size; a depth not at the render size is not taken for the hand's; everything let go of,
  and made again when asked; pictures follow the sizes; what the shaders are told, byte by byte; tile sizes and counts;
  the shutter halved and halved again for frame generation; `lib/motion_blur.glsl`'s block is the size written.
- `integration/MotionBlurSettingsTest`: off by default, shutter 50 from 0 to 100; every key has its words and tooltip;
  both are on the video settings screen.
- `shader/ShaderFilesTest` resolves the new shaders' includes with the others.

`./gradlew test` passes.

## Risks

- **Camera motion only.** A creature, a Create contraption or a Sable ship moving past a still camera is not blurred, and
  one the camera follows is blurred as if it stood still in the world (it streaks with the background). As for the
  motion vectors, true motion waits for the engine to draw moving things itself (E5).
- **The hand mark assumes the depth the hands were drawn into was cleared to the far plane.** True for the game's clear
  and for Veil's first-person framebuffer; a mod that draws the hand into a depth that is not cleared would have the whole
  screen taken for hand (no blur, nothing worse). With Iris shaders Veil does not bind its framebuffer; Iris is not
  supported by the engine.
- **A world drawn again inside the frame before the main view** would be taken for the main view, as for the motion
  vectors.
- **Grain.** Up to 20 samples with noise: a long streak has a fine, still grain at 4K. More samples cost more.
- **Held frames in a paused game** keep the blur of the last step; a player who pauses mid-turn sees the blurred frame
  behind the menu (the menu blurs it anyway).

## Debt

- True per-object motion (E5); then the streaks' pass would take objects' own motion.
- The constants (tile at the height over 40, 3 pixels a sample, 4 to 20 samples, a tenth for depth) are starting values,
  not tuned on the card.
- No fast path for tiles whose streaks are all alike (Jimenez's), which would skip the weights there.

Found in passing, not changed (frame generation is not this work's): `shaders/upscale/fg_pack.frag` tells the hand by
"the frame's depth after the hand is nearer than the world's". With Veil installed the hand's depth is in Veil's
first-person framebuffer, not the main target's, so at `worldFinished` the frame's depth is the world's and frame
generation is given the camera's motion for the hand. Worth a look on the card with Veil and frame generation both on.

## Not verified, plainly

Nothing has run in the game. In particular:

- that the passes draw what their Java mirrors say (the shaders were compiled with shaderc for OpenGL 4.5, not by the
  card's driver, and compiling is not running);
- that the `@Inject` before `renderScreenEffect` applies in the game (it compiles; the call is there in the decompiled
  source; the mixin is a required one, so a miss stops the engine with the mixin named);
- that, with Veil, the main target names Veil's first-person depth at that point in the game as its source says, and that
  the hand is marked (the report says "hand kept sharp" when the pass ran; whether it marked the right pixels is for the
  eye);
- that Dailies' exports draw a moment again with the same tick count and partial tick, and the same camera, so that the
  clock holds it (read from Dailies' source: `TimerMixin`, `Export.takePicture`; not run), and that the game is not paused
  during an export (a paused timer would hold the partial tick and break the steps into ticks);
- the GPU times and memory above (estimated from bytes moved);
- that frame generation's halving looks right.

## To verify on the card

With the full mod set (Create, Sable, Aeronautics, Veil, Flight Goggles Compat), engine on, the overlay's full report
(F9 twice) or `-Daetheris.devScreenshots=true` for the log line `Motion blur: ...`.

1. **Off** (as installed): the frame is as on `main`; the report shows no motion blur line (the dev log says
   `Motion blur: off`); the overlay's other timings unchanged.
2. **On, shutter 50%, render scale Native, no upscaler**, in daylight with detailed terrain:
   - standing still: the picture is exactly as with it off (nothing written where nothing moves);
   - turning slowly with the mouse: a soft smear across, the same near and far; turning fast: longer streaks, never
     longer than about 2.5% of the screen's height each way;
   - walking forward: streaks grow from the middle outwards, near things more than far;
   - the hand and anything held: sharp while turning, with no halo of blurred world inside its outline and no smear of
     the hand onto the world beside it; the crosshair, hotbar, chat and this overlay sharp;
   - a still thing near the camera against a moving background (stand by a fence post and turn): the post's edge stays
     sharp, the background blurs right up to it without bleeding over it, and the post does not smear over the
     background;
   - the report: `this frame blurred; blurred over the step of game time since the last frame; hand kept sharp` and the
     GPU times; compare against the budget (under 0.5 ms at 4K, standing still about 0.2 ms).
3. **Frame rate**: with the game's frame limiter at 60 and then unlimited (or 200), turn at about the same speed: the
   streaks are clearly shorter at the higher rate.
4. **Pause** (Esc in singleplayer) while turning: the picture behind the menu keeps a steady blur, it does not flicker
   or vanish; the report says `the same moment of game time drawn again`.
5. **Under water, in a block, on fire**: still blurred (the overlays are not taken for the hand).
6. **Third person (F5) and F1**: blurred, nothing taken for a hand; the report says `no hand drawn` in third person.
7. **Shutter 0%**: no passes (report: `on with the shutter at 0%, so off`); 100%: streaks twice those at 50%.
8. **With the Temporal Upscaler, then DLSS, at Native and at Performance**: the blur after the upscale; no ghost trails
   doubling the streaks; the picture steady again as soon as the turn stops; the GPU time of the gather the same at
   Performance as at Native (it runs at the window's size), the streaks' and tiles' less.
9. **With frame generation on**: streaks visibly about half as long as without it at the same drawn rate; the report
   says `halved: frame generation shows each frame for half a step`; no smear of the interface. While here, look at the
   hand with Veil installed and frame generation on (the finding under "Debt").
10. **A Dailies export** of a recording with camera movement: every exported frame blurred evenly (no frames without
    blur where the export waited for terrain), a sped-up section with longer streaks, a slowed one with shorter.
11. **Teleport** (`/tp` far) and a dimension change: no smeared frame at the jump.
12. **F10 to vanilla and back** with it on: vanilla exactly as vanilla; back on, it blurs again from the next frame.
13. **Veil's lights and Flight Goggles Compat's lamps at night, Create contraptions, a Sable ship**: blurred with the
    world by the camera's motion; a contraption moving past a still camera not blurred (camera motion only, by design).
