package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkSubmitInfo;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.GeometryArena;
import com.comedymonkey.aetheris.terrain.ShapeLooks;
import com.comedymonkey.aetheris.terrain.StructureBook;
import com.comedymonkey.aetheris.terrain.SunTracer;

/**
 * Shadows by hardware ray tracing, of the sun and of the light sources: Vulkan beside the game's OpenGL
 * (docs/architecture/10-phase-plan.md, Vulkan track; docs/phases/07-traced-sun-shadows-step1.md, 08 and 09).
 * <p>
 * The terrain's solid meshes are not copied. While this is set, the geometry arena's buffers are memory allocated here
 * and shared with OpenGL ({@link #meshBuffers}): OpenGL draws from them, and a bottom-level acceleration structure is
 * built for each section from its mesh where it lies, a few sections a frame as they are meshed, and the ray shader
 * reads what it needs of a quad (its place in the block atlas, tint, flags and light levels) from there too. The mesher
 * puts a section's quads with holes (leaves, plants, torches) after its others, and they are a geometry of their own
 * in its structure: a ray that meets one reads the atlas there and goes on through a hole. Only a section's stained
 * glass is copied, being in the blended meshes, which are put in a new order as the camera moves: a third geometry.
 * Every frame a top-level structure is built over all sections, placed relative to the camera, with the entities and
 * the moving structures, and a compute shader sends rays from every pixel: towards the sun or moon, and from each light
 * source in reach to the pixel. The same shader, in the same submission, traces the sun's maps (sunMaps): the shadow
 * maps' two pictures made by rays, into a buffer OpenGL reads. Later in the frame, once the entities are drawn and before
 * the water and glass are, it sends the late rays (traceLate): towards the sun from each pixel of what the game drew over
 * the terrain and of the nearest water or glass, through the structure the frame's rays went through, in a third shared
 * image and a submission of its own, handed over and back as the first.
 * <p>
 * Moving structures (Create's contraptions, Sable's sub-levels) are meshes in the terrain's vertex form, copied here,
 * built once and placed each frame by a transform of their own (terrain.StructureBook keeps account of them and of the
 * sections).
 * <p>
 * One image is shared with OpenGL and both read and write it. OpenGL stores where each pixel's rays are to start and
 * which way its surface faces; the answers come back in the same pixel. Nothing here may depend on which pixel of the
 * picture a piece of that image is: the two APIs lay the image's memory out differently (shaders/trace/depth.comp).
 * <p>
 * Block entities (chests, signs, beds) are given as the entities are, as bare corners, in a structure and a bit of the
 * mask of their own, built again only when they change (integration.BlockEntityCapture). What Flywheel turns and moves on
 * the GPU comes back from there as bare corners too (setParts, terrain.ShapeCapture) and is a third such set, in a bit of
 * its own; Create's contraptions and Sable's sub-levels are moving structures, in the terrain's bit. Each of these three
 * sets may be given with how each of its quads looks (terrain.ShapeLooks: a colour, the light it is drawn in, which way
 * it faces), and mirrored rays meet them by it: creatures, the player, chests and turning cogs seen in water and glass
 * (docs/phases/14-entities-in-reflections.md).
 * <p>
 * Missing still: far terrain keeps its own shadow map. Windows only.
 */
