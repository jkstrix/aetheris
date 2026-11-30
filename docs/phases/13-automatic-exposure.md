# Automatic exposure (open item O3)

Date: 2026-11-30. Open item O3: "Exposure is a day/night rule plus a sun-glare ease; nothing measures the picture."
Built on branch `auto-exposure` in two commits (beb2233, the meter and the arithmetic; e4a30fb, the wiring, the
settings and the report), unit-tested, **not run in the game** (the card was in use): see "Not verified, plainly" and "To
verify on the card" at the end.

Everything is behind the setting `autoExposure` (off by default). With it off the picture is bit for bit what it was and
nothing of this runs: the section "With the setting off" says exactly what is touched.

## What it does, in a sentence

Once the world is drawn and before the hand is, a compute shader makes a histogram of how bright the finished picture
is; four steps of game time later the CPU reads it without waiting, works out from it how bright the scene was before
exposure, and moves the exposure towards what that scene asks for, slowly when opening up to the dark and quickly when
closing down to the light, by the game's own time. A usual day and a usual night keep the exposure the rule gives them,
exactly.

## What was built

| Part | Where | What |
|---|---|---|
| Meter, first pass | `shaders/exposure/histogram.comp` | 16 by 16 threads a group, one sample a thread, each sample a blended read at the corner of a 2 by 2 block of pixels (so all of the picture is metered, at whatever size the world was drawn). Each sample is taken back through the picture's curve (`1 - exp(-light * exposure)`, gamma 2.2: the inverse `lib/reflection.glsl` already uses) to light times exposure, and its brightness (the engine's `LOOK_LUMA`) counted as a base-2 logarithm into 128 bins from -18 to +3, in shared memory, then added to the frame's histogram. Weighted 1 at the middle of the picture to a quarter at the corners |
| Meter, second pass | `shaders/exposure/take.comp` | One group, a thread a bin: copies the histogram into one of five buffers the CPU reads (persistently mapped) and empties it. Written by a shader rather than copied so that the barrier the device puts after every dispatch also makes the bytes visible to the CPU's mapping (which is not coherent) before the fence that follows |
| `exposure.ExposureMeter` | engine layer | The two programs, the histogram, the five read-back buffers with their fences. Made at the first measurement, let go of whole by `release()`. `measure(...)` after the world, `take(instant)` at the next frame's start. Its own GPU timing (`StageTimings`, one stage "exposure meter") |
| `exposure.EyeAdaptation` | engine layer, no graphics | The histogram's trimmed average, the curve from scene brightness to exposure, the comparison with the rule, the easing by game time, the reset and snap. All of it unit-tested |
| `gfx.api.GpuFence.await` | API, `Gl46Fence`, `FakeDevice` | A bounded wait on a fence (`glClientWaitSync` with the flush bit). Used only for a measurement four steps old that the GPU has not finished, which should not happen (see "Reading back") |
| `TerrainRenderer` | three small additions | `setExposureGain` (a multiple on the exposure it writes into the frame's uniforms, 1 by default), `frameExposure()` (the exposure this frame's passes were drawn with, NaN before the first pass) |
| `Engine` | owns the meter | Made with the engine (the constructor makes nothing on the GPU), its timing moved on each frame (nothing while nothing exists), closed with the engine |
| `integration.AutoExposure` | the frame | `frameStarted` (render frame start: reads the measurement due, moves the eye on, gives the renderer its gain), `beforeHand` (the hand's hook: measures the main target as it stands, at the render size; resets on a jump), `easeGlare` (the glare ease by game time), `describe` (the report line) |
| `AetherisClient` | five hooks | the two calls above; the fog's colour multiplied by the gain; the glare ease moved by game time while this is on; the meter told when the game remakes its targets |
| Settings | `AetherisConfig`, `AetherisVideoScreen`, `en_us.json` | `autoExposure` (on/off, default off) and `exposureCompensation` (-20 to +20 tenths of a stop, default 0), one block each, on the video screen's Lighting group after Fantasy Colour |
| Report | `DebugOverlay` (full report), `DevScreenshots` | One line while the setting is on: the scene's brightness, what it asks for, the exposure as rule × gain × glare, the meter's GPU time and its counts |

## How it combines with the day/night rule and the glare ease

**The rule stays, as the anchor; the meter modulates it within limits.** The rule (`TerrainRenderer.exposure`: 0.62 in
full daylight, 1.0 at night, by the game's daylight) was dialled in by the owner over many evenings, for a usual view in
the open by day and by night. It is right for those and wrong where the scene is not lit as the time of day says: a cave
at noon is exposed for sunlight (the phase 3 step 4 note already lists "a cave at noon is exposed for sunlight and is
darker than vanilla"), and lava or a blazing sky at night are exposed for moonlight.

So `EyeAdaptation` does this:

1. **How bright the scene is.** The histogram's average in stops, leaving out the darkest tenth (deep shadow, the black
   end of a cave) and the brightest twentieth (the sun's disc, a flame), less the exposure the picture was drawn with.
   That is the light before exposure, so it does not depend on the exposure at all, and there is no loop from the
   exposure back into the measurement (only clipping at white, which the trimming keeps out).
2. **What a scene of that brightness asks for by itself** (`wantedLog2`), a curve built on the rule's two numbers:
   - a usual day (`DAY_SCENE` = -1.25, give or take `DAY_WIDTH` = 1 stop): the day exposure, 0.62;
   - brighter: closing by 0.75 of a stop for each stop, at most one stop below the day exposure (0.31);
   - between a usual day and `DARK_SCENE` (-5, a cave lit by torches as the owner set caves to look at night): from 0.62
     to 1.0, evenly in stops;
   - dark, down to `PITCH_DARK` (-9; a moonlit field is about -7.5): the night exposure, 1.0;
   - darker still (an unlit cave, a moonless night): opening by a quarter of a stop for each stop, at most half a stop
     beyond the night exposure (1.41).
3. **Against the rule.** The difference between that and the rule's exposure this frame, in stops: left out entirely
   below 0.15 of a stop, taken whole above 0.45, eased in between. So turning round in a field, or the upscalers' jitter,
   never move the exposure, and a usual day and a usual night are exactly the rule. Then the player's compensation is
   added.
4. **Over time.** The exposure (as stops over the rule) goes towards that, by the game's time, all but 1/e of the way in
   1.6 seconds when it has to open (into the dark) and in 0.35 seconds when it has to close (into the light). Within a
   thousandth of a stop it is put exactly there, so a settled usual scene has a gain of exactly 1.

What that comes to, with the scene brightnesses worked out from the lighting's numbers (see "Calibration" for how far to
trust them):

| Scene | Scene (log2) | Rule | Automatic | Change |
|---|---|---|---|---|
| A usual day, or looking at the grass | -1.5, -2.5 | 0.62 | 0.62 | none (exactly the rule) |
| A sky full of sun by day | about +0.5 | 0.62 | 0.42 | -0.56 stops |
| A torchlit cave by day | about -5 | 0.62 | 1.0 | +0.69 stops: as the same cave at night |
| The same cave at night | about -5 | 1.0 | 1.0 | none |
| An unlit cave by day | about -11 | 0.62 | 1.41 | +1.19 stops |
| A moonlit field | about -7.5 | 1.0 | 1.0 | none |
| A lava lake at night | about +0.3 | 1.0 | 0.47 | -1.10 stops |
| A lava lake by day | about +0.3 | 0.62 | 0.47 | -0.40 stops |
| Dusk, between a day's and a cave's brightness | about -3 | 0.81 | 0.80 | -0.01 stops |

A cave by day ends up as the owner set caves to look at night: a cave looks the same whatever the hour outside, which is
what the rule could not do. Walking in, it opens over a few seconds; walking out into daylight, the picture is a stop too
bright for a moment and closes within about a second.

**The glare ease stays**, on top, unchanged in strength (up to 30% less looking straight at a high sun, at the same
rate). The meter by design leaves the sun's disc out (the brightest twentieth), so it does not double the ease; the ease
stands for the eye's answer to the disc itself. While automatic exposure is on, the ease is moved by the game's time
instead of the clock's (same rate, same quarter-second cap), so that a recording is the same however fast it is made;
with it off it is moved by the clock exactly as before.

**The fog's colour** (the horizon colour the game and every mod fade into, made on the CPU each frame from the exposure,
`SkyModel.horizon`) is made with the rule's exposure times the gain, so terrain still fades into the sky actually drawn.
It leaves the glare out, as it did before.

## Decisions

- **A histogram, not a chain of downsamples.** A chain gives one average; a histogram gives the whole distribution, so
  the average can leave out the sun's disc, a torch flame or a cave's black end, which otherwise swing the exposure of
  everything else (a log-average of a picture with the sun in it moves with every degree the sun moves on the screen). It
  is also one pass over the picture where a chain is several, and each pass of a chain writes a texture. Shared-memory
  atomics make it cheap on this card. The CPU gets 128 numbers, and the trimming, the curve and the easing are plain Java,
  tested without a card.
- **The adaptation is on the CPU, not in a 1x1 texture the shaders read.** The fog's colour is made on the CPU every
  frame from the exposure (the game's own shaders, and every mod's, take it from there), so the CPU must know the
  exposure of the frame. An exposure only the GPU knew would leave the fog fading into a sky of another brightness. On
  the CPU, too, the exposure reaches every engine shader through the one number they already read (`uTime.z`): no
  shader that draws anything was changed.
- **What is metered: the world as drawn, before the hand.** The meter runs at the hand's hook, when the world (sky,
  terrain, far terrain, water, entities, particles, clouds, the light in the air, bloom) is in the main target and the
  hand and the interface are not: they are drawn over a picture they do not light. With the world drawn at a render size
  smaller than the window, the main target has the render size's textures until the hand is drawn, so the meter reads
  the render-size picture at its own size. The sky is metered: it is what makes the way out of a cave dazzling, and a
  sky full of sun bright; leaving it out would leave the meter blind to both. Centre-weighted (1 to a quarter): what is
  looked at is in the middle, and the edges are often sky above and ground at one's feet.
