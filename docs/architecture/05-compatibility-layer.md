# Compatibility layer

> **Status (2026-12-02).** Distant Horizons is not used ([14](14-own-far-terrain.md)): its rows here, and document 06,
> are kept as the record of a design that was not built. Each other mod is reached as section 4 of
> [00](00-rendering-architecture.md) now says (only once it is known to be loaded, every call catching
> `LinkageError`), not through a `compat.api` interface, which was not made. What is open is in the [engineering work list](../engineering-work-list.md).

Deliverable 6 of 10. How Aetheris coexists with Minecraft, NeoForge and other mods in general. The three hard-requirement integrations have their own documents: [06](06-distant-horizons.md), [07](07-flight-goggles-compat-lighting.md), [08](08-create-and-aeronautics.md).

## 1. Rules

1. **Additive hooks only.** No `@Overwrite`, and no `@Redirect` on a call another analysed mod also targets. Injections are `@Inject`, or MixinExtras wrappers that chain. Veil and Sable inject into the same methods with `require = 1`; removing or rewriting a target stops the game at mixin apply ([A4], [A5] §9a).
2. **Every hook is gated.** A mixin's first statement checks `EngineController.isActive()` and returns to vanilla behaviour when it is false.
3. **Mixins are thin.** A mixin method calls one method on an integration class and contains no logic of its own.
4. **Optional mods are isolated.** Classes that reference another mod's types are loaded only after `ModList.get().isLoaded(id)` and only through a `compat.api` interface. Mixins that target another mod are in a separate mixin config selected by a config plugin, and are `@Pseudo` with `require = 0` so an updated mod degrades rather than crashes.
5. **Unknown renderers are safe by default.** Anything the engine does not know about draws into the main target and is picked up by lane A ([00](00-rendering-architecture.md) §5.3).
6. **Version guards.** Each compat module records the mod version it was verified against and logs once when it runs against another.

## 2. Mixin inventory

Planned mixins, with the verified target for each. "Phase" is when it is introduced.

| Target | Member | Kind | Purpose | Phase |
|---|---|---|---|---|
| `LevelRenderer` | `renderLevel(DeltaTracker, boolean, Camera, GameRenderer, LightTexture, Matrix4f, Matrix4f)` | `@Inject(HEAD)` | Capture frame state; run pre-passes | 1 |
| `LevelRenderer` | `renderSectionLayer(RenderType, double, double, double, Matrix4f, Matrix4f)` | `@Inject(HEAD)` | Terrain G-buffer at `solid`; resolve at `translucent` | 1 |
| `LevelRenderer` | `allChanged()` | `@Inject(TAIL)` | Reset section storage | 1 |
| `LevelRenderer` | `setLevel(ClientLevel)` | `@Inject(TAIL)` | Level lifetime | 1 |
| `SectionCompiler` | `compile(SectionPos, RenderChunkRegion, VertexSorting, SectionBufferBuilderPack, List)` | `@WrapWithCondition` on `renderBatched`, `renderLiquid` | Hollow vanilla terrain for owned sections | 1 |
| `ViewArea` | `setDirty(int, int, int, boolean)` | `@Inject(HEAD)`, priority below Sable's | Section dirty notifications | 1 |
| `GameRenderer` | `renderLevel(DeltaTracker)` | `@Inject` after the hand | Late composite that must include the hand | 5 |
| `ShaderInstance` | construction | `@ModifyVariable` on source | Lane B: extra outputs on vanilla core shaders | 2 |
| `LightTexture` | — | read only, no mixin | Lightmap is sampled as a texture | 3 |
| `FogRenderer` | — | no mixin; `ViewportEvent.RenderFog` | Take fog away from vanilla | 7 |
| Sable `SubLevelRenderer` | `getDispatcher()` | `@Inject(RETURN)` wrapping the result | Sub-levels as renderable worlds. **Not built**: plot sections are kept hollow instead (docs/phases/13-create-and-sub-levels.md, decision 4) | 10 |
| `LevelRenderer` | `setSectionDirty(int, int, int, boolean)` | `@Inject(HEAD)` | Dirty notifications for Sable's plot sections, which Sable takes out of `ViewArea.setDirty` | 10 |
| `SectionCompiler` | `compile(...)` | the three `@WrapWithCondition`s above, with the section's position (`@Local`) | Plot sections hollow only while the engine draws sub-levels | 10 |
| Distant Horizons internals | see [06](06-distant-horizons.md) §6 | `@Inject(HEAD, cancellable)` | Shadow pass flag, ungated post passes | 8 |

There is no mixin into Flywheel, Create, Veil or Flight Goggles Compat.

## 3. Events used

| Event | Bus | Use |
|---|---|---|
| `RenderFrameEvent.Pre` / `.Post` | game | Frame begin and end |
| `RenderLevelStageEvent` (`AFTER_LEVEL`) | game | Composite and post |
| `ChunkEvent.Load` / `.Unload` | game | Section tracking |
| `LevelEvent.Unload` | game | Level lifetime |
| `ClientTickEvent` | game | Tick-rate work: pose history, budget shedding |
| `RegisterClientReloadListenersEvent` | mod | Materials, environments, shaders |
| `TextureAtlasStitchedEvent` | mod | Sprite rectangles for companion atlases |
| `RegisterKeyMappingsEvent` | mod | Engine toggle and debug keys |
| `RegisterGuiLayersEvent` | mod | Debug overlay |
| `ViewportEvent` subclasses | game | Fog and camera values |

## 4. Incompatible mods

| Mod id | Policy |
|---|---|
| `sodium`, `embeddium` | Engine stays in `VANILLA`. They replace the chunk renderer the engine hooks. |
| `iris`, `oculus`, `optifine` | Engine stays in `VANILLA`. Shaderpack hosts. |

