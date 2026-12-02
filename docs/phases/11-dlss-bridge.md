# The bridge to NVIDIA's NGX (DLSS Super Resolution)

Date: 2026-11-30. Stage N1 of `docs/architecture/13-upscaling-and-frame-generation.md`. Built and unit-tested; the native
library was built, loaded and asked what it could be asked **outside the game**, but **nothing here has run in the
game**, and DLSS has not evaluated a single frame: see "Not verified, plainly" at the end. Wiring DLSS into the frame is
N2's, and nothing in the frame calls any of this yet.

NVIDIA's DLSS SDK 310.9.16 (`E:/SDKs/NVIDIA-DLSS` on this machine, tag `v310.9.16`, commit 9981c63) was read, not copied:
no header, library, DLL or document text of NVIDIA's is in the repository. "The guide" below is
`doc/DLSS_Programming_Guide_Release.pdf` in that SDK (dated 31 March 2026); its section numbers are given beside each
decision. Where the guide and the headers differed in detail (the guide shows older signatures in places, such as
`NVSDK_NGX_VULKAN_Init` without the proc-address arguments), the headers were followed for signatures and the guide for
meaning.

## What was built

1. **The native library** (`native/aetheris_dlss.cpp`, about 350 lines): C++ with JNI, one thin function per NGX call,
   nothing kept between calls but NGX's own parameter maps (in a small context the Java side owns) and feature handles.
   Every function says which section of the guide it follows. It is built by the Gradle task `buildDlssBridge`
   (below) into `aetheris_dlss.dll` and packed into the client's jar at `aetheris-native/aetheris_dlss.dll`.
