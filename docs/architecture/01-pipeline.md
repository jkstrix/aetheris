# Rendering pipeline

> **Status (2026-12-02).** The design of 2026-11-28. Three things here were not built: the Distant Horizons pass and its
> LOD G-buffer (Distant Horizons is not used; far terrain is the engine's own, [14](14-own-far-terrain.md)); the voxel
> volume; and the render graph as what runs the frame (section 2): the frame is a fixed sequence in
> `terrain.TerrainRenderer` at the anchors of section 1, and the graph runs only in the start-up check of the two APIs.
> The rays are traced on Vulkan ([00](00-rendering-architecture.md), section 9.1). What is open is in the
> [engineering work list](../engineering-work-list.md).

Deliverable 2 of 10. The frame as a sequence, the render graph, and what each pass reads and writes.

## 1. Frame sequence

Left column: what vanilla and other mods do, in the order verified in `docs/analysis/01` §1. Right column: what Aetheris does at each anchor.

```
VANILLA / OTHER MODS                               AETHERIS
────────────────────────────────────────────────────────────────────────────────────────
RenderFrameEvent.Pre                               begin frame
                                                     advance staging rings, read back queries
                                                     snapshot Veil light list
                                                     snapshot sub-level and contraption poses
GameRenderer.renderLevel
└ LevelRenderer.renderLevel  ── HEAD ───────────►  capture camera, view, projection
  light updates                                      update section streaming and uploads
  clear, sky  (AFTER_SKY)                            compute culling (camera + each cascade)
  setupRender, compileSections                       shadow cascades            [own targets]
  │                                                  voxel volume update        [own targets]
  ├ renderSectionLayer(solid) ── HEAD ─────────►   G-buffer: opaque terrain    [shared depth]
  │   Distant Horizons renderLods()  (HEAD too)      Distant Horizons LODs → LOD G-buffer (phase 8)
  │   vanilla draws nothing for owned sections       copy terrain depth
  │   Sable draws sub-levels (lane A until ph.10)
  │   AFTER_SOLID_BLOCKS
  ├ renderSectionLayer(cutoutMipped), (cutout)     (nothing; cutout terrain was in the G-buffer pass)
  ├ entities            (AFTER_ENTITIES)           lane A or lane B pixels land in main / G-buffer
  ├ Flywheel Engine.render
  ├ block entities      (AFTER_BLOCK_ENTITIES)
  ├ outlines, destroy progress, buffer flushes
  ├ renderSectionLayer(translucent) ── HEAD ───►   OPAQUE RESOLVE
  │                                                  Hi-Z, screen-space AO and indirect
  │                                                  clustered deferred lighting → HDR scene
  │                                                  sky and atmosphere behind geometry
  │                                                  reflections (SSR / probes / voxel)
  │                                                  opaque fog and volumetrics
  │                                                clear main colour to (0,0,0,0), keep depth
  │                                                own translucents: water, glass → HDR scene
  │   vanilla translucent layer: nothing owned
  │   AFTER_TRANSLUCENT_BLOCKS
  ├ particles (AFTER_PARTICLES), clouds, weather   accumulate into the cleared main colour
  └ TAIL: Veil light pass + composite              adds Veil light on Veil-lit pixels into main
AFTER_LEVEL  ───────────────────────────────────►  COMPOSITE AND POST
                                                     HDR scene + foreign translucent layer
                                                     volumetric clouds and fog over translucents
                                                     exposure, bloom, anti-aliasing, tonemap
                                                     write result to main colour (alpha 1)
hand, GUI                                          (vanilla; hand is lane A)
RenderFrameEvent.Post                              end frame, publish statistics
```

## 2. Render graph

Passes are nodes; textures and buffers are edges. The graph is rebuilt when settings or resolution change, and compiled once per rebuild: unused passes are culled, transient resources are given lifetimes, and resources with disjoint lifetimes share memory.

```mermaid
flowchart TD
  subgraph PRE["renderLevel HEAD"]
    CULL[Compute culling] --> SHADOW[Shadow cascades]
    VOX[Voxel volume update]
    LIGHTVOL[Coloured light volume]
    VOX --> LIGHTVOL
  end
  subgraph OPAQUE["solid layer HEAD"]
    CULL --> GBUF[G-buffer terrain]
    DH[Distant Horizons LODs] --> LODG[LOD G-buffer]
    GBUF --> TDEPTH[Terrain depth copy]
  end
  FOREIGN[[Vanilla and mods draw opaque]] --> MAIN[(Main colour + shared depth)]
  GBUF --> MAIN
  subgraph RESOLVE["translucent layer HEAD"]
    MAIN --> HIZ[Hi-Z pyramid]
    HIZ --> SSAO[AO and screen-space indirect]
    GBUF --> LIGHT[Clustered deferred lighting]
    LODG --> LIGHT
    SHADOW --> LIGHT
    LIGHTVOL --> LIGHT
    SSAO --> LIGHT
    TDEPTH --> LIGHT
    MAIN --> LIGHT
    LIGHT --> SKY[Sky and atmosphere]
    SKY --> REFL[Reflections]
    REFL --> FOGO[Fog and volumetrics]
    FOGO --> HDR[(HDR scene)]
    HDR --> WATER[Own translucents: water, glass]
  end
  FTRANS[[Vanilla and mods draw translucent]] --> LAYER[(Foreign translucent layer)]
  subgraph FINAL["AFTER_LEVEL"]
    WATER --> COMP[Composite]
    LAYER --> COMP
    COMP --> CLOUDS[Volumetric clouds]
    CLOUDS --> AA[Anti-aliasing]
    AA --> BLOOM[Bloom]
    BLOOM --> TONE[Exposure and tonemap]
    TONE --> OUT[(Main colour)]
  end
```

## 3. Targets

| Target | Format | Owner | Contents |
|---|---|---|---|
| Main colour | RGBA8 | vanilla | Lane A colour; later the foreign translucent layer; finally the tonemapped frame |
| Shared depth | vanilla's (`DEPTH_COMPONENT` float, or `DEPTH32F_STENCIL8` with stencil) | vanilla | Depth of everything, engine terrain included |
| GB0 albedo | RGBA8 sRGB | engine | Base colour; alpha is cutout coverage |
| GB1 normal | RGB10_A2 | engine | View-space normal, octahedral in RG; B and A carry flags |
| GB2 material | RGBA8 | engine | Roughness, metallic, ambient occlusion, material flags (captured bit, emissive class, subsurface class) |
| GB3 light | RGBA8 | engine | Vanilla block light and sky light (0 to 15 each, with smooth-light fractions), emissive strength |
| Terrain depth copy | R32F | engine | Depth after the terrain pass, for lane detection |
| LOD G-buffer | same layout as GB0 to GB3, own DEPTH32F | engine | Distant Horizons terrain (phase 8) |
| Hi-Z pyramid | R32F mip chain | engine | Max depth per texel, for culling and ray march |
| HDR scene | R11G11B10F, RGBA16F where alpha is needed | engine | Linear scene radiance |
| Shadow cascades | DEPTH32F array, reverse-Z | engine | Sun or moon depth |
| Shadow colour | RGBA8 array | engine | Tint from translucent occluders (coloured shadows) |
| Voxel occupancy | R8UI 3D, cascaded | engine | Solid cells around the camera |
| Voxel radiance | RGBA16F 3D, cascaded | engine | Coloured light volume |

GB1 and GB2 are laid out so that locations 1 and 2 of the framebuffer hold albedo-compatible and normal-compatible data in the order Veil's dynamic buffers use (albedo at 1, normal at 2, [A4]). This keeps the option of letting Veil-patched and Flight Goggles Compat-patched shaders write straight into the engine's G-buffer. Whether that binding is adopted is decided in phase 9 (research item R-9.1).

## 4. Passes

| Pass | Reads | Writes | Notes |
|---|---|---|---|
| Compute culling | section bounds, Hi-Z of last frame, frustum planes | indirect command buffers and counts | One dispatch per view: camera plus one per cascade |
| Shadow cascades | geometry arena, culling output | cascade depth and colour | Texel-snapped, stable under rotation. Renderable worlds drawn with their own transforms |
| Voxel volume update | section block data | occupancy volume | Incremental: only sections that changed |
| Coloured light volume | occupancy, emitter list | radiance volume | Compute propagation, a few iterations per frame |
| G-buffer terrain | geometry arena, material table, atlases | GB0 to GB3, shared depth | Solid and cutout in one pass; cutout uses alpha test |
| Opaque resolve: lighting | G-buffer, terrain depth copy, main colour, cascades, light clusters, volumes | HDR scene | Lane A pixels pass through, decoded to linear |
| Sky and atmosphere | depth, sun and moon state | HDR scene where depth is far | Replaces vanilla sky from phase 7 |
| Reflections | HDR scene, Hi-Z, G-buffer, probes, voxel volumes | HDR scene | Roughness-aware; falls back screen → probe → voxel → sky |
| Own translucents | HDR scene (copied for refraction), depth | HDR scene | Water, glass, ice |
| Composite | HDR scene, foreign layer | HDR scene | `scene × (1 − a) + layer` after decoding the layer |
| Post | HDR scene | main colour | Exposure, bloom, anti-aliasing, tonemap, dither |

## 5. Known ordering limit and its refinement

The foreign translucent layer is composited over the engine's own water and glass as a whole layer. A particle behind a pane of the engine's glass therefore draws over it.

Planned refinement (phase 6): the engine writes its nearest translucent depth to a texture before clearing the main colour, and the composite compares the foreign layer's depth (vanilla particles write depth) per pixel. Foreign translucents that do not write depth stay layer-ordered.

## 6. Anti-aliasing and motion vectors

Temporal anti-aliasing needs every renderer to draw with the same sub-pixel jitter. Foreign geometry takes its projection from `GameRenderer`, so jitter must be applied there, to the matrix handed to `renderLevel`. That is an additive change to a value, not a redirect, but it affects every mod's rendering and so is treated as its own risk (R-11.2). Until it is proven, the engine uses spatial anti-aliasing (SMAA-class) which needs no jitter.

Motion vectors for terrain come from the previous frame's view-projection and each renderable world's previous transform. Foreign geometry has no motion vectors in lane A; the temporal passes treat those pixels as disoccluded when their reprojected depth disagrees.
