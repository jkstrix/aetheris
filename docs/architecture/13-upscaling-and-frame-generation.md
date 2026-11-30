# Upscaling and frame generation (Vulkan track, step V4)

Written 2026-11-30, when the owner asked for DLSS and frame generation. It resolves research item R-V.3, sets out
the work in stages with what each is accepted on, and says which stages can be built side by side.

The aim is the owner's performance target: 4K at 200 frames a second with ray tracing on. The engine draws the world
at a lower resolution and a temporal upscaler makes the full picture from it; frame generation then shows frames
between the drawn ones.

## 1. What was found (R-V.3, resolved)

Read on 2026-11-30 from NVIDIA's licence and Streamline guide, and from other mods' public descriptions of how they
did it. Anything marked *unverified* was not read in a primary source and is for the stage that needs it to check.

| Question | Finding |
|---|---|
| Can DLSS run on OpenGL | No. NGX and Streamline take Direct3D 11, Direct3D 12 or Vulkan. It runs on the mod's own Vulkan device, on images shared with OpenGL, which is what the Vulkan track was built for |
| How it is called from Java | There is no Java binding. A small native library of the mod's own (C++, JNI) calls NGX. Visual Studio Build Tools 2026 is installed on the owner's machine; no other compiler is |
| What DLSS needs each frame | Colour at render resolution, depth, motion vectors, the jitter offset in pixels, and optionally exposure; it writes colour at output resolution. Matrices given to it must not contain the jitter |
| What an OpenGL game gives of that | Depth only. Jitter and motion vectors are the engine's to make. Another mod's author calls motion vectors "the real engineering cost" |
| May NVIDIA's files be shipped with a mod | Only inside an application, in object form, never stand-alone, with NVIDIA's marks shown and NVIDIA told before a commercial release; and the SDK may not be used in any way that puts it under an open-source licence (RTX SDKs licence of 14 March 2024, sections 1(c), 2, 4(b), 4(e), supplement 4 and 7). The licence has no word about free mods. **Decision here: the mod does not ship NVIDIA's files.** It looks for them in a folder the player fills, and does without when they are not there |
| Application id | Streamline's guide says an id "provided by NVDA" is required for NGX components; another mod reports that without one NGX currently lets it pass with a warning. NGX also has a project-id way in for engines of one's own (*unverified*: check the SDK header) |
| Frame generation (DLSS-G) | It works by taking over the present call of a Direct3D 12 or Vulkan swapchain, and needs colour without the HUD, depth, motion vectors and Reflex markers. NVIDIA's download page says Direct3D 12 is required; the Streamline API has a flag for Vulkan support. The game presents through OpenGL, which has no such call to take over |
| Smooth Motion (driver frame generation) | Works for Direct3D 11, Direct3D 12 and Vulkan programs on RTX 40 and 50 cards, switched on in NVIDIA's app. Not OpenGL. Needs no SDK and no motion vectors; lower quality than DLSS-G |
| So, for any frame generation | **The finished frame must be presented through a Vulkan swapchain of the mod's own**, in place of OpenGL's. That is the one thing both kinds need, and nothing in the engine does it yet |
| Prior art | `WpyQwq/minecraft-dlss` (Minecraft 1.20.1, OpenGL kept, Vulkan device in the mod, Streamline): only its sharing probe is built. `BST DLSS` shares with Direct3D 11 instead. Mods for Minecraft 26.3 use the game's own Vulkan renderer, which 1.21.1 has not got. They are to be learned from, not copied: licences differ and so does the engine |

## 2. The shape of it

```
 game + mods + engine draw the world        at RENDER size, projection jittered
        │  colour (HDR, before tone mapping), depth, motion vectors
        ▼
 upscaler: Aetheris's own temporal one, or DLSS on the Vulkan device (shared images, one hand-over)
        │  colour at OUTPUT size
        ▼
 bloom, tone mapping, the look's grading    at output size
        ▼
 hand, GUI (the game's own, unjittered)     at output size
        ▼
 present: OpenGL as now, or a Vulkan swapchain (needed for frame generation)
```

