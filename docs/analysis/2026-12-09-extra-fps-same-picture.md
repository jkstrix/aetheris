# Extra frames, the same picture (2026-12-09)

Plan only. No engine code was changed by this review.

Read again on 2026-12-09 against `2c420df6`, after a fast-forward from `740dbeca`. Five commits had landed since the first draft. None of them does an item below. `740dbeca` commits the OpenGL card, probe and all (errors 1 and 2). The four after it are the first Mac run: the float-scene blended pass and the Nether resolve stay inside 16 textures on the 4.1 device (`771bc8b7`), that device times its own passes and can check samplers (`a1119959`, `Gl41Timer`), the Mac build makes a world when there is none (`f5fe1ca9`), and a dev flag counts which targets a 4.1 frame visits (`2c420df6`). The ray, terrain, and post paths this plan times are the same code.

The rule for everything below: a frame may do less work, and the pixels that remain must be the pixels drawn today. Fewer rays, a shorter trace, a lower render scale, a coarser shadow map, a shorter view, a cheaper cloud step, or a feature switched off are out. So is anything whose still would fail the house test (mean difference within 2 of 255, each pixel allowed to match a neighbour).

The owner's budget is still 5 ms for the whole engine at 3840×2160. The look-neutral work left does not close that on the street of lights. It does close a measured gap at 1080p and 32 chunks, and it takes tenths of a millisecond, sometimes more, off the 4K frame without touching the picture. The one large 4K number that is already built and left off (resampled lamps) changes the grain, so it is not in this plan.

## Where the time is

These are the latest figures in the tree. They are a few days old, and this branch has the OpenGL 4.1 device on it, so the first step of the plan is to take them again.

| When | Scene | What |
|---|---|---|
| 2026-12-05, work list item 16 | Native 3840×2160, 12 chunks, RTX 5090, driver 621.40, opacity micromaps off against on | Lake 130.6 to 133.6 fps. Forest from above 116.2 to 119.6. Forest floor 136.1 to 141.6. The three street places within 0.6%. Newest 4K numbers in the tree. |
| 2026-12-04, `docs/handover-2026-12-04.md` | Native 3840×2160, 12 chunks, one run after a rebuild (the notes say that reads about 5% slow) | Street at night, west: 78.4 fps, GPU 12.77 ms. Street at night: 86.7 / 11.56. Street at noon: 90.0 / 11.13. Lake 122.1 / 8.20. Hills 134.7 / 7.44. High noon 135.5 / 7.39. |
| 2026-12-03, work list item 1, before the float scene | Same resolution, street at night, west, everything on | 91.4 fps, GPU 10.94 ms. Traced shadows are 5.07 ms of that. |
| 2026-12-03, `docs/reviews/2026-12-03-cpu-at-32-chunks.md`, after the three CPU changes | Water Test, 1920×1080, DLSS off | 12 chunks: 240 fps, CPU 3.96 ms. 32 chunks, still: 177 fps, CPU 5.60 ms, both clocks 5.2–5.6 ms. Turning: 181 fps, CPU 5.42 ms. |

At 4K the street is the GPU, and about half of that GPU time is the rays. At 1080p and 32 chunks the two clocks match around 5.6 ms, and what grew with view distance is mostly the game walking sections the engine will not draw.

Already in, and not proposed again: blended and solid draws grouped by mesh buffer (`drawIndexedIndirectRuns`), vanilla layer walks limited to sections that still have geometry (`GameSectionWalk`), blended sections gathered by 8×8×8 regions, no-discard solid G-buffer shader, three near-first rings, facing groups, colour-only clouds, named OpenGL dispatch barriers, `depth_greater` on shadows.

## How to take it

One item, one commit, the unit tests, then one sitting of stills and the benches. A still that moves by more than the usual noise stops that item. Figures must be no worse on the five bench scenes.

Re-measure before building, on this branch:

- the 4K check (street east, street west, noon, lake, hills), DLSS as the defaults have it, and once with DLSS off at 100% scale
- the 32-chunk water test at 1080p, still and turning, from `docs/reviews/2026-12-03-cpu-at-32-chunks.md`
- one OpenGL 4.1 run of the same 32-chunk test, because that device draws each section by itself. It can time its own passes now (`Gl41Timer`). Leave `-Daetheris.gl41Samplers` and `-Daetheris.gl41Passes` off: each one issues a `glGet` on the draws it watches

Timestamp the stages that a change claims to shrink. A gain that is only a story about the driver does not land.

## 1. Turn on the sky pass that is already written

