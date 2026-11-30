# Create, Sable and Flywheel drawn and shadowed by the engine (E5, RT6)

Date: 2026-11-30. Open items E5 ("Engine Flywheel backend and meshing of contraptions and sub-levels", phase 10 of
`docs/architecture/10-phase-plan.md`) and RT6 ("Create, Sable and Flywheel moving structures in the ray scene"). Built on
branch `create-ray-scene`, merged with `main` (tracer tests, motion blur, automatic exposure) and then with `ray-gaps` (traced shadows
for water, glass, entities, block entities and the hand; see "After the merge of ray-gaps" below) before handing over.
Compiled against Create 6.0.10, Flywheel 1.0.6 and Sable 2.0.6 and unit-tested; **nothing here has run in the game or on
a graphics card**: see "Not verified, plainly" and "To verify on the card" at the end.

Three settings, all on by default, each with a switch on the video screen and lang entries: `movingStructures` ("Moving
Structures", in the lighting group), `flywheelBackend` ("Flywheel in Lighting", beside it) and `flywheelShadows`
("Flywheel Shadows", under ray tracing). With Create, Flywheel and Sable absent nothing of this is reached: their classes
are named only in `compat.create`, `compat.flywheel` and `compat.sable`, which are entered only from
`integration.MovingStructureFeed` and `integration.FlywheelFeed`, only when `ModList` has the mod, and each call is
guarded so that a version that does not link is given up on for the session and that mod is left to draw itself.

## What was built

| Part | Where | What it does |
|---|---|---|
| Moving structures | `terrain/MovingStructures.java` | The architecture's "renderable worlds" (00, section 6): each structure is parts of sixteen blocks cubed of its own space, meshed exactly as terrain sections are, kept in arenas of their own, placed each frame by a matrix in doubles. Draws them into the G-buffer and the blended pass with the terrain, into the sun's two maps and the lights' pictures, and gives them to the ray tracer as its moving structures (`SunTracer.structureStored/Placed/Released`, phase 09's API, which had no caller until now) |
| Placement | `scene/StructurePlacement.java` | A Sable pose (orientation · scale · (p − rotation point) + position, Sable's own `Pose3dc.transformPosition`) or a Create matrix (`applyLocalTransforms` on the entity's place) as twelve doubles; and the way back, for putting a part's glass in order for the eye |
| Shaders | `shaders/lib/structure_draw.glsl`, `shaders/structure/{gbuffer,shadow,forward}.vert` | The terrain's three vertex shaders with each vertex placed by its part's matrix (a storage buffer at binding 3, found by the draw's base instance), normal and tangent turned with it, sky light scaled. The terrain's fragment shaders are used unchanged |
| Sable | `compat/sable/SableStructures.java` | Each sub-level's plot sections meshed by the engine's mesher (`McTerrainSource`, snapshot on the render thread, mesh on a worker), placed by `ClientSubLevel.renderPose()` (the pose Sable's own drawing uses), sky light scaled by `getLatestSkyLightScale()` as Sable's shaders scale it. A sub-level of one block (Sable's `isSingleBlock`), which Sable draws block by block outside the section path, is not drawn by the engine; it only casts shadows |
| Hollow plots | `mixin/SectionCompilerMixin.java`, `integration/MovingStructureFeed.hollows` | While the engine draws sub-levels, plot sections are compiled without their blocks as every other section is, so Sable has nothing of them to draw (its block entities and everything else it draws are untouched). With `movingStructures` off, or Sable given up on, plot sections are compiled as the game compiles them and Sable draws them; switching rebuilds the game's chunks once (Sable rebuilds its sub-levels with them) |
| Plot chunks out of the terrain | `AetherisClient.chunkLoaded/chunkUnloaded/sectionChanged/sectionDirtied`, `scene/PlotGrid.java` | Sable's plot chunks are no longer given to the terrain streamer, whatever the setting: they were meshed as terrain twenty million blocks out. A section change in a plot goes to the sub-level instead; a new hook on `LevelRenderer.setSectionDirty` hears of plot sections, because Sable takes them out of `ViewArea.setDirty` (where the engine's other hook is) and cancels it |
| Create | `compat/create/CreateStructures.java`, `ContraptionBlocks.java` | Each contraption's blocks meshed as Create draws them (`ClientContraption.getRenderedBlocks()` over its render level, as `ContraptionVisual` wraps it), again only when `structureVersion()` changes, on the render thread within 2 ms a frame; placed as `ContraptionVisual.setEmbeddingMatrices` places Create's own drawing. **Not drawn by the engine**: Create draws contraptions (through Flywheel, and so through the engine's backend, below); the engine's mesh casts their shadows (maps and rays) and is mirrored |
| Mesher for any block getter | `integration/terrain/McTerrainSource.meshBlocks`, `UnshadedRegion`, `ShoreDistance` | The mesher reads a `BlockAndTintGetter`, so a contraption's world meshes exactly as a chunk section does |
| Flywheel backend | `compat/flywheel/*` | `aetheris:gbuffer`, registered with Flywheel's `SimpleBackend` as the mod is constructed, priority 1500 (above indirect's 1000), supported only while the engine draws terrain and `flywheelBackend` is on. Its engine is Flywheel's own `EngineImpl` (instancers, embeddings of contraptions and sub-levels, light storage) with a draw manager of the engine's (`GbufferDrawManager`, Flywheel's `InstancedDrawManager` split in two): solid draws (opaque, writing colour and depth, depth-tested LEQUAL/LESS) are drawn into the G-buffer where the engine draws its solid terrain, by Flywheel's own pipeline compiler with the engine's main files (`assets/aetheris/flywheel/gbuffer.{vert,frag}`); the rest (blended, glint, additive, order-independent, crumbling) are drawn where and as Flywheel draws them |
| Flywheel's shapes in the ray scene | `assets/aetheris/flywheel/gbuffer.vert`, `terrain/ShapeCapture.java`, `terrain/CapturedShapes.java`, `SunTracer.setParts`, `TracedSun.Shapes` | The vertex shader also writes where each vertex ended up into a storage buffer; it is copied back without waiting (a frame or two later), made into quads again and given to the tracer as a second set of moving shapes beside the entities' (mask `0x02`, as entities: they stop light, mirrored rays pass them). This is how shafts, cogs, belts and block entity visuals cast traced shadows as they turn, though their turning is worked out only in Create's vertex GLSL |
| Engine hooks | `TerrainRenderer` (small), `GbufferGuest`, `GfxDevice.drawForeign`, `Gl46Device` | `TerrainRenderer` holds the moving structures and a guest that draws into the G-buffer after the terrain and before the frame is lit; calls them at four places (G-buffer, the sun's maps, the lights' pictures, the blended pass); takes the boxes moving structures moved through so only those shadow pictures are drawn again (`solidChangedBox`, the old `solidChanged` generalised). `drawForeign` binds an engine framebuffer, textures and storage buffers for code that draws with OpenGL itself, and inside a state scope puts back the state the game's record believes first and goes on from the state the foreign code leaves (see "Design decisions") |
| Report | `diag/EngineReport.java` | A "structures:" line when there are any: how many, parts meshed, vertices, MB, parts drawn last frame |

## After the merge of ray-gaps

`ray-gaps` (`docs/phases/13-traced-shadows-for-the-rest.md`) gave the tracer a set of bare-corner shapes of its own
(`Shapes`, for the entities and the block entities), late rays for what is drawn after the frame's rays (entities,
water, glass) and the sun's maps traced by rays (read by the hand, the light shafts and what has no answer of its own).
Reconciled into one design:

| What | Bit of the mask | Frame's rays (G-buffer, lamps) | Late rays from water and glass | Late rays from what the game drew | Sun's maps | Mirrored and bounced rays |
|---|---|---|---|---|---|---|
| Terrain, and the moving structures (sub-levels, contraptions) | 1 | yes | yes | yes | yes | yes |
| Entities | 2 | yes | yes | no | no | no |
| Block entities | 4 | yes | yes | no | yes | no |
| Flywheel's parts (setParts) | 8 | yes | yes | yes | yes | no |

- Flywheel's read-back shapes are a third `Shapes` of ray-gaps' own class, mask bit 8 (`MASK_PARTS`); my second set of
  the same kind is gone. `MASK_ALL` is `0x0F`, `MASK_NOT_ENTITIES` (the maps) `0x0D`, and a new `MASK_DRAWN_OVER`
  (`0x09`) is what the late rays from what the game drew may meet: the terrain and the parts. Ray-gaps left block
  entities and entities out of those rays so a thing would not shade itself in patches; Flywheel's solid parts are in the
  G-buffer, not drawn over it, so such rays do not start on them, and a creature under a turning sail is shaded by it.
- Moving structures are moving-structure instances, which were already in the terrain's bit: they are in every ray and in
  the maps with no change.
- A structure's glass and water are drawn where the late rays start from (`MovingStructures.drawSeeThrough`, with
  `structure/forward.vert` and `trace/seethrough.frag`), so they have late rays of their own as the terrain's do.
- Block entities: `BlockEntityCapture` looks only at the chunks round the camera, so a sub-level's block entities (in
  plot chunks twenty million blocks out) were never captured, and a contraption's are not in the world's chunks at all.
  Now a sub-level's block entities are visited with their sub-level's placement (`SableStructures.forEachBlockEntity`),
  with the game's block entity renderers told the camera is where it is in the plot, as Sable tells them while it draws
  them; a contraption's come with the contraption's entity, which Create's renderer draws (`EntityCapture`, at the place
  Create draws them). A block entity Flywheel draws in place of its renderer is left to Flywheel's read-back while that is
  on (`FlywheelFeed.shapeFromFlywheel`), so no shape is given twice.
