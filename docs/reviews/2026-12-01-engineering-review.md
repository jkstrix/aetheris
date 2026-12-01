# Engineering review, 2026-12-01

A read-only audit of the whole engine: correctness, CPU, GPU, Vulkan, ray tracing, memory, long view distances,
shaders, picture quality and technical debt. No code was changed and nothing was run: no build, no tests, no game, no
validation layers. Every millisecond and megabyte below is either quoted from `docs/open-items.md` or the phase notes
(and says so) or is reasoned from the code and marked as an estimate. Nothing here is a new measurement.

Java paths are under `src/main/java/com/comedymonkey/aetheris/`, shaders under
`src/main/resources/assets/aetheris/shaders/`. Each entry's **Open item** line gives the id in `docs/open-items.md` it
is the same as or touches; the table at the end of this summary lists them the other way round.

## How it was done, and how far to trust it

The code (about 61,000 lines of Java, 9,000 of shaders and the native bridge) was split into eight parts, each read by
its own reviewer against one brief: the ray tracing core, the lamps, the Vulkan and OpenGL devices with sharing,
presenting and DLSS, the near terrain and engine core, far terrain, the game and mod integration, the shaders, and the
build, tests and structure. Their findings were then merged, duplicates removed (five), and ordered here by value
within each category. 128 entries remain. Ids keep the reviewer's prefix (RT-A, LMP, VK, TR, FAR, INT, SH, TD).

- Each entry ends with **Confidence**: "Verified in code" means the behaviour was read in the code at the lines
  given; "Suspected" means the mechanism is there but the effect was not proven. Gains are estimates even where the
  mechanism is verified.
- Four of the most serious claims were read again against the code by the assembler and hold: VK1, VK8, TR1, FAR1
  (and the walk in TR3). The rest were not read a second time.
- The build-and-structure reviewer covered most main sources by search and outline, not line by line. What each
  reviewer did not get to is in Appendix C.
- The working tree was being edited by another session during the audit (`integration/PortalCrossing.java`,
  `mixin/ReceivingLevelScreenMixin.java`, `docs/open-items.md`), so line numbers in those may have moved.

## The verdict in short

The engine is in good order. The reviewers looked for broken Vulkan rules in structure building, compaction, lifetime,
the hand-over between the two APIs, the swapchain, the pacing thread and the downloads, and found none they could
prove (Appendix A lists what was checked and found sound). Culling, the hand-over and the frame's order have little
left in them. What is left falls into five groups.

