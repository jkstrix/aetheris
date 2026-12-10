# 4. Where the mod meets the game and other mods

Part of the [two modes research](README.md), 2026-12-09. Paths: `J/` is `src/main/java/com/comedymonkey/aetheris/`,
`R/` is `src/main/resources/`.

## 4.1 Five findings

1. **The layer that meets the game makes almost no OpenGL calls of its own.** Everything newer than 4.1 is behind
   `gfx/gl46` and the engine's shaders. An OpenGL 4.1 mode is a device and shaders, plus three seams: the Flywheel
   backend, the self-checks and the capability gate.
2. **The mod should already load on a Mac and run in vanilla mode.** No restriction by operating system was found, no
   native is loaded as the mod is made, and every Windows-only call is behind a check. This is from reading, not from
   a run on a Mac.
3. **Aetheris's Flywheel backend sits on Flywheel's instancing backend**, the one Flywheel itself uses where OpenGL
   is old. It adds two storage buffers and a compute pass, so it refuses itself below GLSL 4.30 and Flywheel falls
   back to its own instancing.
4. **Menus, the HUD and the settings screen use the game's own GUI drawing** and have switches of their own. They are
   safe on a Mac today.
5. **Nothing in the documents plans for macOS, Metal or a lower-specification mode.**

## 4.2 The game

### OpenGL calls outside the device

Searched across `mixin`, `integration`, `compat` and `material`:

- No file imports `org.lwjgl.opengl`.
- `GlStateManager` is called directly only in `J/integration/VulkanPresenting.java` (old state calls, on a path only
  Windows takes) and `RenderSystem.blendFuncSeparate` in `J/integration/GlowMarks.java`.
- Everything else is the game's own facilities: fog and matrix getters, `NativeImage.read`, blending on and off.

### How the game's picture and depth are taken

- `J/mixin/RenderTargetMixin.java:24-55` only exposes and sets the main target's texture ids. No OpenGL.
- `J/integration/RenderSize.java:61-111` makes a smaller vanilla target and lends it to the game while the world is
  drawn. It already passes `Minecraft.ON_OSX`. It does nothing at 100% scale or with the engine off.
- The engine draws in place: it imports the game's colour and depth textures into framebuffers of its own
  (`J/terrain/GbufferTargets.java:115, 173`). What the game and other mods draw is relit by full-screen passes
  (`R/assets/aetheris/shaders/foreign/*.frag`).
- In idea this is OpenGL 3.0. What is newer is in the device: `Gl46Device.importTexture` (:163-171) and
  `createFramebuffer` (:173-190).

### What version of OpenGL the game has

Vanilla asks for 3.2 core. NeoForge's early window tries 4.6 down to 3.2 in turn and keeps the first that works (FML
`DisplayWindow.java:76, 395-435`, version 4.0.43 in the Gradle cache; the run log shows "Trying GL version 4.6" then
"Requested GL version 4.6 got version 4.6"). On a Mac that is 4.1. Not confirmed: that 4.0.43 is exactly the FML that
NeoForge 21.1.248 carries.

## 4.3 Flywheel and Create

### How the backend works

- `J/integration/FlywheelFeed.java:32-48` registers it only with Flywheel 1.0.6.
  `J/compat/flywheel/AetherisBackend.java:52-58` gives it priority 1500, above instancing (500) and indirect (1000).
- **It is built on instancing.** `createEngine` makes a `GbufferEngine` over `InstancingPrograms`, and falls back to
  `Backends.INSTANCING` (:64-72). `GbufferDrawManager` extends Flywheel's `DrawManager<InstancedInstancer<?>>` and
  uses Flywheel's own mesh pool, vertex arrays and texture buffer (`J/compat/flywheel/GbufferDrawManager.java:65-94`).
- Draws are split: solid, depth-tested materials go into the engine's G-buffer with the engine's programs; blended
  ones go Flywheel's own way.
- The fragment shader writes five G-buffer outputs (`R/assets/aetheris/flywheel/gbuffer.frag:26-31`), within 4.1's
  limits.

### What needs more than 4.1

| What | Where | For |
|---|---|---|
| A hard gate at GLSL 4.30 | `GbufferPrograms.java:114-119` | "the vertex shader writes to a storage buffer" |
| The entries storage buffer, read | `gbuffer_body.glsl:38-40` | Which instances to draw, listed on the CPU by `terrain/PartCulling` |
| The compute pass `cull/parts.comp` | `terrain/PartOcclusion` | Tests those against the depth pyramid |
| The capture storage buffer, written from the vertex shader | `gbuffer_body.glsl:51-53, 92-102` | Only for the ray tracer |