`SkyCover` marks 16×16 tiles from the depth pyramid, skips them in the sky shader, and fills any pixel the terrain did not cover. It is off unless `-Daetheris.skyWhereSeen=true` (`terrain/SkyCover.java`). The night sky is the expensive full-screen work: stars and noise, shaded and then replaced by terrain.

The class already says the picture matches, with one exception: a mod that draws something far away and writes no depth, inside a tile the terrain never covers, gets sky drawn over it. Take stills at dusk and at night, in the street and over the hills, and one world with Flight Goggles or Sable in view. If those stills hold, make the path the default. This is the largest look-neutral win that is already code.

## 2. Stop shading fragments the depth test will throw away

These change which fragments run. A fragment that survives is the same shader as today.

1. **Cloud shadows in air the sun does not reach.** `reaches` in `shaders/sky/volumetric.frag` multiplies the shadow-map sample by `cloudShadow`. When the map says unlit, that product is zero and the noises still run. Return before `cloudShadow` when the sample is 0. A partial sample still calls it. The surface lighting pass already skips this way.
2. **Water and glass early depth.** `shaders/terrain/forward.frag` discards only when `FLAG_CUTOUT` is set. Translucent quads are not given that flag (`McTerrainSource` sends cutout flags on the cutout layers). A shader that contains `discard` is tested after it runs, so a shoreline hidden by the bank still refracts and lights. Confirm no translucent or moving-structure quad sets the flag, then build the blended program without `discard`. Tripwire and stained glass already blend; they do not alpha-test.
3. **Solid shadow quads.** Shadow draws pass the discarding shadow program for both quad kinds (`TerrainRenderer` shadow calls). Kind 0 never has `FLAG_CUTOUT`. Give it a program with the same `gl_FragDepth` bias and no atlas sample. Keep the cutout shader for kind 1. Do not replace the bias with `glPolygonOffset` (`FarShadowMap` records that the two are not the same), and do not put `early_fragment_tests` on a shader that writes `gl_FragDepth`.
4. **Cutout G-buffer, only if a timestamp says the discard shader shades before the depth test.** A depth-only cutout pass with the same alpha test and the same relief UV, then the no-discard shader with `GL_EQUAL` and depth write off. Hidden leaves fail before the five G-buffer writes. Visible cutouts pay the alpha test twice, so this can lose on a forest of leaves at the camera. Measure before keeping it.
5. **Bloom composite of a zero.** `shaders/bloom/composite.frag` writes zero wherever the glow is under the cutoff, and the blend of zero is the destination. `discard` those fragments. Leave the quarter-resolution glow pass writing every pixel.
6. **Empty cloud cells, jumped exactly.** Near clouds walk cell by cell, up to 64 steps (`shaders/sky/clouds.frag`). An empty cell adds no cover and advances one step. The pattern is already a static 256×256 texture. A max-drift mip, built once with the pattern, can advance a span that is entirely under the weather threshold (`1 - uClouds.w`) and enter the next cloudy cell through the face the one-cell walk would have crossed. A wrong entry face changes the brightness of that next face. The threshold moves with the weather, so the mip has to be read against the threshold of this frame. Ground pixels already discard before the loop. This is the horizon in broken cloud, and it is small in full overcast.
7. **Shadow maps nearest the light first.** `depth_greater` already drops a hidden shadow fragment, and that only helps when a closer caster is already in the map. The view's three rings do that. A shadow pass uses one ring (`CulledLists.ringsOf` for pass 2 and above), so the order inside it is whatever the cull appended. Bucket those commands along the light, nearest first, and reuse the ring loop. Drop face groups that face away from the light, with the same margin `seen()` already keeps for an edge-on face. The depth test still stores the closest fragment. The shadow projection is turned 37° (`SunShadowMaps`), so a test that uses only the sun's sign bits can drop a face the rasteriser still draws. The 4.1 path lists sections in slot order and does not ring-sort, so this is the 4.6 cull.
8. **Do not sample a normal or specular map that is the atlas fill.** Unmapped sprites are a constant: flat normal, roughness 1, reflectance 10/255, no glow, no height (`PbrAtlases`). Every lit fragment still fetches both maps. A bit in the quad record's reserved bytes, set when the sprite was placed, skips the fetch. If the atlas placed nothing, one uniform is enough and the meshes stay as they are. A stale mesh after an atlas rebuild would show the fill on a block that gained a map. Glass in `forward.frag` does the same fetch. On 4.1 the record is already a buffer texture, so the bit does not add a sampler, which matters against the 16-texture limit.

The held light still runs the whole bloom chain again (`TerrainRenderer.relightHand`, `post.drawBloom` when `heldReach() > 0`). That is work-list SH7, left open, and it is a second chain only while a light is in the hand. Depth-testing the hand relight, so the full-screen pass rejects everything that is not the hand, is the same sitting.

