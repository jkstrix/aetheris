# Create and Create Aeronautics integration

Deliverable 9 of 10. Verified against Create 6.0.10, Flywheel 1.0.6, Sable 2.0.6 and Create Aeronautics 1.3.2 (with Simulated and Offroad) in `docs/analysis/02` and `05`, cited as [A2] and [A5].

## 1. Requirement

Contraptions, kinetic machinery, airships and other moving structures are first-class: they cast and receive shadows, appear in reflections, contribute to global illumination, take coloured light and sit correctly in fog and water. They never fall back to a simplified path, and they stay stable while moving, rotating, loading, unloading and changing dimension.

## 2. How these mods render today

**Flywheel.** Draws from `LevelRendererMixin` at `popPush("blockentities")`, into whatever framebuffer is bound, with one already-lit colour output. `Engine` has `render` and `renderCrumbling` only: no depth-only pass, no extra outputs, no second view ([A2] A1 to A4). A third-party backend can be registered with `SimpleBackend.builder().engineFactory(…).priority(…).supported(…).register(id)` in the mod constructor ([A2] A2).

**Create.** Contraptions draw twice over when a Flywheel backend is on: an instanced structure inside a `VisualEmbedding`, plus a vanilla-path half for non-visualised block entities and actors. With the backend off, the structure is drawn through `SuperByteBuffer.renderInto` for each chunk layer. Rotation of kinetic parts is computed in the vertex shader from speed and time, so it cannot be reproduced on the CPU ([A2] B1, B2).

**Sable.** A sub-level's blocks are vanilla chunks in a far-away plot of the same `ClientLevel`. Sable compiles vanilla `RenderSection`s for them and draws them from inside `LevelRenderer.renderSectionLayer` with the vanilla chunk shader and a replaced model-view. Light is the normal light engine at plot coordinates plus one sky scale per sub-level. Flywheel visuals on a sub-level are in one `VisualEmbedding` ([A5] §1 to §4).

**Aeronautics, Simulated, Offroad.** Extra chunk render types for levitite, a balloon overlay drawn into its own framebuffer and composited by a post pipeline that samples main colour and depth, ropes and springs as block entity draws, an off-screen sub-level renderer for a diagram screen ([A5] §7).

## 3. Staged integration

Each stage is complete and shippable. No stage breaks what the previous one showed.

### Stage 0: correct by construction (phase 1 onward)

Nothing is integrated yet, and everything renders.

- Flywheel, Create's vanilla-path draws, and Sable's sub-level draws all write the main target and the shared depth buffer. Lane A picks them up ([00](00-rendering-architecture.md) §5.3).
- Flywheel's Hi-Z culling reads main depth, which contains engine terrain, so machines behind terrain are culled correctly.
- Flywheel-visualised block entities are not drawn twice. Flywheel filters them in vanilla's `SectionCompiler.handleBlockEntity`, and hollow terrain keeps that part of vanilla compilation running, so the engine's mesher does not need to call `VisualizationHelper.tryAddBlockEntity` itself.
- Sable plot sections are not owned by the engine (`SubLevelContainer.inBounds`), so they are meshed and drawn by Sable as today. The engine also skips plot chunks announced through `ChunkEvent.Load`.

In this stage moving structures are lit by their own shaders, receive no engine shadows and cast none. That is the state the brief forbids as an end state, so stages 1 to 3 are not optional.

### Stage 1: moving structures as renderable worlds (phase 10)

The engine meshes the block structure of each sub-level and contraption with its own mesher and draws it in every pass with the structure's transform.

**Sable sub-levels.**

