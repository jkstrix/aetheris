# Phase 1, milestone 1B: terrain data

Status: built, unit tested, and run in a world on an RTX 5090. The engine now keeps its own meshes of the world's terrain on the GPU. It still draws nothing: that is milestone 1C.

## What exists

| Area | Classes | Notes |
|---|---|---|
| Vertex format | `mesh.TerrainVertex` | 24 bytes: position, material id, atlas UV, colour, block and sky light, ambient occlusion, flags, octahedral normal, tangent angle |
| Quad collection | `mesh.QuadWriter`, `mesh.SectionMesh` | Computes each quad's tangent and mirror flag from its positions and UVs |
| Mesher | `integration.terrain.McTerrainSource`, `QuadSink`, `UnshadedRegion` | Runs Minecraft's own block and fluid tessellation into the engine's vertex sink, on worker threads, from a render-thread snapshot |
| Mesh storage | `terrain.GeometryArena` | 64 MiB buffers shared among sections, released when empty |
| Uploads | `terrain.UploadRing` | Persistently mapped staging buffer, GPU-side copies, one fence per frame |
| Streaming | `terrain.TerrainStreamer` | Tracks sections, schedules nearest first, bounds snapshot time per frame, uploads results |
| Game hooks | `mixin.ViewAreaMixin`, `mixin.LevelRendererMixin` (`allChanged`, `setLevel`), `ChunkEvent.Load` / `Unload` | All additive |
| Run configuration | `gradlew runClientWorld -Pworld="New World"` | Opens a world straight away |

## Decisions made while building

- **Minecraft's tessellation is reused, not reimplemented.** `BlockRenderDispatcher.renderBatched` and `renderLiquid` write into the engine's `VertexConsumer`. Every mod's block models, NeoForge model data, render-layer choices, tints, fluids (including `IClientFluidTypeExtensions.renderFluid`) and `AddSectionGeometryEvent` geometry therefore come out as they do in vanilla. This resolved research items R-1.1, R-1.3 and R-1.4 without needing to copy vanilla's ambient occlusion or fluid maths.
- **Ambient occlusion is stored separately from colour.** Block quads arrive through `putBulkData`, which the sink overrides: Minecraft multiplies per-corner brightness into the colour; the engine stores it as its own byte.
- **Directional shade is removed at the source.** Meshing reads the world through `UnshadedRegion`, whose `getShade` returns 1, so no face is pre-darkened. The engine will light from normals.
- **The vertex is 24 bytes, not the 20 the performance strategy estimated.** Ambient occlusion, flags and the tangent needed four more bytes. Still a quarter smaller than vanilla's 32.
- **Sections waiting for a neighbouring chunk are parked** and re-queued when a new chunk arrives, so they cannot crowd ready sections out of each frame's candidates.
- **Not done as planned: mesh buffers are ordinary OpenGL buffers, not memory shared with Vulkan.** The shared path exists and is tested (`gfx.vk.VulkanDevice`, `gfx.gl46.Gl46Sharing`), but the Vulkan device is not yet a permanent part of the engine. All mesh buffers are created in one place (`GeometryArena.allocate`), which is where the switch will be made in Vulkan step V2.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | Pass, including nine new tests: vertex packing round trips, tangents, arena, upload ring, streamer behaviour and ordering |
| Meshing a real world | Dev client opened into the test world | 3,379 sections meshed of 14,616 known; 8,057,300 vertices; 184 MB in 3 buffers; 3.61 ms per mesh on 30 threads; no errors |
| Mixins apply | Client started | No mixin error |

**Not verified:** that the meshes are correct to look at. Nothing draws them yet. Vertex counts and sizes are plausible, but a wrong position scale, colour order or winding would not show until milestone 1C. Also not run beside any other mod.

## Performance observations (one run, not a benchmark)

- About 15 seconds from joining the world to all terrain meshed, roughly 225 sections a second. With 30 workers at 3.6 ms per mesh the workers are not the limit; the render thread's snapshot budget (1.5 ms a frame) is. To be tuned with measurements in 1C, when the effect is visible.
- 5,991 of the known sections were waiting for neighbours. Those are the outermost chunks of the loaded area, which vanilla does not render either.
- 54 KB of mesh per meshed section on average.

## Risks remaining

- Mesh correctness is unproven until it is drawn.
- Workers read light live while meshing, as vanilla's do. A section meshed during a light update is re-meshed by the dirty notification that follows.
- Mods' additional section geometry is rendered against the unmodified region, so it keeps whatever shading its renderer applies.
- Every chunk is meshed twice while the engine is on: once by vanilla (still drawing) and once by the engine. That ends in 1C when vanilla's terrain is hollowed.

## Technical debt introduced

- Material id is written as 0 for every vertex. The material table arrives in phase 2; `QuadSink.putBulkData` receives each `BakedQuad`, which is where the sprite-to-material lookup will go.
- No budget enforcement on the `MESH` category: nothing is evicted when it is over.
- A section's mesh larger than the upload ring (64 MiB) is dropped with one log line.
- Sable plot chunks are not filtered out of the chunk events yet (research item for phase 10; no effect without Sable).