2. **Packed in the jar, unpacked to the game folder** (`gfx/vk/DlssFiles.java`): when DLSS is asked for, the bridge is
   read from the jar and written to `<game>/aetheris/native/` unless the file there has the same bytes (compared by
   SHA-256); it is written under another name and moved into place, and loaded with `System.load` from there only.
   Any other bytes in its place (an older version of the mod's bridge, or anything else) are replaced before loading.
3. **NVIDIA's DLL, fetched with consent** (`gfx/vk/DlssDownload.java`, `integration/DlssDownloadScreen.java`): see
   "The download box" below.
4. **The Java face** (`gfx/vk/Dlss.java`, with `NgxBridge`, `DlssQuality`, `DlssJitter`):
   - `Dlss.Libraries.load(gameDirectory, modVersion)`: checks NVIDIA's file (pinned SHA-256), unpacks and loads the
     bridge, checks the bridge's ABI number, or throws `Dlss.Unavailable` whose message says why in a player's words.
     Downloads nothing.
   - `Libraries.extensions()`: the instance extensions from NGX before any instance exists; then a throw-away Vulkan
     instance on the card `VulkanDevice.create` will choose, to ask NGX the feature requirements (guide 2.3: card,
     driver, Windows) and the device extensions (2.3.1); the instance is destroyed again.
   - `VulkanDevice.create(cacheFile, instanceExtensions, deviceExtensions)` (new overload; `create(cacheFile)` is it
     with two empty lists and does exactly what it did).
   - `Dlss.open(device, libraries)`: starts NGX on that device and reads the capability parameters (5.2.6): available,
     needs a newer driver (with its version), and the feature-initialisation result (denied for this application).
   - `optimalSettings(outW, outH, quality)` (5.2.8), `createFeature(label, renderW, renderH, outW, outH, quality, flags)`
     (5.3), `Feature.evaluate(colour, depth, motion, output, exposure, jitterX, jitterY, mvScaleX, mvScaleY, reset)`
     (5.4, 5.4.1), `Feature.lastGpuMillis()`, `memoryBytes()` (3.14), `version()`, `close()`.
   - The NGX instance and each feature are taken into the device's account (`VulkanDevice.track`) with a kind and a
     label, so the device's leak report names one left open, and closing the device lets them go first (newest
     first: features, then NGX's shutdown, then the device).
5. **The start-up check** (`integration/DlssCheck.java`), beside the cross-API checks in `McHost.describeTracingDevice`:
   see "The check" below.
6. **An engine format for motion vectors**, `TextureFormat.RG16F` (`GL_RG16F` / `VK_FORMAT_R16G16_SFLOAT`), since DLSS
   takes motion vectors as two 16- or 32-bit floats (3.3, 3.6.1) and the check makes them through the device link.
   *(The motion-vector work, U2, may add the same constant: the merge is one line in three files.)*

## How the mod identifies itself to NGX (the application-id question)

NGX can be started two ways (guide 5.2, 5.2.1; header `nvsdk_ngx_vk.h`):

- `NVSDK_NGX_VULKAN_Init` with an **application id issued by NVIDIA**. The guide's deployment checklist (2.5) asks for a
  "game specific Application ID" before release. The mod has none.
- `NVSDK_NGX_VULKAN_Init_with_ProjectID` with a **project id, an engine type and an engine version**. The guide: "If
  your NVIDIA contact did not provide you an ID for this purpose, use ProjectDesc with NVSDK_NGX_ENGINE_TYPE_CUSTOM as the
  engine type" (2.3, 2.4), and for the custom type "the driver validates that the Project ID is GUID-like" (5.2.1).

**Chosen: the project id.** `Dlss.PROJECT_ID = "70f50dc5-8193-44b3-a404-5c3c766a01fe"`, a GUID made once for Aetheris,
engine type `NVSDK_NGX_ENGINE_TYPE_CUSTOM`, engine version the mod's version from its metadata. The same identifier is
put in the discovery queries' `NVSDK_NGX_FeatureDiscoveryInfo`. If NVIDIA ever issues an application id, `init` in the
bridge switches to `NVSDK_NGX_VULKAN_Init` (5.2.1 says so). The plan's risk stands: NVIDIA may deny an application
without its id (the capability `FeatureInitResult` is read for exactly that, and the check reports it).

## The extensions NGX asked for (seen outside the game on the RTX 5090, driver 621.40)

- Instance: `VK_KHR_get_physical_device_properties2`.
- Device: `VK_NVX_binary_import`, `VK_NVX_image_view_handle`, `VK_KHR_buffer_device_address`, `VK_KHR_push_descriptor`.
- Feature requirements: supported (no reason bits), oldest architecture 0x160.

A Vulkan device was then made with them through `VulkanDevice.create(null, instance, device)` and closed again (NGX not
started), with ray tracing on: the driver took `VK_KHR_buffer_device_address` beside the Vulkan 1.2
`bufferDeviceAddress` feature the ray-tracing path already enables. (`VK_EXT_buffer_device_address` would have been
invalid there.) On a card without ray tracing, `VulkanDevice` switches the `bufferDeviceAddress` feature on itself when
that extension is asked for, since the extension is there for the feature; that path was not run.

## Where the two libraries come from, and what is pinned

- **NVIDIA's `nvngx_dlss.dll`**, version 310.9.16, 58,956,912 bytes:
  - URL: `https://raw.githubusercontent.com/NVIDIA/DLSS/v310.9.16/lib/Windows_x86_64/rel/nvngx_dlss.dll` (the release
    library, guide 4.2; the repository's tag, which names commit 9981c6350dc58c0ce21f024fd65e31e851c31689, not a branch.
    A HEAD request answered 200 with that length on 2026-11-30).
  - SHA-256: `d00b5b0ab29c3ca101b70c3a5ecb3a01b7ef33766a3383a28a18623083e6123e`, computed from the file in the SDK on
    this machine. Its Authenticode signature there is valid, signed "NVIDIA Corporation"; its file version is
    310.9.16.0.
  - Licence link: `https://github.com/NVIDIA/DLSS/blob/v310.9.16/LICENSE.txt`.
  - Kept in `<game>/aetheris/nvidia/`, the one folder NGX is told to look in (`PathListInfo`, guide 4.2, 5.1).
- **The mod's `aetheris_dlss.dll`**: in the jar, unpacked to `<game>/aetheris/native/`.
- NGX's own folder (logs, guide 3.19; it must be writable or NGX may fail silently): `<game>/aetheris/ngx/`.
  `-Daetheris.ngxLog=on` (or `verbose`) raises NGX's logging level so it writes its log files there.

### A file put in the folder by hand

It is used if its SHA-256 is the pinned one, exactly as a downloaded one. **Any other file is refused**, with the reason
("not version 310.9.16, the one Aetheris is made for ... delete it and let Aetheris fetch the right one"), even when it
carries a valid NVIDIA signature. Why not accept NVIDIA-signed files of other versions:

- It would add no security. The mod never loads `nvngx_dlss.dll` itself: NVIDIA's driver (NGX Core) does, and the guide
  says the driver checks NVIDIA's signature on it and will not load it without (4.2.2). A signature check in the mod
  would repeat the driver's, weaker (it would need Windows trust code of the mod's own in the bridge).