## 3. The render thread at 32 chunks

This is the measured gap. After the December 3 changes the still frame is 5.6 ms, and the parts that grew with view distance are the game's own walks.

| Change | What | Expected, at 32 chunks | Risk |
|---|---|---|---|
| Dirty sections only | `compileSections` still visits every visible section. Nothing in `src` wraps it. `GameSectionWalk` wraps only `renderSectionLayer`. Keep a list of sections whose dirty flag was set, including `setOrigin` / `reset` which write the field directly, and yield those in visible order. Leave the method in place so Sable's tail still runs. | A reverted trial of this was about 0.15 ms standing still. The flight recorder had 0.37 ms inside `compileSections`, and the setup bucket is 0.50 ms still, 1.08 ms turning. Nothing at 12 chunks. | Medium. A dirty section that is never hooked stays unbuilt. Check Sable plots and a Create contraption. |
| Block entities that exist | The block-entity loop still asks every visible section for its list. Record a section when its compiled list is non-empty, and walk those. | Most of the 0.3–0.5 ms in the water-test world. Less in a town, where the draws remain. | Medium. A mod that uses this loop to visit empty sections sees fewer iterations. Sable's sub-level block entities are not this list. |
| Geometry list kept across frames | `GameSectionWalk` rebuilds `withGeometry` from the whole visible list every frame, because `madeFor != frame`. Update it when a compile finishes. | About 0.1–0.2 ms. | Low. Seed it on the frame the engine turns on. |
| Resort only sections that have vanilla water | While the camera moves more than a block, the translucent layer still walks every visible section to resort up to 15 of them, after the engine has drawn the water. | About one walk, and only while moving. | Low. |

**Uniform and count buffers, only if a trace shows the wait.** Dynamic buffers are immutable storage with `GL_DYNAMIC_STORAGE_BIT`, and `writeBuffer` is `glNamedBufferSubData` (`Gl46Device`). The frame uniform block is sent several times a frame, and the count buffer is zeroed after the previous frame's indirect draws. A write into a buffer the GPU is still reading stalls the render thread. That is the usual driver behaviour, and it has not been timed on its own here. The two clocks sitting together at 5.6 ms can also mean the GPU is simply that busy. Ring the uniform block, the counts, and the far-terrain command buffer (the same `writeBuffer` every frame in `FarTerrainRenderer.choose`) only after a timestamp or a GPU view shows the stall. A ring that is too short overwrites a matrix the GPU is still reading and changes one frame. On top of a ring, a shadow or a lamp face should write its six planes and its pass id, not the whole block: `writeUniforms` refills it, and `LampRecords.put` allocates a `float[12]` and walks all 64 slots, including the empty ones. A missed member is a wrong frame, so this waits until the stall is real. Two smaller leftovers sit behind the measured walks. `TerrainStreamer.resortTranslucent` still visits every blended section when the camera changes block; the regions can reject a region whose nearest corner is farther than the camera moved, about 0.1 ms while walking and nothing while still. `drawCulled` binds once per distance ring and per quad kind, six times a pass, and draw 1 plus draw 2 is already 0.22 ms, which is the ceiling for listing the rings of one kind in one call. Keep ring order. Kind 0 stays the shader without `discard`.

On the OpenGL 4.1 device this section is a different size. `Gl41Device.drawIndexedIndirect` reads the command buffer on the CPU and issues `glDrawElementsBaseVertex` per command (`Gl41Device`, the loop at the indirect draw). `drawIndexedIndirectRuns` is the default, which calls that once per mesh buffer. At 32 chunks that is on the order of the section count, twice (plain and cutout), and again for each shadow picture. The 4.6 path already collapsed the same draws to a handful of multi-draws (0.22 ms for both solid passes).

Give `Gl41Device` its own `drawIndexedIndirectRuns`: bind once per call, then `glMultiDrawElementsBaseVertex` (core since 3.2) per mesh buffer. Multi-draw has no per-command base instance, and the vertex shader takes the section slot from `gl_BaseInstance`. Write that slot once at upload, into a buffer the `GL41` branch indexes by vertex, and leave the 4.6 shader on `gl_BaseInstance`. Same quads, same origins. A wrong slot shifts a whole section, so this wants the facing-cull tests run against the 4.1 rewriter. Until it lands, listing every slot for every shadow face on the CPU (`drawListed`) is the next 4.1 cost; the 8×8×8 regions already used for water can reject a region before the slot test, with the same widened box.

