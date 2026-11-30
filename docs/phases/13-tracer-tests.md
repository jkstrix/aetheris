# Unit tests for the ray tracer (RT15)

Date: 2026-11-30. Item RT15 of `docs/open-items.md` ("no unit tests for `TracedSun`, `SunTracer`, `EntityCapture` or
the trace shaders"). Built on branch `tracer-tests`. Nothing here has been run in the game; everything below runs in
`./gradlew test`, which needs no graphics card.

## Tests

52 tests in five classes, all passing.

| Class | Tests | What it pins |
|---|---|---|
| `gfx/vk/TracedSunTest` | 13 | What `TracedSun` works out on the CPU before Vulkan sees it: the slabs (pieces rounded to 256 bytes, first fit, gaps joining up before and after so a whole block fits again, a new block only when none has room, a piece larger than a block refused, the count of bytes in use); the largest structure fitting a copy slab block and a frame's share of staging; which blended quads colour light (not water, portals or lava) and that they are copied byte for byte in order; a moving structure's quads copied with those with holes last; the table entry for every mix of solid, holed and stained-glass geometry, read back the way the ray shader's `quadAt` reads it (kind, address, first vertex of each triangle's quad); an entity's entry all zero; `MOST_INSTANCES` fitting Vulkan's 24-bit instance number; a section's vertex placed where it is relative to the camera (camera block and fraction, far from the origin); a moving structure's vertex turned about its own origin, scaled, and carried to where it was placed. |
| `gfx/vk/TraceShaderTest` | 13 | The tracer's compute shader (`TracedSun.SHADER`) compiles with shaderc, the game's compiler, with the mirror debug on and off; its bindings read back from the SPIR-V are exactly `TracedSun.BINDINGS`; the push constant block's members are at the offsets `trace()` writes and its size is `PUSH_BYTES`; the table and lights arrays have a 16-byte stride and two table elements make `TABLE_ENTRY_BYTES`; a vertex is `WORDS` words, `TerrainVertex.BYTES`; the `KIND_` numbers and the vertex flags the shader writes out as numbers agree with Java, and every `FLAG_` of `lib/terrain_frame.glsl` agrees with `TerrainVertex`; 63 lights in three numbers of 21 bits, read the same way by `lib/lighting.glsl`; the shader's corners of a triangle (both places it works them out) agree with the index list `quadIndices` writes; the normal packed by `trace/depth.comp` (10 bits) and the mirrored ray's direction packed by `trace/mirror.comp` (11 bits) unpack exactly in the tracer over the whole range; the sun's answer (quarters) and the six colour steps glass took survive one float at every extreme, at the bit positions the tracer writes and the divisors `terrain/resolve.frag` reads with. The engine's own trace shaders compile too: `depth.comp` and `mirror.comp` as the engine's Vulkan compute shaders with the bindings `TerrainRenderer.traceSun` gives them; `denoise.frag`, `bounce.frag` and `water.frag` for OpenGL with the textures the renderer binds. |
| `terrain/SunTracerTest` | 11 | The `SunTracer` side of `TerrainRenderer`, with a recording tracer over the fake device: a tracer set late is told of every section at once, its solid mesh in a buffer the tracer gave and the split of solid and holed vertices, stained-glass-only sections with no mesh; sections told of as they come, change and go; taking the tracer away moves the meshes back before closing it (none of its buffers is open at its close), and it is told nothing more; another tracer closes the first; the same tracer again is told nothing twice; closing the renderer closes the tracer; rays asked once a frame after the depth image is asked for at the frame's size, and the atlas sent once; no rays with no sun, shadows off or the engine's lighting off; no rays without a depth image and the maps read when there is no answer; a tracer that throws is not asked again and the frame goes on with the shadow maps until a tracer is set afresh; lights relative to the camera, at most the 63 nearest; mirrored and bounced rays asked for only when wanted, and said so in the last number. |
| `integration/EntityCaptureTest` | 11 | With the game's own entities (made with no level) and render types: the 16-chunk reach (`ENTITY_RAY_REACH` is 256), a ball and not a box, inclusive at the edge, measured where the entity is drawn this frame (interpolated), invisible entities never given; when the shapes are taken again (moved, turned, head turned, a tick passed, an arm swinging, another entity in reach) and not for a new frame alone; quads written down and lines, strips and text not; a model's quad written where the dispatcher's pose puts it, positions only; a block model's baked quad given in bulk is one quad; past the most quads nothing is written and only whole quads are given; the capture's limit and layout are what the tracer takes. |
| `integration/TracerSwitchTest` | 4 | Traced shadows switched on and off from the setting: made once and kept, let go of when off; a machine that cannot trace (no ray tracing, no Vulkan library, no Vulkan binding) is tried once and not every frame, and again only after the setting is switched off and on. |