- `TraceShaderTest` checks the fourth bit, the late rays' mask and that `ShapeCapture.MOST_QUADS` is the tracer's
  `MOST_SHAPE_QUADS`; `StructureShadersTest` (new) compiles the three structure vertex shaders for OpenGL with shaderc
  (the terrain's own beside them, to show the check is sound) and checks each gives its fragment shader exactly what the
  terrain's gives it. `terrain/forward.frag`'s inputs did not change in ray-gaps.

## Design decisions

1. **Flywheel's own backend, split, not a new one.** The architecture (08, stage 2) asked for a backend that compiles
   Flywheel's instance and material GLSL into the engine's pipeline. Writing that from nothing is Flywheel's backend
   again (its shader loader, instance layouts, light storage, embeddings). The engine's backend uses Flywheel's classes
   for all of that and changes only two things: which framebuffer and when (the G-buffer, before the frame is lit), and
   the two main files (`Pipeline` with the engine's `vertexMain`/`fragmentMain`). Create's rotation maths runs unchanged.
   The price: Flywheel builds a pipeline only through a package-private method (`PipelineCompiler.create`), reached by
   reflection. Flywheel's jar is an automatic module, so its packages are open; if that ever fails the engine says so once
   and Flywheel draws with its own backend.
2. **When Flywheel's draw happens.** Flywheel draws at `popPush("blockentities")`, long after the engine has lit the
   frame. The engine's backend draws its solid instances where the engine draws its solid terrain instead: it finishes
   Flywheel's frame work first (`FlwTaskExecutor.syncPoint()`, as Flywheel's own `syncUntil(frameFlag)` would), writes
   Flywheel's uniforms from a context made of the same objects Flywheel's own context holds, and prepares the draws
   once. At Flywheel's own draw only the rest is drawn. A frame with no G-buffer pass (another view, a frame the engine did
   not draw) has everything drawn Flywheel's way; a second solid pass in one frame (another mod drawing the world again)
   leaves Flywheel's drawing of it to Flywheel.
