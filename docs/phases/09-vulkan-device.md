# The Vulkan device as an owner of what is made on it

Date: 2026-11-30. Vulkan track V1, second part (`docs/architecture/10-phase-plan.md`); open item E1. Compiled and unit
tested only: nothing here has been run against a graphics card (see the end).

## What was wrong

`gfx.vk.VulkanDevice` made the instance, the device, shared images, buffers and semaphores, and nothing else. The
tracer (`TracedSun`) and the spike (`TraceSpike`) made their own buffers, images, views, samplers, descriptor layouts,
pools and sets, pipelines, fences and acceleration structures with raw Vulkan calls, kept them as bare numbers, and
destroyed them by hand in long lists. `runCompute` built a shader module, layouts, a pipeline and a pool on every call
and threw them away. No pipeline went through a pipeline cache, so the driver compiled the tracer's shader for the card
afresh at every start. Nothing would have noticed an object that was never destroyed.

## What was done

- **Everything is made by the device and is an object with a name.** `VulkanDevice` now hands out `Buffer`,
  `SharedBuffer`, `Image`, `SharedImage`, `ImageView`, `Sampler`, `DescriptorSet`, `AccelerationStructure`, `Fence` and
  `SharedSemaphore`. Each is a `gfx.api.GpuResource`: it has a label, and closing it lets it go, once. A closed object
  refuses to give out its handle, so a stale handle never reaches Vulkan. A buffer is described by the engine's own
  `BufferDesc` (its usage says whether the CPU maps it) and is a `GpuBuffer`; a sampler is described by `SamplerDesc`
  and is a `GpuSampler`.
- **Layouts and pipelines are made once.** `descriptorLayout(bindings...)` makes a layout the first time a set of
  bindings is asked for and finds it again after (the order the bindings are given in does not matter).
  `computePipeline(label, spirv, layout, pushBytes)` builds a pipeline the first time a shader, known by the SHA-256
  of its SPIR-V, is asked for with a layout and push-constant size, and returns the same one ever after; its shader
  module and pipeline layout are likewise made once. These belong to the device and go when it does. `runCompute`
  uses them, and one descriptor set per layout, written again on each run.
- **A pipeline cache, kept between runs.** Every pipeline is built through one `VkPipelineCache`. `TracedSun` is
  given a file for it, `<game directory>/aetheris/vulkan-pipeline-cache.bin`: it is read when the device is made and
  written when the device is closed. Data is handed to the driver only if its header (the specification's
  version-one header) names this card's vendor and device and this driver's cache identifier, and is not cut short;
  otherwise the cache starts empty. The file is written whole under another name and then moved into place.
  Failures to read or write are logged and change nothing else. The cross-API check has no file.
- **Everything is let go of on close, and a leak is named.** `VulkanResources` keeps every open object in the order
  it was made, with its kind, label, size and purpose. Closing the device lets go of whatever is still open, newest
  first, which is the order Vulkan needs (a view before its image, a structure before the buffer it is in, a pipeline
  before its layout). What belongs to the device (layouts, modules, pipelines, the read-back buffer) is let go of
  silently; anything its user should have closed and did not is named in one warning in the log. The bookkeeping
  does no Vulkan of its own (what letting go means is handed in with each object), which is what lets it be tested
  without a card.
