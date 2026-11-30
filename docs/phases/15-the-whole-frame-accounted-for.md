# The whole frame accounted for

Date: 2026-11-30. Branch `opt-e`. Measures only: no picture and no behaviour changes.

Before this, the dev report could say how long a frame took and how long the engine's terrain stages took, and the
two were far apart: over the lake with DLSS, a 5.9 ms frame with a world pass of 3.5 to 4.6 ms CPU and about 6 ms GPU,
of which the terrain stages were 0.3 ms CPU and 1.8 to 2.3 ms GPU. Nobody could say where the rest went. Now every
frame is told part by part, on the CPU and on the GPU, the parts add up to the frame on both clocks, and what nobody
can separate is shown as such. It also answers open item R-V.2 (what sharing between OpenGL and Vulkan costs with real
passes at full size): every hand-over between the two APIs is a line of its own, and they are printed as one group with
its total.

## How the numbers are taken

**A timeline of marks** (`diag/FrameLedger`). At every point where the work changes hands (the game starts its
entities, the engine starts its solid pass, the tracer waits for a fence, OpenGL flushes for a hand-over) a mark is
made: the CPU's clock is read (`System.nanoTime`) and the GPU is asked for its clock at that point in its work (an
OpenGL timestamp query, `glQueryCounter(GL_TIMESTAMP)`, through `gfx/api/GpuTimestamps`). The time from one mark to
the next belongs to whichever part was current between them, on both clocks.

- A part can be entered inside another and left again; the outer part then has only its own time, outside the inner
  one. So nothing is counted twice however the parts nest, and a part's figure is always "its own time, outside what is
  separated inside it". That is why many lines say "outside its stages" or "outside the tracer".
- The game's course through the frame moves the outermost part on. A part left open by a failure is closed at the next
  such move, and the frame is counted as "out of step".
- The frame runs from the start of one frame (`RenderFrameEvent.Pre`) to the start of the next, so everything between
  frames (the swap, the frame limiter, the client tick) is in it. Its parts add up to it exactly: on the CPU because every
  nanosecond between two marks goes to one part; on the GPU because every stretch between two readings does.
- Timestamps are points, not stretches: they nest and overlap freely and never clash with another timer (OpenGL allows
  one `GL_TIME_ELAPSED` query at a time, and the game's F3 profile uses it). The existing stage timers were already made
  of timestamps for the same reason.

**What a GPU figure means.** How long the GPU took to get from the mark before the part to the mark after it. In a
frame the GPU holds back (the 4K case), that is the part's own work. When the GPU runs out of work it idles, and the idle
stretch falls in the part during which the CPU was getting the next work ready. A wait on the CPU (a fence) gives the
GPU nothing to do between its two marks, so a CPU wait shows about 0 on the GPU. OpenGL's queue held on the GPU for
Vulkan (the semaphore wait at a hand-over back) is found where the driver really holds it, and given to that hand-over as
a wait of its own: see "OpenGL held for Vulkan" below.

**OpenGL held for Vulkan (open item RT26).** First written, the ledger took OpenGL's wait for Vulkan to be the GPU
stretch between the marks either side of `glWaitSemaphoreEXT`. On the card (driver 621.40) it is not: that stretch had
next to no GPU time, and the GPU time of the frame's rays (Vulkan's own 10.45 ms in the street of lights) fell instead
in the stretch round the `glFlush` that ends each hand-over to Vulkan, "OpenGL's flush at a hand-over to Vulkan", 12.99
ms of GPU against 0.004 ms of CPU. The driver holds OpenGL's queue for a wait not where the wait is asked for but from
the start of the batch of OpenGL's work the wait is in, and that batch starts where the last flush before the wait ended
the one before. The stretch round a flush has nothing of OpenGL's own work in it (a flush asks the GPU for nothing), so
its GPU time is OpenGL's queue held at the start of the next batch.