- It would let in versions nobody has tried with this bridge: presets and defaults change between DLSS versions (3.12),
  and NVIDIA's development build (`lib/.../dev`, signed too) draws a watermark and must not be shipped (4.2). One pinned
  file is what the plan asks for, and the hash is the only identity the mod can check without platform trust code.
- The player loses nothing: the pinned file is public at a stable URL, so an offline machine can be given it by hand.

The download box offers to replace a wrong file, and does so only with a download that passed its check.

## The download box (`integration/DlssDownloadScreen.java`)

`DlssDownloadScreen.open(parentScreen, gameDirectory, whenDone)` is what N2's DLSS switch calls (it is not wired to the
settings screen here). If the right file is there already it calls `whenDone.accept(true)` and shows nothing. Otherwise
it shows one plain box in the middle of the screen; `whenDone` is told `true` once the file is in place and checked,
`false` on cancel, close or failure. What the box says, word for word (from `en_us.json`; `%s` filled as shown):

Before:

> **Download NVIDIA DLSS?**
>
> DLSS needs a file that NVIDIA makes. It does not come with Aetheris, so Aetheris is about to download it for you. This
> happens once.
>
> What: NVIDIA's DLSS library, nvngx_dlss.dll (56.2 MB, version 310.9.16).
>
> From: NVIDIA's own repository on GitHub (github.com/NVIDIA/DLSS). Nothing comes from Aetheris's own servers.
>
> It is saved in the aetheris/nvidia folder in your game folder, and checked before it is used.
>
> *(only when a wrong file is there)* There is already a nvngx_dlss.dll in that folder, but it is not the version
> Aetheris needs, so it is not used. Downloading replaces it.
>
> The file is NVIDIA's and comes under NVIDIA's licence. By downloading it you agree to that licence.
>
> [Read NVIDIA's licence] (opens the game's link confirmation, then the licence at the tag)
> [Download] [Cancel]

While downloading: "Downloading NVIDIA's DLSS library...", a bar, and under it "28.1 MB of 56.2 MB (50%)"; [Cancel].
Then "Checking the file..." with the bar full; [Cancel]. Then one of:

- "Done. DLSS is ready." [Close]
- "Cancelled. Nothing was kept, and DLSS stays off." [Try again] [Close]
- "The download did not work: Aetheris could not reach NVIDIA's repository, or the connection was lost. Check your
  internet connection and try again. DLSS stays off." [Try again] [Close]
- "The download did not work: NVIDIA's repository did not send the file. Try again later. DLSS stays off."
- "The file that came was not the one Aetheris expected, so it was thrown away and not used. DLSS stays off."
- "The file could not be saved in your game folder. Check that there is free space and that the folder can be written
  to. DLSS stays off."

