# Traced shadows for the rest: block entities, water and glass, entities, the hand, the light in the air

Date: 2026-11-30. Open items RT5, RT2 and B2 (`docs/open-items.md`), in that order, on branch `ray-gaps`. Built,
unit-tested, every shader compiled outside the game with the compiler the game uses. **Nothing here has run on a GPU or
been seen in the game**: see "Not verified, plainly" and "To verify on the card" at the end.

Everything here runs only while traced shadows are on (the setting `tracedShadows`, and a card that can trace). With it
off no new code path is taken, no new texture is bound and every shader reads what it read before; the one shader line
that changed for both (the shadow maps' texel size, below) gives the same number for the drawn maps.

## What was built

### RT5. Block entities in the ray scene (commit a61fb0e)

- **`integration.BlockEntityCapture`**: each block entity in the loaded chunks within the entity ray reach of the camera
  (`ENTITY_RAY_REACH`, sixteen chunks, as the owner asked for entities) is put through the game's own renderer for it,
  `BlockEntityRenderDispatcher.render`, with a buffer source that writes down only the corners of its quads
  (`integration.CornerWriter`). Nothing is drawn. Going through the game's own call means the renderer's own view
  distance applies (64 blocks for the game's), so nothing casts a shadow that is not itself drawn; block entities behind
  the camera are taken too, since their shadows fall in front of it. Mods' block entities come through the same way.
- **What is left out** (`integration.ShapeKinds`), by the name of the render type a quad is drawn with, read through a
  new accessor (`mixin.RenderStateShardAccessor`, counted among the mixins the engine needs): beacon beams, the End
  portal's and gateway's surfaces (their look is approved and must not change), lightning, the dragon's rays, writing
  (signs), enchantment glint, glowing eyes, breeze wind, block cracks, shadows, leads. Everything else drawn as quads is
  kept, solid, cut-out or see-through alike. Lines are not quads and are dropped.
- **When** (`integration.CaptureSchedule`): once every game tick, and compared with the last capture byte for byte;
  given to the tracer only when they differ; and while they keep differing (a chest's lid lifting, a bell swinging),
  taken every frame, so the shadow moves as smoothly as the lid. Two equal captures in a row and it is back to once a
  tick. A paused game takes nothing. The shapes are kept relative to a point that moves only when the camera crosses
  into another 64-block cell, so standing shapes taken twice are the same bytes.
- **In the tracer**: `SunTracer.setBlockEntities`, kept apart from the entities: a structure, a bit of the mask (4) and
  a region of memory of their own (`TracedSun.Shapes`, which the entities now use too; their behaviour is as before).
  Built again only when given anew, where the entities' is built most frames. They stop the sun's, the moon's and the
  lamps' rays (the frame's rays now ask mask 7 where they asked 3), and are not mirrored or bounced (their vertices are
  positions only, as the entities' are). Up to 60,000 quads; more is logged once and the rest cast nothing.
- **Their faces count one way for lamp rays**, as the terrain's do (no "both sides" flag on their instance, which the
  entities keep): a lamp's rays start inside its own fitting and leave by the backs of its faces, so a lamp whose head a
  block entity renderer draws still gives its light. With every face counted, its own head would have stopped all of it.
  The sun's rays count every face either way.
- Block entities cast traced shadows whatever the entity shadows setting says: they are part of the world, as the
  terrain is.

### RT2. Water, glass, entities, the hand and the light shafts read the traced sun (commits 79e3b6a, 75cb303)

Two mechanisms, because these things are of two kinds.

**The late rays**, for what is on the screen but was not in the frame's depth when the frame's own rays were sent:

1. At the start of the blended pass (where the game is about to draw its translucent terrain), by when the game and
   other mods have drawn the entities and block entities, the nearest see-through surface at each pixel is drawn, depth
   only (`trace/seethrough.frag`, with `terrain/forward.vert`, leaving out what `forward.frag` leaves out and the Nether
   portal, whose look is lit by nothing). It goes into the picture the mirrored rays' water went into earlier in the
   frame, which has been read by then: no new texture.
2. `trace/late.comp` stores a start for each pixel, as `trace/depth.comp` does for the frame's rays and for its reason
   (the place is worked out by OpenGL; nothing the tracer does depends on which pixel it thinks it is at): kind 2 where
   water or glass is the nearest thing, kind 1 where something someone else drew is (the frame's depth nearer than the
   terrain's, as `foreign/light.frag` knows such a pixel; only while entities are relit), 0 elsewhere.
3. `SunTracer.traceLate` / `TracedSun.traceLate`: a second, small submission of the ray shader (mode 4) through the
   structure this frame's rays went through, into a third shared image the size of the other two, handed over and back
   as the first is. Each start sends the frame's soft sun (two rays to the sun's disc, four on an edge, the colour of
   stained glass on the way), shared now by both through one function (`sunArrives` in the shader; the frame's own rays
   are as they were). Water and glass meet everything; a start on an entity or a block entity meets the terrain and the
   moving structures alone (75cb303): its start is lifted off a surface whose way is guessed from depth, and read against
   its own shape a thing shaded itself in patches and lost the sun the relighting pass gives its far side.
4. `terrain/forward.frag` reads the answer for the nearest see-through surface (it knows which fragment that is by the
   see-through depth); `foreign/light.frag` reads it for what the game drew; both through `lib/late_rays.glsl`, which
   takes the answer with its eight neighbours of the same kind (one ray to a place on the disc a pixel is a grain along
   a soft edge) and the glass's colour. The frame's flag is `uDepthScale.w`, a number that was free.

**The sun's maps traced by rays**, for what reads the world from the sun's side and not from the screen:

1. In the same submission as the frame's rays, the ray shader (mode 8) traces the drawn shadow maps' two pictures
   again, by rays: from each texel of each map, at the map's sunward side, a ray away from the sun, and how far it went
   before it met something, as the map's depth. The views are the drawn maps' own, turned about
   (`SunTracer.sunMaps`). 1,024 texels square each. Into a buffer shared with OpenGL: bytes in order for both APIs, so
   which texel is which needs no agreeing on. What a map ray meets is what stops the sun elsewhere, but for the entities
   (it is read for the hand and for entities, which would shade themselves in it).
2. `trace/sunmap.frag`, through a new device call that writes a target's depth (`GfxDevice.drawFullscreenDepth`), puts
   each into a depth texture with the drawn maps' own bias rule (`terrain/shadow.frag`'s slope and constant, the slope
   from the neighbour on the same surface).
3. Bound in the drawn maps' place (`TerrainRenderer.sunMap`) for the light in the air (`sky/volumetric.frag`, whose code
   is unchanged), the hand (lit as the place the player stands is lit, as before, now from the traced near map), and
   for what has no late ray of its own: an entity seen through water or glass (its pixel's ray went from the water),
   and a see-through surface behind the nearest one. `lib/lighting.glsl`'s `castShadow` now takes the texel size from
   the map it reads (`textureSize`) rather than from the drawn maps' size; for the drawn maps the two are the same
   number.

Solid terrain is unchanged: it reads the frame's own rays, and the drawn maps where it has none (far terrain).

### B2. Dead entity shadow map code (commit f2c6bd4)

Checked unused first: nothing has called `beginEntityShadows` since `EntityShadows` went, so the map was never made ready,
`entityMapRead()` was always false, `uEntityShadow.x` always 0 and `entityShadow()` never ran; `AetherisClient` only
ever told the renderer `setEntityShadows(false)`. Taken out: the map, its target and size and reach, the record and the
five calls, its place in the shadow-map loop, its bindings in the lighting and blended passes, its numbers in the frame
block; `uEntityShadows` and `entityShadow()` and `entityShadowsFall` in `lib/lighting.glsl`, `terrain/forward.frag`,
`terrain/resolve.frag` and `foreign/light.frag`; the call in `AetherisClient`; the test in `RendererFrameTest`. Stale
comments about the map in `sky/volumetric.frag` and `AetherisClient` were put right; the one near the top of
`terrain/SunTracer.java` was rewritten with RT2. `RenderTargetMixin` stays. The frame block's member that held the
map's view stays, renamed `uUnused`, so that every member after it keeps its place (TerrainRenderer writes them by
number, and two other branches are adding to the block's end); `uEntityShadow` keeps its name for its traced flags.

## Decisions, and what they cost

The budget is 5 ms a frame at 3840 by 2160 on the RTX 5090. Nothing below is measured: the figures are worked out, the
ray rate from phase 07's measurement (about eight million sun rays at 4K for about 0.3 ms).

| What | GPU, native 4K | Memory | CPU |
|---|---|---|---|
| Block entities | one fast build when they change, at most 60,000 quads | about 9 MB of corners over the three frames in flight, plus the structure and its scratch | the game's renderer once per block entity in reach, once a game tick (every frame while one moves); the chunks within 16 of the camera walked for them then |
| Late rays | two full-frame passes of memory traffic (starts, answers), about 0.1 ms; the blended terrain drawn once more, depth only; rays only on water, glass and what the game drew: a lake over 40% of the screen is some 7.6 million rays, about 0.3 ms | one more RGBA32F image at the padded render size: 142 MB at native 4K, 63 MB at 4K with DLSS at quality mode | a second hand-over between the APIs, measured before at about 0.07 ms a round trip |
| Sun's maps | 2.1 million rays from the sun's side, about 0.1 ms; two depth fills, negligible | 8 MB shared buffer, 8 MB of depth textures | none to speak of |

So about 0.3 to 0.6 ms more in a view full of water and creatures at native 4K, less with DLSS (the late rays scale with
the render size; the maps do not). The drawn shadow maps are still drawn (RT1): with this, everything but far terrain
and the frame's fallback can read traced answers, so RT1 can now leave most of their cost out.

Why these and not others:

- **Per-pixel rays for water, glass and entities, maps only where there is no screen.** Reading the traced maps
  everywhere would have been one mechanism, but a map 1,024 texels across is coarser than the drawn 4,096 ones, and a
  lake's shadows would have had a map's fixed soft edge beside ground whose edges are the sun's disc. Making the maps as
  fine as the drawn ones is some 33 million rays a frame. Late rays cost only where there is water or a creature.
- **One start a pixel.** An entity behind water or glass (a fish seen from above) has no late ray of its own; giving it
  one needed a second start in each pixel, and twice the image (283 MB at native 4K). It reads the traced maps instead.
- **The light in the air from maps, not from rays marched along each line of sight.** The shafts' 18 steps at half the
  frame's size would be some 25 million rays at 4K, about 1 ms; the maps are 2 million, and `sky/volumetric.frag` is
  untouched.
- **The maps through a buffer.** Since phase 09 (S6) the two APIs lay shared images out alike, but nothing in the project
  depends on that, and a buffer is bytes in order for both whatever the driver does.
- **Late rays from what the game drew meet the terrain alone** (see above). The cost: a creature under a chest's
  shadow, or one in another's, is not shaded by it.

## Tests

`./gradlew test`: 489 tests, 0 failures, 2 skipped (the far store's and far serving's measurements, run only on
request): 481 before this work, nine added, the entity map's one taken out. After `main` was merged in (the tracer
tests, motion blur, automatic exposure; commit 7ba13c1): 594 tests, 0 failures, 2 skipped.