- **`TracedSun` calls no raw create or destroy function any more.** Its buffers, slabs, atlas, views, sampler,
  descriptor set, pipeline, fences, semaphores and every acceleration structure (the top level, the entities', and
  each section's) come from the device. Its logic is unchanged, and so is every Vulkan setting of what it makes
  (memory types, usage flags, sampler state, pool sizes, image layouts); the only change in when anything happens
  is that the index list's upload buffer is freed straight after its copy instead of when the tracer closes.
  `TraceSpike` and `integration.CrossApiCheck` were moved onto the same calls.

Tests (no GPU): `gfx/vk/VulkanResourcesTest` (released once, newest first, leaks named and device-owned objects
not, a failure to let go reported and the rest still let go, nothing made after closing, bytes counted while open),
`PipelineKeysTest` (the same bytes are the same shader whatever buffer they come in; binding order does not make a
new layout; pool sizes; a pipeline is its shader, layout and push size and nothing else),
`PipelineCacheFileTest` (header checks, a round trip, replacement, no part-written file left).

## Design decisions

- **`VulkanDevice` does not implement `GfxDevice`, and no new interface was added to `gfx.api`.** `GfxDevice` is the
  device for drawing into the frame that OpenGL shares with the game and every other mod: framebuffers, saving and
  restoring the context's state, indirect draws, the handle of a framebuffer for the game's own renderers. That stays
  OpenGL (architecture 00, section 9.1). On Vulkan two thirds of its methods could only throw, which the project
  does not allow. A narrower API-neutral compute interface in `gfx.api` was weighed and left out because nothing
  would call it yet: the only Vulkan user is the tracer, whose work is acceleration structures, buffer device
  addresses, push constants and a semaphore hand-over with OpenGL, none of which an API-neutral interface describes;
  the engine's GLSL binds storage buffers and textures in separate numbering, which collides in Vulkan's single
  binding numbering per set; and the render graph is not used by the frame yet. What was taken from `gfx.api` is
  what fits without stretching: `GpuResource`, `GpuBuffer` with `BufferDesc` and `BufferUsage`, `GpuSampler` with
  `SamplerDesc`, and `MemoryCategory` as the purpose of each allocation.
- **Two kinds of ownership.** Objects a user asked for are the user's to close. Objects the device keeps to hand out
  again (layouts, modules, pipelines) are the device's, have no close, and so cannot be closed from under a second
  user.
- **The device's memory is not charged to the engine's `MemoryBudget`.** The engine checks that its budget is empty
  when it switches off, and the order in which the tracer is closed relative to that check was not something that
  could be verified here. Each allocation carries its purpose and size in the device's own accounting instead, which
  the leak report prints.
- **Labels stay in Java.** They are not passed to Vulkan (`VK_EXT_debug_utils` is not switched on), so graphics
  debuggers do not show them yet.

## Risks

- **Per-section structures are now objects.** Each section's acceleration structure costs an object, an entry in a
  linked set and a small closure, up to 96 a frame while sections are being built. Expected to be far below the 0.02
  ms the tracer's building took, but not measured.
- **A saved pipeline cache is driver data from disk.** The header check keeps out data from another card or driver;
  data from this driver that is corrupt in its body would reach it. Drivers are required to cope; deleting the file
  is the remedy if one does not.
- Closing a shared image, buffer or semaphore waits for the GPU to be idle, as the old `destroy` methods did; while
  the device itself is closing it does not (it is idle already).
- Unchanged from before: when the device has been lost, closing a shared object raises (its wait for the GPU fails),
  as destroying one did, and the tracer's close stops there without closing the device.

## Debt

- The engine's render graph cannot place a pass on the Vulkan device, which is what V1 is accepted on. That needs a
  second Vulkan pass worth placing, a compute interface in `gfx.api` that both devices implement, and an answer to
  the binding numbering (a `#define` per binding in the shader preprocessor, say).
- Images are described by a Vulkan format, not by the engine's `TextureDesc`, and are not `GpuTexture`s.
- Command buffers are not objects: they come from the device's pool and go with it.
- Each descriptor set has a pool of its own; fine for the two sets that exist.
- The Windows handles of exported memory are still closed only when the device closes, so each change of window size
  keeps two handles until then.
- `TracedSun.stats()` does not report the device's own accounting.
- Building and querying acceleration structures (`vkGetAccelerationStructureBuildSizesKHR`, the build commands) is
  still recorded by the tracer itself: those are commands, not objects, and are E2's to reshape.

## Not verified, plainly

Nothing in this step was run on a graphics card: no game was started. So all of this is unchecked at run time:

- that traced shadows, reflections and bounce still start and look exactly as before, survive a change of window
  size and a change of the block atlas, and switch off and on again cleanly;
- that the fallback to shadow maps still happens when Vulkan or shaderc is missing (the code path is unchanged apart
  from the device being closed through `closeAfterFailedSetUp`);
- that closing the tracer logs no forgotten objects;
- that the pipeline cache file is written on close, taken by the driver on the next start, and makes that start
  faster;
- that `integration.CrossApiCheck` still passes all four parts, and that `TraceSpike` still runs.