Everything is a setting. With upscaling off and presenting by OpenGL, the frame is what it is today, to the pixel.

## 3. Stages

### U1. Jitter (research item R-11.2)

Sub-pixel jitter on the projection the game hands to `renderLevel`, so that the engine, the game and every other mod
draw the world with the same offset. A Halton (2, 3) sequence; DLSS's guide gives the number of phases as a multiple
of the square of output size over render size (*unverified*: section 8.3 of the DLSS programming guide; a copy of the
PDF may be read for it). The engine keeps the unjittered matrices beside the jittered ones: culling, shadows,
reflections of the screen, ray starts and motion vectors use the unjittered. The hand and the GUI are not jittered.

Accepted when: with jitter on and no resolve, the world visibly shimmers by under a pixel and nothing else changes
(no culling pops, no shadow crawl, GUI and hand steady); with the full mod set (Create, Sable, Aeronautics, Veil,
Flight Goggles Compat) nothing is drawn at a different offset from the terrain; with jitter off the frame is as today.

### U2. Motion vectors

A motion-vector image at render size: for every pixel, where that surface was on the screen last frame.

- Engine terrain, far terrain and water: from depth and last frame's unjittered view-projection (the world stands
  still; only the camera moves). `uPreviousViewProjection` exists already for reflections.
- What the game and other mods draw (entities, block entities, Flywheel, Sable's sub-levels, particles, the hand): no
  per-object motion can be had from them. They get the camera's motion, and are marked in a mask (the engine can tell
  these pixels from its own by depth) so the upscaler trusts their history less.
- Moving structures the engine itself draws, when it does (E5): true motion from their last transform. Not in this
  stage; the image's format and the mask leave room.

Accepted when: a debug view shows motion as colour; standing still gives none; turning gives the same motion for near
and far pixels along a row; walking gives more for near than far; unit tests cover the reprojection arithmetic.

### U3. Render size apart from output size

The world is drawn smaller than the window. This is the stage with the most risk to other mods, and it starts with
research written down before code (new item R-U.1): how the game sizes its main target, what each installed mod does
with that size (Veil's dynamic buffers and post pipelines, Flywheel's OIT and depth pyramid, Sable, Aeronautics'
overlay), and which of two ways is sound:

- **Smaller targets**: the main target is render size during the world pass and output size for the hand and GUI.
  Every mod sees a consistent, smaller framebuffer. The hand-over between sizes happens once, after the world.
- **Smaller viewport**: targets stay output size and the world is drawn into a corner of them. Nobody's buffers are
  resized, but any pass that covers "the whole texture" (other mods' full-screen passes) reads the wrong region.

The choice is made on what the sources and a run with the full mod set show, not assumed. Render scale is a setting
(0.5 to 1.0, with named steps as DLSS has them: 0.5 performance, 0.58 balanced, 0.667 quality, 1.0 native).

Accepted when: at scale 0.5 with a plain upscale (bilinear, no temporal part) the game is whole and playable with the
full mod set, GUI and hand sharp at output size, and world-pass GPU time falls roughly with the pixel count; at 1.0
the frame is as today.

### U4. Aetheris's own temporal upscaler

Accumulates jittered frames into a history at output size: reprojects by the motion vectors, clamps history to the
neighbourhood of the new sample, weighs new samples by how near they fall to each output pixel. It is what runs on
cards and systems without DLSS, and it proves U1 to U3 without any NVIDIA file. At scale 1.0 it is temporal
anti-aliasing (E6). Bloom, tone mapping and the look's grading move after it, at output size.

Accepted when: at 4K output and scale 0.5 the picture is steady when still, converges within a quarter of a second
after a turn, shows no trails behind the hand-over mask's pixels worse than a frame or two, and costs under 1 ms.

### N1. The bridge to NGX

A native library of the mod's own, `native/` in the repository, built by a Gradle task with the installed Visual
Studio Build Tools. NGX directly, not Streamline, for super resolution: fewer parts, and no swapchain is involved. It
needs the DLSS SDK's headers and static library on the build machine (not committed; on the owner's machine the SDK
is at `E:/SDKs/NVIDIA-DLSS`, DLSS 310.9.16, and where it is can be set), and `nvngx_dlss.dll` at run time.

