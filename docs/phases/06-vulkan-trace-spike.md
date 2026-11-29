# Vulkan track: the ray tracing spike

Date: 2026-11-29. RTX 5090, Vulkan 1.4.357, inside the game (`-PdevTraceSpike`, `gfx.vk.TraceSpike`). A measurement,
not a part of the engine: it leaves nothing behind and runs only on request.

## The question

V0 and the first part of V1 (2026-11-28) showed that Vulkan and the game's OpenGL can share images, buffers and
semaphores, at 0.05 ms of CPU a hand-over. What was not known was whether tracing rays against terrain the size the
engine draws fits in a 5 ms frame at 3840 by 2160: how long acceleration structures take to build and rebuild, how
much memory they take, and how long the rays themselves take.

## What it does

Ground 1,024 blocks square, stepped like the game's (a top for each column and the sides that show): 3,551,496
triangles. One bottom-level structure for each 16 by 16 chunk, 4,096 of them, as the engine would keep one for each
section; one top-level structure over them; a compute shader with ray queries sending rays for every pixel of a
3840 by 2160 shared image (the kind OpenGL reads). The first ray finds the ground along the line of sight, the second
goes towards the sun, the rest go off in spread directions for 48 blocks.

## Measured

Every time is wall-clock from submitting to the GPU reporting idle, median of 12 or 15, and so includes about 0.2 ms
that an empty submission and wait would cost.

| What | Result |
|---|---|
| All 4,096 bottom-level structures | 42 to 52 ms (0.011 ms each) |
| Eight of them rebuilt (what changes in a frame) | 0.30 ms |
| Top-level structure over 4,096 | 0.20 ms, 1.2 MB |
| Memory of the bottom-level structures | 227 MB, not compacted (64 bytes a triangle) |
| 1 ray a pixel | 0.32 ms |
| 2 rays a pixel | 0.43 to 0.50 ms |
| 6 rays a pixel | 0.85 ms |
| 18 rays a pixel | 2.1 ms |
| Pixels that found ground | 4,749,541 of 8,294,400 (the rest sky); 2,799,070 of those in shadow |
| Rays straight down on three known columns | travelled exactly the ground's height: passed |
| Vertex positions the card builds from | unsigned 16-bit in threes and fours, signed 16-bit in fours, 32-bit floats: all yes |

Time rises evenly with the number of rays (about 0.1 ms for each further ray a ground pixel sends), which is why the
figures are believed: a dispatch that did no work would not.

## What it says

Hardware ray tracing fits. A shadow ray for every pixel, a top-level rebuild and eight sections rebuilt come to about
1 ms of GPU time together, most of it the fixed cost of three submissions, which one submission a frame would share.
The engine's vertices (`mesh.TerrainVertex`: three unsigned 16-bit numbers, then a fourth that is not position) can be
built from as they are, so the positions need no second copy, provided the geometry arena is memory both APIs see.

## What it does not say

- **Leaves, grass and glass.** Everything here is opaque. Cutout textures need the ray to stop and read a texture at
  each candidate hit, which is the expensive case, and a forest is mostly that. Not measured.
- **Real meshes.** A heightfield is kind to a structure: no overhangs, no caves, no thin plants. Many of the further
  rays here end within a hand's breadth on the face they left (a side facing away from the sun), which is cheap.
- **The engine's frame.** Rays here start from a ray; in the engine they would start from the G-buffer, which must be
  shared with Vulkan and handed over every frame (the hand-over is measured, 0.05 ms of CPU; the frame's depth and
  normals as shared images are not built).
- **Noise.** One ray a pixel towards a sun with a soft edge, or a few rays for light from all round, give a noisy
  picture. Denoising costs time of its own and is not written.
- **Memory at full size.** 64 bytes a triangle uncompacted: the 4,000 sections the engine holds at 32 chunks could be
  several times this ground. Compaction usually halves it; not tried.
- **Entities and moving structures** (Create contraptions, Sable's ships): their own structures and transforms. Not tried.
- **Other cards.** Measured on the fastest there is. A card a third as fast has a third of the room.
- **The synchronisation of builds with drawing** was by waiting for the GPU; a frame would use semaphores.

## Next (V1 second part, V2)

1. Allocate the geometry arena and the G-buffer's depth and normal layers as shared memory (the reason V0 came before
   milestone 1C), behind a setting, and measure that OpenGL draws from them as fast as from its own.
2. A bottom-level structure per section built from the arena as sections are meshed, a top-level structure a frame.
3. Shadows first: one ray a pixel from the G-buffer in place of the two shadow maps' lookups, with the maps kept as
   the fallback. That is the smallest traced feature that can be judged by eye against what exists.
4. The cutout question (leaves) measured in that setting before anything else is traced.
