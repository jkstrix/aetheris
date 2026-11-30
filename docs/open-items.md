# Open items

The one list of what is not done. Each item was checked against the code on 2026-11-30 (working tree, uncommitted changes included), not taken from the phase reports, which are behind the code in places. Tick an item when it is done and say where; add new items at the end of their section with the next number.

Java paths are under `src/main/java/com/comedymonkey/aetheris/`, shaders under `src/main/resources/assets/aetheris/shaders/`.

## What is left, sorted

Sorted on 2026-11-30 at the owner's asking: the 62 open items by what they stand in the way of. The sorting is a
judgement, made by the assistant and not yet gone over by the owner; the items themselves are in their sections below.

**Needed before the engine is called finished (15 when sorted; RT9, B6 and frame generation done since, 12 left):** features asked for and not built, faults, and what the
project's own rules ask for.
- ~~Frame generation: RT16 with its part F1.~~ Done 2026-11-30, running in the owner's game.
- Create, Sable and Flywheel: RT6 (their moving structures in the ray scene) and E5 (the engine drawing contraptions
  and sub-levels itself). The largest piece of work left.
- Ray tracing gaps that show (RT5 and RT2 done 2026-11-30): RT9 (beyond 16,384 sections nothing casts a traced shadow, which a 32-chunk view
  passes), RT5 (chests and other block entities cast none), RT2 (water, glass, entities and the hand still read the
  shadow maps).