- Enumerate with `SubLevelContainer.getContainer(ClientLevel).getAllSubLevels()`; track add and remove with `SubLevelContainer.addObserver(SubLevelObserver)`, registered from `ForgeSableSubLevelContainerReadyEvent`.
- Block data is ordinary chunk data at plot coordinates; `RenderRegionCache` works there unchanged. Mesh in plot coordinates and apply the full pose at draw time.
- Pose: `ClientSubLevel.renderPose(partialTick)`, taken once per sub-level per frame on the render thread and copied, since it returns a shared mutable object. The same copy is used for the camera view, every cascade, reflections and motion vectors. The previous frame's matrix is kept per `getUniqueId()`.
- Dirty notifications arrive through Sable's reroute of `ViewArea.setDirty`. To receive them without replacing Sable's renderer, the engine wraps the dispatcher: an `@Inject(RETURN)` on `SubLevelRenderer.getDispatcher()` returns a delegating `SubLevelRenderDispatcher` that forwards every call to Sable's own dispatcher and observes `createRenderData`, `resize`, `setDirty`, `rebuild` and `close`.
- The wrapper suppresses only the forwarded `renderSectionLayer` draw for the standard chunk layers when the engine is active and the call is for the main view. Sable's vanilla meshes continue to exist, so Simulated's off-screen `SimpleSubLevelGroupRenderer` and Aeronautics' levitite layers keep working. This costs double meshing for sub-levels, which are small.
- Block entities on sub-levels stay with Sable's `renderBlockEntities`, which needs those vanilla sections.

Delegating rather than replacing is a deliberate change from the route [A5] recommends. Replacing would require reimplementing block entity rendering against Sable's internal types and would empty the two bundled-mod views named above.

**Create contraptions.**