- **Jitter.** Each sample is the average of four pixels and the whole picture is metered (two million samples at 4K,
  half a million at DLSS's performance mode), so a fraction of a pixel's shift moves the average by a tiny amount;
  differences under 0.15 of a stop are ignored altogether; and the easing spreads what is left over many frames. A unit
  test puts readings that swing by a hundredth of a stop every frame (some ten times what jitter can do) through the
  eye at 240 frames a second: the exposure moves by under 0.0001 of a stop from frame to frame.
- **Game time, steps not frames.** The eye is moved on by the game's time (game ticks plus the partial tick, as the
  water and the sky are timed), never by the clock: a paused game holds still, and the same span of game time in one step
  or in a hundred comes to the same (a test checks 30 against 240 frames a second to a billionth). A measurement is read
  four **steps of game time** after it was made, not four frames: of the frames drawn at one moment of game time (a
  paused game; a recording that draws frames while it waits for terrain before it takes its picture, as Dailies does,
  `docs/analysis/06-dailies.md`) only the last is kept. So which measurement is read at which moment depends on game
  time alone. A test runs a recording with 1, 3 and 7 frames drawn at one step and reads the same measurements each
  time.
- **Snapping.** The eye starts again: when the setting is switched on, when the engine starts, in another world or
  dimension, when the camera jumps more than 8 blocks in a frame (the temporal upscaler's own rule for a teleport; a
  respawn is one), and after any frame the meter could not read (a debug layer shown, the engine's lighting off).
  Measurements not yet read are dropped (they are of the old place); the exposure is the rule's (with the player's
  compensation) until the first measurement of the new place arrives, four steps later, and that one is taken at once,
  not eased towards.