- Faults: B5 (no shadow under a canopy at noon: found not to be a fault), B6 (held bloom and lighting when the render size is not native),
  B4 (an OpenGL error from Veil's light pass: cured), B3 (entity shadows with rays off: seen, done).
- Asked for by the owner, all done: O1 (motion blur), O3 (automatic exposure), O8 (the moon resized to match the sun, added after the sorting and done).
- Housekeeping the rules ask for: RT15 (unit tests for the tracer: done), B2 (dead shadow-map code), S1 (steps the owner
  has not yet said they have seen).

**The optimisation pass, which the owner has put at the end (6):** RT1 (shadow maps drawn though rays are traced),
RT17 (portal bending's cost on every pixel), RT19 (ray tracing structures not compacted, 237 MB), FR1 and FR5 (far
terrain's culling and a cheaper shader), R-V.2 (what sharing between the two graphics APIs costs at full size).

**Later by the owner's decision (4):** O4 (styling the Nether), O6 (styling the End), O7 (the new settings screen),
and FR4 (far detail on the settings screen), which belongs with O7.

**Needed before a public release or the server, not before the engine works (15):**
- Shipping ray tracing and DLSS outside the dev game: B1, R-V.6, R-V.5.
- Far terrain on a server with other players: FS1 to FS8, FG4, FG5.
- FT4 (two games opening the same far-terrain folder), E7 (Dailies' section counts).

**Good to have, none of it in the way (21):**
- Ray tracing refinements: RT3, RT4, RT7, RT8, RT11, RT13, RT14, RT18.
- Far terrain refinements: FR2, FR3, FG1, FG2, FG3, FT1, FT2, FT3, FT5, FT6.
- Research that closes when its subject is built or tried: R-1.2, R-9.1 and R-9.2, R-10.1 to R-10.3.

(15 + 6 + 4 + 15 + 21 = 61 items in 62 lines: RT16 and its part F1 are two lines.)

## Blockers and faults

- [ ] **B1. shaderc is not in the built jar.** `build.gradle` jar-in-jars `lwjgl-vulkan` only; `lwjgl-shaderc` and its Windows natives are dev classpath only. Outside a dev run `TracedSun` cannot compile its shader, catches the `LinkageError` and falls back to shadow maps (`integration/AetherisClient.java:394`). Blocks shipping ray tracing (R-V.6).
- [x] **B2. Dead entity-shadow-map code.** Removed 2026-11-30 with RT2: the entity map, its target and its calls in `TerrainRenderer`, `uEntityShadows` in the four shaders, the test. The frame block keeps the slot, unused, so nothing after it moves.
- [x] **B3. Rays-off entity shadows not seen in game.** Seen 2026-11-30 in the test game at 3840x2160, a cow, a villager and an armour stand on a stone floor at noon: with traced shadows off each mob has the round shadow of the game under it (the armour stand has none, as in the game), and with them on each casts its traced shadow.
- [x] **B5. No shadow under a canopy at exactly noon.** Not a fault, looked into 2026-11-30. The sun of the engine is never straight overhead: `SkyLight` leans it a quarter to the south (z = 0.25, about 14 degrees), so at noon a shadow falls one block to the side for every four blocks of height. A single slab four blocks up leaves the floor right under it lit and darkens the block beside it, which is what was reported. Seen in the test game with a five-by-five canopy and a single slab four blocks over a floor: both cast their shadows at `time set 6000`, one block off, with rays and with shadow maps alike.
- [x] **B4. "Depth formats do not match" GL error.** Cured 2026-11-30. Caught with `-PdevGlTrace` and a light of Veil set by the dev remote (`veillight`): it is Veil, in `LightRenderer.render`, copying the depth of the main target into its light framebuffer before it draws its lights, once for every light pass with a light of Veil in view (so every frame near a Flight Goggles lamp, and never where there is none, which is why six starts of seven had none). Veil's light framebuffer holds depth and stencil in one (DEPTH32F_STENCIL8); the main target held plain depth, so OpenGL refused the copy and Veil drew its lights against stale depth. It happens with the engine switched off too. The cure: with Veil installed and the engine drawing, the main target is given a stencil buffer (`RenderTarget.enableStencil`, as Create's library does on demand), which makes it the very format Veil's is; the smaller target of a render scale under 100 follows it. Seen on the card with the trace on: no error with a light of Veil in view at 2560x1440 and at 3840x2160, with the engine lighting it and with Veil lighting it, and after the engine was switched off and on; day and night pictures as before; frame time unchanged (4.8 ms). Two cures tried first and undone: giving Veil's renderbuffer the main target's format left its framebuffer incomplete, because the renderbuffer is its stencil as well.

## Ray tracing

- [ ] **RT1. Shadow maps drawn while tracing.** `drawShadowMaps`, `drawLightShadows` and the far shadow map run every frame before `traceSun` (`TerrainRenderer.java:1328-1340, 1396`): full cost, nothing saved.
- [x] **RT2. Everything else reads the traced sun.** Done 2026-11-30 (`docs/phases/13-traced-shadows-for-the-rest.md`): water, glass, entities and block entities by rays sent late in the frame; the light shafts and the hand by two sun maps made by rays. With rays off nothing of it runs. Seen in the test game: shadows of the chest, the banner, the bell and a sheep fall on water, and stained glass tints the water and the floor under it; no OpenGL error; no leak on switching rays, the engine or the render scale. Cost, measured back to back against the commit before over a lake at 3840x2160 with DLSS quality, another game sharing the card: about 0.8 ms a frame (RT21). Not yet seen: the hand in shade, shafts past a chest, a mob behind glass.
- [ ] **RT3. Bent light through glass** (stage 6, second half). Glass tints rays but does not refract them.
- [ ] **RT4. Stained-glass tint is one hard ray**, unfiltered; the denoiser discards it (`trace/denoise.frag:33`).
- [x] **RT5. Block entities in the ray scene.** Done 2026-11-30 (`docs/phases/13-traced-shadows-for-the-rest.md`): chests, signs, banners, bells, lecterns and the rest are captured through the game's own block entity renderers, within the 16-chunk reach, once a tick and only handed over when they change. Seen in the test game at 3840x2160: a chest, a sign, a banner, a lectern and a bell each cast their shadow with rays on and none with rays off. Not yet seen: a chest lid opening, a lamp's shadow of a chest at night, mods' block entities.
- [ ] **RT6. Create, Sable and Flywheel moving structures in the ray scene.** A contraption entity passes through `EntityCapture`, but Flywheel's blocks are probably not captured (unchecked). The tracer can now hold and move such structures (`SunTracer.structureStored/structurePlaced/structureReleased`, phase 09); nothing captures their meshes yet (E5).
- [ ] **RT7. Entities in reflections.** The reflection ray uses mask `0x01`, terrain only (`TracedSun.java:1211`).
- [ ] **RT8. Far terrain casts no traced shadow**; it keeps its own map.
- [x] **RT9. 16,384-instance limit.** Raised to 65,536 on 2026-11-30 (`MOST_INSTANCES` in `gfx/vk/TracedSun.java`; about 16 MB of instance and table memory). Run at 32 chunks, some 28,000 sections: tracing starts and the warning that the rest cast no traced shadow no longer appears. It is still a constant, shared by sections, moving structures and the entities.
- [x] **RT10. Second copy of the vertices.** Done, run on the GPU, and the saving verified by the owner on 2026-11-30 (phase 09, `docs/phases/09-structures-from-the-arena.md`): while tracing, the arena's solid buffers are Vulkan memory OpenGL imports, and the tracer builds from and reads the meshes where they lie. Only stained glass is still copied (it lives in the blended meshes, which are re-sorted). The structures' own 237 MB is RT19.
- [ ] **RT11. Haze in lamp light.** `sky/volumetric.frag` is sun and moon only.
- [x] **RT12. Lensing and heat haze at portals.** Done in `terrain/resolve.frag:107-137`: wavering beside a Nether portal's frame, a pull towards the End portal. Terrain only (not sky, entities or the hand), and eight more G-buffer reads a pixel with the look on: see RT17. Seen in stills only.
- [ ] **RT13. Glowing eyes by day**: switched off where the place is bright (`foreign/light.frag:193`).
- [ ] **RT14. Lamp shadows are not denoised over time**; only a 3×3 vote (`terrain/resolve.frag:230`).
- [x] **RT15. Unit tests for the tracer.** Done 2026-11-30 (`docs/phases/13-tracer-tests.md`): 52 tests for `TracedSun`, `SunTracer`, `EntityCapture`, the switch that starts the tracer and the trace shaders (compiled in the tests, their bindings and shared constants checked against Java). They found a fault, cured with them: the names the game writes over entities cast traced shadows.
- [ ] **RT17. Portal bending costs eight G-buffer reads a terrain pixel** whenever the look is on, portal in view or not (`terrain/resolve.frag:116-127`). For the optimisation pass.
- [ ] **RT18. Lamp light through stained glass is one tint for all lamps at a pixel**, three bits a colour, the mean over the lamps that reach it (`gfx/vk/TracedSun.java`, `terrain/resolve.frag:225`). A red and a blue window lit by different lamps average.
- [ ] **RT19. Bottom-level structures are not compacted**: 237 MB in the owner's world (`docs/phases/07-traced-sun-shadows-step1.md`). Compaction (a size query after the build, a copy into a structure of that size) usually halves it.
- [x] **RT16. Upscaling and frame generation** (stage 7, Vulkan V4). Planned on 2026-11-30 in `docs/architecture/13-upscaling-and-frame-generation.md`, with R-V.3 resolved there: jitter (U1), motion vectors (U2), render size apart from output size (U3), the engine's own temporal upscaler (U4), the bridge to NVIDIA's NGX (N1) and DLSS in the frame (N2), presenting through Vulkan (F0) and frame generation (F1). Today only a greyed-out button (`integration/AetherisVideoScreen.java:121`). NVIDIA's files are not shipped with the mod. State on 2026-11-30:
  - [x] **F0, presenting through Vulkan**: merged (`docs/phases/11-presenting-through-vulkan.md`), behind `presentThroughVulkan`, off by default. Run on the card at 1920 by 1080: the window shows the whole picture, 11,000 frames presented and none dropped, switched on and off without a restart, about 0.4 ms of CPU time a frame. Not tried: resize, minimise, fullscreen, alt-tab, vertical sync, 4K, capture programs. Whether NVIDIA's Smooth Motion then takes effect is for the owner to try (F1 hangs on it).
  - [x] **N1, the bridge to NGX**: merged (`docs/phases/11-dlss-bridge.md`). On the card: DLSS 310.9.16 starts on the mod's Vulkan device and upscales the check's pattern correctly through the device link, 0.16 ms of GPU time for a small image; without NVIDIA's file the game starts and says DLSS is not available. Starting NGX took 8.5 seconds at start-up on the one run made, every time the engine switches on with the file present: to be looked at before N2. The download box is built and opened by nothing yet. **For the owner before a public release:** the mod's own library has NVIDIA's static library linked into it, and NVIDIA's licence does not let that be given the mod's open licence. (The download itself: the owner on 2026-11-30, "CurseForge should be fine"; not to be asked about further.)
  - [x] **U1 jitter, U2 motion vectors**: merged (`docs/phases/11-upscaling.md`), off by default. On the card: jitter moves the picture frame to frame, motion vectors cost 0.01 ms and read zero standing still.
  - [x] **U3 render size**: done, and used by the owner at 4K with DLSS at quality mode on 2026-11-30. Merged, off by default (render scale 100). As first built it remade Veil's buffers twice a frame and cost 5 ms; now Veil is sized once and the hand is drawn at the render size with the world. At a 1080p window, render scale 50 gives 352 frames a second against 301 at native. Not yet seen: the full mod set while scaled, glowing outlines, resize while scaled, 4K, and by the owner at all.
  - [x] **U4 temporal upscaler**: done; merged, off by default. After two faults were cured (distances measured in the wrong pixels, a clamp too tight for one-pixel detail) it gives clean edges at render scale 50 and 67; softer in texture than native. Not seen in motion.
  - [x] **N2 DLSS in the frame**: seen by the owner in their own game on 2026-11-30, "it's so friggin' good". Built 2026-11-30 (`integration/DlssUpscaling.java`, `shaders/upscale/dlss_pack.frag`, the setting `dlss`, a switch on the video screen that offers the download). Run on the card at a 1080p window: DLAA, quality and performance modes all upscale correctly, edges clean and steady; DLSS itself 0.32 to 0.35 ms of GPU time at that size; the jitter's direction settled by trying all four (only the one in use stands still). Frame rates there say little, the scene being held back by the CPU: native 313, DLAA 255, quality 297, performance 322. Starting DLSS takes about 3.4 seconds the first time it is switched on, and the start-up check that also started it is now run only when asked for. Not seen: 4K (where it is meant to pay), anything in motion, the download box used for real, the full mod set, and by the owner at all.
  - [x] **F1 frame generation**: built 2026-11-30 (`docs/phases/12-frame-generation.md`): DLSS Frame Generation through NGX's own interface, on one Vulkan device shared with DLSS and the presenter, the mod presenting the generated frame and then the real one from a pacing thread; the setting `frameGeneration` and a switch on the video screen, which fetches NVIDIA's second file. Run on the card at a 1080p window: 206 frames a second drawn and 412 shown, generation 0.83 ms of GPU time, real frames held back about 6.4 ms; with DLSS at quality mode as well, 198 drawn and 395 shown; switched off again and the game closed with nothing reported wrong. The card offers up to 5 generated frames between two; one is made. NOT seen: the generated frames themselves (the game's own screenshots show only real ones), so whether they are right while turning or moving, and the two conventions the agent could only read and not see (which way clip y points, the motion scale; each has a switch, `-Daetheris.fgClipY=flipped`, `-Daetheris.fgMotionScale=normalized`); vertical sync, the frame limiter, resize and fullscreen with it on; 4K. Reflex is not built: the game draws in OpenGL, which it cannot watch. Earlier the same day Smooth Motion was tried by the owner with `presentThroughVulkan` on and "seemed to do nothing".
  - Where it starts from: the owner reports about 130 frames a second at 4K on 2026-11-30, before any of this is switched on (7.7 ms a frame; the target is 200, which is 5 ms). **With DLSS at quality mode the owner reports 260 and more at 4K the same day (3.8 ms a frame): the 200 target is passed, before frame generation and before the optimisation pass.** The settings and place of that figure are not recorded; a like-for-like measurement is to be made when N2 is in.

## Owner's decisions

- [x] **D1. Nether portal tones.** Put back at the owner's word ("restore portal"): `lib/rift.glsl:63` and four more are as in the approved picture.
- [x] **D2. The rest of the Nether portal brief.** Done round the portal without touching its surface or frame: daylight dimmed near it (`lib/lighting.glsl:423`), smoke drawn in (`integration/RiftParticles.java:62`), wavering beside the frame (RT12). Strength of the dimming not judged by the owner yet.

## Asked for by the owner

- [x] **O1. Motion blur.** Done 2026-11-30 (`docs/phases/13-motion-blur.md`): settings Motion Blur (off by default) and Shutter; a shutter in game time (so a higher frame rate blurs less, and a Dailies export blurs evenly), gathered at the window's size after the upscaler and before frame generation and the interface, the hand kept sharp. It makes its own streaks from depth against the camera of the last moment of game time, not the motion vectors, which are against the last frame drawn and are nothing in a Dailies export. Camera motion only: things moving past a still camera are not blurred. Seen in the test game at 3840x2160 turning at 120 degrees a second: sharp with it off, sideways streaks at 50%, twice as long at 100%; 0.22 ms GPU while turning, 0.09 ms standing; no OpenGL error. Not yet seen: the hand, frame generation with it, a Dailies export.
- [x] **O2. 200 fps at 3840×2160 measured.** Met with DLSS on, by the owner's own figures on 2026-11-30: 260 and more at 4K at quality mode, against about 130 at native size, which is still under the target. No benchmark mode or export was built; the optimisation pass is still to come. As it stood: Not measured since bounce, bloom and entity capture. There is a timing overlay and `-PdevSize`, but no benchmark mode or export (R-11.1).
- [x] **O3. Automatic exposure.** Done 2026-11-30 (`docs/phases/13-automatic-exposure.md`): settings Auto Exposure (off by default) and Exposure (compensation). The picture is metered by a histogram on the GPU; the day and night rule stays the anchor and the meter adjusts it within limits, in game time, snapping at a teleport or a change of dimension. Seen in the test game at 3840x2160: a usual day and a usual night read gain 1.000 exactly (the look as dialled in), a torchlit stone box by day opens +0.69 stops and comes back to 1.000 outside; the meter costs 0.011 ms GPU, nothing waited for; no OpenGL error. Not yet seen: lava, the Nether and the End with it on, a Dailies export.

- [ ] **O4. Styling the Nether.** Not started, and not to be started until the engine is finished (the owner, 2026-11-30: "Nether isn't done, just the lava, we are going to style that later"). Only its lava has had art direction.

- [x] **O5. End portal.** Passed by the owner on 2026-11-30 ("looks good") after the ringed worlds were made rare, scattered and drifting. `lib/endvoid.glsl`, `integration/VoidParticles.java`. Not to be changed without being asked.
- [ ] **O6. Styling the End.** Asked for by the owner on 2026-11-30 as a task of its own: the End as a place (its sky, its light, its ground and islands, the void below), as the Nether is to be styled (O4). Not started. The End portal (O5) is done and is not part of this.
- [ ] **O7. A new settings screen.** The owner, 2026-11-30: the screen "is getting busy"; once all the features are dialled in it is to be redone, and that work comes last. `integration/AetherisVideoScreen.java` as it stands gains a control with each feature and has no grouping to speak of. Not to be started until the features are settled. Wanted in it (the owner, 2026-11-30, for when the implementations are finished): **a target frame rate** the player sets, with the engine choosing what to give up or generate to hold it (the frame generation interface has a target frame rate of its own, `DLSSG.TargetFrameRate`, and the render scale and the number of generated frames are the other things that could follow it); and **options grouped into sets** that switch on and off together.

## Not yet seen by the owner

- [ ] **S1.** Materials step 1 (02) and lighting steps 4 to 8 (03).
- [x] **S2.** Section culling above ground and while moving fast (01c step 3). Verified by the owner on 2026-11-30: works, no glitches.
- [x] **S3.** Lava's flicker and heat shimmer in motion. Seen by the owner on 2026-11-30: "I love it", with one fault, faint strips on the lava's texture. Those were the heat shimmer moving the lava's own rows; the lava itself is now left out of the shimmer (`terrain/resolve.frag`). Seen again by the owner the same day: "spot on". (Lava itself, flowing and in the Nether: seen by the owner, "looks great". That is the lava only: see O4.)
- [x] **S5.** Phase 09 (the Vulkan device, and structures from the arena), merged to main on 2026-11-30 and run on the RTX 5090 in the test world. Seen working, in stills: tracing starts and is switched off and on without error, device loss or a leak warning at close; the pipeline cache file is written; morning shadows of a stone slab, of leaves and of the player; red and blue shadows through stained glass; a lamp's shadows through iron bars at night; a lamp's light red through red glass; leaves removed and their shadow gone. Verified by the owner on 2026-11-30: fast flight, 32 chunks, reflections, the memory saved and 4K frame time. The moving-structure calls have no caller yet (they wait for the Create and Sable work).
- [x] **S4.** Seen by the owner on 2026-11-30: "the wobbles are too tight, everything else is chef's kiss". The wavering beside a Nether portal's frame now runs in waves about seventy pixels long where it had twenty-seven (asked for by the owner; nothing else of the portal is changed). Seen again by the owner the same day: "spot on". Not to be changed again unless asked. What was listed: from the night of 30 November, stills only on my side: Nether portal bending and inward smoke in motion, daylight dimming beside a Nether portal, joined glass no longer casting frame lines, lamp light through stained glass, a section that is glass only.
- [x] **S6.** Shared images now laid out alike by both APIs (2026-11-30, `docs/phases/09-vulkan-device-compute.md`). Every image shared between OpenGL and Vulkan had been cut into blocks and shuffled between the two; ray tracing never showed it because each pixel went in and came out at the same place. Cured by giving an image dedicated memory only where the card asks and telling OpenGL the same. Seen by me after the cure: morning and night stills of the test scene look as before. Verified by the owner after the cure, 2026-11-30: fast flight, 32 chunks and reflections, all good. 4K waits for the optimisation pass.
- [x] **S7.** Veil lights (E4): seen by the owner on 2026-11-30 with Flight Goggles Compat lamps, "these all look good": the coloured pool, an entity lit once, flicker and warm-up, no light through a wall, and the brightness against vanilla with Veil at the default strength. Not looked at: a street of 40 lamps.
- [x] **S8.** Two faults of water the owner reported on 2026-11-30, cured, and seen by the owner the same day: "looks good". (1) Pale bands and zigzag lines across a lake at night: far water, and near water where it goes over into far water, showed a lake bed of the day's colour at any hour, so by night the shallows and the far side of the join stood out; the bed is now lit by what light there is (`terrain/resolve.frag`, `terrain/forward.frag`, `FAR_BED_DAYLIGHT` in `lib/water.glsl`). Seen by me before and after, at night while chunks load, and by day unchanged; a faint thin line can still be made out at the join. (2) The edges of water flickering while walking with view bobbing on: distance in front of the camera was worked out from depth as for a plain projection, and the game folds bobbing into its projection; it is now exact (`distanceAhead`, `lib/terrain_frame.glsl`; used by water, reflections of the screen, clouds and the bounce gather). Not reproduced by me (my test game cannot walk); without bobbing the picture is as it was.

## Far terrain: rendering

- [ ] **FR1. Hi-Z occlusion culling of patches.** There is a CPU frustum test and a test of whether loaded chunks cover a patch (`FarTerrainRenderer.java:629, 788`), but no depth-pyramid test.
- [ ] **FR2. Far mountains shading ground within the wide map.** The far map is read only beyond it (`lib/lighting.glsl:229`).
- [ ] **FR3. Water and entities read the far shadow map.** `FAR_SHADOWS` is defined for `terrain/resolve.frag` only (`TerrainRenderer.java:487`).
- [ ] **FR4. Detail distance on the video screen.** Only the JVM property `aetheris.farDetail` (`AetherisClient.java:251`).
- [ ] **FR5. A cheaper patch shader without discard.**

## Far terrain: generation

- [ ] **FG1. Recapture stored tiles after a resource-pack change** (`ClientFarCapture.java:144`).
- [ ] **FG2. Biome tint blending**: one 4×4×4 cell's biome (`TileBuilder.java:190`).
- [ ] **FG3. Block entities in captured tiles**; they fall back to the particle icon.
- [ ] **FG4. Generation settings configurable.** Serving limits are in `FarServerConfig`; `FarGenServer.java:98` still uses `FarGeneration.Settings.defaults()`.
- [ ] **FG5. Server-side debounce of changed chunks.** The server captures on every save and load (`FarServer.java:318-323`); `DirtyChunks` is client only.

## Far terrain: server

- [ ] **FS1. Palette identities in the protocol**, so clients recolour map-coloured tiles. `ClientFarCapture.recolour` has no callers.
- [ ] **FS2. Coarse-tile generation for remote players** (`FarServing.java:577`). Singleplayer is covered by `FarFrontier` and `RoughPass`.
- [ ] **FS3. Global bandwidth cap** across players; only per player.
- [ ] **FS4. Live config reload**; limits are read at server start.
- [ ] **FS5. Permission node** for generation.
- [ ] **FS6. Tell the client when a subscription is pruned** (`FarServing.java:240`).
- [ ] **FS7. Test for `STATUS_TOO_LARGE`.**
- [ ] **FS8. Serving counts a rough tile as held.** `FarServing` asks `has` (`:291, :588`); `FarStore.kind()` could tell them apart.

## Far terrain: storage

- [ ] **FT1. Region file compaction**; files never shrink.
- [ ] **FT2. Removing tiles, regions or dimensions**, and ageing out.
- [ ] **FT3. Listing tiles in an area.**
- [ ] **FT4. Cross-process lock** so two games cannot open the same folder.
- [ ] **FT5. Store cache budget as a setting.** `cacheMegabytes` sizes serving's cache, not the store's.
- [ ] **FT6. Write throughput flattens between 4 and 8 workers**; cause not found. Tile reduction (60 to 90 µs) not profiled.

## Engine and phase plan

- [x] **E1. Vulkan device owns what is made on it** (V1). Done (`docs/phases/09-vulkan-device.md`, compiled, unit tested, and run on the card: see S5): `VulkanDevice` owns everything made on it as named objects (`gfx.api.GpuResource`; buffers are `GpuBuffer`s from a `BufferDesc`), lets go of what is left on close newest first and logs leaks (`gfx/vk/VulkanResources.java`); layouts, shader modules and compute pipelines are made once per description, through a `VkPipelineCache` kept in `<game>/aetheris/vulkan-pipeline-cache.bin`; `runCompute` reuses them; `TracedSun` and `TraceSpike` make nothing with raw Vulkan calls. Debt listed in the phase note. What it does not do is E10.
- [x] **E10. The render graph can place a pass on either device** (V1's acceptance, split from E1). Done and run on the card (`docs/phases/09-vulkan-device-compute.md`): `gfx.api.ComputeDevice`, which both devices implement and of which `GfxDevice` is the drawing kind; the same compute shader source runs on both (Vulkan moves each kind of binding to its own range and reads the bindings from the SPIR-V); `gfx.api.DeviceLink` (`gfx.vk.SharedDevices`) shares textures and hands the work over; a `RenderGraph` pass names its device. `CrossApiCheck` runs two passes in all four placements at every start and compares every pixel. The work found and cured a fault older than itself: the two APIs laid every shared image out differently (S6). `VulkanDevice` is still not a `GfxDevice`, by the architecture: it does not draw. Remains as debt, not as an open item of its own: no pass of the frame goes through the graph yet (the frame does not use the graph at all).
- [x] **E2. Acceleration structures from the geometry arena, with moving structures** (V2). Done, run on the GPU and verified by the owner (phase 09; see S5): per-section structures built from the shared arena as sections are meshed and re-meshed on block changes; moving structures built once and placed each frame through `SunTracer`, with the bookkeeping in `terrain/StructureBook` (unit-tested). The moving structures have no caller until the Create and Sable work.
- [x] **E3. Region-level culling.** Built, measured, and not merged: nothing to gain. Branch `e3-region-culling` (`d28b3d9`) tests sections a region of 4 by 4 by 4 at a time, and on the card it works, but at 32 chunks with 28,000 sections loaded (RTX 5090, 2026-11-30) the two culling passes cost 0.012 ms of GPU time a frame without it and 0.015 ms with it, for 2 to 9 MB more memory. Testing every section is already as good as free. The branch is kept in case a slower card shows otherwise.
- [x] **E4. Veil lights in the engine's lighting** (phase 9). Merged 2026-11-30 (`docs/phases/10-veil-lights.md`): Veil's point and area lights are read each frame and lit by the engine, and the ones the engine lit are left out of Veil's own drawing. Unit tested; the game starts with it and logs no fault; not yet seen lighting a lamp (S7).
- [ ] **E5. Engine Flywheel backend and meshing of contraptions and sub-levels** (phase 10).
- [x] **E6. Temporal anti-aliasing and jitter** (R-11.2). Done 2026-11-30: jitter on the world's projection, run by the owner with the full mod set under DLSS with nothing reported amiss, and the temporal upscaler at render scale 100 is temporal anti-aliasing. Stages U1 and U4 of `docs/architecture/13-upscaling-and-frame-generation.md` (RT16).
- [ ] **E7. Dailies section counts** (R-D.1). No mixin on `hasRenderedAllSections` or `countRenderedSections`.

## Research not settled in code

- [ ] **R-1.2** vanilla core shaders and post chains extracted.
- [ ] **R-9.1, R-9.2** Veil shader rewriting order and composite alpha.
- [ ] **R-10.1, R-10.2, R-10.3** Sable pose rate, Create structure draw suppression, balloon overlay.
- [ ] **R-V.2** cross-API cost with real passes at full size.
- [x] **R-V.3** DLSS from Java and its licence. Resolved 2026-11-30 (`docs/architecture/13-upscaling-and-frame-generation.md`, section 1), and DLSS is built and running.
- [ ] **R-V.5** the `Unsafe` scratch stack on other Java versions and launchers. The fallback to OpenGL exists (`gfx/vk/LargeStackThread.java:63`, `AetherisClient.java:394`); not tested off this machine.
- [ ] **R-V.6** natives from a built jar in a normal launcher (see B1).

## Done, though a phase report says open

- [x] Leaves and plants in traced shadows: cutout quads are alpha-tested from the atlas (`TracedSun.java:554, 573, 1168`).
- [x] Lamp lenses, glowing blended terrain and held items in bloom (`bloom/bright.frag:210-215`).
- [x] Nether portal: done, by the owner's word on 2026-11-30. `lib/rift.glsl`, `integration/RiftParticles.java`. Not to be changed without being asked.
- [x] End portal seen from below, and End gateways (`integration/terrain/McTerrainSource.java:157`, `lib/endvoid.glsl:36`).
- [x] Traced shadows denoised over time (`trace/denoise.frag`).
- [x] Hand not relit under water, in third person or with the interface hidden (`AetherisClient.java:553`).
- [x] Rough generation pass (`integration/far/gen/RoughPass.java`, used at `FarGeneration.java:479`).
- [x] Light-source shadow maps on the OpenGL path, nearest few, count a setting (`AetherisConfig.java:137`).
- [x] Phase 6 water: refraction, caustics, absorption, waves, underwater fog, in the blended pass (`terrain/forward.frag:191-213`, `lib/water.glsl`).
- [x] Phase 7 sky: vanilla sky and clouds replaced, fog distance and colour set, light shafts (`mixin/LevelRendererMixin.java:61`, `sky/*.frag`).

## Added last

- [x] **B6. Held bloom and lighting do not work when the render size is not native.** Cured 2026-11-30: the relight of the hand was being skipped whenever the world was drawn smaller, a guard left from before the hand was drawn at the render size with the world; it is gone (`integration/AetherisClient.handToBeDrawn`, `handDrawn`). Seen by me in a still at render scale 50 at night with a torch held: the flame and its bloom are there as at native. For the owner to look at. As reported: by the owner on 2026-11-30. Known cause: with the world drawn smaller than the window, the engine's own relight of the hand and the glow of a held light are left out (`integration/AetherisClient.handToBeDrawn` returns early when `RenderSize.scaled()`), because the hand is now drawn at the render size with the world and the relight's pictures of the frame were written for the window's size. To be made to work at the render size.
- [x] **B7. Simple shadows for entities beyond sixteen chunks.** The owner, 2026-11-30: "we should be sticking to simple shadows for entities over 16 chunks so we don't kill frames". Done the same day: an entity within sixteen chunks of the camera is given to the ray tracer and casts its true shape; beyond that it has the game's round shadow (`ENTITY_RAY_REACH` in `integration/AetherisClient.java`). Before this the tracer took entities within 48 blocks only, and one farther off had no shadow of either kind. Not measured: what giving the tracer every entity within sixteen chunks costs where there are many; the tracer takes 60,000 quads of them at most.
- [x] **O8. Resize the moon to match the sun.** Asked for by the owner on 2026-11-30: the moon is to be drawn the same size in the sky as the sun. Done 2026-11-30: `SKY_MOON_SIZE` in `lib/sky.glsl` is the size of the sun (0.045, was 0.197). Seen in the test game at 3840x2160: the moon at night, a partial and a total eclipse of the sun (the dark disc covers the sun exactly, corona round it), and the red moon through an eclipse of the moon.
- [ ] **B8. Frame generation and the hand with Veil.** Found by reading on 2026-11-30, not seen: `upscale/fg_pack.frag` finds the hand by "frame depth nearer than world depth", but with Veil the hand is drawn into Veil's first-person framebuffer, whose depth is not the main target's; frame generation is then probably given the camera's motion for the hand. Look at the hand while turning with frame generation on.
- [ ] **B9. An entity at the edge of the reach can go a frame with no shadow.** Found by the tracer's tests on 2026-11-30: `EntityCapture` measures the 16-chunk reach at where the entity is drawn this frame, `shadowsEntity` at where it was at the last tick, so one crossing the edge can have neither the traced shadow nor the round one for a frame.
- [ ] **RT20. At the instance limit the entities go first.** Found by the tracer's tests on 2026-11-30: at 65,536 instances the one instance all entities share is placed last and is the one left out, and which sections are left out follows the order of a hash map, not distance. A 32-chunk view has about 28,000, so it takes a much longer view to meet.
- [ ] **RT21. What the late rays cost.** Measured 2026-11-30: with RT2 the frame over a lake at 3840x2160 with DLSS quality takes about 0.8 ms longer with rays on than it did (4.06 to 4.87 ms a frame before, 4.85 to 5.73 after, another game sharing the card for both). The agent worked out 0.3 to 0.6 ms. To measure alone on the card, and to bring down in the optimisation pass: the late rays are a second hand-over between OpenGL and Vulkan and a second submission each frame, and their answers are not smoothed over time.
