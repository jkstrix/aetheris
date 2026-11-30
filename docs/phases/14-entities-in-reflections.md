# Creatures, the player, block entities and Create's parts in traced reflections (RT7); glowing eyes by day (RT13)

Date: 2026-11-30. Open items RT7 of `docs/open-items.md` ("the reflection ray uses mask `0x01`, terrain only") and RT13
("glowing eyes by day: switched off where the place is bright"), the second half of this note. Built on branch
`rt-reflections`. Unit-tested, the ray shader compiled in the tests with the compiler the game uses. **Nothing here
has run on a graphics card or been seen in the game**: see "Not verified, plainly" and "To verify on the card".

Everything here rides on Traced Reflections (`tracedReflections`, with `reflections`): it is reached only while a tracer
is running. With rays off nothing of it runs and nothing reads it; the look is as it was.

## What was built

| Part | Where | What it does |
|---|---|---|
| How a quad looks | `terrain/ShapeLooks.java` | Two words a quad beside the bare corners: its colour (a byte each of red, green, blue) with the light it is drawn in (block and sky light, four bits each, in the top byte); and which way it faces (octahedral, sixteen bits a number, the engine's `packNormal`) |
| The capture's writer | `integration/ShapeWriter.java` (in place of `CornerWriter`) | Each render type a renderer asks for gets a lane of its own, which gathers a quad's four corners with their texture places, colours and light and writes the quad down whole: corners as before, and its look. The colour is the mean of the part of the texture the quad shows, times the mean of its corners' colours (a sheep's dye, leather armour's colour, a banner's patterns come through the vertex colour); the light the most of its corners'; the facing across its diagonals |
| Texture means | `integration/TextureMeans.java` | A texture kept as running sums (a summed-area table) of colour times alpha, and of alpha, no larger than 256 texels a side: the mean colour of any rectangle, holes left out, and how much of it is covered, in four lookups a channel |
| Textures read | `integration/TextureLooks.java`, mixins `CompositeRenderTypeAccessor`, `CompositeStateAccessor`, `TextureStateShardAccessor` | Which texture a render type binds (the game's own `cutoutTexture()` question, reached through three accessors), and that texture read back from the GPU once (`GfxDevice.readTexture`), at most two new textures a frame; an atlas at the level nearest 256 texels a side (the block atlas, halved by the game, is read four times smaller); checked once a second for being made anew (a skin arriving); forgotten at a resource reload (a listener on `RegisterClientReloadListenersEvent`) |
| Entities | `integration/EntityCapture.java` | Through the writer. Given to the tracer with their looks; and now also when entity shadows are off but traced reflections are on, in a bit of the mask of their own (`MASK_MIRRORED_ONLY`, 16) that only mirrored rays ask for, so they are seen and cast nothing. Spectators are left out (the game draws them to other spectators as a floating head) |
| Block entities | `integration/BlockEntityCapture.java`, `CaptureSchedule.java` | Through the writer, with their looks; a change in looks alone (a texture read since, a banner dyed) counts as a change; a capture with a texture not yet read is taken again the next frame |
| Create's and Flywheel's parts | `assets/aetheris/flywheel/gbuffer.vert`, `terrain/CapturedShapes.java`, `ShapeCapture.java` | The vertex shader that writes down where each vertex ended up now writes how it looks in the fourth word, which was unused: the material's texture at level 4 (a sprite's mean, or near it) times the vertex colour, and Flywheel's light. A quad's look is the mean of its corners' colours, the most of their light and the way its corners face |
| The tracer | `gfx/vk/TracedSun.java` (`Shapes`, the ray shader's `nearest` and `meet`) | Each set of shapes keeps its looks beside its corners and copies them every frame into that frame's region of a buffer read by address; its table entry, all nothing before, says where (`shapeEntry`, marked `SHAPE_ENTRY` in the word a structure has its kinds in). Mirrored rays ask for everything (`MASK_MIRRORED`, 0x1F); a ray that meets a shape reads its quad's look, which is lit as a terrain hit is: by the sun with a shadow ray, by the sky and the lamps as far as its light levels say. Bounced light still meets the terrain alone |
| Settings | none new | Rides on Traced Reflections. Entities seen in mirrors with Entity Shadows off is a consequence of that setting, not one of its own |

### The player in the first person

Already in the capture, and now in reflections. The game leaves the camera's entity out of what it draws in the first
person (`LevelRenderer.renderLevel`, checked in the decompiled 1.21.1 source: `entity != camera.getEntity() ||
camera.isDetached() || ...`), but `EntityCapture` puts every entity through `EntityRenderDispatcher.render` itself, and
the player's renderer draws the whole model when asked (`PlayerRenderer.setModelProperties` hides parts only for a
spectator). So the local player has cast its traced shadow since phase 08, and is now seen in water under it, in a
polished floor and in glass, with what it holds in its hands (the third-person item layer is part of the model).