**1. Faults worth curing before anything else (all Low difficulty by the reviewers' reckoning):**

| Id | What | Shows as |
|---|---|---|
| VK1 | With DLSS on, a Vulkan command buffer is allocated every frame and freed only at a resize or close | Memory of the process growing all session; 720,000 buffers an hour at 200 fps |
| VK8 | Windows handles of shared images and semaphores are closed only when the device closes | Video memory stranded at each resize or change of render scale or DLSS mode (about 300 MB a time at native, by the formats) |
| TR1 | A mesh begun before a section became all air can be stored after it | Ghost blocks, in the picture and in the ray scene, until the section next changes |
| FAR1 | The client stores any tile a server sends, asked for or not | A faulty or hostile server can fill the player's disk |
| INT-2 | The three 60,000-quad limits fail silently and not nearest first | Entities with no shadow of either kind, and CPU cost that grows past the limit |
| SH1 | Non-repeating noise is fed a place wrapped at 1024 blocks | Far terrain's grain, water's wind, the haze and lava all change in one frame at each 1024-block line |

**2. Frame time, where it is still to be had.** The worst case is still the lamps' rays. Without changing the picture:
LMP5 (the block grids are still made every frame for a walk that is off), LMP11 (one texel of a lamp's picture chosen
by weight where four are read), LMP12 and LMP14 (per-lamp set-up at every pixel), SH10 with SH5 (the clouds' pattern
baked once), SH4 (a screen walk whose answer is overwritten), RT-A3 (the sun's maps traced when stale, not every
frame). With a small change of picture, for the quality slider (O7): LMP4 (lamps the lighting does not read asked at
one pixel in four: 1.0 to 1.8 ms in the street by estimate), LMP6 (a new rule for Faint Lamp Rays, which answers
RT30), RT-A5 (settled sun shadows asked less often), LMP8 (resampled light selection, the largest and the riskiest).
The estimates are per scene and are not to be added together.

**3. Spikes while moving.** TR3 (every announced section walks every section waiting at the world's edge: tens of
milliseconds per chunk of travel at 32 chunks, by estimate), TR5 (no time limit on taking meshes in), FAR13 and FAR14
(unchanged tiles treated as changed, and patches meshed again for each arriving tile), INT-4 and INT-5 (captures with
no bound). These are what a long view distance and fast flight meet first.

**4. Memory.** About 380 MB of frame-sized targets made whatever is switched on (TR9), 128 MB of far shadow map kept
while rays answer for it (FAR10), about 84 MB of far-terrain vertices the rays do not read (RT-A7), up to 100 MB of
build memory held for good (RT-A8).

**5. Risk that is not in the code.** There is still no remote: the only copy of the work is one disk (TD5, H1). The
release path is unproven and ray tracing cannot start from a built jar (TD6, B1); shipping SPIR-V compiled at build
time would close B1 without shipping shaderc (VK12). About 1,480 of `LampKeeping.java`'s 3,109 lines are the dead code
RT30 names (LMP16).

## Findings against open items

Status is as `docs/open-items.md` stood on 2026-12-01. A ticked item appears where a finding is about what it left
over or records.

| Open item | Status | Findings |
|---|---|---|
| B1 | open | TD6, TD8, VK12 |
| B7 | ticked | INT-2 |
| E3 | ticked | TR12 |
| E7 | open | TR14 |
| E10 | ticked | TR13, TD16, VK10, VK11 |
| FG1 | open | TR2 |
| FG5 | open | FAR3, FAR5, FAR13 |
| FR1 | ticked | FAR8, FAR19 |
| FR2 | open | FAR10 |
| FR4 | open | FAR16 |
| FR5 | ticked | FAR17 |
| FS1 | open | TD10 |
| FS6 | open | FAR1, FAR15 |
| FS7 | open | FAR1, TD13, FAR18 |
| FT1 | open | FAR12, FAR13 |
| FT4 | open | FAR2 |
| FT6 | open | FAR6, FAR13 |
| H1 | open | TD5 |
| O4 | open | FAR9 |
| O6 | open | FAR9 |
| O7 | open | TR5, LMP4, LMP8, LMP6, RT-A5, RT-A4, FAR16, SH9, SH15, RT-A11, SH19, SH21, VK9, INT-14 |
| O9 | ticked | INT-11 |
| R-9.1 | open | INT-1 |
| R-9.2 | open | INT-1 |
| R-V.2 | ticked | VK5 |
| R-V.5 | open | TD6, TD15, VK13 |
| R-V.6 | open | VK2, VK3, TD6, VK12, TD14 |
| RT1 | ticked | LMP3, RT-A3 |
| RT2 | ticked | RT-A3 |
| RT8 | ticked | RT-A4, FAR10, RT-A7, FAR16 |
| RT9 | ticked | RT-A2, RT-A9 |
| RT16 | ticked | VK6, VK7, VK8, VK9, TD7 |
| RT21 | ticked | VK5 |
| RT22 | ticked | INT-5, INT-4 |
| RT25 | ticked | RT-A2, RT-A9 |
| RT26 | ticked | VK5 |
| RT28 | ticked | LMP3, LMP4, LMP9, LMP11, LMP12, RT-A10 |
| RT29 | ticked | LMP15 |
| RT30 | open | FAR8, TD3, LMP4, LMP6, LMP5, LMP16, TD10, TD9, VK12, TR13, FAR19 |

Each entry below has: title, files, open item, description, reasoning, expected impact, estimated gain, difficulty,
risk and confidence.


---

# Category 1: Correctness Issues

Ordered by how much harm each can do. The first six are in the summary's table.

### VK1. With DLSS on, one Vulkan command buffer is allocated every frame and never freed
- **Files:** `gfx/vk/VulkanDevice.java:1680-1703` (`beginBatch`, `endBatch`), `:2306-2320` (`beginCommands` allocates), `:2327-2343` (`submitCommands`, `submitted.add` at 2338), `:2274-2284` (`waitIdle`, the only place they are freed besides `close`); `gfx/vk/SharedDevices.java:73-82`; `integration/DlssUpscaling.java:206-224`
- **Open item:** none
- **Description:** Each frame DLSS runs, `SharedDevices.toSecond` calls `beginBatch`, which allocates a fresh command buffer from the device's pool, and `toDrawing` calls `endBatch(toOpenGl)`, which submits it without waiting and puts it on the list `submitted`. That list is emptied only by `waitIdle()` and `close()`. Nothing in the steady frame calls `waitIdle` on the shared device (its callers are resize, starting and stopping frame generation, making a feature, and closing), so the list and the pool grow by one command buffer a frame for as long as the window keeps its size.
- **Reasoning:** At 200 frames a second that is 720,000 command buffers an hour, each holding a recorded DLSS evaluation, in the driver's pool memory and as Java objects. The pool is created with per-buffer reset, so the driver cannot give the memory back until each is freed. The next `waitIdle` (a resize, say) then frees them one call at a time on the render thread.
- **Expected impact:** Native memory of the game process grows steadily while DLSS is on; a long session ends in a slow-down or an out-of-memory failure, and the first resize after a long session hitches. Any scene, DLSS on.
- **Estimated gain:** Not measured. Java side about 35 MB an hour at 200 fps; the driver's side depends on its per-buffer footprint and is likely far more (kilobytes each: gigabytes an hour).
- **Difficulty:** Low (a small ring of batch command buffers, each with a fence, reset when its fence has signalled, as `VulkanPresenter` and `TracedSun` already do for their own).
- **Risk:** Low
- **Confidence:** Verified in code (the growth); the size is an estimate.

### TR1. A mesh begun before a section was emptied can land after it, and stays
- **Files:** `terrain/TerrainStreamer.java:612-623`, `terrain/TerrainStreamer.java:399`, `integration/terrain/McTerrainSource.java:79-81`
- **Open item:** none
- **Description:** A section's mesh is stored only if its ticket is the latest in `scheduled`. A ticket is given only when a copy is READY (`:622-623`). When the copy comes back EMPTY (the section is now all air: `createRegion` gives null), the old mesh is released (`:618-620`) but no new ticket is written. A job already in flight for that section, begun while it still had blocks, then passes the test at `:399` (its ticket is still the latest) and its mesh is stored. Nothing marks the section dirty again, so the old geometry stays until the section next changes or its chunk unloads. (The WAITING case has the same shape but is harmless: an old mesh is better than none there.)
- **Reasoning:** It is the one path the cure for the earlier review's C2 did not cover. It needs two changes to one section closer together than the meshing latency, the second leaving it all air: leaves decaying, a fluid draining, an explosion in a nearly empty section. Latency is a few frames when idle, but well over a game tick while the world is streaming (the in-flight limit full, or the ring full).
- **Expected impact:** Ghost blocks (drawn, shadow-casting and in the ray scene, since the listener tells the tracer) where there are none, until the section changes again. Rare; most likely while flying or just after joining.
- **Estimated gain:** n/a
- **Difficulty:** Low (give the EMPTY case a ticket of its own, as READY has; one more case for `TerrainTest`)
- **Risk:** Low
- **Confidence:** Verified in code

### FAR1. The client stores any tile a server sends, asked for or not
- **Files:** integration/far/net/FarClientLink.java:441-450, integration/far/net/FarClientLink.java:476-497, far/store/FarStore.java:597-609, far/store/RegionFile.java:64, far/store/RegionFile.java:346-352, far/store/FarTileCodec.java:56-57
- **Open item:** none (FS6 and FS7 are the nearest)
- **Description:** `take` decodes each tile and hands it to the cache after one test, that its key fits the protocol's
  thirty bits (`:485`). It does not ask whether the key is one the client requested or is subscribed to (`subscribed`,
  `unanswered` are only tidied, `:488`), nor whether it is near the player, nor what its level is. Each new region a
  tile falls in becomes a file with a 32,832-byte table of slots written at once (`RegionFile.DATA_START`), and a
  `RegionFile` object kept for the life of the store. The codec's own note says the stamp "cannot be checked here:
  whoever takes tiles from a network must not let a sender claim a time in the future"; `take` does not check the stamp
  or the kind either.
- **Reasoning:** A tile of a few dozen bytes whose key lies in a region of its own costs the client about 33 KB of disk
  and a file handle's worth of bookkeeping: some hundreds of times what was sent. A server that is hostile, or merely
  wrong, can fill the player's disk at the rate the client decodes, and every one of those tiles is then reduced into
  eight coarser levels, each in a file of its own. The cache is filed under the server's address, so what is spoiled is
  that server's folder, but the disk is the player's. A tile stamped far in the future and of the highest kind can never
  be replaced by a true one (`FarTile.replaces`).
- **Expected impact:** Correctness and safety on servers the player does not run. Nothing in singleplayer.
- **Estimated gain:** n/a
- **Difficulty:** Low (accept a tile only if its key is in `subscribed` or `unanswered`; hold the stamp to no later than the client's own world time plus a margin)
- **Risk:** Low
- **Confidence:** Verified in code

### INT-2. The three 60,000-quad limits fail silently, in an order that is not nearest first, and past the entities' limit every left-out entity is drawn again every frame with no shadow of either kind
- **Files:** `integration/EntityCapture.java:48, 158-160, 197-222, 243-252`, `integration/ReusedShapes.java:133-135, 187, 282`, `integration/ShapeWriter.java:382-391`, `integration/BlockEntityCapture.java:48, 131-162, 206-209`, `terrain/ShapeCapture.java:49, 148-158`, `compat/flywheel/GbufferDrawManager.java:301-313`
- **Open item:** none (B7 notes the limit as "not measured")
- **Description:** (a) Entities are written in the order of `level.entitiesForRendering()`, the game's own list, not by distance; when `ShapeWriter` is full the rest are dropped (`write`, line 388). `EntityCapture` never looks at `WRITER.full()` and logs nothing (the block entities' capture logs once). (b) `givenThisFrame` (the test `EntityRenderDispatcherMixin` uses to leave out the game's round shadow) is by reach alone, so an entity whose quads were dropped has no traced shadow and no round one. (c) `ReusedShapes.drawn` marks such an entity `cutOff`; `atHand` is then false, so `reuse` and `reuseMoved` both say "must draw" at every capture, budget or not: each entity past the limit goes through the game's renderer every frame anything in reach moves, and all of its quads are thrown away, after `ShapeWriter.write` has already worked out each quad's texture mean (line 382 comes before the limit test at 388). (d) Block entities are scanned from the chunk at the lowest x and z upward, so past their limit those in the +x/+z quarter are the ones dropped, however near. (e) Flywheel's parts past the limit are refused by `reserve`, the instancer is marked `notCaptured` and asks again every frame, and nothing is logged.
- **Reasoning:** The limit is "about four hundred creatures' worth". A mob farm, an animal pen or a busy server spawn inside sixteen chunks passes it. The result is wrong (a creature beside the player without any shadow while far ones have theirs) and slow at the same moment.
- **Expected impact:** In a scene with more than about 400 creatures within 256 blocks: missing shadows chosen by list order, and CPU that grows with every creature past the limit. Nothing below the limit.
- **Estimated gain:** By the figures in RT22 (1.31 ms for 83 entities all drawn, so about 16 microseconds an entity): roughly 1.6 ms of CPU a frame for each 100 entities past the limit, which would be saved. Not measured in such a scene.
- **Difficulty:** Medium (order by distance before writing; stop drawing at the limit; make `givenThisFrame` false for what was not written; log once; the same for the other two)
- **Risk:** Low (changes nothing below the limit)
- **Confidence:** Verified in code

### SH1. Far terrain's grain, water's wind, the haze and lava re-roll when the camera crosses a 1024-block line
- **Files:** far/terrain.frag:184-191, 216; lib/water.glsl:11-13, 66-72, 79-86; terrain/forward.frag:228-229; terrain/resolve.frag:348-349; sky/volumetric.frag:53-55, 383; lib/look.glsl:148, 293-295; lib/lava.glsl:40-56; lib/glass.glsl:14, 30-31; (for contrast, done properly: lib/clouds.glsl:18-24, 31-33)
- **Open item:** none (the remainder of C7 in docs/reviews/2026-11-29-correctness.md; the fixes note cured only its 180-second half and the clouds)
- **Description:** These effects take a place in the world as `(uCameraBlock & 1023) + fraction + position` (4095 for the mist) and feed it to lattice noise whose hash is not periodic. The wave trains were designed to repeat over 1024 blocks and do; the noise does not. When the camera's block crosses a multiple of 1024 in x or z, the argument of every such noise jumps by 1024 times its scale, which is a whole number of cells for none of them that matter (1024/29, 1024/9, 1024/37, 1024 x 0.35, 4096/110 are not whole), and for far terrain the hash input simply moves by 1024 cells. So in one frame: every block of far terrain takes a new shade (foliage up to about +-17% a block, far/terrain.frag:217), every lake's wind patches and lanes are replaced, the caustics' pattern changes (the trains are read at 1.7 and 1.1 times the place, where 1024 is no longer a whole number of waves), the haze drifts that scale the light shafts by 0.45 to 2.65 are replaced, lava's convection and plates change, and joined glass redeals which blocks keep their streaks. The clouds had the same fault and were cured by making the lattice periodic (`mod(cell, period)`).
- **Reasoning:** The engine is built for very long travel and view distances; at flying speed a 1024 line is crossed every 20 to 40 seconds, and far terrain fills much of the frame when it happens. A whole-landscape change of texture in a single frame is exactly the kind of pop the dissolves elsewhere were built to avoid.
- **Expected impact:** A one-frame change of far terrain's grain, of water's ruffled patches and of the shafts' strength each time the camera crosses x or z = 1024k (4096k for the mist). Cure: take each lattice's cell number in whole numbers from the camera's true block (as far/quad.glsl:63-65 already does for positions) and hash the cell wrapped by a power of two, or wrap the cell by the period as lib/clouds.glsl does. Away from today's seam lines the patterns keep their character; they are not the same numbers place for place (they are not today either, on the two sides of a line). The Nether portal's frame (lib/rift.glsl:135) and the End portal (lib/endvoid.glsl:40, 144) use the same wrap and have the same pop, seen only when a line is crossed in sight of a portal; they are approved and should be left as they are.
- **Estimated gain:** n/a (correctness)
- **Difficulty:** Low to Medium (eight call sites; lava is an approved look, so its change should be checked by eye)
- **Risk:** Low
- **Confidence:** Verified in code (the arithmetic); not seen in the game

### FAR3. A chunk the server cannot capture at the moment it is saved is never captured
- **Files:** integration/far/server/FarServer.java:318-343, integration/far/gen/FarGenServer.java:37, integration/far/gen/FarGenServer.java:66-75, integration/far/gen/FarGenServer.java:132-135, integration/far/capture/ChunkCapture.java:190-197
- **Open item:** FG5
- **Description:** `FarServer.capture` calls the capture and throws its answer away (`:337`). The capture answers false,
  and does nothing, when 64 chunks are already waiting (`WAITING_LIMIT`), when the chunk's light is not yet worked out,
  and always once `ServerStoppingEvent` has set `capture` to null (`FarGenServer.java:66-75`), which is before the game
  writes its chunks out for the last time. A chunk loaded later is captured only if the store has no tile for it or a
  rough one (`:334`).
- **Reasoning:** So a change that reaches the disk in a burst of saves (the save the game makes on pausing a
  singleplayer world, a `/save-all`, the save on quitting) is in the world and not in far terrain, and stays so until
  that chunk is changed again: the tile already held is "generated" or "seen", so loading the chunk does not look
  again. The client has the cure already: `DirtyChunks` keeps what was refused and offers it again. FG5 asks for that
  list on the server for another reason (to stop capturing on every save); the same list closes this hole, if a
  refused chunk is put back on it and the list is emptied before the workers are closed.
- **Expected impact:** A building finished just before quitting can be missing from far terrain, or shown as it was,
  the next session.
- **Estimated gain:** n/a
- **Difficulty:** Medium (it is FG5's work)
- **Risk:** Low
- **Confidence:** Verified in code for the dropped answer and the order at stopping; Suspected for how often a burst of saves passes 64 waiting

### FAR2. Nothing stops two games opening one far-terrain folder, and two clients on one server do share one
- **Files:** far/store/RegionFile.java:327, far/store/FarStore.java:183, far/store/FarStore.java:246-249, integration/far/net/client/FarClientNet.java:161, integration/far/net/client/FarClientNet.java:178-180, integration/far/net/FarWorldIdentity.java:32-39, far/store/RegionFile.java:423-428
- **Open item:** FT4
- **Description:** FT4 stands. The table of open stores (`OPEN`) is per process, and a region file is opened with no
  lock. A client's cache of a server is filed under the game directory, the server's address and the world's id, with
  nothing of the player in the path: two game windows started from one game directory and joined to the same server
  (two accounts, a LAN test) open the very same files. Each keeps its own map of free sectors in memory
  (`RegionFile.taken`), so each writes records over sectors the other believes are its own.
- **Reasoning:** The damage is caught, not prevented: a record must carry its own coordinates and pass its checksum, so
  what is overwritten reads as missing and is asked for or captured again. But while both run, each keeps destroying
  the other's tiles, and the slots each holds in memory go stale without either knowing. A lock file in the folder,
  taken with `FileChannel.tryLock` when the store starts and held until it closes, turns this into "the second game
  uses no cache", which is safe. The world's own save is protected by the game's `session.lock`; the client caches
  are where this can really happen.
- **Expected impact:** Lost and endlessly re-fetched far terrain when two clients share a game directory.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### VK2. The Vulkan card is chosen as "the first discrete one", not as the card the OpenGL context is on
- **Files:** `gfx/vk/VulkanDevice.java:2431-2449` (`discreteDevice`), `gfx/vk/VulkanProbe.java:131-144`, `gfx/vk/Dlss.java:247`, `gfx/gl46/Gl46Sharing.java:422-427`
- **Open item:** R-V.6 (shipping outside this machine)
- **Description:** Every Vulkan device is made on the first physical device of type "discrete", or the first listed when there is none. Nothing compares it with the adapter the game's OpenGL context runs on. OpenGL offers the identifiers for exactly this (`GL_DEVICE_UUID_EXT`, `GL_DRIVER_UUID_EXT`, and on Windows `GL_DEVICE_LUID_EXT` from the memory-object extensions), and Vulkan the same in `VkPhysicalDeviceIDProperties`.
- **Reasoning:** Memory and semaphore handles can only be imported by the same card and driver. On a laptop where the game runs on the integrated card, or a desktop with two discrete cards, the two differ. The imports in `Gl46Sharing` check no OpenGL error, so the failure would show as empty or garbage pictures rather than a refusal. `CrossApiCheck` would report the fault in the log, but ray tracing, DLSS and presenting do not consult its result before starting.
- **Expected impact:** None on the owner's machine. On a two-card machine: ray tracing, DLSS and Vulkan presenting broken or black, with no clear message.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (no match is made); the failure mode on a second card is Suspected, not seen.

### VK3. The device enables no core features, and the tracer's shader needs one; there is no way to run the validation layers from the mod
- **Files:** `gfx/vk/VulkanDevice.java:981-1014` (`createDevice`: no `pEnabledFeatures`, an empty `VkPhysicalDeviceFeatures2`), `:2406-2428` (`createInstance`: no layers, no debug messenger), `gfx/vk/TracedSun.java:2692` (`layout(... rg32ui) uniform writeonly uimage2D lamps`), `:220`; by the letter also `gfx/vk/VulkanDevice.java:2345-2357`, `gfx/vk/VulkanPresenter.java:822-835`
- **Open item:** R-V.6
- **Description:** The device is created with only buffer device address, acceleration structures and ray queries switched on. The frame's ray shader declares a storage image of format `rg32ui`, which SPIR-V puts under the capability StorageImageExtendedFormats and Vulkan under the feature `shaderStorageImageExtendedFormats`. The feature is never asked for, so the validation layers would refuse the shader module. NVIDIA's driver does not enforce it, which is why it works. Separately, and only by the letter of the specification: images and buffers shared with OpenGL change hands with no queue-family transfer to and from `VK_QUEUE_FAMILY_EXTERNAL` (every barrier uses `VK_QUEUE_FAMILY_IGNORED`); the layers do not check this and NVIDIA's own OpenGL interop samples do the same.
- **Reasoning:** An unenabled feature is undefined behaviour that a different driver, or a later NVIDIA one, may start enforcing. More to the point, nothing in the mod can switch the layers on, so faults of this kind are found only by reading. The layers can be forced from outside today with the environment variable `VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation` on a dev run.
- **Expected impact:** None on the card it was built on. A possible failure to build the ray pipeline on another vendor's driver.
- **Estimated gain:** n/a
- **Difficulty:** Low (ask the card whether it has the feature and enable it; a dev switch for the layer and a messenger into the game's log)
- **Risk:** Low
- **Confidence:** Verified in code (the feature is not enabled and the shader uses the format); what the layers print was not run.

### VK4. After a Vulkan failure, letting go of things throws part of the way through
- **Files:** `gfx/vk/VulkanDevice.java:2274-2290` (`waitIdle` checks the result and throws), `:1289-1293`, `:2078-2081`; `gfx/vk/VulkanResources.java:62-69`; `integration/DlssUpscaling.java:251-266`, `:278-295`; `gfx/vk/DeviceShare.java:196-210`; `gfx/vk/Dlss.java:459-465`; `native/aetheris_dlss.cpp:322-324`, `:499-506`
- **Open item:** none
- **Description:** Closing a shared image, a shared semaphore or a DLSS feature first calls `waitIdle`, which throws on any result but success, device loss included. `Entry.release` marks the object released before running its release, so the throw leaves the image and its memory undestroyed and unlisted. In `DlssUpscaling.close` and `letGo` the first throw (from `releaseSized`) skips closing the OpenGL textures, the link and DLSS. The device share then shuts NGX down first and closes the device second; the device's own sweep releases any DLSS or frame generation feature still open by calling NGX after NGX has been shut down.
- **Reasoning:** Only reached once something has already gone wrong, and a real GPU reset usually takes the OpenGL context with it. But a Vulkan-only error (NGX refusing mid-run, a timeout) takes the same path, and a call into NVIDIA's library after its shutdown is a possible native crash where a clean fall-back to the engine's own upscaler was intended. `TracedSun.waitForAll` already shows the pattern wanted: no throw while closing.
- **Expected impact:** A fall-back that should be quiet can become a crash or a leak. Rare.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (the order and the throws); the crash is Suspected.

### INT-3. One renderer that throws switches the capture off for every entity (or block entity) for the session, and other mods' renderers are run outside the pass they were written for
- **Files:** `integration/EntityCapture.java:58, 171, 240-268`, `integration/BlockEntityCapture.java:70, 113, 153-161, 166-198`
- **Open item:** none
- **Description:** Both captures put every entity and block entity in reach through the game's own renderer with a `MultiBufferSource` of the engine's (a lambda, not the game's `BufferSource`). Any `RuntimeException` sets a static `failed`, never cleared: "entities cast no traced shadows this session". A renderer that casts its buffer source to `MultiBufferSource.BufferSource` (to call `endBatch`), or reads state only set up in the game's own pass, throws a `ClassCastException` or `NullPointerException` there, and one such type takes the feature away from all. Separately, each near entity's renderer now runs twice a frame (once here, once by the game), from a pose relative to a 64-block anchor and not to the camera.
- **Reasoning:** In a large pack one misbehaving renderer is likely, and the remedy here is all or nothing. Suspected, not proven from the code read: a renderer that draws by itself (its own buffers, direct calls) would draw into the frame at the anchor's place during the capture; and renderers that advance something each time they are called (animation libraries, particles made in `render`) do so twice.
- **Expected impact:** With such a mod: every creature loses its traced shadow and its reflection for the session (the game's round shadows come back, so nothing is left bare). Without one: none.
- **Estimated gain:** n/a
- **Difficulty:** Low to Medium (remember the failing entity type or renderer class and leave only that one out; catch round each thing, not round the loop; log which)
- **Risk:** Low
- **Confidence:** Verified in code for the all-or-nothing switch; the side effects Suspected

### INT-1. The Flywheel backend extends Flywheel's internal classes, with no version pin and no guard where Flywheel calls it
- **Files:** `compat/flywheel/AetherisBackend.java:38-49`, `compat/flywheel/GbufferDrawManager.java:65-93, 458-477`, `compat/flywheel/GbufferEngine.java:40-60`, `compat/flywheel/CullingInstancer.java:34, 129-131`, `compat/flywheel/GbufferPrograms.java:99-102`, `integration/FlywheelFeed.java:26-36`, `src/main/templates/META-INF/neoforge.mods.toml:15-27`, `compat/veil/VeilSizes.java:33, 42`
- **Open item:** R-9.1, R-9.2 (Veil's internal paths); otherwise none
- **Description:** The backend subclasses Flywheel's implementation classes, not its API: `EngineImpl`, `DrawManager`, `InstancedInstancer` (reading its `changed` and `instances` fields), and uses `InstancedDraw`, `MeshPool`, `InstancedLight`, `OitFramebuffer`, `TextureBuffer`, `AbstractInstancer.Recreate`, and `PipelineCompiler.create` by reflection. The comments say "written against Flywheel 1.0.6". Nothing holds the installed Flywheel to that version: `neoforge.mods.toml` declares only neoforge and minecraft, and `supported()` asks nothing about the version. `FlywheelFeed` catches `LinkageError` round `register()`, `frame()` and `shapeFromFlywheel()`, but the engine factory registered at line 40 (`level -> new GbufferEngine(level, new GbufferDrawManager(...))`) and every overridden method (`render`, `renderCrumbling`, `create`, `initialize`, `updateBuffer`, `delete`) are called by Flywheel itself, outside those catches. `GbufferEngine` catches `RuntimeException | LinkageError` only inside its own G-buffer path. The same pattern, smaller, in Veil: `VeilSizes` calls `VeilRenderSystem.resize` (marked internal by Veil) and `getDynamicBufferManger().setEnabled(false)`.
- **Reasoning:** Internal classes change in patch releases. With a Flywheel whose `EngineImpl` constructor, `DrawManager` fields or `InstancedDraw` signature differ, the first failure is a `NoSuchMethodError` or `NoSuchFieldError` thrown inside Flywheel's own call (when it makes the engine for a world, or in its frame), where nothing of Aetheris catches it. Because the backend registers with priority 1500 it is the one chosen by default whenever the engine draws.
- **Expected impact:** Suspected: a crash on entering a world, or in the first frame with a Flywheel visual, with any Flywheel other than 1.0.6 while the engine is on (whether Flywheel itself catches a throwing engine factory was not read). No effect with the pinned versions.
- **Estimated gain:** n/a (robustness)
- **Difficulty:** Low (declare optional dependencies with the tested version ranges in `neoforge.mods.toml`, and have `supported()` answer false outside them; wrap the factory so a link failure falls back to Flywheel's own instancing engine); Medium to check every needed member once at registration
- **Risk:** Low
- **Confidence:** Verified in code that there is no pin and no guard at those call sites; the crash itself Suspected

### FAR4. A patch's quads for the ray scene can be replaced by older ones
- **Files:** far/render/FarTerrainRenderer.java:169, far/render/FarTerrainRenderer.java:541-548, far/render/FarTerrainRenderer.java:820-839, far/render/FarTerrainRenderer.java:892-899
- **Open item:** none
- **Description:** A job's result carries the patch's version (`Result.version`), and nothing reads it. A job for the
  ray scene alone is started for a patch that is drawn and not yet in the tracer (`:892-899`); if a tile of that patch
  then changes, an ordinary job is started beside it. Whichever finishes last is what the tracer keeps (`giveRays`),
  and if that is the ray-only job, the tracer holds quads made from the older tiles while the picture shows the newer.
- **Reasoning:** The two jobs do the same work on the same pool, so the older usually finishes first and the fault is
  rare; when it happens, far terrain's traced shadow and its reflection disagree with what is drawn for that patch
  until the patch is next meshed. Comparing the result's version with the patch's before `giveRays` closes it.
- **Expected impact:** A rare, lasting mismatch between a far hill and its traced shadow while terrain is arriving.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code that the version is not compared; Suspected that the order ever inverts in play

### TR2. The tracer's copy of the block atlas is not taken again when the game re-stitches the atlas
- **Files:** `terrain/TerrainRenderer.java:2282-2290`, `terrain/TerrainRenderer.java:3374-3387`, `terrain/TerrainRenderer.java:1683-1694`
- **Open item:** none (FG1 is the same event for far tiles)
- **Description:** `traceSun` reads the atlas back and gives it to the tracer when the imported texture object, or its width or height, differs from last time. `texture(handle, true)` imports only when the handle changes, and the wrapper's size is read once at import. The game keeps the block atlas's texture identifier across a resource reload and re-allocates its storage, so after a pack change the handle is the same, the cached wrapper is the same object with its old size, and none of the three tests fires. `setPbrAtlases`, which does notice a re-stitch (its version goes up), resets neither `atlasHandle` nor `tracerAtlas`. The only reload listener is `TextureLooks.forget()`.
- **Reasoning:** Rays test leaves, plants and other cutout quads against that copy, at atlas coordinates from the new meshes (all sections are re-meshed on reload). A changed layout puts those coordinates on other textures.
- **Expected impact:** After changing resource packs with ray tracing on: wrong holes in traced shadows of cutout geometry until ray tracing or the engine is switched off and on. That the identifier is kept is from knowledge of the game, not from this repository, hence Suspected.
- **Estimated gain:** n/a
- **Difficulty:** Low (forget the imported atlas and `tracerAtlas` when the PBR version changes)
- **Risk:** Low
- **Confidence:** Suspected

### SH2. The lighting pass darkens ambient light by a face direction taken from depth differences, which is wrong along every outline
- **Files:** terrain/resolve.frag:181-186; lib/lighting.glsl:951-952, 165, 182, 410; foreign/light.frag:53-58, 86 (the guards this pass lacks)
- **Open item:** none
- **Description:** resolve.frag works out `faceNormal` as the cross product of the position's screen derivatives and says in its comment that it is "used only to nudge the shadow lookup". It is also what `surfaceLight` compares the stored normal with: `tilted = max(dot(normal, faceNormal), 0.3)` and the light from all round is multiplied by `mix(1, tilted squared, 0.7)`. On a pixel whose 2x2 block straddles two surfaces the derivative spans the gap, the cross product points nowhere meaningful, and the ambient term falls by up to 64%. The relighting pass has two guards for this very case (a test for NaN and an outline test on depth); the lighting pass has neither, so a degenerate cross product (zero length) also goes through `normalize` unguarded.
- **Reasoning:** Flat faces have `normal == faceNormal` and get exactly 1, so the term is invisible in the middle of a face and wrong only on outline pixels: a darker pixel along roughly half of all silhouettes wherever ambient light matters (shade, night, caves). The same direction feeds the receiver-plane slope of both sun maps and the lamps' pictures, where an outline pixel gets an arbitrary bias.
- **Expected impact:** Suspected: one-pixel dark fringes on silhouettes in ambient light, softened by DLSS. Cheapest cure that leaves every non-outline pixel bit for bit as it is: apply foreign/light.frag's outline test and use the stored normal there. Better cure: store the face's own direction; terrain and far terrain have six possible faces, which fit in the normal layer's blue channel beside its two marks (10 bits hold three values today), with one code for "work it out" for turned structures. That also removes a cross product and a normalize from every lit pixel and cures the long-range case in SH3.
- **Estimated gain:** n/a (picture); the stored face saves a few operations a pixel, not measurable
- **Difficulty:** Low (the test) / Medium (the stored face: gbuffer.frag, far/terrain.frag, resolve.frag and the two bending tests that read the blue channel)
- **Risk:** Low
- **Confidence:** Verified in code that the ambient term reads the derivative normal; the visible fringe is Suspected

### LMP1. A lamp is known to the keeping by a place rebuilt from single-precision numbers
- **Files:** java/terrain/TerrainRenderer.java:2291-2300, java/gfx/vk/LampKeeping.java:1929-1933, 2667-2676, 2000-2052
- **Open item:** none
- **Description:** The renderer holds each light's place in doubles, hands the tracer `(float)(place - camera)`, and
  `LampKeeping.record` adds the camera back and rounds to a sixteenth of a block to make the lamp's key (`LampKey.of`,
  `Math.round(x * 16)`). The round trip is out by up to about 4 millionths of a block, differently every frame the
  camera moves. For a light at a block's middle that never matters. For a light whose coordinate sits on a rounding
  boundary (an odd number of 32nds: 13/32, 17/32 and so on, which a lens offset of 6.5 or 8.5 sixteenths gives), the key
  can flip between two values from frame to frame while the camera moves.
- **Reasoning:** A lamp is given a picture only once seen with the same key two frames running, and a new key takes a
  new slot and a new picture (11 million short rays, three frames of whole rays, and the least lately used lamp's
  picture thrown away). A lamp that flips is treated as a moving light: correct picture, but its rays are sent whole
  and pictures may be made and discarded.
- **Expected impact:** Only for added lights (Veil's) placed on such a boundary; none for the game's blocks. Costs that
  lamp its saving while the camera moves.
- **Estimated gain:** not estimable from code (depends on where other mods put their lights)
- **Difficulty:** Low (hand the keeping the doubles, or the key itself, instead of camera-relative floats)
- **Risk:** Low
- **Confidence:** Suspected (the arithmetic is verified; whether any installed mod's light sits on a boundary is not)

### RT-A1. A structure too large for the build scratch would stall every build behind it, silently
- **Files:** gfx/vk/TracedSun.java:2326-2331, 2369-2371, 131
- **Open item:** none
- **Description:** `build` takes the head of each book's line and, if its scratch need does not fit the 48 MB left
  (`scratched + scratchNeeded > SCRATCH_BYTES`), breaks out of the whole loop. When that happens with nothing built yet
  in the frame (`scratched` is 0), the same head is met again next frame with the same result: it is never built, never
  discarded, and nothing behind it in its book, nor in the books after it (moving structures, far terrain), is built
  again. Nothing is logged. The staging test above it has the same shape but cannot trigger: the largest copy
  (262,144 quads of 112 bytes, 29 MB) fits a 32 MB slot.
- **Reasoning:** The scratch a build needs is the driver's figure, not the code's. A structure may have up to 262,144
  quads (524,288 triangles, `indexedQuads`); whether a fast-trace build of that size needs more than 48 MB of scratch
  depends on the card and driver. On the RTX 5090 it very likely does not; a section never comes near it; a very large
  Create contraption or far patch on another card or driver is the case to fear.
- **Expected impact:** If it ever triggers: traced shadows stop appearing for all newly meshed terrain for the rest of
  the session, with no message. A guard (leave out and log a structure whose scratch need alone exceeds the scratch, as
  `quads > indexedQuads` already does) removes the possibility.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Suspected (the stall follows from the code; that any real structure needs over 48 MB is not shown)

### TD1. Distant Horizons is not treated as incompatible, though far terrain is now the engine's own
- **Files:** `core/IncompatibleMods.java:17-21`, `src/main/templates/META-INF/neoforge.mods.toml:15-27`, `mixin/LevelRendererMixin.java:21,33`
- **Open item:** none
- **Description:** The list of mods the engine refuses to run beside is Sodium, Embeddium, Iris, Oculus and OptiFine. Distant Horizons is not on it, the mod metadata declares no `incompatible` (or even `optional`) dependency on it, and nothing in the far-terrain code asks whether it is installed (grep for `distanthorizons`, `seibel` and "Distant Horizons" in main sources finds only two comments in `LevelRendererMixin` that still describe it as a mod to co-exist with). Distant Horizons draws its LODs at the head of `renderSectionLayer` into its own framebuffer and copies colour onto the main target (the project's own analysis, `docs/architecture/05-compatibility-layer.md:67`), so with both installed two far terrains are drawn into one frame, one of them outside the engine's G-buffer, lighting and depth.
- **Reasoning:** The decision to drop Distant Horizons was made for the engine's own design; the player-facing consequence (what happens when a player still has it installed, which is likely in the modpacks this targets) was not carried into the blocker list. Every other renderer-replacing mod produces a clear "Aetheris is off because X is installed" message.
- **Expected impact:** With Distant Horizons installed: doubled far terrain, its LODs drawn over or under the engine's with different lighting, and its full cost paid on top of the engine's. Without it: none.
- **Estimated gain:** n/a (correctness of the picture beside one mod)
- **Difficulty:** Low (one more entry in the blocker list, or far terrain switched off with a message when it is present)
- **Risk:** Low
- **Confidence:** Suspected (the missing guard is verified in code; the doubled picture is inferred from the project's own analysis of Distant Horizons, not seen)

### TD2. `FarGenDev` is documented as a working measuring switch and is wired to nothing
- **Files:** `integration/far/gen/FarGenDev.java:24-49`, `AetherisCommon.java:22-27`, `docs/phases/05-own-far-terrain-generation.md:270,374`
- **Open item:** none
- **Description:** `FarGenDev.install()` is "called once as the mod is constructed" by its own comment and the phase note tells the reader to add that call to the mod's constructor. No class calls it (grep for `FarGenDev` across `src` finds only the class itself). `-Daetheris.farGenTest=<radius>` therefore does nothing; the 116-line class is compiled, shipped in both jars (it is under `integration/far/**`, so it is in the server jar list) and never loaded.
- **Reasoning:** A measuring switch that silently does nothing is worse than none: the next person to measure generation with it will read "no output" as a result. It is the only class in main with no reference from any other main or test file.
- **Expected impact:** None at run time. Removes a false instrument.
- **Estimated gain:** n/a
- **Difficulty:** Low (delete it, or add the one call)
- **Risk:** Low
- **Confidence:** Verified in code

---


---

# Category 2: CPU Optimisation Opportunities

Ranked by estimated gain. For most of these the gain is in the worst frames (while flying or streaming), not the mean.

### TR3. Every section announced walks every section waiting at the world's edge: 24 walks a chunk
- **Files:** `terrain/TerrainStreamer.java:188-207`, `integration/AetherisClient.java:1048-1051`, `integration/terrain/McTerrainSource.java:70-73`
- **Open item:** none
- **Description:** `markDirty` of a section never seen before goes through the whole `blocked` set to find those in the nine columns round it (`:195-204`). The earlier review's cure made it unblock only the neighbours, but the search is still over all of them. A chunk arriving announces every section of its column (`announce`, 24 in the overworld), each a first sighting, so one chunk is 24 full walks. `blocked` holds every section of every column at the edge of the loaded square, empty ones too, because the neighbour test comes before the emptiness test in `snapshot`: about 260 columns x 24 = some 6,000 sections at 32 chunks, for as long as the world is loaded.
- **Reasoning:** This is on the render thread (chunk events), outside the streamer's own budget and outside the "terrain streaming" timing. Its cost is the product of two things that both grow with view distance: chunks arriving per block travelled, and the edge's length.
- **Expected impact:** At 32 chunks about 144,000 set visits a chunk; at 3 to 6 ns each, 0.4 to 0.9 ms a chunk. Crossing one chunk boundary brings a row of about 65: 30 to 55 ms of render-thread time, in the frames the packets land in. Flying, that is several milliseconds in single frames against a 5 ms budget; standing still, nothing.
- **Estimated gain:** Reasoned, not measured: 30 to 55 ms of render-thread time per chunk of travel at 32 chunks, down to microseconds (216 direct look-ups a chunk: nine columns by 24 heights, done once per chunk and not once per section).
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (the walk); the milliseconds are an estimate

### INT-5. Nothing bounds what the entities' capture costs near the camera
- **Files:** `integration/EntityCapture.java:72, 197-222, 233-252, 335-372`, `integration/ReusedShapes.java:153-172`
- **Open item:** none (RT22 closed with "worked out as 0.11 to 0.15, so more is to be had")
- **Description:** RT22 put a budget on entities beyond 32 blocks. Within 32 blocks every entity whose mark changed is drawn through the game's renderer every frame, and the mark takes in the partial tick whenever a limb moves, so in practice every living near creature is drawn every frame, however many there are. Smaller things in the same loop: `changes(entity)` is worked out twice an entity a frame (line 208 and again inside `mark`, line 350), each time six `getItemBySlot` calls and six identity hashes; the entity's place is interpolated three times (`given`, the loop, `mark`); and the same list of all entities is walked three times a frame (`EntityCapture`, `CreatureLights.update`, `compat/create/CreateStructures.update`).
- **Reasoning:** The worst case for this pass is not the lake (83 in reach, 21 drawn) but a pen, a farm or a crowd round the player, where the count near by is the count drawn.
- **Expected impact:** A hundred animals within 32 blocks: by RT22's figure of about 16 microseconds an entity drawn, about 1.6 ms of CPU every frame, a third of the 5 ms frame. Ordinary scenes: nothing.
- **Estimated gain:** About 1 ms a frame in that scene with a time budget for near draws (nearest first; what is over the budget moved rigidly, as far entities already are, for a frame or two). That shows stale limbs on some near creatures in a crowd, so it changes the picture slightly in that case only; it could be a position of the quality slider. The duplicated sums: a few microseconds.
- **Difficulty:** Medium
- **Risk:** Low to Medium (near shadows are the ones looked at)
- **Confidence:** Verified in code; the milliseconds are derived from RT22's measurements, not measured in such a scene

### INT-4. One block entity that never stops moving makes the whole block entity capture run every frame, and all of it is handed to the tracer again
- **Files:** `integration/CaptureSchedule.java:39-41, 62-72`, `integration/BlockEntityCapture.java:117-119, 128-163, 210-211`
- **Open item:** none (RT22 measured this capture: 0.29 to 0.39 ms CPU in the street)
- **Description:** The capture is due once a tick, "and every frame while they change" (`moving`). Every block entity within 32 blocks is drawn at each capture (`drawNext`). So a renderer that draws differently every frame (Suspected for the game's banner, enchanting table, spawner and conduit, whose renderers were not read here; certain for any mod's that animates by the partial tick) keeps `moving` true for as long as it is within 32 blocks. Each such frame then: asks the chunk cache for 33 by 33 chunks, walks every block entity in them, copies each far one's quads, compares the whole result with the last, copies the whole result into the schedule's keep (`last.put`), and gives all of it to the tracer (`setBlockEntities`), which by the comments in `EntityCapture` and `CaptureSchedule` builds its structure again each time it is given them.
- **Reasoning:** The design assumes block entities are still. A banner over a door is enough to turn a once-a-tick cost into an every-frame one, for every chest and sign in sixteen chunks, on the CPU and (the structure's rebuild) on the GPU.
- **Expected impact:** Standing within 32 blocks of such a block entity, in a built-up place: the capture's cost every frame where it was about one frame in seven at 150 frames a second. The picture need not change.
- **Estimated gain:** About 0.25 to 0.33 ms of CPU a frame in a scene like the street of lights (the measured 0.29 to 0.39 ms, less the one frame in seven already paid), plus the block entities' structure rebuilt on the GPU every frame, not estimable from this code.
- **Difficulty:** Medium (keep the still block entities in one set, rebuilt only when its members or a block state change, and those found changing in a small set of their own given every frame; walk the chunks once a tick and only redraw the changing ones between)
- **Risk:** Medium (two sets in the tracer where there is one)
- **Confidence:** Verified in code for the mechanism; which vanilla renderers trigger it Suspected

### TR4. Blended sections are walked on the CPU two or three times a frame, drawn three times with rays, and flat water is still re-sorted
- **Files:** `terrain/TerrainRenderer.java:2308`, `terrain/TerrainRenderer.java:2524`, `terrain/TerrainRenderer.java:2936-2937`, `terrain/TerrainRenderer.java:3339-3371`, `terrain/TerrainRenderer.java:3012-3046`, `terrain/TerrainStreamer.java:361-364`, `terrain/TerrainStreamer.java:519-567`
- **Open item:** none (the earlier review's findings 7 and 15, in part not done)
- **Description:** (a) `gatherTranslucent` goes through every loaded blended section (a hash map, by its allocating entry iterator, three key decodings and a six-plane box test each). With rays on it runs in `traceSun` for the mirrored rays' water and again in `traceLate` for the same view, the first result thrown away. (b) The gathered list is then sent three times (`submit` at `:2311`, `:2539`, `:3004`): the same commands and positions uploaded each time, and the geometry drawn each time (water's depth, see-through depth, the picture). (c) `resortTranslucent` goes through them all again whenever the camera has moved, and re-sorts up to 16 sections a frame; a section whose blended quads are all the level top of a fluid is sorted like any other, though quads in one plane cannot change order. (d) `gather` adds to `trianglesThisFrame` on each walk, so the overlay's triangle count is two to three times too high for blended terrain with rays on.
- **Reasoning:** It is the one part of the frame whose CPU cost grows with what is loaded and not with what is seen. Inland it is nothing; over an ocean at 32 chunks nearly every column has one blended section (3,000 to 4,000).
- **Expected impact:** Over open water at 32 chunks, rays on: two walks of about 0.1 ms each, a comparator sort of the visible ones and three uploads: 0.25 to 0.4 ms of CPU a frame, standing still. Moving, the re-sort adds 0.15 to 0.25 ms (16 sorts and uploads a frame, never settling: by the code's own rule about 2 pi x speed x 32 sections fall due a second).
- **Estimated gain:** Reasoned: 0.2 to 0.4 ms CPU a frame over ocean at 32 chunks from gathering once a frame (kept until a blended mesh is stored or released), holding the sections in flat arrays, and never re-sorting a section marked at meshing as "level fluid tops only". The picture is unchanged. Nothing in views without much water.
- **Difficulty:** Low (gather once; the count) to Medium (the mark at meshing)
- **Risk:** Low
- **Confidence:** Verified in code; the milliseconds are an estimate

### TR5. Streaming has a fixed 1.5 ms a frame for copies and no limit at all for taking meshes in
- **Files:** `terrain/TerrainStreamer.java:101`, `terrain/TerrainStreamer.java:390-409`, `terrain/TerrainStreamer.java:412-473`, `terrain/TerrainStreamer.java:175`, `terrain/Bending.java:71-92`, `mesh/SectionMesh.java:33-39`
- **Open item:** O7 (the target frame rate)
- **Description:** `schedule` may spend 1.5 ms a frame copying sections (`SNAPSHOT_BUDGET_NANOS`), whatever the frame's target: 30% of a 5 ms frame. `upload` has no time test: it stores every finished mesh the ring has room for (64 MB), so the bound is the in-flight limit, three a worker, and workers are processors less two (42 on 16 threads, 90 on 32). Each store does on the render thread work that needs nothing from it: a scan of every quad's flags (`opaqueSolidVertices`), a second scan of every quad for bending marks (`Bending.marks`), the blended quads' centres, as well as the copy into the ring, the arena's allocation and the listener (the section table, the shadow pictures' staleness, the tracer). The pool takes every processor but two while the integrated server, the render thread, far terrain's workers and the far lamps' worker also want them.
- **Reasoning:** A frame in which many meshes finish pays for all of them at once, on top of the 1.5 ms. The cost is visible in the existing "terrain streaming" scope, so it can be checked before anything is changed.
- **Expected impact:** While chunks load at a long view distance: frames of 2.5 to 5 ms of streaming alone (1.5 ms of copies plus 20 to 40 microseconds a stored section, tracer aside, times up to 42 to 90). Nothing in a settled scene.
- **Estimated gain:** Not estimable from code as a mean. As a bound: one budget for copies and stores together, tied to the frame target (about a tenth of it), with the three scans done by the worker and carried in `SectionMesh`, holds streaming to 0.5 to 0.75 ms a frame at 200 fps. The world then finishes loading later by the same share; that is a trade to choose, not a free saving.
- **Difficulty:** Low to Medium
- **Risk:** Low
- **Confidence:** Verified in code (no time test, the fixed budget, the scans); the milliseconds are an estimate

### INT-8. Moving structures work out every part's box again in every pass
- **Files:** `terrain/MovingStructures.java:589-602, 667-701, 744-753`
- **Open item:** none
- **Description:** `gather` runs for the G-buffer, each shadow picture drawn, the blended pass and the see-through pass. Each time it calls `partBox` for every part of every structure: a new `double[6]`, eight placements of a corner, then a frustum test; there is no test of the structure as a whole first. The blended order boxes an `Integer[]` and sorts with a capturing comparator; `writeDraw` and `eyeIn` allocate small arrays a part.
- **Reasoning:** Only with Sable's sub-levels or Create's contraptions present; E11 made the empty case free. An airship of a few hundred parts pays this in every pass of every frame, moving or not.
- **Expected impact:** A 300-part ship, four passes: about 1,200 boxes a frame.
- **Estimated gain:** About 0.1 to 0.2 ms CPU a frame and about 100 KB of garbage a frame in that scene (reasoned from the arithmetic, not measured); nothing elsewhere.
- **Difficulty:** Low (keep each part's world box while its structure's placement is unchanged; test the structure's box first)
- **Risk:** Low
- **Confidence:** Verified in code

### LMP2. One glow squid or one flickering Veil light makes the lights be chosen again every frame
- **Files:** java/integration/CreatureLights.java:55-59, java/compat/veil/VeilLights.java:236-244,
  java/terrain/TerrainRenderer.java:1276-1302, 1331-1417, java/terrain/TerrainStreamer.java:271-284,
  java/terrain/FarLamps.java:728-732, 821-942
- **Open item:** none
- **Description:** `CreatureLights.update` calls `setCreatureLights` every frame while any glow squid is in range, and
  `VeilLights.give` calls `setAddedLights` whenever any number differs, colour included. Both set
  `gatheredVersion = -1`, so `gatherLights` runs in full that frame: `forEachLightNear` walks every loaded section
  that has a light (the whole loaded world, not the 48 blocks asked for), the candidates are sorted, and with more
  lights than places a `double[candidateCount][]` is allocated. `lightsChosen` then goes up, so `FarLamps.frame` calls
  `mark`, which looks each of the 63 up in a hash map and walks every lamp of the far grid (about 1,000 in the street).
  The code already knows this case ("is then chosen again every frame; only its colour is new") and saves the grid's
  rebuild, but not the gathering or the marking.
- **Reasoning:** This is per-frame CPU work on the render thread that grows with the number of lit sections loaded
  (so with view distance) and with the far grid's size, for a change that touches one light's colour or one moving
  creature. The same linear walk runs on every `lightsVersion` change, which while chunks stream in is most frames.
- **Expected impact:** Any place with a glow squid within 55 blocks, a Veil lamp warming up or flickering, or chunks
  loading. Small each frame, but it is spent every frame.
- **Estimated gain:** roughly 0.02 to 0.1 ms of CPU a frame in such scenes at long view distances (reasoned, not
  measured); not estimable more closely from code
- **Difficulty:** Low to Medium (a colour-only change written straight into the chosen lights' colours, as `FarLamps`
  already does for its own texture; the terrain's candidates kept between choosings and only the moving lights merged;
  lit sections found by chunk rather than by walking them all)
- **Risk:** Low
- **Confidence:** Verified in code (the per-frame path); the milliseconds are an estimate

### FAR8. What the render thread does for far terrain every frame that it need not
- **Files:** far/render/FarTerrainRenderer.java:265, far/render/FarTerrainRenderer.java:976-977, far/render/FarTerrainRenderer.java:1002, far/render/FarTerrainRenderer.java:1238-1244, far/render/FarTerrainRenderer.java:1277-1297, far/render/FarTerrainRenderer.java:1328-1333, far/render/FarTerrainRenderer.java:1346, far/render/FarTerrainRenderer.java:1421, far/render/FarTerrainRenderer.java:705-722
- **Open item:** RT30 (the comparing switches), FR1 (the occlusion test left off)
- **Description:** The choice of patches is not a problem of scale: patches are rings of a fixed number a level
  (see FAR16), a few hundred in all, and `choose` tests each against the view. What it does beside that: (1) the
  patches are in a `HashMap<Long, Patch>`, and `fading` looks up a parent, four children and each child's parent for
  every patch in view, each look-up boxing a `Long`: some thousands of small allocations a frame; a patch could hold
  references to its parent and children, set in `select`. (2) `switches()` reads fifteen system properties a frame,
  building each name by joining strings, and `drawFirst` reads two more. (3) With the occlusion test off, which is the
  default, `choose` still takes a slot for each patch, writes each patch's box and uploads the `culls` buffer every
  frame, and `reserve` still makes the three GPU buffers only that test reads. (4) `schedule` makes the 36 tile
  requests of each patch handed to a worker on the render thread, up to `workerCount * 3` patches in a frame: after a
  teleport that is as many as 864 requests, each a few allocations and a look-up in the store.
- **Reasoning:** Far terrain's CPU share is measured at 0.18 ms a frame (FR5). These are a part of it that buys
  nothing in the picture, and (4) is a spike in the frames where most else is also happening.
- **Expected impact:** Every frame with far terrain on; the spike on teleports and fast flight.
- **Estimated gain:** about 0.03 to 0.08 ms of CPU a frame from (1) to (3), reasoned from the counts, not measured; (4) not estimable
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code; the gain is Suspected

### FAR7. Making a patch's quads for the tracer allocates an array for every side and sorts them four times
- **Files:** far/render/FarRayMesh.java:62-93, far/render/FarRayMesh.java:101-106, far/render/FarRayMesh.java:109-149, far/render/FarMesher.java:223, far/render/FarTerrainRenderer.java:734-739
- **Open item:** none
- **Description:** `FarMesher` is written to allocate nothing but its result (a scratch per thread). `FarRayMesh.of`,
  run after it for every patch while far terrain is in the ray scene, is not: each side quad becomes a `long[9]`
  (`piece`), kept in an `ArrayList`; `merge` sorts the list four times with a chain of five boxed comparators and
  `join` clones each array it keeps and builds a new list each time; the other quads are an `int[4]` each. The mesh
  and the ray mesh are each a new direct `ByteBuffer`, freed only when the collector gets to them.
- **Reasoning:** A patch has tens of thousands of quads, about three fifths of them kept for the tracer. For a patch
  of 15,000 sides that is some 1.3 MB of small arrays at once and several times that through the four joins, and four
  sorts of 15,000 objects through comparator chains; over the 422 patches of a 96-chunk reach, some gigabytes of
  short-lived garbage at a world's start, and the same again for every patch meshed again. It is on the workers, not
  the render thread, but the collector's pauses stop every thread. The sides can be merged as the mesher merges its
  own: packed into one `long` a piece in a scratch array, sorted as numbers, joined in place.
- **Expected impact:** Shorter and fewer collector pauses while far terrain arrives or is changing; faster arrival in
  the ray scene.
- **Estimated gain:** not estimable from code (no figure for a patch's ray mesh exists; the mesher's own time is shown in the overlay as "ms a patch")
- **Difficulty:** Medium
- **Risk:** Low (the result can be compared quad for quad with today's in a test)
- **Confidence:** Verified in code for the allocation; Suspected for pauses

### FAR5. Opening a store, closing one and asking a tile's kind all do file work on the thread that calls
- **Files:** far/store/FarStore.java:270-289, far/store/FarStore.java:296-319, far/store/FarStore.java:421-427, far/store/FarStore.java:434-470, far/store/FarStore.java:868-877, far/store/RegionFile.java:146-151, far/store/RegionFile.java:423-428, integration/far/server/FarServer.java:173-181, integration/far/net/client/FarClientNet.java:105-109, integration/far/net/client/FarClientNet.java:168, integration/far/net/FarClientLink.java:243-268, integration/far/FarFrontier.java:90-93
- **Open item:** FG5 (work on the server's thread); none for the client's side
- **Description:** Three places. (1) `FarStore.open` reads the slot table of every region file before it returns
  (`findOwed` waits on a latch): by its own figure a tenth of a second for a thousand files, on the server's thread the
  first time anything happens in a dimension (`FarServer.open`), and on the client's thread when a server's welcome
  arrives. It grows with how much of the world has been seen. (2) `FarStore.close` writes whatever is unwritten and
  then forces every open region file to the disk, one `force` a file, up to 128 and more of them; on a client joined
  to a server this runs on the client's thread at every change of dimension (`FarClientNet.tick` -> `unbind` ->
  `detach` -> `close(owned)`), which is in the middle of the portal crossing. (3) `FarStore.kind` reads a region's slot
  table, on the caller's thread, whenever that region's file has been let go (files idle ten seconds are closed once
  more than 128 are open), and `FarFrontier` asks it of 4,096 chunks a tick on the server's thread; a walk out to 128
  chunks crosses some 64 level-0 regions and their neighbours' levels.
- **Reasoning:** None of these is in the picture's 5 ms on a singleplayer world (the server has its own thread there),
  but (2) is on the render thread of a multiplayer client at exactly the moment the approved crossing is playing, and
  (1) is a stall of the server's tick that lengthens as the world is explored. The cures are small: close a store on
  one of its own threads (the lock on `OPEN` already makes the next opener of that folder wait); keep each tile's kind
  beside the "present" bits that already stay in memory after a file is let go (two bits a tile, 256 bytes a region),
  so that `kind` never reads; and let `open` return once the file names are listed, answering `has` for a region from
  its slots when they have been read.
- **Expected impact:** A hitch at each dimension change on a server with the mod; a longer first tick in a dimension
  in a large world.
- **Estimated gain:** not estimable from code (the cost is the disk's: tens to hundreds of milliseconds for 128 forced files is usual on a solid-state disk, far more on a hard disk)
- **Difficulty:** Low for the close and the kinds; Medium for the opening
- **Risk:** Low
- **Confidence:** Verified in code for where the work is done; Suspected for the times

### FAR6. Why writing stops scaling at four workers: every tile is two writes to one file, behind three locks
- **Files:** far/store/FarStore.java:149, far/store/FarStore.java:597-615, far/store/FarStore.java:626-639, far/store/RegionFile.java:230-276, far/store/RegionFile.java:306-315
- **Open item:** FT6
- **Description:** FT6's cause "not found" has candidates in the code. A tile written is: `regions.create(...)`, which
  is `synchronized` on the one table of regions for every write (`FarStore.java:149`, taken even when the region
  exists); the region's own lock to claim sectors; one positional write of the record; the region's lock again, held
  across a second positional write of the 32-byte slot (`RegionFile.java:253-273`). Tiles arrive together in place, so
  a flush's tiles are nearly all in one region, which is one file and one lock for all eight workers. On Windows the
  JDK takes a lock of its own round every positional read and write of a `FileChannel` (the file dispatcher there
  asks for it), so the writes to one file go one at a time whatever the store does.
- **Reasoning:** Encoding is 64 microseconds and runs in parallel; two system calls and three lock hand-overs for each
  tile do not. If the part that cannot overlap is about a third of a tile's cost, eight workers can do no better than
  about three times one worker, which is the flattening FT6 describes. The cure that follows: a flush takes its batch
  of 32 (`WRITE_BATCH`), groups it by region, claims the sectors for a region's tiles in one go, writes their records
  as one write and their slots after, and looks the region up with `get` before falling back to `create`.
- **Expected impact:** Write throughput while terrain is generated or first seen; nothing in a settled world.
- **Estimated gain:** not estimable from code (it is the measurement FT6 is waiting for)
- **Difficulty:** Medium
- **Risk:** Medium (the order of record and slot is what makes a killed game safe, and must be kept)
- **Confidence:** Suspected (the locks and the two writes are verified; that they are the cause is not, and the JDK's lock on Windows is from knowledge of the JDK, not from this repository)

### INT-6. The two-line overlay keeps the whole frame ledger and every stage timer running
- **Files:** `integration/FrameMarks.java:35-39`, `integration/AetherisClient.java:815-817`, `integration/DebugOverlay.java:19-21, 111`, `diag/FrameLedger.java:334-353, 386-417`, `diag/StageTimings.java:52-66, 74-80`, `gfx/gl46/Gl46Timestamps.java:38-48`, `core/Engine.java:95-96, 137, 147`
- **Open item:** none
- **Description:** `wanted()` is true whenever the overlay is shown, in its summary form too (the form the overlay's own comment says frame rates should be read from). While it is, every `enter`, `leave` and `flow` issues a GPU timestamp query (up to 384 a frame), every stage issues two more, and each result is fetched by its own `glGetQueryObject` call after its own availability call. With the overlay hidden all of this is off, which is right. One timer is on always: `Engine.levelTimer` begins, ends and is polled every frame to feed one line of the full report.
- **Reasoning:** A player who leaves the summary up to watch the frame rate is measuring with the instrument's cost in the number. Each `glGet` of a query waits for the driver's own thread where the driver runs one.
- **Expected impact:** Only while the overlay is shown. Not estimable from code; the switch to measure it exists already (`prop aetheris.wholeFrame off`).
- **Estimated gain:** not estimable from code
- **Difficulty:** Low (the summary needs the frame time and one total: run the ledger only for the full report or a dev run; fetch the readings through one query buffer; gate `levelTimer` with the rest)
- **Risk:** Low
- **Confidence:** Verified in code

### FAR9. Dimensions with no sky are captured, stored and reduced, and never drawn
- **Files:** integration/far/server/FarServer.java:173-203, integration/far/server/FarServer.java:327-343, integration/AetherisClient.java:831
- **Open item:** none (O4 and O6, the styling of the Nether and the End, are where it would matter)
- **Description:** The client draws far terrain only under a sky (`AetherisClient.java:831`). The server's side has no
  such test: every dimension gets a store (with its own threads and its 64 MB cache), every full chunk saved there is
  captured, written and reduced through eight levels.
- **Reasoning:** In the Nether and the End this is work and disk for a record nothing reads. If far terrain there is
  wanted later (O4, O6) the record is of use; until then it is cost with no picture. A setting, or the same test the
  client makes, would stop it.
- **Expected impact:** Worker time and disk while the player is in the Nether or the End.
- **Estimated gain:** not estimable from code
- **Difficulty:** Low
- **Risk:** Low (decide first whether the record is wanted for O4 and O6)
- **Confidence:** Verified in code

### TD3. About fifty system properties are read on the render thread every frame
- **Files:** `far/render/FarTerrainRenderer.java:1238-1244,1270,1421`, `gfx/vk/LampKeeping.java:157-159,301-303,327-334,345-359,2564-2566,2631-2642,2788,2805,2809`, `gfx/vk/TracedSun.java:1392-1394,1413-1416,1639-1645`, `terrain/TerrainRenderer.java:1366,1737,1947,2406`, `terrain/FarLamps.java:674`, `integration/EntityCapture.java:185`, `integration/SignTexts.java:114`, `integration/AetherisClient.java:692,815,867,882`, `integration/FrameMarks.java:36-38`, `integration/AutoExposure.java:87`, `integration/MotionBlurring.java:83`, `integration/PortalCrossing.java:103,136`, `crossing/CrossingOverrides.java:31-35`
- **Open item:** RT30 (which already marks the lamps', far terrain's and the signs' comparing switches for removal; see the table in the appendix for which switches it covers and which it does not)
- **Description:** The comparing switches added during the optimisation pass are read with `Boolean.getBoolean` / `Integer.getInteger` / `System.getProperty` inside the frame, by design ("each read every frame", `LampKeeping.java:253`), so that the dev remote's `prop` can flip them in a running game. Counted from the code with every feature on: far terrain reads 15 each frame in a loop that also builds each key by string concatenation (`"aetheris." + SWITCHES[i]`, 15 short-lived strings a frame, their hashes recomputed each time) plus 1 or 2 more in `drawFirst`; the ray tracer and `LampKeeping.record` read about 20 between them; `TerrainRenderer` 2 to 4; the rest about 10. Roughly 50 to 60 look-ups a frame, all on the render thread, in a shipped build as well as a dev one.
- **Reasoning:** Each look-up is a `Properties` (concurrent hash map) read: cheap, but it is 50-odd of them, a little garbage, and it is spread through the hottest methods of the engine as branches whose default never changes outside a dev session. The real cost is not the nanoseconds; it is that every one is a live behaviour switch in a release build (see TD9), and that the frame's code is harder to read for them. The brief asks for per-frame property reads to be listed as category 2; honestly weighed, this is a tidy-up, not a speed-up.
- **Expected impact:** Not visible in frame time. Removing the switches RT30 already condemns takes out about 40 of the reads; the remainder can be read once a frame into one small record (or once at class load where the dev remote does not need them) so the frame's code tests fields.
- **Estimated gain:** about 0.002 to 0.003 ms of CPU a frame, reasoned from 50 to 60 hash look-ups at 20 to 50 ns each, any scene. Not a measurement.
- **Difficulty:** Low
- **Risk:** Low (the picture cannot change: every default is kept)
- **Confidence:** Verified in code (the reads and their call paths); the cost is an estimate

---


---

# Category 3: GPU Optimisation Opportunities

Ranked by estimated gain. The reviewers found no blocking wait in a steady frame; what is left is vertex work, redraws
and the crossings between the two APIs.

### TR6. Every quad of every visible section is vertex-shaded, facing the camera or not
- **Files:** `shaders/cull/sections.comp:38-43`, `shaders/terrain/gbuffer.vert:25-38`, `shaders/lib/terrain_vertex.glsl:39-52`, `terrain/SectionTable.java:20-27`, `mesh/QuadWriter.java:143-159`, `terrain/TerrainRenderer.java:2040-2052`
- **Open item:** none
- **Description:** A section is one run of quads and one draw command. Back faces are culled by the rasteriser, after the vertex shader has run for them. The G-buffer's vertex shader hands on about 25 numbers a vertex and builds a tangent with two cross products, a normalise, a sine and a cosine. Nothing in the mesh is ordered by the way quads face (it is ordered solid first, cutout last, for the tracer).
- **Reasoning:** Seen from any one place, about half of a section's axis-aligned quads face away (three of six directions). The project has measured what vertex work costs: FR5 took 0.14 ms off far terrain's 2.7 million triangles by thinning what the vertex shader hands on, and more by not sending faces turned away. Near terrain at a long view distance is more triangles than that, with a heavier vertex shader, and it is drawn again into every shadow picture.
- **Expected impact:** With quads grouped by facing inside each of the two runs (six directions and "other"), a slot holding the groups' starts, and the culling shader writing a command only for groups that can face the camera (or the sun, for a shadow map): a third to a half of terrain's vertex work gone from the G-buffer passes and every shadow redraw, same picture. More commands (up to about four a section), which indirect drawing takes in its stride.
- **Estimated gain:** Not estimable from code in milliseconds; the "draw 1" and "draw 2" stage figures at 32 chunks are the ceiling. Scaled from FR5's measurement, plausibly 0.1 to 0.3 ms GPU at 32 chunks, little at 12.
- **Difficulty:** Medium (mesher, table, culling shader and the tracer's solid/cutout split must agree)
- **Risk:** Medium (a wrong group test is a missing face)
- **Confidence:** Verified in code (no grouping, no test); the gain is Suspected

### LMP3. The OpenGL shadow pictures of lights are drawn again whenever a section near them is stored, changed or not
- **Files:** java/terrain/TerrainRenderer.java:712-733, 785-810, 1190-1264, shaders/lib/lighting.glsl:408-443, 746-747,
  801-802
- **Open item:** RT1 (touches), RT28 (the same cause, cured there for the Vulkan side only)
- **Description:** `stored` calls `solidChanged` for every store of a section's mesh, and that marks every light
  picture within reach of the section out of date. `drawLightShadows` then redraws one light's six faces a frame: six
  times a full uniform block write, a cull dispatch over the terrain and a draw. RT28 found that in a still street
  sections are stored again several times a frame with the same blocks (a light update marks a section and its 26
  neighbours), and taught the lamps' kept pictures to compare a hash of the terrain instead. The OpenGL pictures were
  not given the same test, so in such a place they are redrawn continuously.
- **Reasoning:** While rays are on, the solid terrain does not read these pictures at all; only water and glass
  (`terrain/forward.frag`), the relight of entities (`foreign/light.frag`) and a carried light do. So the work serves a
  small part of the frame and is triggered by stores that changed nothing.
- **Expected impact:** Places where sections near the four shadowed lights are re-stored without changing (the street;
  anywhere light levels churn). The report's "light shadow redraws" figure would show it: 6 a frame standing still
  means it is happening.
- **Estimated gain:** up to 0.1 to 0.3 ms of GPU and about 0.05 to 0.1 ms of CPU a frame where it happens (six culls and
  six 512 by 512 draws); nothing elsewhere. Reasoned, not measured.
- **Difficulty:** Medium (a hash of the stored mesh's positions, without its light levels, compared at `stored`; the
  same test would spare the sun's maps and is the CPU twin of `JOB_TERRAIN`)
- **Risk:** Low (a missed change would leave a stale shadow on water or an entity; the hash must take every word a
  shadow depends on)
- **Confidence:** Verified in code that every store marks them stale; Suspected that it recurs each frame in the street
  today (inferred from the phase note, not seen)

### VK5. Where the hand-over's time goes, and how little of it can be cut from this layer
- **Files:** `gfx/gl46/Gl46Sharing.java:175-181`, `:201-206`, `:224-229`, `:434-438` (every signal ends in `glFlush`); `gfx/vk/SharedDevices.java:73-82`; `gfx/vk/TracedSun.java:1690-1709`, `:1745-1750`, `:1823-1833`; `integration/DlssUpscaling.java:206-227`; `gfx/vk/VulkanPresenter.java:266-278`, `:389-448`
- **Open item:** R-V.2, RT26, RT21
- **Description:** With everything on, a frame crosses from OpenGL to Vulkan and back four times: the frame's rays, the late rays, DLSS, and presenting (which does not come back within the frame). Each crossing is one `glSignalSemaphoreEXT` with a `glFlush`, one `vkQueueSubmit`, and one `glWaitSemaphoreEXT`; DLSS also allocates and begins a command buffer and presenting records a blit and calls `vkQueuePresentKHR`. That is four flushes and four submissions a frame, which is where the measured 0.28 to 0.34 ms of CPU goes. On the GPU each crossing is two switches between the OpenGL context and a Vulkan device (and there are two Vulkan devices, the tracer's and the shared one). No `glFinish`, `vkQueueWaitIdle` or `vkDeviceWaitIdle` runs in a steady frame: every such call is on a resize, a start, a stop or a close.
- **Reasoning:** The flush cannot be dropped: without it Vulkan's wait on the semaphore does not end until the driver flushes of its own accord, and the GPU sits idle. Timeline semaphores and synchronization2 would not help: OpenGL's semaphore extension takes binary opaque handles only. So the only lever is the number of crossings, and each is separated from the next by OpenGL passes that read the last one's answer. Two smaller things are in reach: the rays' hand-over names every arena block to the driver in both the signal and the wait, every frame, though a block changes hands for real only in a frame that uploaded meshes into it; and DLSS's hand-over can lose its per-frame allocation with VK1's cure.
- **Expected impact:** Honest answer to the open item: the 0.4 to 0.7 ms of GPU and 0.3 ms of CPU are the price of four crossings, and this layer cannot remove one. Removing one means moving the OpenGL passes between two crossings to Vulkan (the lamps' steadying and the lighting between the rays and the late rays, for instance), which is the tracer's and the renderer's design.
- **Estimated gain:** Per crossing removed, roughly a quarter of the measured totals (about 0.07 ms CPU, 0.1 to 0.2 ms GPU); not estimable more closely from code. Trimming the arena list: Suspected a few microseconds.
- **Difficulty:** High (a crossing removed); Low (the list)
- **Risk:** Medium
- **Confidence:** Verified in code (the counts and the absence of blocking waits); the per-crossing split is an estimate.

### INT-9. Textures' colours for the rays are read back from the GPU on the render thread, up to two a frame and up to 64 MB each
- **Files:** `integration/TextureLooks.java:49, 58, 126-130, 181-207, 211-234`
- **Open item:** none
- **Description:** The first time a creature's or block entity's texture is met, `read` allocates a buffer for the level and calls `device.readTexture`, which waits for the GPU ("a millisecond or so" by the class's own note), at most two a frame; a level of up to 4096 by 4096 texels is read whole. While more than two are waiting, each waiting texture is still imported and asked its size every frame before the budget is looked at.
- **Reasoning:** These are hitches, not steady cost: arriving at a village, a mod's zoo, or after every resource reload, a run of frames each 1 to 2 ms longer, and for a large mod texture one frame much longer. The texels are mostly on the CPU already: a `DynamicTexture` holds its `NativeImage` (the class reads its size at line 127), an atlas's sprites keep their images, and a plain texture's file can be read on a worker.
- **Expected impact:** Frame-time spikes when new kinds of creatures or block entities first come into reach; none afterwards.
- **Estimated gain:** 1 to 2 ms off each of those frames by the note's own figure; tens of milliseconds for a 4096-square texture (reasoned, not measured).
- **Difficulty:** Medium (take the texels from the CPU where the game has them, on a worker; otherwise read into a pixel buffer and collect it when a fence has passed, as `ShapeCapture` already does)
- **Risk:** Low (the quads are already drawn grey until the texture is known)
- **Confidence:** Verified in code

### TR7. Solid sections are drawn in no order of distance
- **Files:** `shaders/cull/sections.comp:38-43`, `terrain/SectionTable.java:50-57`, `terrain/TerrainRenderer.java:1799-1803`
- **Open item:** none (a structural note in the earlier review, not acted on)
- **Description:** Commands land in each list in the order the shader's invocations reach `atomicAdd`, roughly slot order, and slots are given in the order sections were meshed with freed ones reused last-out first. On joining, that is nearest first from where the player then stood; after travel it is no order. The G-buffer's fragment shader is the dear one (three atlas reads, relief up to 55 dependent reads, 20 bytes written), and with `discard` in it the driver may hold back depth writes.
- **Reasoning:** The first pass draws what was visible last frame, so nothing wholly hidden is drawn; but two visible sections that overlap on screen are shaded in whichever order they come. Front to back needs no sort: two or three lists by distance ring (the shader picks the list; the lists are drawn nearest first) costs one more draw call a mesh buffer a ring.
- **Expected impact:** Less overdraw of the dearest fragments in views with depth layered behind each other (forests, cities, hills behind hills); none over a plain or a lake.
- **Estimated gain:** Not estimable from code. Worth an afternoon's trial only if the dev report shows "draw 1" well above what one layer of pixels should cost.
- **Difficulty:** Low to Medium
- **Risk:** Low (order cannot change the picture; depth decides)
- **Confidence:** Verified in code (the order); the gain is Suspected

### VK6. Presenting through Vulkan copies the whole frame more often than it needs to
- **Files:** `integration/VulkanPresenting.java:45-51`, `:92-95`; `gfx/gl46/Gl46FrameCopy.java:32-44`; `gfx/vk/VulkanPresenter.java:273-275`, `:404-417`, `:770-780`; `gfx/vk/GeneratedFrames.java:235-238`, `:347-366`; `upscale/Upscaler.java:216-260`, `:275-303`
- **Open item:** RT16 (F0, F1 "not tried" lists)
- **Description:** While Vulkan presents, the game still draws its finished picture into the window's OpenGL back buffer, which is then never swapped; the comment says the back buffer is kept as the fall-back for a frame whose present fails. After that OpenGL copies the main target into the shared image, turned over, and Vulkan blits the shared image into the swapchain: three copies of the window-sized frame for one shown. With frame generation there are more: the frame before the interface (window size), the world's depth and the hands' depth kept in two textures of the mod's own and then a third pass that packs depth and motion (render size), NGX's copy of the real frame, and two swapchain blits by the pacing thread.
- **Reasoning:** The back-buffer copy is pure waste in every frame that presents, and a failed present can be covered by drawing the back buffer only then (or by showing that frame one frame late). The two kept depth textures can be one: the world's depth written straight into the shared depth picture when the world is done, and the hands taken into it by a second pass, which also drops one render-size R32F texture (15 MB at 2560x1440, 33 MB at native 3840x2160).
- **Expected impact:** A small, constant GPU saving whenever Vulkan presents, at any scene; none to the picture.
- **Estimated gain:** Not measured. By reasoning, a 3840x2160 RGBA8 copy is about 0.05 to 0.08 ms on this card: one saved without frame generation, one or two with it.
- **Difficulty:** Low to Medium (a mixin at the game's blit to the screen)
- **Risk:** Low
- **Confidence:** Verified in code (the copies); the times are estimates.

### TR8. A whole-frame depth copy is made each frame only so the clouds may read depth
- **Files:** `terrain/TerrainRenderer.java:2631-2648`, `terrain/TerrainRenderer.java:3248-3249`, `terrain/TerrainRenderer.java:2883-2893`, `terrain/TerrainRenderer.java:992-996`, `gfx/gl46/Gl46Device.java:892-914`
- **Open item:** none
- **Description:** `drawClouds` first copies the game's depth into an R32F texture the size of the frame with a full-screen pass, because the clouds are drawn into the game's own framebuffer, which has that depth attached. The clouds neither test nor write depth (`drawFullscreen` switches both off). Drawn instead into a framebuffer of the engine's holding the frame's colour alone (as `frameTarget` already is, for the motion view), the depth texture is attached to nothing being drawn into and may be read directly. The one-pass relight already reads `sharedDepth` while drawing into the frame.
- **Reasoning:** One of four whole-frame copies a frame (clouds' depth, behind water, history, the picture before the hand); this is the one with no need behind it. The other three each have a reader that needs the picture as it stood.
- **Expected impact:** One full-screen pass and 31.6 MB fewer at 3840x2160 whenever clouds are drawn; the picture is the same texels read from the source of the copy. Also worth knowing in the same breath: a light held in the hand runs the whole bloom chain a second time (`relightHand`, `:2839-2840`).
- **Estimated gain:** About 0.04 to 0.06 ms GPU at native 3840x2160 (the earlier review's rule of thumb for a frame-sized copy; not measured) and 31.6 MB.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code


---

# Category 4: Vulkan-Specific Optimisations

One entry. The reviewer went through descriptors, persistent mapping, upload paths, sub-allocation, the pipeline
cache, timeline semaphores and synchronization2, and found the present use right for this design: descriptor sets are
written once and at resize, buffers the CPU writes are mapped for life, structures and meshes are sub-allocated, and
timeline semaphores would gain nothing because OpenGL's side takes binary semaphores only. The detail is in Appendix A
under "Vulkan, sharing, presenting, DLSS". Vulkan matters that are faults or leaks are in categories 1 and 6 (VK1 to
VK4, VK8), and the cost of the hand-over is VK5 in category 3.

### VK7. Starting DLSS freezes the render thread for seconds, and switching frame generation on afterwards does it again
- **Files:** `integration/DlssUpscaling.java:77-129`; `gfx/vk/Dlss.java:135-180`, `:203-262`, `:369-382`; `gfx/vk/Ngx.java:46-58`; `gfx/vk/DlssFiles.java:190-199`, `:259-267`; `integration/FrameGenerating.java:87-102`, `:111-147`; `gfx/vk/DeviceShare.java:79-106`, `:143-156`; `integration/DlssDownloadScreen.java:87-103`, `:200`, `:280`; `native/aetheris_dlss.cpp:187-211`, `:253-272`
- **Open item:** RT16 (N1: "Starting NGX took 8.5 seconds"; N2: "about 3.4 seconds the first time")
- **Description:** `DlssUpscaling.open` runs on the render thread and does, in order: a SHA-256 of NVIDIA's 59 MB file, a throwaway Vulkan instance on a helper thread that the render thread joins, a Vulkan device, NGX's initialisation, and at the first frame the feature's creation with a wait for the GPU. When frame generation is switched on later and the shared device lacks its extensions, every user lets go, the device is closed and made again, and NGX is started a second time; the same when a file of NVIDIA's arrives after NGX started. The settings screen hashes the 59 MB file again each time the switch is clicked and again when the download box closes.
- **Reasoning:** Vulkan objects are not tied to a thread, and NGX asks that its calls be serialised, not that they come from one thread (the guides' wording as quoted in the code: "not thread-safe"). So the whole start can run on a worker while the engine's own temporal upscaler carries the picture, with the render thread taking DLSS up when it is ready. The second start is avoidable outright: when NVIDIA's frame generation file is already in its folder, ask for its extensions and the presenting ones the first time the device is made, which costs nothing unused.
- **Expected impact:** A freeze of 3.4 to 8.5 seconds (the owner's list) each time the engine starts with DLSS on, and again when frame generation is switched on, becomes no freeze. No effect on a steady frame.
- **Estimated gain:** 3.4 to 8.5 s of stall removed at each start (measured figures from the open items); about 0.1 to 0.3 s of hashing per click, by reasoning.
- **Difficulty:** Medium (a lock round every NGX call, since frame generation evaluates on the render thread)
- **Risk:** Medium
- **Confidence:** Verified in code (what runs where); that NGX tolerates being started from a worker thread is Suspected.


---

# Category 5: Ray Tracing Optimisations

Ranked by estimated saving in the worst case. Entries marked O7 change the picture and belong to the quality slider.
What was measured and dropped in RT27 and RT28 (the walk, the lamp volumes) is not proposed again.

### LMP4. Every pixel asks every lamp in reach, though the lighting reads at most eight of them there
- **Files:** java/gfx/vk/TracedSun.java:3824-3842, shaders/lib/lighting.glsl:647-665, shaders/trace/lamps.comp:95-116,
  192-197, 408-425, shaders/sky/volumetric.frag:199-226, java/terrain/TerrainRenderer.java:1452-1489
- **Open item:** RT28, RT30, O7
- **Description:** The lighting pass and the steadying pass light a pixel only by the lamps its 4-block cell lists
  (eight at most, `sortLightsIntoCells`). A lamp in reach that the cell does not list gives that pixel no light at
  all. The tracer nevertheless asks every lamp in reach that the surface faces. The project's own count in the model
  street was 13.3 lamps asked a pixel, of which 5.4 are listed for no pass near the pixel; in the owner's street each
  lamp is two lights (the block and its Veil light), so cells fill sooner. Those answers are read by one thing only:
  the light in the air, at half size, which takes one answer for each 2 by 2 pixels by a vote of the four
  (`airReach`).
  This was weighed before and dropped ("the haze defeats it"). The new reason: the haze does not need the answer at
  every pixel. A lamp the pixel's cell does not list can be asked at one pixel in four (the one the haze's picture
  starts from) and the haze fed from that one, instead of at all four.
  What it needs: the cell lists in the tracer (they are built on the CPU and change only when the lights are chosen
  again: one 64-bit mask a cell, 131 KB); and the steadying must stop counting a neighbour's answer for a lamp that
  neighbour's cell does not list (it already has this machinery for Half in Turn, `askedIn`).
- **Reasoning:** It removes rays whose answers nothing on the surface uses. It is the only large saving I can see that
  leaves every lamp's light and shadow on surfaces as it is.
- **Expected impact:** Crowded places only (more than eight lights reaching a cell): the street. It **changes the
  picture slightly** and so belongs with O7 unless the owner passes it on stills: the haze's lamp answer comes from one
  pixel instead of a vote of four (a little more grain in the glow at shadow edges), and at a cell's border a
  neighbouring pixel in the next cell no longer votes on a lamp its own cell does not list.
- **Estimated gain:** if the card's street is like the model (41% of lamp questions unread by the lighting), about 30%
  of the lamps' work: 1.0 to 1.8 ms of the 3.9 to 6 ms the lamps cost there at native. The model's query counts did not
  match the card before, so count first: one counter in the ray shader for "asked but not listed" settles it.
- **Difficulty:** High (touches the tracer, the steadying, the haze's feed, and relies on a pixel's row parity as well
  as its column's, which `trace/depth.comp` warns about)
- **Risk:** Medium
- **Confidence:** Verified in code that unlisted lamps light nothing at the pixel and are still asked; the size of the
  gain is Suspected

### LMP8. Choosing a few lamps per pixel by weight, with resampling (the ReSTIR family)
- **Files:** java/gfx/vk/TracedSun.java:3824-3979, shaders/trace/lamps.comp:142-271
- **Open item:** O7
- **Description:** Noted because it fits, not as a recommendation for the approved look. The steadied picture is already
  one number: the share of the lamps' unshadowed light that arrives. That share can be estimated from one or two
  lamps a pixel, chosen with probability by their unshadowed weight, with candidates reused from neighbours and from
  last frame (resampled importance sampling), instead of one ray to each of 13. It would take lamp queries from about 9
  a pixel (77 million a frame) to 1 or 2.
- **Reasoning:** It is the standard answer to "many lights, one ray budget", and the only route to the 4.5 ms aim at
  native. But it **changes the picture**: different grain, a different steadying pass, and two present readers want
  per-lamp answers that it does not give (each lamp's own colour through glass, RT18, and the haze's per-lamp bit).
- **Expected impact:** The street: the lamps' 3.9 to 6 ms to perhaps 1 to 1.5 ms. A lower position of the quality
  slider at most, and a large piece of work.
- **Estimated gain:** 2.5 to 4 ms in the street at native (reasoned from the query count; not measured)
- **Difficulty:** High
- **Risk:** High
- **Confidence:** Suspected

### LMP6. A rule for Faint Lamp Rays that saves rays: faint lamps asked in turn
- **Files:** java/gfx/vk/TracedSun.java:3803-3823, 3833-3834, 3916, java/gfx/vk/LampKeeping.java:336-354, 746-750,
  shaders/trace/lamps.comp:273-403
- **Open item:** RT30, O7
- **Description:** The setting's second value needs the walk, and the walk costs more than the rays it spares (6.64 ms
  against 6.49). A rule that needs no walk and does send fewer rays: a lamp that gives a rough surface less than the
  share (a fiftieth) of its lamps' unshadowed light is asked at that pixel one frame in four, in a pattern that turns
  (so each frame a quarter of the pixels ask it), and strong lamps are asked every frame as now. The passes that read
  the answers already know how to take a lamp's answer only from the pixels that asked it: that is what Half in Turn's
  code in `lamps.comp` and `lighting.glsl` does, by a mask. The weight (`lampWeight`) and the rough bit exist.
- **Reasoning:** The project's count: faint lamps hold 1.3 of a pixel's 1.9 queries on rough surfaces in the model
  street, about 70%. Unlike Half in Turn, which halves every lamp and shows as grain at the pools' edges, this thins
  only lamps that each give under 2% of the light, where grain is a fiftieth as visible, and never leaks light or
  darkens (it still sends true rays).
- **Expected impact:** The street, and any place with many overlapping lamps. **Changes the picture** (a faint lamp's
  shadow edge is steadied from a quarter of the samples): a position for the quality slider, O7. It overlaps LMP4
  (the unlisted lamps are mostly the faint ones); the two are not to be added together.
- **Estimated gain:** about half the lamp queries and their set-up on rough surfaces: 1 to 1.5 ms in the street at
  native, reasoned from the model's shares; to be measured.
- **Difficulty:** Medium
- **Risk:** Medium (visible only as slower settling of faint shadows; the gold floor is untouched by the rough bit)
- **Confidence:** Verified in code that the pieces exist; the gain is Suspected

### RT-A5. Every sunlit pixel sends two sun rays (and two far rays) every frame, settled or not
- **Files:** gfx/vk/TracedSun.java:3480-3499, 3437-3470, 3779-3780; shaders/trace/denoise.frag:49-64, 77-82
- **Open item:** O7 (it changes the picture slightly in motion)
- **Description:** `sunArrives` always sends the middle ray and one edge ray, and two more where they disagree. For a
  pixel in open sunlight both go their full 1,024 blocks and meet nothing, and each then asks far terrain as well
  (`sunRay` ends in `farBlocked`): up to four queries to learn "lit", every frame, for most of a daylight picture. The
  second ray exists to find shadow edges, and the steadied answer of the frame before already says where the edges are.
- **Reasoning:** The usual cure is to send the edge ray only where last frame's steadied answer, found again where the
  pixel was, is not wholly lit or wholly dark within a few pixels (or is unknown: newly in view). `trace/depth.comp`
  has spare whole numbers in the start's fourth value to carry the bit. Standing still the picture is the same: every
  pixel in or near a soft edge still gets all its rays. It is not the same in motion: the outer part of a penumbra,
  where only the edge ray is ever stopped, is found a frame or a few late as a shadow advances into lit ground, so a
  fast-moving shadow's leading edge is a little harder. That is a change to an approved look, small as it is, so it
  belongs to the quality slider unless the owner passes it.
- **Expected impact:** Roughly half the sun's queries on settled pixels, by day, in every scene; nothing at penumbrae.
- **Estimated gain:** Reasoned, not measured: 0.3 to 0.7 ms of the 2.3 ms "sun's rays and base" at native 3840x2160
  over the lake; 0.15 to 0.3 ms at DLSS quality.
- **Difficulty:** Medium
- **Risk:** Medium (changes the picture in motion; needs last frame's answer where the starts are stored)
- **Confidence:** Verified in code (the ray counts); the gain is Suspected

### RT-A3. The sun's maps are traced every frame, 2.1 million texels, whether or not anything changed or reads them
- **Files:** terrain/TerrainRenderer.java:2331-2333, 2343-2344, 2486-2500, 1554-1568; gfx/vk/TracedSun.java:1667-1674,
  3523-3554; terrain/SunTracer.java:245
- **Open item:** none (RT1 and RT2 are the items that made them)
- **Description:** `traceSun` asks for the sun's maps unconditionally every frame, and the tracer sends a ray for each
  texel of two 1024 by 1024 maps: a nearest-hit query over the map's whole depth, then for every texel not shaded at
  the start a `farBlocked` query (reach 4,096) or a `farExit` query. Then two full-size depth fills
  (`trace/sunmap.frag`). The drawn maps they replace are redrawn only when stale (`map.stale`: the grid stepped, the
  sun moved, terrain changed in the picture); the traced ones have no such test, and are traced even when light shafts
  are off and no hand is drawn.
- **Reasoning:** 2.1 million texels is as many rays as the whole screen at DLSS performance and more than half of it at
  DLSS quality, and the count does not fall with the render size. Phase 13 put them at "about 0.1 ms", before far
  terrain added one or two queries a texel. The sun moves in ticks (twenty a second at most) and the maps' grid in
  steps, so at 200 frames a second most frames trace the same picture again, but for the camera's remainder within a
  step, which the drawn maps already carry in the reading matrix and not in the picture.
- **Expected impact:** Trace a map only when the drawn map would be stale (the same test, plus block entities' and
  Flywheel's parts' changes, which are in these rays' mask), from the stepped view as the drawn maps are, and not at
  all in a frame nothing reads them. The picture is what the drawn-map path already gives: light shafts and the hand's
  shadow only; to be looked at in the shafts.
- **Estimated gain:** The maps' line of the frame report (VK_RAYS_MAPS) on about nine frames in ten at 200 fps: 0.1 ms
  by the phase 13 figure, likely more now with far terrain; plus two 1024-square depth fills. Not measured.
- **Difficulty:** Medium
- **Risk:** Low
- **Confidence:** Verified in code

### RT-A4. Far terrain shares the top level with everything else, though no ray ever asks for both
- **Files:** gfx/vk/TracedSun.java:185, 1984-2002, 2021-2042, 2990-3008, 3013-3028, 3274-3296, 3387, 3442, 3469
- **Open item:** none (RT8 built it; O7 lists its cost, 1.0 ms at native over the lake)
- **Description:** Far patches are instances of the one top level, in a mask bit (`0x20`) that is in no other ray's
  mask; the three far queries (`farBlocked`, `farExit`, `farMeet`) ask that bit alone. So a far ray, which starts in the
  middle of the loaded sections, finds its way through the part of the tree that holds thousands of sections it may
  not meet, and every near ray passes the far patches' boxes, which overlap the near world wherever a patch is partly
  covered. The earlier note rejected two top levels because every ray would become two queries; here the rays are two
  queries already.
- **Reasoning:** The shader's own comments say a query's cost is mostly in finding its way down the structure. A top
  level of a few hundred far patches is a much shallower tree for the far queries, and the main one loses a tenth of
  its instances and its largest, most overlapping boxes. Same structures, same transforms, same rays: the answers are
  the same to the bit. A sun ray that arrives pays a far query each (two to four a lit pixel, RT-A5), every mirrored
  pixel pays one, every unshaded map texel one.
- **Expected impact:** Cheaper far queries in every scene with Traced Far Terrain on; a smaller per-frame build of the
  main top level. The far top level changes only when a patch is built, shown otherwise or the camera moves, and is
  small enough to build each frame without care.
- **Estimated gain:** Not estimable from code; some part of the 1.0 ms far terrain costs at native over the lake. A
  cheap experiment: one more binding and a second structure.
- **Difficulty:** Medium
- **Risk:** Low
- **Confidence:** Suspected (the sharing is verified; that it costs measurably is reasoned)

### LMP5. The grids of blocks are still made every frame, though the walk that read them is off
- **Files:** java/gfx/vk/LampKeeping.java:2655-2716 (sections chosen, cleared and marked), 2845-2849 (2,197 states
  written), 2856 (the shapes' grid filled, 1.1 MB), 947-957 and 1055-1066 (blocks marked for every quad), 1114-1120
  (clears), 732-745 (the only reader by default: none)
- **Open item:** RT30
- **Description:** Since the fourth round the ray shader is compiled without the walk (`LAMP_WALK` 0); `clearUntil` runs
  only for a faint lamp under `tracedFaintLamps 2`, which is off by default, and the volumes are off. Nothing else reads
  the terrain's grid, the shapes' grid or the window's states. `record` still does all of it whenever lamps are kept:
  up to 32 sections a frame cleared and their quads and their 26 neighbours' marked again (every time a section is
  stored, and for 169 or more sections each time the camera crosses into another section); the shapes' grid filled with
  noughts and every shape's and moving structure's quad marking its blocks with atomics; `Window.chosen` and
  `Window.known` walking 2,197 places and allocating lists and arrays; 2,200 state words written. Only the hashing
  half of the shapes' jobs, `JOB_TERRAIN` and `JOB_COMPARE` are needed by what runs.
- **Reasoning:** It is GPU work inside "frame rays" and CPU work in the tracer's recording, every frame, for data with
  no reader at the default settings. It is largest while moving and while sections are being stored, which the
  standing-still measurements did not include.
- **Expected impact:** Any scene with lamps and ray tracing on; most while walking or flying and where sections are
  re-stored (the street's light updates).
- **Estimated gain:** about 0.05 to 0.3 ms of GPU a frame in frames that mark sections (hundreds of thousands to a
  million quads marked), a few hundredths standing still; CPU about 0.01 to 0.03 ms a frame. Not measured. 2.25 MB of
  VRAM if the grids go altogether (see LMP16).
- **Difficulty:** Low (skip the grid work unless the walk or the faint rule will read it this frame); it disappears
  with the walk if RT30 removes it
- **Risk:** Low (the picture cannot change: nothing reads the grids)
- **Confidence:** Verified in code

### LMP7. Quads with holes could be answered by the acceleration structure itself (opacity micromaps)
- **Files:** java/gfx/vk/TracedSun.java:2822-2876, 2894-2912, java/gfx/vk/LampKeeping.java:763-771
- **Open item:** none
- **Description:** A ray that meets a quad with holes (leaves, lanterns, torches, bars, glass) stops the hardware
  traversal and runs `solidThere` in the shader: the section table, three vertex words and an atlas texel, for each
  such candidate. The project measured this for lamps at 0.2 ms (`lampMeasure 8`). `VK_EXT_opacity_micromap`, which
  the target card supports, stores the texture's holes on the triangles so that fully solid and fully open parts are
  settled without the shader; only texels marked unknown still call it, so the answers stay the same.
- **Reasoning:** Picture-neutral if the four-state form is used (unknown parts keep the present test). It helps the
  sun's rays and the mirrored rays through leaves at least as much as the lamps'.
- **Expected impact:** Scenes with foliage, bars, lanterns in the rays' way.
- **Estimated gain:** up to 0.2 ms for the lamps in the street (measured upper bound from the project's own switch);
  the sun's share is not estimable from the code I read.
- **Difficulty:** High (a micromap for each cut-out texture, attached at each section's build; more build time and
  memory)
- **Risk:** Medium
- **Confidence:** Verified in code (what is asked of the shader); the gain is the project's own measurement of the bound

### RT-A2. The top level is built in full every frame: the refit left over from RT25, assessed
- **Files:** gfx/vk/TracedSun.java:766-776, 1615-1624, 889-909, 1562-1602; gfx/vk/PlacedRun.java:304-330, 358-397
- **Open item:** RT25 (left over), RT9
- **Description:** One top-level structure, built anew each frame with `PREFER_FAST_TRACE` and no `ALLOW_UPDATE`, over
  every section, far patch, moving structure and the three shape sets. Every instance's place is relative to the
  camera, so every transform changes whenever the camera moves at all. `docs/phases/15-placing-the-top-level.md` weighed
  a refit and left it as "worth trying"; open-items gives the build as 0.17 to 0.20 ms GPU.
- **Reasoning:** My assessment of the refit:
  - *It is valid and loses no quality for the common case.* A moving camera shifts every instance by the same amount; a
    refit follows that exactly and the tree it keeps is as good as the one built, because the tree depends only on how
    the instances lie relative to one another.
  - *When it may be used.* Only in a frame where the instance count is the same as at the last build and no instance
    slot was given to a different structure. A changed reference in the same slot is legal for an update (compaction
    swaps a section's structure for its copy, same bounds: harmless), but `PlacedRun.remove` moves the last entry into
    the freed slot, and a remove and a put in one frame keep the count while one slot now holds a far-off section: legal,
    but the refitted box round it is then huge. So the rule has to be "no put of a new key and no remove since the last
    build", which `PlacedRun` can report, not "same count". The shapes' structures are rebuilt in place most frames
    (the player is always given), which is exactly what an update is for. A full build should also be forced every so
    many frames, and whenever a moving structure has travelled far.
  - *What it saves.* A refit is typically a fraction of a build, so of 0.17 to 0.20 ms perhaps 0.10 to 0.15 ms, and only
    in frames with no section built, compacted into a new slot or let go of. Flying, or while the world loads, nearly
    every frame changes the set and is a full build as now: the worst frame is not improved.
  - *What it risks.* `ALLOW_UPDATE` makes a somewhat larger structure and may make it slower to trace. The frame's rays
    are 4 to 9 ms and the build 0.2: a 2% slower traversal cancels the whole saving. This was the lesson of the
    fast-trace flag (15-cost-of-the-frames-rays). It must be judged by the "frame's rays" line, not the "top level" line.
  - *Where it matters more.* The build grows with the instance count. The 0.17 to 0.20 ms was read with about 4,400
    instances; a 32-chunk view has some 28,000 sections (RT9), where the build is presumably five to six times that,
    near 1 ms a frame. There a refit on still frames is worth having, and RT-A9 (fewer instances) is worth more.
- **Expected impact:** At the usual 4,000 to 8,000 sections: a small gain standing or walking in loaded terrain, none
  while sections stream. At 28,000 sections: possibly most of a millisecond on frames with no change.
- **Estimated gain:** 0.10 to 0.15 ms GPU a frame at about 4,400 instances, on frames with no change to the set
  (reasoned from the measured 0.17 to 0.20, not measured); not estimable at 28,000 without a reading of the build there.
  Verdict: try it, behind a switch, measured at a 32-chunk view first; do not expect it to move the worst case.
- **Difficulty:** Medium
- **Risk:** Medium (a slower traversal would cost more than is saved; a stale tree after many moves)
- **Confidence:** Verified in code (what is built and when); the gain is Suspected

### RT-A6. Leaves and plants are alpha-tested in the ray loop, seven buffer reads and an atlas read a candidate
- **Files:** gfx/vk/TracedSun.java:2345, 2822-2862, 2894-2912
- **Open item:** none
- **Description:** Quads with holes are a non-opaque geometry; each one a ray's box walk touches comes back to the
  shader, which reads the table entry, the quad's light word, its material, three corners' atlas places and then the
  atlas (`metThere`). In a forest a sun ray passes many leaf quads, most of them near misses of the alpha test or
  confirmed late.
- **Reasoning:** Opacity micromaps (`VK_EXT_opacity_micromap`, which RTX 40 and 50 cards have) put the alpha test in
  the structure: most candidates are settled by the card as opaque or clear, and only the texels at a leaf's edge come
  back to the shader. One micromap for each cut-out sprite of the atlas would serve every quad that shows it, so the
  memory is small and the baking is once per resource pack. The test's result is the same where the micromap is fine
  enough; the two-state form would move leaf edges by a fraction of a texel, the four-state form keeps the shader's
  test at the edges and changes nothing. Also smaller, and free: `NO_DUPLICATE_ANY_HIT` is needed for stained glass
  (it multiplies a colour) but not for quads with holes, whose test gives the same answer twice.
- **Expected impact:** Forests, jungles, tall grass, by day: fewer returns to the shader for every sun, lamp, mirrored
  and bounced ray. Nothing in a desert or a street.
- **Estimated gain:** Not estimable from code. Needs a reading in a forest first (there is none in the notes): if the
  frame's rays there are no dearer than over the lake, leave it.
- **Difficulty:** High
- **Risk:** Medium (a second path to keep for cards without the extension; LWJGL's binding to be checked)
- **Confidence:** Suspected


---

# Category 6: Memory Optimisations

Ranked by megabytes.

### TR9. About 380 MB of frame-sized targets are made at 3840x2160 whether or not their feature is on
- **Files:** `terrain/TerrainRenderer.java:3219-3221`, `terrain/TerrainRenderer.java:3230-3245`, `terrain/TerrainRenderer.java:2852-2858`
- **Open item:** none (the 63 MB is noted as left in `-fixes.md`)
- **Description:** `ensureGbuffer` makes, every time, targets only the tracer uses: the steadied sun (2 x R32F), its tint (2 x RGB10_A2), the gathered bounce (2 x RGBA16F), water's surface (R32F and a DEPTH32F). At 3840x2160 that is 63 + 63 + 127 + 63 = 316 MB, held with ray tracing off or failed. It also still makes the relight copy's two textures and framebuffer (63 MB) though the copy is used only with `-Daetheris.relightCopy=true`; `ensureForeignCopy` is an empty method. The lamps' pictures, the motion vectors and the lamps' reach for the air are already made on first use, so the pattern is in the file.
- **Reasoning:** The engine must be switchable to shadow maps; that configuration is the one for cards with less memory, and it carries the ray tracer's targets. Separately: the steadied sun is one number from 0 to 1 kept in 32 bits; 16 would halve its two targets (31.6 MB) and what the steadying pass reads and writes.
- **Expected impact:** 316 MB less video memory with rays off, 63 MB less always, at native 3840x2160 (about 44% of each at DLSS quality's render size). No frame-time effect.
- **Estimated gain:** 379 MB with rays off, 63 MB with rays on (arithmetic from the formats; not read from the driver).
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### VK8. Windows handles of shared images and semaphores stay open until the device closes, which keeps their video memory
- **Files:** `gfx/vk/VulkanDevice.java:1289-1293` (a shared image's release: no handle closed), `:1323-1331` (`exportMemory` keeps the handle), `:1215-1222` (the buffer kind that does close it, with the comment "a handle keeps the memory alive", `:1163-1165`), `:2077-2081`, `:2402`; `gfx/gl46/Gl46Sharing.java:410-427` (the import never closes the handle); makers: `gfx/vk/VulkanPresenter.java:123-165`, `integration/DlssUpscaling.java:231-266`, `gfx/vk/GeneratedFrames.java:145-204`, `gfx/vk/TracedSun.java:1325-1334`
- **Open item:** none (RT16's "not tried: resize")
- **Description:** Each shared image's memory is exported as an NT handle, which is put on a list and closed only when the device itself is closed. When the image is closed (a resize, a change of render scale or DLSS mode, a change of window size with presenting on) Vulkan frees its memory and OpenGL deletes its memory object, but the handle is still open. The Vulkan specification says such a handle holds a reference to the memory and must be closed by the application; the code says so itself for the arena's buffers, whose handles it does close at once. Shared semaphores' handles are kept the same way.
- **Reasoning:** Every resize therefore strands the previous size's pictures: at native 3840x2160 the tracer's two RGBA32F images are about 133 MB each, plus the lamps' image; DLSS at quality mode has about 77 MB in its four; the presenter 33 MB; frame generation its inputs. Dragging a window's edge makes dozens of sizes. The memory comes back only when traced shadows or the engine are switched off (the tracer's device) or when DLSS and presenting have both let go (the shared one).
- **Expected impact:** Video memory climbing by hundreds of megabytes per resize or mode change during a session, until the card is full and everything slows. No effect while the window keeps its size.
- **Estimated gain:** About 300 MB per resize at native 3840x2160 with rays on, about 230 MB at DLSS quality with rays (sizes worked out from the formats; not measured).
- **Difficulty:** Low (OpenGL keeps its own reference once it has imported, so the handle can be closed straight after the import, for images, buffers and semaphores alike)
- **Risk:** Low
- **Confidence:** Verified in code that the handles stay open; that an open handle keeps the memory is the specification's rule and the code's own comment, not measured here.

### FAR10. The far shadow map is 128 MB that is kept while rays answer for it
- **Files:** far/render/FarTerrainRenderer.java:100, far/render/FarTerrainRenderer.java:1564-1574, far/render/FarTerrainRenderer.java:1830-1834, terrain/TerrainRenderer.java:2033
- **Open item:** RT8 (far terrain in the ray scene), FR2
- **Description:** The far shadow map is two pictures of 4096 by 4096 in 32-bit depth: 64 MB each. They are made the
  first frame `updateShadow` is called wanted, and closed only when the renderer is. With Traced Far Terrain on, which
  is the default, the map is not drawn or read (`TerrainRenderer.java:2033`), but `updateShadow(false, ...)` only
  clears two flags: the pictures stay. The first frames of a session are without a traced answer, so the pictures are
  very likely made then and held from then on.
- **Reasoning:** RT8's own figures put far terrain in the ray scene at 281 MB; this is 128 MB more for the thing the
  rays replaced. Closing the pictures once the map has not been wanted for some seconds, and making them again when it
  is (they must be drawn again from nothing then in any case), gives it back. Separately, 16-bit depth would halve the
  map when it is in use: the depth it spans is about 4,600 blocks at a 96-chunk reach, 0.07 of a block a step, against
  texels 0.8 of a block across and a bias of a texel and a half; that one changes the numbers the picture is made
  from and needs looking at before it is kept.
- **Expected impact:** Video memory with ray tracing on.
- **Estimated gain:** 128 MB of VRAM while far terrain is traced; a further 64 MB while it is not, if 16-bit depth holds up
- **Difficulty:** Low
- **Risk:** Low for letting go; Medium for 16-bit depth (shadow acne to be judged by eye)
- **Confidence:** Verified in code that they are never let go; Suspected that they are made in a traced session (it depends on the first frames)

### RT-A8. Some 150 MB of build memory is held for good, and three frame-sized images are made whatever is switched on
- **Files:** gfx/vk/TracedSun.java:131, 595-598, 2308, 819-838, 1325-1336
- **Open item:** none
- **Description:** (a) The staging buffer is 96 MB (32 MB a frame slot) and the build scratch 48 MB, both allocated at
  start and never given back; after the world has loaded they carry a section's stained glass now and then. Each of the
  three shape sets also has its own build scratch and a structure sized for 60,000 quads, though their builds are one
  after another in one command buffer, with barriers between, and could share one scratch (or the sections' scratch,
  whose builds are finished by then). (b) `depthImage` makes the rays' image, the mirror image (both RGBA32F) and the
  lamps' colours' image (RG32UI) together, padded to 256: 3840 by 2304 at native 4K, 142 + 142 + 71 = 354 MB. The
  mirror image is made with traced reflections and bounced light both off, and the lamps' image with no lamp in the
  world.
- **Reasoning:** On a 32 GB card none of it matters. For the public release (B1, R-V.6) on 8 to 12 GB cards, 150 MB of
  idle build memory and up to 213 MB of images for features that are off are worth giving back: the build loop already
  stops at the staging slot's end and carries on next frame, so a smaller slot only spreads a loading burst over more
  frames.
- **Expected impact:** Memory only. A smaller scratch and staging slow the first seconds of loading a world slightly.
- **Estimated gain:** Up to about 100 MB (staging and scratch at a third of their size, one shared shapes scratch,
  whose size is the driver's and not known from code); 142 MB more with reflections and bounce off, 71 MB with no lamps.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (the sizes); the shapes' scratch size is the driver's

### RT-A7. Far terrain's vertices are kept whole in video memory, and the rays read six bytes a quad of them
- **Files:** gfx/vk/TracedSun.java:1214-1217, 2381-2389, 2981, 3287-3288; far/render/FarRayMesh.java:20-35
- **Open item:** none (RT8 gives the figure: 112 MB of vertices)
- **Description:** A far patch's quads are copied to the far slab at 32 bytes a quad (four corners of x, y, z and a
  word) and kept for the patch's life. After the build nothing reads the positions: a built structure does not refer
  to its vertex buffer, compaction does not, the lamps' keeping is not given the far book, and the shader reads only
  the fourth word of the first three corners (`farMeet`: colour, flags, light, face; `farPassedBy`: the face).
- **Reasoning:** 48 bits a quad are used of 256. Kept as one 8-byte record a quad beside the structure, with the
  positions in a short-lived buffer freed three frames after the build (as the first build is after compaction), the
  far vertices fall to a quarter. The rays' answers are the same: the same numbers are read from another place.
- **Expected impact:** Video memory, wherever Traced Far Terrain is on; more with longer far views.
- **Estimated gain:** About 84 MB of the 112 MB measured in RT8 (422 patches, 7.4 million triangles).
- **Difficulty:** Medium
- **Risk:** Low
- **Confidence:** Verified in code

### TR10. The culled-command buffer is sized lists x mesh buffers x slots, and nothing about culling ever shrinks
- **Files:** `terrain/TerrainRenderer.java:2059-2081`, `terrain/TerrainRenderer.java:190`, `terrain/TerrainRenderer.java:284`, `terrain/TerrainRenderer.java:1769`, `shaders/cull/sections.comp:39-42`, `terrain/SectionTable.java:38-39`, `terrain/SectionTable.java:85-90`
- **Open item:** none (in the earlier review's memory section; not acted on)
- **Description:** Each of the five lists has room for every slot in every mesh buffer, though a section is in exactly one buffer: 5 x `blockCapacity` x `slotCapacity` x 20 bytes. Both factors grow with the world and both are rounded up to powers of two. `slotCount` is the highest slot ever used, the table's capacity only doubles, and `blockCapacity` only grows, so the buffers stay at the largest world visited for as long as the engine is on. Beyond 64 mesh buffers (4 GB of mesh, a limit the phase notes record) `sections` is false and no solid terrain is drawn, without a line in the log.
- **Reasoning:** With 32,768 slots: 13 MB at 4 mesh buffers, 52 MB at 16, 105 MB at 32, and 839 MB at the limit of 64 with 131,072 slots. What is needed is one stretch per buffer as long as that buffer's section count: 5 x slots x 20 bytes in all, 3.3 MB at 32,768 slots (`sectionsInBlock` already has the counts; the stretches' starts go in a small buffer the shader reads).
- **Expected impact:** Tens to a hundred megabytes of video memory back at 32 chunks and far more beyond; no frame-time effect. How many mesh buffers a 32-chunk world fills was not measured here (about 17 if a section averages 38 KB, which is a guess from RT19's figures).
- **Estimated gain:** Roughly 50 to 100 MB at 32 chunks (Suspected: depends on mesh buffers in use); exact by the formula above.
- **Difficulty:** Medium
- **Risk:** Medium (a wrong stretch overwrites another buffer's commands: wrong geometry drawn)
- **Confidence:** Verified in code (the sizing); the megabytes at 32 chunks are Suspected

### FAR11. Patches wholly under the game's own terrain are meshed, held and meshed again
- **Files:** far/render/FarTerrainRenderer.java:612-630, far/render/FarTerrainRenderer.java:958-973, far/render/FarTerrainRenderer.java:1284, far/render/FarTerrainRenderer.java:908-910, far/render/FarRings.java:53-58
- **Open item:** none
- **Description:** `select` wants every level-0 patch out to the detail distance, the camera's own included
  (`FarRings.wants` has no inner edge for level 0). `hidden` then keeps the ones wholly under loaded chunks out of the
  draw and out of the ray scene, but they are still asked for, meshed, sent to the GPU and kept; and because their
  tiles are the ones that change (they are the loaded chunks), they are the patches meshed again most often.
- **Reasoning:** At a render distance of 12 that is about 16 patches; at 32 chunks, where the game's terrain reaches
  past the detail distance of 384 blocks, it is nearly all of the 150 or so level-0 patches. By RT8's figures a patch
  averages about 0.22 MB of quads, so some 4 MB at 12 chunks and 30 to 50 MB at 32, with their meshing at the start
  and at every change. They are held so that far terrain is there the instant a chunk is not (a chunk not yet built,
  the render distance turned down, chunks reloaded). Letting go of those more than a patch or two inside the edge
  keeps the first of those; the other two would show the coarser level for the tenth of a second it takes to mesh,
  and only if the coarser patch under them is kept, which today it is not once the finer is whole.
- **Expected impact:** Video memory and worker time, more the longer the game's own render distance.
- **Estimated gain:** about 4 MB of VRAM at 12 chunks and 30 to 50 MB at 32 (worked out from RT8's totals, not measured), and the meshing of those patches
- **Difficulty:** Medium
- **Risk:** Medium (the join with the game's terrain when chunks vanish at once must not open; to be seen by the owner)
- **Confidence:** Verified in code; the sizes are estimates

### TR11. A terrain vertex is 28 bytes, 11 of them the same at all four corners; mesh buffers on the CPU side are left to the collector
- **Files:** `mesh/TerrainVertex.java:9-22`, `mesh/QuadWriter.java:96-103`, `mesh/QuadWriter.java:125-133`, `mesh/QuadWriter.java:143-149`, `terrain/TerrainStreamer.java:78-80`
- **Open item:** none
- **Description:** A quad is 112 bytes with no index data of its own (one shared pattern). Flags, normal, tangent, the reserved byte and the opposite corner's texture coordinates are per quad and written into all four vertices (`finishQuad`); the material is too, except on water where it carries the shore distance. Moved to a 16-byte record a quad, fetched by `gl_VertexID / 4`, a quad is 4 x 20 + 16 = 96 bytes. On the CPU side every finished mesh is a fresh `ByteBuffer.allocateDirect` (one or two a section); the solid one is garbage as soon as it is uploaded, and its native memory comes back only when the collector gets to it. Blended meshes are kept whole on the CPU for re-sorting, with 12 bytes a quad of centres, by design.
- **Reasoning:** Mesh is the largest thing the engine holds at a long view distance, and the tracer reads the same bytes (positions at a stride, which a new stride does not break). The saving is modest for the work: this is a note for when the vertex format is next opened (TR6 would open it), not a task of its own.
- **Expected impact:** About 14% of near-terrain mesh memory: 150 MB in a gigabyte. While a 32-chunk world loads, a gigabyte or more of direct buffers passes through the collector's hands; freeing them explicitly once stored would make that memory's return prompt.
- **Estimated gain:** About 14% of mesh memory (arithmetic); the direct-buffer effect is not estimable from code.
- **Difficulty:** Medium to High (vertex), Low (explicit free)
- **Risk:** Medium (vertex: mesher, three vertex shaders, the tracer and moving structures share the layout)
- **Confidence:** Verified in code (the layout and allocations); effects Suspected

### LMP10. The lamps' answers for the air are kept as four 32-bit floats a pixel
- **Files:** java/terrain/TerrainRenderer.java:2422-2425, shaders/trace/lamps.comp:61, 408-425, 522-527,
  shaders/sky/volumetric.frag:199-201
- **Open item:** none
- **Description:** `airLamps` is RGBA32F at half the frame's size: 16 bytes a pixel, 33 MB at 3840x2160, to hold 63
  bits and a count of 0 to 4 (three numbers of 21 bits and one small number, as floats). Two 32-bit whole numbers
  hold the same (8 bytes).
- **Reasoning:** Plain VRAM, and half the bytes for the pass to write and the haze to read.
- **Expected impact:** Whenever the light in the air is on with lamps and rays.
- **Estimated gain:** 16.6 MB at native 3840x2160
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### LMP9. A lamp's picture uses 32 bits a texel for shares known to a forty-eighth
- **Files:** java/gfx/vk/LampKeeping.java:73-78, 377-381, 478-484, 842-846, 2462
- **Open item:** RT28 ("the picture in 8-bit shares", listed there as untried)
- **Description:** Each texel holds two shares of 16 bits (of 65,534), made from 48 places on the ball, so the share has
  about 48 distinct steps before the thrown-down weighting; it is then used only as the chance of a yes or no. Eight
  bits a share (254 steps and one value for "not known") lose nothing that can be seen: the error is at most 0.2% of a
  chance, under the 0.3 to 0.9% the model tests found the picture already differs from whole rays by. 64 pictures are
  25.2 MB today.
- **Reasoning:** Half the memory, and four texels then fit where two did, which is what the 0.73 ms of picture reads
  wait on. The same 25 MB could instead hold 128 pictures: the street has about 150 lamps and 64 slots, so walking down
  it and back makes every picture again (11 million short rays each).
- **Expected impact:** 12.6 MB of VRAM, or twice the slots for the same; a little off the picture reads.
- **Estimated gain:** 12.6 MB; the time is not estimable from code (part of LMP11's)
- **Difficulty:** Low
- **Risk:** Low (statistically the same picture; not bit for bit)
- **Confidence:** Verified in code

### INT-10. Static fields keep the last world alive after it is left, and some of the capture's memory is taken with the engine never on
- **Files:** `integration/AetherisClient.java:284, 446, 747, 1235-1246`, `integration/AutoExposure.java:48`, `integration/PortalCrossing.java:35`, `crossing/CrossingStrength.java:65`, `compat/flywheel/FlywheelGuest.java:23, 34`, `integration/BlockEntityCapture.java:62, 89-92`, `integration/ReusedShapes.java:70`, `integration/EntityCapture.java:55, 125-130`, `integration/ShapeWriter.java:150-171`
- **Open item:** none
- **Description:** `levelChanged()` (from `LevelRenderer.setLevel`, also when the world is closed) clears the streamer, the moving structures and `EntityCapture`, and nothing else. Still holding the old `ClientLevel`, directly or through a player, block entity or frame context: `skyLevel` and `upscaledLevel` (set only while the engine draws a world), `gridLevel`, `AutoExposure.meteredLevel`, `CrossingStrength.player` (the `LocalPlayer`), `FlywheelGuest.INSTANCE.context` (a record of the level, the level renderer and the camera), and `BlockEntityCapture`'s `ReusedShapes` entries, keyed by `BlockEntity` (its `forget` is not called here, and with rays off its `update` returns before anything is dropped). At the title screen, and through the loading of the next world, the whole previous world stays reachable; with the engine switched off after use, for the rest of the session. Separately, `levelChanged` calls `EntityCapture.forget()` whether or not the engine was ever on, which loads the class and allocates its writer: two sets of direct buffers for 60,000 quads, about 6.7 MB, never freed; the block entities' writer and schedule are another 10 MB once the engine has run.
- **Reasoning:** A client world at a long render distance is the game's largest heap object. Holding the old one while the new one loads doubles the peak, which is where a tight heap fails. "Off renders the game exactly as vanilla" should also mean nothing of the mod's is held.
- **Expected impact:** Higher heap at the title screen and during world changes; longer collections. At 32 chunks the pinned world is of the order of 100 to 400 MB (a judgement of what a client world holds, not measured).
- **Estimated gain:** That heap, once, at each change of world; about 7 MB of direct memory in vanilla mode.
- **Difficulty:** Low (null those fields and call `BlockEntityCapture.forget()`, `PortalCrossing.standAside` and `FlywheelGuest.close` in `levelChanged`; make the writers when a tracer first exists)
- **Risk:** Low
- **Confidence:** Verified in code for the references; the megabytes are an estimate

### FAR12. Region files: a cheap part of FT1 is to give back the free end of a file when it is closed
- **Files:** far/store/RegionFile.java:293-304, far/store/RegionFile.java:423-437
- **Open item:** FT1
- **Description:** FT1 stands: nothing truncates a region file. What the code does do bounds the growth: a record
  goes into the first hole large enough (`claim`), and a replaced record's sectors are free at once, so a file grows
  only when no hole fits. What is left over is holes inside the file and free sectors at its end.
- **Reasoning:** The free sectors at the end can be given back with one `truncate` to the last taken sector when the
  file is closed or let go idle (`close`), with the lock already held and no record moved: no new way to lose a tile.
  Holes inside need the compaction FT1 names. FAR13 removes most of the rewriting that makes holes in the first
  place.
- **Expected impact:** Disk only.
- **Estimated gain:** not estimable from code
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code


---

# Category 7: Large View Distance Optimisations

Ranked by how soon a long view distance meets them.

### FAR13. A tile captured again with nothing changed is treated as a change, all the way to the GPU
- **Files:** far/FarTile.java:135-137, far/store/FarStore.java:488-506, far/store/FarStore.java:521-536, integration/far/server/FarServer.java:318-320, integration/far/capture/client/ClientFarCapture.java:98-101, integration/AetherisClient.java:100-101, far/render/FarTerrainRenderer.java:524-537
- **Open item:** FG5, FT1, FT6
- **Description:** Whether a tile replaces the one held is decided by kind and stamp alone (`FarTile.replaces`,
  `Offer.apply`); what is in the tile is never compared. The server captures a chunk every time the game saves it
  (`FarServer.java:318-320`), whatever made the chunk need saving: a furnace, a hopper, a crop, a block changed deep
  underground that far terrain does not keep. On a server without the mod the client captures every chunk that loads
  (`ClientFarCapture.chunkLoaded`; that capture runs only in the link's LOCAL mode), so walking back over ground
  already seen captures it all again. Each such tile has a later stamp, so it is taken: it is encoded and written to
  its region file, its parent is marked owed and rebuilt, and so on up eight levels, each written; and every listener
  is told, so the renderer marks dirty each patch that used the tile (up to four at level 0, for a tile on a patch's
  corner, and one or more at each coarser level in use), meshes them again, sends them to the GPU again, gives the
  tracer their quads again (a structure built again for each) and, with `meshVersion` moved on, draws the far shadow
  map again.
- **Reasoning:** For a tile that came out the same, all of that is for nothing, and it is the commonest case: most
  saves of a chunk do not change what can be seen from far away. Comparing the new tile's runs and palette with the
  held tile's before taking it (two array comparisons, when the held tile is in the cache; a hash of the content kept
  in the slot would cover the tile that is only on disk) stops the whole chain at its first step: the stamp can be
  brought up to date without a write or an announcement. This is the larger part of what FG5's debounce is for, it
  takes away most of the rewriting behind FT1's holes, and it removes work from the store's writers (FT6).
- **Expected impact:** Singleplayer and servers: worker time, disk writes, GPU uploads and rebuilt ray structures in
  the background of ordinary play near the player, and on a server without the mod at every chunk that loads while
  moving. Frame-time steadiness more than average frame time.
- **Estimated gain:** not estimable from code as milliseconds a frame. For each unchanged recapture: about nine encodes and writes and eight reductions on the store's workers (some 1 to 1.5 ms of worker time by the store's own figures), four to eight patches meshed and sent again (about 0.2 MB each, against a budget of 1.5 MB a frame), and as many ray structures built again
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### FAR14. A patch is meshed again for each tile that arrives, with no wait for the rest
- **Files:** far/render/FarTerrainRenderer.java:524-537, far/render/FarTerrainRenderer.java:596-603, far/render/FarTerrainRenderer.java:680-698, far/render/FarTerrainRenderer.java:820-839, far/render/FarTerrainRenderer.java:1659-1660, far/store/FarStore.java:85, far/store/FarStore.java:699-703
- **Open item:** none
- **Description:** A patch is made from 36 tiles (its own 16 and the ring round them). `tileChanged` marks it dirty
  for any one of them, and `schedule` hands a dirty patch to a worker as soon as one is free and the patch is not
  already out. The only coalescing is that a patch out with a worker waits for it to come back. While ground is being
  generated a tile arrives up to three times (rough, then generated, then seen), the coarser levels are rebuilt every
  0.2 to 3.2 seconds as their children arrive, and each result is uploaded, given to the tracer and counted as a
  change to the far shadow map (drawn again every 0.4 seconds while meshes change, 700,000 triangles a frame).
- **Reasoning:** This is where flying fast or generating costs: the same patch goes through mesh, upload and ray
  structure many times over before its tiles are all there, and the upload allowance (1.5 MB and 0.4 ms a frame) is
  spent on meshes that are replaced a moment later. A patch that already has something drawn could wait until its
  tiles have been quiet for a short while (a quarter of a second, say, and no longer than a second or two in all)
  before it is meshed again; a patch with nothing drawn yet, or not yet whole, would go at once as now, so nothing
  appears later than it does today. The picture at rest is unchanged; a change to far terrain shows a fraction of a
  second later.
- **Expected impact:** Flying into ground not yet seen, and the first minutes in a new world: fewer uploads and ray
  structure builds a second, steadier frames.
- **Estimated gain:** not estimable from code (the overlay's "meshed" count and "sent" figures before and after would show it)
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### FAR16. How the scheme scales, and the two places it spends more than the picture needs
- **Files:** far/render/FarRings.java:27-58, far/render/FarTerrainRenderer.java:612-670, far/render/FarTerrainRenderer.java:649, far/render/FarTerrainRenderer.java:908-910, far/render/FarRayMesh.java:35, far/render/FarMesher.java:363-409, integration/AetherisConfig.java:204-207, integration/far/FarFrontier.java:104-119
- **Open item:** FR4, O7, RT8
- **Description:** The answer to "is it O(N)": no. Levels are rings; each ring is the same number of patches whatever
  its level (a patch is 64 columns, and a ring is about six patches in radius at a detail of 384), so the patches held
  grow with the logarithm of the reach, not its square: about 150 at level 0 and 110 to 150 for each level after, 422
  measured at 96 chunks. Video memory for meshes, the meshing and the per-frame walk follow that. The mesh is merged
  (tops plane by plane, sides along their lines), a quad is 16 bytes fetched by number with no vertex buffer, draws
  are multi-draw indirect with one call for each arena buffer and kind of shader, and culling is a box a patch. What
  does grow with the square of the reach is on the server's side and by design: the chunks `FarFrontier` has the game
  generate for real (51,000 at 128 chunks, saved in the world: FG4) and the level-0 tiles of them.
  Two places spend more than the picture needs. (1) The level is chosen by distance over the ground alone
  (`FarRings.nearest`, `Patch.distance`): the camera's height is not in it. Flying 250 blocks above the ground, the
  ground at the edge of level 0 is 458 blocks away, not 384, and a level-0 ring of 291 blocks would put columns of the
  very same size on the screen there: about 0.57 of the level-0 patches, and likewise each ring after. (2) The ray
  scene is given every patch at the level it is drawn at (`wantedInRays`), at 32 bytes a quad: RT8's 7.4 million
  triangles, 112 MB of vertices and 169 MB of structures. A shadow cast from 400 blocks and more away, and a hill in
  a lake's reflection, do not need a column a block wide.
- **Reasoning:** (1) keeps the rule the approved look was dialled in by (a column never smaller on the screen than at
  the edge of level 0) and only stops drawing finer than that from the air; it changes which level is seen where
  while flying high, so it is the owner's to see. (2) is a change of picture (far shadows and mirrored hills made from
  columns twice as wide) and belongs to the quality slider; it would cut the far part of the ray scene to about a
  quarter.
- **Expected impact:** (1) flying high with a long view, which is the heaviest view far terrain has; (2) video memory
  and the far terrain share of the frame's rays (measured at 1.0 ms at native 3840x2160 over the lake).
- **Estimated gain:** (1) up to about 40% of far terrain's triangles from 250 blocks up, nothing on the ground (worked out, not measured; the far stage is 0.32 ms of GPU at the horizon); (2) about 200 MB of VRAM, and a part of that 1.0 ms that is not estimable from code
- **Difficulty:** Low for (1); Medium for (2)
- **Risk:** Medium for both (each changes what is shown or shaded; (2) is for O7)
- **Confidence:** Verified in code for the scheme; the gains are estimates

### TR12. What still grows with loaded sections, not visible ones, at 32 chunks and more
- **Files:** `terrain/SectionTable.java:80-83`, `terrain/SectionTable.java:129-131`, `terrain/TerrainRenderer.java:2083-2086`, `terrain/TerrainRenderer.java:1256`, `terrain/TerrainRenderer.java:1599`, `terrain/TerrainStreamer.java:271-284`, `terrain/DirtyQueue.java:134-171`
- **Open item:** none (E3 measured the culling dispatch itself as free and it is not questioned here)
- **Description:** A ledger, so the answer to "loaded or visible" is in one place. Solid terrain is visible-only on the CPU: the table is sent only where it changed and the GPU chooses. What is left that follows the loaded count: (1) the blocked-set walk per section announced (TR3) and (2) the blended walks (TR4), which are the two that matter; (3) the section table remembers its changes as one range from the lowest to the highest changed slot, and freed slots are reused from anywhere, so a frame that stores a few sections while flying sends up to the whole table (about 900 KB at 28,000 sections) through `glNamedBufferSubData`, where a handful of 32-byte slots changed; (4) a culling dispatch over every slot for each sun map redrawn and each of a light's six faces (eight more dispatches on such a frame; microseconds each by E3's figure); (5) choosing the lights goes through every loaded section that has a light whenever any such section is stored or released anywhere (known, left from the earlier review's finding 19); (6) `DirtyQueue.pass` goes through every waiting section when the camera enters another section (0.08 ms measured amortised; sound).
- **Reasoning:** Items 3 to 6 are each small; together with 1 and 2 they are everything on the CPU that a longer view distance makes dearer per frame. Nothing else was found: no per-frame list of all sections is built, sorted or walked for solid terrain.
- **Expected impact:** For (3): 0.03 to 0.1 ms on frames that store or release sections at 32 chunks, from keeping a few ranges or a list of changed slots in place of one range. The rest: as their own entries, or nothing.
- **Estimated gain:** (3) alone: 0.03 to 0.1 ms CPU on streaming frames (estimate: a copy of up to 1 MB and the driver's handling of a buffer in use).
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### RT-A9. One structure and one instance a section: the ray scene's per-frame cost grows with every loaded section
- **Files:** gfx/vk/TracedSun.java:147, 1866-1891, 2361-2366, 1615-1620
- **Open item:** RT9 (the limit is still a constant), RT25
- **Description:** Each 16-block section is a bottom-level structure and an instance. A 32-chunk view is 28,000
  instances, all rebuilt into the top level each frame (RT-A2) and all in the tree every query descends. Above 65,536
  the farthest sections are left out of the ray scene (`sectionsLeftOut`); far terrain is hidden where the game draws
  its own terrain, so I would expect nothing to cast for those sections (not verified: `FarTerrainRenderer` is not in
  my scope).
- **Reasoning:** Sections far from the camera change seldom and are met by few rays. Building those beyond some
  distance as one structure for a column of sections, or a cube of two by two by two, divides the instance count by
  four to eight where it is largest: a smaller top-level build every frame, a shallower tree for every query, and the
  limit put out of reach. The cost is a larger rebuild when a far block changes, and the table's entry for a structure
  must describe more than three geometries.
- **Expected impact:** Long view distances only (24 chunks and up). Nothing at the 4,000 to 8,000 sections the notes'
  measurements were made at.
- **Estimated gain:** Not estimable from code. Measure the top-level build and the frame's rays at 32 chunks before
  deciding; if the build there is near 1 ms, as the count suggests, this and RT-A2 are both worth doing.
- **Difficulty:** High
- **Risk:** Medium
- **Confidence:** Suspected

### SH3. Positions rebuilt from depth are a block coarse at 1000 blocks and worse beyond
- **Files:** terrain/gbuffer.frag:213; far/terrain.frag:242; terrain/resolve.frag:178-184; lib/terrain_frame.glsl:191-194; lib/lighting.glsl:293-313, 951; sky/volumetric.frag:346-348; upscale/motion.frag:27-31; far/cull.comp:74-77 (which already allows "a block or two")
- **Open item:** none
- **Description:** The G-buffer's depth layer holds `gl_FragCoord.z` as a 32-bit float and every pass rebuilds the position as `uInverseViewProjection * clip` followed by a divide. With the game's near plane of 0.05 blocks, depth is about 1 - 0.05/d, and floats next to 1 are 2^-24 apart, so the distance can be told only to about d squared x 1.2e-6 blocks: 0.05 at 200 blocks, 0.3 at 500, 1.2 at 1000, 4.8 at 2000, 19 at 4000. The matrix product adds as much again: the fourth row is the sum of two terms near 10 that cancel to 1/d. Far terrain is drawn into the same layer.
- **Reasoning:** A pixel at 1000 blocks covers about 0.65 blocks at 3840x2160, less than one step of depth. On ground seen at a glancing angle neighbouring rows differ by many steps and nothing shows. On a slope that faces the camera (a cliff, a far mountainside) whole runs of pixels share one depth and the derivative normal of SH2 becomes "facing the camera" with step lines between runs, so the ambient term of lib/lighting.glsl:951 is wrong on exactly the distant faces that far terrain exists to show. Lookups made from the position (the far shadow map, whose texels are under a block; cloud shadows; the mist's height) inherit the same error, and the cancellation in the matrix row changes as the camera turns, so the error is not steady.
- **Expected impact:** Suspected: grain or bands in the shade of far cliffs, and far shadow-map lookups that crawl when turning (rays off, or far terrain not in the rays). Cure: have the G-buffer shaders write the distance ahead (1 / gl_FragCoord.w, exact at any range) and rebuild the position as that distance times a view ray interpolated from the full-screen triangle's corners, the ray's basis worked out in doubles on the CPU. The few tests that compare the layer with the game's own depth to 3e-7 (foreign/light.frag:78, bloom/bright.frag:32, upscale/motion.frag:42) need the raw depth as well: either keep it beside the distance (RG32F, 33 MB more at 3840x2160) or compare distances with a tolerance that grows as d squared. The stored face direction of SH2 removes the derivative normal's part of the problem without any of this.
- **Estimated gain:** n/a (picture). The ray form is also cheaper than a matrix product and a divide in the six passes that rebuild positions; not estimable from code.
- **Difficulty:** Medium
- **Risk:** Medium (many readers of the layer; the tracer reads it too and is outside this review)
- **Confidence:** Verified in code (the arithmetic, assuming the game's 0.05 near plane, which GameRendererMixin's hook on the far plane does not change); the visible effect is Suspected

### FAR15. The server's default ceiling on subscriptions is about what one client wants at the default reach
- **Files:** integration/far/server/FarServerLimits.java:28, integration/far/net/FarClientLink.java:286-298, integration/far/net/FarClientLink.java:374-388, far/render/FarTerrainRenderer.java:710-722, far/render/FarRings.java:46-58
- **Open item:** FS6
- **Description:** A server lets a player subscribe to 8,192 tiles by default. The client, once it holds more than
  seven eighths of the ceiling (7,168), drops the farthest until it holds three quarters (6,144) (`tidy`). What the
  renderer wants, worked out from `FarRings` at the default detail of 384 blocks: about 2,700 to 3,200 tiles at level
  0, as many at level 1, and at a reach of 96 chunks some 1,800 to 2,200 at level 2: 6,800 to 8,300 in all, with the
  ring of tiles round each patch on top. At 128 chunks a fourth level adds about a thousand, and level 2 is whole:
  9,000 to 10,000.
- **Reasoning:** So at the default reach the client sits at the point where it starts dropping subscriptions, and at
  128 chunks it is over the ceiling outright. A tile dropped this way is no longer kept up to date by the server, and
  is asked for again only when its patch is next meshed; the farthest quarter of far terrain goes round that loop.
  The request queue (1,024) and the allowance (512 KB a second) are sized for this; the subscription ceiling is not.
  Either the default is raised to cover 128 chunks with room to spare (16,384 costs the server a set of that many
  numbers a player), or the client asks for the coarse far levels without subscribing where it is over.
- **Expected impact:** Multiplayer with the mod on the server: far terrain's outer ring going stale and being fetched
  again; bandwidth spent on re-asking.
- **Estimated gain:** n/a
- **Difficulty:** Low (the default); Medium (teaching the client to rank what it keeps)
- **Risk:** Low
- **Confidence:** Suspected (the ceiling and the trimming are verified; the count of tiles wanted is worked out from the rings, not counted in a running game)


---

# Category 8: Shader Review

The shader reviewer's entries first, sorted as fast wins, medium wins and architectural wins (the title says which),
then the lamps' and tracer's shaders and far terrain's. No change is proposed to `lib/rift.glsl`, `lib/endvoid.glsl` or
`crossing/crossing.frag`.

### SH4. Fast win: water walks the screen for a reflection and then discards it, and three more results are thrown away
- **Files:** terrain/forward.frag:180-189, 192; terrain/resolve.frag:76, 253-290; lib/lighting.glsl:346, 965
- **Open item:** none
- **Description:** (a) forward.frag calls `sceneReflection` (18 steps, each a depth read, then up to 5 more and a read of last frame) at line 180 and only afterwards, at 183-189, replaces the answer with the traced mirror where a ray hit. resolve.frag:313-314 asks the traced picture first and walks only where it has no answer; forward.frag has the order the other way round. (b) `mix(surroundings(...), seen.rgb, seen.a)` works out the stand-in sky (two `skyAtmosphere`, up to four scattering sums) even where `seen.a` is 1 and it is multiplied by nought: forward.frag:192, resolve.frag:76, lighting.glsl:965. (c) `sunArrives` ends `arrives * lightData.w * cloudShadow(position)`: the clouds' pattern (16 hashes) is worked out for pixels the rays or the maps have already put wholly in shadow. (d) resolve.frag reads the tracer's 16-byte picture, the lamps' colours and the steadied lamps at every terrain pixel though their contents are used only inside the lamp loops; with no light in range and no far lamps, nothing reads them.
- **Reasoning:** With rays on (the owner's configuration) every pixel of still water within 96 blocks that mirrors anything pays for both a ray and the walk. All four are pure reorderings: where the result is used it is the same number.
- **Expected impact:** Picture bit for bit the same. (a) and (b) in the blended stage over water; (c) in resolve wherever there is shadow under a cloudy sky; (d) by day away from lamps.
- **Estimated gain:** (a) 0.05 to 0.15 ms over a lake at native 3840x2160 with rays on; (b) to (d) 0.02 to 0.06 ms together. Reasoned, not measured.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### SH5. Fast win: the clouds' walk goes on through empty cells behind terrain
- **Files:** sky/clouds.frag:66-106 (the test at 71 is inside `if (isCloud > 0.0)`)
- **Open item:** none (E17 of docs/reviews/2026-11-29-efficiency.md; the fixes note left it to the far-terrain work and it is still as it was)
- **Description:** A line of sight that enters the cloud layer in front of terrain and meets terrain before leaving it keeps walking cells out to 1100 blocks (up to 64 cells, each a `cloudAt` of four noise readings); it stops only when it finds a cloud cell beyond the terrain. Empty cells behind a mountain are all walked.
- **Reasoning:** With far terrain the horizon is hills, so most lines of sight near the horizon end on terrain inside the layer's stretch. Putting the same test in the loop's condition gives the identical picture: anything found past the terrain is already thrown away.
- **Expected impact:** Clouds stage, views with hills against the sky.
- **Estimated gain:** 0.02 to 0.06 ms (the earlier review's estimate; more with far terrain than when it was made)
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### SH6. Fast win: numbers that are the same for the whole frame are worked out at every pixel
- **Files:** lib/lighting.glsl:862, 935, 179-182, 299-302, 366-370; foreign/light.frag:120-123, 188, 245; sky/clouds.frag:153-155, 164; lib/sky.glsl:393; sky/volumetric.frag:54-55, 63, 68, 114-115, 461; lib/look.glsl:22-43, 219-221
- **Open item:** none
- **Description:** (a) Every lit pixel reads the lightmap at two fixed texels, (0, 0) and with rays (240, 0), and raises each to the power 2.2; foreign/light.frag reads the same texel three times (121, 188, 245). (b) Every cloud pixel works out the sun's and moon's colour through the air (two `skyAirmass`, two `exp`) and `skyAtmosphere(straight up)`, which is already in the frame's block as `uSkyOverhead` and is used from there by lib/lighting.glsl:377. (c) The sky works out the sun's colour through the air per pixel (sky.glsl:393). (d) Each step of the light in the air multiplies the point by one or two shadow matrices, though the point is `direction * along`: the matrix times the direction and the matrix's last column can be had once a pixel, as lib/reflection.glsl:47 already does for its own walk; and `hazeAt` takes a cosine and a sine of the clock at every step. (e) `castShadow` and `farShadow` take the shadow matrix's rows apart and divide by their lengths per pixel. (f) The look's day, dark, twilight and sky measures are smoothsteps of uniforms, called a dozen times in a lit pixel.
- **Reasoning:** Most of these can be moved without a Java twin, by working them out in the full-screen triangle's vertex shader and handing them over as flat values: the same GLSL on the same card, three times a frame, bit for bit. (b)'s `uSkyOverhead` is the Java sum and may differ from the shader's in the last bit, far below a step of the screen.
- **Expected impact:** Resolve, clouds, shafts and sky, every scene. Picture the same.
- **Estimated gain:** 0.03 to 0.08 ms at native 3840x2160, most of it (a) in resolve and (d) in the shafts. Reasoned, not measured.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (a driver may already hoist part of (d) and (f))

### SH7. Fast win: bloom's first pass reads up to seven textures at each of sixteen places, most of them for nothing
- **Files:** bloom/bright.frag:28-50; terrain/TerrainRenderer.java:2747-2761, 2838-2840; also upscale/motion.frag:41, foreign/light.frag:76, terrain/resolve.frag:124, 127
- **Open item:** none
- **Description:** At a quarter of the frame's size, each pixel loops over 16 full-size pixels and reads the frame, the albedo's alpha, two depths, the light layer (for terrain), the blended glow, and for the hand the picture before the hand: about 55 million reads at 3840x2160, as many as six or seven a full-size pixel. Three things in it are waste. (a) The albedo's alpha is read only to ask "is there terrain", which the depth layer says by itself since it is cleared to 1 (TerrainRenderer.java:1760-1761; lib/reflection.glsl was moved to that in E10): `terrainDepth < 1` replaces it here, in motion.frag:41, foreign/light.frag:76 and the heat taps of resolve.frag. (b) While the hand is relit (`uPyramid.w`), lines 39-40 replace `glows` from the frame and the picture before the hand alone; the albedo, both depths, the light layer and the blended glow have been read and are discarded. (c) With a light held the whole chain (first pass, eight blurs, the full-size composite) runs a second time each frame.
- **Reasoning:** (a) and (b) are exact. For (b) the branch is on a uniform, so the pass keeps one path for all pixels.
- **Expected impact:** Every frame with bloom on; more with a torch in the hand.
- **Estimated gain:** 0.02 to 0.05 ms a frame; up to about 0.1 ms while a light is held. Reasoned, not measured.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### SH8. Fast win: the shadow shaders write depth without saying which way, which turns the early depth test off
- **Files:** terrain/shadow.frag:17-18; far/shadow.frag:8-9; text/prepared.frag:35
- **Open item:** none
- **Description:** Both shadow shaders set `gl_FragDepth = gl_FragCoord.z + slope * 1.5 + bias`, always farther than the fragment's own depth; prepared.frag writes one always nearer or equal. None declares it (`layout(depth_greater)` / `depth_less`), so the card must run every fragment before it can test depth.
- **Reasoning:** A sun map is terrain many layers deep seen from the sun. With the declaration, a fragment already behind what the map holds is rejected before the shader (and whole blocks of them by the coarse depth test), and the map is exactly the same.
- **Expected impact:** The frames in which a 4096-square sun map, a lamp's pictures or the far map are redrawn (a chunk arriving, the sun's tick): those frames are the spikes, 0.5 to 0.9 ms by the earlier review's reckoning.
- **Estimated gain:** not estimable from code (depends on the depth order of the draws); a share of each redraw
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### SH9. Medium win: each lamp is taken apart again at every pixel it might light, and the far lamps do their dearest sums before their cheapest tests
- **Files:** lib/lighting.glsl:494-495 against 484-488 and 567-570; 497-563; 694-787; 580-581, 817-818; lib/terrain_frame.glsl:177-183; lib/lamps.glsl:38-107
- **Open item:** none (touches O7 only in that it leaves the picture alone)
- **Description:** In `directBlockLight` and `farLampsLight`, for every listed lamp at every pixel: the marks are taken out of the colour's blue with floors and mods, a wavering lamp takes two sines of its place, its "own" colour is made (two dot products, a divide, a mix), and `lampHandOver` takes a length and a smoothstep of the lamp's place. All of it depends on the lamp and the frame and not on the pixel. Separately, `farLampsLight` normalises twice and calls `highlightFrom` (a normalize and a fifth power) at 494-495 before it has asked `kept`, `agrees` or `share` (569), each of which sends most far lamps at a pixel away.
- **Reasoning:** In the street of lights a pixel walks up to nine near lamps and a list of far ones. The decoded record (hue with its wavering, own colour, aim, kind, hand-over) is 63 small sums a frame on the CPU or in one tiny compute pass, against tens of millions in the lighting pass. Moving the far loop's two lines below its rejections is exact; the precomputed record matches to the last bit of a float or one bit off.
- **Expected impact:** Resolve (and the blended and relight passes, which include the same code) among many lamps at night.
- **Estimated gain:** 0.03 to 0.1 ms in the street of 63 lamps at native 3840x2160; nothing by day away from lamps. Not estimable more closely from code.
- **Difficulty:** Low (the reordering) / Medium (the record: the uniform block, TerrainRenderer, lib/lamps.glsl, and the tracer's copy of the block)
- **Risk:** Low
- **Confidence:** Verified in code

### SH10. Medium win: the clouds' pattern is sixteen hashes wherever it is asked, and it never changes
- **Files:** lib/clouds.glsl:11-63, 67-83; sky/clouds.frag:66-106, 123-137; sky/volumetric.frag:72 (inside the loop at 423-431); lib/lighting.glsl:346; terrain/forward.frag:231
- **Open item:** none (structural option B of the earlier efficiency review, not taken up; there is a new reason)
- **Description:** `cloudDrifts` and `cloudThickness` are two noise readings each, four hashes a reading with a `mod` for the period. They are asked once or twice for each of up to 64 cells of the clouds' walk, at each of up to 18 steps of the light in the air at 2 million pixels, and at every sunlit pixel of the lighting pass. The pattern does not depend on time (drift is an offset added to the place, cover is a threshold applied afterwards) and since the cure of C7 it repeats exactly every 256 cells.
- **Reasoning:** The earlier review's objection to baking it, a seam every 4096 blocks, is gone: the function is now periodic, so a repeating texture is the same function. Two textures made once on the card by the same GLSL: 256 x 256 holding the two values at each cell's middle, read with `texelFetch` (the walk's cell test is then bit for bit what it is now), and a finer one read blended for where the pattern is read smoothly (shadows, far clouds, thickness "at the very place"). The first is exact; the second is the same curve sampled, a difference below what a cloud's soft shadow can show, and should be compared in stills.
- **Expected impact:** Clouds, shafts and resolve by day under any cloud cover; the largest single arithmetic saving in the shafts' loop.
- **Estimated gain:** 0.15 to 0.35 ms at native 3840x2160 in a daytime view with clouds (clouds about half of its 0.23, shafts 0.05 to 0.15, resolve 0.02 to 0.05). Reasoned from operation counts, not measured.
- **Difficulty:** Medium
- **Risk:** Low for the cell texture; Medium for the smooth one (must be checked against the approved picture)
- **Confidence:** Verified in code

### SH11. Medium win: the sky is shaded at every pixel and then covered by terrain
- **Files:** sky/sky.frag:12-21; lib/sky.glsl:363-453; terrain/TerrainRenderer.java:2659-2673
- **Open item:** none (noted in the earlier efficiency review's structural notes; not taken up)
- **Description:** The sky is one full-screen triangle drawn where the game draws its own, before any terrain, with no test of any kind: 8.3 million pixels of scattering sums, three arc cosines, and at night three layers of stars and two noise readings, of which terrain then covers half to nine tenths.
- **Reasoning:** It is drawn first so that what other mods draw far off lands over it. Two ways to keep that: test each pixel against a coarse level of last frame's depth pyramid, widened by a margin for the camera's turn, and skip where everything there was nearer than the far plane (a wrong guess costs one frame of unshaded sky at a newly opened gap, which the margin is there to prevent); or draw it where it is now only into pixels the pyramid cannot vouch for and fill the rest after the solid pass with a depth test at the far plane. The first is the smaller change.
- **Expected impact:** Any view where terrain covers most of the frame; most at night and at dusk, when the sky's sums are dearest.
- **Estimated gain:** 0.05 to 0.2 ms at native 3840x2160 (the stage read 0.38 ms at dusk over water before E3's cures and 0.07 ms in a view with no sky at all). Not measured since.
- **Difficulty:** Medium
- **Risk:** Medium (a hole of unshaded sky for a frame if the margin is too small)
- **Confidence:** Verified in code

### SH12. Medium win: every pixel of a creature reads fifty scattered places to guess its light level
- **Files:** foreign/light.frag:101-119, 209-232
- **Open item:** none
- **Description:** For each pixel the game or another mod drew, the pass averages the terrain's light levels at 25 places spread over a square about 600 pixels wide at 3840x2160, turned by a different angle at each pixel: two reads a place, none of them near another. A bright unmarked pixel then walks all the lights in the list (up to 63) to ask whether it is inside a lamp's block.
- **Reasoning:** What the 25 places estimate is a very wide average of a layer that already exists. Made once a frame at a thirty-second of the frame's size (a few thousand pixels: light levels where there is terrain, open sky where there is not, blurred), it is one blended read a pixel, and it is the mean the scattered places only approximate, so the pixel-to-pixel grain of the estimate goes too. Not bit for bit: creatures' brightness moves by the estimate's own noise. The lamp walk can use the pixel's cell of the light grid in place of the whole list, beacons apart.
- **Expected impact:** Nothing with no creature in view. A creature, an armour stand or a mod's machine close to the camera covering a tenth of the frame is about 40 million scattered reads.
- **Estimated gain:** 0.05 to 0.15 ms with a tenth of a 3840x2160 frame covered; in proportion beyond. Not measured.
- **Difficulty:** Medium
- **Risk:** Low to Medium (the relit look of creatures is the owner's to pass)
- **Confidence:** Verified in code

### SH13. Medium win: the light in the air asks all 63 lamps at every pixel, and reads its drift noise at steps far closer than the drifts
- **Files:** sky/volumetric.frag:249-313, 423-431, 47-57
- **Open item:** none
- **Description:** (a) `lampGlow` loops over every light in the list at each of 2 million half-size pixels: a sum against each lamp's sphere, then for the ones the line passes a second rejection that needs a square root and a divide. The tracer was given lists of lamps by screen tile in RT28; this pass was not. (b) The walk's steps are cubed, so a third of them fall within the first eight blocks of the eye, and each reads `hazeAt`'s noise (eight hashes), whose drifts are 37 blocks across.
- **Reasoning:** (a) A lamp's sphere covers a rectangle of the screen that the CPU can work out for 63 lamps in microseconds; a 64-bit mask for each tile of 32 by 32 pixels, in a small integer texture, lets the loop visit only the lamps whose rectangle holds the pixel. Exactly the same lamps contribute. (b) Reading the drift at four to six places along the line and blending between them for the steps in between changes the light by less than the grain already laid over it; not bit for bit.
- **Expected impact:** Shafts at night among lamps for (a); every scene with the light in the air on for (b).
- **Estimated gain:** (a) 0.02 to 0.08 ms in the street of lights at native; (b) 0.02 to 0.08 ms. Reasoned, not measured.
- **Difficulty:** Medium
- **Risk:** Low for (a); Low to Medium for (b) (the shafts are a dialled-in look: compare in stills)
- **Confidence:** Verified in code

### SH14. Architectural win: the G-buffer's layout, and what is spare in it
- **Files:** terrain/gbuffer.frag:26-37, 177-180, 212-213; far/terrain.frag:229-242; terrain/resolve.frag:85, 149, 187-201; terrain/TerrainRenderer.java:3212-3216
- **Open item:** none
- **Description:** Five targets, 20 bytes a pixel: albedo RGBA8 (alpha: one bit, "terrain here"), normal RGB10_A2 (two channels of direction; blue holds three values, the two marks and nothing; alpha one bit), material RGBA8 (the fourth channel is LabPBR's porosity and subsurface for near terrain, which no shader reads; only far water's shallowness is read from it), light RGBA8, and depth again as R32F. The lighting pass reads all five at every terrain pixel.
- **Reasoning:** The contents come to about 104 bits, so they cannot go into three 32-bit targets without cutting the light levels or the occlusion to a few bits each, and the gain would be one target's bandwidth (33 MB written and read a frame at 3840x2160, perhaps 0.02 to 0.04 ms): not worth the risk to a picture balanced against vanilla's light levels. The layout should stay. What is spare is better spent than removed: albedo's alpha is redundant with the cleared depth layer (SH7), the normal's blue has room for the face's own direction (SH2), and the depth layer would serve better as distance (SH3).
- **Expected impact:** None by repacking; the three uses above are where the spare bits pay.
- **Estimated gain:** n/a
- **Difficulty:** High (to repack) / as in SH2, SH3, SH7 (to use what is spare)
- **Risk:** High (to repack)
- **Confidence:** Verified in code

### SH15. Architectural win: the picture is fitted to the screen in the lighting pass, so everything after it works on eight bits of finished colour
- **Files:** lib/lighting.glsl:27-30, 987-991; lib/reflection.glsl:12-14, 95; terrain/forward.frag:198, 217, 238, 260; sky/volumetric.frag:461-465; bloom/bright.frag:49; bloom/composite.frag:64-67; exposure/histogram.comp:52; upscale/temporal.frag:19; terrain/TerrainRenderer.java:3246, 3257
- **Open item:** O7 (it would change the picture)
- **Description:** `toScreen` (1 - exp(-light x exposure), then the gamma and the grade) is applied by every pass that lights anything, and the result goes into the game's 8-bit frame. Water's absorption, the haze, bloom, motion blur, the upscalers and the copies kept for refraction and for next frame's reflections all work on that. Reflections undo the curve per pixel (`fromScreen`: a power and a logarithm) from an 8-bit history, where one step of the screen near white is a fifth of the light it stands for and anything brighter than white is lost; the exposure meter undoes it again; bloom spreads finished colour, so a lamp's glow is no brighter than white allows.
- **Reasoning:** Lighting into a float target and fitting to the screen once at the end is the usual shape, and would give reflections and bloom the real brightness of lamps, lava and the sun's glare, absorb and blend in light rather than in finished colour, give DLSS its preferred input, and make the dither of SH16 one line in one place. Against it: the game's own drawing (creatures, particles, the hand) arrives finished and would have to be taken back to light as the relight already half does; one more full-frame pass and twice the bandwidth of the frame; and every blend in the approved picture was dialled in on finished colour and would come out differently.
- **Expected impact:** Suspected today: stepped reflections of smooth bright gradients (the sun's glow, a sunset sky) in water at middling angles, where traced mirrors do not answer. The change itself is a change of look throughout.
- **Estimated gain:** none in time (about 0.05 to 0.1 ms dearer at native by the added pass); the gain is in the picture
- **Difficulty:** High
- **Risk:** High (the dialled-in look)
- **Confidence:** Verified in code (the structure); the stepped reflections are Suspected

### LMP11. The picture is read at four texels and blended; one texel chosen by the same weights gives the same answer
- **Files:** java/gfx/vk/LampKeeping.java:466-485, 698-705
- **Open item:** RT28 (the 0.7 ms of reading pictures)
- **Description:** `nearStops` reads four 32-bit words, blends their shares by the bilinear weights, and `keptAnswer`
  then draws one yes or no from the blended share with a hash. Drawing one of the four texels with those same weights
  and then drawing the yes or no from that texel's share gives a yes with exactly the same probability: the answer is
  one bit either way, so the two are the same distribution, pixel by pixel and frame by frame. That is one read in
  place of four (and one cache line in place of two). The read is already moved a random texel each frame, so no new
  pattern can appear.
- **Reasoning:** The read was measured at 0.73 ms in the street and is latency-bound. One caveat to state: today a
  pixel goes to a whole ray if any of the four texels is "not known" (glass); with one texel it does so only when that
  texel is drawn. Near glass inside a lamp's sphere that is a small change in which pixels send whole rays, not in what
  they are answered on average.
- **Expected impact:** Every kept lamp at every pixel it reaches: the street most.
- **Estimated gain:** 0.2 to 0.4 ms in the street at native (reasoned: three of four reads gone from a 0.73 ms piece);
  to be measured
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (the equivalence); the milliseconds are an estimate

### LMP12. Forming each lamp's ray does work the answer often does not need
- **Files:** java/gfx/vk/TracedSun.java:3639-3688, 3755, 3835-3842, 3877-3916, java/gfx/vk/LampKeeping.java:680-705,
  710, 445-447
- **Open item:** RT28 (the 0.8 ms of setting up each lamp's ray)
- **Description:** Three things, each exact:
  (a) The place on the ball (three hashes), the ray's way (a normalise) and where it leaves the sphere (a square root)
  are worked out before `keptAnswer`, but the picture is read by the way from the lamp's middle and needs none of them.
  The one use before the picture is the test "is the pixel beyond the sphere", which is certain from the distance
  alone outside a thin shell (0.93 to 1.17 blocks from the lamp). A third of all questions end at the picture
  (33.5% in the project's count), so for those the ray need never be formed; in the shell the present code stands.
  (b) The frame's constants are read from the buffer again for every lamp: `kept[at].window`, `.maps`, `.grids`,
  `.lamp[i]`, `.offset`, `farFrames[at].within`. They are the same for the whole pixel; the compiler cannot lift them
  out past the ray queries and the atomic writes through raw addresses. Read once a pixel into locals.
  (c) Six or seven calls of `hash` a lamp a pixel, each a `fract` chain; one whole-number hash of the pixel, the lamp
  and the frame gives all the grains at once. (This changes which grain a pixel draws, not how they are spread.)
  Also small: each pixel loads its start from the image twice (in `lampsOfGroup` and `framePixel`), and each group
  adds to 64 shared counters with atomics, about 1.8 million a frame, only to rank pictures; counting one group in
  four would rank them the same.
- **Reasoning:** This is the 0.80 + 0.36 ms the project measured as untouched by the fourth round.
- **Expected impact:** Every lamp at every pixel in its reach.
- **Estimated gain:** 0.1 to 0.3 ms in the street at native (reasoned); to be measured piece by piece
- **Difficulty:** Low to Medium
- **Risk:** Low ((a) and (b) give the same bits; (c) the same statistics)
- **Confidence:** Verified in code; the milliseconds are an estimate

### LMP13. What every pixel reads about the lamps lives in system memory, not on the card
- **Files:** java/gfx/vk/VulkanDevice.java:1101-1121, 2478-2485, java/gfx/vk/TracedSun.java:2599-2604, 2672-2673,
  java/gfx/vk/LampKeeping.java:2459, 441-443
- **Open item:** none
- **Description:** A buffer the CPU writes is given the first memory type that is host-visible and coherent. On the
  target card that is ordinary system memory, not the card's own. The frame's lamp block (`KeptFrames`, binding 11) and
  the lights' places (`Lights`, binding 4) are such buffers, and the ray shader reads them for every lamp at every
  pixel: `light[...]`, `kept[at].lamp[i].slot`, `.window.w`, `.maps`, `.grids`. The same file already avoids this for
  the counters ("which over the bus into memory the CPU reads would be a cost of their own").
- **Reasoning:** A read the card must fetch across the bus is far slower than one from its own memory. The buffers are
  small (12 KB a frame), so the card's caches may hide most of it; I cannot tell from the code. The test is cheap: copy
  the 12 KB into a buffer in the card's memory once a frame (or ask for a type that is both device-local and
  host-visible where there is one) and read the report's "frame rays".
- **Expected impact:** Every lamp at every pixel; also LMP12's part (b) matters less if this is cured, and more if not.
- **Estimated gain:** not estimable from code; bounded by the 0.8 + 0.36 ms of per-lamp set-up measured in the street
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Suspected (which memory type the driver lists first was not observed)

### LMP14. Each lamp's own numbers are taken apart again at every pixel
- **Files:** shaders/lib/lamps.glsl:38-107, 110-114, shaders/lib/terrain_frame.glsl:177-183,
  shaders/trace/lamps.comp:192-232, shaders/lib/lighting.glsl:694-702, 759-792, 814-818
- **Open item:** none
- **Description:** In the steadying pass (up to eight lamps a pixel) and the lighting pass, each lamp's marks are
  unpacked from its colour (`floor`, `mod`, a chain of comparisons), lava's wavering is worked out (two sines), its
  colour is made strong (`lampOwnColour`) and its hand-over is worked out (`lampHandOver`: a length and a smoothstep).
  None of it depends on the pixel. The steadying pass already shares memory across its 16 by 16 group: 64 of its
  threads could each take one lamp apart once, for the other 255 to read; or the CPU could send the decoded numbers.
- **Reasoning:** Lamp-constant arithmetic repeated about 60 million times a frame in the street.
- **Expected impact:** The steadying pass (0.55 ms measured in the street) and the lamps' loop of the lighting pass.
- **Estimated gain:** 0.05 to 0.1 ms in the street at native, in each of the two passes at most (reasoned)
- **Difficulty:** Low in the steadying pass; Medium in the lighting pass (the far rule's text is held to the near
  rule's by a test)
- **Risk:** Low (the same numbers if done in the shader; the CPU's sines may differ in the last place)
- **Confidence:** Verified in code; the milliseconds are an estimate

### RT-A10. Every group of pixels gathers its lamps even when the frame has none, and sky and padding groups do it too
- **Files:** gfx/vk/TracedSun.java:3639-3688, 3741-3742, 3755, 1322-1323, 1660
- **Open item:** none (RT28 built the lists)
- **Description:** In the pipeline that sends the sun's and lamps' rays, every thread of every 8 by 8 group goes
  through `lampsOfGroup` first: a read of its start, six atomic min/max on shared memory, three `barrier()` waits, a
  read of the kept frame's words. There is no way out when the frame has no lamp (`frame.bases.z` is 0: by day in open
  country, the usual frame), nor when no pixel of the group has a start (sky; and the rows the image is padded by,
  3840 by 2304 for a 2160-row picture, 7% more groups, 26% more at 1920 by 1080). `framePixel` then reads the same
  start a second time.
- **Reasoning:** A barrier holds every thread of a group until the slowest arrives, and the sun's rays cannot begin
  until the third. Both conditions are the same for all threads of a group (a push constant; a shared value read after
  a barrier), so leaving on them keeps `barrier()` in uniform control flow. The answers are untouched: with no lamp
  the list is empty either way.
- **Expected impact:** Daytime frames with no lamp in range, and sky-heavy views. Nothing in the street of lights.
- **Estimated gain:** Not measured; small, perhaps 0.05 to 0.15 ms at native 3840x2160 by day.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (the work done); the gain is Suspected

### RT-A11. Gathering bounced light reads 75 texels a pixel at full size
- **Files:** shaders/trace/bounce.frag:34-50
- **Open item:** O7 (Bounced Light Rays is one of its settings)
- **Description:** A 5 by 5 pattern at a stride of two; each tap reads the tracer's RGBA32F answer, the depth, and for
  those that pass, the normals, and works out `distanceAhead`. The depth is read before the test of the answer's alpha
  that throws most taps out when only one pixel in two to four was sent a ray.
- **Reasoning:** At native 4K that is some 600 million reads a frame from a 16-byte-a-texel image, in a pattern too
  wide for the cache. Putting the alpha test first is free and keeps the picture. Anything more (fewer taps, half
  size) changes the look of the glow and is the slider's.
- **Expected impact:** Whenever bounced light is on; most with Bounced Light Rays at 1 in 2 to 4.
- **Estimated gain:** Not estimable from code; the pass has no line of its own in the figures I was given. Measure it.
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Suspected

### FAR17. Two small things in far terrain's shaders
- **Files:** shaders/far/quad.glsl:86, shaders/far/terrain.vert:46, shaders/far/terrain.vert:64, shaders/far/shadow.frag:8-9
- **Open item:** FR5 (the patch shader's vertex cost)
- **Description:** (1) `farVertex` multiplies the position by the whole view-projection matrix to learn one number,
  its distance in front of the camera, for growing the quad by a fifth of a pixel; `terrain.vert` then multiplies the
  grown position by the same matrix again. The first needs only the matrix's fourth row. (2) The far shadow map's
  fragment shader exists to add a slope-scaled bias and writes `gl_FragDepth`, so the depth-only pass runs a fragment
  shader with derivatives for every fragment and cannot have its depth tested first. The same bias is what the
  rasteriser's own polygon offset gives (slope times a factor, plus a constant), with no fragment shader at all.
- **Reasoning:** FR5 found far terrain's time to be vertex work on 2.7 million triangles; (1) takes a dozen multiplies
  out of each of some five million vertices, with the same result to the last bit only if the row is used exactly as
  the matrix product would use it, so it should be compared in a still. (2) matters only while the far map is drawn
  (not while far terrain is traced), 700,000 triangles a frame into a map where most triangles cover a few texels.
- **Expected impact:** Every frame with far terrain for (1); frames in which the far map is being drawn, rays off,
  for (2).
- **Estimated gain:** (1) at most about 0.01 to 0.02 ms of GPU at the horizon at native 3840x2160; (2) not estimable from code, small
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code; the gains are Suspected


---

# Category 9: Rendering Quality Improvements

Explained only. Each says where it would change the dialled-in look and so needs the owner's word.

### SH16. Terrain, water, the haze and bloom are written to eight bits with no grain; only the sky has one
- **Files:** sky/sky.frag:18-20 (has it); terrain/resolve.frag:353; terrain/forward.frag:261, 299; sky/volumetric.frag:465 with terrain/TerrainRenderer.java:3222 (an RGBA8 half-size picture); bloom/composite.frag:67
- **Open item:** none
- **Description:** The sky adds a grain of half a step of the screen "or a sky this smooth shows as bands". Nothing else does. At night the whole picture lies in the bottom twenty steps (the look's night haze is 8, 9 and 18 of 255), under water one smooth gradient covers the frame, and the haze is kept as a colour and an amount of 8 bits each and then blended into 8 bits.
- **Reasoning:** Smooth, dark, large gradients are where 8 bits show as contour lines, most on a good dark screen. The same half-step grain at the last line of the four passes costs a hash a pixel and cannot be seen as grain; DLSS and frame generation carry a still grain without trouble.
- **Expected impact:** Bands gone from night haze, deep water, lamp glow and bloom's skirts. Changes each pixel by at most half a step of the screen.
- **Estimated gain:** n/a (under 0.01 ms dearer)
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code that no grain is added; the bands are Suspected (not seen)

### SH17. The half-size light in the air is stretched over the frame without regard to depth
- **Files:** terrain/TerrainRenderer.java:2609-2613; util/blit.frag:12; sky/volumetric.frag:346, 185
- **Open item:** none
- **Description:** The pass takes one of the four full-size depths under each of its pixels (the upper right; the lamps' part reads the lower left) and the result is laid over the frame by a plain blended stretch. Along the outline of a near thing against a far one, half-size pixels that hold "a little haze, near" and "much haze, far" are blended across the edge.
- **Reasoning:** The far side's haze leaks a pixel or two onto the near thing and the near side's lack of it onto the far: a pale or dark fringe round trees and roofs against hazy hills, strongest with far terrain, where the haze reaches 0.7. Choosing, for each full-size pixel, among the four half-size neighbours by how near their depth is to its own (four depth reads in the stretch, or the half-size pass storing its depth in a spare channel) removes it.
- **Expected impact:** Clean outlines against far haze and mist. A visible change only at such outlines.
- **Estimated gain:** n/a (0.02 to 0.04 ms dearer at native)
- **Difficulty:** Low to Medium
- **Risk:** Low
- **Confidence:** Verified in code; the fringe is Suspected

### SH18. With DLSS or the temporal upscaler on, the engine's grains stand still, so the filter cannot smooth them
- **Files:** far/terrain.frag:137-155; terrain/gbuffer.frag:107; sky/volumetric.frag:417; foreign/light.frag:106; lib/terrain_frame.glsl:130-134 (`uJitter.z`, the phase)
- **Open item:** none
- **Description:** Far terrain's dissolve between levels of detail and at its end, the relief walk's starting offset, the light in the air's step offset and the relight's turned sampling all use the same number for a pixel every frame. A temporal filter averages what changes from frame to frame; a still pattern passes through it as a pattern.
- **Reasoning:** Adding the jitter's phase to the pixel's number, only while a temporal upscaler is on, turns each of these into a true average over a few frames: dissolves become cross-fades, shafts lose their grain, relief loses its stipple. With no temporal filter the still pattern is right and should stay (as blur/gather.frag says of its own, which runs after the upscaler).
- **Expected impact:** Smoother far-terrain transitions and shafts under DLSS at no cost. A visible change, for the better, only with a temporal upscaler on; to be looked at for flicker on the dissolve.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low to Medium (DLSS's handling of a moving dither must be seen)
- **Confidence:** Verified in code

### SH19. Far haze is one colour whatever the direction, and its thickness follows the view-distance setting
- **Files:** sky/volumetric.frag:365-373, 395; lib/look.glsl:120-130; lib/sky.glsl:42-58, 62-73
- **Open item:** O7 (changes the look)
- **Description:** The sky is worked out from scattering (one scattering with Kasten and Young's air mass held to twelve, a fixed term for light scattered twice, ozone in the arriving light). The haze over terrain is not: it is `uFogColor` for the whole frame, tinted by the look with distance, with a gold wash towards a low sun, and its amount is 0.72 x (1 - exp(-distance / (0.45 x far terrain's reach))). So a mountain 1000 blocks off is hazier at a short reach than at a long one, and a far ridge fades towards a colour that is not that of the sky behind it in that direction.
- **Reasoning:** `skyAtmosphere(direction along the horizon)` is the light the air between eye and mountain scatters towards the eye; using it as the veil's colour beyond a few hundred blocks would make far terrain fade into the very sky it stands against, sunward side bright and the side away blue, for two scattering sums at half size (or one read of a small sky picture). A thickness in blocks, not in shares of the reach, would keep a mountain's look when the setting changes.
- **Expected impact:** Far terrain sits in the sky at every hour and heading. It changes the dialled-in look of distance, so it belongs with the owner and the quality slider, not in an optimisation.
- **Estimated gain:** n/a
- **Difficulty:** Medium
- **Risk:** Medium (the look)
- **Confidence:** Verified in code

### SH20. Normal-mapped smooth surfaces have nothing to stop their highlights sparkling at a distance
- **Files:** terrain/gbuffer.frag:154-166, 180; terrain/forward.frag:105-110; lib/lighting.glsl:903, 389-400
- **Open item:** none
- **Description:** The material model is LabPBR's: perceptual smoothness to GGX roughness (floored at 0.02), reflectance codes with the eight named metals, emission, the normal map's occlusion and height (relief with self-shadow). The normal map's tilt is multiplied by 1.6 and the roughness is taken from the mip level as it is. At a distance several texels of differing tilt fall in one pixel: the mip level averages them to a flatter normal and the roughness does not rise to make up for it.
- **Reasoning:** With a LabPBR pack, polished blocks seen far off glitter as the camera moves; DLSS hides part of it. Widening the roughness by how fast the normal changes across the pixel (the screen derivatives of the mapped normal, which gbuffer.frag can take for a handful of operations) is the usual cure and touches nothing where the normal is flat, so vanilla textures are bit for bit unchanged. (LabPBR's porosity and subsurface are stored and never used: wet ground in rain and light through leaves are there for the asking, as changes of look.)
- **Expected impact:** Steadier highlights on packs with normal maps; nothing without a pack.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code; the sparkle is Suspected (needs a pack to see)

### SH21. With DLSS off there is no anti-aliasing unless the temporal upscaler is switched on by hand
- **Files:** upscale/temporal.frag:83-146; integration/AetherisConfig.java:240-243
- **Open item:** O7
- **Description:** The engine's own temporal filter is sound (nearest-depth motion, a Catmull-Rom history, a clip to the neighbourhood's range, weight by how near a sample fell) and at render scale 100 is temporal anti-aliasing, but it is off by default; a card without DLSS gets the bare picture, with cut-out leaves, far terrain's dissolve and thin highlights all aliased. Two limits of the filter itself: it trusts history on the clip alone (no test of depth against the history's, so a surface uncovered beside one of like colour keeps the old colour for up to twelve frames), and it works on finished colour.
- **Reasoning:** Making it the default where DLSS is not in use is a settings decision; a depth test on the history is one more read and removes the commonest source of trailing.
- **Expected impact:** Cards without DLSS, and anyone who turns DLSS off.
- **Estimated gain:** n/a (the filter costs about 25 reads an output pixel)
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### RT-A12. The sun's disc is sampled with white noise in time; a sequence would steady the edges sooner for nothing
- **Files:** gfx/vk/TracedSun.java:3764, 3483, 3488-3495; shaders/trace/denoise.frag:82
- **Open item:** none
- **Description:** The angle on the sun's disc is `hash(place * 37 + frame)`, an unrelated value each frame, and the
  steadying mixes in 12% a frame. Unrelated samples average slowly: along a soft edge the kept value wanders by a
  visible grain, more at low frame rates.
- **Reasoning:** Keeping the per-place hash and adding the frame number times the golden ratio (taken modulo one)
  makes each pixel's successive angles spread evenly round the disc, so any run of eight or sixteen frames covers it
  well. Same rays, same cost, the same edge on average, less crawl in it. The same holds for the bounced ray's
  direction and the lamp's little ball. It does change the grain of an approved picture, for the better; to be shown
  to the owner, not slipped in.
- **Expected impact:** Soft shadow edges, most visible standing still at lower frame rates and in Dailies exports.
- **Estimated gain:** n/a (quality)
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (how the grain is drawn); the improvement is Suspected

### LMP15. A ninth lamp reaching a cell gives it no light at all
- **Files:** java/terrain/TerrainRenderer.java:1452-1489, shaders/lib/lighting.glsl:476-479, 647-661
- **Open item:** RT29 (its risk "a weak far light can be crowded out")
- **Description:** A cell keeps the eight lights that score highest in it. One of the 63 that reaches the cell but is
  not kept is lit by nothing there: the near loop does not list it, and the far rule skips it because its reach is
  written negative. In the owner's street each lamp is two lights (the block and its Veil light), so eight places are
  four lamps' worth, and a cell between lamps can lose the fifth lamp's pool and colour where it crosses the cell's
  border.
- **Reasoning:** The far lamps' lists already hold these lamps after the nought. Lighting a near lamp by the far rule
  where its own cell does not list it would cost a few comparisons at pixels that today read no far list, and would
  make cells' borders in crowded streets continuous. Explained only: it **adds light** in crowded places and so changes
  the dialled-in look; for the owner to want or not.
- **Expected impact:** Streets with more than four paired lamps reaching one cell.
- **Estimated gain:** n/a (quality); cost not estimable from code, expected under 0.05 ms
- **Difficulty:** Medium
- **Risk:** Medium (the look)
- **Confidence:** Verified in code that such a lamp lights nothing there; Suspected that it shows in the owner's street

### VK9. DLSS can be told which pixels have only the camera's motion
- **Files:** `shaders/upscale/motion.frag:38-43` (the mark in the third channel), `shaders/upscale/dlss_pack.frag:19-28`, `integration/DlssUpscaling.java:211-214`, `:242`, `gfx/vk/Dlss.java:515-556`, `native/aetheris_dlss.cpp:303-318`
- **Open item:** RT16 (N2 "not seen: anything in motion"), O7 if it is to be a setting
- **Description:** The motion pass already marks every pixel the game or another mod drew (creatures, block entities, particles, Create's parts), whose motion vector is the camera's only. The engine's own temporal upscaler uses the mark to keep less history there. DLSS is given the vectors without the mark, so it trusts a wrong vector fully. DLSS's evaluation takes an optional mask for exactly this (`pInBiasCurrentColorMask`: lean on this frame's colour where set), which the bridge leaves empty.
- **Reasoning:** One more 8-bit output in a pass that already writes three, and one more image handed over. It should reduce trails behind walking creatures and turning machinery under DLSS. It changes the picture only at those pixels and only in motion, but it is a change: for the owner to look at before it is kept.
- **Expected impact:** Less ghosting on moving creatures and parts with DLSS on; stills unchanged.
- **Estimated gain:** Quality only; cost by reasoning under 0.02 ms and about 4 MB at 2560x1440.
- **Difficulty:** Low (a change to the bridge's interface, so its version number moves)
- **Risk:** Low
- **Confidence:** Verified in code that the mark exists and is not passed; the benefit is Suspected.

### INT-11. Creatures that give light are glow squids only
- **Files:** `integration/CreatureLights.java:22-28, 39-53`, `integration/AetherisClient.java:1171-1197`
- **Open item:** none (O9 asked for the glow squid)
- **Description:** `CreatureLights` gives the renderer a point light for each glow squid near the camera; `heldLight` lights only what the local player holds. The same path would carry, at one light each from the existing 63: a torch or lantern held by another player (on a server, other players' torches light nothing today), a blaze, a magma cube, a creature on fire, a glowing item lying on the ground.
- **Reasoning:** The mechanism, its shadows and its place in the choice of lights are built; each new kind is a test of the entity and a colour.
- **Expected impact:** New light where there is none now, so it changes the picture: for the owner to decide, and to be switched with Light Sources. Each such light is one more lamp for the rays where it is among the nearest 63.
- **Estimated gain:** n/a (quality)
- **Difficulty:** Low
- **Risk:** Low (but an art decision)
- **Confidence:** Verified in code


---

# Category 10: Technical Debt

Ordered by what is likely to cost most later.

### TD5. H1 is still true: the only copy of the work is one disk
- **Files:** repository state (`git remote -v` prints nothing; `git worktree list` shows one worktree, `E:/Repos/WorldRender` at `668874e`; `git branch --no-merged main` shows `e3-region-culling`), `.gitignore` (`run/`, `run-lead/`, `build/`), `gradle.properties:26`
- **Open item:** H1
- **Description:** Confirmed on 2026-12-01 with read-only git commands. There is no remote of any kind. 281 commits made between 2026-11-28 and 2026-12-01, 62,000 lines of engine, 34,000 lines of tests, 54 phase notes and every measurement in `docs/` exist in one `.git` folder (210 MB) on drive E:. Also only on this disk and not in git at all: the unmerged branch's work is in git but nowhere else (`e3-region-culling`, `d28b3d9`, kept on purpose); four files with uncommitted changes at the time of the audit; the test worlds every figure in `open-items.md` was measured in (`run/saves/RT Test`, `run/saves/Water Test`, `run-lead/saves/Lead Test`, all under ignored folders); the NVIDIA DLSS SDK at `E:/SDKs/NVIDIA-DLSS` that the build links against; and the built `aetheris_dlss.dll` (`build/generated/native-resources`).
- **Reasoning:** Every other finding in this audit is recoverable. A failed SSD, a mistaken `git reset --hard`, or ransomware is not. The work is three days old and worth far more than the ten minutes a private remote takes. The test world matters separately: the worst-case scene ("the street of lights", 63 lamps) is the yardstick for the whole optimisation pass, and without it no future figure is comparable with the recorded ones.
- **Expected impact:** Removes the one risk that can lose everything. A second effect: with a remote, a CI run of the unit tests on a clean machine becomes possible, which would have caught TD6's stale jar and TD8's machine-bound build.
- **Estimated gain:** n/a
- **Difficulty:** Low (a private remote and a push of `main` and `e3-region-culling`; a zipped copy of the test worlds kept beside it or as a release asset; none of that changes a file in the tree)
- **Risk:** Low
- **Confidence:** Verified (git commands run 2026-12-01)

### TD6. The release path is unproven: the last jar built is two days and most of the engine old, and ray tracing cannot work from it
- **Files:** `build.gradle:172-187` (Vulkan binding jar-in-jar'd at 177; shaderc `implementation` and `additionalRuntimeClasspath` only, 183-185), `build.gradle:354-355` (the DLSS library packed only when the SDK is on the build machine), `gfx/vk/VulkanShaderCompiler.java:52-88`, `gfx/vk/TracedSun.java:1424-1433`, `gfx/vk/LampKeeping.java:2482-2492`, `integration/TracerSwitch.java:25-39`, `integration/CrossApiCheck.java:178`, `build/libs/` (both jars dated 2026-11-29 19:10)
- **Open item:** B1, R-V.6, R-V.5
- **Description:** B1 stands as written: `lwjgl-shaderc` and its Windows natives are on the dev and test class paths only, so in a built jar `VulkanShaderCompiler` cannot load, `TracedSun.create` throws a `LinkageError`, `TracerSwitch.next` catches it, logs one warning and falls back to shadow maps for the session. (B1 and R-V.5 both still cite `AetherisClient.java:394` for that catch; it has moved to `TracerSwitch.java:35`.) Three things beyond B1, all verified: (1) the jars in `build/libs` are from 2026-11-29 19:10, before ray-traced far terrain, DLSS in the frame, frame generation, the lamps' keeping, the engine's sign text and the portal crossing: on the evidence in the tree, nothing built since has ever been run as a jar in a normal launcher, only through `gradlew runClientWorld`. (2) Every shader that goes through shaderc is fixed text the mod ships (the ray shader's three parts, the lamps' keeping and volume shaders, and the compute programs `VulkanDevice.createProgram` is given); none is supplied by the player. So the SPIR-V could be produced at build time and shipped as resources, which closes B1 without shipping shaderc's native library at all (the default variant only; the measuring variants are dev-only and can keep the run-time compiler on the dev class path). (3) The start-up self-check's "buffer and run-time shader compile" part (`CrossApiCheck.java:178`) will report FAILED in every shipped game for the same reason.
- **Reasoning:** The headline features (ray tracing, DLSS, frame generation) are exactly the ones that depend on things only the dev run provides: shaderc on the class path, a 4 MB scratch stack obtained through `sun.misc.Unsafe` (TD15), a native library unpacked from the jar. Each has a fallback, so a shipped build would start and quietly be a different, lesser renderer. Nobody has seen that build.
- **Expected impact:** Until this is done the owner's "120 fps locked with DLSS quality and frame generation" exists only in the dev run. Building the jar and running it once in a plain launcher is the cheapest test in this whole audit and the one most likely to find something.
- **Estimated gain:** n/a for frame time. Precompiled SPIR-V would also take the shader compile off the render thread at tracer start (five shaderc compiles of 220 to 1,400 lines each; not estimable from code, likely some hundreds of milliseconds once per start).
- **Difficulty:** Medium (a build step that compiles the fixed sources; a loader that prefers the shipped SPIR-V)
- **Risk:** Low for the build-and-run check; Medium for precompiled SPIR-V (the build-time and run-time text must be proven identical: `TraceShaderTest` already has the pieces)
- **Confidence:** Verified in code (the class-path facts and the stale jar's dates); that no newer jar was built elsewhere and deleted is not provable

### TD7. No licence file; NVIDIA's static library is inside an MIT-labelled jar
- **Files:** `gradle.properties:17` (`mod_license=MIT`), repository root (no `LICENSE`, `NOTICE` or `README`), `build.gradle:244-250,322-332` (`nvsdk_ngx_s.lib` linked into `aetheris_dlss.dll`), `build.gradle:177` (LWJGL's Vulkan binding redistributed inside the jar), `docs/phases/11-dlss-bridge.md:251-260`
- **Open item:** RT16 (N1's note "for the owner before a public release")
- **Description:** The mod declares MIT in its metadata, but the repository has no licence text, and a jar built on the owner's machine contains (a) `aetheris-native/aetheris_dlss.dll`, which has NVIDIA's NGX static library linked into it, under a licence that by the project's own reading (phase 11, lines 256-259) forbids placing it under an open-source licence, and (b) `lwjgl-vulkan-3.3.3.jar` (BSD-3-Clause), whose notice must travel with redistribution. No file in the jar or the repository tells a recipient which licence covers which part.
- **Reasoning:** This is the one shipping blocker that is not engineering. It is recorded only as a sentence inside a ticked item (RT16/N1), which is the place in `open-items.md` least likely to be read again. It should be an open item of its own under "needed before a public release".
- **Expected impact:** Publishing the client jar as built today would publish NVIDIA's object code under a declared MIT licence. The options are for the owner: ship without the bridge (the build already does this when the SDK is absent), ship the bridge as a separately licensed file, or have the player obtain it.
- **Estimated gain:** n/a
- **Difficulty:** Low to write down; the decision is the owner's
- **Risk:** Low
- **Confidence:** Verified in code (what is linked and packed); the legal reading is the project's own, not mine

### TD8. The build depends on this machine and on the network, and what is in the jar changes silently with it
- **Files:** `gradle.properties:26` (`dlssSdk=E:/SDKs/NVIDIA-DLSS` committed), `build.gradle:251-282` (`dlssBridgeProblem` decided at configuration time), `:350-355` (resources include the bridge only when it could be built), `:284-306` (three Khronos headers fetched from GitHub in a task), `:130-136,189-200` (Create and Sable jars from Modrinth's maven, needed to compile and, through `extractCompat`, to run any test at `:215`), `:172-173` (LWJGL 3.3.3 written as a literal)
- **Open item:** none (touches B1)
- **Description:** A build on a machine without the DLSS SDK, the Visual Studio Build Tools or Windows produces a client jar with no DLSS and no frame generation, saying so in one lifecycle log line. The same commit therefore yields two different mods depending on where it is built, with the same file name and version. Compiling at all needs Create 6.0.10 and Sable 2.0.6 from Modrinth (Veil and Flywheel are extracted from inside them), and so does every test run. The LWJGL version is a literal that must equal the game's (3.3.3 for 1.21.1); nothing checks it against the game's own LWJGL.
- **Reasoning:** Fine for one developer on one machine, which is what this is. It becomes a trap the first time a release is cut from a clean checkout or a second machine: the jar "works" and has silently lost its two most visible features. A release task that fails when the bridge is missing (leaving the ordinary build tolerant) and a machine path moved out of the committed properties file are small changes.
- **Expected impact:** Prevents shipping a build that differs from the tested one. No run-time effect.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### LMP16. RT30's dead code, confirmed: what is dead, where, and how much
- **Files:** java/gfx/vk/LampKeeping.java (ranges below), java/gfx/vk/TracedSun.java:1396-1434, 3607-3612, 3648-3652,
  3690-3715, 3843-3872, 3934-3944, src/test/java/com/comedymonkey/aetheris/gfx/vk/LampVolumeModelTest.java
- **Open item:** RT30
- **Description:** Line numbers are `LampKeeping.java` unless said. Counts are rough.
  1. **The lamps' volumes: dead unless `aetheris.lampVolumes` is set. About 650 lines.** Constants 160-197, 206-215
     and the reach words 115-119; the switches 271-277, 296-303; `volumeAnswer` and `keptPicture` 622-671; the bins
     marked as a picture is made 847-856 (and their 6,144 words); the reach hash in the keeping shader 894-896,
     1085-1087, 1102-1103, 1143-1149, 1178, 1185-1186; the whole volumes shader 1196-1421; its Java copy for the tests
     1680-1816; the slot's volume state and choosing 1959-1965, 2072-2135, 2168-2169, 2369-2370; the buffer and
     pipeline 2473, 2488-2493; 2537-2561, 2805-2808, 2823-2826, 2909-2919. In `TracedSun.java` 3849-3872, 3934-3936,
     3940-3943. `LampVolumeModelTest` (238 lines) and the volume counts in `LampCullingCountTest`. **Not quite free
     while dead:** the volumes shader is compiled and its pipeline made every time the tracer starts, 575 KB is
     allocated, and every picture made marks its bins with two atomic writes a texel.
  2. **The walk through the grid of blocks: reachable only by `aetheris.lampWalk` or `tracedFaintLamps 2`. About 480
     lines.** `blockEmpty` and `clearUntil` 487-602; the Java copies 1502-1622; `Window` 1828-1924; the clears and the
     marking of blocks in the keeping shader 947-957, 1033-1066, 1114-1120; choosing and listing sections 2679-2716;
     the states 2845-2849; the two grids 2463-2465 (2.25 MB). Its feeding still runs every frame: LMP5. If Faint Lamp
     Rays keeps its present rule, all of this must stay for that one setting.
  3. **The counting (`aetheris.lampWhy`): about 190 lines.** 107-114, 135-159, 399-413, the `#if LAMP_COUNTING` blocks
     in 511-649, 897-899, 1056-1061, 1172-1177, 1187-1192, 2455-2456, 2605-2611, 3044-3075; `TracedSun.java` 3607-3612,
     3648-3652, 3690-3715 and the blocks in 3856-3944. With the switch off, each frame still fills and copies 5 KB of
     counters and reads 1,280 numbers back (2605-2611, 2868-2869, 2527).
  4. **`aetheris.lampMeasure`: about 40 lines**, 315-329, 699 and 706, 756-758, 763-770; `TracedSun.java` 1409-1415,
     3843-3848; and it makes the pipelines' table 3 by 128.
  5. **Switches that put old behaviour back, each read from the system properties every frame: about 120 lines.**
     `lampsRemakeOnSectionChange` (with `staleByTerrain` and `CAUSE_SECTION`: 1956, 1993, 2173-2174, 2346, 2358-2359,
     2383, 2395), `lampPicturesNearestFirst` (2311-2322), `lampsWalkAll` (`TracedSun.java` 3667, 3678),
     `lampQueryFromSphere` (762), `lampWalkUnkept` (499, 519, 552), `lampShapesByBox` (1072, 1083),
     `lampVolumesOff`, `lampVolumesNoFittingBit`, `lampsAsFirstRound` (already the same as the default),
     `lampMoversInPicture` (288, 810, 1076, 2206-2219, 2809-2814). In `TerrainRenderer.java`: `lampsByDistance` (1366)
     and `lampsEverywhere` (2406). `lampRaysEveryPixel` is the one worth keeping: it is the reference the stills are
     compared against.
  Together about 1,480 of the 3,109 lines of `LampKeeping.java` and the lamps' part of `TracedSun.java`, a test file,
  and parts of three others.
- **Reasoning:** The shader that matters most is assembled from this text; each `#if` and each flag is a path that must
  be kept compiling and tested (`TraceShaderTest` compiles 24 variants), and the phase note records that code compiled
  in but not run cost 3.7 ms once.
- **Expected impact:** Maintenance; a few hundredths of a millisecond and about 3 MB; a shorter start of the tracer.
- **Estimated gain:** about 1,480 lines; 2.8 MB of VRAM (grids and volumes); time as in LMP5
- **Difficulty:** Low for 1, 3, 4, 5; 2 waits on what Faint Lamp Rays becomes (LMP6)
- **Risk:** Low (the default path does not change; the tests that mirror the removed parts go with them)
- **Confidence:** Verified in code

### TD10. What RT30 leaves behind, measured: the dead code of the lamp rounds is larger than the item suggests
- **Files:** `gfx/vk/LampKeeping.java:161-167` (volume constants), `:1204-1421` (`VOLUME_SOURCE`, 217 lines of GLSL), `:1680-1820` (the volumes worked out again in Java for the tests), `:2436,2476,2488-2492` (the volume buffer and pipeline, made at every tracer start), `:2805,2913` (their per-frame branch), `:622-671` and `TracedSun.java:3859-3872,3934-3944` (`#if LAMP_VOLUMES` in the ray shader), `gfx/vk/LampKeeping.java:140-159,399-413,3044-3085` and `TracedSun.java:3607-3940` (`LAMP_COUNTING`, sixteen `#if` blocks), `LampKeeping.java:305-334,699-772` (`LAMP_WALK`, `LAMP_MEASURE`), `gfx/vk/TracedSun.java:1401-1416` (variants), `src/test/java/com/comedymonkey/aetheris/gfx/vk/LampVolumeModelTest.java` (238 lines), `integration/far/capture/client/ClientFarCapture.java:185-191` and `integration/far/capture/TileRecolour.java:47` (FS1: `recolour` has no caller, so `TileRecolour.recolour` is dead with it; only `TileRecolour.identity` is used, `ChunkTiles.java:170`)
- **Open item:** RT30, FS1
- **Description:** RT30 says the lamps' volumes "are dead code unless a use is found" and that the comparing properties are to come out. Sized from the code: the volumes are about 360 lines of Java and GLSL in `LampKeeping`, two conditional blocks in the ray shader, a 566 KB buffer (64 lamps x 2,247 words x 4 bytes) and a compute pipeline, and one 238-line test. The pipeline is not merely unused: `LampKeeping`'s constructor compiles `VOLUME_SOURCE` with shaderc and creates its pipeline every time the tracer starts, though the default never binds it. Beside the volumes, the fourth round left three more compile-time families in the ray shader (counting, the walk, the measuring bits) and fourteen run-time switches in `LampKeeping.record`. No shader file under `shaders/` is unreferenced (every stage file is named in Java and every `lib/` file is included by another; checked by grep), and there are no TODO, FIXME, XXX or HACK comments anywhere in `src`, `native`, `tools` or `build.gradle`.
- **Reasoning:** `LampKeeping` is 3,109 lines and `TracedSun` 4,008. A reader of either has to hold four generations of the lamp algorithm in their head to follow the one that runs. RT30 waits on the owner seeing S9; when it is done it is worth doing as one deliberate deletion with the volume test, not switch by switch.
- **Expected impact:** Roughly 700 to 900 lines out of the two largest classes and their shaders (my count of the ranges above; not exact), one shaderc compile and one pipeline fewer at each tracer start, and the pipeline table back to three entries.
- **Estimated gain:** not estimable from code for start-up time (one shaderc compile of 217 lines and one pipeline creation); 0.6 MB of VRAM
- **Difficulty:** Medium (the deletions are mechanical, but the shader text is shared between Java strings and tests that assert on it)
- **Risk:** Medium (the default path must come out byte-identical: compare the default variant's SPIR-V before and after, which `TraceShaderTest` can do)
- **Confidence:** Verified in code

### TD9. Dev tooling and about ninety behaviour switches ship in the release jar
- **Files:** `integration/DevRemote.java:46,120-160` (runs game commands at permission level 4 and sets arbitrary system properties from text files in the game folder), `integration/DevScreenshots.java` (502 lines), `far/render/DevFarSource.java` (391), `gfx/vk/TraceSpike.java` (509, reached only by `integration/CrossApiCheck.java:112-113`), `integration/far/gen/FarGenDev.java` (116, dead: TD2), `gfx/gl46/Gl46Trace.java`, `integration/AetherisClient.java:109,134-135` (their per-frame hooks), `build.gradle:22-107` (the `-Pdev*` switches of the dev run)
- **Open item:** RT30 (for the comparing switches only)
- **Description:** There is one source set. Everything written to drive, measure and compare during development is compiled into the client jar and hooked into the frame: `DevScreenshots.afterFrame` and `DevRemote.afterFrame` are called after every frame and return at once unless their property is set; `Gl46Trace.frameStart()` likewise. The appendix lists about ninety `aetheris.*` properties; all that are read work in a release build, and many change the picture or the cost (every pixel asking every lamp, shadow rays in one pass, far terrain drawn with empty commands, DLSS frame-generation conventions flipped). `TracedSun` keeps a table of 3 x 128 pipelines (`TracedSun.java:493,1407-1410`) so that the measuring switches can each have their own compiled variant of the ray shader; a release needs 3.
- **Reasoning:** None of it is dangerous by default: each needs a JVM flag the player would have to add. But it is about 1,700 lines of dev-only classes and several hundred lines of switch plumbing that a release carries, that bug reports can be produced with ("I set -Daetheris.x"), and that a future change must keep working. `DevRemote` in particular is a remote-control channel (files in the game folder become operator-level commands on the integrated server) that should not exist in a published jar even behind a flag.
- **Expected impact:** Smaller, more honest release; fewer code paths to keep alive. The dev run loses nothing if the dev classes live in a source set (or package) that the dev run includes and the release jar excludes, with the three frame hooks reached through one small interface that is empty in release.
- **Estimated gain:** n/a for frame time (the hooks cost nanoseconds). About 1,700 lines of classes out of the jar.
- **Difficulty:** Medium (a second source set or an exclude list, in the manner of `gradle/server-jar.txt`, which already does exactly this for the server; a test like `ServerJarTest` to hold it)
- **Risk:** Low
- **Confidence:** Verified in code

### VK12. The ray shaders are compiled from text at run time, which is the whole of B1
- **Files:** `gfx/vk/VulkanShaderCompiler.java:49-88`, `gfx/vk/TracedSun.java:1401-1436`, `gfx/vk/LampKeeping.java:2482-2488`
- **Open item:** B1, R-V.6, RT30
- **Description:** The tracer builds its shader text by replacing six markers and compiles it with shaderc when a pipeline is first wanted. Most markers select dev variants (the lamps' volumes, counting, the walk, the measuring switches) that RT30 already lists for removal. Shaderc and its Windows natives are on the dev classpath only, so a built jar cannot trace.
- **Reasoning:** Once the comparing switches are gone, the default build needs a fixed handful of shaders (one per part of the frame's rays, the late rays, the lamps' keeping). Those can be compiled to SPIR-V by the build and shipped as resources, with shaderc kept for dev runs. That closes B1 without adding shaderc's natives to the jar, and takes the compile out of the first frame that traces. The pipeline cache then covers the driver's half as it does now.
- **Expected impact:** Ray tracing works from a built jar; a shorter first traced frame.
- **Estimated gain:** Not estimable from code (the compile time is not logged).
- **Difficulty:** Medium
- **Risk:** Low
- **Confidence:** Verified in code.

### TD15. Assumptions about Java, LWJGL and the game that a version change will break
- **Files:** `gfx/vk/LargeStackThread.java:61-76` (`sun.misc.Unsafe.staticFieldBase` / `staticFieldOffset` / `getObject` to reach `MemoryStack`'s private `TLS`), `build.gradle:14,172-177` (Java 21; `lwjgl-vulkan:3.3.3` jar-in-jar'd), `integration/McStateRecord.java:24-73` (30 private fields of `GlStateManager` by name), `mixin/` (22 mixins: 35 `@Inject`, 5 `@WrapWithCondition`, 8 accessors into `LevelRenderer`, `GameRenderer`, `RenderSystem`, `RenderTarget`, `RenderStateShard`, `SectionCompiler`, `LightTexture`, `Window`), `gradle.properties:8-12` (`minecraft_version_range=[1.21.1]`, `neo_version_range=[21.1.228,)`), `gfx/vk/VulkanProbe.java:148`, `integration/CrossApiCheck.java:89`, `integration/VulkanPresenting.java:31` (Windows only)
- **Open item:** R-V.5
- **Description:** (1) R-V.5 as it stands: Vulkan cannot be started at all without replacing the thread's LWJGL scratch stack, which is done through `sun.misc.Unsafe`'s field-offset and heap-access methods. Those are deprecated for removal (JEP 471, JDK 23), warn at run time from JDK 24 (JEP 498) and are planned to throw by default after that. On Java 21, which Minecraft 1.21.1 requires, it works. The fallback is correct in shape (any `ReflectiveOperationException` or `RuntimeException` leaves the stack as it is, `VkInstance` creation then fails, and the engine runs without Vulkan), but it means that on a newer runtime ray tracing, DLSS, frame generation and Vulkan presenting all vanish together with one log line. The clean alternative, when it is wanted, is the documented one: `-Dorg.lwjgl.system.stackSize` (kilobytes) set before LWJGL loads, which a launcher profile or the mod's own early service can do; or enumerating extensions into heap memory by calling the Vulkan functions directly instead of through the convenience constructor that uses the stack. (2) The Vulkan binding's version is a literal that must match the game's LWJGL; on any game version with a different LWJGL the jar-in-jar'd binding is wrong and nothing checks. (3) `McStateRecord` and the mixins are bound to 1.21.1's Blaze3D by name; both degrade safely (the record falls back to asking the driver; the plugin's `missing()` keeps the engine off with a message), and the game version range is pinned to exactly 1.21.1, so this is contained. The NeoForge range is open upward, which the mixin registry was built to make safe. (4) Everything Vulkan is Windows-only by explicit test of `os.name`; on Linux the engine is the OpenGL renderer with shadow maps.
- **Reasoning:** For 1.21.1 on Java 21 none of this is a fault, and each has a guarded fallback, which is better than most mods manage. It matters the day the mod is ported (Minecraft's renderer was rewritten after 1.21.1 and newer versions ship a newer LWJGL): the port is not "update mappings", it is every mixin, the state record, the LWJGL pin and the scratch-stack trick at once. Writing that down now as one known cost is the point of this entry.
- **Expected impact:** None today. Tells the owner what a version move costs before it is promised.
- **Estimated gain:** n/a
- **Difficulty:** Low to make (1) robust with the system property; High for a port
- **Risk:** Low
- **Confidence:** Verified in code for what the code does; the JDK schedule is from the JEPs as I know them and should be checked against the JDK actually targeted

### VK13. The scratch-stack work-around does not need `Unsafe`
- **Files:** `gfx/vk/LargeStackThread.java:63-76`; callers `gfx/vk/VulkanDevice.java:922`, `gfx/vk/Dlss.java:222`, `gfx/vk/VulkanProbe.java:89`
- **Open item:** R-V.5
- **Description:** To give the helper thread a larger LWJGL scratch stack, the code reads the private static field `MemoryStack.TLS` through `sun.misc.Unsafe` (`staticFieldBase`, `staticFieldOffset`, `getObject`) and calls `set` on the thread-local it finds. It only reads the field; it never writes it.
- **Reasoning:** Reading a private static field of a library class needs only `Field.setAccessible(true)` and `Field.get(null)`, provided LWJGL's package is open to the mod, which it is for a library on the class path or loaded as an automatic module. The `Unsafe` memory-access methods are deprecated for removal (JEP 471) and will first warn and later throw on newer Java versions. When they throw, the catch falls through silently, the instance cannot be constructed and all of Vulkan (rays, DLSS, presenting) is reported unavailable with no hint of why. A log line in that catch would also make the fall-back diagnosable on other launchers.
- **Expected impact:** None on Java 21. Removes the one known reason the Vulkan side would vanish on a newer Java.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Suspected (plain reflection was not run against the game's module layout).

### TD19. Reaching into other mods' internals: guarded at run time, but version drift is found only when something throws
- **Files:** `build.gradle:127,156` (compiled against Sable 2.0.6 and Create 6.0.10; Veil and Flywheel taken from inside them), `compat/flywheel/` (8 files, 1,468 lines: 41 imports from Flywheel's `backend.*` and `impl.*` implementation packages against 21 from `api.*` and `lib.*`), `compat/flywheel/GbufferPrograms.java:99-103` (`PipelineCompiler.create` by reflection with `setAccessible`), `compat/flywheel/AetherisBackend.java:28,40-49`, `compat/sable/SableStructures.java`, `compat/create/CreateStructures.java`, `integration/far/capture/SablePlots.java:27-41`, `mixin/VeilLightRendererMixin.java:31-38` (`require = 0`), `integration/MovingStructureFeed.java:73-127,196-219`, `integration/FlywheelFeed.java:27-35`, `src/main/templates/META-INF/neoforge.mods.toml` (no entry for any of the four)
- **Open item:** none
- **Description:** Every call into Veil, Flywheel, Sable and Create is behind a class that is loaded only when the mod is present, and every such call is wrapped in `catch (LinkageError | RuntimeException)` that gives the feature up for the session with a log line and leaves the other mod to draw as it did. That is thorough and I found no unguarded call. What there is not: any statement of which versions were read ("Written against Flywheel 1.0.6", "read in Sable 2.0.6" exist only as comments), any optional dependency with a version range in the mod metadata, or any check at start that compares the installed version with the one compiled against. The Flywheel backend in particular is built mostly on Flywheel's implementation packages, not its API, and constructs Flywheel's pipeline compiler through a private method. A Flywheel update that keeps the signatures and changes behaviour (a vertex layout, a uniform, the order instancers are drawn) throws nothing: it draws wrongly, and the engine's backend has priority 1500, above Flywheel's own.
- **Reasoning:** The owner's own modpack contains all four mods, so this is the compatibility surface that matters most, and Create and Flywheel release often. Catching `LinkageError` covers the loud failures; the quiet ones need the version known. The cheapest useful step is to record the tested version of each beside the guard, log a clear warning when the installed one differs, and for the Flywheel backend alone (the one built on internals) stand down to Flywheel's own backend when the version is not one that was tested.
- **Expected impact:** A Flywheel or Sable update produces "Aetheris's Flywheel backend was tested with 1.0.6 and 1.0.7 is installed; Flywheel draws with its own" instead of wrong contraptions.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### TD13. Test suite: strong on arithmetic, absent on anything that touches a GPU or the game, and fragile in three specific ways
- **Files:** `src/test/java/com/comedymonkey/aetheris/` (142 files); `gfx/vk/PlacingTimingTest.java:392-394,434`; `far/render/FarDrawingTest.java:91`; `far/render/FarRaysTest.java:188`; `gfx/vk/FramePacingTest.java:153`; `terrain/MovingStructuresTest.java:272-283`; `far/store/FarStoreTest.java:193-195`; `integration/BentLightSettingsTest.java:28-37` and four siblings; `shader/ShaderFilesTest.java`; `testing/TestNatives.java`; `build.gradle:186-187,207-220`
- **Open item:** none (FS7 is the only test gap already listed)
- **Description:**
  - **Shape.** 957 tests. They run against a fake device (`testing/FakeDevice.java`) or against pure functions; none creates an OpenGL context or a Vulkan device (the only test naming `VulkanDevice.create` targets is `DeviceShareTest`, which fakes it). Nine classes are measurements gated by `AETHERIS_MEASURE=1` and do not run by default. 27 test files read the main sources or resources as text through the `aetheris.mainSources` property.
  - **Not covered at all** (no test file names the class): `gfx/gl46/Gl46Device` (1,020 lines) and `Gl46Sharing` (457), in fact the whole `gfx.gl46` package (2,218 lines); `gfx/vk/VulkanPresenter` (962), `GeneratedFrames` (474); `integration/far/gen/FarGeneration` (639); `integration/terrain/McTerrainSource` (563) and `QuadSink` (261); `compat/flywheel/GbufferDrawManager` (525) and the rest of `compat.flywheel` except its shader; `compat.create`, `compat.sable`; `integration/far/server/FarServer` (350); `integration/DlssUpscaling` (296), `RenderSize` (251), `compat/veil/VeilLights` (282); all 22 mixins (only the list is checked). **Thin:** `gfx/vk/VulkanDevice` (2,499 lines; only its `Extensions` record and resource registry are exercised), `TracedSun` and `LampKeeping` (their static arithmetic and shader text are tested thoroughly, `trace`, `build`, `compact` and `record` not at all), `integration/AetherisClient` (constants and source-text assertions only).
  - **Timing-dependent.** `PlacingTimingTest.placingCostsAFractionOfWhatItDidInEveryCase` fails unless a median of wall-clock timings is under half of another (line 434), and writes `build/placing-timing.txt`; on a machine also running the game and other agents' compiles (which `open-items.md` E13 records as having distorted a reading by five times) it can fail with nothing wrong. `FarDrawingTest` and `FarRaysTest` wait a fixed 400 ms for worker threads; `FramePacingTest` asserts that something has not happened after 50 ms; `MovingStructuresTest` spins for 500 ms against a 50 ms job; `FarStoreTest` asserts a build took under 2 s.
  - **Source-text assertions.** Five "settings" tests assert that a literal line of Java exists, for example `client.contains("renderer.setTracedRefraction(AetherisConfig.TRACED_REFRACTION.get());")`. They pass or fail on formatting and naming, not behaviour, and exist because `AetherisClient.settings` is a static method on a static hub that cannot be called in a test (TD12, TD18).
  - **Shader compilation.** Eleven test classes compile shaders with shaderc, each with its own copy of the compile harness (nine separate `shaderc_compile_into_spv` call sites), all skipped off Windows by `assumeTrue`. No test walks the shader folder and compiles every stage file: 16 stage files are named in no test at all (`bloom/blur.frag`, `bloom/bright.frag`, `bloom/composite.frag`, `sky/sky.frag`, `sky/clouds.frag`, `blur/hand.frag`, `blur/neighbours.frag`, `blur/tiles.frag`, `exposure/histogram.comp`, `exposure/take.comp`, `upscale/dlss_pack.frag`, `upscale/motion_view.frag`, `foreign/copy.frag`, `util/blit.frag`, `util/copy.frag`, `lib/fullscreen.vert`). `ShaderFilesTest` checks only that includes resolve and that the uniform block's size agrees with Java.
- **Reasoning:** The balance is a sensible one for a renderer developed by agents that cannot see a screen: test the arithmetic, look at the picture for the rest. Three things are worth changing because they cost little: a timing assertion that can fail a healthy build teaches people to ignore red; a syntax error in `sky/sky.frag` is found today by starting the game and watching the engine switch itself off; and `foreign/copy.frag` is reachable only by a JVM flag, so nothing would ever notice it rot.
- **Expected impact:** One test that compiles every stage file with the defines the renderer uses (the harness exists nine times already; make it one helper) closes the cheapest gap. Moving `PlacingTimingTest`'s assertion behind `AETHERIS_MEASURE` with the other measurements removes the flake. The GPU classes stay untested until there is a headless context, which I would not recommend building for its own sake.
- **Estimated gain:** n/a
- **Difficulty:** Low for the two changes named; High for real GPU coverage
- **Risk:** Low
- **Confidence:** Verified in code (I read the four layering tests in full and the rest by name, size and grep; I did not read every test body)

### TD14. The layering tests hold, with four holes worth knowing
- **Files:** `src/test/java/com/comedymonkey/aetheris/LayeringTest.java:25-27,43-52`, `MixinListTest.java:25-40`, `ServerJarTest.java:27-29,84-104`, `CommonEntryTest.java:33-35,56-74`, `gradle/server-jar.txt`, `build.gradle:383-398`, `mixin/AetherisMixinPlugin.java:25-58`, `src/main/resources/aetheris.mixins.json`, `docs/phases/05-own-far-terrain-server.md:17,261,318-327`
- **Open item:** none (R-V.6 is the nearest)
- **Description:** What each enforces, and whether the code obeys it today (checked by grep, since I could not run them):
  - `LayeringTest`: `org.lwjgl.opengl` only under `gfx/gl46`; `org.lwjgl.vulkan` only under `gfx/vk`; `net.minecraft.`, `net.neoforged.`, `com.mojang.`, `foundry.` only in the root package, `integration`, `mixin`, `compat`. **Obeyed**: no file outside those folders contains any of those strings.
  - `MixinListTest`: the config's client mixins equal the plugin's `TARGETS` + `OPTIONAL` + `NOT_DEPENDED_ON`. **Obeyed**: 22 in the json, 17 + 1 + 4 in the plugin.
  - `ServerJarTest` and `CommonEntryTest`: nothing in, or reachable from, the server jar's classes names a client class, LWJGL, Mixin, `gfx` or `mixin`. **Obeyed** by grep of `far/*.java`, `far/store`, and `integration/far` less `client`.
  - Hole 1: `LayeringTest`'s game packages do not include Flywheel (`dev.engine_room.`), Sable (`dev.ryanhcode.`) or Create (`com.simibubi.`). Today they appear only under `compat/` (and by name in one comment each in `scene/StructurePlacement.java:13` and through reflection in `integration/far/capture/SablePlots.java:30`), but the test would not catch an engine class importing Flywheel.
  - Hole 2: it constrains what touches the outside, not which way the engine's own packages depend on each other. See TD16: `gfx.vk` imports `terrain` and `far.render`, `gfx.vk` imports `gfx.gl46`, `terrain` and `far.render` import each other, and nothing objects.
  - Hole 3: both server tests reason over source text (imports, full names, and simple names within a package). A client class reached only through a method's return type or a lambda, never named, is invisible to them. More to the point, the server jar itself has, by the phase note's own words, never been loaded on a real dedicated server ("Whether the mod loads on an installed dedicated server at all" is listed as not known), and the jar in `build/libs` is from 2026-11-29. That is not in `open-items.md`.
  - Hole 4: there is no equivalent of `ServerJarTest` for "what must not be in the client's release jar" (TD9).
- **Reasoning:** These four tests are the best structural asset in the repository: they are why 62,000 lines written in three days still have a clean outside boundary. The holes are cheap to close (three strings for hole 1; a short allowed-dependencies table for hole 2) except hole 3, which needs a dedicated server started once with the server jar in its mods folder.
- **Expected impact:** Keeps the boundary as the code grows; turns "the server jar probably loads" into a known fact before FS1 to FS8 are built on it.
- **Estimated gain:** n/a
- **Difficulty:** Low (holes 1 and 2), Medium (hole 3: needs a server install)
- **Risk:** Low
- **Confidence:** Verified in code

### TD12. The six largest classes and where they split
- **Files:** `gfx/vk/TracedSun.java` (4,008 lines; 88 field declarations; `trace` at 1474-1729 is 255 lines, `build` at 2305-2470 is 165), `terrain/TerrainRenderer.java` (3,529; 203 field declarations; about 55 setters), `gfx/vk/LampKeeping.java` (3,109; `record` at 2627-2925 is about 300 lines; nested `Slots` 1984-2420), `gfx/vk/VulkanDevice.java` (2,499; 21 nested resource classes at 222-855), `far/render/FarTerrainRenderer.java` (1,857; 55 field declarations), `integration/AetherisClient.java` (1,289; all static, 24 mutable static field declarations)
- **Open item:** none
- **Description:** Read as outlines (fields and signatures), not every body. The seams that are already visible in each:
  - **TracedSun.** (a) The shader text, 1,375 lines: TD11. (b) The ray scene's bookkeeping: `sectionStored`/`sectionReleased`/`structureStored`/`structurePlaced`/`farStored`/`farShown`/`farReleased`/`farCover`, the `Shapes` inner class (786-969), `Held`, `Source`, `ArenaBlock`, `compact`, `build`, the placing functions (1845-2183). This is "what is in the acceleration structures and where", and is already half-factored into `PlacedRun` and `terrain/StructureBook`. (c) The arena's shared buffers (`meshBuffers`, `arenaBuffer`, `arenaBufferClosed`, 1049-1113). (d) The frame: `trace`, `traceLate`, `sunMaps`, the pipelines and images. A `RayScene` (b and c) apart from a `FrameRays` (d) is the split the method list already describes; the static helper functions the tests call (`tints`, `holedQuads`, `kinds`, `placeSection`, `farthest`, `nearestFirst` and a dozen more) would go with (b).
  - **TerrainRenderer.** It is the frame, the lights, the shadow maps, the tracer's glue, the post chain and the uniform block in one class. By line range: lights chosen and their shadow pictures (1126-1490), the sun's shadow maps (1501-1680), the tracer's glue and the lamps' steadying (2150-2570), bloom, history and the relight of foreign geometry (2725-2915), the uniform block (3073-3200), the G-buffer's targets (3205-3340). Each of the first four has its own fields, its own `close*` method and its own stage timer already; they are classes in all but name. The 55 setters called from `AetherisClient.settings` every frame are a settings record waiting to be passed once (the 2026-11-29 review's C14 already made the renderer take settings once a frame).
  - **LampKeeping.** Four things: shader text (TD11); the arithmetic "as the shaders have it" restated for tests (1463-1826); the CPU bookkeeping (`Window`, `LampKey`, `Slot`, `Slots`, 1828-2420), which is plain Java with no Vulkan in it and is what the model tests exercise; and the GPU side (2421-3109). The bookkeeping can leave `gfx.vk` altogether.
  - **VulkanDevice.** A device, a resource registry, a descriptor and pipeline cache, shared-memory export, presentation (surfaces, swapchains, 1893-2015) and a handful of test conveniences (`fill`, `readPixel`, `readInts`, `runCompute`, 2093-2175) used by `CrossApiCheck`. Presentation and the check helpers are the clean cuts; the nested resource classes could be top-level without changing behaviour.
  - **FarTerrainRenderer.** Selection and scheduling of patches (491-780), far terrain in the ray scene (782-1017), choosing and writing draw commands (1019-1509), the far shadow map (1540-1757). The ray-scene part and the shadow map each have their own state and could stand alone.
  - **AetherisClient.** A static hub: event wiring (75-150), render size and upscaling (176-420), level start and end, the per-frame view and settings (635-917), fog, chunk events, the hand's relight (1054-1170), keys. The upscaling block and the hand block are the two that most want to be their own classes; `settings` (813-917) is the place the renderer's 55 setters are called from.
- **Reasoning:** None of these is wrong, and the code inside them is careful. The cost is in change: a ray-scene bookkeeping fix and a shader edit and a pipeline change all land in one 4,000-line file with 88 fields, and the tests reach into it with reflection and static helpers because there is no smaller thing to construct. With several agents working at once (the fixes note of 2026-11-29 records work blocked while another task "had `TerrainRenderer.java`"), file size is also a scheduling problem.
- **Expected impact:** Maintainability only. I would do TD11 first (it removes 2,400 lines from two of the six for almost no risk), then `LampKeeping`'s bookkeeping, then `TerrainRenderer`'s lights and shadow maps. I would not split for its own sake before RT30's deletions (TD10), which shrink the same files.
- **Estimated gain:** n/a
- **Difficulty:** High in total; each cut named above is Medium
- **Risk:** Medium (no behaviour should change; the existing tests cover the static arithmetic well and the GPU paths not at all, see TD13)
- **Confidence:** Verified in code (outlines and line ranges); the proposed cuts are judgement

### TR13. The frame is one 3,529-line class held together by byte offsets, texture-unit numbers and some thirty flags
- **Files:** `terrain/TerrainRenderer.java:3078-3185`, `terrain/TerrainRenderer.java:2322-2326`, `terrain/TerrainRenderer.java:2340-2342`, `terrain/TerrainRenderer.java:840-844`, `terrain/TerrainRenderer.java:1881-1895`, `terrain/TerrainRenderer.java:1737`, `terrain/TerrainRenderer.java:1947`, `terrain/TerrainRenderer.java:2406`, `graph/RenderGraph.java:24`, `memory/MemoryBudget.java:61`
- **Open item:** E10 (debt), RT30
- **Description:** `TerrainRenderer` owns the G-buffer, culling, both kinds of shadow, the lights' choosing and grid, the rays' sequence, the relight, clouds, water, light in the air, bloom, motion vectors and about thirty frame-sized targets. Its parts depend on each other through: (a) a uniform block of 3,264 bytes written by literal offsets (128, 176, 336, 352, 528, 2608, 2816 and on), which `traceSun` then reads back out of the byte buffer by the same literals to give the tracer its sun and camera; the only test is that the total size matches the GLSL; (b) texture units as literals, some through the kept-binding table and some as fresh `TextureBinding`s each frame (units 10, 12, 14, 15, 16, 23, 24); (c) one shared list for every pass's textures, safe only while no pass asks for it before the last has drawn (`textures()`, by its own comment); (d) per-frame flags that say what an earlier step made (`tracedMapsMade`, `lampsSteadied`, `lampsNowhere`, `airLampsMade`, `lateGathered`, `handBeforeKept`, `motionMade`, `farTracedLast` and more), reset by hand at the right moments; (e) comparison switches read from system properties every frame (RT30 lists them for removal). `RenderGraph` and `CompiledGraph` are sound and tested but run only in the start-up check; `MemoryBudget.isOver` has no caller, so the budget reports and limits nothing.
- **Reasoning:** Each feature of the last three days was added by threading another flag and another offset through this class, and each worked; the risk is in the next ones (O4, O6, O7's quality slider will switch many of these per position). The graph as built cannot take the frame over: the frame runs at six hooks inside the game's own drawing, not as one sequence. The cheaper cures are local: the uniform block's offsets named once and checked field by field against the GLSL (the test already reads the file); the frame's targets in a class of their own, made per feature on first use (which is TR9); the rays' sequence (`traceSun`, `traceLate`, the steadying) in a class of its own with its results as one object in place of eight fields.
- **Expected impact:** No frame-time effect. Fewer ways for a new pass to read a stale offset, unit or flag; a quality slider that can switch features without a new flag each.
- **Estimated gain:** n/a
- **Difficulty:** Medium (each of the three is a mechanical move with the existing tests round it)
- **Risk:** Low to Medium
- **Confidence:** Verified in code

### LMP17. One file holds three shaders, a state machine and the tests' arithmetic, tied together by byte offsets
- **Files:** java/gfx/vk/LampKeeping.java:368-867, 876-1194, 1204-1421, 1424-1461, 2629-2644, 2792-2803, 2815-2840
- **Open item:** none
- **Description:** The ray shader's lamp text, the keeping shader and the volumes shader are Java strings with about 70
  `%NAME%` replacements; the `KeptFrame` and `KeptLamp` structs are written out three times; and `record` fills the
  frame block by literal offsets (`region + 44`, `+ 64`, `+ 72`, `+ 76`, `+ 80`, `+ 88`, `lamp + 12`). The words of the
  hash buffer are a chain of constants each defined from the last (105-133). `TraceShaderTest` checks the layouts, which
  is what makes this safe today.
- **Reasoning:** Not a fault. It is where the next change is most likely to go wrong: a field added to the struct must
  be added in three shader texts, the replacement chain, the offsets and the test. After LMP16 two of the three shaders'
  copies and most of the chain go; what is left would be easier to keep as shader files with one included struct, as
  `shaders/trace/lamps.comp` is.
- **Expected impact:** Maintenance only.
- **Estimated gain:** n/a
- **Difficulty:** Medium
- **Risk:** Low
- **Confidence:** Verified in code

### TD11. A fifth of the shader text lives in Java strings, including the largest shader in the project
- **Files:** `gfx/vk/TracedSun.java:2631-2951` (`SHADER_BEGINNING`), `:2954-4007` (`SHADER_REST`), `:1401-1405` (`%PART%`, `%VOLUMES%`, `%COUNTING%`, `%WALK%`, `%MEASURE%`, `%DEBUG_MIRROR%` substituted by `String.replace`), `gfx/vk/LampKeeping.java:368-867` (`RAY_SOURCE`), `:876-1194` (`KEEPING_SOURCE`), `:1204-1421` (`VOLUME_SOURCE`), `:1424-1460` (`numbered`), `gfx/vk/TraceSpike.java`, `integration/CrossApiCheck.java:60-82`, `core/SelfChecks.java:35-43`; `src/test/java/com/comedymonkey/aetheris/gfx/vk/TraceShaderTest.java:66-82` (reads the private `SHADER` field by reflection)
- **Open item:** none
- **Description:** `TracedSun` is 4,008 lines, of which 1,375 are one GLSL compute shader held in two text blocks; `LampKeeping` is 3,109 lines, of which about 1,030 are three more. That is about 2,400 lines of GLSL in Java against 8,423 in `assets/aetheris/shaders/`. These shaders do not go through `GlslPreprocessor` (no `#include`, so constants and structures shared with the OpenGL side are restated and held equal by tests), take their variants by string replacement, get no editor support, and cannot be reloaded without recompiling Java and restarting the game.
- **Reasoning:** The ray shader is the single most expensive thing in the frame (8.4 to 8.8 ms of the worst case) and the one most worked on, and it is the one shader that is hardest to edit and impossible to hot-reload. It also inflates the two "largest classes": by Java alone `TracedSun` is about 2,630 lines and `LampKeeping` about 2,080. Moving the text to `shaders/trace/*.comp` (variants by the preprocessor's defines, which it already supports for `FOREIGN_COPY` and `FAR_SHADOWS`) is the cheapest split of both classes and is the natural first step of TD6's precompiled SPIR-V.
- **Expected impact:** No run-time change. Shorter classes, one shader toolchain instead of two, and the ray shader becomes reloadable with the rest (once TD17 is done).
- **Estimated gain:** n/a
- **Difficulty:** Medium (the tests that read the strings must read the files; the server jar and layering tests are unaffected)
- **Risk:** Low (text moves; the compiled SPIR-V can be compared before and after)
- **Confidence:** Verified in code

### TD16. Package dependencies: one clean outside boundary, several cycles inside, and features living in the device package
- **Files:** `gfx/vk/TracedSun.java:44-51,1214-1230,2348`, `gfx/vk/LampKeeping.java:16-18`, `gfx/vk/PlacedRun.java:7-9`, `gfx/vk/GeneratedFrames.java:21-22`, `gfx/vk/VulkanPresenter.java:22-23`, `gfx/vk/SharedDevices.java:12`, `terrain/TerrainRenderer.java:15-16,3168`, `far/render/FarTerrainRenderer.java:46-47,291,791`, `diag/EngineReport.java:9-15,98`, `gfx/gl46/Gl46Sharing.java:18`, `compat/flywheel/AetherisBackend.java:3-4`, `compat/flywheel/FlywheelGuest.java:6,95`, `integration/material/McPbrAtlases.java:12`, `graph/` (501 lines)
- **Open item:** none (E10 records "the frame does not use the graph at all" as debt without an item)
- **Description:** Built from every `com.comedymonkey.aetheris.*` name in the main sources (132 package-to-package edges). What the picture shows:
  - **Sizes.** `gfx.vk` is 16,105 lines in 34 files, a quarter of the engine; `terrain` 9,727; `integration` 9,585 in 46 files; `far.render` 3,398; `gfx.gl46` 2,218; `gfx.api` 751.
  - **`gfx.vk` is not a device layer.** It holds the device (`VulkanDevice`, `VulkanResources`, `VulkanShaderCompiler`, `SharedDevices`) and also the features built on it: the ray tracer and its scene (`TracedSun`, `LampKeeping`, `PlacedRun`), DLSS and NGX (`Dlss`, `Ngx`, `DlssFiles`, `DlssDownload`), frame generation and pacing, the presenter. Consequently it depends upward on `terrain` (`StructureBook`, `GeometryArena`, `ShapeLooks`, `SunTracer`), `mesh`, `scene` and `far.render` (`FarRayMesh`, `FarMesher` constants), and sideways on the concrete OpenGL backend (`gfx.gl46.Gl46Sharing`, `Gl46FrameCopy`), which `LayeringTest` allows because it only forbids the `org.lwjgl.opengl` package by name.
  - **Cycles.** `terrain` and `far.render` import each other (`TerrainRenderer` owns a `FarTerrainRenderer`; `FarTerrainRenderer` uses `terrain.GeometryArena`, `UploadRing`, `SunTracer`). `terrain` and `core` (`TerrainRenderer.java:3168` calls `core.SkyModel`; `core.Engine` owns the renderer). `diag` and `core`, `diag` and `terrain` (`EngineReport` reads both; both report through `diag`). `gfx.gl46` reaches up into `diag` (`WholeFrame`). `integration` and `mixin`, and `integration` and `compat.*`, depend on each other, which is expected for glue.
  - **The render graph is not the frame.** `graph` (501 lines, with a 316-line test) is used by `integration/CrossApiCheck` at start-up and by nothing in the frame. `docs/architecture/00` section 4 still draws it as the layer every feature sits on.
- **Reasoning:** The outside boundary (TD14) is what makes the engine testable without the game, and it is sound. The inside is a set of large mutually aware packages, which is why the tests need `SunTracer` fakes of 29 methods and reflection into private fields. The single most useful move is a package for what is traced (`trace` or `rays`: `TracedSun`'s scene and frame, `LampKeeping`, `PlacedRun`, `StructureBook`, `SunTracer`) and one for upscaling and presenting, leaving `gfx.vk` as a device; and deciding, one way or the other, whether the render graph is going to carry the frame or should be reduced to what the cross-API check needs.
- **Expected impact:** Maintainability; no run-time effect.
- **Estimated gain:** n/a
- **Difficulty:** Medium (moves and renames, with the two source-reading tests updated)
- **Risk:** Low
- **Confidence:** Verified in code

### TD18. The integration layer is 28 static-only classes with 115 mutable static field declarations
- **Files:** `integration/*.java` (46 files; 28 with a private no-argument constructor and only static members), most heavily `integration/AetherisClient.java` (24 mutable static declarations), `EntityCapture.java` (15), `SignTexts.java` (12), `AutoExposure.java` (9), `RenderSize.java` (8), `FrameGenerating.java` (6), `TextureLooks.java` (6); the hand-written resets `EntityCapture.forget()`, `BlockEntityCapture.forget()`, `TextureLooks.forget()` (`AetherisClient.java:91,879-880`)
- **Open item:** none
- **Description:** The engine's core (`core`, `terrain`, `gfx`) is made of objects with owners and `close()` methods, and `EngineController` replaces the whole `Engine` when it switches. The layer between it and the game is the opposite: process-wide statics, reached from mixins and events, whose state outlives the engine and the world they describe. Each remembers what it must forget by hand (`SignTexts.java:106-113` notices a new renderer by comparing references; `EntityCapture` and `BlockEntityCapture` are told to `forget()` when a tracer is made; `TextureLooks` when resources reload).
- **Reasoning:** Mixins need a static entry point, so some of this is forced. What is not forced is keeping the state there. The pattern is the source of the source-text tests (TD13), of the class of bug the 2026-11-29 review found twice (C6: a static that outlived the engine; C12: a failed start leaking), and of the engine-off-and-on and world-change paths being the least tested in the code. One per-engine (or per-world) session object that the static entry points delegate to, created and closed with the `Engine`, would make "forget on switch" structural instead of remembered.
- **Expected impact:** Fewer stale-state bugs at world change and engine switch; `settings` and the capture classes become constructible in a test.
- **Estimated gain:** n/a
- **Difficulty:** Medium to High (wide but mechanical)
- **Risk:** Medium (lifetimes change; each class needs its switch and world-change behaviour looked at)
- **Confidence:** Verified in code (the counts); the benefit is judgement

### INT-14. Each setting is written down in four places, and `AetherisClient` holds the frame's whole order in static fields
- **Files:** `integration/AetherisConfig.java:11-272`, `integration/AetherisVideoScreen.java:65-183`, `integration/AetherisClient.java:813-915` (`settings`), `integration/AetherisClient.java:57-66, 164-166, 219-223, 283-288, 681-695, 746-752, 810-811, 923` (static state), `integration/FrameMarks.java:38`, `integration/PortalCrossing.java:133`, `integration/MotionBlurring.java:83`, `integration/AutoExposure.java:87`
- **Open item:** O7
- **Description:** A setting is a field and a builder call in `AetherisConfig` (55 of them), a line of `addOptions` in `AetherisVideoScreen` (one method of 120 lines), a setter call in `AetherisClient.settings` (about 50 calls a frame), and its language keys. `AetherisClient` is 1,290 lines with about 30 mutable static fields: it wires the events, runs jitter, starts and stops DLSS, orders the end of the frame (upscale, blur, crossing, frame generation), pushes the settings, moves the fog, draws the sky, relights the hand, works out the held light and listens for chunks and keys. Across `integration/` (without `far/` and `terrain/`) there are about 120 mutable static field declarations in 42 of 46 files. The test "is anyone looking at the timings" is written out in five places.
- **Reasoning:** O7's quality slider and target frame rate need one table that says, for each feature, its settings and what each position sets; today that knowledge is spread over three files and has to be kept in step by hand. The static state is what made INT-10 possible, and it is why none of this class can be tested without the game (the parts that are tested were first moved out: `TracerSwitch`, `Crossing`, `CaptureSchedule`).
- **Expected impact:** Maintenance; the cost of building O7.
- **Estimated gain:** n/a
- **Difficulty:** Medium (a descriptor for each setting that the config, the screen and the push are all made from; the frame's order moved into an object owned by the controller and made anew with each engine)
- **Risk:** Low to Medium (wide but mechanical)
- **Confidence:** Verified in code

### VK10. The start-up checks build a whole second Vulkan device every time the engine switches on
- **Files:** `integration/McHost.java:33-49`, `core/EngineController.java:137-150`, `integration/CrossApiCheck.java:87-121`, `:201-227`, `:280-288`, `gfx/vk/VulkanProbe.java:86-121`
- **Open item:** E10 (the note that the check "runs ... at every start")
- **Description:** Each activation of the engine (game start, and every switch back on) runs `VulkanProbe` (a Vulkan instance on a helper thread) and then `CrossApiCheck`: a Vulkan device with ray tracing, three run-time shader compiles, 200 hand-overs, several `glFinish` calls and read-backs, and a render graph run four times. The tracer then makes its own device, and DLSS a third. `TraceSpike` is not part of this: it runs only with `-Daetheris.devTraceSpike=true`, and the DLSS check only with its own flag.
- **Reasoning:** The check proved the design and found the layout fault (S6); it earns its place once per driver, not once per start. Its result is logged and not acted on. It can be keyed as the pipeline cache already is (card, driver identifier) and skipped when it last passed, or left to a dev flag.
- **Expected impact:** Shorter switch-on, by the time of one instance, one device and the check. Nothing in a frame.
- **Estimated gain:** Not estimable from code; the check logs its own first part ("Vulkan device created in N ms").
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code.

### VK11. The Vulkan device's general compute path serves only the start-up check
- **Files:** `gfx/vk/VulkanDevice.java:440-456`, `:832-850`, `:1488-1557`, `:1569-1664`, `:1705-1713`, `:2160-2173`; `gfx/vk/SpirvBindings.java:45-137`; `gfx/vk/VulkanShaderCompiler.java:45-62`; `gfx/api/ComputeDevice.java`, `gfx/api/DeviceLink.java`; `gfx/vk/SharedDevices.java`
- **Open item:** E10 ("no pass of the frame goes through the graph")
- **Description:** `VulkanDevice` implements the engine's `ComputeDevice`: programs from the engine's GLSL with bindings read out of the SPIR-V, a cache of descriptor sets keyed by everything a dispatch bound, a staging buffer for `writeBuffer`, and batches. The tracer uses none of it (it has its own sets, command buffers and fences). DLSS uses only the batch's begin and end. Everything else is exercised by `CrossApiCheck` alone.
- **Reasoning:** Some 400 lines carry behaviour nobody runs in a frame and that would bite the first real user: a full staging buffer answers with `vkQueueWaitIdle` in the middle of a frame; every close of any object walks the set cache; and the batch's bookkeeping is the cause of VK1. Either a real pass is moved onto it, with those three cured, or it is cut back to what DLSS needs.
- **Expected impact:** Less code to keep true; no effect on a frame today.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code (by search for callers).

### VK14. Two Vulkan devices live side by side, and a third lifetime rule remakes one of them
- **Files:** `gfx/vk/TracedSun.java:566`, `integration/VulkanDevices.java:12-27`, `gfx/vk/DeviceShare.java:79-106`, `integration/DlssUpscaling.java:92-149`, `integration/VulkanPresenting.java:144-161`
- **Open item:** none
- **Description:** The tracer makes a device of its own. DLSS, presenting and frame generation share another, which is closed and made again whenever a user asks for an extension it lacks, each user letting go of everything and taking it up again a frame later.
- **Reasoning:** The remaking exists only because the extension list is not known up front. It can be: the presenting extensions are fixed, and NGX's lists are asked once. One device made once with the union (and used by the tracer too) would remove `DeviceShare`'s let-go protocol, the restart of NGX in VK7, one instance and device's worth of driver memory, and one of the two Vulkan contexts the GPU switches between. It does not reduce the number of hand-overs.
- **Expected impact:** Simpler lifetime, one fewer NGX start. No measurable frame time expected.
- **Estimated gain:** Not estimable from code.
- **Difficulty:** Medium
- **Risk:** Medium (the tracer's device would then outlive the traced-shadows switch)
- **Confidence:** Verified in code.

### FAR19. The measuring switches and the unused occlusion path are a third of the patch renderer
- **Files:** far/render/FarTerrainRenderer.java:83, far/render/FarTerrainRenderer.java:236-238, far/render/FarTerrainRenderer.java:336-348, far/render/FarTerrainRenderer.java:1060-1068, far/render/FarTerrainRenderer.java:1226-1244, far/render/FarTerrainRenderer.java:1414-1460, shaders/far/cull.comp:1-145, shaders/far/terrain.vert:20-37, shaders/far/terrain.frag:28-62
- **Open item:** RT30, FR1
- **Description:** Fifteen switches read from system properties each frame; four builds of the patch shader of which
  two are used (the lean ones); two orders of drawing, of which the one named "old" is the one in use and the other is
  reached only by setting a property to false; the two-pass occlusion test with its compute shader, slots, read-back
  and fence, off since FR1 measured it as a loss. RT30 already says the comparing properties are to come out once the
  owner has seen S9.
- **Reasoning:** Each was right to build for measuring, and each is now a path that is compiled at every start, kept
  in step by hand (`terrain.vert` and `terrain.frag` take the quad apart twice over, "with the very same sums"), and
  read by whoever next changes the renderer. When RT30 is done, far terrain's list is: the fourteen switches other
  than `farOcclusion`, the two full-hand-over programs and the `#else` halves of the two shaders, `NEAREST_FIRST`; and
  a decision on the occlusion test (it is kept "to try elsewhere"; if it stays, FAR8's point 3 still applies).
- **Expected impact:** Start-up compiles four programs fewer; less to keep in step.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### FAR18. `STATUS_TOO_LARGE` cannot happen, so FS7's test has nothing to test
- **Files:** integration/far/server/FarServing.java:614-615, integration/far/net/FarProtocol.java:35, far/store/FarTileCodec.java:63-67, far/store/FarTileCodec.java:197-198
- **Open item:** FS7
- **Description:** Serving answers "too large" for a tile whose bytes are more than `MAX_TILE_BYTES`, 2 MiB. The codec
  refuses to encode a tile of more than 65,536 runs or materials, and by its own sum the longest thing it can produce
  (`MAX_ENCODED`) is about 1.05 MB. No tile that reaches `finish` can be over the limit.
- **Reasoning:** The status, the client's handling of it and the open item are for a case the codec has already made
  impossible. Either the protocol's limit is brought under the codec's (so that the status means something and a
  client need never put together more than, say, 256 KB), or the status is taken out and FS7 closed. A test today
  would have to lower a constant to reach the branch.
- **Expected impact:** None in play; one open item settled.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### TR14. For E7: what the streamer can already answer, and two answers that look right and are not
- **Files:** `terrain/TerrainStreamer.java:641-644`, `core/Engine.java:109-123`, `core/Engine.java:199-201`, `integration/DevScreenshots.java:125`
- **Open item:** E7
- **Description:** Dailies asks the game whether all sections are rendered and how many. The streamer holds what is needed, but neither ready-made figure is it. `Stats.waiting` is `dirty.size() + blocked.size()`, and `blocked` never empties while a world is loaded (TR3: the edge's sections wait for neighbours that do not come), so "waiting is zero" would hold an export for ever. `Engine.terrainSettled()` latches true after the first quiet second and never goes back, so it says "rendered" while a newly loaded area is still meshing. The engine's own screenshots skip the question when the engine is on (`DevScreenshots.java:125`).
- **Reasoning:** The true answer is: nothing in `dirty`, nothing in flight, nothing awaiting upload (sections in `blocked` are not drawable by the game's own rule either). The count is `table.sectionCount()` for solid sections, or the culling passes' read-back counts for those in view. Both are a few lines once the mixin exists.
- **Expected impact:** A Dailies export that waits exactly as long as the terrain needs, neither for ever nor not at all.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified in code

### SH22. The same rules are written out two and three times, and one copy has already drifted into a constant
- **Files:** terrain/resolve.frag:51, 59-98 against terrain/forward.frag:120-134, 172-198, 238-260; lib/lighting.glsl:497-563 against 694-787 against lib/lamps.glsl:38-107; lib/lighting.glsl:408-443 against sky/volumetric.frag:131-156; cull/sections.comp:57-83 against cull/parts.comp:53-79 and far/cull.comp:81-111
- **Open item:** none
- **Description:** (a) Far water (`farWater` in resolve.frag) repeats near water "step for step" by hand: the lanes' roughness, the mirror's strength and alpha, the bed's colour `vec3(0.10, 0.17, 0.38)` and the absorption `vec3(0.23, 0.065, 0.040)` appear in three places, the 0.13 in two. Its opacity is the constant `WATER_SOLID = 0.7`, "what forward.frag reads from the texture": near water takes the texture's real alpha, so a resource pack with clearer or darker water makes the two differ along the line where the game's chunks end, the join the owner has twice sent back. (b) A lamp's marks are decoded in three places (the near loop, the far loop, lib/lamps.glsl) and tested by hand in two more (foreign/light.frag:215-220, lib/lighting.glsl:606-610); lib/lamps.glsl exists to be the one copy and the lighting does not use it. (c) A lamp's shadow picture is addressed by the same forty lines in the lighting and in the light in the air. (d) The pyramid test is three copies. (e) One hash is defined under eight names and the interleaved-gradient number is written out in five files; harmless.
- **Reasoning:** Each pair carries a comment that "the two must be changed together". (a) is already a difference waiting for a pack; (b) is the code most often changed (RT27 to RT29 all touched it).
- **Expected impact:** Shared functions in lib/water.glsl and lib/lamps.glsl for (a) to (c), and far water's opacity taken from the water texture's own alpha (handed to the far mesher or the frame's block), remove the class of fault. No change of picture with the game's own textures.
- **Estimated gain:** n/a
- **Difficulty:** Medium
- **Risk:** Low to Medium (the lighting's loops are balanced code; move them under the tracer tests that already hold lib/lamps.glsl to the same rules)
- **Confidence:** Verified in code (the pack mismatch follows from the code; not seen)

### TD17. Shader edits need a full game restart, while comments and the architecture say a reload picks them up
- **Files:** `integration/McHost.java:56-67` ("a resource reload picks up changes to them"), `integration/DevRemote.java:40,152-156` ("reload: reads the game's resources again, shaders among them"), `integration/AetherisClient.java:90-91` (the only reload listener: `TextureLooks.forget()`), `terrain/TerrainRenderer.java:665-712` (programs made once, in the constructor), `docs/architecture/03-shader-architecture.md:84` ("shaders are reloaded from disk on change and the graph is rebuilt"), `tools/dev-game.sh:14-22` (a start waits up to 150 s)
- **Open item:** none
- **Description:** Programs are compiled in the renderers' constructors from sources fetched through the game's resource manager. Nothing listens for a resource reload to compile them again: the mod's one reload listener forgets texture colours. So `DevRemote`'s `reload`, F3+T, and a resource-pack change all leave the old programs in place, and the statements in `McHost`, `DevRemote` and architecture 03 are untrue. The dev tooling's own header says a game start costs "a minute and a half". The ray shader, being a Java string (TD11), cannot be reloaded by any route.
- **Reasoning:** The engine is 10,800 lines of shader and the work left (O4, O6, O7, the quality slider) is mostly look and cost tuning, which is shader iteration. A wrong belief that a change was live has already cost an hour once (recorded in the project's notes). Since `EngineController.activate` builds a fresh `Engine` with `host.shaderSource()` each time, switching the engine off and on after a resource reload probably already recompiles everything from the reloaded resources (Suspected: I did not trace whether the resource manager serves the new files to a dev run's `processResources` output without a reload); making the reload listener do that switch, or simply correcting the three statements and giving `DevRemote` a `shaders` instruction that does it, is small.
- **Expected impact:** Seconds instead of 90 for each shader trial in the remaining styling and tuning work.
- **Estimated gain:** n/a for frame time; about 90 s a trial of developer or agent time, from the tooling's own figure
- **Difficulty:** Low (off-and-on at reload) to Medium (recompile in place)
- **Risk:** Low
- **Confidence:** Verified in code that no reload path recompiles; Suspected that off-and-on is sufficient

### TD21. Architecture documents and the index describe an engine that was not built
- **Files:** `docs/README.md:20-36`, `docs/architecture/00-rendering-architecture.md:54-70,195,234,240-257`, `docs/architecture/01-pipeline.md:23,67,111`, `docs/architecture/03-shader-architecture.md:74,84`, `docs/architecture/04-material-system.md:49`, `docs/architecture/05-compatibility-layer.md:33,67`, `docs/architecture/06-distant-horizons.md` (113 lines), `docs/architecture/09-performance-strategy.md:108`, `docs/architecture/10-phase-plan.md:18,91-98,140-142,170`, `docs/architecture/11-sky-and-atmosphere.md:1`, `docs/architecture/13-far-terrain.md` (544 lines), `docs/architecture/13-upscaling-and-frame-generation.md` (same number), `docs/architecture/12-veil-lights-bridge-proposed/VeilLights.java.txt`, `docs/open-items.md` B1 and R-V.5 (stale line references)
- **Open item:** none
- **Description:** Spot-checked against the code:
  - `README.md` indexes architecture 00 to 10 only; 11, 12, both 13s and 14 are not listed, and deliverable 7 is still "Distant Horizons integration design".
  - `06-distant-horizons.md` and `13-far-terrain.md` (657 lines between them) are wholly obsolete. `14-own-far-terrain.md` says it replaces 13; neither 06 nor 13 carries a line at its head saying so. `11-sky-and-atmosphere.md` is titled "with Distant Horizons present". 00, 01, 03, 04, 05, 09 and 10 each still describe Distant Horizons passes, a "LOD G-buffer", phase 8 and research items R-8.1 to R-8.3 that will never be done.
  - 00 section 11 "Package structure" lists `lighting`, `shadow`, `reflect`, `water`, `atmosphere`, `post`, `compat.api` and `compat.dh`, none of which exists, and omits `gfx.vk` (the largest package), `integration`, `far`, `far.render`, `far.store`, `blur`, `crossing`, `exposure` and `upscale`. Section 4 draws the render graph as the layer features are built on; no pass of the frame uses it (TD16). Section 9.1's table still says "Nothing has been traced yet" and lists DLSS licensing as open.
  - 03 section 8 line 84 promises shader reload on change (TD17).
  - Two documents are numbered 13.
  - `open-items.md` cites `AetherisClient.java:394` in B1 and R-V.5 for a catch that is now `TracerSwitch.java:35`.
  - The mod's rename is complete in code and resources: no "WorldRender" remains in `src/`. In `docs/architecture` it survives in one line of 11 and three of 12, as history. The repository folder and `tools/dev-game.sh:7` (`R=/e/Repos/WorldRender`) keep the old name, by the owner's decision.
- **Reasoning:** `open-items.md` is honest and current, and says of itself that the phase reports "are behind the code in places". The architecture set is what a new contributor or agent reads first, and today it would send them to design against Distant Horizons and a render graph. The cure is not rewriting 3,000 lines: it is a one-line "Superseded by 14 on 2026-11-29" at the head of 06, 11 and 13, a corrected package list in 00 (it can be generated from the tree), and the index brought up to date.
- **Expected impact:** Stops the documents misleading the next reader. No code effect.
- **Estimated gain:** n/a
- **Difficulty:** Low
- **Risk:** Low
- **Confidence:** Verified (documents read at the cited lines; code checked by grep)

---


---

# Appendix A: looked at and found sound

## Lamps

- **The far lamps' build thread against the render thread** (`FarLamps.java:238-268, 297-471, 665-741, 782-814`): the
  build reads only arrays the gathering made for it and returns a finished object through the future; the render
  thread patches the lamps' bytes only after taking it; the added lights' array it keeps a reference to is never
  changed in place by `VeilLights` or `CreatureLights` (each hands over a fresh copy). No race.
- **A picture read before it is whole, or after what it was made from changed** (`LampKeeping.java:1121-1152,
  2183-2199, 2342-2396, 2788-2841`): the comparison runs on the card every frame before the rays; a slot handed to
  another lamp is not readable until made; what the card says three frames late about a slot's former lamp is ignored
  (`told <= begunAt`, `begun`). The order within a frame (marks, comparison, faces, rays) is right for the frame a
  picture's last faces are made in.
- **The limit of 63**: held in step in `TerrainRenderer` (64 with the carried light), the tracer's 63, the keeping's 64
  entries, the group of 64 threads that lists one lamp a thread, and the three numbers of 21 bits.
- **Barriers in `record` and `afterRays`**: each stage that reads what the last wrote has one.

## Vulkan, sharing, presenting, DLSS

- **Swapchain.** Acquire results are classified once (`SwapchainState`); an image is never acquired and then dropped (the skip cases are exactly those where none was acquired); suboptimal is presented and remade after; the semaphore each image is presented after is the image's own; fences are waited before a slot's command buffer, fence and acquire semaphore are reused. Remake waits for the queue, hands the old swapchain in and destroys it after. Minimised: nothing is handed over and nothing presented. Not verifiable by reading: exclusive fullscreen and alt-tab over a child window.
- **The pacing thread.** It has its own command pool, fences and acquire semaphores; every queue use is under the device's queue lock; the render thread touches the swapchain only after `drain`; a set's images are used by one thread at a time (`awaitSet`); the monitor round the hand-over gives the happens-before for the unsynchronised fields it reads. One thin spot: `close` joins for 5 seconds and then destroys the thread's pool whether or not it stopped.
- **Barriers and layouts.** Shared images stay in the general layout and are moved to read-only and back round NGX in the same command buffer; swapchain images go undefined to transfer-destination to present with the stage the acquire semaphore is waited at. Conservative (all-commands stages) but correct.
- **Descriptors, mapping, uploads.** The tracer's sets are written once and at resize, never per frame. Buffers the CPU writes are mapped for life. Acceleration structures and meshes are sub-allocated from slabs, so the count of memory allocations is tens, nowhere near the limit. One allocation per image is right for images that must be exported.
- **Pipeline cache.** Keyed by the bytes of the SPIR-V, validated by header before it is given to the driver, written atomically. It is saved only when the device closes, so a crashed session saves nothing; saving after a new pipeline is built would cover that.
- **Timeline semaphores, synchronization2.** No gain: OpenGL's side takes binary semaphores only, and within Vulkan the per-slot fences already avoid every blocking wait.
- **Blocking in the frame.** No `glFinish`, `vkQueueWaitIdle` or `vkDeviceWaitIdle` in a steady frame (all call sites are resize, start, stop, close or the checks).
- **Native bridge.** A version number is checked before any call; a failed start releases what it made; frame generation's parameter map is freed with its feature. Contexts and features are raw pointers trusted from Java, guarded there by `ensureOpen`.
- **Downloads.** Pinned URL at a tag, pinned size, pinned SHA-256 checked from the file on disk before an atomic move into place, and checked again before every load. Nothing to add. (The request's time-out covers the headers only, so a stalled body waits until the player cancels.)
- **`TraceSpike`.** Runs only with `-Daetheris.devTraceSpike=true`.
- **The OpenGL device.** Read in full; the state scope, the restores and the clears are as the 2026-11-29 review left them, and nothing new was found. Image bindings are always write-only, which no shader in the tree contradicts (none reads an image it binds through the device).

## Shaders

- **The Nether portal, the End portal and the crossing.** No textures read; the costs are noise and trigonometry on the portal's own pixels only. The crossing already works its dear part out once for each of the portal's pixels in a small picture and reads it at the window's size; what is left per pixel (the frame's measure, the whirlpools' places for each bolt) could be handed in as uniforms for the same picture, and is not worth touching at 0.3 ms for a few seconds. Their only fault is the 1024-block wrap noted in SH1, and they should be left as they are.
- **Divisions and roots.** Every divide by a length or a sum that can be nought is floored; every `pow` has a base that cannot go below nought; `acos` is clamped. The three cases of C24 are cured. The one unguarded `normalize` is in SH2.
- **Sun shadow filtering** (eight readings, eight more only at an edge, the face's own slope in the map) and the fog early-out are as cheap as that design gets; with rays on they are a fallback.
- **Water.** Fresnel is Schlick's from 2%; ripples and swell are faded out by distance and the roughness raised to stand for them, which is the right filtering for analytic waves; refraction checks that what it finds is under the water; from below there is the window and total reflection outside it. No foam or soft shoreline, which would be a change of look.
- **The solid pass's `discard`.** Far terrain was split into a shader with and without it in FR5 and measured as no gain; the same would be expected of near terrain, so it is not proposed.
- **Colour.** Albedo is kept as the texture has it and taken to light by a 2.2 power, and brought back by the same, consistently in every pass; the piecewise sRGB curve would differ only in the darkest steps.
- **Motion blur, the exposure meter, the culling and pyramid shaders, text.** Nothing to report beyond SH8.


# Appendix B: every `aetheris.*` system property and dev switch

How a switch can be set: as a JVM flag (`-Daetheris.x=...`), through a Gradle `-P` property of the `clientWorld` run
(`build.gradle:28-106`, which turns it into the system property), or at run time by the dev remote's `prop name value`
line (`integration/DevRemote.java:157-160`, `System.setProperty`, only with `-Daetheris.devRemote=true`), which is why
the comparing switches are read every frame. "Once" means a `static final` or a field read when its class or object
is made. "RT30" says whether open item RT30 marks it for removal: **named** (the item names it), **class** (covered
by its words "and the rest, and far terrain's and the signs'"), or **no**.

| Property | Read at | When | RT30 |
|---|---|---|---|
| `lampRaysEveryPixel` | `gfx/vk/LampKeeping.java:252,358` (from `TracedSun.java:1645`) | every frame | class |
| `lampsRemakeOnSectionChange` | `LampKeeping.java:258,2631` | every frame | class |
| `lampPicturesNearestFirst` | `LampKeeping.java:258,2788` | every frame | class |
| `lampsWalkAll` | `LampKeeping.java:260,2565,2638` | every frame | class |
| `lampQueryFromSphere` | `LampKeeping.java:262,2638` | every frame | class |
| `lampWalkUnkept`, `lampShapesByBox` | `LampKeeping.java:267,2639` | every frame | class |
| `lampVolumes`, `lampVolumesOff`, `lampVolumesNoFittingBit` | `LampKeeping.java:276,302,2640,2805`; `TracedSun.java:1414` | every frame (2 to 3 times) | named (`lampVolumes`) |
| `lampsAsFirstRound` | `LampKeeping.java:277,302` | every frame, only if `lampVolumes` is set | named |
| `lampMoversInPicture` | `LampKeeping.java:288,2641,2809` | every frame (twice) | named |
| `lampWalk` | `LampKeeping.java:313,333`; `TracedSun.java:1415` | every frame | named |
| `lampMeasure` | `LampKeeping.java:323,328`; `TracedSun.java:1415` | every frame | named |
| `lampWhy` | `LampKeeping.java:154,158,2640,3056`; `TracedSun.java:1414` | every frame (twice) | class |
| `faintLampShare` | `LampKeeping.java:342,346,2642` | every frame | class |
| `raysOnePass` | `TracedSun.java:1393` (from `:1639` region) | every frame | no |
| `tlasFastBuild` | `TracedSun.java:766` | once per tracer | no |
| `devMirrorDebug` | `TracedSun.java:1402` | at each ray-shader compile | no |
| `lampsByDistance` | `terrain/TerrainRenderer.java:1366` | every frame with more candidate lights than places | no |
| `lampsEverywhere` | `TerrainRenderer.java:2406` | every frame while lamps are traced | no |
| `farLampsOff` | `TerrainRenderer.java:1737` | every solid pass while far lamps are wanted | no |
| `farLampsShown` | `terrain/FarLamps.java:674` | every frame while far lamps are on | no |
| `bendEverywhere` | `TerrainRenderer.java:1947` | every frame while the look is on | no (RT17's comparing switch) |
| `relightCopy` | `TerrainRenderer.java:2852` | once | no (see TD4) |
| `farOcclusion` | `far/render/FarTerrainRenderer.java:1226,1241,1421` | every frame (twice) | class (FR1 keeps it "to try elsewhere") |
| `farAllFaces`, `farNeverWhole`, `farNoCurtains`, `farShortCurtains`, `farVerticesOnly`, `farPlainFragments`, `farSkipNear`, `farNoWater`, `farHalf`, `farOneCommand`, `farAllCurtains`, `farFullVertices`, `farOldOrder` | `FarTerrainRenderer.java:1226-1227,1241` | every frame, each key built by string concatenation | class |
| `farEmptyCommands` | `FarTerrainRenderer.java:1241,1421` | every frame (twice) | class |
| `farDetail` | `integration/AetherisClient.java:692` (from `:836`) | every frame | no (FR4 and O7 want it as a setting) |
| `entitiesEveryFrame` | `integration/EntityCapture.java:80,185,309` | every frame | no (RT22's comparing switch) |
| `textAsTheGameDrawsIt` | `integration/SignTexts.java:55,114,310` | every frame | class ("the signs'") |
| `wholeFrame` | `integration/FrameMarks.java:36` | every frame | no |
| `crossing`, `crossingArriving`, `crossingBolts`, `crossingFlash`, `crossingTurn`, `crossingPull` | `crossing/CrossingOverrides.java:22-23,31-35` (from `integration/PortalCrossing.java:136`) | every frame the crossing pass is asked | no (the owner's tuning switches, O12) |
| `devScreenshots` | once at `gfx/gl46/Gl46Device.java:720`, `integration/DevScreenshots.java:36`; every frame at `AetherisClient.java:815,882`, `FrameMarks.java:38`, `AutoExposure.java:87`, `MotionBlurring.java:83`, `PortalCrossing.java:103` | both | no |
| `devTraced` | `AetherisClient.java:867` | every frame while Traced Shadows is off | no |
| `devRemote` | `integration/DevRemote.java:46` | once | no |
| `devShowcase`, `devSettings`, `devEntities`, `devLook`, `devLights`, `devWater`, `devFakeLights`, `devHold`, `devCreate`, `devTime`, `devFly` | `DevScreenshots.java:39-57,164` | once | no |
| `devWait`, `devTorches`, `devThird`, `devClouds`, `devDive`, `devHigh`, `devPrefix` | `DevScreenshots.java:91,228,248,251,379,386,500` | at a step of a dev picture run | no |
| `devEclipse` | `integration/SkyLight.java:29` | once | no |
| `devFar` | `far/render/DevFarSource.java:30` | once | no |
| `devGlTrace` | `gfx/gl46/Gl46Trace.java:25` | once | no |
| `devTraceSpike` | `integration/CrossApiCheck.java:112` | each engine switch-on | no (TraceSpike is dev-only: TD9) |
| `devDlssCheck` | `integration/McHost.java:44` | each engine switch-on | no |
| `devPresentCheck` | `integration/PresentCheck.java:37` | each engine switch-on | no |
| `ngxDevelopmentLibraries` | `gfx/vk/DlssFiles.java:58` | once | no |
| `ngxLog` | `gfx/vk/Ngx.java:62` | when NGX starts | no |
| `fgClipY`, `fgMotionScale` | `gfx/vk/GenerationCamera.java:49-51` | once | no (RT16/F1: the two conventions never seen) |
| `farCaptureLog` | `integration/far/capture/ChunkCapture.java:37` | once | no |
| `farGenLog`, `farLinger` | `integration/far/gen/FarGeneration.java:74,179` | once | no |
| `farMost`, `farHoldOff`, `farOverrun` | `FarGeneration.java:217-218` | once per server start | no (FG4 wants them configurable) |
| `farGenTest` | `integration/far/gen/FarGenDev.java:36` | never: the class is not loaded (TD2) | no |
| `farStatus` | passed by `build.gradle:91` | read nowhere in the sources | no |
| `devTracedShow`, `devTracedSync`, `devTracedNoCutout`, `devTracedHeights`, `devDumpX/Y/Z` | passed by `build.gradle:53-57` | read nowhere in the sources | no |

Not `aetheris.*` but found by the same grep: `os.name` and `os.arch` (once each, `DlssFiles.java:284-285`,
`VulkanProbe.java:148`, `CrossApiCheck.java:89`, `PresentCheck.java:43`, `VulkanPresenting.java:31`); `wrmark`
(`build.gradle:413`, a marker on the dev game's command line that `tools/dev-game.sh:31` uses to find the process).

Two things the table shows that are not in a finding of their own: `build.gradle` still passes eight properties that
no code reads (`devTracedShow`, `devTracedSync`, `devTracedNoCutout`, `devTracedHeights`, `devDumpX`, `devDumpY`,
`devDumpZ`, `farStatus`); and about 25 comparing switches outside the lamps', far terrain's and the signs' are not
named by RT30 and would survive it unless the item is read broadly.

---


# Appendix C: what each reviewer did not cover

## Ray tracing core

- docs/reviews/2026-11-29-correctness.md and -efficiency.md: searched for the tracer (no mention of TracedSun,
  SunTracer, StructureBook, the trace shaders or acceleration structures) and not read further.
- terrain/ShapeLooks.java, CapturedShapes.java, ShapeCapture.java (they serve the tracer): skimmed only, for waits and
  allocations; no finding claimed from them.
- The lamps' part of the ray shader (`LampKeeping.RAY_SOURCE`, spliced between the two halves of TracedSun's text) and
  `keeping.record` / `afterRays`: another reviewer's. My reading of the shader's barriers and of what each dispatch
  reads and writes stops at those calls.
- VulkanDevice beyond the two methods above: image layouts of the shared images, descriptor writes, the shared
  semaphores and `Gl46Sharing` were taken as working.
- gfx/vk/TraceSpike.java and the tracer's unit tests: not read.
- The minimum scratch alignment the card reports is not asked for; 256 is assumed (true of the cards I know, not
  checked against the device's limits in code).

## Lamps

- `compat/veil/VeilLightValues.java`, `compat/veil/VeilSizes.java` and `terrain/LampReach.java` were read with their
  comments stripped (code only); `terrain/AddedLights.java` was not read.
- `docs/reviews/2026-11-29-correctness.md`, `-efficiency.md` and `-fixes.md` were searched for lamps and lights, not
  read through: they are from before the lamps' keeping, the far lamps and the steadying pass were built. The one
  overlap found (the light pictures' 48 MB and their redraw rule, efficiency review lines 216 and 415) is not reported
  again; LMP3 is the part of it that is still there.
- The rest of `lib/lighting.glsl` (below line 845), `foreign/light.frag`, `terrain/forward.frag` and `trace/depth.comp`
  were not read; what LMP4 says of the rough bit and of pixel parity rests on the phase notes and on comments in
  `TracedSun.java`.
- The tests under `src/test` were counted, not read.
- Nothing was run: every millisecond above that is not quoted from the phase notes is an estimate.

## Vulkan, sharing, presenting, DLSS

- `gfx/vk/TracedSun.java`, `LampKeeping.java`, `PlacedRun.java`: excluded by the task. They were searched only for how they use the device (submissions, waits, hand-overs, allocations, shader features), which is where VK3, VK5 and VK12 touch them.
- `docs/reviews/2026-11-29-correctness.md` and `-efficiency.md` were searched for this scope, not read through; that review says of itself that it did not cover `gfx/vk/`.
- `integration/DlssCheck.java` and `PresentCheck.java` (only when they run was checked), `integration/McHost.java` beyond `describeTracingDevice`, `core/EngineController.java` beyond `activate`.
- The tests under `src/test`.
- Nothing was run: no validation layers, no measurement. Fullscreen, alt-tab, vertical sync with frame generation and capture programs remain as untried as the open items say.

## Near terrain and engine core

- `exposure/EyeAdaptation.java` and `blur/ShutterClock.java`: declarations only (arithmetic with no device calls); not read line by line.
- `shaders/terrain/gbuffer.frag`, `forward.frag`, `resolve.frag`: outputs, discards and the reflection calls only; their full review is the shader reviewer's.
- `terrain/FarLamps.java`, `SunTracer.java`, `StructureBook.java`, `MovingStructures.java`, `PartCulling.java`, `ShapeCapture.java`, `PreparedText.java`: others', by the brief. TR12 item 5 touches what `FarLamps` does when the lights' version changes; that side was not read.
- Lock contention among the meshing threads inside the game's own code (the model renderer, tint caches, the light engine read from workers) could not be judged from this repository.
- Nothing was measured: every millisecond and megabyte above is arithmetic from the code, and the two largest (TR3, TR4) want a reading with the whole-frame report before and after.

## Far terrain

- The tracer's side of far terrain (`terrain/SunTracer`, `gfx/vk/TracedSun`: `farStored`, `farShown`, `farCover`, how
  a patch's structure is built and compacted). FAR4, FAR7, FAR13, FAR14 and FAR16 say what far terrain hands it and
  how often, not what it then costs there.
- `terrain/UploadRing.java` and the allocator behind `GeometryArena` (`FreeListAllocator`): how the arena fragments as
  patches come and go was not looked at.
- FR3 (water and entities reading the far map) and FG3 (block entities in captured tiles): their code is outside this
  scope and was not checked.
- The tests under `src/test` for these packages were not read.
- Nothing was run: no figure here is a measurement of this audit's.

## Game and mod integration

- Nothing in the scope was left unread. The two files edited during the review were not read again after their edit.
- Not read, so everything said of them is Suspected: Flywheel's, Veil's, Sable's and Create's sources, and the game's (the mixin targets were checked against the game in the 2026-11-29 review and are taken from there).
- E7 (Dailies' section counts) is as the open item says: no mixin touches `hasRenderedAllSections` or `countRenderedSections`; `Engine.terrainSettled()` (used at `integration/DevScreenshots.java:83`) is the answer such a mixin would give. Not reported again.
- B1 (shaderc), R-10.3 (levitite): nothing new found in this scope.
- What a choosing of lights costs today (INT-7) and what `setBlockEntities` costs the GPU (INT-4) are in other reviewers' files.

## Shaders

- Nothing was run: no timing, no picture. Every "Suspected" above wants a look in the game, and every estimate wants the stage timers.
- shaders/trace/ (others have it), and so whether the tracer shares the depth precision of SH3 or the lamp decoding of SH9 and SH22.
- The Flywheel backend's shaders under assets/aetheris/flywheel/ (outside the folder given).
- The Java that fills the uniform block and builds the far lamps' grid, the light grid and the shadow matrices: read only as far as needed to know how each pass is run. Whether `uFogColor` follows the camera's heading (SH19) and how the inverse view matrix is formed (SH3) were not checked.
- The blur/, exposure/ and upscale/ Java beyond finding the call sites.

## Build, tests and structure

- `docs/reviews/2026-11-29-correctness.md` and `-efficiency.md`: headings only, plus what `-fixes.md` says of each
  finding. I did not read their bodies, so a finding here could in principle repeat one of theirs; I believe none
  does (theirs are rendering findings; TD4 is the one they touch, and it is the fixes note's own left-over).
- The brief's rule "read every file in your scope in full" was not met for the main sources: 285 files and 62,000
  lines were covered by grep and by outlines of the six largest, with about two dozen files read in whole or large
  part. Method bodies of the large classes were read only where cited.
- Test bodies: four layering tests and a handful of others read; the rest characterised by name, size and grep.
  "No test names the class" is exact; "thin" is a judgement from which members the tests call.
- `native/aetheris_dlss.cpp` (537 lines), `tools/levels.ps1`, `tools/montage.ps1`: not read.
- `docs/phases/` (54 notes), `docs/analysis/`, `docs/research/`, and architecture 01 to 05, 07 to 10, 12 and
  13-upscaling beyond the lines cited: not read.
- Dead methods in general: I proved dead classes (every class's name searched in every other file) and the specific
  methods named in the task; I did not search every method for callers.
- `sun.misc.Unsafe` on other launchers, the server jar on a real dedicated server, and the client jar in a normal
  launcher: these need running, which the brief forbids. They are reported as unproven, not as failing.
- Whether the tests pass today: not run.