Where the two libraries come from on a player's machine (the owner's decision, 2026-11-30):

- **The mod's own library is packed in the mod's jar**, unpacked to `<game>/aetheris/native/` and loaded from there
  when DLSS is switched on. It is the mod's own code and matches the mod's version.
- **NVIDIA's `nvngx_dlss.dll` is never in the jar.** When the player switches DLSS on and it is not yet in
  `<game>/aetheris/nvidia/`, the mod asks first: a screen naming the file, where it comes from (NVIDIA's own public
  repository, never a copy of the mod's), its size, and NVIDIA's licence with a link, with accept and cancel. On
  accept it downloads that one file of one pinned version, checks its SHA-256 against the value built into the mod
  before it is ever loaded, and keeps it. A wrong hash, a failed download or a cancel leaves DLSS off and says why.
  A player may also put the file in that folder by hand, for a machine that is offline.
- CurseForge's rules were read on 2026-11-30 (its "Third Party Downloads" policy is worded about download links on a
  project, and says nothing of a file fetched at run time); the owner's decision is that the download is fine there.
  The licence's terms on showing NVIDIA's marks apply to the integration however the file arrives.

- NGX's required instance and device extensions are asked for before the Vulkan device is made;
  `VulkanDevice.create` gains a way to be given extra extensions.
- A Java face, `gfx.vk.Dlss`: available or not and why, create for a render size, output size and quality, evaluate
  with the shared images' Vulkan handles, jitter and reset flag, close. Owned and labelled like every device object.
- Proven by a check at start-up beside the cross-API checks: a known low-resolution pattern in, a full-size image
  out, read back by OpenGL.

Accepted when: with the files present the check passes and logs DLSS's version; with them absent the mod starts and
says DLSS is not available; the jar contains nothing of NVIDIA's.

### N2. DLSS in the frame

DLSS takes U4's place when chosen: the same inputs, handed over to Vulkan once a frame through the device link
(`gfx.api.DeviceLink`), with HDR colour before tone mapping and the engine's exposure. Quality modes map to U3's
scales; DLAA is scale 1.0. History is reset on a teleport, a dimension change and a resize.

Accepted when: at 4K output, quality mode, the owner judges the picture against native; the hand-over and evaluation
are timed; switching between off, Aetheris's upscaler and DLSS in the settings screen works without a restart.

### F0. Presenting through Vulkan (a spike, pass or stop)

The finished OpenGL frame is copied to a shared image and presented by a Vulkan swapchain of the mod's own, on a
child window laid exactly over the game's, with OpenGL's own buffer swap left out while it is on. To be found out,
not assumed: that Windows and the driver allow it beside the game's OpenGL context; input, focus, resize, minimise,
fullscreen and borderless; vertical sync and the game's frame limiter; screenshots and capture programs; what it
costs a frame.

Accepted when: the game is playable presenting through Vulkan, switches back to OpenGL presenting without a restart,
and the cost is measured. Then, with the owner switching it on in NVIDIA's app, whether Smooth Motion takes effect
for the game is recorded, yes or no. If presenting through Vulkan cannot be made sound, frame generation stops here
and the reason is written down.

### F1. Frame generation

Decided after F0. In order of preference: DLSS Frame Generation through Streamline on the mod's swapchain, if
Streamline reports it supported on a Vulkan device (first thing to check: the download page says Direct3D 12), with
Reflex markers, colour without the HUD, depth and motion vectors; otherwise Smooth Motion through F0, which needs
nothing more from the mod than F0 itself and a note in the settings screen saying where to switch it on.

#### F1 as settled on 2026-11-30

F0 passed: the frame is presented through a Vulkan swapchain of the mod's own on the owner's card. And the DLSS SDK
turned out to have what Streamline's pages did not say: NGX's own interface to DLSS Frame Generation for Vulkan
(`nvsdk_ngx_defs_dlssg.h`, `nvsdk_ngx_helpers_dlssg_vk.h`, and `doc/DLSS-FG Programming Guide.pdf`). The application
gives it the finished frame, depth, motion vectors and the camera's matrices, is given back a frame between this one
and the last, and presents both itself. No swapchain is taken over and Streamline is not needed. So:

- **Two routes, both kept.** Smooth Motion needs nothing more than `presentThroughVulkan` and the owner's switch in
  NVIDIA's app; it is tried first because it costs nothing. DLSS Frame Generation through NGX is built as the mod's own.
- **One Vulkan device for upscaling, frame generation and presenting.** Today DLSS runs on one device and the
  presenter on another; frame generation needs the frame, its depth and its motion on the device that presents. A
  single device is made with NGX's extensions and the presenting ones together, and both users are given it.
- **The bridge** gains frame generation: whether the card and driver offer it, the extensions it asks for, create for
  a size and backbuffer format, evaluate, release; and NVIDIA's second file, `nvngx_dlssg.dll`, pinned, hash-checked
  and fetched by the same box as the first.
- **What it is given**: the finished frame as presented (with the interface); the frame before the interface was drawn
  (the engine has it at the point where it brings the world up to the window's size), so that the interface is not
  smeared; depth and motion at the render size, the same pictures DLSS is given; clip-to-previous-clip and the other
  matrices, without jitter.
- **Presenting two frames for one drawn**: the generated frame first, then the real one half a frame's time later.
  The pacing is the hard part and is designed from NVIDIA's guide, not guessed: who waits, on which thread, and what
  vertical sync and the game's frame limiter mean then.
- **Latency.** Showing a frame between two means holding the newer one back. NVIDIA pairs frame generation with
  Reflex for that reason; whether the mod can use Reflex on its Vulkan device (`NvLowLatencyVk`) is to be found out.

Accepted when: with it on, the frame rate shown is about twice the frame rate drawn, the generated frames are not
visibly wrong standing still or turning, the interface does not smear, switching it off restores today's presenting
without a restart, and the added delay is measured.

### Later, not planned here

Ray Reconstruction in place of the denoiser; FSR as a third upscaler; true motion vectors for entities.

## 4. Order, and what can be built side by side

```
U1 ─► U2 ─► U3 ─► U4 ─► N2
                        ▲
N1 (needs the SDK) ─────┘
F0 ─► F1
```

- **U1 to U4** are one piece of work in the engine's frame (the renderer, the shaders, the mixins round `renderLevel`).
- **F0** touches the window and the Vulkan device only, and can be built at the same time.
- **N1** is self-contained (native code, one Java class, a start-up check) and can be built at the same time, once
  the owner has put the DLSS SDK on the machine and accepted its licence. It meets the others only in N2.

## 5. Rules that hold throughout

- Every part is a setting, off restores today's frame, and the engine stays switchable to vanilla.
- No API of the game's or of another mod's is assumed: each is checked in the decompiled sources first.
- Additive mixins only on methods Veil also targets (`LevelRenderer.renderLevel`); nothing of another mod's is
  redirected or overwritten.
- Nothing of NVIDIA's is committed or packed into the jar.
- Unit tests for what needs no graphics card; a phase note for each stage, saying plainly what was not seen running.
- No 4K frame-time claims until measured on the card.

## 6. Risks

- **Jitter and render size touch every mod's drawing.** A mod that caches the projection, sizes a buffer once, or
  covers the whole of a texture can break. U1 and U3 are accepted only with the full mod set.
- **Motion vectors for what the engine does not draw are the camera's only.** Fast entities, Create's moving parts
  and Sable's ships will smear or ghost under any temporal upscaler until the engine draws them itself (E5).
- **Presenting through Vulkan may not be possible** beside the game's OpenGL window, or may break capture and
  overlays. F0 exists to find out cheaply.
- **Latency.** Frame generation adds a frame of delay; without Reflex markers it may feel worse than it measures.
- **NVIDIA may refuse or disable** an integration without an application id of its own; the mod must run without DLSS.
- **Other cards.** Everything here has one test machine, an RTX 5090.
