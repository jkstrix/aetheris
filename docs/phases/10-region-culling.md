# Region-level culling

Date: 2026-11-30. Item E3 (`docs/open-items.md`); the hierarchical culling of `docs/architecture/09-performance-strategy.md`,
section 3, left out in `docs/phases/01c-terrain-drawing-step3.md`.
Built and unit-tested; **not run on a GPU**. Nothing here has been seen in game or measured: see "To be looked at in
game" at the end.

## What was done

1. **Sections are culled a region at a time.** A region is four by four by four sections (64 by 64 by 64 blocks). The
   culling shader (`cull/sections.comp`) tests a box round all of a region's sections first. When the box is wholly
   outside the view, or (in the second pass) hidden behind what the first pass drew, every section in it would fail its
   own test too, and none of them is read or tested. Only the sections of a region that passes are tested one by one,
   by exactly the test they always had.
2. **The section table is laid out by region.** `SectionTable` gives each region that holds a section a page of 64
   slots, one for each place in the region, and keeps a second list with one 16-byte entry per page: the region's
   corner, the part of the region its sections fill (lowest and highest place along each axis), and how many it holds.
   A page is freed when its region's last section goes and given to the next region that needs one.
3. **One work group is one region.** The shader still runs once per culling pass with 64 invocations a group; the group
   count is now the number of pages. Every invocation of a group reads the same region entry and comes to the same
   answer, so the group takes the region's branches as one.
4. **Command lists are sized by the number of sections, not slots.** Pages are often mostly empty, so there are more
   slots than sections. A list never holds more commands than there are sections, so `uCull.z` (the most commands a list
   holds) is now a power of two at least the section count, at least 4,096, and the culled-commands buffer is as large
   as it was before this change for the same number of sections.
5. **Statistics.** The shader counts, for the view's two passes, regions passed over for being outside the view,
   regions passed over for being hidden, and sections tested one by one. They are written after the command counts in
   the same buffer, copied back with them a frame or more late, and shown in the full overlay report and the
   development screenshot log (below).

## Why this design

What is there decided it:

- **No indirect dispatch.** `GfxDevice` has no `dispatchComputeIndirect`, and `gfx/api` was not to be changed in this
  piece of work. A hierarchy of a region pass writing a compact list of surviving regions, then a section pass launched
  over exactly those, needs one. Without it every design launches work for every slot or every page.
- **A separate region pass would add a dispatch and a full barrier to every culling pass** (the view's two, each shadow
  map's, each of a light's six faces; the OpenGL device issues `glMemoryBarrier(GL_ALL_BARRIER_BITS)` after each
  dispatch), and the section pass would still launch an invocation per slot to read the region's verdict. Doing both
  in one dispatch keeps the frame's pass count as it was (`RendererFrameTest` still sees ten dispatches) and needs no
  shared memory or barrier inside the group.
- **The two-pass occlusion scheme is unchanged.** The region test is added in front of the section test in each pass,
  in the form that pass already uses: frustum only in pass 0 and in the shadow and light passes, frustum then occlusion
  in pass 1. A region that fails in pass 1 records "not visible" for its slots, which is what each section's own test
  would have recorded, so the next frame's pass 0 is unchanged too.
- **Compaction is unchanged.** Commands are still appended per mesh buffer by an atomic counter and drawn with
  `drawIndexedIndirectCount`; the slot still rides as the base instance.
- **Four by four by four, not the 8×4×8 of the performance strategy.** 64 slots is one work group, and the region's
  answer is uniform across the group only if the group is one region. A smaller region also projects to a smaller
  rectangle, so its occlusion test reads a finer pyramid level and rejects more.
- **Tight bounds.** The region entry says which part of the region its sections fill, so a region with one section is
  tested with little more than that section's own box, not a 64-block cube.

What it does and does not save, honestly: on a GPU the 64 invocations of a group run together. For a region that fails,
the group does one box test (all invocations alike) where before it did 64 different ones, and reads one 16-byte entry
where before each invocation read its own 32-byte slot and, in pass 1, four scattered pyramid texels; the branching is
uniform where before invocations of one group went different ways. It does not avoid launching the group. For a region
that passes, the group does one box test more than before. Whether the sum is a saving, and how large, is not measured.