A 4.1 stage may read 16 textures, and `TextureLimit41Test` fails a program that declares more. The float-scene blended pass already spends that budget: on 4.1 it sets `LOOK_UNGRADE_EXACT` and does not take the look-up table (`TerrainRenderer.forwardSceneLightDefines`). The Nether resolve leaves out the heat volume and the shimmer that reads it, because the volume is a compute shader 4.1 cannot run and the texture would be the seventeenth (`NetherAtmosphere.resolveParts`). That is a real difference in the Nether until stage 4 of the two-modes plan gives heat a 4.1 form. A 4.1 change in this plan, including the relight, has to come in under the same test. A new sampler is the thing that will fail it. Multi-draw does not add one.

## 4. Rays that hit the same triangles

At 4K this is the budget that matters, and almost everything large in it changes the picture. What is left that keeps the intersections:

1. **Skip the top-level refit when the instance bytes and the layout are unchanged.** `PlacedRun` already leaves unchanged slots alone. `buildWorld` still refits every frame, and every 60th frame builds in full. The top level was 0.12 ms in the still street, 0.194 ms at 32 chunks. Looking around does not move the camera position, so the refit still runs. Skipping it leaves the structure that was built from those bytes.
2. **Refit far terrain's top level** the same way. It is always built in full (`RayScene`, the far-world build). A refit meets what a full build meets while the set of patches is the same. Full build when a patch is added or dropped. `ALLOW_UPDATE` can make traversal a little slower; judge it on the far-ray line (about 0.11 ms with far terrain in the rays), not on the near rays.
3. **Split the entity, block-entity, and Flywheel structures into tight instances.** Each is one bottom-level structure and one instance, boxed around everything captured within 256 blocks (`RayScene.placeAll`). Sun rays and lamp rays ask the mask that includes all three, so a ray that starts anywhere in that ball enters all three roots. One instance per entity, per block entity, or per 16-block cell, with the same vertices. Refit only the instance that moved. A box that is smaller than the corners already used drops a shadow. Turning Flywheel shadows off was measured at 0.24 ms in the street; that removes hits, so it is a ceiling for the miss cost, not the gain. This is the only ray change here that might be a full millisecond, and it is unmeasured. Take it after 1 and 2, with the street report before and after.

   Far entities pay this every frame before any split. Past 32 blocks they are drawn once a tick or once in four, and between draws `copyLastMoved` rewrites every corner for yaw and translation (`ShapeWriter`). That makes the buffer look new, so the one entity structure is refitted even when the mesh has not changed. Moving structures already keep the mesh and update an instance matrix. Do that for a far entity between draws: the same upright yaw and the same translation, and rebuild its structure only on a real draw. A squash, a rider, or a non-yaw turn is already dropped on that path; the matrix must not add one. The lamp grid has to visit every entity instance, or a creature stops blocking a nearby lamp.
4. **A second block-entity structure (work list INT-4).** The CPU already redraws only the block entities that changed. They are still one structure, refitted whenever any of them changes, so a banner rebuilds the street's chests and signs. Keep the still quads in one structure and the ones drawn this capture in another. Same triangles. Pays when something animates, not in an empty field.
5. **Hash a shape set only when it was given new corners.** `LampKeeping.record` enqueues every entity, block entity, Flywheel quad, and moving structure whenever lamps are on. The hash only decides whether a lamp picture is stale. An unchanged set hashes the same. On a frame that already has traced lamp answers, skip redrawing the placed lamps' cube maps: the lighting pass and the air read `tracedLight`, not those cubes. Keep the carried light's six faces. One stale placed light is six draws, and only on the frames a picture is stale. If the tracer fails, the fallback is the cube last drawn, which differs on that frame alone.
6. **Submit CPU-fed structure builds before the OpenGL hand-off.** `TracedSun.trace` records compaction, builds, the top level, and the rays in one command buffer, then waits on the OpenGL semaphore at `ALL_COMMANDS`. Shape vertices and the instance buffer are written by the CPU before `trace()`. A top-level refit reads those, not the G-buffer. Submit that first, with no OpenGL wait. Any build that reads the geometry arena, and the ray dispatch, stay behind the semaphore. A build left on the wrong side of the wait is a wrong shadow for a frame.

Draw the lake's water once. `FrameRays.trace` draws blended depth for mirror starts, and `traceLate` draws the blended geometry again so glass behind water fails the depth test. Draw water into the water-depth target only, and test glass and ice against that depth. The nearest see-through surface stays the one late rays and mirrors already use.

Leave RT-A3 off. The flag exists and the keep test is exact, and the work list already set it aside: the street's turning beacon changes the scene every frame, so the skip almost never fires there.