So the time is attributed by construction, when a frame is counted (`FrameLedger.attribute`): the GPU time of the
stretch round a flush is held back and given to the first of OpenGL's waits for Vulkan that follows it in the frame,
before another flush, as that hand-over's "OpenGL held for Vulkan (a wait)"; a flush that no such wait follows in the
frame keeps its own. Every wait of OpenGL's for Vulkan follows a flush of the engine's own: the frame rays' and the late
rays' each follow the flush of their own signal, DLSS's output follows the flush of its input's hand-over. Nothing is
counted twice and the frame still adds up: GPU time only moves from the flush's part to the hand-over's. On the CPU
nothing moves.

**Late readings go to the frame they measured.** OpenGL's readings arrive a few frames late; Vulkan's later still (the
tracer reads its readings when it uses the same slot again, three frames on). Each reading is kept with the frame it
measured (the frame number is taken when the work is submitted and given back with the reading), and a frame is counted
only once its readings have had 6 frames to arrive. A frame whose OpenGL readings have not all arrived 9 frames on is
counted on the CPU and left out of the GPU's figures, and the report says how many were. A Vulkan reading for a frame
already counted is dropped and counted as "too late".

**The figures** are exact sums over the last 200 frames counted (about one second at 200 frames a second), so the parts
shown add up to the totals shown, up to the rounding of the printed figures. The GPU's are over the frames whose readings
all came back (the first line says how many).

**Vulkan's own GPU work** is timed with Vulkan timestamp queries written into the command buffers
(`vkCmdWriteTimestamp`, `VK_PIPELINE_STAGE_ALL_COMMANDS_BIT`), read with `vkGetQueryPoolResults` without the wait flag
once the work's fence has been waited for (as the tracer already reads its compaction sizes), so reading never waits:

- the frame's rays (`gfx/vk/TracedSun.trace`): seven readings, so six parts: compaction, structures built (sections,
  moving structures, far terrain), entities' and parts' structures, the top level, the frame rays, the sun maps;
- the late rays (`traceLate`): two readings round the dispatch;
- DLSS (`gfx/vk/Dlss`): its two readings round the evaluation, now in a ring of four pairs so that an evaluation's are
  still there when the GPU has done it; read by `integration/DlssUpscaling` at the next frames' upscales;
- frame generation (`gfx/vk/GeneratedFrames`): its existing readings per set, read when the set's fence has been waited
  for;
- the presenting blit (`gfx/vk/VulkanPresenter`): two readings round the blit, read when the slot's fence has been
  waited for.

Vulkan works on its own queue beside OpenGL's, so its time is not on the frame's timeline and not in the GPU total: it is
shown as its own group.

**When nothing is measured.** The ledger exists only while the overlay is shown or this is a development run
(`-Daetheris.devRemote=true` or `-Daetheris.devScreenshots=true`); the condition is the one the stage timers already used.
At any other time:

- every mark in the code is one read of a static field that holds nothing (`diag/WholeFrame`);
- no timestamp is asked of the GPU, OpenGL's or Vulkan's (the tracer, the presenter and DLSS check `WholeFrame.on()`
  before writing theirs), and nothing is read back;
- the listeners that mark the game's stage events and client tick (`integration/FrameMarks`) are not even registered
  until the ledger first runs; the mixin's new injections call a method that reads the same field.

This is tested on the fake device (`FrameLedgerTest.nothingIsTimedOrMadeWhileNobodyLooks`): no timestamps asked, nothing
made on the device, and what was made is closed again when the overlay is closed.

**What measuring costs while it runs.** About 230 marks a frame with every traced feature on, each a clock read and a
`glQueryCounter` call; and at each frame's start, for the frame being counted, an availability check and a read of each
of its readings. Expect a tenth to a quarter of a millisecond of CPU a frame. The marks' own cost falls in the parts
either side of them; the reading back falls in "engine: frame start (and reading back this ledger's readings)". To see
what it costs, compare the frame's median with the ledger on and off: `prop aetheris.wholeFrame off` stops it (see below).

