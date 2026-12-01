# Remediation progress: engineering review of 2026-12-01

Tracks every finding of `docs/reviews/2026-12-01-engineering-review.md` through the phased remediation. Phase 0
(validation) finished on 2026-12-01: the code at `main` (`740b562`) is the code that was audited, apart from the
portal-crossing commit `da4d180`, which no finding depends on; all 582 file and line references in the review resolve.
No finding is already fixed.

"Valid; re-read" means the mechanism was read again in the code during phase 0. "Valid" means the code is unchanged
since the audit and the review read it in the code. "Effect unproven" means the review itself rated it Suspected:
a reproduction is needed before any fix.

| Finding | Category | Phase | Status | Progress | Risk | Difficulty | Verified fixed | Benchmark impact |
|---|---|---|---|---|---|---|---|---|
| VK1 | Correctness | 1 | Fixed | Done | Low | Low | Yes: with DLSS on for four minutes RAM grew 4.4 GB and video memory 1.45 GB before, nothing after | None outside noise (stress -3.3%, spread 3-7%; DLSS soak 219 fps before and after). Five-scene FPS baselines taken before `waitfarsettled` may be slightly low on typical/longdraw; cheap to redo, not re-run here |
| TR1 | Correctness | 1 | Fixed | Done | Low | Low | Yes: stale mesh test | Bench typical/longdraw/stress 500f, flat vs prior runs (TR1 is rare-path correctness) |
| FAR1 | Correctness | 1 | Fixed | Done | Low | Low | Yes: unsolicited/stamp tests in FarClientLinkTest | Network-only: five-scene 500f flat vs b14-after (typical 206 vs 211, longdraw 253 vs 245) |
| INT-2 | Correctness | 1 | Fixed | Done | Low | Medium | Yes: EntityCaptureTest, full suite | Stress 500f +142% avg FPS (14.95→36.35); typical +3%; five-scene flat else vs far1-after |
| SH1 | Correctness | 1 | Fixed | Done | Low | Low-Med | Yes: shader compile + suite | Five-scene 500f flat vs int2-after (typical 205 vs 212, longdraw 249 vs 238) |
| FAR3 | Correctness | unassigned: correctness | Fixed | Done | Low | Medium | Yes: ServerCapturePendingTest | Server-only capture retry; client longdraw/typical 500f flat vs sh1-after |
| FAR2 | Correctness | unassigned: correctness | Fixed | Done | Low | Low | Yes: FarStoreTest | Client longdraw/typical 500f flat vs far3-after (lock is cross-process) |
| VK2 | Correctness | unassigned: correctness | Fixed | Done | Low | Low | Yes: VulkanOpenGlDeviceMatchTest (device, driver, LUID cases); dev game on the RTX 5090 logs the match by device UUID, driver UUID and LUID, cross-API check passed, traced shadows on, DLSS 310.9.16 in use, presenting on, no OpenGL error. Not tried: a two-card or laptop machine (the refusal path was seen in game while the match was broken: tracing, DLSS and presenting each fell back with the named reason) | Start-up only (one property query per device made); no frame cost |
| VK3 | Correctness | unassigned: correctness | Fixed | Done | Low | Low | Yes: run under Khronos's validation layer (SDK 1.4.363, `-PvkValidation`, new `gfx/vk/VulkanValidation`): 38 findings before, none after, layer on all five instances, rays, hand-over check, DLSS and presenting on. Worse than the review said: no device feature was enabled at all (bufferDeviceAddress, accelerationStructure, rayQuery), because LWJGL's struct form of `pNext` prepends and cut each chain off; the same trap dropped the dedicated-allocation struct on exported memory (latent on this card, which asks for none). Also enabled shaderStorageImageExtendedFormats and shaderStorageImageWriteWithoutFormat; a LampKeeping barrier named a transfer access with only the compute stage. Validation runs need a JDK with msvcp140 14.40+: Temurin 21.0.4 crashed inside the layer, so the machine's JDK is now Temurin 21.0.13 (JAVA_HOME and PATH), checked under the layer with no finding. Queue-family transfers to EXTERNAL not added (the layer does not ask; NVIDIA's samples omit them) | None: normal run on 21.0.4 as before (rays on, DLSS 3.1 s start); features change nothing NVIDIA did not already do |
| VK4 | Correctness | unassigned: correctness | Fixed | Done | Low | Low | Partly: the failure paths cannot be provoked on this card; the normal close paths were run in the dev game (DLSS off and on, frame generation on and off, render scale 67 to 50 and back, rays off and on, engine off and on, quit) with no warning, no leak report and no crash. The wait before letting go (`waitIdleUnlessClosing`) no longer throws; DLSS's and frame generation's features are not released into NGX after it has shut down; `DlssUpscaling` lets go of each thing whatever the one before did. Native bridge lines named in the review not changed | None: close and restart paths only |
| INT-3 | Correctness | unassigned: correctness | Valid | Not started | Low | Low-Med | No | Not measured |
| INT-1 | Correctness | unassigned: correctness | Valid | Not started | Low | Low | No | Not measured |
| FAR4 | Correctness | unassigned: correctness | Valid | Not started | Low | Low | No | Not measured |
| TR2 | Correctness | unassigned: correctness | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| SH2 | Correctness | unassigned: correctness | Valid | Not started | Low | Low | No | Not measured |
| LMP1 | Correctness | unassigned: correctness | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| RT-A1 | Correctness | unassigned: correctness | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| TD1 | Correctness | unassigned: correctness | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| TD2 | Correctness | unassigned: correctness | Valid | Not started | Low | Low | No | Not measured |
| TR3 | CPU | 2 | Fixed | Done | Low | Low | Yes: WaitingSectionsTest; sections waiting for a neighbour kept by column, nine look-ups an arrival | new bench scene `flight` (east at 100 blocks/s, view 32, 2000 frames, one pass each, before at `6c9b262`): run 1 (new ground) 1% low 8.4 to 9.7 fps, p99 65.9 to 51.3 ms, worst 313 to 265 ms; run 2 22.8 to 25.3 fps, p99 31.6 to 30.3, worst 72 to 59; run 3 25.8 to 27.4, p99 31.6 to 28.9, worst 54 to 55. Together with TR3, TR5, FAR13, FAR14; smaller than the review's estimate, and the worst frames are something else (to profile) |
| INT-5 | CPU | 3 | Valid | Not started | Low-Med | Medium | No | Not measured |
| INT-4 | CPU | 3 | Valid | Not started | Medium | Medium | No | Not measured |
| TR4 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| TR5 | CPU | 3 | Fixed | Done | Low | Low-Med | Yes: suite; the three scans of a mesh done by its worker, storing and snapshots under one 1.5 ms budget (storing first, snapshots at least 0.25 ms) | See TR3 (measured together) |
| INT-8 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| LMP2 | CPU | 3 | Valid | Not started | Low | Low-Med | No | Not measured |
| FAR8 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| FAR7 | CPU | 3 | Valid | Not started | Low | Medium | No | Not measured |
| FAR5 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| FAR6 | CPU | 3 | Valid in code; effect unproven (re-evaluate) | Not started | Medium | Medium | No | Not measured |
| INT-6 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| FAR9 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| TD3 | CPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| TR6 | GPU | 4 (plan only) | Valid | Not started | Medium | Medium | No | Not measured |
| LMP3 | GPU | 3 | Valid | Not started | Low | Medium | No | Not measured |
| VK5 | GPU | unassigned: major | Valid | Not started | Medium | High | No | Not measured |
| INT-9 | GPU | 3 | Valid | Not started | Low | Medium | No | Not measured |
| TR7 | GPU | 3 | Valid | Not started | Low | Low-Med | No | Not measured |
| VK6 | GPU | 3 | Valid | Not started | Low | Low-Med | No | Not measured |
| TR8 | GPU | 2 | Valid | Not started | Low | Low | No | Not measured |
| VK7 | Vulkan | 3 | Valid | Not started | Medium | Medium | No | Not measured |
| LMP4 | Ray tracing | 4 (plan only) | Valid | Not started | Medium | High | No | Not measured |
| LMP8 | Ray tracing | 4 (plan only) | Valid in code; effect unproven (re-evaluate) | Not started | High | High | No | Not measured |
| LMP6 | Ray tracing | 4 (plan only) | Valid | Not started | Medium | Medium | No | Not measured |
| RT-A5 | Ray tracing | unassigned: changes picture | Valid | Not started | Medium | Medium | No | Not measured |
| RT-A3 | Ray tracing | 3 | Valid | Not started | Low | Medium | No | Not measured |
| RT-A4 | Ray tracing | 4 (plan only) | Valid in code; effect unproven (re-evaluate) | Not started | Low | Medium | No | Not measured |
| LMP5 | Ray tracing | 2 | Valid | Not started | Low | Low | No | Not measured |
| LMP7 | Ray tracing | unassigned: major | Valid | Not started | Medium | High | No | Not measured |
| RT-A2 | Ray tracing | 4 (plan only) | Valid | Not started | Medium | Medium | No | Not measured |
| RT-A6 | Ray tracing | 4 (plan only) | Valid in code; effect unproven (re-evaluate) | Not started | Medium | High | No | Not measured |
| TR9 | Memory | 2 | Valid | Not started | Low | Low | No | Not measured |
| VK8 | Memory | 1 | Fixed (render-scale changes) | Done | Low | Medium | Yes: four rounds of five render-scale changes, video memory r1 to r4: DLSS with rays 6,480 to 11,544 MB before, 4,587 to 4,587 after; DLSS without rays 4,219 to 6,059 before, 3,407 to 3,400 after; temporal upscaler with rays 4,937 to 8,168 before, 4,119 to 4,112 after. Stills at render scale 50 reached by shrinking match images made fresh at 50 within the natural difference of two stills (rays 1.8 against 1.3 of 255; DLSS 1.36 against 1.26). Cause: NVIDIA's OpenGL (621.40) keeps about the whole of each texture made on memory imported from Vulkan after it is deleted (`sharecheck`: Vulkan alone frees, the memory object alone frees, a texture on it does not, whatever the order, tiling, dedicated memory or finishing). Cure: the tracer's three images and DLSS's four inputs are kept at the largest size asked for and answered in their corner (the rays dispatched, and filled by OpenGL, over the current extent; DLSS told the render subrect, which the bridge already passed). Also: shared images' Windows handles closed when destroyed (they leaked about five a change). Window size (twenty changes between 1600x900 and 1920x1080, DLSS and Vulkan presenting on): 1,052 MB before; with the presenter's picture kept at the largest window size (frame written into its corner; exact size while frame generation is on, which sizes its pictures by it), DLSS's inputs kept apart from its output, and shared semaphores' Windows handles closed with them (they leaked two a change and held memory): presenting alone 3,020 to 2,993 MB, DLSS alone about 21 MB a change (its output, made again for each window size, and NGX's own allocations for a new output size; keeping the output larger needs DLSS's output subrect and a rebuild of the native bridge). The window as captured from the screen after shrinking matches the game's picture (0.36 of 255). Left: DLSS's output at a window change; frame generation's pictures at a window change | Render-scale rescale: DLSS with rays 211-225 fps against 217-226 before; DLSS without rays 322-345 against 284-340; temporal upscaler with rays 241-258 against 265-269 (one session each; readings drift between sessions) |
| FAR10 | Memory | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| RT-A8 | Memory | 2 | Valid | Not started | Low | Low | No | Not measured |
| RT-A7 | Memory | 3 | Valid | Not started | Low | Medium | No | Not measured |
| TR10 | Memory | 3 | Valid | Not started | Medium | Medium | No | Not measured |
| FAR11 | Memory | 3 | Valid | Not started | Medium | Medium | No | Not measured |
| TR11 | Memory | unassigned: major | Valid | Not started | Medium | Med-High | No | Not measured |
| LMP10 | Memory | 2 | Valid | Not started | Low | Low | No | Not measured |
| LMP9 | Memory | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| INT-10 | Memory | 2 | Valid | Not started | Low | Low | No | Not measured |
| FAR12 | Memory | 2 | Valid | Not started | Low | Low | No | Not measured |
| FAR13 | View distance | 2 | Fixed (cached tiles) | Done | Low | Low | Yes: two FarStoreTest cases; a tile with the held tile's content refreshes its stamp only (no write beyond what was owed, no reduction, no announcement). A tile held only on disk is still compared by stamp (needs a content hash in the slot) | See TR3 (measured together) |
| FAR14 | View distance | 2 | Fixed | Done | Low | Low | Partly: suite; a drawn patch is meshed again 0.3 s after its tiles go quiet (2 s at most), a patch with nothing drawn at once. Not yet watched for late far terrain while flying | See TR3 (measured together) |
| FAR16 | View distance | 4 (plan only) | Valid | Not started | Medium | Low | No | Not measured |
| TR12 | View distance | 2 | Valid | Not started | Low | Low | No | Not measured |
| RT-A9 | View distance | 4 (plan only) | Valid in code; effect unproven (re-evaluate) | Not started | Medium | High | No | Not measured |
| SH3 | View distance | 3 | Valid | Not started | Medium | Medium | No | Not measured |
| FAR15 | View distance | 2 | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| SH4 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH5 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH6 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH7 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH8 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH9 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH10 | Shader | unassigned: changes picture | Valid | Not started | Low | Medium | No | Not measured |
| SH11 | Shader | unassigned: changes picture | Valid | Not started | Medium | Medium | No | Not measured |
| SH12 | Shader | unassigned: changes picture | Valid | Not started | Low-Med | Medium | No | Not measured |
| SH13 | Shader | unassigned: changes picture | Valid | Not started | Low | Medium | No | Not measured |
| SH14 | Shader | unassigned: major | Valid | Not started | High | High | No | Not measured |
| SH15 | Shader | unassigned: changes picture | Valid | Not started | High | High | No | Not measured |
| LMP11 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| LMP12 | Shader | unassigned: changes picture | Valid | Not started | Low | Low-Med | No | Not measured |
| LMP13 | Shader | 2 | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| LMP14 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| RT-A10 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| RT-A11 | Shader | unassigned: changes picture | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| FAR17 | Shader | 2 | Valid | Not started | Low | Low | No | Not measured |
| SH16 | Quality | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| SH17 | Quality | unassigned: changes picture | Valid | Not started | Low | Low-Med | No | Not measured |
| SH18 | Quality | unassigned: changes picture | Valid | Not started | Low-Med | Low | No | Not measured |
| SH19 | Quality | unassigned: changes picture | Valid | Not started | Medium | Medium | No | Not measured |
| SH20 | Quality | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| SH21 | Quality | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| RT-A12 | Quality | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| LMP15 | Quality | unassigned: changes picture | Valid | Not started | Medium | Medium | No | Not measured |
| VK9 | Quality | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| INT-11 | Quality | unassigned: changes picture | Valid | Not started | Low | Low | No | Not measured |
| TD5 | Debt | unassigned: debt/process | Fixed (the remote) | Done | Low | Low | Yes: pushed to the private GitHub repository `jkstrix/aetheris` on 2026-12-01, `main` (308 commits) and `e3-region-culling`; the test worlds and the DLSS SDK are still on this disk only | n/a |
| TD6 | Debt | unassigned: debt/process | Valid | Not started | Low | Medium | No | Not measured |
| TD7 | Debt | unassigned: debt/process | NVIDIA part closed by the owner; LICENSE file still absent | Partly done | Low | Low | The owner had NVIDIA's licence checked on 2026-12-01: the review's reading (from phase 11) was incorrect, and the project is clear to proceed. Left of TD7: the repository has no LICENSE text though `mod_license=MIT` | n/a |
| TD8 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| LMP16 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| TD10 | Debt | unassigned: debt/process | Valid | Not started | Medium | Medium | No | Not measured |
| TD9 | Debt | unassigned: debt/process | Valid | Not started | Low | Medium | No | Not measured |
| VK12 | Debt | unassigned: debt/process | Valid | Not started | Low | Medium | No | Not measured |
| TD15 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| VK13 | Debt | unassigned: debt/process | Valid in code; effect unproven (re-evaluate) | Not started | Low | Low | No | Not measured |
| TD19 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| TD13 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| TD14 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| TD12 | Debt | unassigned: debt/process | Valid | Not started | Medium | High | No | Not measured |
| TR13 | Debt | unassigned: debt/process | Valid | Not started | Low-Med | Medium | No | Not measured |
| LMP17 | Debt | unassigned: debt/process | Valid | Not started | Low | Medium | No | Not measured |
| TD11 | Debt | unassigned: debt/process | Valid | Not started | Low | Medium | No | Not measured |
| TD16 | Debt | unassigned: debt/process | Valid | Not started | Low | Medium | No | Not measured |
| TD18 | Debt | unassigned: debt/process | Valid | Not started | Medium | Med-High | No | Not measured |
| INT-14 | Debt | unassigned: debt/process | Valid | Not started | Low-Med | Medium | No | Not measured |
| VK10 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| VK11 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| VK14 | Debt | unassigned: debt/process | Valid | Not started | Medium | Medium | No | Not measured |
| FAR19 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| FAR18 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| TR14 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| SH22 | Debt | unassigned: debt/process | Valid | Not started | Low-Med | Medium | No | Not measured |
| TD17 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |
| TD21 | Debt | unassigned: debt/process | Valid | Not started | Low | Low | No | Not measured |

