# Ray tracing structures from the geometry arena, and moving structures

Date: 2026-11-30. Items E2 and RT10 (`docs/open-items.md`), Vulkan track V2 (`docs/architecture/10-phase-plan.md`).
Built and unit-tested; **not run on a GPU**. Nothing here has been seen in game, and much of it can only be proven
there: see "To be looked at in game" at the end.

## What was done

1. **No second copy of the terrain's vertices.** Until now the tracer repacked every section's quads into memory of its
   own, 16 bytes a vertex, and built from that. Now, while traced shadows are on, the geometry arena's solid buffers are
   memory Vulkan allocates and OpenGL imports. OpenGL draws from them as before; the tracer builds each section's
   bottom-level structure from the mesh where it lies, and the ray shader reads what it needs of a quad (its place in
   the atlas, tint, flags, light levels, material) from there too, in the engine's own 28-byte vertex.
2. **Moving structures.** The tracer can hold a structure built once from a mesh (in the terrain's vertex form), place
   it every frame by a transform of its own, give it a new mesh, and let it go: `SunTracer.structureStored`,
   `structurePlaced`, `structureReleased`. The bookkeeping (what waits to be built, what is shown, where each moving
   structure is, what may be destroyed and when) is `terrain.StructureBook`, which knows nothing of the GPU and is
   unit-tested; sections go through the same class. Nothing captures contraptions or sub-levels yet (RT5, RT6, E5); the
   tracer is ready for them.
3. **Entities** go in as before: one structure rebuilt when they move. Unchanged.

## How the memory is shared

- **Vulkan allocates, OpenGL imports.** OpenGL's side of the interop (`GL_EXT_memory_object`) can only import memory;
  there is no way to hand an OpenGL buffer to Vulkan. So the arena's buffers must be made by Vulkan when they are to be
  traced. `GeometryArena` was given a `BufferSource`: where its buffers come from when not from the device in the
  ordinary way. `SunTracer.meshBuffers()` is such a source; `TracedSun` makes a Vulkan buffer with exportable memory
  (built-from and read-by-address usage, a dedicated allocation with the device-address flag: on the Vulkan device of
  phase 09's other half, `docs/phases/09-vulkan-device.md`, that is `VulkanDevice.createSharedBuffer(BufferDesc, usage)`,
  an object the device counts and lets go of like the rest, whose close does not wait for the GPU), and
  `Gl46Sharing.importEngineBuffer` makes it one of the engine's own buffers, charged to the memory budget, which the
  device draws from and copies into like any other.
- **Switching.** When a tracer is set, the arena moves every buffer it holds into one from the tracer (a GPU copy each,
  same size, every range staying where it was), and the renderer tells the tracer of every section where it lies: no
  read-back from the GPU any more (the old way read 24 sections a frame back, each a stall). When the tracer is taken
  away, the arena moves back into the device's own buffers first, and only then is the tracer closed (it finishes
  OpenGL's copies with a `glFinish` before freeing anything). With tracing off the arena is made exactly as before.
- **Buffers have no tiling.** The lesson of phases 07 and 08, that OpenGL and Vulkan lay a shared *image* out in
  different tiles, does not touch this: a buffer is bytes in order for both. Nothing on the Vulkan side depends on any
  pixel's place; the shared images are used exactly as before.
- **The vertex format.** The structures read the first four unsigned 16-bit numbers of each 28-byte vertex as
  `R16G16B16A16_UNORM` (the fourth, the material, is not used), as the 16-byte copy was read. The stride is a multiple of
  the component size and every range starts at a whole vertex, so addresses are aligned. The spike measured that the
  card builds from 16-bit positions; `TracedSun` now asks the card, at start, that it can build from this format and
  can share buffers made for these uses, and if either is refused it does not start: the refusal goes back through
  `TracedSun.create`, which lets the device go as a set-up that failed, and the game uses the shadow maps as before.
- **Hand-over.** OpenGL writes the arena (uploads, the switching copies); Vulkan reads it. Every Vulkan submission that
  builds from the arena or traces waits on OpenGL's semaphore, which now lists the arena's buffers, and OpenGL waits for
  Vulkan before going on. A frame that built a section always also traces it, and this is said outright in the code
  (`handOver`).
- **Lifetimes.** A section's range may be given to another section the moment it is released or stored again. So a
  section's old structure stops being in the top-level structure at once (`StructureBook.inPlace`); the section casts
  nothing until its new structure is built, which is normally the same frame (it was already so: the renderer releases
  before it stores). A structure let go of is destroyed only three frames on, when no frame the GPU still has can use
  it. An arena buffer OpenGL closes is freed on the Vulkan side at once if no frame is in flight, else three frames on;
  its Windows handle is closed with it, since a handle keeps the memory alive.

## How the marks survive without the copy

Each of these exists because the owner saw a fault; each is now worked out in the ray shader from the quad's first
vertex as it lies in the arena, giving the same answer the copy carried.

| Mark | Before (baked into the copy) | Now |
|---|---|---|
| Solid and holed quads as two geometries | sorted into two runs while copying | the mesher writes quads with holes after the rest (`QuadWriter.takeCutoutLast`); `SectionMesh.opaqueSolidVertices` counts the first run, from the start up to the first quad with holes, so a mesh in any other order is still told safely |
| `MARK_OWN_LIGHT` (a light's own quads cast no sun shadow) | holes, block light at least 208 and more than sky light | the same test in `marksOf`, from bytes 16, 17 and 19 |
| Light levels from lamps and sky (mirrored rays) | three bits each | the same three bits, from bytes 16 and 17 |
| Joined clear glass casts no frame lines | left out of the copy | rays pass it: a quad with holes whose material says joined glass is rejected where a ray meets it, as if it were not there |
| Stained glass colours light (`MARK_TINTS`) | copied among the holed quads | copied still, as its own third geometry, since blended meshes are re-sorted as the camera moves and could not be read in place; the geometry's kind says it tints |
| `MARK_EVEN` (joined stained glass colours evenly) | from the material while copying | from the material in `marksOf` |
| Water and portals do not tint | left out | left out of the stained-glass copy, as before |
| Lava does not stand in a lamp's way | flags 8 and 64 | the same flags, read from the vertex |

A table entry is now 32 bytes: where the solid and holed quads are and the first holed vertex, two bits for the kind of
each of up to three geometries, and where the stained glass is. A hit's surface direction is turned by the instance's
own transform, so a rotated moving structure is lit the right way; for sections it changes nothing.

## Moving structures

`structureStored(id, vertices, count, blended, blendedCount)` copies the mesh (holed quads after the rest, stained glass
after them) and queues it; `structurePlaced(id, rotation, x, y, z)` says where it is; it is shown once both are done.
A new mesh does not make it blink out: the old structure is shown until the new one is built (`StructureBook.moving`).
Positions are the terrain's, within a section's range; a larger thing is several of them placed together. The
transform takes a vertex at local place p (in blocks) to rotation times p plus (x, y, z); the tracer folds the packed
positions' scale and offset into it and places it relative to the camera. They are in the mask terrain uses, so they
cast shadows and are mirrored, with leaves and glass as terrain has them.

## Memory, before and after

In the owner's world as measured in phase 07 (4,039 sections, 3.8 million triangles, so about 7.6 million vertices):

| What | Before | After |
|---|---|---|
| The tracer's copy of terrain vertices | 16 bytes a vertex, about 116 MiB, held in 128 MiB slabs | none |
| Stained glass and moving structures' copies | (inside the above) | 28 bytes a vertex of stained glass only, in a 32 MiB slab made when the first is needed |
| Geometry arena | OpenGL buffers | the same buffers, the same size, allocated by Vulkan while tracing |
| Bottom-level structures | 237 MB, not compacted | the same (RT19) |

Not measured: these are worked out from the counts above, not read off a running game.

## Tests

`./gradlew test`: 317 tests, 0 failures, 2 skipped (the far store's and far serving's measurements, which run only on request). New: `StructureBookTest` (12:
building, replacing, releasing, retiring three frames on, moving structures shown only once placed, kept until
replaced), `ArenaSourceTest` (3: meshes move into another source's buffers and back with every range in place, nothing
leaked; the streamer reports the solid run), `CutoutOrderTest` (4: the order, the count, a mesh in another order). The
ray shader was compiled for Vulkan 1.2 with the same shaderc the game uses, outside the game; it compiles. The first
version did not (a ray query's "committed" argument must be a constant), which only that check found.

## Risks

- **OpenGL drawing from imported memory.** Untested for speed. The spike's note said to measure that OpenGL draws from
  shared memory as fast as from its own; not done.
- **Queue ownership.** The arena's buffers, like the shared images before them, change hands between the APIs with
  semaphores alone, without Vulkan's acquire and release barriers for external memory. That works for the images on
  this card; for buffers it is assumed.
- **Imported memory's lifetime.** It is assumed, as the interop extensions say, that OpenGL's import holds its own share
  of the memory, so a buffer OpenGL is still drawing from survives Vulkan freeing its side. The tracer also finishes
  OpenGL's work before it closes.
- **Draw order of solid against cut-out quads** changed (cut-out last). With the depth test passing on equal depth, only
  two quads in exactly the same plane, one with holes and one without, written in the other order, could show
  differently. No such case is known in the game's blocks. This is the only change with tracing off.
- **A section re-meshed casts nothing until rebuilt.** Normally the same frame. In a burst (a reload of every section)
  sections are rebuilt 96 a frame, and some cast no traced shadow for a few frames, as with the old copy.
- If an arena buffer cannot be shared at run time (out of memory, say) the device's own is used and the sections in it
  cast no traced shadow; said once in the log.

## Technical debt

- Structures not compacted (RT19).
- Moving structures have no producer yet (RT5, RT6, E5); the API is unused in the game until then, beyond its tests.
- Stained glass is still copied; it could be read in place only if the blended meshes were not re-sorted where they lie.
- The instance limit (16,384) is now shared by sections, moving structures and entities (RT9).
- An arena buffer freed while tracing is paused waits for the next traced frame or for the tracer to close.

## To be looked at in game

All of it, since nothing here has run on a GPU. In particular:

1. Traced shadows come on with no error in the log, and the line "terrain read where it lies in N MB of shared buffers"
   in the tracer's statistics (`-Daetheris.devScreenshots`) shows the arena shared and "MB copied" small.
2. Shadows of leaves and plants have their true shapes; torches and lanterns cast no sun shadow where they are the
   brightest thing.
3. Lamp shadows through iron bars, fences and ladders.
4. Stained glass colours sunlight and lamp light as before; joined stained glass evenly; joined clear glass casts no
   frame lines; unjoined glass keeps its frame's shadow.
5. Entity shadows (unchanged path, but the table changed beside it).
6. Reflections on still water and smooth blocks look as before (they read colour and light levels from the arena now).
7. Placing and breaking blocks: shadows follow at once, with no flicker and no wrong shadows elsewhere.
8. Switching traced shadows off and on again, several times, at a distance of 32 chunks: no error, no terrain missing,
   and the picture with them off exactly as it was.
9. Flying fast for a minute (sections loading and unloading, arena buffers freed): no device lost, no crash.
10. The frame time at 3840 by 2160 against the figures in phase 08, and the draw of the terrain with tracing on against
    off (OpenGL drawing from imported memory).
