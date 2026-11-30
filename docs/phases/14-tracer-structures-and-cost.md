# The tracer's structures and what it costs: compaction, the instance limit, drawn maps, late rays

Date: 2026-11-30. Open items RT19, RT20, RT1 and RT21 (`docs/open-items.md`), on branch `rt-structures`. Built and
unit-tested. **Nothing here has run on a GPU or been seen in the game**: see "Not verified, plainly" and "To verify on
the card" at the end.

With traced shadows off no new code path is taken: the tracer is not made, the renderer draws the sun's shadow maps
where and when it always did (the order of the frame's work is unchanged), and no shader reads anything new.

## What was built

### RT20. At the instance limit the entities go first (commit 57046c1)

- The top-level structure is now put together in this order: the moving structures, then the sections, then the
  entities', block entities' and Flywheel parts' instances; but the room is shared out first. The shapes (one instance
  each when they have anything built) and every moving structure have their places; the sections get what is left
  (`TracedSun.roomForSections`).
- When there are more sections than that, the farthest from the camera's section are left out (`TracedSun.farthest`):
  measured section to section, ties broken by key, so the same sections and the same camera give the same answer
  whatever order the hash map gives them in. Worked out again only when a section is stored, built or let go of, the
  camera crosses into another section, or the room changes (`sectionsLeftOut`, kept in a set); otherwise the last answer
  is used. Two sorts of the keys (65,536 and more) when it is worked out; nothing at all below the limit, which is where
  every view up to well beyond 32 chunks is.
- Logged once each: sections left out; moving structures beyond the room (65,533 of them: not a case that happens).

### RT19. Bottom-level structures compacted (commits 31e2a90, 2381dbd, 4eed9f4)

How, checked against the Vulkan specification's own words for `vkCmdWriteAccelerationStructuresPropertiesKHR`,
`vkCmdCopyAccelerationStructureKHR`, `VkCopyAccelerationStructureInfoKHR`, `vkCmdResetQueryPool` and
`vkGetQueryPoolResults`, and every call against LWJGL 3.3.3's classes (the version on the class path):

1. A section's structure is built with `VK_BUILD_ACCELERATION_STRUCTURE_ALLOW_COMPACTION_BIT_KHR` (the build sizes are
   asked with the flag set, so they are right for it). In the same commands, after the barrier that already follows
   the builds (build stage, structure write, to build stage, structure read: the stage and access the specification
   gives for the query), `vkCmdResetQueryPool` and then `vkCmdWriteAccelerationStructuresPropertiesKHR` ask each new
   structure its compacted size, into that frame slot's share of a query pool (`VulkanDevice.createQueryPool`, new: 96
   queries a slot, three slots). The reset comes first because a query must be unavailable when written (VUID-02494);
   the specification says the reset is ordered before later uses of the same queries by itself.
2. When the slot comes round again, three frames on, the tracer has waited for that frame's fence, so the answers are
   there: `vkGetQueryPoolResults` without the wait flag, 64-bit (a query not answered would say `VK_NOT_READY` and its
   structures stay as built). For each structure still the one built for its section (`StructureBook.builtFor`, new)
   whose compacted size takes fewer of the slab's 256-byte pieces (`worthCompacting`), a structure of that size is made
   and `vkCmdCopyAccelerationStructureKHR` in compact mode copies the first into it, in this frame's commands, before
   this frame's top-level structure is built; a barrier (build stage, structure write, to build and compute, structure
   read) follows the copies. The section is the copy from this frame on; the first build is retired through
   `StructureBook.replaced` (new), destroyed three frames on, when no frame still in flight can be reading it: the same
   scheme as everything else the tracer retires.
3. Nothing waits for anything: until its copy is made a section is traced from its first build, and the copies follow
   the builds, no more than a frame's builds (96) in any one frame.