## 5. Copies, and worlds with machines

While motion blur is on, the upscaler copies history aside because blur will draw, and blur copies that picture again (`Upscaler`, `MotionBlur`). The gather writes nothing where the streak is under half a pixel, and a shutter whose reference is this same view produces a zero streak. Gather straight into the finished target, and skip velocity, tiles, copy, and gather when the reference view is this view. A held reference is a different camera and still blurs. Draw only tiles whose neighbour streak can reach half a pixel, plus one tile of margin for the jitter.

Vulkan present still blits the window into a shared image and that image into the swapchain. The back-buffer blit is already skipped. One less window-sized copy is work-list VK6's remaining half, and frame generation's world depth and hand depth are still two render-size pictures packed into one. Both are the same texels. The resize path has a lifetime bug (below); fix that in the same change.

Far quads that survive the face test and cover no pixel are still sent. Phase 15 counted them at 14–29% of the quads after the face test. The mesher stores quads in plane order, so a plane whose projected thickness, including the fifth of a pixel and `FarFaces.SPARE`, is under one pixel can be dropped on the CPU. Water tops sit a ninth of a block low; under-estimating that pokes a hole in a ridge, so the test errs toward keeping the plane.

Clouds are a full-screen triangle. Pixels that miss the slab, or hit terrain before it, discard after the inverse projection and a depth fetch, and the 64-step walk is already skipped for them. Rasterize a conservative screen region of the slab out to `CLOUD_END`. When the camera is inside the layer, that region is the whole frame. A bound that misses a corner leaves a hole in the deck, so expand it by a pixel. This is small beside the empty-cell jump, and it matters most when looking down. A tile mask from this frame's depth, the way sky cover marks tiles, is the same skip in screen space. It has to be this frame's depth: clouds are drawn after water and entities, and last frame's pyramid can hide a cloud edge.

A depth pre-pass for far patches that may `discard` stays off until a timestamp says the depth test runs after that shader. `FAR_WHOLE` already asks for early depth, and `mayDiscard` withholds it from almost every patch. Phase 15 counted about 22 fragments per far pixel over a lake, and left the second pass until a card showed the test running late. `aetheris.farNeverWhole` is the comparison switch. The extra geometry can lose.

In a Create yard or on an airship, the water-test numbers hide the cost:

- `MovingStructures.submit` still calls `drawIndexedIndirect` once per mesh-buffer run, rebinding everything each time. Terrain's draws were grouped. Structures were not. Idle cost is about nothing (`docs/phases/15-idle-cost-of-moving-structures.md`). A ship with many parts pays the old per-call cost. Farthest-first for blended parts stays.
- One turning Flywheel instance writes down every in-reach instance of that model (`GbufferDrawManager`). Write down the instances whose bytes changed or whose moving flag is set, and splice the others back in index order. Flywheel reindexes on removal; a bad splice is the wrong part's shadow for a frame. That path is world-space instancers only. Contraption and Sable embeddings are not listed (`CullingInstancer` requires `GlobalEnvironment`), so they are drawn and captured whole, including when the contraption is off to the side. Where the embedding matrix is the pose Create or Sable just submitted, run the same conservative sphere test as a world instance: side planes, a margin, no near or far plane. An embedding that cannot be tied to that pose stays drawn whole. In-reach instances are still written down for shadows. The section mesh does not contain shafts, cogs, or actors, so this does not drop the Flywheel capture of a contraption.
- `drawForeign` builds a new saved state after Flywheel returns, and that state issues `glGet*` (`Gl46Device.drawForeign`). Those gets wait on the driver's queue. Put back the framebuffer, textures, and storage buffers from the values already saved. Measure the state line; if it does not fall, the wait is elsewhere.
- Sable sub-level block entities redraw on every capture. World block entities already have `reuseStill`. Use it when the placement array is unchanged. Skip a plot whose box is wholly outside the existing 256-block reach.
- A Veil light that only flickers still clears the gathered lamps and walks them again (`ChosenLights`). When the places match and only the colours changed, write the colours and return.

GeckoLib has no path of its own. Those entities go through the ordinary capture, which runs before the game draws them, so reusing this frame's on-screen draw is not available.

## 6. What was weighed and left out

Picture changes, already measured or already refused:

- Resampled lamps (LMP8): street at night, west, 79.3 to 93.5 fps on 2026-12-03, and the grain is for the owner to judge.
- Fewer rays, a shorter trace, half lamp rays, bounce at one in N, a stepped sun-map grid, a shorter entity reach, entities left out of the sun mask because they are off screen. Off-screen casters still throw shadows into view. A pane can mirror anything inside 256 blocks, and that is known only on the GPU.
- `early_fragment_tests` on a cutout, or on a shader that biases `gl_FragDepth`. Holes would write depth, or a farther caster would win.
- A cloud-shadow texture in place of the analytic slope. A filtered lookup is a different function.
- Coarser far patches in the ray scene (FAR16), and evicting terrain when the memory budget is over. Both change what is drawn.

Already tried, and slower or too small to reopen without a new number: patch occlusion (removed after it cost more than it saved), one far draw per buffer (0.36 ms against 0.32 ms for the banded draws), blended occlusion after the grouped draws (under 0.1 ms), one structure per region of sections (RT-A9, 0.1–0.2 ms at 32 chunks and nothing at 12, and the top level now refits), compacting hidden Flywheel instances (one vertex read). Batches 1–10 and 15 already passed their stills. Batches 11–14 are picture work.

Still open on the work list, and too small or too rare for a step of their own. Checked against the tree on this branch:

- **SH9.** A far lamp that survives the distance tests is still decoded per pixel. A fraction of 0.03–0.1 ms, street at night.
- **E6, the relief step count.** Parts that skip an empty atlas and a texel already at the top are in. The march is still a fixed `RELIEF_STEPS`. Steep angles need a look before calling a shorter march the same picture. What is the same picture already: when the height at the unmoved UV is 0, the UV does not move, so the alpha test can run before the march. A non-zero height map keeps today's order, because the displaced UV is what the test uses.
- **Cull barriers.** `Gl46Device.barrierBits` no longer uses every barrier bit, but any buffer in the list still sets vertex, index, uniform, and texture-fetch bits. Section culling writes indirect commands and counts. The next reader is the indirect draw. Name the bits that dispatch wrote. Dropping one a later read needs shows up as a stale command, so check it per dispatch. The win is small next to fragment shading.
- **E16.** Deep water still takes the bent refraction sample. The review's gate, about 1% deep, is under a step of the screen. A slice of 0.03–0.08 ms on the lake.
- **RT-A11, `bounceTile`.** Built, left off until a still shows the gather identical. Do not turn it on as a speed switch.
- **Opacity micromap level 7.** Level 6 is on where the card builds it. Level 7 was left as a memory question, after a device loss that has since been fixed on one card and one driver. Unmeasured.
- **VK5, parts 2 and 3.** Folding the late rays into the frame-ray hand-over, and a second top level, were left because each still waits on OpenGL. The late rays exist only after entities have drawn, and the relight reads them at once. Moving CPU-fed builds ahead of the G-buffer is section 4, not these two.
- **Item 18.** The Vulkan device's generic compute dispatch still ends in an all-commands barrier. That path is the start-up check.
- **FAR5, the rest of it.** Closing the store on another thread is done. Opening it still reads every region file's sequence numbers before it returns. A dimension change, not a steady frame.
- **VK8.** A window-size change still allocates frame-generation pictures and the DLSS output again, about 21 MB a change. Render-scale changes already keep their subrects. No steady milliseconds.
- **Lamp-keeping's host barrier.** `LampKeeping.record` makes the hash visible to the host before the rays. The CPU reads that buffer only after the slot's fence, three frames later, and `afterRays` already has a host barrier. Keep the compute barrier before the rays and move the host destination to the end of the command buffer.
- **The instance buffer's heap.** The section table moved to device-local memory and frame rays went from 2.92 ms to 2.98 ms. The instance buffer and the shape corners are still ordinary host-visible memory. Same bytes. Do not expect a frame-ray change.

`glFlush` on the hand-off stays. The Vulkan wait does not see an OpenGL batch that was not flushed. `glFinish` is not on the steady frame path.

## Obvious errors

These were read against the current tree, including the uncommitted card changes. The feedback-loop reports that do not survive that reading are at the end.

### 1. Aetheris - OpenGL still starts a Vulkan probe

Committed in `740dbeca`. `ConfigStore.card` calls `VulkanProbe.last()` (`integration/settings/ConfigStore.java`). `last()` runs a new probe when none has been stored (`gfx/vk/VulkanProbe.java`). `McHost.describeTracingDevice` returns before any probe in OpenGL mode (`integration/McHost.java`), which is the path that used to be the only caller. The commit message says OpenGL mode does not run the probe. The call does.

The comment on `ConfigStore.card` says this branch is for a mode that does not ask Vulkan. The first card lookup is the title-screen suggestion or the settings screen. If the probe succeeds, `Card.fromOpenGl` never runs, and the card keeps Vulkan's ray-tracing, DLSS, and frame-generation flags. Suggestions drop a ray-traced preset and DLSS only when those flags are false, so an OpenGL-mode suggestion can still offer them.