### What a 4.1 version needs

Nothing on Flywheel's side changes; it is already the old-OpenGL path.

1. **The entries list** moves to a buffer texture (Flywheel's own instance data already rides in one), or the
   "drawn whole" path that exists for unlisted instancers is used.
2. **The compute pass** goes. The CPU's frustum listing still works; `PartOcclusion` already treats a frame with no
   pyramid as "all in view are drawn".
3. **The capture buffer** goes: an OpenGL mode has no tracer.
4. **The gate** drops to GLSL 4.10.
5. **`drawForeign`** is provided by the 4.1 device.

From `docs/analysis/02-create-flywheel-rendering.md:165, 195-205`: Flywheel's instancing needs OpenGL 3.3; its
indirect backend needs 4.6 or eleven extensions. So on a Mac Flywheel uses instancing by its own rule. Whether
Flywheel 1.0.6 and Create have faults of their own on a Mac was not looked into.

## 4.4 Veil and Flight Goggles Compat (coloured lights)

- **The bridge needs no OpenGL of its own.** `J/compat/veil/VeilLights.java` reads Veil's point and area lights
  through Veil's Java interface and hands numbers to `terrain.AddedLights`. A mixin takes the bridged lights off Veil's
  own list. Lighting with them is the engine's, so it ports with the engine's light pass.
- One change to the main target: `J/integration/VeilCalls.java` asks the game for a stencil so Veil's depth copy
  matches. A game facility.
- From `docs/analysis/04-flight-goggles-compat-and-veil-lighting.md` (Veil 4.3.2): Veil asks for at least OpenGL 3.3;
  its newer features "choose between code paths ... none of the light path hard-requires more than what the window
  provides" (:542); the point, area and directional light programs declare no required features (:544).
- **Whether Veil runs on a Mac in practice is not established.** Its light path reads as 3.3-level. One public report
  from an M1 user describes blocks going invisible with Veil 3.6.2 and Sable installed, cause unknown.

## 4.5 Sable and Create Aeronautics

- The compat classes are data only: `J/compat/sable/SableStructures.java`, `J/compat/create/*`,
  `J/integration/MovingStructureFeed.java` copy chunks, mesh them with the engine's mesher and read poses. No OpenGL,
  no natives.
- The drawing is the engine's: each vertex is placed by its part's matrix from a storage buffer found by the draw's
  base instance (`docs/phases/13-create-and-sub-levels.md:23`). It ports with the terrain path ([02](02-opengl-4.1-census.md), 2.6).
- **Sable's natives.** Its jar (`run-lead/mods/sable-neoforge-1.21.1-2.0.6.jar`) nests a physics library whose loader
  names `_windows.dll`, `_linux.so`, `_macos.dylib`, `x86_64` and `aarch64`. So Sable appears to ship for macOS. The
  archive was not unpacked to confirm both Mac processors.

## 4.6 What is not the world

| Feature | Drawn by | With the engine off |
|---|---|---|
| Menus: title, pause, Play, Create World, Mods, Stats, Players, the Journal | The game's screens; no engine device in any file | Works. Own switch (`AetherisConfig.MENUS`) |
| The menu panorama | Six images shipped with the mod, drawn by the game's panorama renderer. "Engine-rendered" means made beforehand | Works |
| `DevPanorama` | The engine (a dev tool) | Needed only to remake the panorama |
| The HUD: boss bars, ribbons, toast cards | The game's GUI, through mixins | Works. Own switch (`AetherisConfig.HUD`) |
| The settings screen | The game's GUI | Works; the engine's sections are dimmed in vanilla mode |
| Glowing items, armour and creatures | The game's entity layers, and a mark the engine's relight reads | Does nothing; needs the engine's relight pass |
| Signs' text | The engine | The game draws it; needs the port |
| The portal crossing | An engine full-screen pass | The game's own effect; needs the port |
| Particles (Nether, End, rift, void) | The game's particles | Made only while the engine draws; nothing to port |
| Upright flames, the torches pack | The game's vertices and models | Works |

Three things apply in vanilla mode already, and so on a Mac today:

- **The mod's plain grey water textures replace vanilla's whenever the mod is installed** (`BuiltInPbr.java`'s
  class documentation: "the mod's resources are above vanilla"). In vanilla mode water loses its painted waves. On a
  Mac, where the engine cannot switch on, that is all a player gets from the water.
- The torches pack is on by default.
- Music volume defaults to 0 (`OptionsMixin`).

## 4.7 Packs and materials

- `R/resourcepacks/spbr` is 1,700 images, 5.3 MB, normal and specular companions only. Plain data. With the engine
  off nothing reads them.
- **The PBR atlases are built on the CPU, with nothing read back from the GPU.** `J/integration/material/McPbrAtlases.java:95-135`
  reads each sprite's companions into images at the block atlas's own size and layout. They are uploaded through the
  engine's device.
- Reading textures back from the GPU exists only for the ray tracer (`TextureLooks.java:241-270`). An OpenGL mode does
  not need it.
- The one hard number is a texture of 8192 at least; a Mac allows 16384.
- A small waste today: `McPbrAtlases.onStitched` builds the atlases on the CPU when the engine is enabled in settings,
  even if it is blocked. On a Mac that is wasted memory and time. Not measured.

## 4.8 Metadata and loading on a Mac

- `src/main/templates/META-INF/neoforge.mods.toml` requires NeoForge and Minecraft 1.21.1; Flywheel, Create, Sable
  and Veil are optional. No restriction by operating system.
- `R/aetheris.mixins.json` has all 69 mixins under "client", not required; the engine refuses to start if one it
  depends on did not apply.
- Mods the engine will not run beside are handled as the game runs: Sodium, Embeddium, Iris, Oculus, OptiFine,
  Distant Horizons (`J/core/IncompatibleMods.java:18-29`).
- Natives: the Vulkan binding is Java only; the DLSS bridge is built and loaded on Windows alone.

**What a Mac player sees today.** The engine is on by default. On the first frame the self-check refuses the device
and the game draws as vanilla. **Nothing is shown on screen by itself.** The reason is in the log; on the debug
overlay ("can't run: ..."), which is off by default; and in a toast "Aetheris can't run: ..." if the player presses
the engine's key. The settings screen does not show it.

## 4.9 What the documents say about other platforms

Nothing about Apple, Metal, MoltenVK or OpenGL 4.1. The lines that bear on it:

- `docs/analysis/01-minecraft-neoforge-rendering.md:275`: "Vanilla only asks for a 3.2 core, forward-compatible
  context. Anything above that ... must be feature-tested at runtime against the actual context."
- `docs/architecture/00-rendering-architecture.md:63`: the engine stays vanilla when "the context is below OpenGL 4.6
  or a required capability is missing".
- `docs/architecture/00-rendering-architecture.md:251`: "Everything in phases 1 to 7 is built so it works without
  Vulkan and gains quality with it".
- `docs/reviews/2026-12-01-engineering-review.md:1873`: "Everything Vulkan is Windows-only by explicit test of
  `os.name`; on Linux the engine is the OpenGL renderer with shadow maps."
- `R/assets/aetheris/card_suggestions.json:26-29` has rows for Radeon Graphics, UHD and HD Graphics and Iris Xe. None
  for Apple.

## What was read, inferred and not reached

**Read**: the OpenGL search of the four packages; `TargetTextures`, `RenderTargetMixin`, `RenderSize`, `McHost`,
`McStateRecord`, `SelfChecks`, `CapabilityRequirements`, `Gl46DeviceIdentity`, the start of `Gl46Device`,
`EngineController`, `IncompatibleMods`; `AetherisBackend`, `FlywheelFeed`, `GbufferDrawManager`, `GbufferPrograms`,
`gbuffer_body.glsl`; `VeilCalls`; the mods.toml template and the mixin file; `McPbrAtlases`, `TextureLooks`,
`TextureReads`; FML's `DisplayWindow`; the contents of Sable's and Veil's jars.

**Inferred**: that a Mac gets a 4.1 context from FML's loop; that the mod loads and runs vanilla on a Mac; that the
Flywheel changes are workable; that Veil runs on a Mac.

**Not reached**: `integration/far/*`; `terrain/MovingStructures.java`, `StructureBook.java`, `SpinningParts.java`;
the insides of the HUD and menus; whether Flywheel, Create, Sable or Veil have faults of their own on a Mac.

## Sources

- [Veil issue 129 (an M1 report)](https://github.com/FoundryMC/Veil/issues/129)
- [CrankShaft: Flywheel's backends described](https://modrinth.com/mod/crankshaft)