### Moving structures (Sable's sub-levels, Create's contraptions)

Confirmed from the code, not changed: they are built by the same path as sections (`build`, `Held.meshAddress`,
`holedFirst`, `kinds`), placed with `MASK_TERRAIN` and a table entry of a structure's kind, so a mirrored ray meets them
and reads their vertices and the block atlas as it does the terrain's, the normal turned by the instance's matrix. A
contraption is in the ray scene twice (the engine's mesh, and Flywheel's drawing of it read back as parts; or, with
Flywheel's backend off, its entity's quads): where a ray meets a shape, a second query for the terrain alone to two
centimetres past it is asked, and the terrain wins, its own texels being the better look. That also settles a creature's
sole on the ground and a chest's base on a floor.

### The screen's reflections beside them

`lib/reflection.glsl` is unchanged, and so is the order (`terrain/resolve.frag`, `terrain/forward.frag`): where the
traced ray met something (alpha 1) that is what is mirrored, and now a creature in the way is what it meets; where it
went off into the sky (alpha 0) the screen is searched and the stand-in sky fills in, as before. Before this, a creature
in a mirror was there only by the accident of the screen search finding the terrain behind it and reading the creature's
colour from the last frame's picture; now it is found by the ray, from any angle, off the screen too (the player in the
first person is never on the screen).

## Decisions, and what they cost

The budget: 200 frames a second at 3840 by 2160 on the RTX 5090 (5 ms a frame); captures run on the CPU each frame
something in reach moves.

**A colour a quad, not texels.** The other way was a texture place a quad and an atlas of every entity texture built on
the GPU. Rejected: the textures are many and change (skins arrive, banners are composited, mods make their own), the
atlas would need packing and updating across two APIs, and what it buys is detail a reflection rarely shows: water's
ripples move the picture by several pixels, glass mirrors a few per cent, and an entity's quads are small (a cube's face
of a model is four to eight texels a side, a mean of which is what a mirror a few blocks off resolves anyway). The quads
of the terrain and moving structures keep their texels. What is lost: a creature's large faces are one colour each (a
cow's flank is the mean of its patches), and per-texel holes (see "Debt").

**Quads that are mostly holes are left out**, for shadows as well as mirrors: less than a quarter covered where the
texture shows. A player's outer skin layer where the skin has nothing (most skins' hat and jacket), the transparent
parts of an item's flat face, the outer shell of an overlay a mod draws. They cast a box of shadow before this; they
cast nothing now. Kept whole until their texture is read.

**Layers set apart.** A villager's clothes, a horse's markings, a banner's patterns are the same quads drawn again over
the model. A ray meets the one or the other at random on quads that lie on each other, a speckle in the mirror. Each
further render type a thing is drawn with is moved out a millimetre (`ShapeWriter.LAYER_STEP`, about thirty times the
float step at 256 blocks), so the last drawn, the one seen in the game, is met. A millimetre of shadow nobody sees.