`771bc8b7` then dropped the OpenGL 4.1 guard from `SettingsModel.vulkan`. That method is now "the backend setting is Vulkan, and the card traces rays." Its comment says a 4.1 device never looks at the card through Vulkan, so the card traces nothing. `ConfigStore.card` looks anyway. `AetherisConfig.vulkan` still refuses the 4.1 device, so the engine does not start a tracer there. The settings screen can still treat the mode as Vulkan, and show those rows, whenever the probe succeeds and the stored backend is Vulkan.

Use a stored probe for Aetheris - Vulkan. In OpenGL mode, on the 4.1 device, or when nothing has been stored, build the card with `fromOpenGl` and do not call `run()`.

### 2. A Mesa renderer string misses the suggestion table

`Card.fromOpenGl` cuts the name at the first `/`, which is NVIDIA's `/PCIe/SSE2` suffix. Mesa does not use that form. A typical string is `AMD Radeon RX 6700 XT (radeonsi, navi22, LLVM …)` or `Mesa Intel(R) UHD Graphics 630 (CFL GT2)`.

`CardSuggestions.model` turns the parenthetical into more words. The 6700 XT row is an exact match (`card_suggestions.json`, `"radeon rx 6700 xt"`, no prefix), so the extra words miss it and the card falls through to the generic rule. The UHD row is a prefix match on `"uhd graphics"`, and a leading `Mesa` means the model does not start with that, so an integrated chip is suggested as a discrete one with the engine on.

This is the path that runs when the probe fails, which is when the OpenGL card exists. Drop a leading `Mesa`, and drop a trailing driver suffix, before the table is asked.

The rest of `740dbeca` matches its tests: NVIDIA's suffix comes off, empty names become `Card.NONE`, memory is the same kilobyte query the devices already scale, ray tracing and DLSS are forced off, and the integrated-GPU patterns agree with `CardTest`.

### 3. OpenGL 4.1 relights entities from the texture it is writing

The default relight samples the frame colour and writes that same colour (`PostChain.relightForeign`). It calls `readOwnPixels()` first. On the 4.6 device that is `glTextureBarrier()`. On the 4.1 device the method is empty (`Gl41Device.readOwnPixels`), and the comment says the read is left to the driver.

That is a feedback loop on the colour attachment. The copy-aside path exists (`-Daetheris.relightCopy=true`) and is off by default, and the float-scene path requires it to stay off. Entities and block entities on the 4.1 device can flicker, keep the unlit colour, or pick up a neighbour.

Call `GL_ARB_texture_barrier` when the context has it. The copy-aside path is the fallback, and it has to stay inside the 16-texture count `TextureLimit41Test` now enforces. The float-scene path is already on the limit, and it requires the copy flag to stay off, so a 4.1 device that takes the copy cannot also take the float scene until one of them gives a texture back. Reading the depth attachment with depth writes disabled is a different case; the engineering review already accepts that for the relight (`docs/reviews/2026-12-01-engineering-review.md`, TR8).

### 4. Frame generation can destroy a view a queued evaluation still names

`GeneratedFrames.renderSize` closes the shared depth and motion textures as soon as the render size changes (`present/GeneratedFrames.java`). `VulkanPresenter.generationInputs` calls that before it waits for Vulkan to finish with the shared pictures.

Closing the exported texture destroys the `VkImageView` first (`VulkanDevice` texture close). The idle wait is inside the image release, after the view is gone. `Shared.close` does `glFinish`, which waits for OpenGL and not for the NGX evaluation submitted on the Vulkan queue.

A window resize, or the frame-rate target stepping the scale while frame generation is on, can destroy a view a pending command buffer still uses. `frameMade` and `GeneratedFrames.close` wait first. `renderSize` should wait on the evaluation fences, then close.

### 5. Traced-shadow mesh memory can be freed while the copy is still queued

`GeometryArena.setSource` copies every arena block on the GPU and closes the old buffer in the same call. Its comment says the maker of the old buffers must keep their memory until the GPU has done the copies.

Those buffers are Vulkan allocations imported into OpenGL, created with `waitOnClose` false (`VulkanDevice.createSharedBuffer`). `Gl46Buffer.close` deletes the GL name and runs the release callback immediately, on the CPU, not when the copy finishes. `RayScene.arenaBufferClosed` then calls `vkDestroyBuffer` / `vkFreeMemory` at once when `noFrameInFlight` is true. That check reads the tracer's Vulkan fences only (`TracedSun.noFrameInFlight`). A signaled fence means the last trace is done. It says nothing about the `glCopyNamedBufferSubData` just queued.