## The report

Printed by the dev remote's `report <name>` (and the development screenshots' report) as lines starting
`At the <name> picture: whole frame`, and at the end of the F9 overlay's full report. The overlay's summary has one line
with the totals by kind. A made-up example, over the lake with every traced feature and DLSS on:

```
whole frame, last 200 frames (GPU read back for 200): 5.912 ms CPU, 5.905 ms GPU, from one frame's start to the next's
  by kind, ms CPU / GPU: engine 2.214 / 4.020, hand-overs between OpenGL and Vulkan 0.231 / 1.104, waits 1.802 / 0.010, the game 0.912 / 0.420, other mods 0.310 / 0.120, not accounted for 0.443 / 0.231
  engine, ms CPU / GPU: engine: frame start (and reading back this ledger's readings) 0.180 / 0.010, engine: terrain streaming 0.090 / 0.020,
     engine: the frame's view and settings 0.060 / 0.000, engine: entities into the ray scene 0.420 / 0.000, ..., engine stage: resolve 0.012 / 0.610, ...
     tracer: placing structures in the top level 0.300 / 0.000, ...
  waits, ms CPU / GPU: tracer: waiting for an earlier frame's rays 0.010 / 0.000, OpenGL's flush at a hand-over to Vulkan 0.090 / 0.000, presenting: vkQueuePresentKHR (vsync waits here) 1.650 / 0.000, ...
  the game, ms CPU / GPU: game: light updates, culling, clear, its own sky 0.080 / 0.020, game: entities 0.210 / 0.150, ...
  other mods, ms CPU / GPU: other mods at the game's stage events 0.120 / 0.050, other mods at the end of the world (AFTER_LEVEL: Veil's lights and others) 0.190 / 0.070
  not accounted for, ms CPU / GPU: before the world (camera, light texture, picking, other mods' frame start) 0.160 / 0.011, between frames (events, sound, server tasks) 0.283 / 0.220
  hand-overs between OpenGL and Vulkan, ms CPU / GPU: total 0.231 / 1.104: frame rays: to Vulkan (OpenGL's signal) 0.040 / 0.000, frame rays: back to OpenGL (OpenGL's wait) 0.010 / 0.002, ...,
     frame rays: OpenGL held for Vulkan (a wait) 0.000 / 0.838, late rays: OpenGL held for Vulkan (a wait) 0.000 / 0.200, ...
  OpenGL held for Vulkan, ms GPU (found after the flush before each wait; the rest is an estimate, on two clocks): rays 0.840, Vulkan's own work 0.700, the rest about 0.140, late rays 0.200, Vulkan's own work 0.160, the rest about 0.040, DLSS ..., presenting 0.000, Vulkan's own work 0.140, the rest not known (OpenGL was seen held for less than Vulkan worked: the clocks disagree here, or the driver held OpenGL elsewhere), taken as 0
  Vulkan's own GPU work, ms a frame (its own queue, beside OpenGL's; not in the GPU total): total 1.900: rays 0.700 (compaction 0.000, structures built 0.020, entities' and parts' structures 0.010, top level 0.040, frame rays 0.560, sun maps 0.070), late rays 0.160, DLSS 0.900, presenting 0.140
  (frames counted 1400; marks out of step 0; GPU readings missing for 0; Vulkan readings too late 0)
```

### What each line means