The download runs on its own daemon thread ("Aetheris DLSS download") with Java's HTTP client (redirects followed,
20 s to connect, 30 s for the answer, user agent "Aetheris" and nothing else about the player). The box reads its
progress every frame, so the bar moves while it runs. Bytes go to `nvngx_dlss.dll.part`; a server offering another
length, more bytes than expected, fewer, a lost connection, a disk error or a cancel deletes the part file (after closing
it: Windows will not delete an open file). Once all bytes are there the file is hashed from disk ("Checking"), and only a
match is moved to `nvngx_dlss.dll`. Cancel closes the stream, which breaks off a read that has stalled. Closing the box,
pressing Escape, or another screen replacing it cancels a running download.

## How the native library is built

`./gradlew buildDlssBridge` (and every build that packs resources):

- **Compiler**: Visual Studio Build Tools 2026 (18.9, MSVC 14.51), found with `vswhere.exe`; the task writes a small
  `.cmd` that runs `vcvars64.bat` and then `cl`. No CMake (the Build Tools have one, but one source file does not need
  it). `/LD /MT /O2 /EHsc /W4 /WX /std:c++17`; it builds without a warning.
- **Links**: `lib/Windows_x86_64/x64/nvsdk_ngx_s.lib`, the static-runtime NGX library (guide 5.1.1: `_s` for `/MT`,
  `_d` for `/MD`; the `x64` folder is the one for Visual Studio 2015 and later, the `vs2010`/`vs2012`/`vs2013` folders are
  for older compilers, `_dbg` and `_iterator` are debug variants), plus Windows's `version.lib`, `advapi32.lib`,
  `user32.lib` (NGX's library reads the registry and needs a window function). The static C runtime was chosen so that
  the bridge needs no Visual C++ runtime on the player's machine: the built DLL depends on `KERNEL32`, `ADVAPI32`,
  `USER32` and `VERSION` only, and not on `vulkan-1.dll` (NGX is handed `vkGetInstanceProcAddr`).
  The undocumented `lib/Windows_x86_64/khr/x64/nvsdk_ngx_khr_s.lib` differs in naming `VK_KHR_buffer_device_address`
  where the other names `VK_EXT_...` internally; built against both, the bridge received the same extension list from
  the driver, so the documented library was kept.
- **JNI headers**: the toolchain's JDK 21 (`include`, `include/win32`).
- **Vulkan headers**: the NGX headers need Vulkan's types and include none. The SDK has no Vulkan headers (its `khr`
  folder holds the library above; the `NVIDIAImageScaling` submodule is empty), and the Vulkan SDK is not installed. The
  task fetches `vulkan_core.h` and `vk_platform.h` of Khronos's Vulkan-Headers at tag `v1.3.236` (Apache-2.0) into
  `build/vulkan-headers/` and checks each against a SHA-256 in `build.gradle`; that tag's `vulkan_core.h` is the last that
  includes nothing beyond `vk_platform.h`, and only core types are used. `-PvulkanHeaders=folder`, or `VULKAN_SDK`, are
  used instead when given. Nothing of Khronos's is committed.
- **The SDK's location**: the environment variable `DLSS_SDK`, else the property `dlssSdk` (`-PdlssSdk=folder`, or
  `dlssSdk=folder` in the Gradle home's `~/.gradle/gradle.properties`, where a machine's own paths go: since batch 7,
  review TD8, it is no longer in the project's `gradle.properties`). Without the SDK (or the Build Tools, or Windows) the
  task is skipped and the build says "Aetheris: the DLSS bridge is not built, so this build has no DLSS, because ...",
  nothing is packed (a bridge left in `build/` by an earlier build is not packed either), the client jar's manifest says
  `Aetheris-DLSS-Bridge: absent, because ...`, and the Java build and tests run as before (tried with
  `DLSS_SDK=E:/NoSuchSdk`: all tests pass, the jar has no `aetheris-native/`). A release build, `-Prelease`, stops
  with that reason instead of building a jar without DLSS.
