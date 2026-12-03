# DLSS Ray Reconstruction: the spike, and the plan for the whole of it

Work list item 10's option (2026-12-03). The spike is built: the bridge's calls, the capability check, NVIDIA's file
known, and a self-test behind a switch, off by default. This document is the plan for the full integration, which is a
batch of its own: for the owner to agree before anything of it is built. Nothing in the frame changes with the spike;
DLSS, frame generation and presenting are exactly as they were.

Sources: NVIDIA's "DLSS-RR Integration Guide" in the SDK at tag v310.9.16 (`doc/DLSS-RR Integration Guide.pdf`, "the RR
guide" below), its headers `nvsdk_ngx_defs_dlssd.h`, `nvsdk_ngx_params_dlssd.h` and `nvsdk_ngx_helpers_dlssd_vk.h`, and
the DLSS programming guide in the same SDK.

## What ray reconstruction is

One network that denoises and upscales together. It takes the noisy traced colour at the render size, with the
surfaces' diffuse albedo, specular albedo, normals and roughness as guides (and optionally the distance each reflection
ray travelled), plus the depth, motion vectors and jitter DLSS already takes, and gives the denoised picture at the
output size. It replaces DLSS Super Resolution while it is on (RR guide 3.2: "When DLSS-RR is enabled, it effectively
overrides DLSS-SR execution") and is meant to replace the engine's own denoisers too. Its modes are DLSS's (performance,
balanced, quality, ultra performance, DLAA); it has no dynamic resolution (3.3), and no exposure, automatic exposure or
sharpening (3.7).

## The spike, as built

