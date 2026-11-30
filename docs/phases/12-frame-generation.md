# Frame generation (stage F1)

Date: 2026-11-30. Stage F1 of `docs/architecture/13-upscaling-and-frame-generation.md`, as settled there on the same
day: NVIDIA's DLSS Frame Generation called through NGX's own interface on the mod's Vulkan device, with the mod
presenting the generated frames itself through the Vulkan swapchain it already has (F0). Built in six steps on branch
`f1-frame-generation`, unit-tested, and the native bridge proven **outside the game** on the RTX 5090 (driver 621.40):
NGX says frame generation is available, a feature is made and evaluations on blank images are accepted. **Nothing here
has run in the game**, and no generated frame has been seen on a screen: see "Not verified, plainly" and "To verify on
the card" at the end.

Every part is behind the setting `frameGeneration` (off by default). With it off the frame, its presenting and the device
are what they were, except that DLSS and presenting now share one Vulkan device (step 1).

"The guide" below is `doc/DLSS-FG Programming Guide.pdf` in NVIDIA's DLSS SDK 310.9.16 at `E:/SDKs/NVIDIA-DLSS` (the
document says version 310.7.0, June 2026), read in full on 2026-11-30 (its text taken out with `pdftotext`, already on
the machine; nothing of NVIDIA's is in the repository). It numbers only its seven integration chapters; other parts are
named by their headings. "The header" is `include/nvsdk_ngx_defs_dlssg.h`, `nvsdk_ngx_params_dlssg.h` and
`nvsdk_ngx_helpers_dlssg_vk.h` of the same SDK.

## What the guide says about calling frame generation directly on Vulkan and presenting the frames oneself

- **The direct route is allowed on Vulkan.** "Purpose": "It serves as the complete technical resource for integrating
  and troubleshooting DLSS-FG using the NGX SDK", and "NVIDIA recommends integration of DLSS-FG via the NVIDIA Streamline
  SDK" (a recommendation, not a requirement). "Integration Guide, Prerequisites": "A game or other graphics application
  that uses D3D12 or Vulkan"; chapter 1: "your application must use one of DirectX 11, DirectX 12, Vulkan (version 1.1 or
  higher), or CUDA"; the API reference has the Vulkan helpers `NGX_VK_CREATE_DLSSG` and `NGX_VK_EVALUATE_DLSSG`. Nothing
  in it asks for anything this build cannot give.
- **The application presents.** Chapter 7: "The DLSS-FG feature itself does not handle timing or presentation; this is
  the responsibility of your application"; "instead of presenting the rendered frame, you pass it to the
  NVSDK_NGX_EvaluateFeature function"; "both the generated frame and the retained rendered frame must be presented to the
  display using your graphics API's present function"; "Present the generated frame as soon as EvaluateFeature
  completes. Present the retained rendered frame at the correct time to achieve equal time intervals between frames. This
  typically requires you to present asynchronously from the main render thread." Keeping the real frame: "Using
  NVSDK_NGX_Parameter_OutputReal: This is the recommended method."
- **Latency and Reflex.** "DLSS Frame Generation Overview": "the presentation of frame 2 must be delayed by the time
  taken to generate and present frame 1.5 ... To minimize the impact of the added latency, DLSS-FG works with NVIDIA
  Reflex." That is all the guide says of Reflex: no call, no requirement.
- **What it does not say.** The guide says nothing of vertical sync, of fullscreen modes (the header defines a
  `DLSSG.FullscreenMode` and a `DLSSG.TargetFrameRate` parameter that the guide never mentions; neither is used), of
  "not rendering game frames" beyond one line (the struct field: "paused in menu, playing video cut-scenes"), and it has
  no deployment checklist. Where it is silent, this note says so beside the decision.

## What was built, step by step

### 1. One Vulkan device for DLSS and presenting (commit 4a94fb6)

- `gfx/vk/DeviceShare` (plain logic, tested without a card): users take the device with the extensions they need; it is
  made with all of them together; a user asking for one it lacks makes it be made again, every other user being told to
  let go first (`Holder.letGo`: close everything made on it, now) and taking it up again at its next frame, finding the
  new device; the last to let go closes it. It also keeps objects the users share on the device (`shared`), closed before
  the device: NGX's instance (step 2).
- `integration/VulkanDevices` is the one share. `DlssUpscaling` takes it with NGX's extensions (and the presenting ones as
  well when presenting through Vulkan is switched on, so the two do not make it twice at start-up; and without them if a
  device that can present cannot be had), lets go when told and takes it up again at its next frame (NGX started again,
  the feature made again). `VulkanPresenting` takes it with the presenting extensions (and frame generation's while that
  is on), and when told to let go closes its presenter at once and starts it again at the next swap (OpenGL shows that
  one frame). `VulkanPresenter` no longer owns a device: it is given one and gives its command buffers back when closed
  (`VulkanDevice.freeCommandBuffers`). The start-up check `PresentCheck` makes a device of its own, as before; so does
  `DlssCheck`. The ray tracer's device (`TracedSun`) is untouched.
- `VulkanDevice.Extensions` gains `covers` and `with`.
- Each user works alone: DLSS with presenting off makes a device with NGX's extensions only; presenting with no file of
  NVIDIA's makes one with the presenting extensions only.