3. **Foreign drawing inside the engine's state scope.** Flywheel and the game keep their own records of GL state
   (`GlStateManager`, Flywheel's `GlStateTracker`) and skip binds they think are done; the engine binds with raw GL inside
   a scope. So `drawForeign` first puts back the state the scope began with (which is what those records say), lets the
   foreign code draw, and then starts the scope again from the state the foreign code left, which is what the records
   now say; the scope puts that back at its end. Inside the foreign draw nothing of the engine's is assumed.
4. **Sub-levels: the engine meshes, the game's meshes are hollow.** The architecture planned a delegating wrapper around
   Sable's dispatcher (a mixin into Sable's internal `SubLevelRenderer.getDispatcher`). Not needed: Sable compiles
   sub-level sections through the game's own section compiler, which the engine already hollows. Keeping plot sections
   hollow while the engine draws sub-levels, and not hollow otherwise, does the same with no mixin into Sable. Sable's
   block entities on sub-levels are drawn by Sable as before (they are collected by the hollow compile as ever).
5. **Contraptions are not drawn by the engine.** With a Flywheel backend on, Create draws a contraption's structure
   through Flywheel, and with the engine's backend that drawing is in the G-buffer, lit as terrain. Drawing the engine's
   own mesh too would draw it twice, and hiding Create's one instance from Flywheel is not possible from outside it. The
   engine's mesh casts the contraption's shadows (maps and rays) and is mirrored. With Flywheel's backend off, Create
   draws contraptions block by block as before (relit afterwards, lane A), and they still cast the engine's shadows.