- **The jar**: `aetheris-native/aetheris_dlss.dll` (260,608 bytes) in the client's jar; nothing in the server's.

## The check (`integration/DlssCheck.java`)

Run with the cross-API checks when the engine switches on. With no `nvngx_dlss.dll` in `<game>/aetheris/nvidia/` it adds
one line, "DLSS: not available (NVIDIA's DLSS library (nvngx_dlss.dll) is not in ... yet)", and does nothing else:
nothing is unpacked or downloaded. A wrong file gives the refusal's reason instead. With the right file there (put there
by the download box, or by hand) DLSS has been asked for, and the check:

1. loads both libraries (unpacking the bridge), asks NGX for its extensions, makes a Vulkan device with them, starts
   NGX, logs DLSS's version (the file version of the DLL that was checked and handed to NGX), the extensions, whether it
   is a development build, and the render size of every quality mode for 3840x2160;
2. makes, through the device link (`SharedDevices`), a colour texture (RGBA8) and a depth texture (DEPTH32F) and a
   motion-vector texture (RG16F) at the render size DLSS gives for 512x288 in performance mode, and an output (RGBA8) at
   512x288; OpenGL writes zero motion and clears the depth to 0.5 once, and fills the output with magenta;
3. for one full jitter cycle (`DlssJitter.phaseCount`: 32 frames for 2x), OpenGL writes the pattern (flat-coloured blocks
   16 render pixels across, each render pixel taking the block its jittered centre falls in), the link hands the textures
   to Vulkan, `Feature.evaluate` records DLSS into the device's batch (reset on the first frame), and the link hands them
   back;
4. OpenGL reads the output back, and every output pixel at least 3 output pixels inside its block must be the block's
   colour within 16 of 255 in each channel. Edge pixels are not judged: that is where the jitter and the reconstruction
   show, and where the jitter's sign (below) would show if it were wrong. The tolerance allows for DLSS's 8-bit working
   precision on colour that is not HDR (guide 3.1.2) and some ringing reaching inward; the faults the check exists for
   (a wrong image layout or format, blocks shuffled as the earlier sharing fault shuffled them, a black, untouched or
   unscaled output) are off by a hundred or more. Neighbouring blocks differ by more than twice the tolerance (tested).
5. logs the GPU time of the last evaluation (Vulkan timestamps around the NGX call), the CPU time to record one, the
   time of a whole frame of the check, and DLSS's video memory.

Input images are moved from the general layout to `SHADER_READ_ONLY_OPTIMAL` for the evaluation and back after; the
output stays in the general layout, which a storage image needs (guide 3.4: inputs in a read state, the output in a
storage state, and DLSS returns them to those states). The barriers cover all stages and all memory access, because what
NGX records is its own.

## Design decisions

- **NGX directly, not Streamline** (the plan's choice): fewer parts, no swapchain involved.
- **One thin native function per NGX call.** The Java side owns the order of things and the words for the player. The
  helpers NVIDIA ships as inline functions (`NGX_VULKAN_CREATE_DLSS_EXT1`, `NGX_VULKAN_EVALUATE_DLSS_EXT`,
  `NGX_DLSS_GET_OPTIMAL_SETTINGS`, `NGX_DLSS_GET_STATS_2`, `NVSDK_NGX_Create_ImageView_Resource_VK`) are called, not
  rewritten.
- **Capability parameters kept for the NGX instance's life** (for the optimal-settings and statistics callbacks, 5.2.6,
  5.2.8), and a separate allocated map for creation and evaluation (5.3). The deprecated `GetParameters` fallback for
  drivers older than 445 is not built (it needs `NGX_ENABLE_DEPRECATED_GET_PARAMETERS`); such a driver is reported as
  too old.