- What was re-read to be sure nothing that passed before changed: `11-presenting-through-vulkan.md`'s window events and
  falling-back sections against the presenter's code (create, present, close, window closing, the engine switched off),
  the N2 section of `11-dlss-bridge.md` against `DlssUpscaling` and `AetherisClient.dlssWanted`/`dlssFrame` (open, frame,
  failure, close with the engine), and both start-up checks; every unit test passes.

### 2. The bridge (commit c2b1203)

- `native/aetheris_dlss.cpp`, ABI 2: the discovery queries (instance and device extensions, feature requirements) take
  the feature (DLSS 1, frame generation 11); `generationCapabilities` reads a capability map allocated afresh
  (available, needs a newer driver and its version, the initialisation result, `MultiFrameCountMax`; guide chapter 4 and
  "Capability Parameters"), so a `nvngx_dlssg.dll` put in place after NGX was started is seen; `generationCreate` makes
  the feature with a parameter map of its own (chapter 3: "we recommend creating a separate parameter map for each
  feature"), sets `DLSSG.InternalWidth`/`InternalHeight` and `DynamicResolution` itself (the helper sets only the
  backbuffer's size and format, and "your depth and motion vector resources must match the Render Width and Height
  specified during feature creation"), with node masks 0 ("Use 0 for single-GPU setups"); `generationEvaluate` records
  one evaluation through `NGX_VK_EVALUATE_DLSSG` with every input, both outputs and the left-out buffer;
  `generationRelease`. It builds with `/W4 /WX` and no warning. `nvsdk_ngx_helpers_dlssg_vk.h` includes `vulkan/vulkan.h`,
  so the build fetches Khronos's `vulkan.h` at the same pinned tag (v1.3.236, SHA-256
  `3271c3f2...6862ce98b0`), which with no platform defined includes only the two headers fetched before.
- `gfx/vk/Ngx`: NGX started once per device (API reference, `NVSDK_NGX_Init`: "the SDK needs to be initialized
  independently for each device"), shared by `Dlss` (`Dlss.on(ngx)`; `Dlss.open` keeps starting one of its own for the
  check) and `FrameGeneration`. The frame's NGX is kept by the share and shut down before the device closes.