public final class TracedSun implements SunTracer {
	/** A vertex, here as in the arena: mesh.TerrainVertex's 28 bytes. */
	private static final int VERTEX_BYTES = TerrainVertex.BYTES;
	/**
	 * How the structures read a vertex's position: its first four unsigned 16-bit numbers, of which the fourth (the
	 * material) is not used, 28 bytes apart. The card must say it can build from this; see the constructor.
	 */
	private static final int VERTEX_FORMAT = VK_FORMAT_R16G16B16A16_UNORM;
	/** What a structure's geometry is, in two bits for each geometry in a table entry (the shader has the same numbers). */
	private static final int KIND_SOLID = 0, KIND_HOLED = 1, KIND_TINTS = 2;
	private static final long SLAB_BYTES = 128L << 20, STAGING_BYTES = 96L << 20, SCRATCH_BYTES = 48L << 20;
	/**
	 * The slabs of the tracer's own copies of vertices (stained glass, moving structures), which are small now that the
	 * terrain is read where it lies: large enough for the most quads one structure may have (see indexedQuads).
	 */
	private static final long COPY_SLAB_BYTES = 32L << 20;
	// (65,536 instances: a 32-chunk view holds some 28,000 sections with geometry, which at the 16,384 this first was left
	// the farther ones casting no traced shadow; the instance and table memory for it is about 16 MB over the three frames)
	private static final int MOST_INSTANCES = 65536, MOST_BUILDS_A_FRAME = 96, FRAMES = 3, MOST_LIGHTS = 63;
	private static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	/**
	 * What the geometry arena's shared buffers are for, on the Vulkan side: built from and read by address here; drawn
	 * from and copied into and out of by OpenGL.
	 */
	private static final int USE_ARENA = USE_BUILD_INPUT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT
		| VK_BUFFER_USAGE_TRANSFER_DST_BIT;
	private static final int TABLE_ENTRY_BYTES = 32, PUSH_BYTES = 80;
	/**
	 * What a dispatch of the ray shader does, in the fourth of its numbers (the shader has the same): the frame's rays, with
	 * 1 for mirrored rays and 2 for bounced light added; the late rays (traceLate); the sun's maps (sunMaps).
	 */
	private static final int MODE_LATE = 4, MODE_MAPS = 8;
	/** The entities' quads, and the block entities': no more than this many of each, twelve bytes a corner. */
	private static final int MOST_SHAPE_QUADS = 60_000, SHAPE_VERTEX_BYTES = 12;
	/**
	 * The bits of the mask each kind of thing is in, by which a ray chooses what it may meet: the terrain and the moving
	 * structures (whose vertices say what they look like, so mirrored and bounced rays meet them), the entities, the
	 * block entities, and what other renderers move on the GPU (setParts: Flywheel's parts as they turn). Mirrored rays
	 * meet the last three too, by the looks given with them (Shapes); bounced light does not.
	 */
	private static final int MASK_TERRAIN = 0x01, MASK_ENTITIES = 0x02, MASK_BLOCK_ENTITIES = 0x04, MASK_PARTS = 0x08;
	/**
	 * The bit of the mask the entities are in when they are given to be seen in mirrors and not to stop light (entity
	 * shadows off, traced reflections on): only mirrored rays ask it.
	 */
	private static final int MASK_MIRRORED_ONLY = 0x10;
	/**
	 * Marks a table entry as that of a set of shapes (Shapes: the entities, the block entities, Flywheel's parts), whose
	 * entry says where their looks are, not their vertices: in the top bit of its fourth number, which a structure's kinds
	 * (two bits a geometry, three geometries at most) never reach.
	 */
	private static final int SHAPE_ENTRY = 0x80000000;
	/**
	 * What the ray shader binds, and what the descriptor set is written with: the top-level structure, the rays' image,
	 * the block atlas, the table of structures, the lights, the mirrored rays' image, the late rays' image, the buffer
	 * the sun's maps are traced into, and their views.
	 */
	static final List<DescriptorBinding> BINDINGS = List.of(
		new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
		new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(2, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
		new DescriptorBinding(3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(5, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(6, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(7, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(8, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");

	/**
	 * Memory handed out in pieces from large buffers: a first-fit free list in each. Every piece is a multiple of 256 bytes.
	 * (Static, with its buffers made by whoever owns it, so that its accounting can be tested without a GPU.)
	 */
	static final class Slab {
		private final long blockBytes;
		private final java.util.function.Supplier<VulkanDevice.Buffer> newBlock;
		private final List<VulkanDevice.Buffer> blocks = new ArrayList<>();
		private final List<TreeMap<Long, Long>> free = new ArrayList<>();
		long used;

		/** @param newBlock makes another buffer of {@code blockBytes}, when no gap in those made so far is large enough */
		Slab(long blockBytes, java.util.function.Supplier<VulkanDevice.Buffer> newBlock) {
			this.blockBytes = blockBytes;
			this.newBlock = newBlock;
		}

		/** @return {block, offset}, the bytes rounded up to a multiple of 256 */
		long[] allocate(long bytes) {
			long wanted = bytes + 255 & ~255L;
			if (wanted > blockBytes)
				throw new IllegalStateException("a piece of " + bytes + " bytes is larger than a slab");
			for (int block = 0; block < blocks.size(); block++)
				for (Map.Entry<Long, Long> gap : free.get(block).entrySet())
					if (gap.getValue() >= wanted) {
						long offset = gap.getKey(), size = gap.getValue();
						free.get(block).remove(offset);
						if (size > wanted)
							free.get(block).put(offset + wanted, size - wanted);
						used += wanted;
						return new long[] {block, offset};
					}
			blocks.add(newBlock.get());
			TreeMap<Long, Long> gaps = new TreeMap<>();
			gaps.put(wanted, blockBytes - wanted);
			free.add(gaps);
			used += wanted;
			return new long[] {blocks.size() - 1, 0};
		}

		void free(int block, long offset, long bytes) {
			long size = bytes + 255 & ~255L;
			TreeMap<Long, Long> gaps = free.get(block);
			Map.Entry<Long, Long> before = gaps.floorEntry(offset), after = gaps.ceilingEntry(offset);
			if (after != null && after.getKey() == offset + size) {
				size += after.getValue();
				gaps.remove(after.getKey());
			}
			if (before != null && before.getKey() + before.getValue() == offset) {
				offset = before.getKey();
				size += before.getValue();
			}
			gaps.put(offset, size);
			used -= bytes + 255 & ~255L;
		}

		long bufferOf(int block) {
			return blocks.get(block).handle();
		}

		VulkanDevice.Buffer block(int block) {
			return blocks.get(block);
		}

		long addressOf(int block) {
			return blocks.get(block).deviceAddress();
		}
	}

	/** One structure here, a section's or a moving one's: its bottom-level structure and where its vertices are. */
	private static final class Held {
		int copyBlock, structureBlock;
		long copyOffset, copyBytes, structureOffset, structureBytes;
		VulkanDevice.AccelerationStructure structure;
		/** Where its solid quads and those with holes are (the arena, or its copy), 0 for none; and its stained glass. */
		long meshAddress, tintAddress;
		/** The first vertex of its quads with holes at meshAddress, and the kind of each of its geometries, two bits each. */
		int holedFirst, kinds, quads;
	}

	/**
	 * What a structure is built from: quads already on the GPU where the geometry arena has them (none if
	 * {@code meshAddress} is 0), and quads to be copied there from ordinary memory; in the order solid, with holes,
	 * stained glass. When the solid quads and those with holes are not in the arena they are the first of the copy.
	 */
	private record Source(long meshAddress, int solidQuads, int holedQuads, int tintedQuads, long bytesAt, int bytes) {}

	/** One of the geometry arena's buffers, on memory allocated here and shared with OpenGL. */
	private static final class ArenaBlock {
		final VulkanDevice.SharedBuffer memory;
		final long address;
		GpuBuffer engine;
		int freedAtFrame;

		ArenaBlock(VulkanDevice.SharedBuffer memory, long address) {
			this.memory = memory;
			this.address = address;
		}
	}

	private final GfxDevice gfx;
	private final VulkanDevice vulkan;
	private final VkDevice device;
	/** The tracer's own copies: stained glass, and moving structures' meshes. */
	private final Slab vertices = new Slab(COPY_SLAB_BYTES,
		() -> buffer("traced light: slab", COPY_SLAB_BYTES, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, false));
	private final Slab structures = new Slab(SLAB_BYTES,
		() -> buffer("traced light: slab", SLAB_BYTES, VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false));
	private final StructureBook<Source, Held> sections = StructureBook.inPlace(FRAMES, TracedSun::free, this::destroy);
	private final StructureBook<Source, Held> moving = StructureBook.moving(FRAMES, TracedSun::free, this::destroy);
	/** The geometry arena's buffers made here, by the engine's buffer each is; and those closed, waiting for the GPU to finish with them. */
	private final IdentityHashMap<GpuBuffer, ArenaBlock> arenaBlocks = new IdentityHashMap<>();
	private final ArrayDeque<ArenaBlock> retiredBlocks = new ArrayDeque<>();
	private boolean arenaFallbackLogged, unsharedMeshLogged;

	private final VulkanDevice.Buffer staging, scratch, instances, indices, table, lights;
	private final long stagingAt, instancesAt, tableAt, lightsAt, scratchAddress, instancesAddress, indicesAddress;
	private final long instancesScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
	private final long tableScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * TABLE_ENTRY_BYTES);
	private final int indexedQuads;
	private final VulkanDevice.AccelerationStructure world;
	private final long worldScratchAddress;
	private final VulkanDevice.Buffer worldStorage, worldScratch;
	private final VkCommandBuffer[] commands, lateCommands;
	/** For each frame in flight: whether the GPU has done with its main work, and with its late rays (traceLate). */
	private final VulkanDevice.Fence[] fences = new VulkanDevice.Fence[FRAMES], lateFences = new VulkanDevice.Fence[FRAMES];
	private final boolean[] fenceInUse = new boolean[FRAMES], lateFenceInUse = new boolean[FRAMES];
	private final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
	private final Gl46Sharing.Semaphore glToVulkan, glToOpenGl;
	private final VulkanDevice.ComputePipeline pipeline;
	private final VulkanDevice.DescriptorSet set;
	private final VulkanDevice.Sampler sampler;
	private final List<VulkanDevice.Buffer> buffers = new ArrayList<>();
	private final List<GpuBuffer> handed = new ArrayList<>();

	// the entities and the block entities, each as bare corners in a structure of its own (Shapes)
	private final Shapes entities, blockEntities, parts;
	private VulkanDevice.Image atlasImage;
	private VulkanDevice.ImageView atlasView;
	private int width, height, paddedWidth, paddedHeight;
	private VulkanDevice.SharedImage raysImage, mirrorImage, lateImage;
	private VulkanDevice.ImageView raysView, mirrorView, lateView;
	private Gl46Sharing.Texture glRays, glMirror, glLate;
	private GpuTexture raysTexture, mirrorTexture, lateTexture;
	/** Whether this frame's top-level structure has been built and late rays may be sent through it (traceLate). */
	private boolean lateAllowed;
	private float lateTowardsX, lateTowardsY, lateTowardsZ;

	// the sun's maps (sunMaps): where they are traced to, shared with OpenGL, and where each frame's two views go
	private final VulkanDevice.SharedBuffer mapsMemory;
	private final GpuBuffer mapsBuffer;
	private final VulkanDevice.Buffer mapViews;
	private final long mapViewsAt;
	/** The two maps' views for this frame, given by sunMaps; null for no maps this frame. */
	private float[] mapsWanted;
	private float mapsDepthRange;

	private int frame;
	/** How many instances this frame's top-level structure has so far, while it is being put together. */
	private int placedCount;
	/** Time spent on the CPU in each part of a frame's work, in nanoseconds, since stats() was last asked. */
	private final long[] spent = new long[5];
	private int spentFrames;
	private long builtTotal;
	private boolean closed, tooManyLogged;

	/**
	 * @param pipelineCache where to keep the driver's compiled pipeline between runs, or null for nowhere
	 * @throws IllegalStateException when the machine cannot do it, saying why
	 * @throws LinkageError          when Vulkan or its binding is missing
	 */
	public static TracedSun create(GfxDevice gfx, Path pipelineCache) {
		VulkanDevice vulkan = VulkanDevice.create(pipelineCache);
		try {
			if (!vulkan.rayTracing())
				throw new IllegalStateException("the graphics card has no hardware ray tracing");
			return new TracedSun(gfx, vulkan);
		} catch (RuntimeException | Error e) {
			// (what was made before the failure goes with the device)
			vulkan.closeAfterFailedSetUp();
			throw e;
		}
	}

	private TracedSun(GfxDevice gfx, VulkanDevice vulkan) {
		this.gfx = gfx;
		this.vulkan = vulkan;
		this.device = vulkan.device();
		// The terrain's meshes are built from where they lie, in memory OpenGL draws from: the card must be able to share
		// such memory, and to build structures from the vertices as they are packed. Without either, nothing is traced.
		// (A refusal goes back through create, which lets the device go as a set-up that failed.)
		if (!vulkan.canShareBuffers(USE_ARENA))
			throw new IllegalStateException("the card cannot share the terrain's vertex memory between OpenGL and Vulkan for ray tracing");
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkFormatProperties format = VkFormatProperties.malloc(stack);
			vkGetPhysicalDeviceFormatProperties(vulkan.physical(), VERTEX_FORMAT, format);
			if ((format.bufferFeatures() & VK_FORMAT_FEATURE_ACCELERATION_STRUCTURE_VERTEX_BUFFER_BIT_KHR) == 0)
				throw new IllegalStateException("the card cannot build ray tracing structures from the terrain's packed vertex positions");
		}
		staging = buffer("traced light: staging", STAGING_BYTES, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		stagingAt = staging.mappedAddress();
		scratch = buffer("traced light: build scratch", SCRATCH_BYTES + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
		scratchAddress = scratch.deviceAddress() + 255 & ~255L;
		// A region for each frame that may be in the GPU's hands at once, in every buffer the CPU writes each frame. The CPU
		// runs up to three frames ahead of the GPU; with one region, a frame's numbers were overwritten by the next frame's
		// before the GPU had read them, and after half a minute the device was lost.
		long instanceBytes = (long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF * FRAMES;
		instances = buffer("traced light: instances", instanceBytes, USE_BUILD_INPUT, true);
		instancesAt = instances.mappedAddress();
		instancesAddress = instances.deviceAddress();
		long tableBytes = (long) MOST_INSTANCES * TABLE_ENTRY_BYTES * FRAMES;
		table = buffer("traced light: section table", tableBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		tableAt = table.mappedAddress();
		long lightBytes = (long) (MOST_LIGHTS + 1) * 16 * FRAMES;
		lights = buffer("traced light: lights", lightBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		lightsAt = lights.mappedAddress();

		// Every section's quads are indexed the same way (0 1 2, 0 2 3, then the next four), so one list of indices serves all.
		indexedQuads = 1 << 18;
		long indexBytes = (long) indexedQuads * 6 * Integer.BYTES;
		VulkanDevice.Buffer indexStage = buffer("traced light: index upload", indexBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		quadIndices(indexStage.mappedAddress(), indexedQuads);
		indices = buffer("traced light: indices", indexBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commandBuffer, indexStage.handle(), indices.handle(), VkBufferCopy.calloc(1, stack).size(indexBytes));
			}
		});
		// (the copy has been waited for: the upload is not needed again)
		buffers.remove(indexStage);
		indexStage.close();
		indicesAddress = indices.deviceAddress();

		try (MemoryStack stack = MemoryStack.stackPush()) {
			// the top-level structure: made once, large enough for the most sections there may be, and built again every frame
			VkAccelerationStructureGeometryKHR.Buffer geometry = worldGeometry(stack, 0);
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = worldBuild(stack, geometry);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_INSTANCES), sizes);
			worldStorage = buffer("traced light: top-level structure", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			worldScratch = buffer("traced light: top-level build scratch", sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
				false);
			worldScratchAddress = worldScratch.deviceAddress() + 255 & ~255L;
			world = vulkan.createAccelerationStructure("traced light: top-level structure", worldStorage, 0, sizes.accelerationStructureSize(), true);

			commands = vulkan.allocateCommandBuffers(FRAMES);
			lateCommands = vulkan.allocateCommandBuffers(FRAMES);
			for (int i = 0; i < FRAMES; i++) {
				fences[i] = vulkan.createFence("traced light: frame in flight " + i);
				lateFences[i] = vulkan.createFence("traced light: late rays in flight " + i);
			}
			toVulkan = vulkan.createSharedSemaphore("traced light: OpenGL to Vulkan");
			toOpenGl = vulkan.createSharedSemaphore("traced light: Vulkan to OpenGL");
			glToVulkan = Gl46Sharing.importSemaphore(toVulkan.windowsHandle());
			glToOpenGl = Gl46Sharing.importSemaphore(toOpenGl.windowsHandle());

			sampler = vulkan.createSampler(new SamplerDesc("traced light: atlas", false, SamplerDesc.Mips.NONE));

			VulkanDevice.DescriptorLayout layout = vulkan.descriptorLayout(BINDINGS.toArray(new DescriptorBinding[0]));
			ByteBuffer spirv = VulkanShaderCompiler.compileCompute("traced light", SHADER.replace("%DEBUG_MIRROR%", Boolean.getBoolean("aetheris.devMirrorDebug") ? "true" : "false"));
			try {
				pipeline = vulkan.computePipeline("traced light", spirv, layout, PUSH_BYTES);
			} finally {
				MemoryUtil.memFree(spirv);
			}
			set = vulkan.createDescriptorSet("traced light", layout);
			set.writeAccelerationStructure(0, world);
			set.writeBuffer(3, table);
			set.writeBuffer(4, lights);
			// The sun's maps: traced here into memory OpenGL reads (a buffer: bytes in order for both APIs, so that which
			// texel is which needs no agreeing on, as it would in a shared image), and the two views they are traced from.
			long mapBytes = (long) SUN_MAP_SIZE * SUN_MAP_SIZE * 2 * Float.BYTES;
			mapsMemory = vulkan.createSharedBuffer(new BufferDesc("traced light: the sun's maps", mapBytes, BufferUsage.GPU_ONLY, MemoryCategory.FRAME), USE_ARENA);
			try {
				mapsBuffer = Gl46Sharing.importEngineBuffer(gfx, "traced light: the sun's maps", mapsMemory.memoryHandle(), mapsMemory.memoryBytes(), mapBytes,
					MemoryCategory.FRAME, () -> {});
			} catch (RuntimeException e) {
				mapsMemory.close();
				throw e;
			}
			mapViews = buffer("traced light: the sun's maps' views", 2L * 64 * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
			mapViewsAt = mapViews.mappedAddress();
			set.writeBuffer(7, mapsMemory);
			set.writeBuffer(8, mapViews);
		}
		entities = new Shapes("entities'", MASK_ENTITIES, true);
		// (a block entity's faces are wound as the game draws them, outwards, as the terrain's are)
		blockEntities = new Shapes("block entities'", MASK_BLOCK_ENTITIES, false);
		// (what Flywheel turns and moves: closed models whose every face stops light, as an entity's do)
		parts = new Shapes("Flywheel's parts'", MASK_PARTS, true);
		// until the block atlas is given: one white texel, which has no holes
		ByteBuffer white = MemoryUtil.memAlloc(4);
		white.putInt(0, -1);
		setAtlas(white, 1, 1);
		MemoryUtil.memFree(white);
	}

	private VkAccelerationStructureGeometryKHR.Buffer worldGeometry(MemoryStack stack, int slot) {
		VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
			.geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
		geometry.geometry().instances().sType$Default().arrayOfPointers(false);
		geometry.geometry().instances().data().deviceAddress(instancesAddress + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
		return geometry;
	}

	private VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry) {
		return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
			.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
			.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
			.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
			.pGeometries(geometry)
			.geometryCount(1);
	}

	/**
	 * Shapes given as bare corners (setEntities, setBlockEntities): one bottom-level structure, built again whenever they
	 * are given anew, from a region of GPU memory for each frame in flight; placed where they were taken relative to where
	 * the camera is now, in a bit of the mask of their own. Rays that only ask whether the light is stopped meet them.
	 * Their vertices are positions and nothing more; how each quad looks, when it is given (terrain.ShapeLooks), is kept
	 * beside them and copied each frame into that frame's region of a buffer the ray shader reads by address, which their
	 * table entry gives: mirrored rays meet them by it (meet in the shader). Bounced light passes them by.
	 */
	private final class Shapes {
		final int mask;
		/** How each quad looks, as last given, until they are built: and whether any were given with them. */
		final long lookScratch = MemoryUtil.nmemAlloc((long) MOST_SHAPE_QUADS * ShapeLooks.BYTES);
		final VulkanDevice.Buffer looks;
		final long looksAt, looksAddress;
		boolean looksGiven, looksBuilt;
		/** Where this frame's rays find the looks (in this frame's region: shareLooks), 0 for none. */
		long looksThisFrame;
		/** The bit of the mask they were last given in, and the one they are built in: their own, or MASK_MIRRORED_ONLY. */
		int maskGiven, maskBuilt;
		/** Whether every face stops a ray whichever way it is wound, or only as the terrain's faces do (see the constructor). */
		final boolean twoSided;
		/** Their corners as last given, in ordinary memory, until they are built. */
		final long scratch = MemoryUtil.nmemAlloc((long) MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES);
		final VulkanDevice.Buffer vertices, storage, buildScratch;
		final VulkanDevice.AccelerationStructure structure;
		final long verticesAt, verticesAddress, buildScratchAddress, structureAddress;
		int quads, quadsBuilt;
		boolean changed;
		double anchorX, anchorY, anchorZ;

		/**
		 * @param twoSided whether every face stops every ray, whichever way it is wound. If not, rays that leave by the
		 *                 backs of faces (a lamp's, which start inside its own fitting) pass them, as they pass the
		 *                 terrain's: a lamp whose head a block entity renderer draws then still gives its light, where with
		 *                 every face counted its own head stopped all of it. Rays from the sun count every face either way.
		 */
		Shapes(String label, int mask, boolean twoSided) {
			this.mask = mask;
			this.twoSided = twoSided;
			long bytes = (long) MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES;
			vertices = buffer("traced light: " + label + " corners", bytes * FRAMES, USE_BUILD_INPUT, true);
			verticesAt = vertices.mappedAddress();
			verticesAddress = vertices.deviceAddress();
			looks = buffer("traced light: " + label + " looks", (long) MOST_SHAPE_QUADS * ShapeLooks.BYTES * FRAMES,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, true);
			looksAt = looks.mappedAddress();
			looksAddress = looks.deviceAddress();
			maskGiven = maskBuilt = mask;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = buildInfo(stack, geometry(stack, 0, MOST_SHAPE_QUADS));
				VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
				vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_SHAPE_QUADS * 2), sizes);
				storage = buffer("traced light: " + label + " structure", sizes.accelerationStructureSize(),
					VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
				buildScratch = buffer("traced light: " + label + " build scratch", sizes.buildScratchSize() + 256,
					VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
				buildScratchAddress = buildScratch.deviceAddress() + 255 & ~255L;
				structure = vulkan.createAccelerationStructure("traced light: " + label + " structure", storage, 0, sizes.accelerationStructureSize(), false);
				structureAddress = structure.address();
			}
		}

		private VkAccelerationStructureGeometryKHR.Buffer geometry(MemoryStack stack, int slot, int quadCount) {
			VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
				.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
				.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
			geometry.geometry().triangles().sType$Default()
				.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
				.vertexStride(SHAPE_VERTEX_BYTES)
				.maxVertex(Math.max(quadCount * 4 - 1, 0))
				.indexType(VK_INDEX_TYPE_UINT32);
			geometry.geometry().triangles().vertexData().deviceAddress(verticesAddress + (long) slot * MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES);
			geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
			return geometry;
		}

		private VkAccelerationStructureBuildGeometryInfoKHR.Buffer buildInfo(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry) {
			return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
				.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
				.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
				.pGeometries(geometry)
				.geometryCount(1);
		}

		void set(ByteBuffer corners, int quadCount, double x, double y, double z) {
			set(corners, null, quadCount, mask, x, y, z);
		}

		/**
		 * @param given how each quad looks (terrain.ShapeLooks), null for not known
		 * @param inMask the bit of the mask they are to be in: their own, or MASK_MIRRORED_ONLY to be seen in mirrors alone
		 */
		void set(ByteBuffer corners, ByteBuffer given, int quadCount, int inMask, double x, double y, double z) {
			quads = corners == null ? 0 : Math.min(Math.max(quadCount, 0), MOST_SHAPE_QUADS);
			if (quads > 0)
				MemoryUtil.memCopy(MemoryUtil.memAddress(corners), scratch, (long) quads * 4 * SHAPE_VERTEX_BYTES);
			looksGiven = given != null && quads > 0;
			if (looksGiven)
				MemoryUtil.memCopy(MemoryUtil.memAddress(given), lookScratch, (long) quads * ShapeLooks.BYTES);
			maskGiven = inMask;
			anchorX = x;
			anchorY = y;
			anchorZ = z;
			changed = true;
		}

		/** Builds the structure again from what was last given, if they have been given anew since it was last built. */
		void build(VkCommandBuffer commandBuffer, MemoryStack stack, int slot) {
			if (!changed)
				return;
			changed = false;
			quadsBuilt = quads;
			looksBuilt = looksGiven;
			maskBuilt = maskGiven;
			if (quads == 0)
				return;
			MemoryUtil.memCopy(scratch, verticesAt + (long) slot * MOST_SHAPE_QUADS * 4 * SHAPE_VERTEX_BYTES, (long) quads * 4 * SHAPE_VERTEX_BYTES);
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = buildInfo(stack, geometry(stack, slot, quads));
			build.get(0).dstAccelerationStructure(structure.handle());
			build.get(0).scratchData().deviceAddress(buildScratchAddress);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(quads * 2);
			vkCmdBuildAccelerationStructuresKHR(commandBuffer, build, stack.pointers(range.address()));
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
				null, null);
		}

		/**
		 * Copies how the quads built look into this frame's region, where this frame's rays read it: every frame, not only
		 * when they are given anew, because a region is written again only once the frame that last used it is done, and
		 * looks left standing in one region would be overwritten while a later frame still read them. A few hundred
		 * kilobytes at the very most (60,000 quads of eight bytes).
		 */
		void shareLooks(int slot) {
			looksThisFrame = 0;
			if (quadsBuilt == 0 || !looksBuilt)
				return;
			long region = (long) slot * MOST_SHAPE_QUADS * ShapeLooks.BYTES;
			MemoryUtil.memCopy(lookScratch, looksAt + region, (long) quadsBuilt * ShapeLooks.BYTES);
			looksThisFrame = looksAddress + region;
		}

		/**
		 * Puts them in this frame's top-level structure as instance {@code count}, with their entry in the table beside
		 * them: marked as shapes (SHAPE_ENTRY), and where this frame's rays find how they look (0 where that is not known).
		 * Rays that ask only whether the light is stopped never read it: their geometry is opaque and never asked about.
		 *
		 * @return whether they were put there
		 */
		boolean place(VkAccelerationStructureInstanceKHR.Buffer placed, int count, double cameraX, double cameraY, double cameraZ) {
			if (quadsBuilt == 0 || count >= MOST_INSTANCES)
				return false;
			shapeEntry(tableScratch + (long) count * TABLE_ENTRY_BYTES, looksThisFrame);
			VkAccelerationStructureInstanceKHR instance = placed.get(count);
			MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
			instance.transform()
				.matrix(0, 1).matrix(3, (float) (anchorX - cameraX))
				.matrix(5, 1).matrix(7, (float) (anchorY - cameraY))
				.matrix(10, 1).matrix(11, (float) (anchorZ - cameraZ));
			instance.instanceCustomIndex(count).mask(maskBuilt).flags(twoSided ? VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR : 0).accelerationStructureReference(structureAddress);
			return true;
		}

		void close() {
			// (the buffers are closed with the rest of the tracer's)
			structure.close();
			MemoryUtil.nmemFree(scratch);
			MemoryUtil.nmemFree(lookScratch);
		}
	}

	@Override
	public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			entities.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setBlockEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			blockEntities.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			parts.set(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, boolean castShadows, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			entities.set(corners, looks, quadCount, castShadows ? MASK_ENTITIES : MASK_MIRRORED_ONLY, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setBlockEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			blockEntities.set(corners, looks, quadCount, MASK_BLOCK_ENTITIES, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setParts(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (!closed)
			parts.set(corners, looks, quadCount, MASK_PARTS, anchorX, anchorY, anchorZ);
	}

	@Override
	public void setAtlas(ByteBuffer pixels, int atlasWidth, int atlasHeight) {
		if (closed)
			return;
		long bytes = (long) atlasWidth * atlasHeight * 4;
		waitForAll();
		VulkanDevice.Buffer stage = buffer("traced light: atlas upload", bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), stage.mappedAddress(), bytes);
		VulkanDevice.Image image = vulkan.createImage("traced light: atlas", atlasWidth, atlasHeight, VK_FORMAT_R8G8B8A8_UNORM,
			VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, MemoryCategory.TEXTURE);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack inner = MemoryStack.stackPush()) {
				VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, inner).sType$Default()
					.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(image.handle());
				barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
				VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, inner);
				region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
				region.imageExtent().set(atlasWidth, atlasHeight, 1);
				vkCmdCopyBufferToImage(commandBuffer, stage.handle(), image.handle(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
				barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
					.newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, barrier);
			}
		});
		VulkanDevice.ImageView view = vulkan.createImageView("traced light: atlas", image);
		set.writeSampledImage(2, view, sampler);
		destroyAtlas();
		atlasImage = image;
		atlasView = view;
		buffers.remove(stage);
		stage.close();
	}

	private void destroyAtlas() {
		if (atlasImage == null)
			return;
		atlasView.close();
		atlasImage.close();
		atlasImage = null;
	}

	@Override
	public GeometryArena.BufferSource meshBuffers() {
		return this::arenaBuffer;
	}

	/**
	 * A buffer for the geometry arena: memory allocated here, exported, and imported by OpenGL as one of the engine's
	 * own buffers. Should that fail, the device's own buffer, which OpenGL draws from as well but rays do not see: the
	 * sections in it cast nothing, which is said once in the log, and nothing else is the worse.
	 */
	private GpuBuffer arenaBuffer(String label, long bytes) {
		if (!closed) {
			try {
				VulkanDevice.SharedBuffer memory = vulkan.createSharedBuffer(new BufferDesc("traced light: " + label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH),
					USE_ARENA);
				ArenaBlock block = new ArenaBlock(memory, memory.deviceAddress());
				try {
					block.engine = Gl46Sharing.importEngineBuffer(gfx, label, memory.memoryHandle(), memory.memoryBytes(), bytes, MemoryCategory.MESH,
						() -> arenaBufferClosed(block));
				} catch (RuntimeException e) {
					destroyBlock(block);
					throw e;
				}
				arenaBlocks.put(block.engine, block);
				return block.engine;
			} catch (RuntimeException e) {
				if (!arenaFallbackLogged) {
					arenaFallbackLogged = true;
					LOGGER.warn("Traced shadows: a terrain buffer could not be shared with Vulkan; the sections in it cast no traced shadow. Logged once.", e);
				}
			}
		}
		return gfx.createBuffer(new BufferDesc(label, bytes, BufferUsage.GPU_ONLY, MemoryCategory.MESH));
	}

	/**
	 * OpenGL has let go of one of the arena's buffers. Its memory is freed when no frame still in the GPU's hands can be
	 * reading it: at once if there is none, else as many frames on as there may be frames in flight. (OpenGL's own use
	 * of it, in what it has been asked to draw, keeps OpenGL's share of the memory alive until it is done.)
	 */
	private void arenaBufferClosed(ArenaBlock block) {
		arenaBlocks.remove(block.engine);
		if (closed)
			return;
		if (noFrameInFlight()) {
			destroyBlock(block);
		} else {
			block.freedAtFrame = frame;
			retiredBlocks.add(block);
		}
	}

	private boolean noFrameInFlight() {
		for (int i = 0; i < FRAMES; i++)
			if (fenceInUse[i] && vkGetFenceStatus(device, fences[i].handle()) != VK_SUCCESS
				|| lateFenceInUse[i] && vkGetFenceStatus(device, lateFences[i].handle()) != VK_SUCCESS)
				return false;
		return true;
	}

	/** Lets go of an arena buffer's memory on the Vulkan side, and of its Windows handle (VulkanDevice.createSharedBuffer). */
	private static void destroyBlock(ArenaBlock block) {
		block.memory.close();
	}

	/** Whether a blended quad colours light: not water, which is dealt with by itself, nor a portal. */
	static boolean tints(long first) {
		return (MemoryUtil.memGetByte(first + 19) & (TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_RIFT)) == 0;
	}

	/** How many of these blended quads colour light. */
	static int tintedQuads(long from, int quads) {
		int tinted = 0;
		for (int quad = 0; quad < quads; quad++)
			if (tints(from + (long) quad * 4 * VERTEX_BYTES))
				tinted++;
		return tinted;
	}

	/** Copies those of these blended quads that colour light to {@code to}, as they are. */
	static void copyTinted(long from, int quads, long to) {
		for (int quad = 0; quad < quads; quad++) {
			long first = from + (long) quad * 4 * VERTEX_BYTES;
			if (tints(first)) {
				MemoryUtil.memCopy(first, to, 4L * VERTEX_BYTES);
				to += 4L * VERTEX_BYTES;
			}
		}
	}

	@Override
	public void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount) {
		if (closed)
			return;
		// The section's solid quads and those with holes are read where the arena has them. (Clear glass that joins up
		// with more of the same, which casts no frame lines, is among those with holes, and rays pass it there: see the
		// shader.) What is there is not changed until the section is stored again or released, and the renderer tells
		// of either before anything else can be put in its place.
		long meshAddress = 0;
		int solid = solidVertices / 4, holed = holedVertices / 4;
		ArenaBlock block = meshBuffer == null ? null : arenaBlocks.get(meshBuffer);
		if (block != null && solid + holed > 0) {
			meshAddress = block.address + meshOffset;
		} else {
			if (meshBuffer != null && solid + holed > 0 && !unsharedMeshLogged) {
				unsharedMeshLogged = true;
				LOGGER.warn("Traced shadows: a section's mesh is in a buffer not shared with Vulkan; it casts no traced shadow. Logged once.");
			}
			solid = holed = 0;
		}
		// Its stained glass is copied: the blended meshes are put in a new order as the camera moves.
		long blendedFrom = blended == null ? 0 : MemoryUtil.memAddress0(blended);
		int blendedQuads = blended == null ? 0 : blendedCount / 4, tinted = tintedQuads(blendedFrom, blendedQuads);
		int quads = solid + holed + tinted;
		if (quads == 0 || quads > indexedQuads) {
			sections.release(section);
			return;
		}
		int bytes = tinted * 4 * VERTEX_BYTES;
		long bytesAt = bytes == 0 ? 0 : MemoryUtil.nmemAlloc(bytes);
		copyTinted(blendedFrom, blendedQuads, bytesAt);
		sections.store(section, new Source(meshAddress, solid, holed, tinted, bytesAt, bytes));
	}

	@Override
	public void sectionReleased(long section) {
		sections.release(section);
	}

	@Override
	public void structureStored(long structure, ByteBuffer mesh, int vertexCount, ByteBuffer blended, int blendedCount) {
		if (closed)
			return;
		long from = mesh == null ? 0 : MemoryUtil.memAddress0(mesh);
		int given = mesh == null ? 0 : vertexCount / 4, holed = holedQuads(from, given);
		long blendedFrom = blended == null ? 0 : MemoryUtil.memAddress0(blended);
		int blendedQuads = blended == null ? 0 : blendedCount / 4, tinted = tintedQuads(blendedFrom, blendedQuads);
		int quads = given + tinted;
		if (quads == 0 || quads > indexedQuads) {
			moving.release(structure);
			return;
		}
		// copied as they are: the quads with no holes first, then those with, then the stained glass
		int bytes = quads * 4 * VERTEX_BYTES;
		long bytesAt = MemoryUtil.nmemAlloc(bytes);
		copyTinted(blendedFrom, blendedQuads, copyHoledLast(from, given, bytesAt));
		moving.store(structure, new Source(0, given - holed, holed, tinted, bytesAt, bytes));
	}

	/** How many of these quads have holes (mesh.TerrainVertex.FLAG_CUTOUT on their first vertex). */
	static int holedQuads(long from, int quads) {
		int holed = 0;
		for (int quad = 0; quad < quads; quad++)
			if ((MemoryUtil.memGetByte(from + (long) quad * 4 * VERTEX_BYTES + 19) & TerrainVertex.FLAG_CUTOUT) != 0)
				holed++;
		return holed;
	}

	/**
	 * Copies these quads to {@code to} as they are, those with no holes first and then those with, each run in the order
	 * given: the order a structure's two geometries are built in.
	 *
	 * @return where the copy ends
	 */
	static long copyHoledLast(long from, int quads, long to) {
		for (int pass = 0; pass < 2; pass++)
			for (int quad = 0; quad < quads; quad++) {
				long first = from + (long) quad * 4 * VERTEX_BYTES;
				if (((MemoryUtil.memGetByte(first + 19) & TerrainVertex.FLAG_CUTOUT) != 0) == (pass == 1)) {
					MemoryUtil.memCopy(first, to, 4L * VERTEX_BYTES);
					to += 4L * VERTEX_BYTES;
				}
			}
		return to;
	}

	@Override
	public void structurePlaced(long structure, float[] rotation, double x, double y, double z) {
		if (!closed)
			moving.place(structure, new StructureBook.Placement(rotation, x, y, z));
	}

	@Override
	public void structureReleased(long structure) {
		if (!closed)
			moving.release(structure);
	}

	/** A structure that no frame in the GPU's hands can be using any more (terrain.StructureBook says when). */
	private void destroy(Held old) {
		if (old.structure != null) {
			old.structure.close();
			structures.free(old.structureBlock, old.structureOffset, old.structureBytes);
		}
		if (old.copyBytes > 0)
			vertices.free(old.copyBlock, old.copyOffset, old.copyBytes);
	}

	@Override
	public GpuTexture depthImage(int wantedWidth, int wantedHeight) {
		if (closed || wantedWidth <= 0 || wantedHeight <= 0)
			return null;
		if (wantedWidth != width || wantedHeight != height) {
			releaseImages();
			width = wantedWidth;
			height = wantedHeight;
			// The images are made a whole number of 256 pixels each way. The two APIs lay an image's memory out in tiles in
			// different orders, and what one stores at a pixel the other finds at some pixel: but only among whole tiles.
			// In the part-tiles along the last rows of an image that was the frame's own size, some pixels one API wrote
			// were ones the other never visited, and the picture had a row of pale rectangles along its top.
			paddedWidth = width + 255 & ~255;
			paddedHeight = height + 255 & ~255;
			// one image, read and written by both: the rays' starts go in, the answers come back in their places
			raysImage = vulkan.createSharedColourImage("traced light: rays", paddedWidth, paddedHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
			// (the fill leaves the image in the layout in which it changes hands)
			vulkan.fill(raysImage, 0, 0, 0, 0, null, null);
			raysView = vulkan.createImageView("traced light: rays", raysImage);
			// and a second, made exactly as the first is, for the mirrored rays
			mirrorImage = vulkan.createSharedColourImage("traced light: mirrored rays", paddedWidth, paddedHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
			vulkan.fill(mirrorImage, 0, 0, 0, 0, null, null);
			mirrorView = vulkan.createImageView("traced light: mirrored rays", mirrorImage);
			// and a third, for the late rays (traceLate)
			lateImage = vulkan.createSharedColourImage("traced light: late rays", paddedWidth, paddedHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
			vulkan.fill(lateImage, 0, 0, 0, 0, null, null);
			lateView = vulkan.createImageView("traced light: late rays", lateImage);
			set.writeStorageImage(1, raysView);
			set.writeStorageImage(5, mirrorView);
			set.writeStorageImage(6, lateView);
			// 0x8814 is GL_RGBA32F: the same format as OpenGL names it
			glRays = Gl46Sharing.importColourTexture(raysImage.memoryHandle(), raysImage.memoryBytes(), raysImage.dedicated(), paddedWidth, paddedHeight, 0x8814);
			raysTexture = gfx.importTexture("traced light: rays", glRays.id());
			glMirror = Gl46Sharing.importColourTexture(mirrorImage.memoryHandle(), mirrorImage.memoryBytes(), mirrorImage.dedicated(), paddedWidth, paddedHeight, 0x8814);
			mirrorTexture = gfx.importTexture("traced light: mirrored rays", glMirror.id());
			glLate = Gl46Sharing.importColourTexture(lateImage.memoryHandle(), lateImage.memoryBytes(), lateImage.dedicated(), paddedWidth, paddedHeight, 0x8814);
			lateTexture = gfx.importTexture("traced light: late rays", glLate.id());
		}
		return raysTexture;
	}

	@Override
	public GpuTexture mirrorImage() {
		return closed ? null : mirrorTexture;
	}

	private void releaseImages() {
		if (raysImage == null)
			return;
		waitForAll();
		glRays.close();
		glMirror.close();
		glLate.close();
		raysView.close();
		mirrorView.close();
		lateView.close();
		raysImage.close();
		mirrorImage.close();
		lateImage.close();
		raysImage = mirrorImage = lateImage = null;
		raysTexture = mirrorTexture = lateTexture = null;
		width = height = 0;
	}

	private void waitForAll() {
		// (while closing, an error here is not raised: a device that has been lost must still be let go of)
		int waited = vkQueueWaitIdle(vulkan.queue());
		if (!closed)
			check(waited, "waiting for the GPU");
		for (int i = 0; i < FRAMES; i++)
			fenceInUse[i] = lateFenceInUse[i] = false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer all = stack.mallocLong(FRAMES * 2);
			for (int i = 0; i < FRAMES; i++) {
				all.put(i, fences[i].handle());
				all.put(FRAMES + i, lateFences[i].handle());
			}
			int reset = vkResetFences(device, all);
			if (!closed)
				check(reset, "resetting fences");
		}
	}

	@Override
	public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY, float cameraFractionZ,
		float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount, float[] mirrorLight) {
		if (closed || raysImage == null)
			return null;
		frame++;
		int slot = frame % FRAMES;
		long t0 = System.nanoTime();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (fenceInUse[slot]) {
				check(vkWaitForFences(device, stack.longs(fences[slot].handle()), true, 2_000_000_000L), "waiting for an earlier frame");
				check(vkResetFences(device, stack.longs(fences[slot].handle())), "resetting a fence");
				fenceInUse[slot] = false;
			}
			// (and for that frame's late rays, which read the same structures and the same region of the table)
			if (lateFenceInUse[slot]) {
				check(vkWaitForFences(device, stack.longs(lateFences[slot].handle()), true, 2_000_000_000L), "waiting for an earlier frame's late rays");
				check(vkResetFences(device, stack.longs(lateFences[slot].handle())), "resetting a fence");
				lateFenceInUse[slot] = false;
			}
			lateAllowed = false;
			// what was let go three frames ago is in no frame the GPU still has
			sections.frame(frame);
			moving.frame(frame);
			while (!retiredBlocks.isEmpty() && frame - retiredBlocks.peekFirst().freedAtFrame >= FRAMES)
				destroyBlock(retiredBlocks.pollFirst());

			long t1 = System.nanoTime();
			VkCommandBuffer commandBuffer = commands[slot];
			check(vkResetCommandBuffer(commandBuffer, 0), "resetting a command buffer");
			check(vkBeginCommandBuffer(commandBuffer, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning a command buffer");
			// Nothing of this frame's may begin until everything of the last frame's has finished: the top-level structure,
			// the scratch memory and the slabs are written again by this frame.
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT),
				null, null);
			boolean fromArena = build(commandBuffer, slot);
			entities.build(commandBuffer, stack, slot);
			blockEntities.build(commandBuffer, stack, slot);
			parts.build(commandBuffer, stack, slot);
			// (and how they look, where this frame's mirrored rays read it)
			entities.shareLooks(slot);
			blockEntities.shareLooks(slot);
			parts.shareLooks(slot);

			long t2 = System.nanoTime();
			// the top-level structure: every section that has a structure, placed relative to the camera, and every moving
			// structure that has been placed; and beside them, for each, where its vertices are, for a ray that needs to
			// know what it has met
			placedCount = 0;
			// (Written in ordinary memory and copied over in one go: written field by field into the memory the GPU reads,
			// four thousand of these took 1.6 ms.)
			VkAccelerationStructureInstanceKHR.Buffer placed = VkAccelerationStructureInstanceKHR.create(instancesScratch, MOST_INSTANCES);
			sections.forEachShown((section, one, unplaced) -> {
				VkAccelerationStructureInstanceKHR instance = place(placed, one);
				if (instance != null)
					placeSection(instance.transform().address(), section, cameraBlockX, cameraBlockY, cameraBlockZ, cameraFractionX, cameraFractionY, cameraFractionZ);
			});
			moving.forEachShown((structure, one, where) -> {
				VkAccelerationStructureInstanceKHR instance = place(placed, one);
				if (instance != null)
					placeMoving(instance.transform().address(), where, cameraX, cameraY, cameraZ);
			});
			int count = placedCount;
			// the entities, the block entities and Flywheel's parts, placed where they were taken relative to where the camera is now
			if (entities.place(placed, count, cameraX, cameraY, cameraZ))
				count++;
			if (blockEntities.place(placed, count, cameraX, cameraY, cameraZ))
				count++;
			if (parts.place(placed, count, cameraX, cameraY, cameraZ))
				count++;
			MemoryUtil.memCopy(instancesScratch, instancesAt + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF,
				(long) count * VkAccelerationStructureInstanceKHR.SIZEOF);
			MemoryUtil.memCopy(tableScratch, tableAt + (long) slot * MOST_INSTANCES * TABLE_ENTRY_BYTES, (long) count * TABLE_ENTRY_BYTES);
			int lit = Math.min(lightCount, MOST_LIGHTS);
			long lightsTo = lightsAt + (long) slot * (MOST_LIGHTS + 1) * 16;
			for (int i = 0; i < lit * 4; i++)
				MemoryUtil.memPutFloat(lightsTo + i * 4L, lightPlaces[i]);
			boolean tracing = count > 0;
			// A frame that builds a section's structure reads the arena, which OpenGL writes: it waits for OpenGL as a frame
			// that traces does, so that it finds there what OpenGL wrote, and OpenGL waits for it before writing there
			// again. (One that builds a section has that section to place, so traces too; this says it outright.)
			boolean handOver = tracing || fromArena;
			long t3 = System.nanoTime();
			if (tracing) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild = worldBuild(stack, worldGeometry(stack, slot));
				worldBuild.get(0).dstAccelerationStructure(world.handle());
				worldBuild.get(0).scratchData().deviceAddress(worldScratchAddress);
				VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(count);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, worldBuild, stack.pointers(range.address()));
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
					null, null);
				ByteBuffer push = stack.malloc(PUSH_BYTES);
				push.putFloat(0, towardsLightX).putFloat(4, towardsLightY).putFloat(8, towardsLightZ).putFloat(12, frame & 255);
				push.putInt(16, slot * MOST_INSTANCES).putInt(20, slot * (MOST_LIGHTS + 1)).putInt(24, lit).putInt(28, mirrorLight != null ? (int) mirrorLight[10] : 0);
				for (int i = 0; i < 9; i++)
					push.putFloat(32 + (i / 3) * 16 + (i % 3) * 4, mirrorLight != null ? mirrorLight[i] : 0);
				push.putFloat(44, mirrorLight != null ? mirrorLight[9] : 0).putFloat(60, 0).putFloat(76, 0);
				vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
				vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
				vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
				// The sun's maps, when they were asked for: a ray from each texel of each, from the map's sunward side away
				// from the sun, and how far it went before it met something, as the map's depth (sunMaps).
				if (mapsWanted != null) {
					long viewsTo = mapViewsAt + (long) slot * 2 * 64;
					for (int i = 0; i < 32; i++)
						MemoryUtil.memPutFloat(viewsTo + i * 4L, mapsWanted[i]);
					push.putInt(20, slot * 2).putInt(24, SUN_MAP_SIZE).putInt(28, MODE_MAPS).putFloat(32, mapsDepthRange);
					vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
					vkCmdDispatch(commandBuffer, SUN_MAP_SIZE / 8, SUN_MAP_SIZE * 2 / 8, 1);
				}
				lateAllowed = true;
				lateTowardsX = towardsLightX;
				lateTowardsY = towardsLightY;
				lateTowardsZ = towardsLightZ;
			}
			mapsWanted = null;
			check(vkEndCommandBuffer(commandBuffer), "ending a command buffer");

			VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commandBuffer));
			if (handOver) {
				// OpenGL says it has finished storing the rays' starts, and writing the meshes the arena holds; Vulkan starts
				// when the GPU has; and says when it is done
				glToVulkan.signal(glRays, glMirror, handedBuffers());
				submit.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(toVulkan.semaphore()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
					.pSignalSemaphores(stack.longs(toOpenGl.semaphore()));
			}
			check(vkQueueSubmit(vulkan.queue(), submit, fences[slot].handle()), "submitting the frame's rays");
			fenceInUse[slot] = true;
			long t4 = System.nanoTime();
			if (handOver)
				glToOpenGl.waitFor(glRays, glMirror, handedBuffers());
			long t5 = System.nanoTime();
			spent[0] += t1 - t0;
			spent[1] += t2 - t1;
			spent[2] += t3 - t2;
			spent[3] += t4 - t3;
			spent[4] += t5 - t4;
			spentFrames++;
			return tracing ? raysTexture : null;
		}
	}

	/** The buffers that change hands between the APIs with each frame's work: the arena's, and the sun's maps. */
	private List<GpuBuffer> handedBuffers() {
		handed.clear();
		handed.addAll(arenaBlocks.keySet());
		handed.add(mapsBuffer);
		return handed;
	}

	@Override
	public GpuBuffer sunMaps(float[] fromMaps, float depthRange) {
		if (closed)
			return null;
		mapsWanted = fromMaps;
		mapsDepthRange = depthRange;
		return mapsBuffer;
	}

	@Override
	public GpuTexture lateImage() {
		return closed ? null : lateTexture;
	}

	@Override
	public GpuTexture traceLate() {
		if (closed || !lateAllowed || lateImage == null)
			return null;
		lateAllowed = false;
		int slot = frame % FRAMES;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkCommandBuffer commandBuffer = lateCommands[slot];
			check(vkResetCommandBuffer(commandBuffer, 0), "resetting a command buffer");
			check(vkBeginCommandBuffer(commandBuffer, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning a command buffer");
			// (after everything of this frame's main work: the top-level structure it built is what these rays go through)
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_WRITE_BIT)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT),
				null, null);
			ByteBuffer push = stack.calloc(PUSH_BYTES);
			push.putFloat(0, lateTowardsX).putFloat(4, lateTowardsY).putFloat(8, lateTowardsZ).putFloat(12, frame & 255);
			push.putInt(16, slot * MOST_INSTANCES).putInt(28, MODE_LATE);
			vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
			vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
			vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
			vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
			check(vkEndCommandBuffer(commandBuffer), "ending a command buffer");
			// OpenGL has stored the late rays' starts; Vulkan answers in the same image and hands it back
			glToVulkan.signal(glLate);
			VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commandBuffer)).waitSemaphoreCount(1)
				.pWaitSemaphores(stack.longs(toVulkan.semaphore())).pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
				.pSignalSemaphores(stack.longs(toOpenGl.semaphore()));
			check(vkQueueSubmit(vulkan.queue(), submit, lateFences[slot].handle()), "submitting the late rays");
			lateFenceInUse[slot] = true;
			glToOpenGl.waitFor(glLate);
			return lateTexture;
		}
	}

	/**
	 * The next instance of this frame's top-level structure, given to a structure, with its entry in the table beside it
	 * written; null, said once in the log, when there is no room for more.
	 */
	private VkAccelerationStructureInstanceKHR place(VkAccelerationStructureInstanceKHR.Buffer placed, Held one) {
		if (placedCount == MOST_INSTANCES) {
			if (!tooManyLogged) {
				tooManyLogged = true;
				LOGGER.warn("Traced shadows: more than {} sections and moving structures have geometry; the rest cast no traced shadow. Logged once.", MOST_INSTANCES);
			}
			return null;
		}
		tableEntry(tableScratch + (long) placedCount * TABLE_ENTRY_BYTES, one.meshAddress, one.holedFirst, one.kinds, one.tintAddress);
		VkAccelerationStructureInstanceKHR instance = placed.get(placedCount);
		MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
		instance.instanceCustomIndex(placedCount).mask(MASK_TERRAIN).flags(0).accelerationStructureReference(one.structure.address());
		placedCount++;
		return instance;
	}

	/**
	 * A structure's entry in the table the ray shader reads (its Table, two uvec4 a structure): where its solid quads and
	 * those with holes are, the first vertex of those with holes there, the kind of each of its geometries, and where its
	 * stained glass is.
	 */
	static void tableEntry(long at, long meshAddress, int holedFirst, int kinds, long tintAddress) {
		MemoryUtil.memPutLong(at, meshAddress);
		MemoryUtil.memPutInt(at + 8, holedFirst);
		MemoryUtil.memPutInt(at + 12, kinds);
		MemoryUtil.memPutLong(at + 16, tintAddress);
		MemoryUtil.memPutLong(at + 24, 0);
	}

	/**
	 * A set of shapes' entry in the table (Shapes.place): where this frame's rays find how its quads look (0 for not
	 * known), in the place a structure has its vertices' address, and SHAPE_ENTRY where a structure has its kinds; the rest
	 * nothing.
	 */
	static void shapeEntry(long at, long looksAddress) {
		tableEntry(at, looksAddress, 0, SHAPE_ENTRY, 0);
	}

	/**
	 * The kind of each geometry a structure is built with, two bits each, the first geometry's lowest: solid, with holes
	 * and stained glass in that order, those it has none of left out (so the geometries' numbers close up).
	 */
	static int kinds(int solidQuads, int holedQuads, int tintedQuads) {
		int[] quadsOf = {solidQuads, holedQuads, tintedQuads};
		int kinds = 0, parts = 0;
		for (int kind = KIND_SOLID; kind <= KIND_TINTS; kind++)
			if (quadsOf[kind] > 0)
				kinds |= kind << 2 * parts++;
		return kinds;
	}

	/**
	 * Where a section's structure is this frame, as an instance's transform (VkTransformMatrixKHR: three rows of four
	 * floats, at {@code matrix}): a packed position (0 to 1 over -2 to 18 blocks of its section, as the structure reads
	 * it) goes to where that place is relative to the camera. Writes only what is not 0; the rest must be 0 already.
	 */
	static void placeSection(long matrix, long section, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY,
		float cameraFractionZ) {
		float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
		MemoryUtil.memPutFloat(matrix, scale);
		MemoryUtil.memPutFloat(matrix + 3 * 4, SectionKey.x(section) * 16 - cameraBlockX + TerrainVertex.POSITION_MIN - cameraFractionX);
		MemoryUtil.memPutFloat(matrix + 5 * 4, scale);
		MemoryUtil.memPutFloat(matrix + 7 * 4, SectionKey.y(section) * 16 - cameraBlockY + TerrainVertex.POSITION_MIN - cameraFractionY);
		MemoryUtil.memPutFloat(matrix + 10 * 4, scale);
		MemoryUtil.memPutFloat(matrix + 11 * 4, SectionKey.z(section) * 16 - cameraBlockZ + TerrainVertex.POSITION_MIN - cameraFractionZ);
	}

	/**
	 * Where a moving structure is this frame, as an instance's transform (see {@link #placeSection}). Its vertex at local
	 * place p (in blocks: the scale times its packed position, plus the least a position can be) is at rotation times p
	 * plus where it was placed, which is taken relative to the camera here.
	 */
	static void placeMoving(long matrix, StructureBook.Placement where, double cameraX, double cameraY, double cameraZ) {
		float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
		float[] rotation = where.rotation();
		double[] origin = {where.x() - cameraX, where.y() - cameraY, where.z() - cameraZ};
		for (int row = 0; row < 3; row++) {
			for (int column = 0; column < 3; column++)
				MemoryUtil.memPutFloat(matrix + (row * 4 + column) * 4L, rotation[row * 3 + column] * scale);
			MemoryUtil.memPutFloat(matrix + (row * 4 + 3) * 4L,
				(float) (origin[row] + TerrainVertex.POSITION_MIN * (rotation[row * 3] + rotation[row * 3 + 1] + rotation[row * 3 + 2])));
		}
	}

	/**
	 * Indices for quads of four vertices each, as every structure here is built with them: quad q's two triangles are its
	 * corners 0 1 2 and 0 2 3 (the ray shader works out a triangle's corners the same way).
	 */
	static void quadIndices(long at, int quads) {
		for (int quad = 0; quad < quads; quad++) {
			long to = at + quad * 24L;
			int first = quad * 4;
			MemoryUtil.memPutInt(to, first);
			MemoryUtil.memPutInt(to + 4, first + 1);
			MemoryUtil.memPutInt(to + 8, first + 2);
			MemoryUtil.memPutInt(to + 12, first);
			MemoryUtil.memPutInt(to + 16, first + 2);
			MemoryUtil.memPutInt(to + 20, first + 3);
		}
	}

	/**
	 * Builds the structures waiting, sections' first and then moving ones', as many as this frame has room for; what is
	 * to be copied (stained glass, moving structures' meshes) goes to the GPU first.
	 *
	 * @return whether any was built from the geometry arena's memory
	 */
	private boolean build(VkCommandBuffer commandBuffer, int slot) {
		if (sections.nextPending() == null && moving.nextPending() == null)
			return false;
		long stagingSlot = STAGING_BYTES / FRAMES, stagingFrom = slot * stagingSlot;
		int most = MOST_BUILDS_A_FRAME;
		// (three geometries a structure at most: its solid quads, those with holes, and its stained glass)
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(most * 3);
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds = VkAccelerationStructureBuildGeometryInfoKHR.calloc(most);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(most * 3);
		PointerBuffer rangePointers = MemoryUtil.memAllocPointer(most);
		boolean fromArena = false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			long staged = 0, scratched = 0;
			int count = 0;
			building:
			for (StructureBook<Source, Held> book : List.of(sections, moving)) {
				StructureBook.Pending<Source> next;
				while (count < most && (next = book.nextPending()) != null) {
					Source source = next.payload();
					if (staged + source.bytes() > stagingSlot)
						break building;
					try (MemoryStack each = stack.push()) {
						// The solid quads and those with holes share their vertices (the arena's, or the start of the copy),
						// those with holes beginning after the solid ones; the stained glass has its own, in the copy.
						int meshQuads = source.solidQuads() + source.holedQuads(), parts = 0;
						int[] quadsOf = {source.solidQuads(), source.holedQuads(), source.tintedQuads()}, primitives = new int[3];
						boolean[] ofTints = new boolean[3];
						for (int kind = KIND_SOLID; kind <= KIND_TINTS; kind++) {
							int quads = quadsOf[kind];
							if (quads == 0)
								continue;
							VkAccelerationStructureGeometryKHR geometry = geometries.get(count * 3 + parts).sType$Default()
								.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
								// (a quad that colours the light must be asked about once, not twice)
								.flags(kind == KIND_SOLID ? VK_GEOMETRY_OPAQUE_BIT_KHR : VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
							geometry.geometry().triangles().sType$Default()
								.vertexFormat(VERTEX_FORMAT)
								.vertexStride(VERTEX_BYTES)
								.maxVertex((kind == KIND_TINTS ? quads : meshQuads) * 4 - 1)
								.indexType(VK_INDEX_TYPE_UINT32);
							geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
							ranges.get(count * 3 + parts).primitiveCount(quads * 2).primitiveOffset(0).firstVertex(kind == KIND_HOLED ? source.solidQuads() * 4 : 0)
								.transformOffset(0);
							primitives[parts] = quads * 2;
							ofTints[parts] = kind == KIND_TINTS;
							parts++;
						}
						VkAccelerationStructureBuildGeometryInfoKHR build = builds.get(count).sType$Default()
							.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
							.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
							.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
							.pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(count * 3), parts))
							.geometryCount(parts);
						vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build,
							each.ints(java.util.Arrays.copyOf(primitives, parts)), sizes);
						long scratchNeeded = sizes.buildScratchSize() + 255 & ~255L;
						if (scratched + scratchNeeded > SCRATCH_BYTES)
							break building;

						Held made = new Held();
						made.quads = meshQuads + source.tintedQuads();
						made.copyBytes = source.bytes();
						long copyAddress = 0;
						if (source.bytes() > 0) {
							long[] copyAt = vertices.allocate(source.bytes());
							made.copyBlock = (int) copyAt[0];
							made.copyOffset = copyAt[1];
							copyAddress = vertices.addressOf(made.copyBlock) + made.copyOffset;
							MemoryUtil.memCopy(source.bytesAt(), stagingAt + stagingFrom + staged, source.bytes());
							vkCmdCopyBuffer(commandBuffer, staging.handle(), vertices.bufferOf(made.copyBlock),
								VkBufferCopy.calloc(1, each).srcOffset(stagingFrom + staged).dstOffset(made.copyOffset).size(source.bytes()));
						}
						boolean inArena = source.meshAddress() != 0;
						made.meshAddress = inArena ? source.meshAddress() : meshQuads > 0 ? copyAddress : 0;
						made.tintAddress = source.tintedQuads() == 0 ? 0 : inArena ? copyAddress : copyAddress + (long) meshQuads * 4 * VERTEX_BYTES;
						made.holedFirst = source.solidQuads() * 4;
						made.kinds = kinds(source.solidQuads(), source.holedQuads(), source.tintedQuads());
						made.structureBytes = sizes.accelerationStructureSize();
						long[] structureAt = structures.allocate(made.structureBytes);
						made.structureBlock = (int) structureAt[0];
						made.structureOffset = structureAt[1];
						made.structure = vulkan.createAccelerationStructure("traced light: a structure", structures.block(made.structureBlock), made.structureOffset,
							made.structureBytes, false);

						for (int part = 0; part < parts; part++)
							geometries.get(count * 3 + part).geometry().triangles().vertexData().deviceAddress(ofTints[part] ? made.tintAddress : made.meshAddress);
						build.dstAccelerationStructure(made.structure.handle());
						build.scratchData().deviceAddress(scratchAddress + scratched);
						rangePointers.put(count, ranges.address(count * 3));

						staged += source.bytes();
						scratched += scratchNeeded;
						count++;
						fromArena |= inArena;
						// (in the top-level structure from this very frame: the build is in the same commands, before it)
						book.built(next, made);
						free(source);
					}
				}
			}
			if (count > 0) {
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, VkAccelerationStructureBuildGeometryInfoKHR.create(builds.address(), count),
					MemoryUtil.memPointerBuffer(rangePointers.address(), count));
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR,
					VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_TRANSFER_WRITE_BIT)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_SHADER_READ_BIT),
					null, null);
				builtTotal += count;
			}
		} finally {
			MemoryUtil.memFree(rangePointers);
			ranges.free();
			builds.free();
			geometries.free();
		}
		return fromArena;
	}

	/** The ordinary memory a structure's waiting copy was in, when there was a copy. */
	private static void free(Source source) {
		if (source.bytesAt() != 0)
			MemoryUtil.nmemFree(source.bytesAt());
	}

	@Override
	public String stats() {
		long quads = 0, shared = 0;
		for (Held one : sections.allBuilt())
			quads += one.quads;
		for (Held one : moving.allBuilt())
			quads += one.quads;
		for (ArenaBlock block : arenaBlocks.values())
			shared += block.memory.sizeBytes();
		double frames = Math.max(spentFrames, 1) * 1.0e6;
		String said = String.format(Locale.ROOT,
			"traced light: %,d sections and %,d moving structures (%,d triangles) held, %,d waiting, %,d built in all; terrain read where it lies in %d MB of shared "
				+ "buffers (%d of them), %d MB copied (stained glass and moving structures), %d MB of structures; CPU ms a frame: %.3f waiting for an earlier frame, "
				+ "%.3f building, %.3f placing structures, %.3f recording and submitting, %.3f handing back to OpenGL",
			sections.builtCount(), moving.builtCount(), quads * 2, sections.waitingCount() + moving.waitingCount(), builtTotal, shared >> 20, arenaBlocks.size(),
			vertices.used >> 20, structures.used >> 20, spent[0] / frames, spent[1] / frames, spent[2] / frames, spent[3] / frames, spent[4] / frames);
		java.util.Arrays.fill(spent, 0);
		spentFrames = 0;
		return said;
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		// OpenGL may still be copying the terrain's meshes out of the shared buffers (the renderer moves them back into the
		// device's own before closing this): it finishes first, and then so does Vulkan.
		Gl46Sharing.finish();
		vkQueueWaitIdle(vulkan.queue());
		releaseImages();
		sections.clear();
		moving.clear();
		for (ArenaBlock block : retiredBlocks)
			destroyBlock(block);
		retiredBlocks.clear();
		if (!arenaBlocks.isEmpty()) {
			LOGGER.warn("Traced shadows: closed while OpenGL still had {} terrain buffers on its memory; they are let go of", arenaBlocks.size());
			for (ArenaBlock block : arenaBlocks.values())
				destroyBlock(block);
			arenaBlocks.clear();
		}
		world.close();
		// (OpenGL lets go of its share of the maps' memory first)
		mapsBuffer.close();
		mapsMemory.close();
		entities.close();
		blockEntities.close();
		parts.close();
		// (the pipeline and its layouts are the device's, and go with it)
		set.close();
		sampler.close();
		destroyAtlas();
		for (VulkanDevice.Fence fence : fences)
			fence.close();
		for (VulkanDevice.Fence fence : lateFences)
			fence.close();
		glToVulkan.close();
		glToOpenGl.close();
		toVulkan.close();
		toOpenGl.close();
		MemoryUtil.nmemFree(instancesScratch);
		MemoryUtil.nmemFree(tableScratch);
		for (VulkanDevice.Buffer made : buffers)
			made.close();
		buffers.clear();
		// anything not closed above is let go of by the device too, and named in the log as forgotten
		vulkan.close();
	}

	/**
	 * A buffer with memory of its own, closed when this is. One the CPU writes is mapped for its life and counted as
	 * staging; one in the card's own memory is counted as mesh (vertices, structures and the scratch to build them).
	 */
	private VulkanDevice.Buffer buffer(String label, long bytes, int usage, boolean hostVisible) {
		VulkanDevice.Buffer made = vulkan.createBuffer(new BufferDesc(label, bytes, hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY,
			hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage);
		buffers.add(made);
		return made;
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing);
	}

	/**
	 * For each pixel the image holds a start for: rays towards the sun or moon, and a ray from each light source in
	 * reach. The answers go back into the same pixel: in red, green and blue a bit for each light that reaches the place
	 * (twenty-one lights a channel, as whole numbers), and in alpha how much of the sun's light arrives.
	 */
	private static final String SHADER = """
		#version 460
		#extension GL_EXT_ray_query : require
		#extension GL_EXT_buffer_reference : require
		#extension GL_EXT_buffer_reference_uvec2 : require
		layout(local_size_x = 8, local_size_y = 8) in;

		// Vertices as the engine keeps them (mesh.TerrainVertex), where the geometry arena has them or in a copy: seven words
		// each (x and y; z and the material; place in the atlas; tint; block light, sky light, occlusion and flags; normal and
		// tangent; the opposite corner's place in the atlas)
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Vertices {
			uint word[];
		};
		// How each quad of a set of shapes looks (terrain.ShapeLooks), two words a quad: its colour, red, green and blue a
		// byte each, and in the top byte the light it is drawn in (block light in the low four bits, sky light in the high);
		// and which way it faces, octahedral, two numbers of sixteen bits.
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Looks {
			uint look[];
		};

		layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
		layout(set = 0, binding = 1, rgba32f) uniform image2D rays;
		layout(set = 0, binding = 2) uniform sampler2D atlas;
		// For each structure placed this frame, two entries. In the first: xy the address of its solid quads and its quads with
		// holes, z the first vertex of those with holes there, w which kind each of its geometries is (two bits each, the
		// first geometry's lowest). In the second: xy the address of its stained glass.
		layout(set = 0, binding = 3, std430) readonly buffer Table {
			uvec4 section[];
		};
		// xyz: where each light source is, relative to the camera, w: how far its light reaches
		layout(set = 0, binding = 4, std430) readonly buffer Lights {
			vec4 light[];
		};
		// the mirrored rays: where each begins and which way it goes; and, written back, what it found
		layout(set = 0, binding = 5, rgba32f) uniform image2D mirror;
		// The late rays (TracedSun.traceLate): where each begins and what it begins on, stored by OpenGL (trace/late.comp);
		// and, written back, the sun's answer there.
		layout(set = 0, binding = 6, rgba32f) uniform image2D late;
		// The sun's two maps as traced (TracedSun.sunMaps): for each texel, how far from the map's sunward side a ray went
		// before it met something, as a share of the map's depth; one map after the other, row by row.
		layout(set = 0, binding = 7, std430) writeonly buffer Maps {
			float mapDepth[];
		};
		// for each frame in flight, the two maps' views: from a map's clip space to a place relative to the camera
		layout(set = 0, binding = 8, std430) readonly buffer MapViews {
			mat4 mapView[];
		};
		layout(push_constant) uniform Frame {
			vec4 towardsSun;   // w: the frame's number, for the grain
			ivec4 bases;       // x: this frame's first structure in the table, y: its first light (for the maps: their first view), z: how many lights (for the maps: their size), w: what to do (MODE_)
			vec4 sunLight;     // the sun's or moon's light, as the lighting pass has it (for the maps: x, their depth in blocks)
			vec4 overhead;     // the colour of the sky overhead, as the screen has it
			vec4 horizon;      // and of the horizon
		} frame;

		// What this dispatch is to do (TracedSun's MODE_ numbers): the frame's own rays, with 1 for mirrored rays and 2 for
		// bounced light added; the late rays; the sun's maps.
		const int MODE_LATE = 4, MODE_MAPS = 8;
		// Which things a ray may meet, by the bits of the mask they are in (TracedSun's MASK_ numbers): terrain and moving
		// structures 1, entities 2, block entities 4, what Flywheel turns and moves 8. A ray from the surface of something the
		// game drew over the terrain (an entity or a block entity: the two are not told apart on the screen) meets the
		// terrain and Flywheel's parts alone (MASK_DRAWN_OVER): a thing read against its own shape, its start lifted off a
		// surface whose way is guessed from depth, would shade itself in patches, and its sides turned from the sun are given
		// some sun by the pass that lights it. (Flywheel's solid parts are drawn into the G-buffer, not over the terrain, so
		// they are not the surfaces such rays start from; a creature under a turning sail is shaded by it as by a block.) The
		// sun's maps leave out the entities for the same reason, being read for the hand and for entities a late ray did not
		// reach.
		const uint MASK_ALL = 0x0Fu, MASK_NOT_ENTITIES = 0x0Du, MASK_DRAWN_OVER = 0x09u, MASK_TERRAIN = 0x01u;
		// What a mirrored ray may meet: everything, the entities given to be seen in mirrors alone among it (TracedSun's
		// MASK_MIRRORED_ONLY, 16: entity shadows off, traced reflections on).
		const uint MASK_MIRRORED = 0x1Fu;
		// A table entry with this in its fourth number is a set of shapes' (TracedSun.shapeEntry): in its first two, where
		// this frame's looks of their quads are, or nothing.
		const uint SHAPE = 0x80000000u;

		// A quad's marks, worked out from its first vertex (marksOf): the vertex's flags in the low byte; then
		//   MARK_OWN_LIGHT  it belongs to a thing that gives light, where that light is more than the sky's
		//   MARK_TINTS      it is of blended terrain (stained glass): it stops no light, and colours what passes through it
		//   MARK_EVEN       with MARK_TINTS: its colour is taken from its middle, all over
		// and for a quad that is not stained glass, its light levels from lamps and from the sky, three bits each, from bit 10.
		const uint MARK_OWN_LIGHT = 0x100u;
		const uint MARK_TINTS = 0x200u;
		const uint MARK_EVEN = 0x400u;
		// the kinds of geometry (TracedSun's KIND_ numbers), and the words in a vertex
		const uint KIND_HOLED = 1u, KIND_TINTS = 2u;
		const uint WORDS = 7u;
		const bool DEBUG_MIRROR = %DEBUG_MIRROR%;

		float hash(vec3 p) {
			p = fract(p * vec3(0.1031, 0.1030, 0.0973));
			p += dot(p, p.yzx + 33.33);
			return fract((p.x + p.y) * p.z);
		}

		// What the stained glass a ray has passed through has made of its light, since this was last set to white.
		vec3 tintSeen = vec3(1.0);

		// Where the quad a ray has met is, from the structure, geometry and triangle the query says it met: the address of
		// its vertices, which is returned, its first vertex there, and the kind of geometry it is in. (The query is asked
		// by the caller: whether it asks of the candidate or the committed meeting must be a constant there.)
		uvec2 quadAt(int structure, int geometry, int primitive, out uint first, out uint kind) {
			uint at = uint(frame.bases.x + structure) * 2u;
			uvec4 entry = section[at];
			kind = entry.w >> (2u * uint(geometry)) & 3u;
			first = (kind == KIND_HOLED ? entry.z : 0u) + uint(primitive >> 1) * 4u;
			return kind == KIND_TINTS ? section[at + 1u].xy : entry.xy;
		}

		// Whether a quad is of the game's glass with the same glass beside it, as its material number says
		// (shaders/lib/glass.glsl).
		bool joins(uint material, uint flags) {
			return (flags & 8u) == 0u && (material & 0xFFF0u) == 16u && (material & 15u) != 0u;
		}

		// A quad's marks (see MARK_OWN_LIGHT), from its first vertex.
		uint marksOf(Vertices vertices, uint first, uint kind) {
			uint lit = vertices.word[first * WORDS + 4u], flags = lit >> 24;
			// (stained glass that joins up colours the light evenly: its frame's darker line is not in it)
			if (kind == KIND_TINTS)
				return flags | MARK_TINTS | (joins(vertices.word[first * WORDS + 1u] >> 16, flags) ? MARK_EVEN : 0u);
			// A thing that gives light casts no shadow of the sun's where it is as bright as what is round it or brighter
			// (the owner: "torches wouldn't cast shadows, they are a light source", "only if they are lighter or the same
			// as the area around them"). The mesh does not say which quads are a light's own; they are known as quads with
			// holes (torches, lanterns, fires, lamps' models) lit by block light of thirteen or more, more than the sky
			// light there. Marked, not left out: the same quads shape the light that the thing itself gives.
			uint block = lit & 0xFFu, sky = lit >> 8 & 0xFFu;
			bool own = (flags & 1u) != 0u && block >= 208u && block > sky;
			return flags | (own ? MARK_OWN_LIGHT : 0u) | (block >> 5) << 10 | (sky >> 5) << 13;
		}

		// Whether the quad a ray has met is solid where it met it, and the quad's marks. Only asked of quads with holes and
		// of stained glass.
		bool solidThere(rayQueryEXT query, out uint marks) {
			int primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, false);
			uint first, kind;
			Vertices vertices = Vertices(quadAt(rayQueryGetIntersectionInstanceCustomIndexEXT(query, false), rayQueryGetIntersectionGeometryIndexEXT(query, false), primitive,
				first, kind));
			marks = marksOf(vertices, first, kind);
			// (Clear glass that joins up with more of the same has no frame drawn along the join; nor does it cast the
			// frame's thin shadow: rays pass such quads as if they were not there, glass with no join keeping its frame and
			// the shadow of it.)
			if (kind == KIND_HOLED && (marks & 1u) != 0u && joins(vertices.word[first * WORDS + 1u] >> 16, marks & 0xFFu))
				return false;
			uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);
			vec2 across = rayQueryGetIntersectionBarycentricsEXT(query, false);
			vec3 share = vec3(1.0 - across.x - across.y, across.x, across.y);
			vec2 place = vec2(0.0);
			for (int i = 0; i < 3; i++) {
				uint squeezed = vertices.word[(first + corner[i]) * WORDS + 2u];
				place += share[i] * vec2(squeezed & 0xFFFFu, squeezed >> 16);
			}
			// (stained glass that joins up: its colour from the middle of its texture, between two opposite corners)
			if ((marks & (MARK_TINTS | MARK_EVEN)) == (MARK_TINTS | MARK_EVEN)) {
				uint one = vertices.word[first * WORDS + 2u], other = vertices.word[(first + 2u) * WORDS + 2u];
				place = (vec2(one & 0xFFFFu, one >> 16) + vec2(other & 0xFFFFu, other >> 16)) * 0.5;
			}
			vec4 texel = texelFetch(atlas, ivec2(place / 65535.0 * vec2(textureSize(atlas, 0))), 0);
			// Stained glass stops nothing and colours what passes: by its own colour made strong, the more the less clear
			// it is there. (A block of it is met twice, going in and coming out.)
			if ((marks & MARK_TINTS) != 0u) {
				vec3 hue = texel.rgb / max(max(texel.r, max(texel.g, texel.b)), 0.05);
				tintSeen *= mix(vec3(1.0), hue * hue * hue * 0.95, clamp(texel.a * 2.0, 0.0, 0.97));
				return false;
			}
			return texel.a > 0.3;
		}

		// Whether anything stands in a ray's way.
		//   culling  only faces the ray goes in by count (for rays that begin inside a block: a light's own)
		//   sun      quads that belong to a light brighter than its surroundings do not count
		//   mask     what may stop it (MASK_ALL: terrain, entities and block entities alike)
		bool blocked(vec3 from, vec3 towards, float reach, bool culling, bool sun, uint mask) {
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | (culling ? gl_RayFlagsCullBackFacingTrianglesEXT : 0u), mask, from, 0.0, towards,
				reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint marks;
					// (Nor does a fluid that gives light stand in a lamp's way, lava: its surface is drawn facing down as well
					// as up, so a ray from a light in the lava met the underside of the lava's own surface at once, and a
					// lake of lava lit nothing round it. The marks' low bits are the vertex's: 8 a fluid, 64 its own light.)
					if (solidThere(query, marks) && !(sun && (marks & MARK_OWN_LIGHT) != 0u) && !(!sun && (marks & 72u) == 72u))
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			return rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
		}

		vec3 unpackNormal(vec2 encoded) {
			vec3 n = vec3(encoded, 1.0 - abs(encoded.x) - abs(encoded.y));
			if (n.z < 0.0)
				n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
			return normalize(n);
		}

		// The nearest thing a ray meets that it may (mask), seen through the holes in quads with holes and stained glass:
		// which structure it is, which of its geometries and triangles, where on the triangle, and how far. False where it
		// meets nothing.
		bool nearest(vec3 from, vec3 way, float reach, uint mask, out int structure, out int geometry, out int primitive, out vec2 across, out mat3 turn, out float far) {
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, 0u, mask, from, 0.0, way, reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint candidate;
					if (solidThere(query, candidate))
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT)
				return false;
			structure = rayQueryGetIntersectionInstanceCustomIndexEXT(query, true);
			geometry = rayQueryGetIntersectionGeometryIndexEXT(query, true);
			primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, true);
			across = rayQueryGetIntersectionBarycentricsEXT(query, true);
			turn = mat3(rayQueryGetIntersectionObjectToWorldEXT(query, true));
			far = rayQueryGetIntersectionTEXT(query, true);
			return true;
		}

		// What a ray meets first, of what it may (mask): its own colour (linear), which way it faces, a place just off it,
		// its marks (for the light levels it is drawn in: see marksOf), and how far off it is. False where the ray meets
		// nothing. The terrain and moving structures say what they look like in their vertices; the entities, the block
		// entities and Flywheel's parts in the looks their capture gave (TracedSun.Shapes), a colour for each quad.
		bool meet(vec3 from, vec3 way, float reach, uint mask, out vec3 colour, out vec3 normal, out vec3 there, out uint marks, out float far) {
			int structure, geometry, primitive;
			vec2 across;
			mat3 turn;
			if (!nearest(from, way, reach, mask, structure, geometry, primitive, across, turn, far))
				return false;
			uvec4 entry = section[uint(frame.bases.x + structure) * 2u];
			if ((entry.w & SHAPE) != 0u) {
				// A thing that lies on the terrain or a moving structure (a contraption's blocks, which Flywheel draws and the
				// engine meshes, both of which are here; a creature's sole on the ground) is the terrain there: on the same
				// place to within two centimetres, the terrain is what the ray meets, whose look is in its own texels. Asked
				// only when a ray has met a shape, a few pixels of a mirror.
				int terrainStructure, terrainGeometry, terrainPrimitive;
				vec2 terrainAcross;
				mat3 terrainTurn;
				float terrainFar;
				if (nearest(from, way, far + 0.02, MASK_TERRAIN, terrainStructure, terrainGeometry, terrainPrimitive, terrainAcross, terrainTurn, terrainFar)) {
					structure = terrainStructure;
					geometry = terrainGeometry;
					primitive = terrainPrimitive;
					across = terrainAcross;
					turn = terrainTurn;
					far = terrainFar;
					entry = section[uint(frame.bases.x + structure) * 2u];
				}
			}
			if ((entry.w & SHAPE) != 0u) {
				uint quad = uint(primitive >> 1);
				uint look = 0x99999999u, facing = 0u;
				bool known = (entry.x | entry.y) != 0u;
				if (known) {
					Looks looks = Looks(entry.xy);
					look = looks.look[quad * 2u];
					facing = looks.look[quad * 2u + 1u];
				}
				colour = pow(vec3(look & 255u, look >> 8 & 255u, look >> 16 & 255u) / 255.0, vec3(2.2));
				// (where nothing was said of its looks: a mid grey, facing back along the ray, lit by the sky alone)
				normal = known ? unpackNormal(vec2(facing & 65535u, facing >> 16) / 65535.0 * 2.0 - 1.0) : -way;
				// its light levels as the terrain's marks carry them, three bits each: block light from bit 10, sky light from bit 13
				marks = known ? (look >> 24 & 15u) >> 1 << 10 | (look >> 28 & 15u) >> 1 << 13 : 7u << 13;
			} else {
				uint first, kind;
				Vertices vertices = Vertices(quadAt(structure, geometry, primitive, first, kind));
				uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);
				vec3 share = vec3(1.0 - across.x - across.y, across.x, across.y);
				vec2 place = vec2(0.0);
				vec3 at[3];
				for (int i = 0; i < 3; i++) {
					uint v = (first + corner[i]) * WORDS;
					uint xy = vertices.word[v], zm = vertices.word[v + 1u], uv = vertices.word[v + 2u];
					at[i] = vec3(xy & 0xFFFFu, xy >> 16, zm & 0xFFFFu);
					place += share[i] * vec2(uv & 0xFFFFu, uv >> 16);
				}
				marks = marksOf(vertices, first, kind);
				uint tint = vertices.word[first * WORDS + 3u];
				// (the corners are where the structure has them: turned as it is placed, for a moving one)
				normal = normalize(turn * cross(at[1] - at[0], at[2] - at[0]));
				colour = pow(texelFetch(atlas, ivec2(place / 65535.0 * vec2(textureSize(atlas, 0))), 0).rgb * vec3(tint & 255u, tint >> 8 & 255u, tint >> 16 & 255u) / 255.0, vec3(2.2));
			}
			// (a creature's faces are met from either side)
			if (dot(normal, way) > 0.0)
				normal = -normal;
			there = from + way * far + normal * 0.03;
			return true;
		}

		// The sun's or moon's own light on a place, where it reaches it.
		vec3 sunOn(vec3 there, vec3 normal) {
			vec3 sun = frame.towardsSun.xyz;
			float facing = max(dot(normal, sun), 0.0);
			if (facing <= 0.0 || max(frame.sunLight.r, max(frame.sunLight.g, frame.sunLight.b)) <= 0.0 || blocked(there, sun, 1024.0, false, true, MASK_ALL))
				return vec3(0.0);
			return frame.sunLight.rgb * facing;
		}

		// What a mirrored ray brings back: the nearest thing along it, terrain, moving structure, creature, the player, block
		// entity or Flywheel's part, lit by the sun where the sun reaches it and by the sky and the lamps as far as its own
		// light levels say; nothing (alpha 0) where the ray goes off into the sky.
		bool mirrored(ivec2 pixel) {
			vec4 start = imageLoad(mirror, pixel);
			if (start.w < 0.5)
				return false;
			uint squeezed = uint(start.w - 1.0 + 0.5);
			vec3 way = unpackNormal(vec2(squeezed & 2047u, squeezed >> 11 & 2047u) / 2047.0 * 2.0 - 1.0);
			vec3 colour, normal, there;
			uint marks;
			float far;
			if (!meet(start.xyz, way, 256.0, MASK_MIRRORED, colour, normal, there, marks, far)) {
				imageStore(mirror, pixel, vec4(0.0));
				return true;
			}
			float brightness = 0.25 + max(frame.sunLight.r, max(frame.sunLight.g, frame.sunLight.b)) * 0.3;
			vec3 lit = sunOn(there, normal);
			// its own light levels, three bits each: from the sky, and from lamps
			float fromSky = float(marks >> 13 & 7u) / 7.0, fromLamps = float(marks >> 10 & 7u) / 7.0;
			// (the sky's light from all round is near white by day and dim and blue by night, as the game's light levels
			// have it: in the sky's own blue, as it first was, a shaded hillside came back from the water nearly black)
			lit += mix(vec3(0.09, 0.11, 0.17), vec3(0.92), frame.sunLight.w) * fromSky * fromSky;
			lit += vec3(1.0, 0.82, 0.6) * 0.8 * fromLamps * fromLamps;
			// far things go over into the horizon's colour, as they do seen straight
			vec3 back = mix(colour * lit, pow(frame.horizon.rgb, vec3(2.2)) * brightness, 1.0 - exp(-far / 900.0));
			imageStore(mirror, pixel, vec4(back, 1.0));
			return true;
		}

		// Light that has bounced once: sunlight that fell on something near by and comes on from it, in that thing's
		// colour. One ray a pixel, in a direction chosen afresh each frame (more of them towards the way the surface
		// faces, as more light arrives from there); the answers are gathered over time by the lighting side
		// (shaders/trace/denoise.frag). Written into the mirror's image, with 2 in alpha, for pixels that mirror nothing.
		void bounced(ivec2 pixel, vec3 place, vec3 normal, float grain) {
			float turn = 6.2831853 * grain, out_ = hash(place * 113.0 + frame.towardsSun.w * 1.7);
			vec3 side = normalize(cross(normal, abs(normal.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0))), up = cross(normal, side);
			float wide = sqrt(out_);
			vec3 way = normalize(side * cos(turn) * wide + up * sin(turn) * wide + normal * sqrt(1.0 - out_));
			vec3 colour, hitNormal, there;
			uint marks;
			float far;
			vec3 came = vec3(0.0);
			if (meet(place, way, 48.0, MASK_TERRAIN, colour, hitNormal, there, marks, far))
				came = colour * sunOn(there, hitNormal);
			imageStore(mirror, pixel, vec4(came, 2.0));
		}

		// How much of the sun's light arrives at a place, 0 to 1 in quarters, and what stained glass made of it on the way
		// (tint). The sun's disc has a width, so a shadow's edge is soft, and wider the farther the thing that casts it: one
		// ray to the middle of the disc and one to a place on it; where the two disagree the place is on an edge, and two
		// more are sent.
		float sunArrives(vec3 place, float grain, uint mask, out vec3 tint) {
			vec3 sun = frame.towardsSun.xyz;
			vec3 side = normalize(cross(sun, abs(sun.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0))), up = cross(sun, side);
			float turn = grain * 6.2831853;
			const float WIDE = 0.018;
			tintSeen = vec3(1.0);
			float middle = blocked(place, sun, 1024.0, false, true, mask) ? 0.0 : 1.0;
			tint = tintSeen;
			float edge = blocked(place, normalize(sun + (side * cos(turn) + up * sin(turn)) * WIDE), 1024.0, false, true, mask) ? 0.0 : 1.0;
			if (middle == edge)
				return middle;
			float third = blocked(place, normalize(sun + (side * cos(turn + 2.1) + up * sin(turn + 2.1)) * WIDE), 1024.0, false, true, mask) ? 0.0 : 1.0;
			float fourth = blocked(place, normalize(sun + (side * cos(turn + 4.2) + up * sin(turn + 4.2)) * WIDE * 0.5), 1024.0, false, true, mask) ? 0.0 : 1.0;
			return (middle + edge + third + fourth) * 0.25;
		}

		// The late rays (TracedSun.traceLate), for what was not in the frame's depth when its own rays were sent: a pixel's
		// start, stored by OpenGL with 1 in w for a thing the game or another mod drew over the terrain (an entity, a block
		// entity) and 2 for the nearest see-through surface of the terrain (water, stained glass); 0 for none. The answer
		// goes back in the same pixel: x as the frame's own answer has the sun's (how much arrives, halved, and the colour
		// glass gave it as a whole number of 0 to 15 for each of red, green and blue), y what the start was on.
		void lateRays(ivec2 pixel) {
			vec4 start = imageLoad(late, pixel);
			uint kind = uint(start.w + 0.5);
			// (a pixel with no start was stored as all nothing, which is also the answer for it)
			if (kind == 0u || kind > 2u)
				return;
			vec3 tint;
			float arrives = sunArrives(start.xyz, hash(start.xyz * 37.0 + frame.towardsSun.w), kind == 1u ? MASK_DRAWN_OVER : MASK_ALL, tint);
			uvec3 taken = uvec3(clamp((1.0 - tint) * 15.0 + 0.5, 0.0, 15.0));
			imageStore(late, pixel, vec4(arrives * 0.5 + float(taken.r | taken.g << 4 | taken.b << 8), float(kind), 0.0, 0.0));
		}

		// The sun's maps (TracedSun.sunMaps): for each texel of each, a ray from the map's sunward side away from the sun,
		// and how far it went before it met something, as a share of the map's depth (1 where it met nothing). What it may
		// meet is what stops the sun's light elsewhere, but for the entities (see MASK_NOT_ENTITIES); and, as the frame's
		// own rays have it, a thing that gives light does not stand in the sun's way where it is brighter than what is round
		// it, and stained glass stops nothing.
		void sunMaps(ivec2 texel) {
			int size = frame.bases.z;
			if (texel.x >= size || texel.y >= size * 2)
				return;
			int which = texel.y / size;
			vec2 clip = (vec2(texel.x, texel.y - which * size) + 0.5) / float(size) * 2.0 - 1.0;
			vec4 from = mapView[frame.bases.y + which] * vec4(clip, -1.0, 1.0);
			float depth = frame.sunLight.x;
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, 0u, MASK_NOT_ENTITIES, from.xyz / from.w, 0.0, -frame.towardsSun.xyz, depth);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint marks;
					if (solidThere(query, marks) && (marks & MARK_OWN_LIGHT) == 0u)
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			bool met = rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT;
			mapDepth[texel.y * size + texel.x] = met ? min(rayQueryGetIntersectionTEXT(query, true) / depth, 1.0) : 1.0;
		}

		void main() {
			if ((frame.bases.w & MODE_MAPS) != 0) {
				sunMaps(ivec2(gl_GlobalInvocationID.xy));
				return;
			}
			if ((frame.bases.w & MODE_LATE) != 0) {
				ivec2 at = ivec2(gl_GlobalInvocationID.xy), whole = imageSize(late);
				if (at.x < whole.x && at.y < whole.y)
					lateRays(at);
				return;
			}
			ivec2 pixel = ivec2(gl_GlobalInvocationID.xy), size = imageSize(rays);
			if (pixel.x >= size.x || pixel.y >= size.y)
				return;
			bool mirrors = (frame.bases.w & 1) != 0 && mirrored(pixel);
			// (which pixel of the picture this is, is not known here and must not be used: shaders/trace/depth.comp)
			vec4 start = imageLoad(rays, pixel);
			if (start.w < 0.5) {
				imageStore(rays, pixel, vec4(0.0, 0.0, 0.0, 0.5));
				if ((frame.bases.w & 2) != 0 && !mirrors)
					imageStore(mirror, pixel, vec4(0.0));
				return;
			}
			// the way the surface faces, as OpenGL squeezed it: two numbers of ten bits
			uint squeezed = uint(start.w - 1.0 + 0.5);
			vec3 normal = unpackNormal(vec2(squeezed & 1023u, squeezed >> 10 & 1023u) / 1023.0 * 2.0 - 1.0);
			vec3 place = start.xyz;
			float grain = hash(place * 37.0 + frame.towardsSun.w);

			// The sun. Its disc has a width, so a shadow's edge is soft, and wider the farther the thing that casts it: one
			// ray to the middle of the disc and one to a place on it; where the two disagree the pixel is on an edge, and
			// two more are sent.
			vec3 sun = frame.towardsSun.xyz;
			// A surface turned from the sun is sent no ray, and gets none of its light: its answer is "none". (It was "all",
			// which did no harm at the pixel itself, where the lighting gives a surface turned away nothing; but the answers
			// are smoothed with their neighbours' (shaders/trace/denoise.frag), and a floor's last row before a wall that
			// faces away from the sun took a share of the wall's "all": a line of sunlight one pixel wide along every such
			// edge, in caves too, where it showed. The owner: "a white outline that gets worse when you move".)
			float arrives = 0.0;
			vec3 sunTint = vec3(1.0);
			if (dot(normal, sun) > -0.05)
				arrives = sunArrives(place, grain, MASK_ALL, sunTint);

			// The light sources. A ray from each one in reach to this place: from the light, because a light is inside its
			// own block or its own fitting, and a ray that begins there leaves by the faces' backs, which are not counted,
			// and is stopped only by what stands between: a wall, or the shade of the lamp itself.
			uvec3 reaches = uvec3(0u);
			// (and what stained glass made of the lamps' light: the mean over the lamps that reach here)
			vec3 lampTint = vec3(0.0);
			float lampsCounted = 0.0;
			for (int i = 0; i < frame.bases.z; i++) {
				vec4 one = light[frame.bases.y + i];
				vec3 to = place - one.xyz;
				float away = length(to);
				// (A surface turned from the light gets none and no ray is sent. But a light set into a wall is behind the
				// wall's own face, half a block back: the light is taken to stand that far out from the surface, as the
				// lighting pass takes it, or a sea lantern in a wall lit nothing of the wall round it.)
				if (away >= one.w || dot(normal, to - normal * 0.6) > 0.2 * away)
					continue;
				// (the light is taken to be a little ball, not a point, so its shadows' edges are not razor sharp)
				vec3 from = one.xyz + (vec3(hash(place * 91.0 + float(i)), hash(place * 53.0 + float(i) + 7.0), hash(place * 71.0 + float(i) + 3.0)) - 0.5) * 0.07;
				vec3 way = place - from;
				float far = length(way);
				tintSeen = vec3(1.0);
				if (far < 0.06 || !blocked(from, way / far, far - 0.05, true, false, MASK_ALL)) {
					reaches[i / 21] |= 1u << uint(i % 21);
					lampTint += tintSeen;
					lampsCounted += 1.0;
				}
			}
			// The sun's answer and the colour glass gave it go back in the one number: how much arrives, halved, and added
			// to it a whole number that is how much of each of red, green and blue was taken out. (GL's
			// side takes them apart: terrain/resolve.frag, trace/denoise.frag.)
			// (four bits a colour for the sun's, 0 to 15; then three a colour for the lamps', 0 to 7. With how much
			// arrives, which is a whole number of quarters, that is the whole of what the number can hold exactly.)
			uvec3 taken = uvec3(clamp((1.0 - sunTint) * 15.0 + 0.5, 0.0, 15.0));
			uvec3 lampTaken = uvec3(clamp((1.0 - (lampsCounted > 0.0 ? lampTint / lampsCounted : vec3(1.0))) * 7.0 + 0.5, 0.0, 7.0));
			imageStore(rays, pixel, vec4(vec3(reaches), arrives * 0.5
				+ float(taken.r | taken.g << 4 | taken.b << 8 | lampTaken.r << 12 | lampTaken.g << 15 | lampTaken.b << 18)));
			if ((frame.bases.w & 2) != 0 && !mirrors)
				bounced(pixel, place, normal, grain);
		}
		""";
}
