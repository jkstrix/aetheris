# The Vulkan device as one of the engine's devices: a pass on either

Phase 09, third part (2026-11-30). It finishes what `09-vulkan-device.md` left as debt: the Vulkan track's step V1 is
accepted when "the render graph can place a pass on either device", and it could not. It also records a fault in the
sharing of images between the two APIs that this work found and cured.

## What was built

- **`gfx.api.ComputeDevice`**: the part of a device that needs no frame to draw into. Buffers, textures, samplers,
  compute programs, writing a dynamic buffer, and dispatching a compute shader with storage buffers, sampled textures,
  writable images and a uniform block. `GfxDevice` extends it (those methods moved up; nothing that used them changed),
  and `gfx.vk.VulkanDevice` implements it. `VulkanDevice` is still not a `GfxDevice`: drawing into the frame the game
  and every other mod share stays OpenGL, by the architecture (00, section 9.1).
- **One shader source for both.** The engine's compute shaders number their storage blocks, textures, images and
  uniform block each from 0, which OpenGL keeps apart and a Vulkan descriptor set does not. The Vulkan device compiles
  them with each kind moved to a range of its own (`VulkanShaderCompiler.compileEngineCompute`: storage blocks from 0,
  textures from 32, images from 64, uniform blocks from 96), reads what the compiled shader binds out of its SPIR-V
  (`SpirvBindings`), and makes the descriptor set layout and pipeline from that. Nobody writes a shader's bindings out
  a second time in Java.
- **On the Vulkan device**: textures from the engine's `TextureDesc` that are `GpuTexture`s (`VulkanDevice.Texture`,
  kept in the general layout; `VulkanFormats` maps every engine format); dynamic buffers written in order with the
  dispatches round them (the bytes wait in a staging buffer and the GPU copies them when it gets there); a dispatch
  that finds or writes one descriptor set for each distinct list of things bound, and lets go of it when one of those
  is closed; and batches (`beginBatch`, `endBatch`), which gather dispatches and writes and send them to the GPU
  together between two hand-overs, without waiting.
- **`gfx.api.DeviceLink`** and its one implementation, `gfx.vk.SharedDevices`: the engine's OpenGL device and a Vulkan
  device tied together. It makes textures on memory both use (allocated in Vulkan, imported into OpenGL as one of the
  engine's own textures, `Gl46Sharing.importEngineTexture`) and passes the frame's work from one to the other through
  two shared semaphores.
- **The render graph** (`graph.RenderGraph`, `graph.CompiledGraph`): a pass says which device it runs on
  (`Pass.on(Side.SECOND)`; the drawing device otherwise). Compiling works out, for every texture, which devices'
  passes touch it: the drawing device's alone, the second device's alone, or both, and one touched by both is made on
  shared memory. Textures share memory only with others in the same place. Running hands the work over wherever one
  pass is on a different device from the one before, and always ends with the drawing device. A pass is given its own
  device and its own device's view of each texture (`PassContext.device()`, `PassContext.texture()`), so a pass that
  only dispatches compute shaders is written once and placed on either.
- **The proof on the card** (`integration.CrossApiCheck`, run each time the engine switches on): a render graph of two
  compute passes and a read-back, run four times, with each pass on OpenGL and on Vulkan in turn. The two shaders are
  compiled from the same sources for both devices and use a storage block, a texture, an image and a uniform block,
  every one of them "binding 0". All 4,096 pixels must come out the same in all four placements.

## A fault found: the two APIs laid shared images out differently

The first run of that check failed in one placement: Vulkan wrote a 64 by 64 image and OpenGL read it back cut into
blocks of 64 bytes by 8 rows, in a different order. Probing showed the same for every size up to 3840 by 2160 and
every format tried, so it was not new: every image the two APIs have shared since V0 was laid out differently by each.

It had not shown because nothing had depended on where a pixel was. The cross-API check compared one pixel, the first,
which is in the same place in both layouts. The ray tracer writes each ray's start into an image from OpenGL and reads
its answer back from the same pixel, so the shuffle went in and came out again.

The cause: each shared image was given memory dedicated to it, and OpenGL was told so
(`GL_DEDICATED_MEMORY_OBJECT_EXT`), although the card says these images neither need nor prefer dedicated memory. Told
that, the NVIDIA driver's OpenGL side lays the image out another way. The cure, in `VulkanDevice.sharedImage`: ask the
card what the image wants (`VkMemoryDedicatedRequirements`), allocate accordingly, and have OpenGL told the same
(`SharedImage.dedicated()`, passed to every import in `Gl46Sharing`). Shared images are also now made with the
mutable-format flag, which the OpenGL extension's specification asks of an image a texture will be laid over (issue
17 of EXT_external_objects); that flag alone did not change the layout.

