# What putting entities into the ray scene costs, and what was done about it (RT22)

Date: 2026-11-30. Open item RT22 of `docs/open-items.md`. Branch `opt-b`. Two rounds. The first (copying entities whose
mark had not changed) was run on the card: the engine switched on, a dyed sheep and a hurt cow showed at once, the
reflections and shadows looked as before, but the cost did not fall, because in a real world almost every creature
changes its mark every frame. The second round (near and far) is unit-tested and measured outside the game; **it has not
run on the card**: see "Measured and reasoned" and "To check on the card".

Everything here runs only while traced shadows are on (a tracer exists) and, for entities, while Entity Shadows or Traced
Reflections asks for them. With rays off none of it runs.

## Where the time went

The whole-frame report (`diag/WholeFrame`, main 0c12fb5) put "engine: entities into the ray scene" at 0.9 to 1.3 ms of
CPU a frame over the lake and in the street, with hardly an entity in view, and "engine: block entities into the ray
scene" at 0.33 to 0.39 ms in the street of lights. With the first round's report line, over the lake: 77.9 entities in
reach, 77.88 drawn a frame, none copied, 0.942 ms; the street 54.9 and 54.86, 0.72 ms; by the pool with four creatures
without AI 79.6 in reach, 72.6 drawn, 7.0 copied, 0.975 ms. So, in order of size:

1. **Every entity in the 256-block ball drawn again through the game's renderers every frame**, about 12 µs each on
   the card. Every live creature changes its mark every frame (it walks, swims or turns its head, all interpolated per
   frame); about 78 of them are within 256 blocks at any time, nearly all far off. This was so before RT7 too, with Entity
   Shadows on; RT7 made it run with Entity Shadows off as well (for mirrors).
2. **A texture not yet known had both captures taken every frame, for good** (reasoned from the code, checked against
   the decompiled `TextureManager`): `getTexture(location, null)` finds only what the game has loaded, and the game loads
   an entity's texture the first time it draws one on the screen. A creature in reach never yet on the screen kept the
   capture taken every frame; for block entities the same flag forced a capture every frame instead of once a tick.
3. **Block entities**: about 225 in the street (150 lamps, 75 signs) drawn again every tick and compared.
4. **What writing a quad costs** (`ShapeWriter`): the game's models give a corner in one call, which the game's default
   made six interface calls of; a normal given through a pose was turned, to be dropped.
5. **Asking the GPU a texture's size once a second** for every texture read (`glIsTexture` and four
   `glGetTextureLevelParameteri`), each a wait for the driver: spikes. Reasoned; not measurable outside the game.
6. **Flywheel's parts' looks** read each quad's corners back out of the buffer they had just been put in.
7. Not the cause: the copy of the looks to the tracer, the render type to texture lookup, doing the capture twice (it
   is done once; the mask says shadows or mirrors).

## What is examined closely: near and far

The owner's instruction for this pass: optimise for the worst case and keep the approved picture. An entity's traced
shadow or its reflection is examined closely only near the camera. At 3840 by 2160 with a 70 degree field of view a
block 32 blocks off is about 48 pixels across; 100 blocks off, about 15; a cow 200 blocks off is a few pixels in a
reflection and its shadow a speck.

| Ring | Distance from the camera | Drawn through the game's renderers | Between draws |
|---|---|---|---|
| Near | up to 32 blocks (`EntityCapture.NEAR`), and always the player, what the camera looks out of, everything riding with the player, the player's fishing hook | every frame, exactly as before (copied where its mark has not changed, as in the first round) | |
| Far | 32 to 96 blocks (`EntityCapture.FAR`) | once a tick, the draws spread over the frames | its last quads moved rigidly: carried as far as it has gone, turned as far as its body has turned |
| Farther | 96 to 256 blocks | once in four ticks (`FAR_EVERY_TICKS`) | the same |

**Why 32.** The open item suggested 24 to 32; the larger is taken. Beyond it, a creature's body still glides and turns
every frame; only its limbs keep to the game's own twenty poses a second. A walking cow's leg swings at most about a third
of a block in a tick, so at 32 blocks the most a leg's tip can be behind is about 15 pixels in a shadow on the ground
(much less in a rippled reflection), and at 64 blocks about 7. A constant, not a setting: it is meant not to be seen.

**Why 96 and four ticks.** Beyond 96 blocks a creature is under 15 pixels a block; its limbs at five poses a second are
not seen there. About 95 per cent of the 256-block ball is beyond 96 blocks, so most creatures in reach are there.