**Lanes.** A writer per render type fixes a fault found on the way: an enchanted item, or armour with a glint, is drawn
through one consumer that passes every corner to the glint's buffer and the item's own; both were the one writer, so
every corner went down twice and the item's quads were nothing: enchanted items and armour cast no traced shadow. The
glint, glowing eyes (the head drawn again) and a charged creeper's swirl are now left out by name for entities as for
block entities (`ShapeKinds`, which also leaves out NeoForge's own text now).

| What | CPU | GPU | Memory |
|---|---|---|---|
| Writing a quad and its look | 63 ns a quad, measured (60,000 quads in 3.8 ms, warm, one thread); some 45 ns more than the corners alone. A view with twenty creatures (about 2,000 quads) is about 0.13 ms a capture; the capture runs when something in reach moves, and its cost was the renderers' before this | none | the writers: 60,000 quads × 56 bytes for each of the two captures, 6.7 MB |
| Reading a texture | once each: the GPU wait for `glGetTextureImage` (not measured, about a millisecond), and the table (measured 0.5 ms for 64 × 64 cold; a 256-square atlas level about 8 ms cold). Two new textures a frame at most | none | about 67 KB a 64 × 64 texture, 1 MB a 256-square one; a world's entity textures some 5 MB |
| Looks to the tracer | a copy of 8 bytes a quad a frame per set (16 KB for 2,000 quads; 480 KB at the most) | none | 1.44 MB of host-visible buffer per set (three frames), and 480 KB of scratch: 5.8 MB for the three sets |
| Mirrored rays | none | the rays now traverse the shapes' three small structures as well; a ray that meets a shape asks a second, short query (two centimetres) for the terrain. Only on mirroring pixels, and of those only the few that meet a creature or a block entity. Not measured | none |

## Tests

`./gradlew test`: 654 tests, 0 failures, 2 skipped (the far store's measurements, on request only).

- `ShapeWriterTest` (7, new): a quad's colour is its texture's mean where it shows it times its vertices' colour, in the
  light it is drawn in, facing the way it is wound; the last corner's colour and light count though set after it; a
  mostly-holes quad left out once the texture is known, kept grey and the capture flagged to be taken again until then,
  and a see-through vertex colour counting; a render type whose texture cannot be known is grey, one with none its
  vertices' colour; corners written to two lanes in turn stay in their quads; each further layer a step out, counted
  afresh for each thing; the limit.
- `TextureMeansTest` (5, new): quarters and the whole; transparent texels give no colour, only less cover; a rectangle
  smaller than a texel, past an edge, or given no number; a texture four times the most a side and an odd one averaged
  down keep their means; the grey and white for unread and untextured.
- `ShapeLooksTest` (3, new): the colour and light word, kept to range; every direction back within a thousandth; the
  two words in the order of the quads.
- `CapturedShapesTest` (+1): a quad's and a triangle's looks from their vertices' words (mean colour, most light, facing).
- `TracedSunTest` (+1, one renamed): a set of shapes' entry, read back as the shader reads it, with the looks' address in
  both halves and the mark where no structure's kinds reach; the old "an entity's entry is all zero" is now "an entry of
  nothing is all zero whatever was there before", which is what it tests.
- `TraceShaderTest` (+3): mirrored rays ask for every bit, the mirrors-only bit is in no shadow ray's mask, bounced light
  asks for the terrain; the shader's `SHAPE` is `SHAPE_ENTRY`; the shader takes a look apart as `ShapeLooks` puts it
  together (the stride of `Looks`, two words a quad, the colour's bytes, the light's places as the terrain's marks have
  them, the facing through the same `unpackNormal`, checked against the packing for directions above and below); the
  Flywheel vertex shader writes four words a vertex in the layout `CapturedShapes` reads (as text: Flywheel's compiler puts
  it together and it cannot be compiled here).
- `EntityCaptureTest` (rewritten where it read the old writer's fields): every kind of quads in a lane of its own, the
  same each time; lines, strips, text, the glint, glowing eyes and a charged creeper's swirl kept out; an enchanted item's
  quad written once, whole, through the game's own `VertexMultiConsumer`; a model's quad's look (grey here: no textures
  can be read in the tests; full light; facing turned with the pose); the limit and a cut-off quad; the looks' buffer.
- `BlockEntityShapesTest` (the corner test moved onto the writer, +1): a change in looks alone is a change; an unread
  texture has the capture taken again the next frame; NeoForge's text kept out.

## Risks

- **The texture's mean is not the drawn colour for every renderer.** A renderer that tints in its shader (a mod's own
  shader) or draws with a texture its render type does not name is mirrored in the texture's colour, or grey.
- **Readback stalls.** The first sight of each texture waits for the GPU; entering a world with thirty kinds of
  creature costs thirty such waits over fifteen frames.
- **A texture changed in place** with the same size and name on the GPU (a mod's dynamic texture) keeps its old means
  until resources are loaded again.
- **Flywheel's vertex shader reads `flw_diffuseTex`**, declared again in it: if a Flywheel material's own vertex source
  declares it too, the program fails to compile, which is caught, and Flywheel draws with its own backend (so Create's
  machines are relit as before and their parts cast no traced shadow) until the next resource reload.
- **Layers moved out a millimetre** along the way they face: a model drawn mirrored (a negative scale) moves its layers
  in, and its first layer is then met.
- **Quads left out as holes** change shadows too: a dropped item's flat face casts only its edges' shadow now, a fair
  outline of a sword; an armour piece whose texture is mostly holes over a face casts less.

## Debt

- One colour a quad: a creature's large faces lose their patterns; an item's face is its mean colour, not its picture.
- A quad more than a quarter covered is solid all over in the mirror (a leaf-like cut-out on a creature).
- Shapes are not in bounced light.
- Glowing parts of creatures are not glowing in mirrors: their quads are lit like the rest (a glow squid's are lit as by
  block light 15, which is near it).

## Not verified, plainly

- **Nothing has run on a GPU.** Not one reflection of a creature has been seen; whether the colours look right, whether
  layers speckle, whether the player is where the mirror expects.
- The mixins (`CompositeRenderTypeAccessor` into the game's private `RenderType$CompositeRenderType`,
  `CompositeStateAccessor`, `TextureStateShardAccessor`) were checked against the decompiled 1.21.1 NeoForge source
  (`state`, `textureState`, `cutoutTexture()`) and compile; in the unit tests' launcher Mixin refuses them (it does not
  apply them there), which the code takes as "no texture known". Whether they apply in the game is for the log: the
  engine refuses to switch on and names them if not.
- `GfxDevice.readTexture` on the game's textures (imported by name): sizes, the atlas's mip levels, a skin before it
  has arrived. Reasoned from `TextureAtlas.mipLevel`, `AbstractTexture.getId`, `TextureManager.getTexture(location,
  default)`.
- Flywheel's vertex shader as changed: not compiled (Flywheel's compiler puts it together). `packUnorm4x8`,
  `floatBitsToUint` and `textureLod` in a vertex shader need GLSL 4.0 or more; the backend already refuses a context
  under 4.30.