- `gfx/vk/FrameGeneration`: `on(ngx)` (available or why not, in a player's words), `createFeature`, `Feature.record`
  into a command buffer of the caller's with the layout barriers round it (inputs to the read layout and back, outputs in
  the general layout), timestamps per set, `close` after the device is idle (chapter 5: "Do not destroy a feature
  instance while its resources are in use").
- `gfx/vk/GenerationCamera`: the camera in NGX's conventions (step 3).
- `DlssFiles.Nvidia`: `SUPER_RESOLUTION` (`nvngx_dlss.dll`, as before) and `FRAME_GENERATION`:
  - `nvngx_dlssg.dll`, version 310.9.16 (file version 310.9.16.0, read by the bridge), 7,506,544 bytes;
  - SHA-256 `8d59d49b36410dd6b62fef2503a5871d347415bd85d943fa0848563a95dd50c7`, computed from
    `lib/Windows_x86_64/rel/nvngx_dlssg.dll` in the SDK at tag v310.9.16 (commit 9981c63);
  - URL `https://raw.githubusercontent.com/NVIDIA/DLSS/v310.9.16/lib/Windows_x86_64/rel/nvngx_dlssg.dll`, worked out
    as `DlssFiles` does for the first (the tag, the release folder); a HEAD request answered 200 with that length.
  - Each feature checks only its own file (`Dlss.Libraries.load(game, version, needed)`).
  - With `-Daetheris.ngxDevelopmentLibraries=true` the SDK's development builds are taken too, by their own pinned
    SHA-256 (`90f2f70d...1bf2b940` for `nvngx_dlss.dll`, `b49508de...af837fdc` for `nvngx_dlssg.dll`), for NVIDIA's
    debugging aids (the guide, "Debugging Tools and Hotkeys": visualisation is "only available in development
    versions"). Never downloaded, never on by default; such a build draws NVIDIA's watermark.
- The download box (`DlssDownloadScreen`) takes the files needed and the feature's name; `gfx/vk/DlssDownloads` fetches
  them one after another as one download (the bar over all of them; the first failure or cancel stops the rest; a file
  that came whole is kept). With two files it says so plainly, word for word from `en_us.json`:
  > **Download NVIDIA's files for DLSS Frame Generation?** DLSS Frame Generation needs two files that NVIDIA makes. They
  > do not come with Aetheris, so Aetheris is about to download both of them for you. This happens once. What: two
  > files. NVIDIA's DLSS library, nvngx_dlss.dll (56.2 MB), and NVIDIA's DLSS Frame Generation library, nvngx_dlssg.dll
  > (7.2 MB), both version 310.9.16: 63.4 MB in all. ...

  With one file it reads as before, naming the feature. While two come down: "Downloading NVIDIA's files, 1 of 2:
  nvngx_dlss.dll...".

### 3. What it is given, each frame (commits e4900b4, 97a8ce0)

| Input | What it is | Where it is made |
|---|---|---|
| Backbuffer (`pBackbuffer`) | The finished frame as presented, interface and all: the presenter's own shared frame (RGBA8, window size), which OpenGL's copy has turned over | At the swap, the presenter's copy, as in F0 |
| HUD-less (`pHudless`) | The frame before the interface was drawn: the main target's colour at `AetherisClient.worldFinished`, after the world is brought up to the window's size and before the game binds the main target for the interface, copied into a shared RGBA8 image of the window's size, turned over the same way; only while frame generation runs | `FrameGenerating.worldFinished` → `VulkanPresenter.captureHudless` |
| Depth (`pDepth`) | R32F at the render size: the world's depth kept at the end of the world pass (`Upscaler.frameGenerationWorldDepth`, at `AetherisClient.levelEnd`), with whatever was drawn after the world and nearer (the hand) on top, turned over | `shaders/upscale/fg_pack.frag` (`Upscaler.frameGenerationPack`) at `worldFinished` |
| Motion (`pMVecs`) | RG16F at the render size: the engine's motion vectors (`upscale/motion.frag`) in render pixels, x right, y down, turned over; none where the hand is | The same pass |
| Camera | `cameraViewToClip`, `clipToCameraView`, `clipToPrevClip`, `prevClipToClip`, jitter, motion scale, position, up, right, forward, near, far, field of view, aspect | `GenerationCamera.of`, from `TerrainRenderer.frameViews` (the two unjittered view-projections the motion vectors are measured between) and the game's camera |
| Flags | `reset` on a new world, a teleport (over 8 blocks in a frame), the first evaluation of a feature and after any frame not generated from; `depthInverted` 0; `cameraMotionIncluded` 1; `notRenderingGameFrames` 0 (such frames are not evaluated at all, below); `motionVectorsInvalidValue` the largest float | `GeneratedFrames.submit` |
| Outputs | `pOutputInterpFrame` and `pOutputRealFrame`, RGBA8 at the window's size, private to Vulkan, in each of two sets; `pOutputDisableInterpolation`, 16 bytes the CPU reads | `GeneratedFrames` |

Why depth is kept before the hand, not taken at `worldFinished` as DLSS's is: the game clears the depth before it draws
the hand (`GameRenderer.renderLevel`: `RenderSystem.clear(256)`), so at `worldFinished` the main depth holds only the hand
(without Veil). With Veil, the clear is redirected (`PipelineGameRendererMixin.bindFirstPerson`) and the hand is drawn
into Veil's own first-person framebuffer with a depth texture of its own, so the main depth still holds the world and the
hand is not in it (see Risks). The guide asks for the depth "used by the engine during rasterization" and that depth and
motion be "spatially aligned" with the colour ("API reference, NVSDK_NGX_DLSSG_Parameter_Depth"); the kept world depth is
what the picture shows behind the hand.

Why depth and motion are not the pictures `Upscaler.dlssPack` writes for DLSS (which the guide prefers: "If an upscaler
such as DLSS-SR is in use, this resource should be the same depth resource that was provided to the upscaler"): those keep
OpenGL's rows (first row at the bottom), which DLSS cannot tell from a picture the right way up, and so are consistently
upside down to it. Frame generation is also given matrices, camera vectors and a backbuffer that is presented, so all of
its pictures must agree with each other and with the matrices. Two ways were weighed: keep everything in OpenGL's rows
(the presented frame copied the other way and turned over by Vulkan's blit; the matrices then mirrored in y if NGX takes
the top row as y = +1; NVIDIA's on-screen text upside down), or turn everything the right way up. The second was taken:
every picture is a true picture, the camera vectors are the world's own, NVIDIA's debugging aids read correctly, and the
presenter's copy already turns the frame over. It costs one pass at the render size (writing two small pictures), with
DLSS on as well as off; with DLSS off the same pass is the only one, so nothing is written "for DLSS" that DLSS does not
use. The content is the same as DLSS's, depth for depth and motion for motion.

**The conventions, one by one** (each checked on numbers in `GenerationCameraTest`):

1. **Row or column major.** The guide (chapter 6): "Camera matrices, each as a float[4][4] in row-major order (assuming
   post-multiplication)". The Ray Reconstruction guide in the same SDK (its 3.4.9) says of its matrices: "All matrices
   are Row Major Order and use left multiplication": a row vector on the left, `clip = v M`. That `M` is the transpose of
   the engine's JOML matrix (column vector on the right), and its rows laid out in order are JOML's columns laid out in
   order: each matrix is handed over as `Matrix4fc.get(float[16])` gives it. Tested: a row vector times the array read
   row by row equals JOML's `transform`.
2. **Which way clip-to-previous-clip goes.** "clipToPrevClip/prevClipToClip: Transformation from the current frame's clip
   space to the previous frame's clip space, and vice-versa" (chapter 6). Built as last frame's unjittered view-projection
   × a translation by the camera's movement since × the inverse of this frame's: every position the engine draws is
   relative to that frame's camera, so a point `q` from this frame's camera is `q + moved` from last frame's. Tested: a
   point's clip position this frame, put through `clipToPrevious`, lands where last frame's view put it, and back.
3. **Depth range.** NGX's depth is "in hardware/non-linear units ... (0 is near, 1 is far)" when not inverted
   (chapter 6; "LinearizedDepth" in the header: `lin_depth = 1 / (1 - depth)`), and the header says "the input depth
   texture must be consistent with the input camera transformation matrices". The game's projection is OpenGL's: clip
   z/w from -1 to 1, the depth buffer holding (z/w + 1) / 2 (default depth range, no clip control). Every matrix into clip
   space is put through `z' = (z + w) / 2`, so NGX's z/w is the depth buffer's value. `depthInverted` is 0. Tested: z/w
   after the remap equals the depth buffer's value, 0 at the near plane and 1 at the far.
4. **Y direction.** Every shared picture keeps OpenGL's rows (`shaders/upscale/dlss_pack.frag` says so); for frame
   generation all four pictures are turned over instead (above), so their first row is the top of the screen, which is
   the guide's own pixel convention ("Screen space pixels define (0, 0) as the upper-left corner of the screen ... positive
   Y extending down", API reference for the motion vectors; "a top-left origin for coordinates, with positive X extending
   rightwards and positive Y extending downwards", "Subrect Handling"). With true pictures, clip y up the screen is
   OpenGL's own convention, and Direct3D's; the guide does not say which way NGX's clip y points on Vulkan, and NVIDIA's
   own Vulkan samples (NVRHI) flip Vulkan's viewport to keep Direct3D's convention, so no matrix is turned over in y. The
   jitter (clip space) keeps its sign. `-Daetheris.fgClipY=flipped` turns y over in every matrix and in the jitter, for
   trying the other on the card. Tested: with true pictures, the pixel displacement the matrices give equals what
   `fg_pack.frag` writes.
5. **Motion scale.** The guide, twice (chapter 6 and the API reference): motion "in pixels at the resolution of the
   motion vector resource", mvecScale "Common values are 1 (if the values are already in the correct units)". The header
   comment says instead "scale factors used to normalize motion vectors (so the values are in [-1,1] range)", and the
   struct's field documentation repeats it. The guide is followed: `fg_pack.frag` writes render pixels, x right and y
   down, and the scale is (1, 1); `-Daetheris.fgMotionScale=normalized` hands over (1/width, 1/height) for trying the
   header's reading. For DLSS the engine already gives motion in render pixels with a scale of 1 (`DlssUpscaling`).
6. **Jitter.** "Matrix transformation from the camera view to the clip space. Should NOT contain temporal AA jitter
   offset", and in the header "IMPORTANT: All matrices should NOT contain temporal AA jitter offset". The matrices are
   built from `TerrainRenderer.steady` views (jitter taken out); the jitter, which the depth was drawn with, is given
   apart "in clip space" as the header names it (`DLSSG.JitterOffsetX`: "clip space jitter offset"), from
   `AetherisClient`'s `jitterClipX/Y`. The engine's motion vectors carry no jitter (`11-upscaling.md`), and
   `DLSSG.MvecJittered` is left unset.
7. **Field of view, aspect, near, far.** Radians (the header: "camera field of view in radians"; the guide's parameter
   page says "in degrees or radians"); vertical, `2 atan(1 / m11)`; aspect `m11 / m00`; near and far from `m22` and
   `m32` of the projection, which is the view-projection with the camera's turn taken out (`current × rotation(q)`; the
   game's view is the inverse of `Camera.rotation()`, `GameRenderer.renderLevel`). The game folds view bobbing into the
   projection, so these are the projection's as bobbed. Far is found within 0.1% (float precision at a far-to-near ratio
   of 20,000).
8. **Camera vectors.** World space, from the game's camera: `getUpVector`, `getLookVector`, and right as
   `-getLeftVector`; position the camera's (as floats).

**Frames not given.** With a screen open (`mc.screen != null`: the pause menu, the inventory, chat, every one of which
the game blurs or covers the world under), no world drawn, no motion vectors this frame, or no last frame's view, nothing
is written and the presenter shows the real frame alone; the next evaluation then resets (the guide: reset "whenever the
contents of the current frame are unrelated to the contents of the previous frame"). That is what the guide's
`notRenderingGameFrames` is for; not evaluating at all in such frames is the plainer way and leaves nothing for NGX to
guess.

### 4. Presenting two frames for one drawn (commit 97a8ce0)

`VulkanPresenter.startGeneration` gives the presenter a `GeneratedFrames` (what frame generation reads and writes on the
device, two sets of outputs) and starts a `FramePacer` thread ("Aetheris frame pacer"). From then on each frame's swap:

1. **Render thread, OpenGL**: waits on Vulkan's semaphore (if it has not already this frame, at `worldFinished`, before
   writing the HUD-less copy and depth and motion), copies the frame into the shared frame, and signals OpenGL's semaphore
   listing every shared texture (frame, HUD-less, depth, motion), which flushes.
2. **Render thread, Vulkan**: takes the next set (two turn about), waits until the pacer has let go of it (it last used it
   the frame before last), waits on the set's fence (the GPU done with the set's last work), records one evaluation into
   the set's command buffer (or, in a frame not given, a copy of the frame into the set's real image), with a barrier
   making NGX's left-out byte visible to the host, and submits it waiting on OpenGL's semaphore and signalling Vulkan's
   (the F0 hand-over unchanged: OpenGL's next writes wait for it) and the set's fence. Then it hands the job to the pacer
   and returns: OpenGL's swap is left out, as in F0.
3. **Pacer thread**: takes the job; waits on the set's fence (so "Present the generated frame as soon as
   EvaluateFeature completes"); reads the left-out byte (NGX writes non-zero "if it determined that interpolation should
   be disabled for the frame", and then "the application may wish not to present either the interpolated or rendered
   frame (since they are the same)": the generated frame is then not shown); acquires an image, blits the generated frame
   into it, submits and presents; waits until half the smoothed time between drawn frames has gone by
   (`FramePacing.realAt`), or until the next job arrives, whichever is first; acquires, blits the real frame, presents; lets
   go of the set.

**Who waits where.**

| Who | Waits on | How long, usually |
|---|---|---|
| Render thread, at `worldFinished` or the swap | Vulkan's semaphore, on the GPU (OpenGL's next writes) | Not on the CPU |
| Render thread, before submitting on a set | The pacer letting go of it (CPU, `FramePacer.awaitSet`), then the set's fence (CPU) | Nothing, unless presenting has fallen over a frame behind |
| Render thread, handing a job over | The pacer having taken the last job (CPU, `FramePacer.hand`) | Nothing, unless the pacer is still on the job before |
| Render thread, the swapchain made again | The pacer idle (`FramePacer.drain`) | Up to half a frame, at a resize or a switch of vertical sync |
| Pacer | The set's fence; an image from the swapchain (250 ms limit, as F0); `vkQueuePresentKHR` (blocks under first-in first-out as a vertical-synced swap does); the pacing time | Generation (about 1.5 ms on the card), then T/2 |