6. **Shadow maps are drawn again only where a structure moved.** A structure that has moved, or whose meshes changed,
   gives the box it was in and the box it is in now; only the shadow pictures those boxes are in are drawn again (the same
   test a changed section makes). A parked airship costs nothing; a turning windmill makes both sun maps be drawn every
   frame while it is within them (rays off). Flywheel's parts are not drawn into the shadow maps (see "Not done").
7. **Flywheel's shapes lag a frame or two.** They are read back without waiting; a turning cog's traced shadow is that
   far behind it. One read-back in flight at a time, at most 60,000 quads (as many as the entities' set).
8. **Structures are drawn after the terrain's depth pyramid.** They are not culled by it (there are few), and are culled
   by the view, by each shadow picture's bounds and by each light face's frustum, part by part.

## Tests

`./gradlew test` on the branch merged with `ray-gaps`: **627 tests, 0 failures, 2 skipped** (the far store's and far
serving's measurements, on request only). New, 33 tests (and `TraceShaderTest` extended):

- `MovingStructuresTest` (12): a part goes to the tracer and is placed where its structure is (the corner sixteen blocks
  along, in the world); a structure not told of in an update is let go of, in the tracer and on the GPU; the tracer is
  told of a place only when it changes; a new tracer gets every part at once; the shadows are told where a structure was
  and where it went, and where one let go of was; only structures to be seen go into the G-buffer, all go into the
  shadows; one behind the camera is not drawn; a part's matrix (a quarter turn about y) takes its own blocks to where they
  are relative to the camera, read back from the matrices buffer; blended parts drawn mixed, sharing a call; a mesh from
  the worker is used when it comes; a slower older job never replaces a newer mesh; dropping and clearing.
- `StructurePlacementTest` (6): against Sable's own `transformPosition` sum (turned, scaled, twenty million blocks out,
  exact), quaternion normalised, Create's matrix, the way back, a flat placement.
- `PlotGridTest` (3): against Sable's `inBounds` sum over millions of chunks and a small odd grid.
- `CapturedShapesTest` (4), `ShapeCaptureTest` (3), `QuadOrderTest` (2).
- `StructureShadersTest` (3): the structure vertex shaders compile for OpenGL; their outputs are the terrain's.

The existing renderer tests (`RendererFrameTest` and the rest) pass unchanged: with no structures and no guest the
renderer sends and draws exactly what it did. `EngineControllerTest` caught the moving structures' buffers being made
at start; they are now made when first needed, so with no moving structure in the world the engine holds none of it.

Not tested without a card: Flywheel's two shaders (not compiled at all: they are put together by Flywheel's own
compiler), the programs linked, and everything in `compat`.

## Risks

- **Reflection into Flywheel** (`PipelineCompiler.create`) and use of Flywheel's backend classes (`EngineImpl`,
  `InstancedInstancer`, `MeshPool`, `OitFramebuffer`, `Uniforms`, `FlwTaskExecutor`), which are not Flywheel's API and
  may change in any release. Written against 1.0.6; on a mismatch the backend is unsupported or falls back.
- **Flywheel's shaders written by the engine** use names of Flywheel's internals (`_flw_main`, `flw_vertexId`,
  `_flw_unpackMaterialProperties`, `FLW_MAT_CARDINAL_LIGHTING_MODE_OFF`); a Flywheel that renames them fails to compile
  them, which is caught: Flywheel then chooses its own backend.
