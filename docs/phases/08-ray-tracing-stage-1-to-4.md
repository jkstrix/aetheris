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

## Since this note was first written (29 and 30 November)

What follows supersedes the list above where the two disagree.

### Done since

- **Traced sun steadied over time** (`trace/denoise.frag`) and each lamp's answer filtered over 3 by 3 pixels.
- **One bounce of light** (`trace/bounce.frag`), a setting.
- **Entities cast traced shadows** by being in what the rays are sent through (`integration/EntityCapture`): each
  entity within 48 blocks is put through the game's own renderers with a buffer that only writes down corners.
  While tracing is on, the entity shadow map pass is not run at all.
- **Bloom** (`bloom/*.frag`), a setting, spread from what gives off light.
- **Lamp light by distance**: a bright pool near each lamp falling off to its reach, in the lamp's own hue, with less
  undirected light; the owner's lamp street and the test tunnel were dialled in on this.
- **The owner's lamps were looked at**: their colours are picked up from `color=<dye>`.
- **What glows**, in order of authority:
  1. a face its model marks (`"neoforge_data": {"block_light": 1..15}`): all of it, and nothing else on that state;
  2. a LabPBR `_s` map's alpha, per pixel;
  3. for a block that says nothing: the bright parts of the textures its lit state has and its dark states have not;
  4. what another renderer draws at `LightTexture.FULL_BRIGHT` (a lamp's lit lens): known by a mark put in the
     corner of the game's light texture (`mixin/LightTextureMixin`, alpha 239 of 255), which the game's shaders and
     Flywheel's multiply into the frame's alpha and `foreign/light.frag` reads back.
- **Which way a lamp throws its light** (`McTerrainSource.aim`): found from where its lens sits in the model, sent
  with the light's blue in steps of 8, and no direct light is given behind the lens.
- **Lava is its own light**: its own colour all over, lit by nothing, and with a fifth of the bloom.

### Faults found and what was done

- **Dark shapes of far-off creatures in mid air, and no entity shadows.** Veil sends entity drawing to framebuffers
  of its own, so the entity shadow map pass drew to the screen and left its map empty. Three guards on framebuffer
  binding did not cure it. Cured for the traced path by not running that pass. **Without tracing it is still
  broken when Veil is present.**
- **A copper tank's casing glowed.** Glow was decided per block; it is now per texture, and a model that declares
  faces is believed outright.
- **Lit lamp lenses looked painted.** Two rules failed before the mark: "brighter than the light of the place could
  make it" (the place is lit by the lamp itself, so nothing is), and "inside a light-giving block" (a head on an arm
  is a block away; lenses glowed in part). The second is kept as a fallback where the mark is lost.
- **Lava dark with a grid of bright patches up close**: it was lit as ground by the lights it is counted as.

### Risks and debt

- The full-bright mark is 6% of alpha on everything drawn at full brightness while the engine is on; a blended
  full-bright thing is that much fainter. Flywheel carries it only because it samples the light texture between
  texels; another version of Flywheel may not.
- Anything drawn at the world's light inside a light-giving block under open sky has the same light coordinates as
  full brightness and is marked too; only its bright pixels glow.
- A lamp's direction is one of six axes, and is found only when the lit model lacks glass the dark one has, or
  declares faces. Lamps whose renderer draws the glass in both states light all round. Checked by the owner in
  game, not by me: lamps placed by command had no power.
- The direction rides in the blue of the light's colour. One writer, one reader, but it is a packed number.
- A LabPBR map does not switch off rule 3 on a block that declares nothing: the stronger of the two wins.
- Lava was checked as a still pool at night only: not flowing, not in the Nether.
- A GL error, "Depth formats do not match", is logged many times a frame; it predates this work and is not
  looked into.
- Not measured at 4K since bounce, bloom and entity capture went in. The lamp street was 8 to 12 ms at 1080p with
  two games running, which says little.

### Still not done

Stage 6 (coloured shadows through glass, bent light), stage 7 (upscaling), haze in lamp light, block entities and
Create's and Sable's moving structures in the ray scene, entities in reflections, translucent lenses and held items
in bloom.

## Lava, and entity shadows without rays (30 November)

- **Lava as molten rock** (`lib/lava.glsl`, part of the look): drifting crust plates, glowing cracks, hot channels,
  gas domes that swell and burst, small bubbles, a slow pulse; all from world position and time, in the texture's own
  pixels. Far lava is drawn the same way (`far/terrain.frag` knows it by the strongest light and lava's orange; a far
  jack o'lantern can be taken for it).
- **Lava lights what is round it**: deep orange, wavering, from just over its surface. Three faults were in the way:
  a ray from a light in the lava was stopped by the underside of the lava's own surface (lava no longer stands in a
  lamp's way); a large lake used the whole list of lights near the camera (shore one block in four, open lake one in
  sixteen); and the light sat below the rim of the bank.
- **Heat shimmer** in `terrain/resolve.frag`: terrain seen across lava within about fifty blocks is drawn from a pixel
  or two to the side. Three more reads of the G-buffer for every terrain pixel while the look is on. Terrain only.
- **Without rays, entities have the game's round shadow** and the engine draws no entity shadow map. This is the cure
  for the Veil fault on that path. `integration/EntityShadows` and the two mixins that guarded it
  (`RenderTargetMixin`, `GlStateManagerMixin`) are no longer reached and should be taken out.

Not seen: the flicker and the shimmer in motion (stills only), flowing lava, the Nether, entity shadows in game with
rays off. The owner saw the lava in game and was pleased with it.