- **A feature is released only after the device is idle** (5.5), and NGX is shut down per device with `Shutdown1` (5.6,
  5.7), always after its features, which the device's newest-first release order guarantees even for forgotten ones.
- **The render area passed to DLSS is the feature's render size**, from the top-left of each input (3.2.2). Dynamic
  resolution would add a parameter; nothing needs it yet.
- **Exposure**: `evaluate` takes an optional 1x1 exposure image (3.9). With the `HDR` flag and neither an exposure image
  nor `AUTO_EXPOSURE` it refuses, rather than let DLSS run on a missing value. Pre-exposure and exposure scale are left
  at 1 by NVIDIA's helper.
- **Jitter convention**: offsets in render pixels, -0.5 to 0.5, x right and y down (3.7.3), from a Halton (2, 3)
  sequence starting at index 1, with 8 x (output/render area) phases (3.7.1.1). The check moves its picture by +offset
  and tells DLSS +offset; whether that is DLSS's sign was not established (the guide's debug configurations, 3.18.1.1,
  exist because engines get it wrong). The check is built so that it passes either way, so it does not prove the sign;
  N2 must, with the DLSS debug overlay (8.2, 8.4).
- **`VulkanDevice` changes are small**: the `create` overload with two lists, the instance and device made with them,
  the buffer-address feature switched on for `VK_KHR_buffer_device_address` without ray tracing, and four package-level
  helpers (`instance()`, `record(...)` into the current batch, `track(...)` for objects made through a library, and
  `waitIdleUnlessClosing` and `discreteDevice` no longer private). Nothing changes for a caller that passes no
  extensions.
- **`LargeStackThread` fix**: it now uses `MemoryStack` once before reaching into its static field. Outside the game
  (where nothing had used `MemoryStack` before) the field read null, the enlargement silently failed and LWJGL ran out of
  scratch stack listing the card's extensions. In the game `MemoryStack` is always in use already, so this changes
  nothing there; it is what made the outside-the-game run work.

## Licence matters for the owner (not decided here)

- **The bridge contains NVIDIA object code.** `nvsdk_ngx_s.lib` is linked statically into `aetheris_dlss.dll`, which is
  in the mod's jar, and there is no other way to call NGX for Vulkan (the SDK's header-only loader covers CUDA only). So
  the plan's acceptance line "the jar contains nothing of NVIDIA's" holds for NVIDIA's files (no DLL, header or library
  of NVIDIA's is in the jar as a file), but not for NVIDIA's code inside the mod's own library. The licence allows the SDK
  to be distributed "as incorporated in object code format into a software application" (section 1(c)) with terms at
  least as protective as NVIDIA's (2(c)), and forbids using it in any way that puts it under an open-source licence,
  naming "redistributable at no charge" (4(e)). The mod is MIT-licensed (`gradle.properties`). Before a public release
  the owner should decide how the bridge is licensed apart from the mod's MIT code (or whether to ship it at all).
- The guide asks that the DLSS DLL's third-party notices (its section 9.5) appear in the product's public documentation
  (4.2.3), and the plan's notes on NVIDIA's marks and CurseForge's rules on run-time downloads still apply.
- Downloading NVIDIA's file from NVIDIA's repository on the player's own say-so is not distribution by the mod; whether
  the box's wording on accepting NVIDIA's licence is what NVIDIA would want is for the owner to judge.

## Tests (no graphics card, no NVIDIA file)

402 pass, 2 skipped (370 before).

- `gfx/vk/DlssDownloadTest`: progress arithmetic (share, whole percentage that reaches 100 only at the end, megabytes as
  shown, unknown and overshooting sizes); the right file kept under its name and nothing else; right size and wrong
  contents refused and deleted; too many bytes refused without reading to the end; a server offering the wrong length
  refused before writing; a short download is a lost connection; no connection and a refusing server told apart; cancel
  part way leaves nothing; cancel while a read is stalled breaks it off and leaves nothing; a wrong file already there is
  kept by a failed download and replaced by a good one; the pinned URL is NVIDIA's tag.