- **Limits.** The curve itself is bounded: one stop under the day exposure, half a stop over the night exposure. The
  compensation (±2 stops) is the player's and is added after.
- **No new number in the shaders and no new uniform.** The renderer multiplies the exposure it already writes by the
  gain.

## Reading back without waiting

The CPU reads a measurement four steps of game time after it was made, through a persistently mapped buffer and a fence.
By then the GPU has finished it: drivers normally let the CPU run at most three frames ahead, so at the start of a frame
the work of four frames back is done. Should it not be (a driver set to queue more, a hitch), the CPU waits for that work,
four frames old, rather than read a different measurement and make the result depend on timing. The report counts such
waits ("waited for"); it should stay at 0. A wait over a second gives the measurement up ("lost") and is also counted.

## With the setting off

What runs with `autoExposure` off, each frame: the render-frame hook reads the setting and returns; the hand's hook
checks a flag and returns; the fog's colour is multiplied by 1 (exactly the same number); the glare ease checks a flag
and runs the clock code as before; the renderer multiplies the exposure by its gain of 1 (`(rule × glare) × 1` is the
same float); the engine asks the meter to move its timing on, which with nothing made does nothing. Nothing is made on
the GPU (not even the programs: they are compiled at the first measurement), nothing is dispatched, nothing is read.
Switching the setting off lets go of everything the meter made. Engine off (vanilla): none of this is reached.

## Cost (estimated, not measured)

At 3840x2160 drawn natively: about two million samples, a blended read of 33 MB of the picture, a few transcendental
functions and a shared-memory atomic each, and some tens of thousands of global atomics into 128 numbers; then one group
of 128 threads. On an RTX 5090 that should be 0.02 to 0.05 ms GPU, a quarter of that at DLSS's performance mode; the
report shows the measured figure. CPU: reading 512 bytes and a few dozen arithmetic operations, well under 0.01 ms. Memory:
3 KB.