- Enumerate with `ContraptionHandler.loadedContraptions.get(level)`.
- Blocks from `Contraption.getBlocks()` and the virtual level from `getOrCreateClientContraptionLazy().getRenderLevel()`; re-mesh when `structureVersion()` changes.
- Transform by the recipe in `ContraptionVisual.setEmbeddingMatrices`: translate to the lerped position, then `applyLocalTransforms(poseStack, partialTicks)`.
- While the engine draws a contraption's structure, Create's own structure draw for it is skipped. For the instanced path that happens naturally in stage 2 (the engine's backend draws the model). For the backend-off path the engine filters its lane classification so the vanilla-path structure does not double up (research item R-10.2 fixes the exact suppression point).

After stage 1, the block structure of every moving thing casts and receives engine shadows, appears in reflections and voxel volumes, and is lit by the deferred pass.

### Stage 2: Flywheel geometry in the G-buffer and shadows (phase 10)

Kinetic parts, block entity visuals and contraption actors are Flywheel instances. To light and shadow them properly the engine provides a Flywheel backend.

- Registered in the mod constructor through `SimpleBackend.builder()`; `supported` returns true only while the engine is active; priority above the built-in backends so it is the default when the user's Flywheel config is `DEFAULT` ([A2] A2). `BackendManager` has no setter, so a user who has forced a backend in Flywheel's config keeps it and stays in lane A for Flywheel geometry.
- The backend implements `Engine`: instancers, instance buffers and model meshes live in the engine's `gfx` buffers, and draws are indirect.
- `Engine.render(RenderContext)` records the camera view. The engine then draws the same instance data in each of its own passes: G-buffer with material outputs, each shadow cascade, and reflection views. Flywheel's API has no multi-view concept; the engine's backend does not need one, because it owns the data.
- Instance types are Flywheel's (`TRANSFORMED`, `POSED`, …) and Create's four (`ROTATING`, `SCROLLING`, `SCROLLING_TRANSFORMED`, `FLUID`). Each instance type supplies its own vertex GLSL through Flywheel's `InstanceType` and `MaterialShaders` API; the backend compiles those sources into its own pipeline, as the built-in backends do. Create's rotation maths therefore runs unchanged.
- Embeddings (`VisualEmbedding`) carry the transform of a contraption or sub-level; the backend applies them and supplies light from the engine's volumes instead of Flywheel's `LightStorage`.
- Flywheel's `Material` texture maps to an engine material id ([04](04-material-system.md) §3).

This is a large piece of work. It is the only supported route that keeps instancing and gives kinetic geometry real G-buffer and shadow passes ([A2] B6).

### Stage 3: remaining vanilla-path draws (phase 10)

Non-visualised block entities and contraption actors drawn through `MultiBufferSource`, Aeronautics' ropes and burners, and Offroad's wheels use vanilla render types. They reach the G-buffer through lane B shader capture ([03](03-shader-architecture.md) §7). Custom shaders that cannot be captured stay in lane A and are listed in the compatibility report.

## 4. Lighting on moving structures

| Concern | Design |
|---|---|
| Sun and moon shadows on a moving structure | It is drawn in the cascades with its own transform; cascades are texel-snapped in light space so a moving caster does not make the static scene shimmer |
| Sky light | Sable's plot light ignores the surrounding world. For direct sun the engine uses real shadow maps and ignores it. For ambient sky it uses `ClientSubLevel.getLatestSkyLightScale()` until the voxel volume covers the structure, then the volume |
| Block light on board | Read from the light engine at plot coordinates at mesh time, as Sable does |
| Coloured lamps on a ship | Flight Goggles Compat already re-projects their Veil lights to world space each frame ([07](07-flight-goggles-compat-lighting.md) §1) |
| Coloured lamps on a contraption | No Veil light; block-state colour from emitter data, seeded into the volume at the contraption's transformed position |
| Normals | Meshed in local space, transformed at draw time; vanilla's baked directional shade is never used, so nothing goes wrong when the structure rotates |

## 5. Temporal stability

| Problem | Cause | Measure |
|---|---|---|
| Shadow jitter on a moving ship | Pose sampled at different partial ticks in different passes | One pose copy per structure per frame, used by every pass |
| Shadow shimmer on the ship's own deck | Cascade texel grid moves relative to the ship | A structure large enough on screen gets a local shadow map fitted in its own space, where it is static |
| Reflection instability | No motion vectors for moving geometry | Per-structure previous transform gives correct motion vectors for the engine's draws |
| Lighting pop-in when chunks of a ship load | Sections arrive one at a time | A structure's sections are uploaded as one transaction: the new set becomes visible in a single frame |
| Pop on split or finalise | Sable recreates render data and assigns a new id on split | Mesh ranges are keyed by plot section, not by sub-level id, and are carried across a recreate when the block data is unchanged |
| Dimension change | Client level replaced | Level lifetime destroys all renderable worlds and rebuilds; Sable has no teardown of its own render data on level replace ([A5]), so the engine does not rely on one |

## 6. Aeronautics, Simulated and Offroad specifics

| Feature | Handling |
|---|---|
| Levitite chunk render types (`aeronautics:levitite`, `aeronautics:levitite_ghosts`) with a Veil tessellation shader | Left to Sable's draw through the delegating dispatcher; lane A |
| Balloon hot-air overlay: own framebuffer, composited by a post pipeline sampling `minecraft:main` colour and depth | Shared depth makes its depth input correct. Its colour input is the main target at that stage, which holds lane A colour, not the lit scene. Research item R-10.3 decides whether to feed it the resolved scene |
| Burner flame drawn immediately inside a block entity renderer, leaving depth test off | Covered by the GL state restore at each handoff ([05](05-compatibility-layer.md) §6) |
| Simulated's `EndSeaFadeTransformer` on chunk vertex shaders | Applies to vanilla chunk shaders, which draw nothing for owned sections. The effect is absent on engine terrain; noted in the compatibility report |
| Simulated's off-screen sub-level renderer | Keeps working because Sable's vanilla meshes are kept |
| Ropes, springs, glue; Offroad wheels | Block entity draws; stage 3 |
| Offroad's borehead break overlays in `LevelRenderer.destructionProgress` | Vanilla crumbling path; lane A |

## 7. Threading

- Sub-level containers, plots and poses are unsynchronised and owned by the client thread, which is the render thread. The engine reads them only there and snapshots block data for workers exactly as it does for normal chunks.
- `renderPose` and `Sable.HELPER.projectOutOfSubLevel` are never called from workers.
- Sable can deliver `setDirty` off the render thread ([A5] §9d). The delegating dispatcher's observer only enqueues.
- Flywheel runs its frame plan on its own executor and blocks in `render` until it is done. The engine's backend follows the same contract.

## 8. Risks

| Risk | Mitigation |
|---|---|
| `SubLevelRenderDispatcher` is marked internal and may change | One small delegating class; `require = 0`; on mismatch the engine falls back to stage 0 for sub-levels |
| A user-forced Flywheel backend bypasses the engine's backend | Detected and reported; those instances stay in lane A |
| Create updates its instance GLSL | The backend compiles whatever Create supplies through Flywheel's API; no Create shader text is assumed |
| Double meshing of sub-levels | Accepted; measured in phase 11 |