## Benchmark harness (`e333631`)

`waitfarsettled` (DevRemote) polls until **all** of: patch mesh `inFlight` and patches waiting/ray meshes = 0, `FarGenServer.pending()` = 0, far tile `waiting`/`unanswered` = 0, and resident patch/quads/arena bytes unchanged for **3 s**. Bench CSV rows include `settled` and `farSettleSec`.

Typical settle times (Bench World street, view 12): initial setup ~4–5 s; after each rescale round ~3–8 s before bench. Empty void: immediate (far off).

**Earlier numbers vs settle gate:** `vk8-before-rescale` VRAM slope (~1.69 GB/run, 6.7→15.1 GB) matches `vk8-before-settled` (6.5→14.9 GB)—rescales were **not** mostly far-terrain inflation. Pre-settle five-scene `baseline` FPS may be biased low while far loaded; VK1 DLSS soak less affected. Re-take full baseline when comparing future fixes.

### VK8 isolation (`7710adc`, four rescale rounds × 120 frames, fresh game per scene)

| Scene | DLSS | Ray trace | VRAM at settle (r1) | VRAM end (r4) | MB/round | FPS (avg / 1% low) |
|---|---|---|---|---|---|---|
| `rescale` | on | on | 6447 MB | 11512 MB | ~1688 | ~221 / ~51 |
| `rescale-taa` | off (TAA) | on | 4937 MB | 8168 MB | ~1080 | ~266 / ~54 |
| `rescale-notrace` | on | off | 4219 MB | 6059 MB | ~610 | ~322 / ~48 |

Both **DLSS** (`ensureSizes` / NGX feature + four shared textures) and **traced resize** (`TracedSun.depthImage` three shared RGBA images) contribute; growth is not far terrain.

**Handle fix attempt (reverted, not committed):** `releaseImportedHandle` after every OpenGL import plus close on shared image/semaphore destroy. `vk8-after-fix` rescale: 5873→10934 MB (~1687 MB/round), frame times within prior spread—**no verified win** on Windows dedicated process VRAM.

**Next investigation:** Whether NGX retains memory outside exported handles (`Dlss.Feature.close` / `NgxBridge.memoryBytes`); pure OpenGL resize path with TAA (no Vulkan shared textures on rescale but still ~1 GB/round); DXGI or tooling beyond `\GPU Process Memory\...\Dedicated Usage`.
