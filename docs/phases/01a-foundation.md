# Phase 1, milestone 1A: foundation

Status: built and verified as described under "What was verified". Milestones 1B (terrain data) and 1C (terrain drawing) are not started, so phase 1 is not complete and the engine does not draw anything yet.

## What exists

| Area | Classes | Notes |
|---|---|---|
| Mod entry and settings | `WorldRenderMod`, `integration.WorldRenderConfig` | Client-only mod. Settings: use WorldRender, show overlay, video memory budget, label GPU objects. Settings screen through NeoForge's `ConfigurationScreen`. |
| Mode switch | `core.EngineController`, `EngineMode`, `ActivationBlocker`, `IncompatibleMods` | Decides each frame whether the engine or vanilla renders. F10 toggles it, F9 toggles the overlay (both rebindable). |
| Host boundary | `core.HostEnvironment`, `integration.McHost` | The engine core knows Minecraft only through this interface. |
| Device | `gfx.api.*`, `gfx.gl46.*` | API-neutral device interface and its OpenGL 4.6 implementation: buffers (GPU-only, dynamic, persistently mapped), textures, imported textures, framebuffers, programs, compute dispatch, timers, fences, debug groups, video memory query. |
| Self-checks | `core.SelfChecks` | Run every time the engine switches on: required capabilities, a compute shader round trip, a mapped-buffer upload round trip, and a framebuffer that uses the game's depth texture. |
| Memory | `memory.MemoryBudget`, `MemoryCategory`, `FreeListAllocator`, `RingAllocator` | Every device allocation is charged to a category. The two allocators are the ones the geometry arena and the upload ring will use in 1B. |
| Shaders | `shader.GlslPreprocessor` | Includes, defines, line markers, stable hash. |
| Render graph | `graph.RenderGraph`, `CompiledGraph` | Pass culling, texture lifetimes, memory sharing, execution with pass listener. |
| Diagnostics | `diag.Profiler`, `FrameTimeHistogram`, `EngineReport`, `integration.DebugOverlay` | CPU scopes, frame-time percentiles, GPU time of the game's world pass, memory per category. |
| Frame hook | `mixin.LevelRendererMixin` | Additive `@Inject` at HEAD and RETURN of `LevelRenderer.renderLevel`. |

## Architectural decisions made while building

- **The engine activates on the first frame, not at mod construction.** A device needs the render thread and a live context; `RenderFrameEvent.Pre` is the first point both are guaranteed.
- **GPU timers use timestamp queries, not elapsed-time queries.** Elapsed-time queries cannot be nested and would clash with any other mod timing the same span.
- **The device restores the one binding it changes.** Everything is done by object name; a compute dispatch saves and restores the current program, so vanilla's shader cache stays true.
- **Imported textures are described by what they store.** Minecraft creates its depth texture with an unsized format, so the device reads depth bits, stencil bits and depth type instead of trusting the internal format.
- **A failure blocks the engine until the player switches it off and on.** It is not retried every frame, and a device that lacks a required capability is not retried at all.
- **Layering is enforced by a test** (`LayeringTest`) that reads every source file: OpenGL only in `gfx.gl46`; Minecraft, NeoForge and other mods only in the entry class, `integration`, `mixin` and `compat`.

## What was verified

| Check | How | Result |
|---|---|---|
| Unit tests | `gradlew test` | 34 tests pass |
| Mixin applies | Dev client start (`gradlew runClient`); `LevelRenderer` is constructed at start-up and the mixin config has `defaultRequire = 1` | Client started with no mixin error |
| Engine starts on real hardware | Dev client log | `WorldRender is on: NVIDIA GeForce RTX 5090/PCIe/SSE2 (OpenGL 4.6), 16303 MB budget` |
| Self-checks on real hardware | The line above is logged only after all four pass | Passed: capabilities, compute round trip, mapped upload round trip, shared depth framebuffer complete |
| No errors after start | Log scanned for errors for several seconds on the title screen | None from the mod |

**Not verified by running:** the overlay's appearance, the F9 and F10 keys, the settings screen, the mode-change toast, and the world-pass timings. These need a world to be opened and were not exercised; they compile and their logic below the Minecraft boundary is unit tested.

The shared depth check passing on the title screen confirms the central assumption of the frame design (architecture 00, section 5.1) for vanilla's default depth format. It has not been run with a stencil-enabled main target, which Ponder (in Create) switches on.

## Compatibility report

- Tested with: Minecraft 1.21.1, NeoForge 21.1.248, no other mods.
- Not yet tested beside Create, Veil, Sable, Aeronautics, Distant Horizons or Flight Goggles Compat. Nothing in 1A changes rendering, so the exposure is one additive mixin on a method all of them also inject into.
- Incompatible-mod policy is unit tested for `sodium`, `embeddium`, `iris`, `oculus`, `optifine`.

## Performance analysis

Nothing the engine does in 1A is on the scale of the frame budget: two timestamp queries and two `nanoTime` calls per frame, and overlay text rebuilt four times a second when shown. No measurement was taken, so this is a statement about what the code does, not a measured figure.

The overlay now reports the CPU and GPU time of vanilla's world pass. That is the baseline that 1C's terrain renderer must be compared against.

## Risks remaining

- The main target's depth format with stencil enabled is untested with the shared depth check.
- `ConfigurationScreen` and the key handling are untested in a running game.
- Switching modes calls `LevelRenderer.allChanged()`. In 1A that rebuild does no useful work; it becomes necessary in 1C.

## Technical debt introduced

- `MemoryBudget` splits the total by fixed shares. Per-category configuration and the shedding behaviour described in architecture 02 are not built.
- `GfxDevice` has no draw calls, samplers, vertex layouts or pipeline state yet. They are added in 1C with the first pass that needs them, so the interface is not designed ahead of its first real use.
- Program binary caching (architecture 03, section 6) is not built; there is one tiny program so far.
- The Fabulous graphics handling (architecture 00, section 3) is not built; nothing conflicts with it until 1C.
- The self-check compute shader is a string in `SelfChecks`, not a file under `assets/worldrender/shaders`, so it works before resources are loaded.

## Next: milestone 1B

Blocked on four research items from the register, all of which are reading tasks on sources already on disk: R-1.1 (additional section geometry), R-1.2 (vanilla shader sources), R-1.3 (ambient occlusion maths), R-1.4 (fluid tessellation).