4. **Where they live.** The structures were in one slab of 128 MB blocks, which hold memory in whole blocks; compacted
   copies landing beside and after the first builds would have kept every block, and more, so that nothing was given
   back (worked through on paper for the owner's 237 MB: three blocks held instead of two). Now three slabs: sections'
   first builds and their compacted copies each in blocks of 16 MB, the copies packed closely, and the moving
   structures' (and any section's too large for 16 MB, which no real section is) in 128 MB blocks. Blocks that empty out
   are given back to the card (`Slab.trim`, new; a block's number is used again for the next one made): all but one
   spare of each small slab, every one of the large slab's.
5. The report line (`stats`, logged with `-Daetheris.devScreenshots`) now says, in place of "N MB of structures":
   `structures A MB as built, B MB now (C of D sections compacted, E compacted in all), F MB in use of G MB held`.

**What is not compacted, and why, kind by kind:**

| Kind | Compacted | Why |
|---|---|---|
| Sections | yes | Built once per mesh and kept until the section changes; the bulk of the memory (4,039 of them, 237 MB). |
| Moving structures (Create, Sable) | no | Few and small, from the tracer's own copies, and given a new mesh as their blocks change while they move: a few megabytes saved at most, for a copy and a structure more each time, and a structure that changes within three frames of its build would never reach its copy. (A switch in `build`, `compactable`, if the owner wants them in.) |
| Entities, block entities, Flywheel's parts | no | One structure each, made once at the size of the most quads there may be (60,000) and built again in place whenever they are given anew, up to every frame. A compacted copy would be stale by the next frame, and a structure cannot be built into one of its compacted size. |
| The top-level structure | no | Built every frame. |

**Memory, expected** (not measured; compaction "usually halves" a structure, which the card decides): the owner's
237 MB of section structures to about 120 MB, held in eight 16 MB blocks plus a spare or two: about 140 to 160 MB held
where 256 MB (two 128 MB blocks) was. While a burst of sections is being built (switching rays on), the first builds and
their copies are both alive for three to six frames: about 96 x 6 x 60 kB, some 35 MB more at the peak.

### RT1. Shadow maps drawn while tracing (commit 1ffb651)

What reads each drawn map, worked out from the shaders (every binding of units 6, 7, 8 and 13, and every caller of
`castShadow`, `sunArrives`, `lightShadow` and `farShadow`), in a frame where the rays answered:

| Drawn map | Who reads it while rays answer | Done |
|---|---|---|
| The sun's near and wide maps | The light in the air, the hand, entities, water and glass: no longer (since RT2 they are given the sun's traced maps). The lighting pass, for the game's terrain: no (it takes the traced answer). The lighting pass at a pixel beyond where far terrain begins (`terrain/resolve.frag` takes the traced answer only nearer than `uFar.x`, far terrain's cover, while far terrain is drawn): **yes**, where such a pixel can lie in the map's box. Debug layers: they stop the rays, so the frame has no answer. | Not drawn unless read (below). |
| The light sources' shadow pictures | The lighting pass reads the carried light's pictures everywhere: a carried light is not among the lights the rays are sent from. Water, glass and entities read every lamp's from them (the late rays carry the sun alone). | **Still drawn**, as before. They are drawn only when out of date (one light a frame), so a still scene costs nothing; the carried light's are drawn again when the player moves a fifth of a block, and are read. |
| Far terrain's shadow map | The lighting pass for far terrain's pixels: far terrain is not in the ray scene. It is only drawn while far terrain is drawn, and then such pixels are on the screen. | **Still drawn**, as before. Its cost is already bounded per frame (a few hundred thousand triangles a frame into the picture being made). |

So with a tracer, `drawOpaque` now asks the rays first and draws the sun's maps afterwards, before the lighting pass,
only those that will be read (`drawnMapRead`): every map that is out of date when the frame has no traced answer (no
tracer picture, a tracer that failed this frame, a debug layer, no G-buffer), exactly as before; and when it has one,
only where far terrain is drawn and the map's box reaches as far across the ground as where far terrain begins, less
two blocks for the lookup's nudge off the surface (`reachesBeyond`: the farthest of the box's eight corners, worked out
from the matrix the map is read with). A map left undrawn keeps its old picture and stays out of date; the first frame
that reads it again draws it, before anything reads it.

One fix on the way, which only matters for that: the point a map's picture is laid out from was written down as the
picture's when the map was found out of date, not when it was drawn. A map left undrawn that frame would then have been
taken as laid out from the new point, and could have been read as up to date when it was not. It is now written down
when the map is drawn. With rays off a stale map is always drawn the same frame, so this changes nothing there (but in a
frame with no sections at all, where no map was drawn: there it now correctly draws the map the next frame).

