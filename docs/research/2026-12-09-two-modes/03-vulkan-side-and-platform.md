# 3. The Vulkan side, what is locked to Windows, and the mode switch

Part of the [two modes research](README.md), 2026-12-09. Paths: `J/` is `src/main/java/com/comedymonkey/aetheris/`,
`S/` is `src/main/resources/assets/aetheris/shaders/`.

## 3.1 Six findings

1. **"No Vulkan in the frame" is already a supported state.** The core (`J/core/*`) has no Vulkan in it. Every user of
   Vulkan is optional, made from a setting when wanted, and falls back with one log line. With Traced Shadows, DLSS and
   Present through Vulkan off, the frame is OpenGL and the game's own swap presents it.
2. **The engine is not a Vulkan renderer.** All drawing, shading, post-processing and the default presenting are
   OpenGL. At the measured worst case Vulkan's own GPU work is 3.05 ms of a 10.94 ms frame.
3. **The whole Vulkan side is Windows-only as written**, not only the NVIDIA parts. `VulkanDevice` always asks for the
   Windows forms of the memory-sharing extensions, so it cannot be made on Linux or macOS. It fails cleanly.
4. **A Mac is blocked by the OpenGL side, not the Vulkan side.** The capability check refuses a 4.1 context with a
   readable reason, and the game stays vanilla.
5. **There are two Vulkan devices**: the tracer's own, which lives and dies with traced shadows, and a shared one for
   DLSS, Ray Reconstruction, presenting and frame generation.
6. **No document plans a Vulkan port of the drawing, or an OpenGL-only, Mac or Linux mode.**

## 3.2 What runs on Vulkan

### The tracer's device

Made by `TracedSun.create` (`J/trace/TracedSun.java:306-318`); it refuses a card with no hardware ray tracing.

| System | Classes | Shader | Needs |
|---|---|---|---|
| A structure for each terrain section, built from the mesh where it lies | `trace/RayScene` | none | Acceleration structures, buffer device address |
| The top level each frame, and a small one for far terrain | `RayScene`, `Refits`, `PlacedRun` | none | The same |
| Moving structures, entities, block entities, Flywheel parts, far terrain's patches | `RayScene` | none | The same |
| The frame's rays: sun and moon shadows, lamp shadows, mirrored and bounced rays, light through glass, the sun's maps, the late rays | `trace/TracedSun` | `S/vk/traced_light.comp` (1,622 lines) and the files pasted into it | Ray queries |
| Lamp keeping | `trace/LampKeeping`, `LampBook` | `S/vk/lamps_kept.comp` | |
| Resampled lamps | `trace/ResampledLamps` | `S/vk/traced_light_resampled.glsl` | |
| Opacity micromaps (optional) | `trace/OpacityMicromaps` | `S/vk/micromap_indices.comp` | The micromap extension; off quietly without it |

The rays are compute shaders with ray queries; there is no ray-tracing pipeline. The shaders ship compiled
(`gfx/vk/ShippedSpirv`); the compiler is not in the jar.

What crosses between the two APIs for the tracer, all allocated in Vulkan and imported into OpenGL:

- **The geometry arena.** While a tracer is set, the terrain's solid meshes live in Vulkan's memory and OpenGL draws
  from it (`TerrainRenderer.setSunTracer`, `J/terrain/TerrainRenderer.java:2008-2029`). With no tracer they are in the
  OpenGL device's own buffers.
- The rays image, the mirror image, the lamps' colours image, the sun maps buffer, the late rays' buffer, and two
  semaphores.
- **Not** the G-buffer. OpenGL passes in `S/trace/` pack what the rays need and take in the answers.

### The shared device

`J/integration/VulkanDevices.java:42`.