1. **whole frame**: how many frames the figures are over (and for how many the GPU's readings all came back), the
   frame's CPU time (from one frame's start to the next's, so 1000 divided by it is the frame rate) and its GPU time
   (from the GPU's reaching one frame's start to its reaching the next's). In a frame the GPU holds back the two are
   about equal. "(CPU only)" while the engine is off: vanilla's frame is told on the CPU alone.
2. **by kind**: the totals of each kind of part. The six add up to the first line's totals.
   - *engine*: the engine's own work, each part its own time outside what is separated inside it.
   - *hand-overs between OpenGL and Vulkan*: the calls that hand work and pictures between the APIs (on the CPU), and the
     GPU time OpenGL spends over them, which for a hand-over back is OpenGL waiting for Vulkan.
   - *waits*: time the CPU spends waiting, shown as a wait and never as work.
   - *the game*: the game's own work in a stretch its hooks mark off. A mod that does its work inside that stretch by a
     mixin of its own is in it too: there is no hook to tell them apart.
   - *other mods*: mods' work at points of their own, the game's stage events.
   - *not accounted for*: the two stretches in which the game's and other mods' work cannot be told apart at all.
3. **engine, waits, the game, other mods, not accounted for**: each kind's parts, with their CPU and GPU time. Parts
   that took no time in the frames counted are left out (which changes no total).
4. **hand-overs between OpenGL and Vulkan** (R-V.2): every hand-over, CPU / GPU, and their total.
5. **OpenGL held for Vulkan**: for each Vulkan submission, the GPU time OpenGL's queue was held for it (its waits' own
   stretches and the held time found after the flush before them), Vulkan's own GPU time for the same work, and the
   rest: what the sharing itself costs the GPU (the semaphores, the time from OpenGL's signal to Vulkan's starting, and
   from Vulkan's finishing to OpenGL's going on), with anything else Vulkan's queue was doing first. The two figures are
   read on two clocks, OpenGL's timestamps and Vulkan's, so the rest is "about": an estimate. It is never printed
   negative: where OpenGL was seen held for less than Vulkan's own work took, the line says the rest is not known and is
   taken as 0, since either the clocks disagree or the driver held OpenGL somewhere this does not look.
6. **Vulkan's own GPU work**: each submission's total, with its parts.
7. **the faults**: frames counted since the ledger started; frames whose marks were out of step (a part entered and
   never left, which a failure can cause; non-zero in steady play means a mark is missing); frames counted without their
   GPU; Vulkan readings that came too late to be counted.

### Every part, where it is marked

The game's course (the outermost part, moved on at each hook):

| Part | From | To |
|---|---|---|
| engine: frame start (and reading back this ledger's readings) | the start of the engine's `RenderFrameEvent.Pre` listener | its end; the ledger's reading back is here |
| before the world (camera, light texture, picking, other mods' frame start) | the end of that listener | `LevelRenderer.renderLevel` starts. **Not accounted for**: the game's `renderLevel` set-up and any mod's frame-start listener that runs after the engine's |
| game: light updates, culling, clear, its own sky | `renderLevel` starts | the `AFTER_SKY` stage event (the engine's sky is a part inside it) |
| game: terrain setup, section compiling, its empty solid layer | after `AFTER_SKY` | `AFTER_SOLID_BLOCKS` (the engine's captures and solid pass are parts inside it) |
| game: its empty cutout layers | after `AFTER_SOLID_BLOCKS`, `AFTER_CUTOUT_MIPPED_BLOCKS` | `AFTER_CUTOUT_BLOCKS` |
| game: entities | after `AFTER_CUTOUT_BLOCKS` | `AFTER_ENTITIES` |
| game: block entities | after `AFTER_ENTITIES` | `AFTER_BLOCK_ENTITIES` |
| game: breaking, outline, debug, batches, solid particles | after `AFTER_BLOCK_ENTITIES` | `AFTER_TRANSLUCENT_BLOCKS` (the engine's blended pass is a part inside it) |
| game: lines, tripwire | after `AFTER_TRANSLUCENT_BLOCKS` | `AFTER_TRIPWIRE_BLOCKS` |
| game: particles | after `AFTER_TRIPWIRE_BLOCKS` | `AFTER_PARTICLES` |
| game: clouds and weather | after `AFTER_PARTICLES` | `AFTER_WEATHER` |
| game: world border, debug | after `AFTER_WEATHER` | `renderLevel` returns |
| game: after the world pass | `renderLevel` has returned (after the engine's "after the world") | `AFTER_LEVEL` |
| game: the hand and the screen's overlays | after `AFTER_LEVEL` | `renderItemInHand` returns (in a frame with no hand, to the world's being brought up to size) |
| game: entity outlines, post effects | `renderItemInHand` has returned | the world is brought up to size (`GameRenderer.render`'s `bindWrite`) |
| game: the interface | after that | `RenderFrameEvent.Post` (Aetheris's overlay text is a part inside it) |
| engine: frame end (development scripts) | the engine's `RenderFrameEvent.Post` listener | its end |
| game: other mods' frame end, blit to the window | the end of that listener | `RenderSystem.flipFrame` starts |
| game: window events, queued render calls | `flipFrame` starts | the swap (presenting through Vulkan is a part inside it) |
| OpenGL's buffer swap (the driver's wait for the GPU, vsync) (a wait) | OpenGL is to swap | `flipFrame`'s second poll of events. Absent while Vulkan presents |
| between frames (events, sound, server tasks) | after the swap | the next frame's start. **Not accounted for**: the client's tasks and sound; the frame limiter and the client tick are parts inside it |

Each stage event is listened to first of all listeners and last of all; between the two is **other mods at the game's
stage events** (or, for `AFTER_LEVEL`, **other mods at the end of the world**, where Veil draws its lights).

The engine's parts, each entered and left round an existing call: terrain streaming (`Engine.beginFrame`); render size
and jitter (`worldProjection`); start of the world (`levelStart`); the frame's view and settings (`view()`, which also
starts and stops the tracer when its setting changes); sky, outside its stage; texture colours for the rays; entities
into the ray scene; block entities into the ray scene; creatures' lights; Veil's lights; moving structures (Sable,
Create); Flywheel's frame; solid pass, outside its stages; moving structures and Flywheel into the G-buffer; rays,
outside the tracer (the depth image, the water drawn for mirrored rays, the traced maps, the denoising, everything in
`traceSun` but the tracer's own call); blended pass, outside its stages; late rays, outside the tracer; bloom; after the
world (motion vectors); motion blur's streaks; frame generation, the world's depth; before the hand; the hand (relight,
blur, frame generation); bringing the world up to size, with DLSS (outside its hand-overs), motion blur and frame
generation's frame inside it; Aetheris's overlay text; presenting through Vulkan, outside what is separated.

Every stage the engine already timed (`diag/StageTimings`: the terrain's nineteen, the upscaler's three, motion blur's
three, the exposure meter) is now also a part, "engine stage: <name>", entered and left with its timer.

Inside the tracer (`TracedSun`), each with its own line: waiting for an earlier frame's rays; waiting for an earlier
frame's late rays (waits); letting go of what frames have finished with; recording structures' builds; **placing
structures in the top level** (the instance and table writing for every section, every frame); recording the rays;
submitting the rays; recording the late rays; submitting the late rays.

The hand-overs, each with its own line: frame rays to Vulkan (OpenGL's signal) and back (OpenGL's wait); late rays to
Vulkan and back; DLSS's input to Vulkan and its output back (the device link's two calls); the presented frame: OpenGL
waiting for the last to be read, the copy into the shared image, the hand-over to Vulkan; and for each of the four
submissions, "OpenGL held for Vulkan (a wait)", on the GPU only. The flush that every signal to Vulkan makes
(`Gl46Sharing`'s `glFlush`) is a wait of its own inside whichever hand-over made it: on the CPU, the driver blocks there
while its queue of work is full; on the GPU it keeps only the time no wait of OpenGL's for Vulkan claimed.

The waits, besides those: presenting's wait for a free frame slot, for a swapchain image, and in `vkQueuePresentKHR`
(where FIFO's vertical sync waits); frame generation's wait for a free set and for a set's last work; OpenGL's swap; the
game's frame limiter (`RenderSystem.limitDisplayFPS`).

### What is not separated, and why

- **Before the world** and **between frames**: the game's own work there (its `renderLevel` set-up; its client tasks and
  sound) and every mod's work at the same points have no hook between them. They are the "not accounted for" remainder.
- **The game's parts include any mod working inside them by a mixin of its own** (Flywheel's and Create's instance
  rendering hooked into the game's entity and block entity drawing, Sable's sub-level drawing): the rule is not to add
  mixins into other mods, and the game's own code has no point between their work and its own.
- **A mod listening at a stage event at the very first or very last priority** may run on the other side of the
  ledger's listener, and its work is then shown as the game's; which runs first is the order of registration.
- **The game's own sky** where the engine's is not drawn (the Nether, the End, under lava) is in "game: light updates,
  culling, clear, its own sky": the sky's own start is not a point the engine hooks there.
- **Another view of the world drawn within the frame** (Veil's perspective renderer drawing the world again) passes the
  same hooks again; its time goes to the same parts.
- **GPU idle** cannot be told from GPU work with timestamps: it falls in the part during which the next work was being
  got ready. In a frame the GPU holds back there is little of it.
- **The relighting of what the game draws** is the stage "foreign" (and, for the hand, inside "the hand"); its drawing by
  the game is in the game's parts.

## Where the 1.4 ms of uncounted CPU with rays on probably is

Measured on the card before this: the world pass takes about 2 ms more CPU with only the base tracer on (3.6 against
1.6 ms), of which the tracer's own figures account for about 0.6 ms. From reading the code, before measuring, in order of
likelihood:

1. **The captures for the ray scene.** With a tracer and entity shadows on (or traced reflections), every frame,
   `EntityCapture.update` walks the game's entities to see whether any within 256 blocks has moved, and when one has
   (a squid or a fish in the lake is enough) draws every one of them again through the game's entity renderers into
   the shape writer, on the CPU. `BlockEntityCapture.update` does the like for block entities, on a schedule of ticks,
   over every chunk within 256 blocks; `TextureLooks.frame` runs before them. None of it was timed by anything. Lines:
   "engine: entities into the ray scene", "engine: block entities into the ray scene", "engine: texture colours for the
   rays".
2. **The OpenGL side of the rays, outside the tracer.** With mirrored rays the water is gathered and drawn, depth only,
   for their starts (`gatherTranslucent` and `submit`, over a lake many sections), and gathered again for the late rays;
   the traced maps, the denoising, the bounce and the lamps' passes are issued. And the first OpenGL call to touch a
   shared image after OpenGL was told to wait for Vulkan may be where the driver holds the CPU. Lines: "engine: rays,
   outside the tracer", "engine: late rays, outside the tracer", the stage "lamp shadows".
3. **The flushes at the hand-overs**, should the driver block there: the tracer's "recording and submitting" (0.1 ms)
   included the frame rays' flush, so this is the least likely. Line: "OpenGL's flush at a hand-over to Vulkan".

"Placing structures in the top level" (0.3 ms) has its own line: every section's instance and table entry is written
again every frame, moved or not.

## Taking a clean measurement on the card

The game started with `-Daetheris.devRemote=true` (the ledger then runs for the whole session, overlay or not). Put a
script in `<game directory>/aetheris-dev/`, for example `lake.txt`:

```
set showOverlay false
set dlss true
wait 8
report lake-all-on
wait 3
report lake-all-on-again
set tracedShadows false
wait 8
report lake-rays-off
set tracedShadows true
prop aetheris.wholeFrame off
wait 8
report lake-ledger-off
prop aetheris.wholeFrame on
wait 8
report lake-ledger-on
```

- Keep the overlay hidden: the full report costs about a millisecond a frame to draw (it is its own line, "engine:
  Aetheris's overlay text", if it is shown).
- Wait at least 8 seconds after any change: frames are counted 6 frames late and the figures are of the last 200
  counted, and the stage timers' smoothed figures need a few seconds too. Two reports a few seconds apart show how much
  the figures move.
- Read, in the log, the lines `At the lake-all-on picture: whole frame ...`: the first line for the frame, "by kind" for
  where it goes, then each kind's parts. For R-V.2 read "hand-overs between OpenGL and Vulkan" (each hand-over's CPU and
  GPU, and the total) and "OpenGL held for Vulkan" (the rest beyond Vulkan's own work, an estimate, is what sharing
  costs the GPU). The fault line should read 0 marks out of step and few or no GPU readings missing.
- `prop aetheris.wholeFrame off` stops the ledger: the report then says it is not being told, and the frame's median
  (the line `frame N ms median; world pass ...`) with it off against with it on is what measuring costs.

## Tests

`diag/FrameLedgerTest` (14 tests, on a made-up CPU clock and the fake device's made-up GPU clock): the parts add up to
the frame exactly on both clocks and a nested part is counted once; a GPU reading held back for frames is taken for the
frame it measured (frame k's work is k ms, so a reading given to the wrong frame shows); frames whose readings never came
are counted on the CPU alone and said to be; Vulkan's readings go to the frame they were submitted in and too-late ones
are counted; marks out of step are counted and the frame still adds up; a frame with more marks than readings is left
out of the GPU's figures only; the figures are of the last 200 frames; the report's text; the CPU-only report; nothing is
timed or made while nobody looks, and what was made goes when the overlay closes; the engine's device closing takes the
readings with it; a stage timed inside a part is a part of its own; the time held round a flush goes to the first wait
for Vulkan after it, before another flush, a flush no wait follows keeps it, and the frame still adds up (RT26); what
sharing costs beyond Vulkan's own work is an estimate and never negative.

## What remains unseparable in the time OpenGL is held

- **A wait that shares a batch with another.** Two of OpenGL's waits for Vulkan with no flush between them are held
  from the same batch start; the held time goes to the first. The presented frame's wait (for the last frame's image to
  be read) comes after DLSS's or the late rays' in the same batch, and so shows nothing held of its own; it is almost
  always over long before, which the presenting line's Vulkan-only figure bears out.
- **A batch the driver starts by itself.** Should the driver end a batch of its own accord (its buffer full) between
  the engine's flush and the wait, the held time falls in whatever stretch follows that boundary, which no mark can find.
  It then stays with that part, and the hand-over's "held" reads low, and its rest "not known".
- **GPU idle at the flush.** Were the GPU to run out of OpenGL's work right at the flush, the idle stretch would be in
  the held time too. In a frame the GPU holds back, as at 4K, there is next to none.
- **The rest itself**: latency through the semaphores, and any work queued ahead on Vulkan's queue, cannot be told
  apart; and the two clocks are only taken to agree.

## Not verified

Nothing here has been seen running: it was written without the game. In particular, on the card:

- (found false on the card, and put right: RT26 above) that an OpenGL timestamp issued just after `glWaitSemaphoreEXT`
  is written only once the wait is over. That the driver holds OpenGL's queue from the flush before the wait is read from
  the card's figures, not from a driver document;
- that a Vulkan timestamp at `VK_PIPELINE_STAGE_ALL_COMMANDS_BIT` at the start of a submission is written after the
  submission's semaphore wait (if it were written before, Vulkan's own work would include waiting for OpenGL, and "the
  rest" of a hand-over would read smaller than it is, never larger);
- that the new mixin injections (the `flipFrame` head, its second `pollEvents`, `limitDisplayFPS`) apply: they are not
  required, so if one does not, the game starts as before and that stretch stays in the part before it;
- the ledger's own cost, which the steps above measure.