**Turning.** Applied. A creature setting off in a new direction turns its body by 30 to 45 degrees within a tick; at 50
blocks a cow's ends would be about half a block, 15 pixels, out. It costs nothing more: the corners are rewritten anyway
(each corner turned about the upright line through the creature, as the game turns its model, by 180 less its body's
yaw). Which way each quad faces (its look's second word) is not turned: a tick's turn changes how a far creature's
reflection is lit by nothing that can be seen.

**What still has a far entity drawn that frame**, budget or not: being new, or its last quads not at hand; its "changes"
mark (`EntityCapture.changes`: its synched data, being hurt or dying, every equipment slot's stack, a player's skin)
being other than it was: colours a mirror shows at once; a texture of its quads becoming known; the textures' means
changing (a resource pack).

**Spreading the draws.** Each capture may draw as many far entities that are due as the far draws a tick come to (one
for each in the far ring, a quarter for each beyond), divided by the frames a tick (measured, smoothed), plus one: with
seventy-five far creatures at 150 frames a second, a frame draws two or three. What is due and waits is moved meanwhile.

**For comparing on the card:** the system property `aetheris.entitiesEveryFrame` set to true (the dev remote's
`prop aetheris.entitiesEveryFrame true`) draws every entity in reach as a near one, every frame, as before this round.
The report line says so when it is set.

**Block entities.** Those beyond 32 blocks are drawn once in four ticks and copied as they were between (they do not
move: the very bytes, so that the comparison of captures sees no change); a change of block state (each is one object in
the game: a lamp switched by its state, a chest turned) has one drawn that capture. Those near are drawn every capture
as before. Sub-levels' block entities are drawn every capture (their sub-level moves them).

## What was changed

| What | Where |
|---|---|
| Near and far, the budget, the always-near, the property | `EntityCapture` (`NEAR`, `FAR`, `FAR_EVERY_TICKS`, `EVERY_FRAME_PROPERTY`, `changes`, `yaw`) |
| Copying the unchanged near, moving the far, drawing the forced; the counts | `integration/ReusedShapes.java` (new) |
| Moving quads rigidly (all of a thing's corners in one go), copying and comparing the last capture's quads, unknown textures carried by what is copied or moved | `ShapeWriter` (`copyLastMoved`, `copyLast`, `sameAsLast`, `texturesNowKnown`, `stillUnknown`) |
| The synched data's change count | `mixin/SynchedEntityDataMixin.java` (new), `integration/EntityDataChanges.java` (new), in the mixin plugin's list |
| Far block entities copied | `BlockEntityCapture` |
| Unknown textures: the capture taken again when one becomes known, not every frame until then | `ShapeWriter`, `EntityCapture`, `BlockEntityCapture`, `CaptureSchedule` (`again` gone) |
| No GPU queries for textures already read (known by the game's object and its GPU name; sizes asked only for 30 s after a resource reload); `generation()` | `TextureLooks` |
| A whole corner in one call, no normal turned (same bytes) | `ShapeWriter` |
| Flywheel's parts: each vertex read once (same bytes); nothing else of Flywheel's touched | `terrain/CapturedShapes.java` |
| Shapes kept relative to a 64-block cell; shapes the same as the tracer has not given again | `EntityCapture` |
| The report: in reach, near, captures, drawn, tried, copied, moved without drawing, given to the tracer; and for block entities, drawn and copied a capture | `EntityCapture.describe`, `BlockEntityCapture.describe`, `DevScreenshots.report` |
| The kept entities let go of with the world | `AetherisClient.levelChanged` |

The WholeFrame timers round the two captures are where main put them.

## Measured and reasoned

Measured outside the game (`EntityCaptureMeasurements`, `AETHERIS_MEASURE=1`; one thread, warm, the best of several
runs; the game's code first made to call buffers of several kinds, as in the game), with the game's own models posed and
drawn as `LivingEntityRenderer` does. The machine was shared with other agents' builds; repeats differed by up to a third.

**The lake**: 78 entities in the ball, every one moving every tick, placed at random in it (three close by), and the
player swaying, at 150 frames a second:

| | Draws a frame | Moved a frame | CPU a frame |
|---|---|---|---|
| Every one drawn every frame (as the first round, and as with `aetheris.entitiesEveryFrame`) | 79 | 0 | 497 to 554 µs |
| Near every frame, far once a tick (or four) and moved | 4.4 | 74.6 | 57 to 68 µs |

Moving a cow's 54 quads: 0.29 to 0.33 µs (5 to 6 ns a quad), against 5 to 10 µs to draw one here and about 12 µs in the
game. Other measurements of the first round, still standing: a creature drawn and written down 5.2 to 10.3 µs now against
9.3 to 14.8 at 0e603b4; six creatures by a pool, all drawn every frame 71 to 77 µs at 0e603b4, 23 to 28 µs with the
unchanged copied; Flywheel's part quad with its look 31 to 34 ns before, 28 now.

**Expected on the card over the lake** (reasoned): about 4.4 draws a frame at about 12 µs (53 µs), 75 moves at 0.3 to
0.6 µs (25 to 45 µs), the marks of 78 entities (10 to 15 µs), and the copy to the tracer of some 4,300 quads (about
240 KB, 20 to 30 µs, which was in the 0.94 ms too): **0.11 to 0.15 ms** for "engine: entities into the ray scene",
against the target of 0.25. In the street (55 in reach) less. By the pool, the four creatures without AI are copied and
the two live ones drawn, as they are near.

**Expected for block entities in the street** (reasoned): of 225, those within 32 blocks drawn every tick as before
(perhaps 40 to 60 from the middle of the street), the rest once in four: some 90 draws a tick instead of 225, about 0.13 to
0.16 ms instead of 0.33 to 0.39.

## What is not the same

- **Far entities' limbs** (beyond 32 blocks) are at the pose of their last draw, up to a tick old (beyond 96, up to four
  ticks), while their bodies glide and turn every frame. A spinning item far off spins in steps. Within 32 blocks,
  nothing changes.
- **Far block entities** (beyond 32 blocks): a banner's sway, a chest lid, the light when a lamp is switched without its
  block state changing, keep up to four ticks (a fifth of a second) behind.
- **Near**, from the first round: a thing that starts to change between ticks with nothing in its mark to say so (an
  animation started by an entity event, a sheep putting its head down to eat) is drawn afresh from the next tick, a
  twentieth of a second late; one that comes out the same at two moments of a tick and otherwise at a third is copied
  for the rest of the tick (no such animation is known).
- **While a texture is not yet known**, nothing is drawn again every frame for it.
- **Corners kept relative to a 64-block cell** rather than the camera: the same places, rounded from another origin
  (under a hundred-thousandth of a block). A far entity moved for several frames carries a rounding of a few
  hundred-thousandths of a block until it is drawn again.
- **A texture refilled at another size under the same name and object more than 30 s after a resource reload** (a mod's
  own dynamic texture that is not a `DynamicTexture`) keeps its old means.

## Considered and not done

- **Leaving out entities no ray can reach.** With Traced Reflections on (the default, and the approved look), mirrored
  rays leave any mirroring pixel in any direction out to 256 blocks (a glass pane in front mirrors what is behind), and
  what mirrors is known only on the GPU: nothing can be left out without risking what some mirror shows. With Traced
  Reflections off it could be exact (an entity matters only if its box swept away from the sun by the shadow rays' 1024
  blocks, or grown by a lamp's reach, meets the view), but a far entity now costs about half a microsecond a frame and a
  draw a tick: the cull would save some 40 µs over the lake, for a test that would need the view's frustum and the sun's
  direction brought into the capture. Not worth the risk now.
- **A sound change signal for block entities** beyond their block state. What blocks it: the server's data packets
  reach a block entity through `loadWithComponents` (from `ClientPacketListener.handleBlockEntityData` and the chunk's own
  data), block events (a chest's lid) through `Level.blockEvent` and the block's `triggerEvent`, which the classes
  override; a mixin into each would be needed, and those drawn by the game's time (banners) or by their own client ticker
  (bells, chests, conduits, Create's machines without Flywheel) change with no signal at all, so near ones must still be
  drawn every tick. The four-tick ring for the far ones does without a signal.
- **Reading a texture back without waiting for the GPU.** First sight of each texture still waits (at most two a frame).

## Tests

`./gradlew test`: 816 tests, 0 failures, 13 skipped (measurements, on request only), after the merge of main at c336c18.
(One run had `FarStoreTest.manyThreadsHandingInAndAskingAtOnceAgreeOnTheLatestTile` fail, a test of threads in the far
store, untouched here; it passed alone three times and in the next whole run.)

- `FarShapesTest` (6, new), with the game's cow model posed as `LivingEntityRenderer` poses it:
  - a far cow walking, rising and turning 4.5 degrees a frame, the anchor moving half way: on the frames it is drawn,
    the very bytes a full redraw gives; on the frames between, moved to within a ten-thousandth of a block of where a
    redraw puts it, colours as drawn;
  - drawn that frame when new or when its changes mark changes, whatever the budget; not until due; due and no budget,
    moved;
  - thirty far, all due at a new tick, four a frame: drawn over eight frames, the rest moved;
  - a texture not yet known: moved grey (not drawn every frame for it), drawn the frame it is known;
  - a far thing that has not moved copied as the very bytes capture after capture (what CaptureSchedule compares sees
    no change), drawn again when due four ticks on, and at once when its block state changes; a near one drawn every time;
  - near going far moved from where it was drawn; far coming near drawn, never copied from moved quads.
- `ReusedShapesTest` (5): near things over 400 frames give, frame by frame, the bytes drawing them all gave.
- `ShapeWriterBytesTest` (1): the game's cow, sheep and wool, villager and player, every way corners are given, the bytes
  of 0e603b4.
- `ShapeWriterTest` (+2), `EntityCaptureTest` (+1: hurt, dying, body turning, sword, helmet change the mark that frame),
  `CapturedShapesTest` (+1: Flywheel's parts, the bytes of 0e603b4), `BlockEntityShapesTest` (`again` removed).
- `EntityCaptureMeasurements` (on request): a quad, its parts, Flywheel's parts, six creatures by a pool, and the lake.

The synched-data mixin is not applied by the unit tests' launcher; on the card the engine switched on with it, and a
sheep dyed by command showed at once.

## Risks

- **Far limbs** are the one thing given up; if the owner sees a far creature's legs stepping in a mirror, `NEAR` is the
  number to raise (the cost rises with the near creatures, about 12 µs each).
- **Many creatures near** (a farm round the player): all drawn every frame, as before this pass.
- **A mod's entity whose look changes with something neither its mark nor its changes see**: far, it waits for its next
  draw (a tick, or four).
- **The mixin into `SynchedEntityData`**, which the server uses too: counting only.
- **Twice the writers' memory** for entities and block entities: 3.4 MB more each.

## To check on the card

With traced shadows, Entity Shadows and Traced Reflections on, at 3840x2160 with DLSS quality. In the dev remote's
`report`, read: "engine: entities into the ray scene" and "engine: block entities into the ray scene" (the WholeFrame
lines), "entities for the rays, a frame on average ..." (in reach, near, drawn, tried, copied, moved without drawing,
given to the tracer) and "block entities for the rays: ..." (drawn and copied a capture), and "world pass N ms CPU".

1. **Over the lake** (0.942 ms with 77.9 in reach before): expected 0.11 to 0.15 ms for entities; the line should show
   about 4 drawn and some 74 moved a frame. Then `prop aetheris.entitiesEveryFrame true`, `report` again (about 0.9 ms,
   all drawn, the line saying so), and `prop aetheris.entitiesEveryFrame false`.
2. **The street of lights** (0.72 ms entities, 0.33 to 0.39 ms block entities): expected about 0.1 ms and 0.13 to 0.16 ms.
3. **By the pool** (0.975 ms): the creatures there are near; the far ones in the ball moved.
4. **What is near is as it was**: a cow, a sheep, a villager and a horse at the edge of still water in the sun, within
   20 blocks: reflections and shadows as before, legs moving smoothly; walk round them; your own reflection standing
   still sways its arms smoothly.
5. **Far, in motion**: watch a creature 40 to 80 blocks off walk and turn beside water or across sunlit ground: its
   shadow and reflection glide and turn smoothly, no jump each tick; compare with the property on. Walk across a 64-block
   line: no jump.
6. **Far, colours at once**: dye a sheep, hurt a cow (`/damage`), put armour on an armour stand, each 60 blocks off
   beside water: the reflection changes that frame.
7. **Block entities far**: a lamp switched off and on 50 blocks off (by its block state): its shadow and reflection change
   that frame; a banner far off sways in the mirror at five steps a second; near, as before.
8. **A creature never on the screen**: its shadow comes in with your back turned; turn round: colours within a frame or
   two.
9. **Change resource pack**: reflections take the new colours within a few seconds.
10. **Entity Shadows off**: creatures still reflect. **Rays off**: the picture as before; the report lines count nothing.