| System | Classes | Needs |
|---|---|---|
| DLSS | `dlss/Dlss`, `Ngx`, `NgxBridge`, `integration/DlssUpscaling` | NVIDIA's NGX; the mod's `aetheris_dlss.dll`; NVIDIA's own library |
| Ray Reconstruction | `dlss/RayReconstruction` | The same, and the tracer |
| Presenting | `present/VulkanPresenter`, `PresentWindow`, `gfx/vk/VulkanPresentation` | A Windows surface and a swapchain |
| The full-screen handover | `present/FullScreenHandover` | Windows' User32 |
| Frame generation and pacing | `dlss/FrameGeneration`, `present/GeneratedFrames`, `FramePacer` | NGX's frame generation; an RTX 40 or later; Vulkan presenting |

No pass of the frame is plain compute moved to Vulkan. The render graph can place a pass on the second device, but its
only caller outside tests is the start-up check.

**By size**: `gfx/vk`, `trace`, `dlss` and `present` are 19,511 of 101,776 lines of Java. `S/vk` is 2,760 lines of
shader against about 13,600 for OpenGL.

**By time**, on the RTX 5090 at 3840 by 2160, the street at night, everything on
(`docs/engineering-work-list.md:936-960`):

| Measure | Figure |
|---|---|
| The whole frame on the GPU | 10.94 ms (91.4 fps) |
| Vulkan's own work | 3.05 ms: the frame's rays 2.38, late rays 0.35, sun maps 0.16, the top level 0.12 |
| The OpenGL passes that serve the rays | 0.49 ms |
| Traced shadows off against on | 6.09 against 11.16 ms; 164 against 90 fps |

So Vulkan does about 28% of the GPU's work at the worst case, and none with tracing off.

## 3.3 The seams, and what happens when each is absent

`org.lwjgl.vulkan` is imported only in `gfx/vk`, `trace`, `dlss` and `present`. Outside those, the Vulkan side is
named only from `integration/*` and `core/ShippedShaders` (a list of names). `terrain`, `far`, `upscale` and
`core/Engine` see only interfaces.

| Seam | When Vulkan is absent |
|---|---|
| `core/Engine`, `EngineController` | They hold no Vulkan. `Engine` has the OpenGL device and the probe's text |
| `terrain/SunTracer` | "With none set, nothing changes" (`SunTracer.java:10-13`). Setting none moves the meshes back into OpenGL's buffers (`TerrainRenderer.java:2013`) |
| `integration/TracerSwitch` | Catches the failure, logs "Traced shadows could not start; the shadow maps are used", and tries again only when the setting is switched off and on (`:26-40`) |
| `integration/Upscaling` (`dlssWanted`) | Catches the failure, logs "DLSS is not in use ... Aetheris's own upscaler is used instead" |
| `integration/VulkanPresenting` | `wanted()` needs Windows and the setting (`:193-196`); otherwise the game swaps as vanilla. Every failure falls back to that |
| `integration/FrameGenerating` | Needs `VulkanPresenting.wanted()` (`:73-75`) |
| `McHost.describeTracingDevice` | Runs the probe each time the engine switches on. The probe catches every failure and reports "Vulkan: not available" (`gfx/vk/VulkanProbe.java:109-122`). Nothing gates on the answer |

**The switches there are.** No one switch means "no Vulkan". The state is reached through settings: `tracedShadows`
is on by default (`AetherisConfig.java:234-237`); `dlss`, `frameGeneration`, `presentThroughVulkan` and
`rayReconstruction` are off. A fresh install touches Vulkan for the tracer, and for the probe and check at start.

**Tests.** `TracerSwitchTest` has four, one of them
`noVulkanAtAllIsTakenAsAMachineThatCannotTraceAndNotAsAFailureOfTheGame`. `RendererFrameTest` runs whole frames with
no tracer. No test or recorded run has driven the engine on a machine that truly lacks Vulkan; the work list says the
fallback "exists ... but is untested off this machine" (`docs/engineering-work-list.md:1904-1906`). Every measurement
in the documents is from one RTX 5090.