When the drawn maps are still drawn with rays on: with far terrain drawn, the wide map's box (96 blocks across the
light, 256 deep along it) reaches across the ground from about 136 blocks (the sun overhead) to about 270 (the sun on
the horizon); far terrain begins at its cover, `(view chunks + 3) x 16` blocks (240 at 12 chunks, 400 at 22; held to
far terrain's own limit of 62 chunks). So from 15 chunks out (288 blocks) neither map is drawn at any time of day; at 12
chunks the wide map is drawn while the sun is lower than about 60 degrees, the near one while it is lower than about 25.

### RT21. What the late rays cost (commit 2cf7772)

Where the time goes, worked out (not measured), at 3840 by 2160 with DLSS at quality (the render 2560 by 1440, the
tracer's images padded to 2560 by 1536, 3.9 million pixels), the card moving about 1.8 TB a second and tracing about
eight million sun rays in 0.3 ms (phase 07):

| Part | Cost each frame it runs | What was done |
|---|---|---|
| The see-through surfaces drawn, depth only (`trace/seethrough.frag`) | the blended terrain's geometry once more; small | unchanged (it is also how the blended pass knows its nearest surface) |
| `trace/late.comp` over the frame | reads four textures and writes 16 bytes a pixel, about 126 MB, ~0.07 ms | now also says, in a 256-byte buffer shared with Vulkan, whether it stored any start |
| The late ray pass over the image | reads 16 bytes a pixel, 63 MB, ~0.035 ms, whether or not there is a start; and the rays: over a lake on 40% of the screen, 1.6 million starts, two rays each and four on an edge, ~0.1 to 0.2 ms | dispatched indirectly from that buffer: the whole image if any start was stored, **nothing at all** in a frame without (no pass over the image, no rays); put back to nothing once read |
| A third shared RGBA32F image | 63 MB at DLSS quality, 142 MB at native 4K | **gone**: the late rays' starts and answers go in the frame rays' image, whose own answers have been read by then (the lighting pass, and the steadying of the sun, both in the solid pass) and are read by nothing after; the next frame stores its starts over all of it |
| The second hand-over (OpenGL signals, Vulkan waits, works, signals, OpenGL waits) and the second submission | measured before at about 0.07 ms of CPU a round trip; the GPU idles while the work changes hands | still there in every frame with late rays to send; its CPU time is now in the report line |
| Reading the answers (`lib/late_rays.glsl`, nine texels) in the relight and the blended pass | cached; small | unchanged |

The report line gains: `late rays in L of F frames, T ms a frame they were sent (recording, submitting and both
hand-overs)`.

What was looked at and not done, and why:

- **A smaller image.** A start is three floats and a kind; RGBA32F is the smallest storage format that holds it exactly.
  Packed into 64 bits the start would move by up to a thousandth of a block, which is a change to where rays start
  (the picture). The ray shader could rebuild the start from depth only if it knew which pixel it was at, which the
  project does not let it rely on (phase 07, phase 09).
- **Skipping the second submission itself in a frame with no starts.** Only the GPU knows there are none, after
  `late.comp` has run; the CPU could learn it only by waiting for the GPU (a stall) or a frame late (and the first frame
  an entity came into view would go without late rays, which shows). The indirect dispatch takes the GPU's half of the
  saving. The CPU side already sends nothing when nothing can have a start (entities not relit, no water or glass in
  view).
- **Folding the late rays into the first submission.** Their starts on entities need the entities drawn, which the game
  does after the frame's rays are sent; starts on water could go first, but a pixel holds one start, and an entity in
  front of water would then have none. With entities relit (the default) the second submission stays.
- **Smoothing the late answers over time.** It would change the picture; the item is about cost.
- **Overlapping OpenGL work with the hand-over.** Of what follows the late rays, only the copy of the depth for the
  clouds reads nothing they answer; a full-frame copy, some 0.03 ms, for an interface split in two. Left.

So over the lake the owner measured, RT21 by itself takes away memory, not much time: the rays there are the work the
feature does, and they are unchanged. The time saved over that lake is RT1's (two shadow maps of 4,096 texels square
not drawn whenever they would have been out of date), which the owner's 0.8 ms was measured against.

## Decisions, and what they cost

- **Compaction three frames late, not waited for.** Reading the size the same frame would stall the CPU for the GPU;
  the frame slot's fence is already waited for, so the answer is there for nothing. A section is traced from its first
  build meanwhile, as fast to trace.
- **Small blocks for sections' structures.** 16 MB holds about 270 of the owner's sections' structures; the count of
  memory allocations goes from two to about ten. A block's spare is kept so that placing a block does not allocate.
- **The farthest sections, not the smallest or the least seen.** Distance is what the owner asked and is what a player
  would expect to lose first; the answer is cached, so the sort is paid only when the set or the camera's section
  changes.
- **The drawn maps' test as a box, not per pixel.** The CPU cannot know which pixels far terrain will cover before it is
  drawn; the box is exact for "can a pixel beyond the cover be read in this map", and never leaves out a map that is
  read.
- **The late rays in the rays image.** A tracer may still give an image of its own (`SunTracer.lateImage`); the
  renderer does not care which.

## Tests

`./gradlew test`: 647 tests, 0 failures, 2 skipped (the far store's and far serving's measurements); 632 before. Added:

- `TracedSunTest` (+6): sections left out at the limit are the farthest, nearest first, ties by key, none when all fit,
  all when there is no room; the same answer for the same sections in five other orders, every kept one no farther than
  every one left out; the shapes and moving structures have their room first; a slab gives empty blocks back keeping
  as many spares as asked and uses their numbers again; a structure is compacted only when it takes fewer 256-byte
  pieces (not for no answer, nor a larger one); sections' structures in small blocks, moving and over-large ones in
  large ones.
- `StructureBookTest` (+1): a part replaced in place is destroyed three frames on and not before, and by clearing; a
  key's built structure is known, and not once released or stored again.
- `TracedFrameTest` (+7): with rays answering the sun's drawn maps are not drawn (two frames), the lighting pass still
  bound to their textures and the other readers to the traced maps; a frame without an answer draws both, after the
  rays are asked and before the lighting pass, and the next frame does not draw them again; a tracer that throws leaves
  the frame to the drawn maps, drawn that frame; the light sources' pictures are still drawn while rays answer (the
  carried light's six); a map's box reaches as far as its farthest corner (overhead, on the horizon, read off its middle);
  `late.comp` is given the tracer's buffer, or the renderer's own for a tracer that has none; a tracer may give its rays
  image for the late rays, and both readers of the frame's answers (the lighting pass, the steadying) come before the
  late starts are stored over them, and nothing reads them after.
- `TraceShaderTest` (+1, one changed): `trace/late.comp` compiles with storage buffer 0 beside its textures and image;
  the late rays' groups are counted as the ray shader's are (8 by 8, the image's size over 8), both kinds of start say
  so, and the three numbers fit the tracer's buffer.
- `RendererFrameTest`, `SunTracerTest` and the rest pass unchanged: with no tracer the frame is as it was.

## Risks

- **Compaction on this driver.** The queries, the compact copy and the retirement of the first build follow the
  specification, but none has run. A wrong compacted size (a driver fault) would make a structure that is too small and
  corrupt memory beyond it; the validation layers would catch a misuse, not that. If the card answers `VK_NOT_READY`
  the structures stay as built (no harm). After a failure inside a frame the tracer is not asked again until it is made
  afresh, so a slot's queries are never read unwritten.
- **The compaction's copy as the frame's first work.** It is recorded after the barrier that has every earlier frame's
  work finished, and before the builds; its sources are three frames old.
- **Two descriptors on one image** (the rays image as bindings 1 and 6). Allowed by Vulkan; each mode of the shader
  touches only one of them.
- **The indirect buffer between the APIs.** OpenGL writes it with atomics in `late.comp`; it is listed in the hand-over
  both ways, as the arena's buffers are, with semaphores alone (the same assumption about queue ownership as phase 09).
  If it cannot be shared the late rays go over the whole image every time, as before, with a line in the log.
- **The drawn maps' box test** depends on the lighting pass's rule for where the traced answer is taken (`uFar.x`); the
  branch putting far terrain in the ray scene may change that rule, and `drawnMapRead` must follow it (it says so).
- **A shadow map drawn after the rays in a fallback frame**: the same work as before, later in the frame.

## Debt

- The light sources' shadow pictures are still drawn while rays answer: the carried light is not a traced light, and
  water, glass and entities have no lamp rays of their own. Giving the carried light to the rays and the late rays the
  lamps would let them go.
- Far terrain's shadow map is drawn whenever far terrain is, rays or not; it goes when far terrain is in the ray scene.
- The near and wide drawn maps are still drawn at a short view distance with far terrain and a low sun, for far
  terrain's pixels inside their box. Reading the traced maps there instead would end that, at a coarser shadow on far
  terrain's nearest stretch (1,024 texels for the wide map's 192 blocks, not 4,096): a change to the picture, for the
  owner to choose.
- Moving structures are not compacted (above).
- The late rays still cost a second submission and hand-over in every frame that has any start.
- The sections left out at the limit are chosen per camera section, not per block.

## Not verified, plainly

- **Nothing has run on a GPU.** Not the queries, the compact copies, the slabs giving blocks back, the indirect
  dispatch, the shared groups buffer, the late rays in the rays image, or a frame with the drawn maps left out.
- How much compaction saves on this card is the card's; "about half" is the usual figure, not a measurement.
- No time was measured. The figures above are worked out from phase 07's ray rate and the card's bandwidth.
- The shaders were compiled by the unit tests (shaderc 3.3.3, the game's): `trace/late.comp` and the ray shader (which
  did not change). Nothing they compute was checked.
- That OpenGL's atomics in `late.comp` and Vulkan's indirect read of them agree is reasoned from the extensions, not
  seen.

## To verify on the card

1. Start with traced shadows on (`-PdevTraced` or the setting) and `-Daetheris.devScreenshots`. The log says "Traced
   shadows are on" and nothing about the late rays' size not being shared, or a failure. With the validation layers
   (if the owner runs them): no message about queries, acceleration structure copies or indirect dispatch.
2. **Compaction**, in the owner's world (the phase 07 view, 4,039 sections): the tracer's report line. Read
   `structures A MB as built, B MB now (C of D sections compacted ...), F MB in use of G MB held`. Expected: A about
   237, B about half of A, C nearly D once the sections have settled (a few seconds after switching on), G about 140 to
   160 (it was 256 for 237 in use). Fly fast for a minute: no device lost, B stays about half of A, G does not grow
   without end.
3. **Shadows after compaction**: the same views as phase 07 and 13 (stone slab, leaf canopy, tree, glass, moon, a lamp
   at night): unchanged. Place and break blocks: shadows follow at once.
4. **Instance limit** (RT20): only at a view far past 32 chunks. If the log says sections are left out: entities still
   cast traced shadows; the far sections are the ones without.
5. **Drawn maps** (RT1): in the dev screenshot log, "shadow maps drawn that frame: 0" with rays on and far terrain off,
   at any time of day while walking; the "shadow" stage's GPU ms down by what it was with rays on before this branch.
   Rays off: the same number and the same picture as main.
6. With far terrain on, at 12 chunks: by day with the sun low (morning), shadows on far terrain's nearest stretch
   (240 to 300 blocks out, towards and away from the sun) exactly as on main; and "shadow maps drawn" goes from 0 at
   noon to non-zero in the morning, as worked out above. At 15 chunks or more: 0 all day.
7. Debug layers (any) with rays on: shadows as before (the drawn maps are drawn when a layer is shown).
8. **Late rays** (RT21): water, glass, entities and the hand in sun and shade exactly as on main (stills from the same
   place). The report line's `late rays in L of F frames, T ms a frame`: T near what the old "handing back" plus a
   submission costs (about 0.07 to 0.15); L equal to F with entities relit and anything in view.
9. Fly high over a plain with no water and no mobs in view, entities relit: the frame time with rays on a little lower
   than main's in the same place (no late ray pass); look down at a lake: the water's shadows appear the same frame.
10. Resize the window and change the render scale with rays on: no error (one image fewer is remade). Switch rays off
    and on twice: no leak named at close (a query pool and a 256-byte buffer more than before are let go of).
11. Frame time at 3840 by 2160, DLSS quality, over the lake of RT2's measurement, rays on, against main: lower by about
    the shadow stage's old cost.
