# Presenting through Vulkan (stage F0)

Date: 2026-11-30. Stage F0 of `docs/architecture/13-upscaling-and-frame-generation.md`: the spike that presents the
game's finished frame through a Vulkan swapchain of the mod's own, in place of OpenGL's buffer swap, which is what any
frame generation needs. Built and unit tested; **not run in the game and not run on a graphics card**. Everything about
its behaviour on screen is in "Not verified, plainly" at the end, and what to do to see it is in "To be looked at".

The reading found nothing that makes the approach unsound, so this is built, not stopped.

## What was built

Behind one setting, `presentThroughVulkan` in the client config (`AetherisConfig.PRESENT_THROUGH_VULKAN`), **off by
default**. It shows in NeoForge's configuration screen for the mod (Mods, Aetheris, Config) and in
`config/aetheris-client.toml`; it is not on the video settings screen. It takes effect only while the engine is on.

1. **A child window over the game's** (`gfx/vk/PresentWindow.java`). A Win32 child of GLFW's window, at the top left of
   its client area and always the client area's size (resized each frame the size changes). Its window procedure
   answers `HTTRANSPARENT` to every hit test and does not erase its background; it is never given the focus. A class
   of its own name is registered for each one made and unregistered when it is destroyed.
2. **A device that can present** (`VulkanDevice.create(Path, Extensions)`). `Extensions.PRESENTATION` adds
   `VK_KHR_surface` and `VK_KHR_win32_surface` to the instance and `VK_KHR_swapchain` to the device, and requires the
   graphics queue family to be able to present to windows (`vkGetPhysicalDeviceWin32PresentationSupportKHR`, which
   needs no surface). `create(Path)` is `create(path, Extensions.NONE)` and makes exactly what it made before: no
   instance extensions, the same device extensions. New device objects, each owned and labelled in `VulkanResources`
   and closed by its user: `Surface`, `Swapchain` (its images go with it), `Semaphore` (Vulkan's alone), and fences
   that can start signalled. No image views are made: the swapchain's images are only blitted into, which needs none.
3. **The presenter** (`gfx/vk/VulkanPresenter.java`). It owns the presenting device, the child window, the surface, the
   swapchain, and a "shared frame": an RGBA8 image allocated in Vulkan and imported into OpenGL (dedicated memory only
   where the card asks, and OpenGL told the same, as `09-vulkan-device-compute.md` requires), with two shared
   semaphores. Each frame:
   - OpenGL waits on the semaphore Vulkan signalled last frame (once there is one), blits the game's picture into the
     shared image upside down (`gfx/gl46/Gl46FrameCopy.java`, two framebuffers of its own by name, scissor test off for
     the copy and put back), and signals the other semaphore, which flushes.
   - Vulkan waits for the slot's fence (two frames in flight), acquires a swapchain image (250 ms limit), and submits
     one command buffer: the image to transfer layout, a blit from the shared image (read in the general layout) into
     it, the image to present layout; waiting on the acquire semaphore and OpenGL's semaphore, signalling the image's own
     "ready" semaphore and the semaphore OpenGL waits on next frame. Then it presents.
   - When no image can be had this frame, the frame OpenGL handed over is let go of by a submission with no commands
     that waits on OpenGL's semaphore and signals Vulkan's, so the two binary semaphores never fall out of step.
4. **The decisions, on plain values** (unit tested): `gfx/vk/SwapchainChoice.java` (format, present mode, image count,
   size, alpha from what the surface offers), `gfx/vk/SwapchainState.java` (when to make the swapchain again, what to
   do with each answer of acquire and present, when to give up), `gfx/vk/PresentLifecycle.java` (start, stop, fall back,
   try again).
5. **The hook** (`mixin/RenderSystemMixin.java`): a MixinExtras `@WrapWithCondition` on the one call of
   `GLFW.glfwSwapBuffers` in `RenderSystem.flipFrame`. It asks `integration/VulkanPresenting.openGlSwaps()`, which
   presents through Vulkan and answers false, or answers true and the game swaps exactly as it does. And
   `mixin/WindowMixin.java`, at the head of `Window.close`, closes the presenter while the game's window still exists.
   Both are in `AetherisMixinPlugin`'s `TARGETS` and `aetheris.mixins.json`, like every other hook.
6. **The start-up check** (`integration/PresentCheck.java`), run from `McHost.describeTracingDevice` after the cross-API
   check, only when the setting is on (or `-Daetheris.devPresentCheck=true`): makes the presenter, logs what the surface
   offers, presents 30 frames of the picture the game last showed with vertical sync taken as off, logs the swapchain
   and the CPU time, then reads one pixel away from the corner in the game's texture and in the shared image from both
   APIs and asks that all three agree. It closes everything after.
7. **Reporting**: a line in the dev report (`DevScreenshots.report`, "At the ... picture: Presenting: ...") and, when
   the setting is on, in the overlay's full report: who presents, the swapchain's size, format, image count and present
   mode, the averaged CPU time of the hand-over, of waiting for an image and of blitting and presenting, and counts of
   frames presented and not and of swapchains made; or why Vulkan is not presenting although switched on.

## What was read to decide it

Nothing below was taken from memory; each was read on 2026-11-30.

- **Vulkan specification** (docs.vulkan.org, the refpages and the WSI chapter):
  - `vkCreateSwapchainKHR`: "If the native window referred to by `pCreateInfo->surface` is already associated with a
    non-Vulkan graphics API surface, `VK_ERROR_NATIVE_WINDOW_IN_USE_KHR` must be returned." This rules out a surface on
    GLFW's window, which has the game's OpenGL context and pixel format on it.
  - `vkCreateWin32SurfaceKHR`: functions on a swapchain "may call the `SendMessage` system API" and should be called on
    the window's message pump thread. The render thread made both windows and pumps their messages (GLFW polls there).
  - WSI chapter, Win32: "minImageExtent, maxImageExtent, and currentExtent must always equal the window size", which
    "may become (0, 0) ... when the window is minimized, and so a swapchain cannot be created until the size changes."
    Also: swapchains must be destroyed before their surface; after `VK_ERROR_SURFACE_LOST_KHR` the surface and its
    swapchain should be destroyed.
  - `VkSurfaceCapabilitiesKHR`: `maxImageCount` 0 means no limit; only `VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT` is
    guaranteed in `supportedUsageFlags`, so transfer-destination use is checked, not assumed.
  - `VkPresentModeKHR`: FIFO "is the only value of presentMode that is required to be supported"; immediate does not
    wait for vertical blanking; mailbox and FIFO cannot tear.
  - `vkAcquireNextImageKHR`: its return codes (`VK_TIMEOUT`, `VK_NOT_READY`, `VK_SUBOPTIMAL_KHR` among the successes,
    `VK_ERROR_OUT_OF_DATE_KHR`, `VK_ERROR_SURFACE_LOST_KHR`, device lost among the failures), and that its semaphore
    "must be unsignaled" and have no uncompleted operations pending, which the per-slot fence guarantees.
- **GLFW**: the documentation of `glfwCreateWindowSurface` in LWJGL 3.3.3's sources: "The window surface cannot be
  shared with another API so the window must have been created with the client api hint set to NO_API otherwise it
  generates a GLFW_INVALID_VALUE error and returns VK_ERROR_NATIVE_WINDOW_IN_USE_KHR." And GLFW 3.4's `win32_window.c`:
  its windows have `WS_CLIPCHILDREN`; `WM_SETCURSOR` sets the game's cursor (hidden while playing) only for `HTCLIENT`;
  the framebuffer size is the client rectangle; a fullscreen window iconifies itself on losing focus.
- **Microsoft's documentation**: `WM_NCHITTEST`, where `HTTRANSPARENT` sends the message on "to underlying windows in
  the same thread until one of them returns a code that is not HTTRANSPARENT"; and "Window Features", which says a
  disabled child window's mouse input is passed to its parent. The second was not used: it is not clear from it that
  the cursor-shape message (`WM_SETCURSOR`) would reach GLFW's window with `HTCLIENT`, and without that the arrow cursor
  could show over the game. A hit test answered "transparent" makes Windows treat the child as not there at all.
- **LWJGL 3.3.3 jars**, by `javap`: `KHRSurface`, `KHRWin32Surface` (with `vkGetPhysicalDeviceWin32PresentationSupportKHR`),
  `KHRSwapchain`, `VkWin32SurfaceCreateInfoKHR`, `VkSwapchainCreateInfoKHR`, `VkSurfaceCapabilitiesKHR`,
  `VkSurfaceFormatKHR`, `VkPresentInfoKHR`, `VkImageBlit`; `GLFWNativeWin32.glfwGetWin32Window`; and in
  `org.lwjgl.system.windows`: `WindowProc`, `WNDCLASSEX`, `User32.RegisterClassEx`, `CreateWindowEx`, `DefWindowProc`,
  `SetWindowPos`, `DestroyWindow`, `UnregisterClass`, `HTTRANSPARENT`, `WinBase.GetModuleHandle` and `getLastError`.
  (3.3.3 has no `GetClientRect`; none is needed, since GLFW's framebuffer size is the client size.)
- **The game, decompiled**: `Minecraft.runTick` blits the main target to the window (`blitToScreen`), then calls
  `Window.updateDisplay`, then the frame limiter (`RenderSystem.limitDisplayFPS`). `Window.updateDisplay` calls
  `RenderSystem.flipFrame`, which polls events, replays queued render calls, clears the tesselator, calls
  `GLFW.glfwSwapBuffers` (the game's only call of it) and polls again; when fullscreen was toggled it then calls
  `updateFullscreen`, which calls `updateDisplay` once more. `Window.updateVsync` is `glfwSwapInterval`.
  `Screenshot.takeScreenshot` reads the main target's colour texture, not the window. `Window.close` destroys the GLFW
  window and terminates GLFW.
- **The other mods** (the decompiled Veil, Flywheel, Sable, Create, Aeronautics, Simulated, Offroad): nothing hooks
  `flipFrame`, `glfwSwapBuffers` or `updateDisplay` except Veil's `PipelineMinecraftMixin`, which injects before the
  `updateDisplay` call in `runTick` (its end of frame) and is unaffected. Veil's `PerformanceRenderTargetMixin` replaces
  the game's `_blitToScreen` with its own blit or `glDrawTextureNV`, but still of the main target's colour texture, and
  its `PipelineRenderTargetMixin` can wrap the main target in a framebuffer of its own, redirecting
  `getColorTextureId()` and setting `width` and `height`. So the presenter copies from `getColorTextureId()` with the
  target's `width` and `height`, which follow Veil's wrapper and are what the window would show and a screenshot reads.
  Veil's two `Window` mixins change only the OpenGL version hints in its constructor. Flywheel's `RenderSystemMixin`
  hooks `initRenderer` and the fog setters only.

## Design decisions

- **A child window, not the game's window.** On the evidence above: Vulkan must refuse a swapchain on a window an
  OpenGL context presents to, and GLFW says the same of its windows made with a client API. The child window has no
  pixel format. The game's window keeps its OpenGL context, its input, its cursor and its focus.
- **The swap is wrapped, not cancelled from a cancellable `@Inject`.** Cancelling `flipFrame` at the swap would also
  skip its second event poll, which would then have to be copied or reached through an invoker. `@WrapWithCondition`
  leaves out only the swap call; it is additive and other mods' wrappers of the same call still run (only a
  `@Redirect` of that call by another mod would collide; none was found). The mod already uses it in three mixins.
- **The copy is from the main target's colour texture, not from the window's back buffer.** The back buffer is under
  the child window, and OpenGL's pixel ownership rule leaves pixels of the default framebuffer that the context does
  not own undefined to read. The texture is what the game's blit to the window reads, Veil's replacement included, and
  what screenshots read. Anything a mod draws straight into the window after the game's blit would not be shown; none
  of the installed mods does.
- **The picture is turned over in OpenGL's copy**, which costs nothing extra; Vulkan's blit then only converts RGBA to
  the swapchain's BGRA (a copy cannot, a blit can).
- **Only formats that keep the picture's values**: B8G8R8A8, R8G8B8A8 or A8B8G8R8 UNORM in the sRGB colour space. An
  `_SRGB` swapchain format would encode the already encoded picture again; none of those offered means falling back.
- **Present modes from the game's vertical sync setting**: on is FIFO; off is immediate, else mailbox, else FIFO. The
  game's frame limiter runs after `updateDisplay` and is unchanged. A change of the setting makes the swapchain again.
- **One more image than the surface's least**, held to its most.
- **Presenting stops when the engine is switched off (F10)**, so the switch still gives the game as vanilla has it,
  and starts again when the engine is switched on with the setting on.
- **After a failure it is not tried again every frame.** The reason is kept until the setting or the engine is
  switched off and on, which is the rule the engine's own switch follows. The setting itself is not changed (as
  traced shadows' failure does not change theirs); the overlay and the dev report say it is not in effect and why.
- **Its own Vulkan device.** The tracer's device lives and dies with traced shadows; tying presenting to it would make
  one feature's failure the other's. Two devices on one card are allowed.
- **The presenting mixins are in `TARGETS`**, as the brief and the project's rule ask, so the engine does not start if
  either cannot be applied. This also means a future mod that redirects the swap call would keep the whole engine off,
  not only presenting.

## Window events, each

| Event | What happens |
|---|---|
| Resize | The child window is resized to the client size each frame it changes; the swapchain and the shared image are made again (after waiting for Vulkan and OpenGL). An out-of-date or suboptimal answer also makes the swapchain again |
| Minimise | GLFW says the window is iconified: nothing is presented and OpenGL's swap is left out too. A surface of size (0, 0) is not presented to; the swapchain is made again when it has a size |
| Focus loss | Nothing to do: the child window never takes the focus. A fullscreen window that iconifies itself on losing focus takes the minimise path |
| Fullscreen (the game's, exclusive by `glfwSetWindowMonitor`) | A resize; the second `updateDisplay` inside `updateFullscreen` is presented like any frame (as the game's second swap would be) |
| Borderless | The game has none in 1.21.1; a mod's borderless window is a resize |
| Vertical sync | FIFO when on; immediate, mailbox or FIFO when off; a change makes the swapchain again |
| Frame limiter | Unchanged: it runs after `updateDisplay` |
| Lost or out-of-date swapchain | Out of date: made again and asked once more, else the frame goes by unpresented. No image within 250 ms: the frame goes by; 20 frames running: falls back. Surface lost, device lost, any other error: falls back |
| Closing the game | `Window.close` closes the presenter first: swapchain, surface, device, then the child window, while GLFW's window still exists |
| Engine switched off (F10) | The presenter is closed at that frame's swap and OpenGL swaps; it starts again when the engine is switched back on |
| Screenshots (F2) | Unaffected: the game reads its main target's texture, which is also what is presented |
| Capture programs and overlays | Not handled: anything that hooks OpenGL's `SwapBuffers` (OBS's game capture, the Steam and Discord overlays) will stop seeing frames; whether they find the Vulkan swapchain instead is not known. Window and display capture go through the desktop compositor and should see the child window |
| Dragging files onto the window | Not handled and not looked into: whether Windows hands a drop to the parent through a child that is transparent to hit tests |

## Falling back

Any failure while making the presenter (no Vulkan, an extension missing from the system or the card, a queue that
cannot present, Windows refusing the window, no usable format, transfer use not allowed, no alpha mode) or while
presenting (a Vulkan error at a fence, a submission or a present, a lost surface or device, twenty frames without an
image, Windows refusing to resize the child window, any OpenGL-side exception or linkage error) closes the presenter
and lets OpenGL swap in the same frame. The child window is destroyed whatever else fails in closing, so the game's
window shows again; the frame that failed is in OpenGL's back buffer already (the game blitted it there), so its swap
shows it at once. One line is logged, "Presenting through Vulkan is not in effect: ... ; OpenGL presents again", and
the overlay and dev report say the same until the setting or the engine is switched off and on.

## Tests

394 pass, 2 skipped (370 before).

- `SwapchainChoiceTest`: the first plain format offered, never an `_SRGB` or 10-bit one; a format that cannot be blitted
  to or is in another colour space passed over; an undefined format letting the swapchain choose; FIFO with vertical
  sync, immediate then mailbox then FIFO without; image counts with and without a limit; opaque alpha or the lowest
  offered; the surface's own size winning, (0, 0) when minimised, the window's size held to the surface's limits when
  it has none; names for the log.
- `SwapchainStateTest`: Vulkan's answers sorted; the first frame makes the swapchain; a resize or a switch of vertical
  sync makes it again; a window of no size is not presented to and the swapchain kept; out of date made again and asked
  once more, then the frame goes by; suboptimal still presented and made again after; out of date or suboptimal at
  present made again before the next frame; frames without an image going by until twenty running give up, the count
  starting again after an image; surface lost, device lost and other errors ending presenting with their reason.
- `PresentLifecycleTest`: nothing when off; started once and stopped when no longer wanted; a failure kept and not
  retried every frame until switched off and on; a failure to start the same; stopping for the game closing is not a
  failure.

## Risks

- **The child window and the driver.** A swapchain on a child window may be composed by the desktop compositor rather
  than flipped straight to the screen, which can add latency in a window and rules out exclusive fullscreen for Vulkan
  (`VK_EXT_full_screen_exclusive` is not used). Whether the NVIDIA driver presents a child window's swapchain directly,
  and whether variable refresh works with it, is not known.
- **Smooth Motion may not take a program presenting from a child window**, or may want the present to come from the
  window the game is known by. That is what the owner's trial is for.
- **Latency and cost.** Two full-screen copies a frame (OpenGL into the shared image, Vulkan into the swapchain image)
  and the game's own blit to its back buffer, which is now never shown. At 3840 by 2160 each copy moves 33 MB; not
  measured.
- **Blocking.** `vkQueuePresentKHR` has no time limit; in FIFO it blocks as a vertical-synced swap does. A driver that
  never returned would hang the game, which the fall-back cannot catch.
- **The shared image is handed over without a queue family ownership transfer** from `VK_QUEUE_FAMILY_EXTERNAL`, as all
  of the engine's sharing with OpenGL is done; it has held on this card and driver.
- **Mixins in `TARGETS`**: see the design decisions.

## Debt

- OpenGL still blits the main target into its back buffer every frame while Vulkan presents.
- Two Vulkan devices when traced shadows and presenting are both on.
- The start-up check makes a presenter of its own, so with the setting on a device is made twice as the engine starts.
- Per-image "ready" semaphores and old swapchains are destroyed after waiting for the queue to be idle; Vulkan gives
  no exact signal for when a present's wait is done (`VK_EXT_swapchain_maintenance1` would).
- No HDR, no exclusive fullscreen, no present timing or Reflex markers (F1 needs the last).
- Windows only. On other systems the setting does nothing and says so.

## Not verified, plainly

Nothing here was run: no game was started and no Vulkan call was made. So all of this is unchecked:

- that the two mixins apply (if either did not, the engine would not start, and the log would name it);
- that Vulkan makes a surface and a swapchain on a child window of GLFW's window beside the game's OpenGL context;
- that the picture appears, the right way up and in the right colours, at the right size, with the GUI;
- that the mouse, the cursor (hidden while playing, shown in menus), the keyboard and the focus behave exactly as
  without it;
- resizing, minimising and restoring, fullscreen and back, alt-tab out of fullscreen, moving to another monitor;
- switching vertical sync and the frame limiter while presenting, and what present modes the driver offers;
- falling back: what the log says, that the window is never left black, and that switching the setting off and on
  tries again;
- switching the engine off and on with F10 while presenting;
- closing the game while presenting, with no Vulkan objects reported left open;
- screenshots with F2;
- what the hand-over and present cost a frame, and the frame rate against OpenGL presenting;
- whether NVIDIA's Smooth Motion takes effect.

## To be looked at in game

1. Set `presentThroughVulkan = true` in `config/aetheris-client.toml` (or Mods, Aetheris, Config), with the engine on.
2. At start the log should show, after the cross-API check, "presenting through Vulkan: surface made on a window over
   the game's ...", "swapchain made and 30 of 30 frames presented ...", and "hand-over: passed ...". Then "Presenting
   through Vulkan, on a window over the game's; the surface offers ...".
3. Play: look, click, open the inventory and menus, type in chat, resize, minimise, F11 twice, alt-tab, vertical sync
   off and on, F2, F10 off and on. The overlay's full report (F9 twice) has the "Presenting: Vulkan, ..." line.
4. Switch the setting off: "Presenting through Vulkan has stopped; OpenGL presents" and nothing else changes.
5. Smooth Motion: in the NVIDIA app, Graphics, Program settings, add the `javaw.exe` the launcher runs (the one in the
   game's Java runtime folder) and switch Smooth Motion on for it, then start the game with the setting on. Record
   whether the frame rate the NVIDIA overlay (Alt+R) reports doubles against the game's own count (F3), and whether the
   picture looks smoother. Then the same with the setting off (OpenGL presenting), where it should not take effect.