## 3.4 What is locked to a platform

| What | Where | Locked to | Elsewhere today |
|---|---|---|---|
| Memory and semaphores shared in their Windows form | `VulkanDevice.createDevice` (`J/gfx/vk/VulkanDevice.java:684`, and `:953-1111`) | Windows | The device is not made; the exception is caught by every caller. A Linux form exists only in the probe |
| The same on the OpenGL side | `J/gfx/gl46/Gl46Sharing.java:437, 450` | Windows | Never reached |
| The Windows surface, `PresentWindow`, `FullScreenHandover` | `J/present/*`, `gfx/vk/VulkanPresentation.java:46-53` | Windows | Behind `VulkanPresenting.WINDOWS` |
| The NGX bridge | `native/aetheris_dlss.cpp`, `J/dlss/NgxBridge.java:44` | 64-bit Windows, NVIDIA RTX | `DlssFiles.platformSupported()` (`:353-357`) is asked before any native is unpacked |
| Building the bridge | `build.gradle:402-413, 443-481` | Windows, the DLSS SDK, MSVC | Skipped elsewhere. A release build fails without it (`:487-488`), so **a release can only be built on Windows today** |
| `VulkanProbe` | `J/gfx/vk/VulkanProbe.java:154, 167` | None | On Linux it can report "sharing: yes" though the device cannot be made; the tracer then fails once and falls back. A small mis-report |
| `CrossApiCheck` | `J/integration/CrossApiCheck.java:59-62` | Windows | "not tested (only written for Windows so far)" |