- `gfx/vk/DlssFilesTest`: folders; missing file and its reason; a hand-placed wrong file refused with the reason; a
  folder in the file's place is not the file; SHA-256 against the published value for "abc"; the bridge unpacked,
  left alone when the same, replaced when different or tampered with, nothing half-written left; looking makes no
  folder.
- `gfx/vk/DlssTest`: without NVIDIA's file DLSS is unavailable and nothing is unpacked; the capability, requirement and
  start reasons in a player's words; flag bits; quality ratios, nominal sizes and NGX values; Halton values; the
  guide's phase counts (8, 18, 32, 72); jitter inside a pixel, distinct through a cycle, centred, repeating.
- `integration/DlssCheckTest`: neighbouring blocks differ by more than twice the tolerance; a perfect upscale passes;
  small differences and anything at edges pass; an untouched, shuffled or unscaled output fails; the pattern moves with
  the jitter.
- `LayeringTest` passes: Vulkan only under `gfx/vk`, OpenGL only under `gfx/gl46`, the game only under `integration`.

## Seen outside the game (this machine, RTX 5090, driver 621.40)

With the built classes and resources on a plain Java classpath and a scratch game folder holding a copy of the SDK's
`nvngx_dlss.dll`: the bridge was read from the resources, unpacked, loaded, its ABI number checked, NVIDIA's file
checked and its version read (310.9.16.0); NGX gave the extensions above and said the system can run DLSS; a Vulkan
device was made with them and closed. With no NVIDIA file: "DLSS is not available: NVIDIA's DLSS library
(nvngx_dlss.dll) is not in ...\aetheris\nvidia yet", and nothing was unpacked. With a random file in its place: the
refusal. NGX was not started, and nothing was asked of it that needs a device.

## Risks