- No cost was measured on the card. The CPU figure is from a timing run of the writer outside the game.

## To verify on the card

With traced shadows and Traced Reflections on, at 3840 by 2160:

1. Start, join the test world: no error; the log has no "could not be given to the ray tracer"; the engine switches
   on (so the three new accessors applied).
2. **Creatures in water**: a cow, a sheep (dyed), a villager (with a profession), a horse with markings, standing at the
   edge of still water, morning sun. Each is seen in the water below it, upside down, in its colours, its sunlit side
   brighter; the villager's clothes, not its bare body, and no speckle between them; the sheep in its dye.
3. **The player in the first person**: stand at the edge of a still pool and look down and out across it: your own body
   and head are seen in the water; on a polished floor (a smooth block with low roughness), look down at your feet.
   Hold a sword and a torch: both in the reflection. F5 and back: no doubled player.
4. **Block entities**: a chest, a sign, a banner with patterns, a bed beside water and in front of glass: seen in both,
   in their colours; open the chest: the lid moves in the mirror.
5. **Create**: a turning cog, a shaft and a windmill's sails beside water: seen, turning (a frame or two behind), in
   their materials' colours. A contraption (bearing) beside water: the blocks in their own texels, no speckle with a
   grey or flat copy of them.
6. **An airship** (Sable) over water: seen in it, in its own texels, as before this branch.
7. **Entity Shadows off**, Traced Reflections on: creatures cast the game's round shadow and no traced shadow, and are
   still seen in the water. Then Traced Reflections off: creatures gone from the water's traced reflection (the screen
   search may still show them where it finds them, as before).