## Why nothing visible is lost

The result must be the same as testing every section by itself. A region is passed over only when its box fails, and
its box holds every one of its sections' boxes (each section's corner less 2 blocks to its corner plus 18, as before)
with a block more each way (`REGION_MARGIN`).

- **Outside the view.** A box fails when, for some plane of the view, its corner farthest along the plane's normal is
  behind the plane. A box inside it has its own such corner no farther along that normal, so it is behind the same plane.
- **Hidden.** For a box all of whose corners are in front of the camera, the larger box's figures are each on the safe
  side of the smaller's: its outline on the screen contains the smaller's (a projection of points in front of the camera
  keeps one convex hull inside another); its nearest depth is nearer (stored depth rises with distance, and the smaller
  box's nearest corner is no nearer than the larger's); and its pyramid level is the same or coarser (its outline is no
  smaller). For any point of the screen the texel holding it at a finer level is among the texels that the one holding
  it at the next level up takes the farthest depth of. This is where `cull/pyramid.comp`'s handling of odd sizes matters:
  on a level of odd width the texel above texel c is not always c / 2, but every texel above takes in three texels then,
  and that covers it. So each texel the smaller box reads lies within a texel the larger box reads, and the farthest
  depth the larger box is compared with is at least as far. If the larger box is hidden, so is the smaller. If any
  corner of the larger box is at or behind the camera it is never called hidden, and its sections are tested by
  themselves.
- **Rounding.** The two tests are not the same sums, and a GPU compiler may fuse multiplies and adds differently in
  each. The block of margin makes the larger box's outline wider and its nearest depth nearer than the smaller's by more
  than that rounding: the outline by a great deal, the depth by less the farther away the box is (a block at 500 blocks
  moves the stored depth by about three units in its last place, at the far corner of a 32-chunk view by about one and a
  half).

This argument is checked, not only stated: `RegionCullingTest` runs both ways on a model of the shaders and finds the same
commands every time; with the region box made one block too small, or with the pyramid built without its extra row and
column at odd sizes, it fails. (It also passes with no margin at all, as the argument says it should in exact
single-precision arithmetic; the margin is for the GPU's own rounding.)

The argument assumes the view's projection is of the game's kind, a perspective projection with the camera's movements
before it, in which stored depth rises with distance. The section test already relied on its depth comparison meaning
nearer and farther.

## Things that differ, none of them in the picture

- A section's slot is fixed by its place: its region's page and its place in that region. Before, slots were handed out
  in arrival order.
- A region that fails in pass 1 writes "not visible" to all 64 of its slots, including empty ones. Before, an empty slot
  kept whatever flag it had. A section later stored in such a slot is then not drawn by pass 0 of its first frame but
  tested by pass 1 instead (the step-3 note already allowed a reused slot's stale flag to draw a hidden section once).
- The order of commands within a list differs; it was already whatever order the work groups finished in.

## Memory

Slots now come in pages, and a page's empty places are slots too. On the GPU a slot costs 36 bytes (32 in the table, 4
of visibility) and a page 16 more. If the 4,000 or so sections of a 32-chunk view sat one to a region it would be
4,000 pages, 256,000 slots and about 9 MB; at one region in four filled, 1,000 pages and about 2.3 MB. Before, 4,096
slots took about 150 KB. The command lists, the largest buffer, are sized by sections and so are as they were. How full
regions really are is not known: the overlay's "regions: N holding M solid sections" shows it.

## Tests

`./gradlew test`: 345 tests, 0 failures, 2 skipped (the far store's and far serving's measurements, which run only on
request). New and changed:

- `SectionTableTest` (8, rewritten): regions of four each way below nought as above it; a section's slot is its place
  in its region's page; an emptied region's page is reused; slots and region entries hold what the shader reads,
  including bounds closing in as sections go; only changed slots and entries are sent; and 20,000 random puts and
  removes leave every slot, region entry and count true.
- `RegionCullingTest` (1): the shaders' arithmetic in Java, in 32-bit floats, over 400 random cases (cameras far from
  the world's origin, screen sizes odd and even, depth buffers of walls at many distances with holes down to single
  pixels, a few hundred randomly filled regions each), with the view's two passes, a shadow map's and a light face's:
  the commands written and visibility recorded are the same with the region test as without it. In those cases regions
  were passed over for being outside a view about 160,000 times and for being hidden about 2,600 times, so the
  comparison is not empty. The margin is read from the shader file. The model must be changed with the shaders; it
  shares their logic, not their code.