- **A storage buffer written from a vertex shader** (GLSL 4.30, `vertexPipelineStoresAndAtomics`): fine on NVIDIA; the
  backend refuses itself below GLSL 4.30.
- **`structure/forward.vert` must give `terrain/forward.frag` every input `terrain/forward.vert` gives it**; now held by
  `StructureShadersTest`, which fails when the two differ.
- **Flywheel's backend choice** happens at resource reloads and chunk rebuilds only. While the engine is off at a reload,
  Flywheel logs "Flywheel backend fell back from 'aetheris:gbuffer' to 'flywheel:indirect'" (a warning of Flywheel's), and
  picks the engine's again when the engine switches on in a world (the switch rebuilds the chunks). Switched on in the
  main menu, it is picked when the world is joined.
- **The game's and Flywheel's state records** after the engine's foreign draw: reasoned, not seen (decision 3).
- **A contraption drawn by Create without Flywheel** (Flywheel's backend off) is also captured with its entity, block
  by block (EntityCapture puts its renderer through), so its structure is in the tracer twice: as the engine's moving
  structure and as entity corners. Both are in the same place; it costs, and changes nothing seen.
- **Two meshes of a contraption** (Create's through Flywheel, the engine's for shadows) must coincide; both are placed
  from the same entity values and partial tick, but a contraption whose Flywheel drawing differs from its blocks (an
  actor drawn instead of its block) casts the block's shadow.

## Technical debt

- **Not done: Flywheel's parts in the OpenGL shadow maps.** With ray tracing off, what Flywheel draws (shafts, cogs,
  belts, block entity visuals) receives shadows but casts none of its own; with rays on it casts them. Drawing them into
  the maps would redraw both sun maps every frame anything turns.
- **Not done: levitite's own look on sub-levels.** Aeronautics draws levitite through a Veil layer on top of Sable's
  section buffers; with the engine drawing sub-levels those buffers are empty, and levitite shows as its plain model,
  lit by the engine. Switch Moving Structures off to see Aeronautics' effect (then the whole sub-level is Sable's again).
- **Motion vectors** treat structures and Flywheel's G-buffer pixels as still (camera motion only), as they treated them
  before as foreign pixels: the temporal upscaler and DLSS may trail on a fast ship or a turning windmill.
- **Lights on board** light their own structure by its block light (as with Sable's drawing) but are not the engine's
  directional light sources and light nothing around them.
- **Flywheel G-buffer materials:** no relief (parallax), no glow except a resource pack's emission, ambient occlusion as
  Flywheel bakes it into the colour, normal-map frame worked out from screen derivatives (no tangents in Flywheel's
  vertices). Textures other than the block atlas get flat, rough defaults.
- **Simulated's off-screen sub-level view** (its diagram screen) draws Sable's section buffers, which are empty while the
  engine draws sub-levels: that view shows block entities only. (Before this, with the engine on, sub-levels were
  probably not drawn at all: see below.)
- Joined glass, the End portal's and the Nether portal's looks are worked out from world positions; on a moving
  structure they may look wrong.
- Moving structures share the tracer's 65,536 instances with the terrain.

## Not verified, plainly

- Nothing has been run. Every behaviour above is from reading code: the engine's, Minecraft's, NeoForge's, Create's,
  Flywheel's and Sable's decompiled sources.
- **A finding from reading, not seen:** before this work, with the engine on, Sable's sub-levels' blocks were most likely
  not drawn at all. Sable compiles sub-level sections through the game's section compiler, which the engine made hollow
  for every section, and the engine meshed the plot chunks as terrain twenty million blocks away. If the owner has seen
  airships drawn with the engine on before this branch, this reading is wrong somewhere.
- Whether Flywheel's two shaders compile (written against Flywheel's include system and internal names). The engine's
  three structure vertex shaders do compile (`StructureShadersTest`); the programs were not linked.
- Whether the sub-level block entities' shapes are where Sable draws them (the camera move through Sable's extension is
  as Sable's own drawing does it; not seen), and whether a renderer that reads the world round the block draws right
  for a block in a plot.