- **Bridge** (`native/aetheris_dlss.cpp`, ABI 3 to 4): ray reconstruction's capability check (the
  `SuperSamplingDenoising` parameters), its optimal settings and statistics (NVIDIA writes those two helpers only for
  Direct3D and CUDA, so they are written out as NVIDIA's are), create (`NGX_VULKAN_CREATE_DLSSD_EXT1`), evaluate
  (`NGX_VULKAN_EVALUATE_DLSSD_EXT`: colour, depth, motion, output, the four guides, the specular hit distance with the
  camera's two matrices, specular motion vectors) and release. Each feature has a parameter map of its own, so DLSS's
  map is never touched; the capability, settings and statistics queries each allocate a capability map afresh, as frame
  generation's do. DLSS's and frame generation's calls are as they were, to the character.
- **Java**: `gfx.vk.RayReconstruction` (the check after NGX starts, render sizes, create, evaluate with guides,
  memory, timing), `NgxBridge` (the new calls, ABI 4), `DlssFiles.Nvidia.RAY_RECONSTRUCTION` (`nvngx_dlssd.dll`,
  48,343,664 bytes, its release and development builds' SHA-256 from the SDK's files at v310.9.16). The check before NGX
  starts (card, driver, Windows, and the Vulkan extensions) is the existing one with the new feature number.
- **Not offered for download.** NVIDIA's other two files come by the download box, with the player's consent
  (`DlssDownload`); this one is known by its hash and its address at the same tag, but nothing offers it. To try the
  self-test, put the SDK's `lib/Windows_x86_64/rel/nvngx_dlssd.dll` in `<game>/aetheris/nvidia/` by hand. It is not asked
  ahead when the shared Vulkan device is made (`VulkanDevices.AHEAD`), so a file of it there changes nothing.
- **Self-test** (`integration.RayReconstructionCheck`, `-Daetheris.dlssRayReconstruction=true`, beside DLSS's own check):
  loads the libraries, asks both checks, makes a device of its own, starts NGX, logs the version and the render size of
  each mode for 4K, then denoises DLSS's check pattern with up to 24 of 255 of white noise per channel per frame, with the
  blocks as diffuse albedo, normals towards the camera and roughness in their alpha, over 64 jittered frames. Every pixel
  well inside a block must come back within 20 of its colour, and the mean error be at most a quarter of the noise's
  reach (half what the noise alone leaves). It logs the last evaluation's GPU time and the video memory held.
- **Not seen running.** Nothing of it has run on the card: the bridge was built and links, the Java parts are unit
  tested, the self-test has not been run.

## The frame today, where it matters

In order, at the render size unless said: the G-buffer; the tracer's rays (sun, lamps, bounce, mirrors, late rays);
four separate steadying filters (the sun's `trace/denoise.frag`, 3x3 and a 0.12 blend; the lamps' in
`trace/lamps.comp`, a 3x3 vote, 0.15; bounce's `trace/bounce.frag`, 5x5 at stride 2, 0.07; late rays, spatial only);
mirror reflections not denoised; the lighting pass into the float scene, which holds light (SH15 stage 2); water and
glass; the light in the air; bloom in light (strength 0.75); the fit to finished colour; the game's particles and the
hand. Then `Upscaling.bringUp` brings the finished picture, 0 to 1, up to the window's size (DLSS without its HDR flag,
or the engine's temporal upscaler), then motion blur, the cut to eight bits with the screen's grain, the portal
crossing, and frame generation.

## What the full integration moves, and where

1. **Ray reconstruction before bloom and the fit.** It reads the float scene's light, linear and above 1 where it is,
   made with the HDR flag (the RR guide's 3.1: before tone mapping, as early in post-processing as can be). Bloom and the
   fit then run at the output size on its output, and the game's particles and hand are drawn after them at the output
   size, or at the render size into a transparency layer ray reconstruction only upscales (`pInTransparencyLayer`, RR
   guide 3.4.10). Motion blur, the cut to eight bits, the portal crossing and frame generation stay after it as now.
2. **Raw signals into the lighting pass.** With ray reconstruction on, the lighting pass reads the tracer's answers as
   they come, each frame, not steadied: the sun's few rays, the lamps' votes, bounce's one sample, the mirrors' rays. The
   four filters are not run for the picture. Two of their other readers keep what they need: the sun's edge-ray skip
   (`trace/depth.comp` reads the steadying's "settled" mark) and the light in the air (it reads the steadied lamp
   answers). The first can keep a cheap settled mark of its own; the air either keeps a half-size steadying of its own or
   goes through ray reconstruction with the rest, to be tried.
3. **No correlated sampling.** The RR guide's 3.5 asks for independent white noise and no checkerboard. The lamps' "half
   in turn" and bounce's one pixel in N are random per pixel and frame already (a hash of place and frame) and may stay;
   anything that alternates halves of the screen in a fixed order must not be on with ray reconstruction. The jitter
   cycle becomes at least 32 phases (3.6).
4. **The guides, one pass at the render size** after the G-buffer, written into images shared with the Vulkan device:
   - diffuse albedo: the G-buffer's base colour, times one minus metalness (LabPBR's reflectance of 230 and above names
     a metal), linear, (0.5, 0.5, 0.5) for the sky;
   - specular albedo: from the reflectance (F0, or the base colour for a metal), roughness and the angle to the camera,
     by the RR guide's appendix sums (`EnvBRDFApprox2`), 0 for the sky;
   - normals: the G-buffer's octahedral normal decoded to world space, 16-bit floats, 0 for the sky;
   - roughness: linear, from LabPBR's perceptual smoothness, into the normals' alpha (packed mode), 0 for the sky.
   Three images, 16 bytes a pixel; at 2560x1440 (quality for 4K), 59 MB of shared memory.
   - The **specular hit distance** from the mirrored rays (`trace/mirror.comp` already knows each one's start and the
     tracer where it met something), 65504 for the sky, with the camera's world-to-view and view-to-clip matrices, so
     ray reconstruction can move reflections by their own motion, not the surface's.
5. **Water and glass.** They are drawn after the G-buffer, blended. The RR guide (3.4.1, 3.4.8) asks that where a
   reflecting window or water dominates, the guides lean towards the transparent surface, and that depth, normal and hit
   distance follow one surface consistently. So the water and glass passes also write their guide values (a second
   output each, blended as their colour is). Water's refraction resamples the picture behind it, which the RR guide
   (3.5) singles out as the hard case: resampled noise is correlated and is not denoised. The mitigations it lists, in
   order of cost: refract the guides with the colour; give the refraction a lightly steadied copy of the background
   (a cheap temporal pass over only what is under water); or mask and drop pixels by blue noise.
6. **Motion.** The same motion vectors and the same mask of pixels whose motion is the camera's only
   (`pInBiasCurrentColorMask`, which the evaluation also takes: to be added to the bridge's arrays then), so creatures
   and machines trail no more than with DLSS today.
7. **A setting, never a default by itself.** "Denoising: Engine / DLSS Ray Reconstruction", offered only with DLSS on
   and the file present; with it off every pass above is as it is today (the memory note: traced features are settings,
   and the look with them off is unchanged). The download box offers the third file only when the owner agrees to it.

## What it does to the approved looks

- **Glass reflections** (approved 2026-12-02). The traced reflections on stained glass and panes would go through ray
  reconstruction instead of being shown as traced. With the hit distance given they should hold still while moving; if
  it is not given they smear with the surface's motion. Their sharpness and their colour may change; the glass ceiling
  is the first thing for the owner to look at.
- **Water** (our plain water, approved with the built-in pack). Its reflections, as glass's. Its refraction is the risk
  above: grain left under the surface, or a softer, slightly lagging view through it. Animated water normals feed the
  guides; if they shimmer in the guides, ray reconstruction shimmers, and the guide's advice (3.5) is then to give it
  constant values for the refracting surface.
- **The portal crossing** (approved 10/10). It runs after the upscaler on the finished picture at the window's size, and
  stays there: its look should not change. To check once, as it reads the frame that ray reconstruction made.
- **SH15's bloom in light** (approved 2026-12-03). Bloom moves from the render size to the output size and reads the
  denoised light. If its radii are in pixels, they must be scaled by the output's size over the render's to spread as
  now; its strength stays 0.75. The light above white must reach ray reconstruction unclipped (half floats do), or the
  bloom of lamps and lava would dim. The fit's arithmetic is unchanged; it runs on more pixels.
- **Lava** (shimmer, falls, in reflections, approved 2026-12-03). Animated surfaces are where a temporal network ghosts;
  to look at in motion, with the mask of animated textures (`pInAnimatedTextureMask`) as the remedy if it does.
- **Grain** (SH16) and the cut to eight bits stay after everything, as now.

## Costs, guessed

At 4K on the owner's RTX 5090, against the 5 ms budget for 200 fps:

- **Ray reconstruction's own evaluation**: NVIDIA's table for the 5090 at 3840x2160 in performance mode is 2.12 ms
  (presets Default and F) or 1.83 ms (D and E); quality mode a little more, about 2.3 to 2.6 ms (guessed: the input is
  larger, the output the same). DLSS Super Resolution, which it replaces, is 0.87 to 1.05 ms on the same card and size
  (DLSS guide, presets J/K and M). So **about +1 to +1.5 ms** for the network.
- **The engine's filters no longer run for the picture**: the four steadying passes, guessed 0.3 to 0.6 ms together at
  2560x1440 (to be measured from the frame's own timings): **-0.3 to -0.6 ms**, less whatever the air and the edge-ray
  skip keep.
- **The guides pass**: one full-screen pass reading the G-buffer, writing 16 bytes a pixel: about 0.05 to 0.1 ms; the
  water and glass outputs about the same again. **+0.1 to +0.2 ms.**
- **Bloom and the fit at the output size** in place of the render size: 2.25 times the pixels at quality: **+0.1 to
  +0.2 ms.**
- **Hand-over**: three or four more shared images at the render size, no more hand-overs (they go with DLSS's).
- **Video memory**: NVIDIA's table gives 579 MB at 4K (Default and F; 468 MB for D and E) on the 50 series, against a few
  hundred for DLSS; the guides 59 MB: **about +300 to +450 MB.**

Altogether **about +1 to +1.8 ms a frame** for the same rays, a fifth to a third of the budget. It pays only if the rays
are then cut: that is what item 10 is for (it lets items 5, 7 and 8 send fewer rays without visible grain). The lamps
cost 4.3 to 6 ms in the street at native (item 11); one or two shadow rays a pixel where there are about nine today,
bounce at one pixel in four, the sun's edge rays fewer, are where the frame comes back, if ray reconstruction holds the
picture at those counts. That is the measurement that decides the batch.

## What to measure

1. **The self-test** on the owner's card (`-Daetheris.dlssRayReconstruction=true`, with the file put in by hand): that
   both checks pass, the render sizes, the pattern passing, the evaluation's time and memory. One run; no picture to
   judge.
2. **Cost in the frame**, alternated in one sitting (the work list's lesson from SH15: runs hours apart drift 5 to 6%),
   at 3840x2160 in quality and performance, in the five bench scenes: ray reconstruction's evaluation (its timestamps),
   DLSS's in the same places, the four filters' passes from the frame's timings, bloom and the fit before and after the
   move, the guides pass, the card's heap.
3. **The ray budget sweep**, with ray reconstruction on: lamps at fewer rays a pixel, bounce at 1 in 2 and 1 in 4, the
   sun's edge rays fewer; frame time against the picture at each step, in the street at night (many lamps, glass,
   reflections: the owner's worst case) and over the lake.
4. **The picture**, for the owner, still and moving: the glass ceiling, the water test, the street at night, the portal
   crossing, bloom on lamps and lava, a creature walking and a machine turning (trailing), strafing past a mirror floor
   (reflections' motion), lava falls. NVIDIA's development library (`-Daetheris.ngxDevelopmentLibraries=true`, its hash
   is pinned too) shows the guides on screen (CTRL+ALT+F12) for checking them.

## Order of the batch

1. The guides pass and the shared images, checked against the development library's overlay.
2. Ray reconstruction in place of DLSS, still after bloom and the fit, with the filters still on: proves it runs in the
   frame and measures its cost against DLSS's.
3. Ray reconstruction before bloom and the fit, the particles and hand after; bloom's radii scaled.
4. The raw signals, the filters off for the picture; the air and the edge-ray skip given what they need.
5. Water's and glass's guides and hit distances.
6. The ray budget sweep, then the owner's look.

Each step behind the one setting, which stays off until the owner has seen it.