Buffers are unchanged: they have no layout, and are still given dedicated memory and imported as such.

## Tests

349 pass, 2 skipped (336 before).

- `RenderGraphTest`: a texture touched from both devices is shared and the others are not; the order of hand-overs
  and passes; each pass is given its own device and its own view; the work ends back with the drawing device, also
  when a pass fails; textures on different devices never share memory; a pass on the second device cannot touch a
  texture from outside the graph; what the frame wants at the end counts as read by the drawing device; a graph with
  passes on the second device cannot be allocated without one.
- `SpirvBindingsTest`: every kind of binding found with its number, on SPIR-V put together word by word; the older
  form of storage block, acceleration structures and arrays; what cannot be bound refused with its number; bytes that
  are not SPIR-V refused; the four binding ranges never meet; every engine format has a Vulkan format of its own.

## Seen on the card (RTX 5090, driver 621.40, the test world)

- All five parts of the cross-API check pass, the new one saying "4 placements of 2 passes gave the same picture,
  over 4 textures on shared memory"; OpenGL raised no error.
- With the layout cured, images made by Vulkan read correctly in OpenGL at 64x64, 256x256, 1024x1024, 1920x1080,
  3840x2160, 100x60, 64x256, 256x64, 16x16 and 7x5, in RGBA8, RGBA16F, R32F and RGBA32F (probe code, removed again).
- Ray tracing after the cure: morning shadows of the stone slab, the leaf canopy and the tree, tinted glass, moon
  shadows and a lamp's red light at night all look as they did. No device loss, and nothing reported left open.

## Risks

- **Other cards and drivers.** The layout fault and its cure were seen on one card and one driver. The cure follows
  the specifications (dedicated memory where the card asks, and OpenGL told the truth), so it should hold elsewhere,
  but a card that does ask for dedicated memory takes the path that was wrong here, and that path cannot be tried on
  this machine. The check would report it at start-up.
- **A shader that declares something and is not given it.** The Vulkan dispatch leaves it unbound, which is sound only
  if the shader never touches it; OpenGL would read zeros. It is so because an unused declaration from an included
  file must not stop a shader running.
- **The mutable-format flag** can cost a driver some freedom in how it stores an image. No difference was measured
  or looked for.

## Debt

- **No pass of the frame is placed through the graph yet.** The frame does not run through `RenderGraph` at all (a
  debt older than this), and the ray tracer still drives its own hand-over. What exists is the mechanism and its
  proof; moving the tracer's passes onto it is for when the frame moves onto the graph.
- The Vulkan device's textures have one mip level, and its images are bound at level 0.
- A dispatch on Vulkan outside a batch waits for the GPU; the render graph always runs second-device passes in a
  batch, so this costs only code that calls the device directly.
- Descriptor sets for dispatches are kept one for each distinct list of bindings and never trimmed except when
  something bound is closed. A caller that bound a different texture every frame would grow the list.
- The link's shared textures are closed with a wait for both APIs to be idle; fine for rebuilding a graph, not for
  every frame.
- Closing a shared texture and the pre-existing debt in `09-vulkan-device.md` (Windows handles kept until the device
  closes, command buffers not objects) are as they were.
- The tracer still pads its images to multiples of 256 pixels; whether that was a way round the layout fault was not
  looked into.

## Not verified

- Nothing was measured: not the cost of a hand-over through the link (the older, simpler measurement stands at about
  0.07 ms of CPU time a round trip), not dispatch time on either device.
- Depth and depth-stencil textures on the Vulkan device, and shared ones, are written but were not run.
- Fast flight, 32 chunks, reflections and 4K were not looked at again after the layout cure.