**The Vulkan queue's external synchronisation** (Vulkan: a `VkQueue` is externally synchronized for `vkQueueSubmit`,
`vkQueuePresentKHR` and `vkQueueWaitIdle`; a `VkSwapchainKHR` for acquiring and presenting; a `VkCommandPool` for every
use): every submission, presentation and wait on the shared device's one queue holds `VulkanDevice`'s queue lock
(`submit`, `present`, `waitIdle`, and the device's own submissions and closing); while the pacer runs only it acquires from
and presents to the swapchain, and the render thread makes the swapchain again only after `drain` has found it idle; the
pacer records into a command pool of its own (`VulkanDevice.createCommandPool`), with its own fences and acquire
semaphores; a set's images are touched by only one thread at a time (`awaitSet`); fences are reset only by the thread
about to submit with them, once the other is done waiting on them. Ordering on the GPU between the two threads' work needs
no semaphores: both submit to the same queue, a job is handed over only after its work is submitted, and every command
buffer begins with a barrier whose first scope covers all earlier submissions. The lock round handing jobs over makes
what the render thread wrote (the swapchain, its semaphores) visible to the pacer. NGX is called only on the render
thread (the guide: "NGX APIs are not thread-safe").

**Vertical sync and the game's frame limiter.** Present modes are F0's (vertical sync on: first-in first-out; off:
immediate, else mailbox, else first-in first-out). With vertical sync on, each present waits for a refresh: the pacer
falls behind as soon as two presents a drawn frame are more than the screen can show, the render thread then waits in
`hand`/`awaitSet`, and the frames drawn settle at half the refresh rate with every refresh showing a new frame, generated
and real in turn. Below half the refresh rate the pacer spaces the two presents T/2 apart and each lands on its own
refresh, as evenly as the refresh allows. A present that blocks holds the queue lock, so the render thread's next
submission can wait up to a refresh: the throttling vertical sync gives anyway. With vertical sync off, each present shows
at once (immediate, may tear) or at the next refresh (mailbox), and twice as many frames are shown as are drawn. The
game's frame limiter (`RenderSystem.limitDisplayFPS`, after the swap) limits the frames drawn, as before: with frame
generation on, up to twice the limit are shown. A limit on what is shown was not built: the guide says nothing of it.

**Falling back.** NGX refusing to make the feature or to evaluate (`GeneratedFrames.Refused`, thrown before anything of
the frame is submitted) stops frame generation at once, logs "Frame generation is not in effect: it failed while
running: ...; The real frames are presented alone", and the same frame is presented as in F0 (the hand-over semaphores
are untouched, so F0's path consumes them). Failing to write the inputs at `worldFinished`, or to make the pictures for a
new window size, does the same. Anything else (a Vulkan error on either thread, the swapchain giving no image for 20
presents running, the surface or device lost) is a presenting failure: the presenter is closed and OpenGL presents again,
with F0's one line. Every failure is kept until the setting is switched off and on.

**Starting and stopping.** At each swap (`FrameGenerating.atSwap`) with the presenter running: switched on, frame
generation's libraries are loaded and NGX asked for its extensions (once), the device made again with them if it lacks
them (the presenter lets go and starts again the next frame), NGX started on the device (or the one DLSS started reused),
`FrameGeneration.on` asked, and `startGeneration` called; switched off, `stopGeneration` (the pacer stopped and joined,
the device idle, everything let go of). On the card, frame generation and DLSS ask for the same extensions (below), so
with DLSS on nothing is made again.

### 5. Settings and report (commit 6371bdf)

- `frameGeneration` in `config/aetheris-client.toml` (off). On the video screen, beside DLSS, in place of the greyed-out
  "Upscaling (DLSS)" and "Frame Generation" buttons (both gone, with `planned()` and their strings). Switching it on
  switches `presentThroughVulkan` on (switching it off leaves presenting as it is, so presenting stays F0's), and first
  opens the download box for `nvngx_dlssg.dll`, and for `nvngx_dlss.dll` too when DLSS is on and its file has gone; it is
  on only if that ends with every file there. Motion vectors are made while it is wanted.
- The dev report (`DevScreenshots.report`) and the overlay's full report (F9 twice, only while the setting is on) have
  one line, e.g. "Frame generation: on; 90 frames a second drawn, 180 shown, 90 of them generated (generated frames are
  being shown); generation 1.400 ms GPU; real frames held back 6.20 ms after they are handed over (CPU, the delay it adds
  before presenting)", or why it is not in effect. The presenting line (`VulkanPresenting.describe`) also gives the rates
  and how many frames were generated from and how many only copied.
- **The delay added.** What can be known without Reflex markers is the CPU time from a real frame's hand-over to its
  present, averaged: about the generation time plus half a frame. The presentation engine's own time to the screen comes
  on top, and was there without frame generation too. No end-to-end latency figure is given.

### 6. Reflex: found out, not built

- **The SDK** has nothing of Reflex: no header, library or document (`include/` searched). NVIDIA's Reflex SDK
  (`NvLowLatencyVk`) is not on this machine and is not part of the DLSS SDK.
- **The driver** offers `VK_NV_low_latency2` v3 on the RTX 5090 (listed outside the game on 2026-11-30, beside
  `VK_NV_low_latency` v2, `VK_KHR_present_id`, `VK_KHR_present_wait`, `VK_EXT_present_timing`, `VK_NV_present_metering`).
- **The binding**: LWJGL 3.3.3 (the game's) has no `VK_NV_low_latency2` (only `NVLowLatency`, the old extension's
  structure-type constant for the Reflex SDK's interop); the pinned Khronos headers (1.3.236) have neither extension.
- **What it would take**: headers new enough to declare `VK_NV_low_latency2`, pinned like the others, and functions for
  it in the native bridge; `VK_NV_low_latency2` and `VK_KHR_present_id` on the shared device; the swapchain made with
  `VkSwapchainLatencyCreateInfoNV` and every present carrying a present id; a timeline semaphore; `vkSetLatencySleepModeNV`
  when it is switched on; `vkLatencySleepNV` at the start of each of the game's frames, before input is read (a new hook
  into `Minecraft.runTick`); latency markers (simulation, render submission, present, input) every frame, tied to present
  ids, for the real and the generated frames.
- **Why it is not sound here**: the game draws with OpenGL; the Vulkan queue Reflex would watch carries only the
  hand-over, frame generation and the blits, after all of OpenGL's work. Reflex's sleep is tuned to the GPU work it sees
  on the swapchain's device, which is not the work that queues up, and how markers are to be set for frames presented
  by the application's own pacer is said nowhere in the guide. It is a sizeable change with no way to know, without
  running it, whether it lowers the delay at all. Stopped here.

## Seen outside the game (RTX 5090, driver 621.40)

With the built classes on a plain classpath, a scratch game folder holding the SDK's release `nvngx_dlssg.dll`, and a
probe program that was not committed:

- the bridge unpacked and loaded, ABI 2; `nvngx_dlssg.dll` checked, file version 310.9.16.0;
- NGX asked for frame generation: instance `[VK_KHR_get_physical_device_properties2]`, device `[VK_NVX_binary_import,
  VK_NVX_image_view_handle, VK_KHR_buffer_device_address, VK_KHR_push_descriptor]`, the same lists as DLSS's; feature
  requirements: supported;
- a device made with those and the presenting extensions together (ray tracing on), NGX started on it in 1.7 s;
- `FrameGeneration.on`: available; `MultiFrameCountMax` 5;
- a feature made for 1280x720 with depth and motion 640x360 (RGBA8);
- three evaluations recorded and run on blank images: all accepted; 1.34, 1.52 and 2.01 ms of GPU time; the left-out
  byte 1 on the reset evaluation and 0 on the two after;
- everything released, NGX shut down and the device closed with nothing reported left open.

## Design decisions

- **NGX directly, not Streamline**, as settled in the plan; the guide allows it (above).
- **Single-frame generation (2x)** although the card reports up to 5 between two: the pacing, the latency and the
  smoothness of 2x are to be judged first; multi-frame generation is debt.
- **OutputReal kept, not the backbuffer**: the guide's recommended way, and it frees the shared frame for OpenGL's next
  copy the moment generation is done, so OpenGL never waits on the pacing.
- **A thread for presenting, two sets of outputs.** The render thread never waits on the pacing; it is held back only
  when presenting itself falls behind. One more set would let presenting fall two frames behind before the render
  thread waits, at more delay; two was taken.
- **The pacing interval is the smoothed time between frames handed over** (about the last 20, pauses over 250 ms left
  out), and the real frame is never held more than 50 ms after the generated one.
- **Frames with a screen open are not evaluated**, rather than evaluated with `notRenderingGameFrames`.
- **The two diagnostic switches** (`aetheris.fgClipY`, `aetheris.fgMotionScale`) are for the two conventions the
  documents disagree on or leave unsaid; both are named in the start-up line ("conventions: clip y up, motion in
  pixels").

## Tests

480 pass, 2 skipped (449 and 2 on `main`).

- `DeviceShareTest`: one user and the last to go closing the device; a second user that is covered sharing it with
  nobody letting go; asking for more making it again, the others letting go first, in that order, and finding the new
  one; the same user asking again; a device that cannot be made dropping the asking user and the others getting one
  without its extensions; shared objects made once per device and closed before it; a user taking the device from inside
  its letting go refused without stopping the making; extensions joined and covered.
- `FrameGenerationTest`: the capability reasons in a player's words; the requirement reasons naming frame generation and
  the RTX 40-series, DLSS's words unchanged; each feature needing only its own file, and a wrong `nvngx_dlssg.dll` refused.
- `DlssDownloadsTest`: two files in turn with the bar over both; the first failure stopping the rest; a first file kept
  when the second fails; a cancel leaving nothing and the second never begun; `nvngx_dlssg.dll` pinned to NVIDIA's tag,
  its development build not taken by default.
- `GenerationCameraTest`: clip to previous clip and back; NGX's depth equal to the depth buffer's, 0 near and 1 far;
  view to clip and back; the order in memory; motion in render pixels downwards agreeing with the matrices on a picture
  the right way up; near, far, field of view and aspect found again, and no change standing still; the two diagnostic
  conventions; the packing the bridge reads.
- `FramePacingTest`: the real frame half the interval after the generated one, at once while the pace is unknown; a
  pause not taken as the pace, and slow frames held back no more than the limit; the rates over whole seconds; the pacer
  showing generated then real about half a frame apart; a frame not generated from or left out by NGX shown alone; a set
  held until its real frame is shown, the render thread waiting only for that; a failure on the thread told to the render
  thread, which then no longer waits.
- The native library builds with `/W4 /WX`, no warning; the Java build still works with no SDK (the bridge is skipped as
  before; nothing new depends on it at build time).

## Risks

- **The y convention and the motion scale** rest on reading (above), not on a frame seen. Wrong y shows as generated
  frames that go wrong when the camera tilts or moves up and down, but are right when it only turns; a wrong scale shows
  as generated frames that smear or tear whenever anything moves. Each has its switch.
- **The hand with Veil**: Veil draws the hand into its own first-person framebuffer with a depth of its own, so the kept
  depth has no hand and the hand's pixels carry the world's motion: frame generation may smear the hand while turning.
  Without Veil the hand is found (nearer than the world) and given no motion.
- **Other mods' and the game's moving things** carry the camera's motion only (as for every temporal upscaler here):
  creatures, Create's parts and Sable's ships may smear in generated frames.
- **The HUD-less copy is taken at `worldFinished`**: anything drawn after it that is not interface (none found in the
  game's `GameRenderer.render` after that point: the outline chain and the game's and Veil's post-processing come
  before it) would be taken for interface.
- **Pacing on a child window** composed by the desktop compositor (F0's risk) may not keep the spacing; and
  `vkQueuePresentKHR` timing under the compositor is not known.
- **NVIDIA may deny frame generation** to an application without an application id (the capability's initialisation
  result is read for it, and said).
- **The queue lock held across a blocking present** (vertical sync on) can hold the render thread up to a refresh.
- **Only one card and driver.**

## Debt

- Multi-frame generation (3x and up; the card offers up to 5 between two) is not built.
- No `pUI` (the interface alone, with alpha): the game has no separate interface target; the HUD-less copy is the guide's
  other recommended input and is given.
- `DlssUpscaling` gives DLSS the depth at `worldFinished`, which without Veil holds only the hand (found while doing step
  3; not changed here, the brief being to change upscaling only as step 3 needs). DLSS would want the kept world depth too.
- NGX stays started on the shared device while presenting holds it, after DLSS and frame generation are both switched
  off, until presenting stops.
- The frame limiter limits frames drawn; a limit on frames shown is not offered.
- Reflex: written down above, not built.
- The pacer drops a job handed over and not yet taken when frame generation stops (one frame not shown).

## Not verified, plainly

Nothing of this has run in the game. Not seen: the shared device made and made again with both users letting go and
taking it up again (DLSS restarting NGX on the new device); a generated frame on a screen; the pacer's spacing; vertical
sync on and off with frame generation; the frame limiter with it; resize, minimise and fullscreen with it on; the
download box with two files; the HUD-less copy, the depth kept before the hand and `fg_pack.frag` running
(`fg_pack.frag`, and `util/copy.frag` which keeps the depth, were compiled outside the game for OpenGL 4.5 with the
shaderc the mod ships, by a throwaway program: both compile with no warning; compiling is not running); the y
convention, the motion scale and the matrices against a real frame; NGX's handling of a backbuffer and outputs in RGBA8 on images shared with OpenGL; the
left-out byte with real frames; `stopGeneration` and the device closing with nothing reported left open; frame
generation's failure falling back; the GPU time at 4K; the delay felt; Smooth Motion beside it (not to be used together).

## To verify on the card

1. **Files**: copy `E:/SDKs/NVIDIA-DLSS/lib/Windows_x86_64/rel/nvngx_dlssg.dll` to `run/aetheris/nvidia/` (or let the
   video screen's switch download it). Optionally also enable NVIDIA's on-screen indicator for release builds:
   `HKEY_LOCAL_MACHINE\SOFTWARE\NVIDIA Corporation\Global\NGXCore\ShowDlssIndicator` (DWORD) = 1024 (the guide,
   "Debugging Tools and Hotkeys"); with `OutputReal` given, NGX draws it on both kinds of frame.
2. **Switch on**: video settings, "Frame Generation" (beside "NVIDIA DLSS"). It switches Present through Vulkan on.
   Start with DLSS off, Render Scale Native, vertical sync off, frame limit Unlimited, in a world.
3. **The log**, in order: "Made the Vulkan device for presenting, on NVIDIA GeForce RTX 5090, with the instance
   extensions [...] and the device extensions [...]" (with NGX's extensions in the lists), "Presenting through Vulkan, on a
   window over the game's ...", then "DLSS Frame Generation 310.9.16.0 on NVIDIA GeForce RTX 5090 is in use, started in N
   ms; one frame made between each two drawn (the card could make up to 5); conventions: clip y up, motion in pixels". A
   refusal reads "Frame generation is not in effect: ...; The real frames are presented alone". With DLSS switched on
   before or after, there must be no "Made again the Vulkan device" line (both ask the same extensions); if there is one,
   "DLSS has let go of the Vulkan device ..." and "Presenting through Vulkan again ..." follow.
4. **The overlay** (F9 twice): "Frame generation: on; X frames a second drawn, about 2X shown, X of them generated
   (generated frames are being shown); generation G ms GPU; real frames held back H ms ...". Expected: shown ≈ 2 ×
   drawn; G about 1.5 ms at 1080p, under 2 ms at 4K (NVIDIA's table: 1.72 ms on a 5090 at 4K); H about G plus half a
   frame. The game's own count (F3) is frames drawn; NVIDIA's overlay (Alt+R) counts frames presented on the Vulkan
   swapchain and should read about twice F3.
5. **Telling a generated frame from a real one**: by count, as above; by eye, record the window with a capture program at
   the screen's rate (window capture, not game capture: F0) and step through it frame by frame while turning the camera
   fast: every other frame is generated, and generated frames are where artefacts (smearing at the edges of the screen,
   round the hand, at thin things against the sky) can show. With the development build (`-Daetheris.ngxDevelopmentLibraries=true`
   and the SDK's `lib/Windows_x86_64/dev/nvngx_dlssg.dll` in `run/aetheris/nvidia/` in place of the release one) NVIDIA's
   watermark shows, ctrl+shift+v turns NVIDIA's visualisation on, and its "Clip to Previous Clip Matrix Test Mode" (walls
   and ground must not be highlighted while the camera moves), "Depth and Motion Vector Alignment Test Mode" (yellow and
   blue edges on the scene's edges) and "Visualize Application Inputs Mode" (depth, motion, HUD-less the right way up)
   check the conventions directly.
6. **Look**: standing still (nothing wrong anywhere); turning on the spot (no tearing or doubled edges); looking up and
   down, and jumping (if only these go wrong, start with `-Daetheris.fgClipY=flipped`); walking (if everything that moves
   smears, try `-Daetheris.fgMotionScale=normalized`); the hotbar, crosshair and chat steady (the HUD-less copy at work);
   opening the inventory and the pause menu (real frames alone: shown ≈ drawn in the overlay while open).
7. **Vertical sync on**: drawn settles at half the refresh, shown at the refresh. **Frame limit 60**: drawn 60, shown
   about 120.
8. **Switch off** in the video settings: "Frame generation has stopped; the real frames are presented alone", shown ≈
   drawn, nothing else changes. On again: it starts again. F10 off and on, resizing, minimising and F11 with it on: no
   failure line, and at close no "Vulkan device ... closed with things wrong".
9. **The delay**: compare how the mouse feels with it on and off at the same drawn rate; the overlay's "held back" figure
   is what it adds before presenting.

## Fault found in the owner's game: a library downloaded after NGX started

Seen on 2026-11-30, the first time frame generation was switched on in a game where DLSS was already running: the
overlay said "DLSS Frame Generation refused the evaluation (NVSDK_NGX_Result_FAIL_InvalidParameter, 0xBAD00005)", and
the log line before it said the card "could make up to 1" frame where it makes 5.

NGX looks for the libraries of its features once, as it starts. It had been started for DLSS before `nvngx_dlssg.dll`
was downloaded, and frame generation joined that same instance (there is one for each device). NGX made the feature
without complaint, reported less than the card can do, and refused the first evaluation. Starting the game again hid
the fault, which is why every earlier test passed: the file was already there.

The fix: `Ngx` remembers which of NVIDIA's files were in the folder when it started (`Ngx.knows`). A feature whose file
came later has the shared device made anew (`DeviceShare.makeAnew`, `VulkanDevices.startNgxAgainFor`): every user lets
go and keeps its place, NGX is shut down with the device, and all of it starts again within a frame or two. Both ways
round are covered (DLSS's file arriving while frame generation runs too). `DeviceShareTest` covers the share; the
sequence was run on the card: DLSS on, file copied in while running, frame generation switched on, 140 frames a second
drawn and 280 shown at 3840x2160.

Cost: one hitch of about two seconds (DLSS's model loads again), once, straight after the download.