**What the jar carries** (`build.gradle:197-252, 498-510`): the Vulkan binding as Java classes only, with no native
library (it calls the system's Vulkan loader); no shader compiler; `aetheris_dlss.dll` when built on Windows with the
SDK; nothing for macOS. The server's jar has no graphics code.

**Loading is safe.** No path was found where a Windows-only native is touched outside a guard. Imports of the Windows
classes resolve lazily, and those classes are in LWJGL's jars for every platform. On a Mac the first touch of the
Vulkan binding would throw a linkage error (there is no loader), which the probe and every other caller catch. That
last point is from knowing how LWJGL behaves, not from a run.

**A Mac today, from start to picture (inferred).** `McHost.createDevice` makes the OpenGL device. `SelfChecks.run`
(`J/core/SelfChecks.java:79-83`) throws "... (OpenGL 4.1) lacks direct state access, compute shaders, ...".
`EngineController` keeps that as a permanent blocker (`:155-157`) and the game draws as vanilla. The player is told
only in the log, on the debug overlay, and in a toast if they press the engine's key.

## 3.5 The Mac and Vulkan

For completeness: Vulkan on a Mac is MoltenVK, a layer over Metal. Two facts close this road for now.

- **MoltenVK has no ray tracing.** The latest evidence found (issues of 2023, the maintainer's 2024 slides) shows no
  acceleration structures or ray queries; funding for it was being explored. No 2026 source says otherwise, so treat it
  as still absent.
- **A Mac's OpenGL cannot share memory with Vulkan.** The sharing extensions the engine uses are not in Apple's
  OpenGL. So even DLSS-free uses of the second device (presenting, an upscaler) have no way to hand a frame over
  without copying it through the CPU.

So on a Mac the choice is not between two modes. OpenGL 4.1 is the only way in for Minecraft 1.21.1.

## 3.6 The mode switch as it is

**The flow.** `AetherisConfig.ENABLED` (default on) becomes `EngineSettings(enabled, vramBudgetMb, gpuDebug)`.
`EngineController.frameStart` reads it each frame (`J/core/EngineController.java:75-83`); `activate` (`:136-168`) asks
the host for problems, makes the device, runs the self-checks, describes the tracing device, makes the `Engine`.
`EngineMode` is worked out, not stored: `AETHERIS` when there is an engine, `VANILLA` when not.

What writes `ENABLED`: the F10 key (`integration/KeyPresses.java:62-73`); the settings screen's Rendering mode row, a
choice of two pinned to `ENABLED` (`settings/SettingsModel.java:232`); the card suggestions; dev tools.

**Where the device is made.** `McHost.createDevice` writes `new Gl46Device(...)` (`J/integration/McHost.java:25-30`).
It is the only implementation of `GfxDevice`.

**Where switching on is gated.** `SelfChecks.run` calls `CapabilityRequirements.missing` (one flat list,
`J/gfx/api/CapabilityRequirements.java:14-35`).

## 3.7 What two modes would take in the structure

1. **It is a profile, not a third `EngineMode`.** `EngineMode` answers "who draws the world" for hooks and toasts; in
   an OpenGL mode Aetheris still draws it. A new field on `EngineSettings` fits: for example
   `backend = VULKAN | OPENGL`.
2. **The device.** `HostEnvironment.createDevice(budget, settings)` already receives the settings, so `McHost` can
   choose a device class there.
3. **Requirements** become a list per profile; the compute and persistent-mapping self-checks get 4.1 forms.
4. **Vulkan off, in one place.** There is no central gate today. One predicate, asked in four places, is enough:
   - the `traced` expression in `AetherisClient.java:673`;
   - `Upscaling.dlssWanted`;
   - `VulkanPresenting.wanted()` (which also gates frame generation);
   - `McHost.describeTracingDevice` (the probe and the check).

   `ConfigStore.card()` should answer `Card.NONE`'s abilities in that mode, so the settings screen greys what it
   should with no new logic.
5. **The settings screen.** Rendering mode is a choice of two pinned to one boolean; a third choice needs a second
   config value. The summary line (`settings/SettingsScreen.java:443-447`), the card suggestions, the toasts
   (`McHost.java:114-121`) and the language keys all assume two states.
6. **Packaging.** One jar is enough: it already works as "Vulkan's features where they can be had". A Mac needs no
   Vulkan natives if Vulkan is not used there.

## 3.8 The names

"Aetheris - Vulkan" for today's engine is not accurate (3.1, finding 2), and matters for two reasons. A player on a
card without ray tracing who picks "Vulkan" gets nothing Vulkan does. And the later versions of the game have a Vulkan
renderer of their own (`docs/architecture/13-upscaling-and-frame-generation.md:26` notes mods for Minecraft 26.3 use
it), so the word will come to mean something else. The names are the owner's to choose; [05](05-plan.md) puts the
choice as decision D1.

## What was read, inferred and not reached

**Read**: every file and line cited; the catch and guard sites; `VulkanDevice.create` and `createDevice`;
`VulkanProbe`; `McHost`; `EngineController`; `VulkanDevices`; `TracerSwitch`; `Upscaling.dlssWanted`;
`VulkanPresenting`'s guards; the config defaults; the relevant parts of `build.gradle`; `neoforge.mods.toml`; the work
list's measurements.

**Inferred**: everything about macOS and Linux (nothing was run); how LWJGL's Vulkan binding fails with no loader;
that AMD and Intel cards on Windows can trace (the code's requirements name no maker, but nothing records a run on
anything but an RTX 5090).

**Not reached**: the body of `native/aetheris_dlss.cpp`; the insides of `VulkanPresenter`, `FramePacer`, `RayScene`
and `LampKeeping`.

## Sources for the platform facts

- [MoltenVK: ray tracing (issue 427)](https://github.imc.re/KhronosGroup/MoltenVK/issues/427)
- [MoltenVK: ray query (issue 1956)](https://github.imc.re/KhronosGroup/MoltenVK/issues/1956)
- [Vulkanised 2024: the state of MoltenVK](https://dev.vulkan.org/user/pages/09.events/vulkanised-2024/vulkansied-2024-bill-hollings-brenwill.pdf)