- **Denial without an application id** (the plan's risk): reported by the check as "NVIDIA's driver does not allow
  DLSS for Aetheris". Per the guide's own example, a `FeatureInitResult` NGX does not give counts as a denial too; if a
  driver simply omits it, that rule would refuse wrongly, and is the first thing to look at if the check says so.
- **Image layouts**: `SHADER_READ_ONLY_OPTIMAL` for a sampled depth image is valid Vulkan, but whether NGX expects that or
  `DEPTH_STENCIL_READ_ONLY_OPTIMAL` for depth is not said by the guide or headers.
- **The NGX static library reads the registry and may write logs and a window** (it links `user32`): behaviour inside the
  game's process has not been seen.
- **NGX may load a DLSS other than the one checked**: NVIDIA's app can override the DLSS model or library for an
  application, and the guide describes updates over the air (2.4, which the bridge does not ask for). The version logged
  is the file checked, not necessarily the one running.
- **Time-of-check to time-of-use**: the file is hashed, then NGX loads it by path later. A swap in between is caught by
  NGX Core's own signature check (4.2.2), not by the mod.
- **Other cards and drivers**, as for everything on the Vulkan track.

## Debt

- No settings, no wiring into the frame, no exposure from the engine: N2.
- No dynamic resolution (render subrectangle fixed at the feature's size), no output subrectangles, no presets, no
  Ray Reconstruction.
- `nvidiaState()` hashes the 56 MB file each time it is asked (about a tenth of a second); asked once per check and per
  enable, so not cached.
- The check makes its own Vulkan device beside the cross-API check's, as that one does, rather than reusing one.

## Not verified, plainly

Nothing of this has run inside the game. Not seen: NGX starting on the mod's device (`Init_with_ProjectID`), the
capability answers, the optimal-settings query, feature creation, a single evaluation, the image layouts NGX expects,
the timestamps, NGX's shutdown, the leak report staying quiet, the check passing or its tolerance being right, the
download box on screen (layout, wording at the game's GUI scales, the bar moving, the link confirmation coming back to
the box), a real download from NVIDIA's URL through Java's HTTP client (only a HEAD request with curl), the non-ray-
tracing device path with the buffer-address feature, and the build on any machine but this one.

### To verify on the card

1. Without NVIDIA's DLL: start the dev client with the engine on. The log, after the cross-API check's lines, has
   "DLSS: not available (NVIDIA's DLSS library (nvngx_dlss.dll) is not in <game>\aetheris\nvidia yet)", and
   `<game>/aetheris/native/` does not exist.
2. With it: copy `E:/SDKs/NVIDIA-DLSS/lib/Windows_x86_64/rel/nvngx_dlss.dll` to `<game>/aetheris/nvidia/` (`run/` in dev),
   start again. Expect "DLSS 310.9.16.0 on NVIDIA GeForce RTX 5090, started in ... ms; NGX asked for instance extensions
   [...] and device extensions [...]", the render sizes for 3840x2160, and "upscale of a pattern from OpenGL, through
   the device link: passed, 256x144 to 512x288 over 32 jittered frames, N pixels inside blocks all within 16 of 255
   (worst W, mean M); the last evaluation took X ms on the GPU ...". No "Vulkan device ... closed with things wrong"
   warning. If it fails, the line names the first wrong pixel or NGX's result; `-Daetheris.ngxLog=verbose` writes NGX's
   logs to `<game>/aetheris/ngx/`.
3. With a wrong file (any other file named `nvngx_dlss.dll`): the refusal's reason in the log.

## DLSS in the frame (stage N2, 2026-11-30)

Built on the bridge and on the upscaling groundwork (`11-upscaling.md`), and run on the card.

- `integration/DlssUpscaling` owns a Vulkan device made with NGX's extensions, the link to the engine's OpenGL device,
  four pictures on shared memory (colour, depth and motion at the render size, colour at the window's) and DLSS's
  feature, all made again when a size changes. Each frame: one OpenGL pass writes the three inputs
  (`shaders/upscale/dlss_pack.frag`, by `Upscaler.dlssPack`), the work is handed to Vulkan, DLSS is recorded into the
  device's batch, the work is handed back, and OpenGL copies the output into the window's colour.
- It takes the temporal upscaler's place when the setting `dlss` is on and DLSS can be started; when it cannot, or
  fails while running, the reason is logged once and the engine's own upscaler does the work until the setting is
  switched off and on. The render scale chooses the mode: 100 is DLAA, 67 quality, 58 balanced, 50 performance.
- The depth is given as a plain 32-bit number in a colour picture, not as a depth picture; motion is in pixels of the
  render size; nothing is flipped, since every picture keeps OpenGL's rows and DLSS cannot tell a picture consistently
  upside down from one the right way up. The colour is the frame's after tone mapping, so the feature is made without
  the high-dynamic-range flag.
- The video screen's DLSS switch, switched on without NVIDIA's file in the folder, opens the download box and is on
  only if that ends with the file there.
- The start-up check (`DlssCheck`) starts NGX, which takes seconds, so it now runs only with
  `-Daetheris.devDlssCheck=true`.

Seen on the card (RTX 5090, 1920 by 1080 window, the test world, standing still): DLAA, quality and performance all
give a whole, steady picture with clean edges, distant detail held better than by the engine's own upscaler; DLSS
0.32 to 0.35 ms of GPU time; switching between modes and off again without a fault, and nothing reported left open at
close. The jitter's direction was settled by running with each of the four combinations of signs: as the engine has
it, 0.1% of pixels change between two frames standing still; with any sign turned about, 12 to 26%.

Not seen: 4K; anything moving (entities and other mods' drawing have the camera's motion only, and the hand is drawn
before the upscale with the world's motion); the download box used for real; a second Vulkan device beside the ray
tracer's and the presenter's measured for what three devices cost; DLSS on a card that is not NVIDIA's.