- `RendererFrameTest` (3 new): the culling shader is dispatched with one work group per page and given the region
  entries at binding 6, whose bytes are checked; command lists are sized by sections (70 sections in 70 regions: 8,192
  slots, lists of 4,096, the second pass's list where the shader writes it); the statistics come back a frame later
  into `TerrainRenderer.cullingCounts()`.
- `ShaderFilesTest` (1 new): the shader's `LISTS` and the renderer's agree, and the statistics are where the renderer
  reads them.

`cull/sections.comp`, `cull/pyramid.comp`, `terrain/gbuffer.vert` and `terrain/shadow.vert` (both with the section table)
were compiled with the same shaderc the game ships, for OpenGL 4.5, outside the game; they compile. That is glslang, not
the driver's own GLSL compiler, which compiles them in the game.

## Risks

- **The saving is not measured.** See "What it does and does not save". With very sparse regions there are many more
  invocations than sections, each of an empty slot doing nothing; a region that passes costs one box test more.
- **GPU arithmetic.** The argument covers rounding with the margin, but the GPU's `log2` is approximate and its
  compiler may contract differently; the model test uses Java's arithmetic. A difference at a texel boundary that the
  margin did not cover would show as a section missing for a frame, likeliest at the edge of what a near wall hides.
- **Statistics' atomics.** One atomic add per group per view pass, from one invocation. Small, but not free.

## Technical debt

- The number of command lists is written twice, in `TerrainRenderer.LISTS` and the shader's `LISTS`; a test keeps them
  equal.
- Without an indirect dispatch the groups of regions that fail are still launched. With `dispatchComputeIndirect` in
  `gfx/api` a first pass could list the surviving regions and the second launch only those.
- Pass 0 tests every region in view, though only sections seen last frame are drawn by it; a per-region "anything seen
  last frame" flag could let it pass over more.
- Shadow maps and light faces get the region frustum test only, as their sections get no occlusion test.
- The region size is fixed at four each way; whether another size suits large view distances better is not measured.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `./gradlew test` | Pass |
| Region culling draws what per-section culling draws | `RegionCullingTest`, a model of the shaders | Same commands and visibility in every case; fails when deliberately broken |
| Shaders compile | shaderc for OpenGL 4.5, outside the game | Compile |
| In game, on a GPU | | **Not done** |
| Speed | | **Not measured** |

## To be looked at in game

- **Settings.** Render distance 32 (and 12 for comparison), 3840 by 2160; the engine on (F10 switches between Aetheris
  and vanilla). Shadows on, with light sources' shadows on, so the shadow map and light face passes run too.
- **The full overlay report** (F9 twice). Under "drawing: ..." a new line:
  `regions: N holding M solid sections; first pass A outside the view, B sections tested; second pass C outside the view,
  D hidden, E sections tested`. Looking at open country, A and C should be most of N (the regions behind and beside the
  camera). In a cave or facing a wall, D should be most of what is not outside, and E should be far smaller than M.
  The same line is logged at each development screenshot (`-Daetheris.devScreenshots=true`), as
  `At the ... picture: culling by region: regions: ...`.
- **Nothing missing.** Compare with `main` at the same place and the same settings: the picture must be the same, and
  "drawing: X of Y solid sections (P seen before + Q newly in view)" should be about the same (it depends on the
  last frame, so it will not match exactly). Turn fast, fly fast, walk out of a cave into daylight and back: a hole or
  a flicker at the edge of a wall would be a region wrongly passed over. Sun shadows and torch shadows must be complete.
- **Cost.** The overlay's stage timings "cull 1" and "cull 2" (GPU) against `main` at the same place; and "shadow",
  which includes the shadow map and light face culling passes.