8. **Rays off**: the picture as before this branch.
9. **Shadows changed**: a dropped sword, and a player whose skin has a mostly empty hat layer, in the sun: the sword's
   shadow its outline, the head's shadow the head's size. An enchanted sword dropped: it casts a shadow (it cast none).
10. **Night**: a creature under a lamp beside water: lit warm in the reflection; one in the dark: dark.
11. **Frame time** over a lake with twenty creatures, against main before this branch; the tracer's statistics line.
    Enter a world with many kinds of creature: note any hitch in the first second (textures being read).
12. Change resource pack: creatures' reflections take the new textures' colours within a few frames.

## After the merge of main (light bent through glass, the tracer's structures)

Main brought `meetThroughGlass` (rt-glass: mirrored and bounced rays traced on, bent, through glass) and instances placed
shapes first at the limit (the structures branch). Reconciled: `meetThroughGlass` takes the mask its caller gives and
passes it to both its meetings, before the glass and beyond it, so mirrored rays still meet creatures, block entities and
parts (`MASK_MIRRORED`) and bounced light the terrain alone; the glass faces between are looked for among the terrain, as
the glass is terrain, and a creature or block entity met before the first glass face is what is seen (it was passed by
before, the faces being looked for among the terrain only). `TraceShaderTest` checks both meetings are given the mask.
The shapes' looks and table entries go with the shapes' instances wherever they are placed. 687 tests, 0 failures, 2
skipped, after the merge.

# Glowing eyes by day (RT13)

## Why the relighting took them away

