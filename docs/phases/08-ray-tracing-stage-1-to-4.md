# Ray tracing: foundations, shadows, light sources, reflections

Date: 2026-11-29 (evening). The owner's brief: a floor of 60 frames a second at 3840 by 2160; lamps, sea lanterns,
froglights and the owner's own coloured lights to "throw the correct light colours and the correct light shapes"; do
all the stages and take pictures; and "don't compound an issue: if a bug comes up, fix it; if the fix fails and doesn't
make it better, undo it". The plan had seven stages. Four are in. Three are not started.

## Done

1. **Foundations.** `gfx.vk.TracedSun` keeps sixteen bytes a vertex (place, atlas place, tint, marks). Quads with
   holes are a geometry of their own in each section's structure; a ray that meets one reads the block atlas (read
   back from OpenGL when first seen) and goes through a hole. A table gives each placed section's vertices to the ray
   shader. Each pixel's surface direction goes to the tracer with its ray's start.
2. **Sun and moon shadows, complete for terrain.** Leaves, plants, torches, bars, fences and ladders cast their true
   shapes. The sun's disc has a width: two rays a pixel, four where the two disagree, so edges are soft and widen with
   distance.
3. **Light sources.** A ray from every light in reach to every pixel (63 lights at most), so every lamp casts shadows,
   where eight had shadow pictures before. With rays, `directBlockLight` no longer guesses reach from the game's light
   level: the brightness stays what the game's level says, and rays share it out, each light's part in its own colour,
   only where it gets to. Colours: a block with a `color` property that names a dye gives that dye's light (the
   owner's lamps); redstone lamps, glowstone, froglights (ochre warm, verdant green, pearlescent pink), shroomlight
   and the rest by name.
4. **Reflections.** Still water and smooth blocks mirror what a ray finds, lit by the sun (with its own shadow ray),
   the sky and lamps by the hit's own light levels. Water is not in the G-buffer, so its surface is drawn first, depth
   only. Where a ray goes off into the sky the screen search and stand-in sky are used as before. Setting: Traced
   Reflections.

Also: `reload` in the dev remote (shaders without a restart), and `GfxDevice.readTexture`.

## Measured at 3840 by 2160 (one sample each, the owner's world)

| View | Whole frame | Frames a second |
|---|---|---|
| Tunnel of eleven lights, night | 6.8 ms | about 147 |
| Cherry grove from above, morning | 8.0 ms | about 125 |
| Lake from the water, morning, traced | 6.3 ms | about 160 |
| The same with Traced Shadows off | 3.8 ms | about 260 |

All above the floor of 60. Ray tracing costs 2.5 to 4 ms here. The 5 ms budget of the engine without rays no longer
holds with them on, as the owner expected.

## Faults found and what was done

- **A row of pale rectangles along the top of every traced picture** (the owner saw them). The shared images were the
  frame's size; in the part-tiles of the last rows the two APIs do not visit the same pixels. Fixed: the images are
  made whole multiples of 256 pixels.
- **A tunnel of lamps came out white**, with each light's own light summed. Undone, and replaced by keeping the game's
  brightness and letting rays share it out.
- **A mirrored hillside in shade was nearly black**: its fill light was in the sky's blue. Now near white by day.
- The carried torch lit the whole tunnel in the first pictures; the test now empties the player's hands.

## Not done, plainly

- **Stage 5, light that has bounced**, stage 6 (coloured shadows through glass, bent light) and stage 7 (upscaling):
  not started.
- **The owner's own lamps were not looked at.** The colour rule for them is written from their block states
  (`color=<dye>`); none was placed in the test tunnel, so whether it picks their colours up is unverified. Their
  light's place is the block's centre, not the lens; a floodlight's beam is not shaped by a cone, only by what its
  model blocks.
- **Light shapes** come from the geometry between a light and a surface. A lamp whose shade is solid quads shapes its
  light; a full glowing block (sea lantern, froglight) lights all round.
- **Entities, block entities, Create's and Sable's moving structures** are not in the structures: they cast no traced
  shadow and are not mirrored. Chests and the like are block entities.
- **Reflections are dim on water** except at glancing angles, as the water's own shading has them; mirrored things
  carry no shadow of lamps and no far terrain; the ripples only shift the picture.
- **No denoiser.** Soft edges are a grain averaged over five pixels; in motion it will crawl.
- Light sources' shadow pictures are still drawn though rays replace them; the shadow maps likewise.
- Water, glass, entities and the hand still take light sources' shadows from the old pictures and the sun's from the
  maps.
- Memory: 237 MB of structures and now 16 bytes a vertex; not compacted.
- No unit tests of any of it: it all needs a GPU. Checked in one tunnel and from three outdoor viewpoints.

Pictures: `docs/reviews/2026-11-29-rt-*.png`.