- `BlockEntityShapesTest` (3): which render types cast shadows and which do not; corners written four to a quad, cut off
  at the limit, a part quad not counted; when shapes are taken again and given anew (each tick, every frame while they
  change, fewer or none counting as a change, forgetting).
- `TracedFrameTest` (6), the renderer with a tracer that records what it is asked: the late rays are sent after the
  frame's rays, from starts stored in the tracer's image, after the see-through depth is drawn, and read by the relight
  and the blended pass with the see-through depth; the shaders are told so; the sun's maps are asked with views that
  undo the drawn maps' (checked by multiplying back to the identity), made into two depth textures, and read in the drawn
  maps' place by the light in the air, the relight, the blended pass and the hand, while solid terrain keeps the drawn
  maps; a frame whose rays found nothing sends no late rays and reads the drawn maps; late rays that bring nothing back
  are not read; with nothing relit and no water in view none are sent; without a tracer none of it happens.
- `RendererFrameTest` (17): the entity map test went with the map; the rest pass unchanged, among them the counts of the
  blended pass without a tracer.
- **Shaders.** The unit tests cannot load the shader compiler's native library (another class loader in the test
  environment has LWJGL's), so the ray shader and every OpenGL program, with their variants, were compiled outside the
  game with shaderc 3.3.3 (LWJGL's, as the game has it): the ray shader for Vulkan 1.2, the rest for OpenGL 4.5. All
  compile, the new ones and the changed ones among them. Since the merge the unit tests can load the compiler
  (`testing.TestNatives`, from main), and `TraceShaderTest` compiles the ray shader and checks its bindings against
  `TracedSun.BINDINGS` (now with the late image and the maps' two buffers) and its push constants; three tests were added
  there: `trace/late.comp` and `trace/seethrough.frag` compile with the bindings the renderer gives, `trace/sunmap.frag`
  compiles reading one storage buffer, and the modes, masks, the maps' strides and the late answer's packing agree
  between the shader, `lib/late_rays.glsl` and the Java side. `EntityCaptureTest` reads the shapes' limit by its new
  name (`MOST_SHAPE_QUADS`).

## Risks

- **A block entity renderer that does something besides drawing.** It is called a second time a tick: one that moves its
  animation along when drawn, writes to the game's own buffers instead of the ones it is given, or casts what it is given
  to the game's own buffer class, would misbehave or throw. A throw switches block entity capture off for the session
  with a line in the log; writing to the game's own buffers would put stray shapes on the screen. The entities' capture
  has had the same exposure since phase 08 without a report.
- **Winding of block entities' faces** for lamp rays is taken to be the game's (outwards). A part drawn mirrored lets
  lamp light through it from outside.
- **The late hand-over** waits OpenGL for Vulkan a second time a frame; the GPU idles for the hand-over's length.
- **The see-through depth and the blended pass must agree on depth to the bit or nearly**: the same vertex shader and
  data, compared as distance with a tolerance. Two see-through surfaces closer than about 2 mm plus 0.05% of their
  distance would both take the nearer one's answer.
- **The traced maps' bias** copies the drawn maps' rule, measured per texel at a quarter of their resolution; acne or
  light leaking on the hand or in the shafts is possible and would show there first.
- Create's kinetic block entities draw nothing through their renderer while Flywheel draws them, so they cast no
  traced shadow from here; that is RT6's. Sable and Veil are untouched by this.

## Debt

- The late answers are steadied over nine pixels, not over time as the frame's sun is (`trace/denoise.frag`): soft
  shadow edges on water and creatures may crawl a little in motion.
- An entity seen through water or glass, and a see-through surface behind the nearest one, read the traced maps (coarser)
  and not rays of their own.
- Lamp shadows on water, glass and entities still come from the light sources' shadow pictures, as before: RT2 was the
  sun's.
- Block entities are not mirrored or bounced (as entities, RT7), nor in the far tiles (FG3).
- 60,000 quads at most for block entities; a large storage room of chests within 64 blocks is about 3,000 chests.
- The frame block carries an unused matrix (`uUnused`), 64 bytes, until it is next laid out afresh.
- The drawn shadow maps are still drawn at full cost (RT1); now they are needed only by far terrain and as a fallback.

## Not verified, plainly

- **Nothing has run on a GPU.** Not the block entity capture in a real world, not the late submission and its
  hand-over, not the maps, not one picture. The synchronisation (a second binary-semaphore round trip on the same pair,
  the late fence per frame in flight, the barrier at the start of the late commands) is reasoned, not seen.
- The game's API calls (`BlockEntityRenderDispatcher.render`, `getRenderer`, `ClientChunkCache.getChunk(x, z,
  ChunkStatus.FULL, false)`, `LevelChunk.getBlockEntities`, `RenderStateShard.name`, `RenderType.mode`) were checked
  against the decompiled 1.21.1 NeoForge sources and compile; their behaviour in the game was not watched.
- Which render types mods use for their block entities was not looked at; a mod's light-giving or glowing parts drawn
  under a name not in the list will cast shadows.
- No cost was measured; the table above is worked out.
- How chests, beds, banners and signs look relit with traced sun was not seen; nor water, glass, creatures, the hand,
  or the shafts.

## To verify on the card

1. Start the game with traced shadows on: the log says "Traced shadows are on" and nothing about late rays, the sun's
   maps or block entities failing. Switch traced shadows off and on twice: no error, no leak warning at close.
2. **Block entities**, morning sun (`time set 1000`): a row of chests, a sign on a post and one on a wall, a bed, a
   banner, a bell, a lectern. Each casts a shadow of its shape on the ground and walls. Open a chest: the lid's shadow
   follows the lid smoothly; close it. Break a chest: its shadow goes at once. Place one: its shadow comes within a tick.
3. Turn away from a chest that stands between you and the sun's shadow side: its shadow in front of you stays.
4. A beacon: the beam casts no shadow. A stronghold's End portal: as before. Signs: the writing casts nothing odd.
5. **Lamps**: at night, a lamp beside a chest throws the chest's shadow. The owner's lamps, especially any whose head is
   drawn by a block entity renderer: they still light what is round them.
6. **Water**: a tree beside a lake at noon and in the evening. Its shadow runs on across the shoreline onto the water
   with the same softness. Stand in shallow water: the player's shadow on the water. A stained-glass roof over a pool:
   the water's light is coloured.
7. **Glass**: stained glass in sun and in a tree's shadow; ice.
8. **Creatures**: a sheep under a tree (dappled), one in a house (in shade), one in open sun (lit), one walking from
   sun to shade. No patches or speckles on them. A fish in water seen from above, and a creature behind a glass window:
   lit sensibly (these read the traced maps).
9. **The hand**: walk from open sun into a tree's shade and into a cave: the hand darkens and lightens with you. A held
   torch still glows.
10. **Light in the air**: shafts through leaves in the morning, as before; shafts past a chest or a sign; under a
    Create contraption if one is to hand.
11. **Rays off** (`tracedShadows false`): the picture exactly as before this branch, water, creatures, hand and shafts.
    A still from the same place before and after is the check.
12. Frame time at 3840 by 2160, native and with DLSS at quality mode, over a lake with creatures, with traced shadows on,
    against main before this branch. The tracer's statistics line (`-Daetheris.devScreenshots`) for the CPU figures.
13. Resize the window and change the render scale with traced shadows on: no error (the late image is remade with the
    others).
14. Debug layer 9 (the sun's arrival) still shows the terrain's traced sun.
