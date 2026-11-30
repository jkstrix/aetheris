# What putting entities into the ray scene costs, and what was done about it (RT22)

Date: 2026-11-30. Open item RT22 of `docs/open-items.md`. Branch `opt-b`. Unit-tested and measured outside the game; **not
run on the card**: see "Measured and reasoned" and "To check on the card".

Everything here runs only while traced shadows are on (a tracer exists) and, for entities, while Entity Shadows or Traced
Reflections asks for them. With rays off none of it runs. What the tracer is given is meant to be what it was given
before, byte for byte, but for the cases named under "What is not the same".

## Where the time went

The card said two things. The first measurement (six creatures by a pool, about 0.4 ms of world pass more than before
RT7) was one noisy sample each. The whole-frame report (`diag/WholeFrame`, merged to main as 0c12fb5) then put "engine:
entities into the ray scene" at 0.9 to 1.3 ms of CPU a frame over the lake and in the street, with hardly an entity in
view, and "engine: block entities into the ray scene" at 0.33 ms in the street of lights. So the cost is paid
everywhere, not by the six creatures. Reading the code, in order of size:

1. **Every entity in reach drawn again whenever any one of them changed** (`EntityCapture.update`). The reach is a ball
   of 256 blocks: every squid and fish in the lake, every bat and monster in the caves under it, the player. Any one of
   them moving between two frames (and something always is: a fish swims, the player's own mark changes every tick) had
   all of them put through the game's entity renderers again. This was so before RT7 too, with Entity Shadows on; RT7
   made it run with Entity Shadows off as well (for mirrors).
2. **A texture not yet known had both captures taken every frame, for good.** Until a texture is read back its quads
   are grey and the capture was "taken again the next frame". The texture is looked up with
   `TextureManager.getTexture(location, null)`, which only finds what the game has loaded, and the game loads an entity's
   texture the first time it draws one on the screen. A creature in reach that has never been on the screen (a bat in a
   cave under the lake, a squid behind the camera; a skull block entity nobody has looked at) therefore kept its capture
   being taken every frame until it was seen, with everything else in reach drawn again with it. For block entities the
   same flag forced the capture every frame instead of once a tick. (Reasoned from the code, checked against the
   decompiled `TextureManager`; how often it happens in the owner's worlds is not known.)
3. **What writing a quad down costs** (`ShapeWriter`). The game's models give each corner in one call; the writer's lanes
   did not take it so, and the game's default made six interface calls of it per corner, each to a call site the game
   also uses for its own buffers. A normal given through a pose was turned and made of length one, to be dropped.
4. **Asking the GPU a texture's size once a second** for every texture read (`TextureLooks.means` through
   `GfxDevice.importTexture`: `glIsTexture` and four `glGetTextureLevelParameteri`). Each such query makes the CPU wait for
   the driver to catch up. A handful of textures is a handful of waits a second: spikes in the smoothed figure, not a
   steady cost. (Reasoned; not measurable outside the game.)
5. **Flywheel's parts' looks** (`CapturedShapes.assemble`): each quad's look read its corners back out of the buffer they
   had just been put in. Measured at about four times the corners alone.
6. Not the cause: the copy of the looks to the tracer (`TracedSun.Shapes.shareLooks`, 8 bytes a quad, a few kilobytes);
   the map from render type to texture (one identity lookup, now one for lane and texture together); the capture is not
   done twice (one capture serves shadows and mirrors, the mask says which).

The block entities' 0.33 ms in the street is a different thing: about 225 block entities (150 lamps, 75 signs) drawn
again once every tick and compared (`CaptureSchedule`), which averages to that. See "Not done".

## What was changed

| What | Where | What it does |
|---|---|---|
| Unchanged entities copied | `integration/ReusedShapes.java` (new), `EntityCapture` | A capture still runs whenever an entity's mark changes, but an entity whose own mark has not changed is copied from the capture before instead of drawn again. The writer keeps the last capture's quads (`ShapeWriter(int, boolean)`). Because a mark cannot see what sways with the time between ticks (an idle player's arms, a spinning item), the first time in a tick an entity would be copied it is drawn and compared ("tried"): the same, and it is copied for the rest of the tick; not, and it is drawn in every capture for the rest of the tick, as before. An entity found steady through a tick, drawn at the next one (its tick is in its mark) and coming out the same, is steady through that one too without a try: a creature standing still is drawn once a tick |
| Shapes kept relative to a cell | `EntityCapture` | Relative to a 64-block cell (as the block entities' are), not to the camera at the capture, so that what has not moved is the same bytes while the camera moves. Shapes the same as the tracer has are not given again (the tracer builds its structure each time it is given them) |
| More in the mark | `EntityCapture.mark`, `mixin/SynchedEntityDataMixin.java` (new), `integration/EntityDataChanges.java` (new) | The game applies what the server sends whenever it arrives, in any frame, not only in ticks. So the mark now also has: a count of changes to the entity's synched data (a sheep shorn or dyed, a villager's profession, a pose, an item entity's stack), kept by a mixin on `SynchedEntityData.set` (where the game finds the value different) and `assignValues`; being hurt or dying (`hurtTime`, `deathTime`); the body's turn (`yBodyRot`, interpolated); every equipment slot's stack by identity; a player's skin. Any of these changes the entity is drawn that frame |
| Unknown textures | `ShapeWriter.texturesNowKnown`, `EntityCapture`, `BlockEntityCapture`, `CaptureSchedule` | The writer remembers which textures it did not know; the capture is taken again when one of them is known, asked each frame the way a lane asks (a lookup, and a read when the budget allows). `CaptureSchedule.again` is gone |
| No GPU queries for textures already read | `TextureLooks` | A texture read before is known again by the game's object for it and its name on the GPU (and for a `DynamicTexture` its image's size): nothing asked of the GPU. Only for 30 seconds after resources are loaded again (when the game refills textures and atlases at new sizes under the same names, in the frames after the reload) is the size asked once a second as before. `TextureLooks.generation` counts the times means given out may have changed, so that copied quads are not kept past them |
| The writer | `ShapeWriter` | A lane takes a whole corner in one call (and `setColor(int)`, `setLight(int)`, `setOverlay(int)` directly); a normal given through a pose is not turned; a quad's corners and look go into memory in one go each. Same bytes (`ShapeWriterBytesTest`) |
| Flywheel's parts | `terrain/CapturedShapes.java` | Each vertex read once; a quad's corners and look put down in one go each. Same bytes (`CapturedShapesTest`). Nothing else of Flywheel's was touched |
| The report | `EntityCapture.describe`, `DevScreenshots.report` | A line: entities in reach, captures, drawn, tried and copied, and times given to the tracer, a frame on average since the last report |
| Kept entities let go of | `AetherisClient.levelChanged` | With the world left, so they hold no world |

Settings: none new. Everything rides on the settings it rode on.

## Measured and reasoned

Measured outside the game (`EntityCaptureMeasurements`, run with `AETHERIS_MEASURE=1`; one thread, warm, the best of
several passes), with the game's own models posed and drawn as `LivingEntityRenderer` poses and draws them, and the
game's code first made to call buffers of several kinds, as it does in the game. The machine was shared with other
agents' builds while measuring; the same run repeated differed by up to a third. The "before" figures are the same
measurement run on a worktree of 0e603b4 (the writer as it was), alternately with the new one.

| What | Before (0e603b4) | Now |
|---|---|---|
| A creature drawn and written down (cow 54 quads; sheep and wool 72; villager 66; player 72) | 9.3 to 14.8 µs (159 to 224 ns a quad) | 5.2 to 10.3 µs (95 to 142 ns a quad) |
| The writer's own share of a quad (drawn and written less drawn alone) | about 70 to 85 ns | about 60 to 80 ns |
| A frame of the scene: six creatures (two walking, four standing) and the player (arms swaying), 150 frames a second, 20 ticks | 71 to 77 µs (all 7 drawn every frame) | 23 to 28 µs (3.5 drawn a frame on average) |
| The same, every creature drawn again but with the new writer | | 38 to 52 µs |
| Flywheel's parts, a quad with its look | 31 to 34 ns | 28 ns |
| A texture's mean / the colour word / the facing word | 18 / 2 / 5 ns | unchanged |
| An entity's mark | 0.02 µs | 0.04 µs |

What draws come to, counted exactly in the scene: before, every entity in reach once a frame whenever anything moves;
now, an entity that moves or sways once a frame, one standing still once a tick (at 150 frames a second, a seventh and a
half of what it was; at 60 frames, a third).

Reasoned, not measured:

- **The card's 0.9 to 1.3 ms** is consistent with some fifty to a hundred entities in the 256-block ball each drawn
  every frame at 10 to 20 µs each in the game (the game's renderer does more around the model than the measurement does:
  NeoForge's render events, the layers' checks, light lookups). With this change that becomes the moving entities each
  frame and the still ones once a tick. Over the lake that is the fish and squids that are swimming, and the player. Whether
  it comes under the target of 0.1 ms depends on how many are swimming at once; the new report line says how many were
  drawn, tried and copied, which is what to read.
- If the unknown-texture case (2 above) was what the card saw, the frames where nothing moved were paying for everything
  too, and those now cost the marks alone (a few microseconds for a hundred entities).
- The GPU queries (4) cannot be measured here; they no longer happen once textures are read.

## What is not the same

- **A thing that changes between two moments of a tick with nothing in its mark to say so, after it was found steady**
  (an animation the server starts by an entity event mid-tick, such as a sheep putting its head down to eat, or a horse
  swishing its tail by its own client tick) is drawn afresh from the next tick: up to a twentieth of a second late. Before,
  it was drawn that frame if anything else in reach changed, and a tick late if nothing did.
- **A thing that comes out the same at two moments of a tick and otherwise at a third** is copied for the rest of the
  tick. No such animation is known in the game; a step function of the partial tick would do it.
- **While a texture is not yet known**, the entities are no longer drawn again every frame for it. What sways between
  ticks then sways as it does when every texture is known (drawn each frame while it changes, found by the try); the
  grey colour is the same.
- **The shapes' corners are kept relative to a 64-block cell**, not to the camera at the capture: the same places in the
  world, rounded to a float from another origin (the difference is under a hundred-thousandth of a block).
- **A texture refilled at another size under the same name and object, more than 30 seconds after the last resource
  reload** (a mod's own dynamic texture that is not a `DynamicTexture`), keeps its old means. A texture changed in place at
  the same size already did.

## Not done, and why

- **Capturing only what a ray can reach.** For sun and moon shadows it could be done exactly: an entity matters only if
  its box, swept away from the sun by the shadow rays' 1024 blocks, meets the view; for lamps, if it is within a lamp's
  reach of what is seen. But mirrored rays leave from any mirroring pixel (water, glass, polished blocks) in any direction,
  out to 256 blocks: a glass pane in front mirrors what is behind the camera. What mirrors is known on the GPU only, so
  with Traced Reflections on (as by default) no entity in the ball could be left out without changing what may be seen
  in some mirror. A cull with a frame or two of lag from the GPU's own record of where mirrored rays went, or a shorter
  reach for entities in mirrors, would change the picture; they are for the owner to choose.
- **Block entities.** Their capture still draws every block entity in reach once a tick and compares (0.33 ms in the
  street). Copying the unchanged would need to know, without drawing, when a block entity's drawing can change: its block
  state and light (the engine hears of those through the sections it is told are dirty), the data packets the server
  sends, block events (a chest's lid), and the game's time for those drawn by it (banners wave every frame). Not
  attempted here.
- **Reading a texture back without waiting for the GPU** (into a buffer, picked up a frame or two later). First sight of
  each texture still waits for the GPU (`glGetTextureImage`), at most two a frame. The report's "texture colours for the
  rays" is 0.000 on the card; the reads happen inside the captures' timers.

## Tests

`./gradlew test`: 771 tests, 0 failures, 10 skipped (the measurements, on request only), after the merge of main.

- `ShapeWriterBytesTest` (1, new): the game's cow, sheep and wool, villager and player, posed and drawn every way the
  game gives corners (whole, part by part, baked quads), with a texture with holes and one not known, come out as the
  bytes the writer at 0e603b4 gave (their CRC-32).
- `ShapeWriterTest` (+2): an unknown texture has the capture taken again only once it is known, asked as a lane asks; a
  writer that keeps the last capture copies from it and compares with it, and cuts off at its most as drawn quads are.
- `ReusedShapesTest` (5, new): over 400 frames at 16 and then 3 frames a tick, eight made-up creatures (one walking, one
  swaying with the time, one whose held item changes between ticks, one coming and going in the middle of the list, a
  texture read again) give the tracer, frame by frame, exactly the bytes drawing every creature again gave, with fewer
  than three fifths of the draws; a still creature tried once and then copied through its tick and the next, a swaying
  one drawn each time, one that changes at a new tick tried again; unknown textures not copied, and drawn again once
  known; the limit; forgetting.
- `EntityCaptureTest` (+1): being hurt or dying, the body turning (and every frame while it turns), a sword put in the
  hand, another sword, a helmet: each a change in the mark that frame; holding still, none.
- `CapturedShapesTest` (+1): a made-up frame of Flywheel's parts (quads and triangles, many instances) comes out as the
  bytes it did at 0e603b4.
- `BlockEntityShapesTest`: the part that tested `CaptureSchedule.again` removed with it.
- `EntityCaptureMeasurements` (on request): what a quad, its parts, Flywheel's parts and a frame of the scene cost.

The synched-data count's mixin is not applied by the unit tests' launcher (it applies none), so that a change of synched
data is a change is not tested; it was checked against the decompiled 1.21.1 `SynchedEntityData` (`set(EntityDataAccessor,
Object, boolean)` calling `DataItem.setValue` where the value differs, and `assignValues`) and compiles. It is in the
mixin plugin's list: the engine does not switch on without it.

## Risks

- **A mod's entity whose drawing changes with something the mark does not see, and not between frames of a tick**
  (a field set by its own packet between ticks): drawn afresh a tick later, not at once.
- **The mixin into `SynchedEntityData`**, a class the server uses too: an injection at the game's own `setValue` call in
  `set` and at the head of `assignValues`, counting only. Another mod rewriting `set` could leave the injection without its
  target; the engine then refuses to switch on and names it.
- **Twice the entities' writer memory**: 60,000 quads × 56 bytes kept for the last capture, 3.4 MB more.
- **The try costs a draw once a tick** for each entity that has changed since it was last found steady; a scene of many
  entities each changing a little every tick (a flock of chickens pecking) is drawn about as often as before.

## To check on the card

With traced shadows, Entity Shadows and Traced Reflections on, at 3840x2160 with DLSS quality:

1. Start and join the test world: the engine switches on (so `SynchedEntityDataMixin` applied; if not, the log names it).
2. **Over the lake**, where 0.9 to 1.3 ms was measured: the dev remote's `report`. Read "engine: entities into the ray
   scene" (the target is under 0.1 ms) and the new line "entities for the rays, a frame on average ...": how many are in
   reach, how many drawn, tried and copied. If the drawn are many, they are what is swimming or flying in the 256 blocks:
   say how many, which decides whether a shorter reach in mirrors is worth asking for. Note "world pass N ms CPU" too.
3. **The street of lights**: the same two lines, and "engine: block entities into the ray scene" (0.33 ms before; not
   changed by this branch except when a texture was unknown).
4. **Six creatures beside the pool**, the scene of the first measurement: "world pass N ms CPU" and the two lines.
5. **Nothing changed in what is seen**: a cow, a sheep, a villager and a horse beside still water in the sun, as in
   docs/phases/14-entities-in-reflections.md point 2: their reflections and shadows as before. Walk about; turn the camera
   round fast: the reflections and shadows stay with the creatures (they are now kept relative to a cell; crossing a
   64-block line must show no jump).
6. **Your own reflection, standing still**: your arms sway in the water as they do in the game, smoothly, not in steps.
7. **Changes between ticks**: shear a sheep, dye one, put armour on an armour stand, change what you hold, hit a cow (the
   red flash) beside water: each seen in the reflection and the shadow at once. A sheep eating grass: its head goes down
   in the reflection (perhaps a twentieth of a second late).
8. **A creature never on the screen**: turn your back on a creature that has not been seen since the world was entered,
   watch its shadow come in; then turn round: its reflection takes its colours within a frame or two, and the report shows
   no capture every frame for it while it stood unseen.
9. **Change resource pack** with creatures in view: their reflections take the new textures' colours within a few
   seconds.
10. **Entity Shadows off**, Traced Reflections on: creatures still reflect and cast no traced shadow. **Rays off**: the
    picture as before; the report line counts nothing.
