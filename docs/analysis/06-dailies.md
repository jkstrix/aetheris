# Dailies: how it touches rendering

A quick scan, not a full analysis, done on 2026-11-28 so that WorldRender's design keeps Dailies working. Integration work is deferred by the project owner. Read from the 1.21.1 code in the worktree `E:\Youtube\Dailies\.claude\worktrees\cf-1.21.1`; the `main` branch there targets Minecraft 26.3. Nothing was run.

## What Dailies is

A replay and video mod (mod id `dailies`, client only, NeoForge for Minecraft 1.21.1). It records network packets, not pixels, plays them back in a real `ClientLevel` drawn by the normal renderer, and exports video. It does not render the world itself and adds no extra world passes.

## How it captures frames

| Fact | Source |
|---|---|
| Frames are captured only during an export, in a `RenderFrameEvent.Post` listener | `export/Export.init` |
| It reads `Minecraft.getMainRenderTarget()` only: `glReadPixels` into a ring of PBOs, or a `texelFetch` of the colour texture through its own shader for I420 | `export/GpuCapture.issue` |
| It applies no tonemapping or gamma. It expects the main colour texture to be 8-bit and display-ready | `export/I420` |
| Transparent export takes alpha straight from the main target and relies on the sky being cleared to alpha 0 | `LooksRenderer.replaceSky`, `Codecs` |
| At export start it resizes the window and calls `resizeDisplay()`, so the main target changes size mid-session (up to twice the export size), and is put back at the end. A size mismatch makes the export throw | `export/Export` |
| Before each picture it waits for `levelRenderer.hasRenderedAllSections()` and for `countRenderedSections()` to be steady | `export/Export` |
| Export time is a fixed step per frame: `DeltaTracker.Timer.advanceGameTime` is replaced, and several ticks may run per frame | `mixin/export/TimerMixin` |

## Hooks it shares with WorldRender

| Hook | What Dailies does there |
|---|---|
| `LevelRenderer.renderSectionLayer` HEAD, cancellable, priority 1500 | Hides terrain for a "hide blocks" look |
| `LevelRenderer.renderSky` HEAD | Clears to a background colour with alpha 0, for keying |
| `GameRenderer.getProjectionMatrix` RETURN, `ViewportEvent.ComputeFov` | Reframes the view for the editor and letterboxing |
| `GameRenderer.renderLevel` RETURN | Copies the main colour to its own target each frame, and back over the main target during a jump |
| `RenderLevelStageEvent` at `AFTER_WEATHER` | Draws camera path lines into the main target, depth test on (editor only, never during an export) |
| `LightTexture`, `FogRenderer`, weather levels, entity and block entity dispatchers | Looks: full-bright, fog off, weather off, hidden entities |

## What WorldRender must do to stay compatible

| # | Requirement | Affects |
|---|---|---|
| D1 | The finished frame is in the main target's colour texture, 8-bit and display-ready, before `RenderFrameEvent.Post`. The main target is never made floating-point or sRGB-format | Already the design (architecture 01); must hold for the Vulkan side too, synchronised by that point |
| D2 | Every engine target follows main-target resizes, including the shared depth texture being reallocated, at any time | Milestone 1C |
| D3 | `hasRenderedAllSections()` and `countRenderedSections()` keep meaning "terrain is ready". With hollow vanilla terrain they would report on empty vanilla sections, so the engine must make them reflect its own meshing state | Milestone 1C; new research item R-D.1 |
| D4 | A cancelled `renderSectionLayer` means "do not draw terrain". The engine's terrain pass is anchored at that method's HEAD at default priority, after Dailies' priority-1500 hook, so a cancel must also suppress the engine's pass for that layer | Milestone 1C |
| D5 | Main-target alpha means coverage: 1 where there is geometry, 0 where the sky was cleared away. The engine's final write must preserve that when the sky is switched off | Phase 3 (tonemap output), phase 7 (own sky) |
| D6 | When another mod has replaced the sky clear, the engine's own sky does not draw over it | Phase 7 |
| D7 | Time-based effects (temporal history, exposure adaptation, water and cloud animation) run on game time and partial tick, never wall-clock time, so exports are repeatable and do not flicker. Histories are reset on a level rebuild and when the frame jumps | Phases 3, 6, 7, 11 |
| D8 | The projection comes from what the game passes in, not from a matrix the engine builds | Already the design (architecture 00, section 5.1) |
| D9 | Things drawn into the main target after opaque terrain and before the engine's final write (Dailies' path lines at `AFTER_WEATHER`) survive. They are in the foreign translucent layer by construction | Already the design; verify in 1C |
| D10 | No GL binding is assumed to survive `RenderFrameEvent.Post` or `renderLevel` RETURN | Already the rule (architecture 05, section 6) |

## Its public API

`comedymonkey.dailies.api` is about GUI and recording state (`DailiesCompat`, `Claims`, screen and overlay parts). It has no rendering hook. The one call of use to WorldRender is `DailiesApi.isPlayback()`, to know that playback or an export is running.

## Not covered by this scan

Dailies' compat add-on jars, the encoder internals, the 26.3-only mixins, and where exactly NeoForge fires `RenderFrameEvent.Post` relative to the blit to screen (taken from Dailies' own comment).