The reason is shown once on the title screen and on the debug overlay. The engine does not disable or interfere with those mods.

## 5. Coexistence with renderers that are not incompatible

| Mod | What it does to the frame | How it coexists |
|---|---|---|
| Veil | Rewrites vanilla shaders for dynamic buffers; light pass and composite at `renderLevel` TAIL; forces a chunk rebuild when its normal buffer toggles | Its injections are untouched (rule 1). Its composite lands in the foreign layer. See [07](07-flight-goggles-compat-lighting.md). The engine's mesher does not use vanilla's baked face shade, which Veil flattens while its normal buffer is on. |
| Flywheel | Draws at `popPush("blockentities")`; Hi-Z against main depth; OIT binds its own framebuffer with main depth, then composites to main | Shared depth makes its culling and depth correct. See [08](08-create-and-aeronautics.md). |
| Distant Horizons | Draws at `renderSectionLayer` HEAD into its own framebuffer, then copies colour to main | See [06](06-distant-horizons.md). |
| Sable | Draws sub-levels inside `renderSectionLayer` | Lane A until phase 10. See [08](08-create-and-aeronautics.md). |
| Dailies | Reads the main target after each frame during a video export; resizes the main target at export start; fixes the time step; can cancel `renderSectionLayer` and replace the sky clear | Ten requirements, D1 to D10, in [analysis/06](../analysis/06-dailies.md). Most are already how the engine works; D2 to D4 bind milestone 1C. |

## 6. GL state discipline

- The engine saves nothing globally. Each pass sets what it needs through `gfx`, and at each handoff back to vanilla the integration layer restores, through `GlStateManager` and `RenderSystem`, the state vanilla's cache believes is current: blend, depth test and mask, cull, polygon offset, scissor, colour mask, active texture and the 2D bindings it touched, bound framebuffer (main target), viewport.
- After any raw vertex array or buffer bind: `BufferUploader.invalidate()`. After any raw program bind: vanilla's `ShaderInstance` cache is reset by binding program 0 through `GlStateManager`.
- Pixel unpack state is reset to defaults before engine uploads. Minecraft leaves it set after glyph uploads, which is a real crash that Flight Goggles Compat hit in Veil (`VeilRenderSystemMixin`).
- A debug build verifies this: after each handoff it reads back the GL state and compares it with `GlStateManager`'s cache, and reports the first mismatch with the pass that caused it.

## 7. Detecting conflicts at runtime

At activation the engine runs self-checks and reports failures instead of rendering wrongly:

- every mixin that should have applied did apply (each sets a flag in a registry when its class loads);
- the main target's depth texture could be attached to the engine's framebuffer and the framebuffer is complete;
- the first frame's terrain depth is consistent with vanilla's projection (a few reprojected section corners land inside the frustum).

A failed check keeps the engine in `VANILLA` and names the check.

## 8. Compatibility report template

Each phase ends with a report in `docs/phases/` listing: mods and versions tested together, what was verified by running the game and what only by reading source, known visual differences, and new mixin targets with the mods known to share them.

## 9. Version assumptions

What the mod assumes of the Java, LWJGL and game it runs on, written down in one place (review TD15). Each has a
fallback in the game, so a version change that breaks one shows as a feature quietly missing; each is therefore also
checked, so that the change fails a build or a test first.

| Assumption | Where it is relied on | What happens if it breaks | Checked by |
|---|---|---|---|
| Minecraft 1.21.1 exactly | the mixins and their targets in Blaze3D, `LevelRenderer`, `GameRenderer` and the rest; `McStateRecord` | the mods.toml range is `[1.21.1]`, so another version does not load the mod at all | `gradle.properties` (`minecraft_version_range`); `MixinListTest` |
| NeoForge 21.1.228 or later (open upward) | the mixins and events | a missing mixin target keeps the engine off with a message (`AetherisMixinPlugin.missing()`, section 7) | the start's self-checks |
| Java 21, Minecraft's own | `gfx.vk.LargeStackThread` reads LWJGL's private `MemoryStack.TLS` by reflection, falling back to `sun.misc.Unsafe`, to give Vulkan's set-up thread a larger scratch stack | both refused: one warning, and Vulkan's features (ray tracing, DLSS, frame generation, Vulkan presenting) are off. `Unsafe`'s memory access is deprecated for removal from Java 23 (JEP 471) and warns from Java 24 (JEP 498) | `VersionAssumptionsTest`, `LargeStackThreadTest` |
| LWJGL 3.3.3, the game's | the Vulkan binding packed in the jar (`lwjgl-vulkan`), which must be the game's LWJGL version exactly | a binding that does not fit the game's LWJGL core | `checkLwjglVersion` in `build.gradle` fails the build; `VersionAssumptionsTest` against the game's LWJGL |
| Blaze3D's private graphics state (`GlStateManager`'s fields by name) | `integration.McStateRecord`, the engine's view of the state the game has set | the engine asks the driver instead: slower, the same picture | `VersionAssumptionsTest` |
| Shaderc 3.3.3 at build time | the shipped SPIR-V (`gfx.vk.ShippedSpirv`), compiled by the build with the same LWJGL shaderc as the dev run | a dev run and a built jar would compile the same text differently | `ShippedSpirvTest` holds the shipped SPIR-V to the run-time compiler, byte for byte |
| Windows, for everything Vulkan | `VulkanProbe`, `CrossApiCheck`, `VulkanPresenting` test `os.name` | elsewhere the engine is the OpenGL renderer with shadow maps | (by design) |

A move to a newer Minecraft is therefore not a change of mappings: its renderer was rewritten after 1.21.1 and it ships a
newer LWJGL, so every mixin, the state record, the LWJGL pin and the scratch stack's reach would be redone together.