## Calibration

The three scene brightnesses the curve is built on (`DAY_SCENE` -1.25, `DARK_SCENE` -5, and the moonlit field at about
-7.5 that `PITCH_DARK` -9 keeps clear of) were **worked out from the lighting's numbers, not measured** (the sun's
strength 1.3, the fill 1.0, a ground of a fifth reflectance, a blue sky drawn at about two thirds of white, at the day
exposure; a torchlit cave at about a fifth of white on screen at an exposure of 1). The design forgives a lot: a usual day
may read anything from about -2.85 to -0.05 and still be left exactly at the rule (the plateau of a stop each way, then
the part ignored), and a usual night anything from about -9.6 to -4.4. The report line gives the reading
("scene 2^-1.62"), which does not depend on the exposure, so it can be read with the setting on in any scene:

- In a usual sunny landscape with some sky (noon, clear weather), note the reading. `DAY_SCENE` should be about that,
  plus a quarter.
- In a cave lit by torches as you like caves to look at night, note the reading. `DARK_SCENE` should be about that.
- In a field under the moon, note the reading; it should be at least a stop above `PITCH_DARK`.

The constants are at the top of `exposure/EyeAdaptation.java`; tell me the three readings and I will set them.

## Tests

506 run: 504 pass and 2 are skipped, the same two as before; 25 of them are new (481 ran before).

- `EyeAdaptationTest` (16): the trimmed average of one bin is its middle and of nothing is no number; the sun's disc and
  a cave's black end left out; a bin cut by a limit counted by the part inside; a usual day (a stop either side) and a
  usual night (from -9 to -5) exactly at the rule; a settled usual scene at exactly a gain of 1, as a float too; a
  torchlit cave by day opened to the night exposure and at night left alone; lava at night turned down by more than three
  quarters of a stop, a bright sky by day by more than a fifth, dusk within 0.05 of the rule; the limits; the curve with
  no steps and never opening for a brighter scene; compensation added whole; opening slower than closing, each at its
  stated time; 30 and 240 frames a second giving the same exposure; a paused game holding still and time going back
  moving nothing; the rule held after a reset until the first reading, which is taken at once, including after a world
  whose clock is behind; readings swinging every frame not making the exposure flicker; the same inputs giving the same
  exposure.
- `ExposureMeterTest` (9): nothing made or dispatched until the first measurement, two dispatches a measurement; the
  work groups for 3840x2160 (120 by 68) and an odd size rounded up; a measurement read four steps later with its
  exposure; of the frames drawn at one step only the last read, whether 1, 3 or 7 frames were drawn there; forgotten
  measurements not read; the oldest giving way when nothing is read; the CPU waiting only for a measurement four steps
  old, and counting it; released leaving nothing on the device and made again at the next measurement; a reading's
  scene brightness with the exposure taken out.
- The new shaders go through the preprocessor in `ShaderFilesTest` with the rest; `LayeringTest` holds (the meter and
  the arithmetic use neither OpenGL nor the game).

## Risks

- **The calibration** above. A usual day that reads darker than about -2.85 (a stop and a third darker than estimated)
  is made a little brighter (a third of a stop at -3.75); one that reads brighter than about -0.05 (a stop and a half
  brighter than estimated), a little darker. The report says which.
- **Underwater, the Nether and the End** are lit unlike an open-air day or night. With the setting on, being under water
  by day (darker than a usual day) opens the picture towards the night exposure; the Nether, whose rule is the night
  exposure, is turned down where lava fills the view. The Nether portal and the End portal are drawn at whatever
  exposure the scene has, so with the setting on their brightness follows it like everything else. With it off nothing of
  these changes.
- **Snapping on a fast flight at a low frame rate**: more than 8 blocks a frame (an elytra with rockets at 5 frames a
  second) is taken for a teleport, and the eye starts again each frame, staying at the rule. The upscaler has the same
  rule.
- **Temporal upscaling and DLSS** take the picture after the exposure: while the exposure moves they see a picture that
  brightens or darkens smoothly, which they handle as any change of light; a snap is one frame's jump, four steps after
  the jump that caused it.
- **The game's sky** (with the engine's sky off) is not drawn with the exposure, so the meter misreads its brightness by
  the exposure's factor; a small error in the average, never a loop.
- **Veil's lights and anything else added to the finished picture** after the engine's curve are read as if they had
  been through it.
