# Traced sun shadows, step 1

Date: 2026-11-29. Vulkan track V2 and the start of V3 (`docs/architecture/10-phase-plan.md`), after the spike
(`06-vulkan-trace-spike.md`). Off by default; the owner's rule, the same day: ray tracing must be something that can
be switched off, and with it off the picture that was dialled in must be unchanged.

## What was built

- `terrain.SunTracer`: what the renderer asks of a tracer. `TerrainRenderer.setSunTracer` sets one or takes it away.
  With none set no code path differs from before.
- `gfx.vk.TracedSun`: a Vulkan device kept beside the game's OpenGL. Each section's solid quads are copied (positions
  only, 8 bytes a vertex) as the section is meshed, and a bottom-level structure is built from them, up to 96 a frame.
  Sections meshed before it was switched on are read back from the GPU, 24 a frame. A top-level structure over all of
  them is built every frame, placed relative to the camera. The frame's depth is drawn into an image both APIs see; a
  compute shader sends one ray from each pixel towards the sun or moon by ray query; the answer goes into a second
  shared image. Two shared semaphores hand the work over and back.
- `terrain/resolve.frag` reads the answer in place of the shadow maps for the game's own solid terrain
  (`lib/lighting.glsl`, `tracedSun`). Far terrain keeps its own shadow map. Water, glass, entities, the hand and the
  light in the air still read the shadow maps, which are still drawn.
- Setting "Traced Shadows" (`tracedShadows`, off). `-PdevTraced` forces it on for a run.

## Measured (3840 by 2160, the owner's world, 4,039 sections, 3.8 million triangles)

| What | Result |
|---|---|
| Whole frame with traced shadows | 3.2 to 3.7 ms (3.3 ms without, same view, earlier the same day) |
| CPU a frame in the tracer | about 0.2 ms: 0.11 placing sections, 0.08 recording and submitting, 0.02 building |
| Memory | 58 MB of positions, 237 MB of structures (not compacted) |
| Against the shadow maps at noon, 1920 by 1080 | 2% of pixels differ by more than 12 of 765; the differences are tree and step shadows |
| 90 seconds running | no error, clean close |

## Found on the way

- **Placing sections cost 1.6 ms**, written field by field into memory the GPU reads (slow to read back from, and
  its flags are set by reading). Written in ordinary memory and copied over: 0.11 ms.
- **Stripes of false shadow on level ground** (the owner saw them on a stone floor). Two causes. The surface's
  direction worked out from neighbouring depths was used to say "turned from the sun, dark", and its error tipped
  level ground over in dashes; that decision is the lighting pass's, which has the true direction. And rays that start
  a hair under their own surface were stopped by it: only faces a ray goes in by are counted now, which makes that
  harmless for closed blocks. Which winding counts as the front was found by trying: the default, with no flag.
- **The device was lost after half a minute.** The CPU runs up to three frames ahead of the GPU, and each frame
  overwrote the placements and the staging data the earlier frames had still to read, structures not yet built among
  them. Each frame in flight now has a region of its own in both.

## Not done, plainly

- **Leaves and plants.** No texture is read: a leaf block casts a whole block's shadow, and plants drawn as crossed
  cards are left out and cast none. This is the cutout question the spike left open, still open.
- **Soft edges.** One ray, no sun's width; the edge is softened by averaging a pixel with its four neighbours.
- **Entities, block entities, Create's and Sable's moving structures, far terrain** cast no traced shadow. Entities
  keep their own shadow map on traced ground.
- **Light sources' shadows** are untouched (still shadow pictures).
- The positions are a second copy, not the engine's own vertex memory; the depth is copied into the shared image by
  a full-frame pass.
- More than 16,384 sections with solid geometry: the rest cast nothing (logged once).
- Windows only. No unit tests: all of it needs a GPU. Checked from two viewpoints at two times of day.
- With traced shadows on, the shadow maps are still drawn at full cost, so nothing is saved yet.

## Later the same day

- **On by default** (the owner, having tried it: "traced shadows are amazing and should be on by default"). A card
  without ray tracing, or any failure to start, falls back to the shadow maps with a line in the log. Reading
  textures (leaves' real shapes, torches, plants) and everything else rays could do are left for the ray tracing work
  proper, by the owner's decision.
- **The stripes** were not the two causes given above alone. OpenGL and Vulkan lay the shared image's memory out in
  tiles of 128 pixels by 8 in different orders, so the ray shader had each pixel's depth but the wrong idea of which
  pixel it was. OpenGL now works out each ray's start (`shaders/trace/depth.comp`) and the tracer answers in the same
  pixel of the same image.
- Cutout quads are kept only when they are whole block faces (leaves); a light brighter than the sky light where it
  stands casts nothing.