This runs when traced shadows are turned off, when the tracer is swapped, and from `TerrainRenderer.close`, and it runs before `TracedSun.close` reaches its `glFinish`. Keep the memory until an OpenGL fence after the copy has signaled, or wait for the copy before `vkFreeMemory`.

### 6. In-game DLSS depth is a colour image, and the NGX resource is given a depth aspect

The depth image DLSS and ray reconstruction sample is `TextureFormat.R32F` (`DlssUpscaling.ensureSizes`), so Vulkan creates it as `R32_SFLOAT` with a colour-aspect view. `Dlss.Feature.evaluate` still passes `VK_IMAGE_ASPECT_DEPTH_BIT` (`dlss/Dlss.java`), and ray reconstruction does the same. The native bridge stores that aspect on the NGX resource (`native/aetheris_dlss.cpp`). The layout barrier in the same evaluation uses the image's real aspect, which is colour.

The startup check builds depth as `DEPTH32F`, which does match the hardcoded aspect, so the check cannot see this. Frame generation's bridge passes a colour aspect for the same `R32F` depth. DLSS has been measured in game, so NGX may be following the view and ignoring the aspect. The parameters still disagree, and a stricter NGX or a validation run of the in-game feature is the place it will show. Pass the aspect the image was created with.

### Checked, and not filed

Sampling the frame depth while drawing colour into the game framebuffer, with depth writes off, is the air overlay (`AIR_BY_DEPTH`) and the relight. TR8 moved the clouds to a colour-only target to delete a full-frame copy. The review says the relight already reads `sharedDepth` while drawing into the frame, and `drawFullscreen` disables the depth test and the depth mask. That read is the accepted pattern.

The depth pyramid and the late-ray compute sample `sharedDepth` while the draw framebuffer may still have it attached. Compute does not write that attachment. The pyramid has been in the measured frames since the occlusion passes landed, and a stale sample that hid a section would keep it hidden. Nothing in the stills or the 32-chunk notes describes that hole. Worth a `glTextureBarrier`, or an unbound framebuffer, if a driver other than the RTX 5090 shows missing chunks. It is not an observed bug on the machine the numbers come from.

`Gl41Device.drawIndexedIndirectCount` draws nothing. The 4.1 path does not use it; it lists on the CPU. The indirect command layout, the 20-byte stride, and the section-region boxes were checked and match across the two devices.

## Order

| | Item | Why this soon | Picture check |
|---|---|---|---|
| 1 | Re-measure this branch, including one 4.1 run | Every gain below is judged against it | The benches themselves |
| 2 | Sky cover on | Already written; largest full-screen skip | Dusk, night, a mod that draws without depth |
| 3 | `cloudShadow` only when the map is lit; blended shader without `discard`; solid shadow program; shadow maps nearest the light first; skip atlas-fill normal and specular fetches | The shadow facing test has to keep every face the rasteriser would draw. The atlas bit has to be rebuilt with the atlases | Lake, forest, a shadow edge, street at noon |
| 3b | Empty cloud cells jumped by a max-drift mip | Horizon in broken cloud. The entry face has to match a one-cell walk, including this frame's weather | Cloud deck at the horizon, weather changing, looking down |
| 4 | `compileSections` and the block-entity walk | The measured 32-chunk CPU | 32 chunks, Sable, a contraption |
| 5 | 4.1 multi-draw, and a 4.1 relight that does not add a seventeenth texture | The 4.1 frame is a draw per section, and the relight is undefined. `TextureLimit41Test` is the gate | 4.1 stills against 4.6, including the Nether, where heat is already absent |
| 6 | Top-level refit skipped when nothing moved; far top level refitted | Tenths, exact | Street report, still and turning |
| 7 | Tight ray instances, then the second block-entity structure | The only ray work that might be a millisecond | Street, lake, a forest, validation layer |
| 8 | Frame-generation resize wait, arena-copy fence, DLSS aspect | Bugs, not frame time. The aspect wants a validation run of in-game DLSS | Resize with frame generation on; toggle traced shadows; validation layer |
| 9 | OpenGL card: do not probe; strip Mesa names | Committed in `740dbeca`, and `SettingsModel.vulkan` now trusts the probe on a 4.1 device | Suggestion screen in OpenGL mode and on the 4.1 device, and a Mesa renderer string in the unit test |
| 10 | Motion-blur copies, the extra present copy, far grazing planes, Flywheel and Sable walks | Real in those scenes, small in the water test | Blur on and off; a Create base; an airship |

Items 8 and 9 can land any time. They do not depend on the benches.