### Taken out of production code to be tested

All behaviour-preserving, no public method renamed or changed:

- `TracedSun.Slab` is a static nested class given a `Supplier<VulkanDevice.Buffer>` for its blocks, in place of an inner
  class that called `TracedSun.this.buffer`.
- `TracedSun.BINDINGS` (package-private): the descriptor bindings the constructor made inline.
- `TracedSun.tints`, `tintedQuads`, `copyTinted`: `private` dropped.
- New package-private static methods in `TracedSun`, each the code that was inline before: `holedQuads` and
  `copyHoledLast` (from `structureStored`), `tableEntry` (from `place`), `kinds` (from `build`'s loop), `placeSection`
  and `placeMoving` (from `trace`'s two `forEachShown` lambdas), `quadIndices` (from the constructor).
- `EntityCapture.given` and `EntityCapture.mark` (package-private static): the reach test and the change mark that
  `update` had inline, the reach test once for each of its two loops.
- `integration/TracerSwitch` (new): the on, off and failed-to-start logic `AetherisClient.settings` had inline. The
  tracer is still given to the renderer inside the try, so a failure there counts as failing to start, as before.

### Test set-up

- The unit tests have two copies of LWJGL's classes: the game's, which the engine and the tests use, and one on the
  plain class path, which shaderc and the Vulkan binding load with. Each loads `lwjgl.dll`, and Java refuses the same
  file in two class loaders. `testing/TestNatives` loads the game's copy first and points the second at a folder of its
  own; called before shaderc is touched. In the game there is one class loader and none of this applies.
- `build.gradle`: shaderc's Windows natives are now on the test runtime class path (`testRuntimeOnly`), so the tests
  can compile shaders on a machine that has never run the game. (Before, shaderc only loaded in tests because a dev run
  had left `shaderc.dll` in the LWJGL temp folder.)

## Bug found

- **Names over entities cast traced shadows.** `EntityCapture` kept every quad the game's renderers drew, and the name
  the game writes over an entity (another player in multiplayer, a named creature you look at, an armour stand whose
  name is shown) is quads too: its letters and the dark plate behind them. In game: a floating dark rectangle in the
  shadow of a player or named creature, above its head's shadow, wherever the sun or a lamp throws it. Fixed: text
  render types (the game's `text...`, and NeoForge's `neoforge_text...`, which replace the game's letters) are left
  out. The test `quadsAreWrittenDownAndLinesStripsAndTextAreNot` found NeoForge's names, which a first fix missed.
  Not yet seen in game.

## Seen while testing, not changed

- **At the instance limit the entities go first.** `trace` places every section and moving structure before the
  entities' one instance; with 65,536 of those, entities get none and every entity loses its traced shadow at once.
  Which sections are dropped is the hash map's order, not the farthest (the comment at `MOST_INSTANCES` may read as if
  it were). A 32-chunk view has about 28,000, so this needs a much longer view.
- **The reach is measured two ways.** `EntityCapture` measures where the entity is drawn this frame (interpolated);
  `AetherisClient.shadowsEntity`, which takes away the round patch, measures where it is this tick. An entity crossing
  256 blocks can be a frame without either shadow. Too far off to see.
- **A structure too large for one frame's room would hold up all after it.** `build` stops for the frame when the
  next structure in line does not fit what is left of the staging or the build scratch, and the line is oldest first.
  The staging case cannot happen (the largest structure, 2^18 quads, is under a frame's share: tested); the scratch
  case depends on what the driver asks for a structure that large, which only a card can say.

## Not tested, and why

- **Anything that needs Vulkan.** `TracedSun` cannot be made without a device with ray tracing (its constructor makes
  buffers, structures and the pipeline), so what happens inside it frame by frame is not run: `sectionStored`'s choice
  between a shared and an unshared mesh buffer, building, the per-frame instance count at the limit, entity structure
  rebuilds, the hand-over between OpenGL and Vulkan, retiring arena buffers. The pieces those are made of are tested
  above; `StructureBookTest` already covered what waits, is built, shown and destroyed.
- **What the shaders compute.** Compiling proves they are valid GLSL with the expected interfaces; whether a ray is
  stopped, a tint right or a shadow soft is for the game.
- **A whole entity capture.** `EntityCapture.update` needs the running game (its level and entity renderers); its
  parts are tested.
- **Shaderc off Windows.** The natives added are Windows' only, as the game's are; `TraceShaderTest` is skipped on any
  other system.