The game draws glowing eyes (a spider's, an enderman's, a phantom's: the render type `eyes`) as the creature's head drawn
again with a texture that is clear but for the eyes, added to the picture (blending one and one) by a shader that takes no
light texture (`rendertype_eyes.fsh`, read in the game's jar). A breeze's eyes and a warden's glowing parts
(`entity_translucent_emissive`) likewise take none. So they never carried the engine's mark of full brightness, which
rides in the light texture's alpha (`mixin.LightTextureMixin`); and the additive blending added their alpha to the
head's, which was whole already. `foreign/light.frag` could know them only by brightness: "drawn far brighter than the
light of the place could show", which it switched off as the place's light rose (`1.0 - smoothstep(0.35, 0.6, could)`),
because in a bright place it tells nothing. By day they were relit as any pixel of the creature (put back into its
light) and given no bloom. The drowned's eyes and mouth (`integration/DrownedGlow`, added this morning) are drawn as eyes
too, and fared the same; and its layer added its whole colour on top of the lit skin, so by day they were twice their
colour, near white. Glow squids are drawn in block light 15 by the game, which is not the full-brightness corner of the
light texture unless the sky light is 15 too: not marked, and by day not told apart.

## What was built

| Part | Where | What it does |
|---|---|---|
| The glow mark | `integration/GlowMarks.java`, `mixin/RenderStateShardMixin.java`, `GfxDevice.blendConstant` | When a render type of the game's glowing kinds has set the game's state up to draw (`eyes` blending additively, `entity_translucent_emissive` blending by alpha; checked by its transparency's name through `CompositeStateAccessor`), its blending is changed in the alpha only: the frame's alpha becomes the texel's alpha times a constant (the blend colour's alpha, 230 of 255) plus the frame's own times what is clear of the texel. The colour is blended exactly as the game blends it. The blend colour goes back to nothing when the render type is cleared. Only while the engine draws and Entity Lighting is on |
| Reading it | `shaders/foreign/light.frag` | A mark from 227 to 236 is the glow mark: the pixel is left as it was drawn (seen through the water under water, as the creature is), and given to bloom 0.8 in the dark, 0.35 where the place is bright (the thresholds the old rule used). A texel partly clear leaves a value above the mark, which falls in the full-brightness range (237 to 252) and glows by that. The old rule by brightness stays, for what a mod draws its own way |
| Glow layers | `integration/GlowLayer.java` (new), `DrownedGlow.java` (now one), `GlowSquidGlow.java` (new) | A layer drawn as eyes, with a texture made from the creature's own: its glowing texels opaque and everything else clear (it was opaque black, which would have taken the mark over the whole head). What it adds is the glowing texels' colour times how far the light the creature is drawn in falls short of full (the game's light texture there, read through `LightTextureAccessor`): a glowing texel is its own colour in any light, and never twice it. The glow squid's layer marks its spots and stripes (green of 150 and more) and adds nothing to them, the squid being drawn bright already; it goes dark with the squid when hurt and brightens with it over ten ticks |

### Bloom by day and by night

What is marked glowing is spread by bloom as `frame colour × glows` (`bloom/bright.frag`, unchanged). A lamp's lens is
spread at up to 1. Eyes are 0.8 in the dark, as the old rule had them, and 0.35 in a bright place: the same glow is a
smaller part of a bright scene, and spread at a lamp's strength by day it would blur into the face. A vanilla spider's
eye by day is as the game draws it, the head's lit colour with the eye's red added: as bright as in the game, with a
soft rim of bloom.

## Tests

New: `GlowMarksTest` (6): which render types are marked, and only with the game's own blending; the mark against
light.frag's two ranges (read from the shader's text: the mark inside the glow range, the game's 239 and Flywheel's 251
outside it, the two ranges meeting), and for every texel alpha over a head drawn in any light or at full brightness, what
blending leaves is read as glowing by one mark or the other from a fifth covered up, and nothing there leaves the head
unmarked; light.frag compiles for OpenGL with shaderc, with the mark read and in its copying fallback; a glow layer's
colour (by night nearly all its colour, by day nothing added but marked, a squid brightening half of each); a glow
texture's texels (the drowned's eye opaque, its skin clear); the glow squid's spots and stripes glow and its body does
not, with the colours of the game's texture. `UnderwaterGlowTest` passes unchanged.

## Risks

- **Veil.** With Veil drawing entities into framebuffers of its own, whether the frame's alpha survives to the
  relighting is as it is for the full-brightness mark: not looked at here.
- **The blend colour** is OpenGL's one constant; nothing in the game, Flywheel or the engine was found using it. A mod
  that blends with the constant colour without setting it would see 230 of 255 in its alpha while an eyes type is being
  drawn (set and put back around each such draw only).
- **A mod's render type named `eyes`** blending additively is marked too, as it should be; one blending otherwise is
  left alone and glows only in the dark, as before.
- **A pixel kept as drawn** is the game's lighting of the head under the eye as well as the eye: in a traced shadow by
  day a spider's eye keeps the head's sunlit colour under it, a pixel or two.

## Not verified, plainly (RT13)

- Nothing has run in the game. The mixin into `RenderStateShard.setupRenderState`/`clearRenderState` (the render type's
  own call, after its pieces of state are set up: `RenderType.draw` in the decompiled 1.21.1 source) and
  `RenderSystem.blendFuncSeparate` with `CONSTANT_ALPHA` were checked against the decompiled sources and compile.
- That the game's eye textures are clear but for the eyes was read from the game's own files (spider, enderman: a
  palette whose black is fully transparent; phantom: clear black but for four texels).
- The light texture's layout (block light across, sky light down) is read from `LightTexture.updateLightTexture`.

## To verify on the card (RT13)

With the engine on and Entity Lighting on:

1. **Spiders, endermen, a phantom** at noon in open sun, in a shadow by day, at dusk and at night: the eyes read as
   glowing in each, a soft bloom by day and a stronger one at night; never white blobs.
2. **The drowned**, by day in shallow sunlit water and at night in deep water: eyes and mouth glow in their own blue-green
   by day (not near white), at night as before; far off in the murk they fade with the creature.
3. **Glow squids** by day in sunlit water: the pale spots and stripes glow, the dark body is relit as any creature; hit
   one: it goes dark and its glow comes back over half a second.
4. **A breeze** (trial chambers) and **a warden** if to hand: their eyes, and the warden's heart and spots, glow.
5. **Entity Lighting off**, and the engine off (F10): the creatures as the game draws them (the drowned's and glow
   squid's layers are not drawn; nothing is marked).
6. **With Veil**: the same checks with Veil installed.