- **A wait for the GPU**, should a driver queue more than three frames; counted in the report.

## Debt

- The scene brightnesses are estimates (Calibration).
- The histogram's global atomics could be fewer (each group covering more of the picture) if the measured cost asks for it.
- DLSS is not given the exposure (it runs on the picture after the curve, in its low dynamic range mode; nothing changes
  there).
- The game's sky is metered as though exposed.

## Not verified, plainly

Nothing of this has run in the game or on the card. The two compute shaders were compiled outside the game, for OpenGL
4.5, with the shaderc the mod ships, by a throwaway test (not committed): both compile with no warning, and without the
meter's numbers both stop at their `#error`, as they should; compiling is not running. Not seen: the shaders compiled by
the driver; the histogram's numbers on a real picture; the readings in the report for a day, a night,
a cave, lava; the exposure moving, its speed, the snap after a teleport or a dimension change; the fog matching the sky
while the gain is not 1; the glare ease by game time; the picture with the setting off compared with `main` (it should be
identical: the only arithmetic change is a product with 1); the meter's GPU time; the wait counter staying at 0 with
DLSS, frame generation and presenting through Vulkan; the settings on the video screen and their tooltips; a Dailies
export with it on, twice, compared.

## To verify on the card

1. **Off is unchanged.** With Auto Exposure off (as it starts), take a screenshot by day, at night, at sunset, in a cave,
   at a Nether portal and an End portal, on this branch and on `main` (same seed, same spot, `-PdevTime`): they must be
   identical. The full report (F9 twice) has no automatic exposure line.
2. **Switch on**: video settings, Lighting group, "Auto Exposure" (after Fantasy Colour), with "Exposure" at +0.0 stops
   beside it. The full report shows "automatic exposure: scene 2^... (wants x... of the rule); exposure ... = rule ... x
   gain ... (+0.00 stops) x glare; meter ... ms GPU, N measured, N read 4 steps late, 0 waited for, 0 lost".
3. **The cost**: the meter's GPU time at 3840x2160, native and with DLSS performance; expected 0.02 to 0.05 ms native.
   "waited for" must stay at 0 (also with DLSS, frame generation and presenting through Vulkan on).
4. **A usual day**: in a sunny landscape at noon, the gain must read exactly 1.000 (+0.00 stops) and the picture look as
   with the setting off. Turn round, look at the ground and at the horizon: still 1.000. Note the scene reading
   (Calibration). If the gain is not 1 here, tell me the reading.
5. **A usual night**: in a field under the moon, gain 1.000. Note the reading.
6. **Into a cave by day**: walk from daylight into a cave lit by torches. The picture should open up over about two to
   five seconds to about what the same cave looks like at night (gain about 1.6, +0.69 stops). Note the reading in the
   cave as you like caves to look (Calibration). Go deeper into an unlit part: it opens a little more (at most 1.41
   exposure).
7. **Out again**: walk out into daylight. The picture is too bright for a moment and settles within about a second, to
   gain 1.000.
8. **The same cave at night**: gain about 1, the cave as it is with the setting off.
9. **Lava**: look into a lava lake at night: the picture is turned down within a second (gain about 0.47). Look away:
   it opens back over a few seconds. By day, less (gain about 0.76).
10. **A bright sky**: by day look straight up into the sky: turned down a little (about half a stop); look back down:
    back to 1.000. Towards the sun, the glare ease adds its own dimming as before.
11. **Snapping**: `/tp` a long way, from a cave to a sunny place and back; go through a Nether portal. The picture
    should not ease across from the old place: it is at the rule for four frames, then at the new place's exposure at
    once.
12. **Steady**: stand still in a cave with DLSS or the temporal upscaler on (jitter on): the exposure must not flicker
    (the gain's last digits steady in the report).
13. **Game time**: pause the game in a cave right after coming in: the exposure holds still while paused (Esc).
14. **Compensation**: "Exposure" at +1.0 stops makes everything twice as bright, at -1.0 half; at +0.0 a usual day is
    exactly the rule again.
15. **Fog**: with the gain away from 1 (in a cave mouth looking out, or at a lava lake by day with distant terrain in
    view), distant terrain must still fade into the sky behind it, with no band of another brightness at the horizon.
16. **Dailies** (when it is installed): export the same short recording twice with Auto Exposure on, one walking into a
    cave; the two videos must be identical frame for frame, and the exposure must move as in game.
17. **Switch off** while in a cave: the picture goes back to the rule at once, and the report's line goes.