- Whether `PipelineCompiler.create` is reachable by reflection in a real launch.
- Whether Flywheel's draws into the engine's G-buffer leave GL state as everything after expects (decision 3).
- Whether the G-buffer's five outputs are what Flywheel's draws write (draw buffers come with the G-buffer framebuffer).
- The look: whether Flywheel geometry and sub-levels look like terrain beside them (normals, sky light, sun side, shade).
- Sable's pose: that `renderPose()` with rotation point and scale puts the engine's drawing exactly where Sable's block
  entities are drawn (the sum agrees with Sable's own in the tests; the drawing was not seen).
- The read-back of Flywheel's shapes, its memory barrier, and whether the shapes are where the drawing is.
- Cost: none of it measured.

## To verify on the card

With Create, Create Aeronautics (with Sable and Simulated) and the owner's usual mods in `run/mods`, ray tracing on:

1. **Start.** The game starts with no error. With the engine on in a world, Flywheel's line on the F3 screen names the
   backend `aetheris:gbuffer`; with F10 off and the chunks rebuilt it names Flywheel's own again. The log has no
   "Aetheris's Flywheel backend could not..." line. Without Create, Flywheel and Sable installed the game also starts, and
   nothing of this appears.
2. **Create machines lit like terrain.** Near a run of shafts, cogs and a few machines in daylight: their sunlit sides
   brighter than their shaded sides in the same way the blocks beside them are, shadows of nearby blocks falling across
   them, no flat full-bright look, no dark outline. F8's layers (base colour, surface direction) show them as they show
   terrain. At night under a torch they are lit by the torch as the floor is.
3. **Flywheel's parts cast traced shadows.** A large cog or a windmill bearing in the sun: its shadow on the ground turns
   with it, a frame or two behind. Switch Flywheel Shadows off: those shadows go, everything else stays.
4. **Create windmill** (`-PdevCreate` builds one beside the showcase): the sails, a contraption, cast a turning shadow on
   the ground with rays on, and with Traced Shadows off (shadow maps). Note the frame time with and without the windmill
   in view, rays off (the maps are drawn every frame while it turns).
5. **Contraptions:** a mechanical bearing or piston moving a few blocks, and a minecart contraption: shadow follows,
   no shadow left behind where it was, no flicker.
6. **Flywheel in Lighting off:** the world rebuilds once; machines drawn as before (relit), no gap or doubled machine.
   On again: back to the engine's.
7. **An airship** (Aeronautics: assemble a small ship with glass windows, a lamp and some stairs): drawn, lit like the
   terrain, glass visible and see-through, its shadow on the ground and on its own deck (rays and maps), moving smoothly
   with no lag behind its block entities (propellers, lamps' block entities) and no shimmer. Fly it under a roof or into
   a cave: its sky light goes down (it darkens as Sable's own drawing darkens it).
8. **Moving Structures off:** the world rebuilds once; the ship is drawn by Sable again (relit), with no doubled ship;
   on again: the engine's. Do the same with F10 several times; no "left GPU memory allocated" line in the log.
9. **A single-block sub-level** (break a ship down to one block): drawn once (by Sable), casting the engine's shadow.
10. **Levitite** on a ship: plain model with Moving Structures on (known, see debt), Aeronautics' look with it off.
11. **The report** (`-Daetheris.devScreenshots`, or the overlay's full report): a "structures:" line with the ship's
    parts meshed and drawn; and the tracer's statistics line counting the moving structures.
12. **Simulated's diagram screen** of a ship: note what it shows (expected: block entities only, see debt).
13. **With ray-gaps' traced shadows:** water and glass on a ship are shaded by the ship and the world as the terrain's
    are (a ship's own deck shading its pool); a creature standing under a turning windmill's sails, and under a parked
    ship, is in their shadow, which turns with the sails; the hand goes dark walking into a ship's shadow; the light
    shafts are broken by a ship overhead. A chest or a sign on a ship casts a traced shadow that moves with it, and a
    Flywheel-drawn block entity (Create's) casts one shadow, not two.

The stray empty file `E:\Repos\WorldRender\MovingStructureFeed.java` in the main repository was written there by mistake
by a failed command during this work; it is not part of this branch and can be deleted.
