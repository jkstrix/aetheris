package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
import static org.lwjgl.vulkan.VK12.VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT;
import static org.lwjgl.vulkan.VK12.vkGetBufferDeviceAddress;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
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
import org.lwjgl.vulkan.VkAccelerationStructureCreateInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureDeviceAddressInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferDeviceAddressInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateFlagsInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.lwjgl.vulkan.VkWriteDescriptorSetAccelerationStructureKHR;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.SunTracer;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * The sun's shadows on solid terrain by hardware ray tracing: Vulkan beside the game's OpenGL
 * (docs/architecture/10-phase-plan.md, Vulkan track; measured feasible in docs/phases/06-vulkan-trace-spike.md).
 * <p>
 * Each section's solid quads are kept here a second time, positions only, and a bottom-level acceleration structure
 * is built from them, a few sections a frame as they are meshed. Every frame a top-level structure is built over all
 * of them, placed relative to the camera; the frame's depth, drawn by OpenGL into an image both APIs see, is read by a
 * compute shader that sends one ray from each pixel towards the light; and what it finds goes into a second shared
 * image for OpenGL's lighting pass to read. Work is handed over and back through two shared semaphores, so neither API
 * waits on the CPU for the other.
 * <p>
 * First version. Known to be missing: leaves and plants are not tested against their textures (a leaf block casts a
 * whole block's shadow; plants drawn as crossed quads cast none); the shadow's edge is softened only by blurring; the
 * positions are a copy, not the engine's own vertex memory; entities and far terrain cast nothing here. Windows only.
 */
public final class TracedSun implements SunTracer {
	/** A structure is built from positions as four unsigned 16-bit numbers: TerrainVertex's first eight bytes. */
	private static final int POSITION_BYTES = 8;
	private static final long SLAB_BYTES = 128L << 20, STAGING_BYTES = 48L << 20, SCRATCH_BYTES = 48L << 20;
	private static final int MOST_INSTANCES = 16384, MOST_BUILDS_A_FRAME = 96, FRAMES = 3;
	private static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	/** Memory handed out in pieces from large buffers: a first-fit free list in each. Every piece is a multiple of 256 bytes. */
	private final class Slab {
		private final int usage;
		private final List<long[]> blocks = new ArrayList<>();
		private final List<TreeMap<Long, Long>> free = new ArrayList<>();
		long used;

		Slab(int usage) {
			this.usage = usage;
		}

		/** @return {block, offset}, the bytes rounded up to a multiple of 256 */
		long[] allocate(long bytes) {
			long wanted = bytes + 255 & ~255L;
			if (wanted > SLAB_BYTES)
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
			long[] made = TracedSun.this.buffer(SLAB_BYTES, usage, false);
			blocks.add(new long[] {made[0], made[1], TracedSun.this.address(made[0])});
			TreeMap<Long, Long> gaps = new TreeMap<>();
			gaps.put(wanted, SLAB_BYTES - wanted);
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
			return blocks.get(block)[0];
		}

		long addressOf(int block) {
			return blocks.get(block)[2];
		}
	}

	/** One section's geometry here. */
	private static final class Held {
		int vertexBlock, structureBlock;
		long vertexOffset, vertexBytes, structureOffset, structureBytes;
		long structure, structureAddress;
		int quads, freedAtFrame;
	}

	/** A section's positions waiting to go to the GPU. */
	private record Waiting(long section, long bytesAt, int bytes, int quads, int ticket) {}

	private final GfxDevice gfx;
	private final VulkanDevice vulkan;
	private final VkDevice device;
	private final Slab vertices = new Slab(USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT);
	private final Slab structures = new Slab(VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
	private final Long2ObjectOpenHashMap<Held> held = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<Integer> tickets = new Long2ObjectOpenHashMap<>();
	private final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
	private final ArrayDeque<Held> retired = new ArrayDeque<>();
	private int nextTicket;

	private final long[] staging, scratch, instances, indices;
	private final long stagingAt, instancesAt, scratchAddress, instancesAddress, indicesAddress;
	private final long instancesScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
	private final int indexedQuads;
	private final long world, worldScratchAddress;
	private final long[] worldStorage, worldScratch;
	private final VkCommandBuffer[] commands = new VkCommandBuffer[FRAMES];
	private final long[] fences = new long[FRAMES];
	private final boolean[] fenceInUse = new boolean[FRAMES];
	private final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
	private final Gl46Sharing.Semaphore glToVulkan, glToOpenGl;
	private final long module, setLayout, pipelineLayout, pipeline, pool, set;
	private final List<long[]> buffers = new ArrayList<>();

	private int width, height;
	private VulkanDevice.SharedImage depthImage;
	private long depthView;
	private Gl46Sharing.Texture glDepth;
	private GpuTexture depthTexture;

	private int frame;
	private float lastLightY;
	/** Time spent on the CPU in each part of a frame's work, in nanoseconds, since stats() was last asked: waiting for an earlier frame, building, placing, submitting, the hand-over to OpenGL. */
	private final long[] spent = new long[5];
	private int spentFrames;
	private long builtTotal;
	private boolean closed, tooManyLogged;

	/**
	 * @throws IllegalStateException when the machine cannot do it, saying why
	 * @throws LinkageError          when Vulkan or its binding is missing
	 */
	public static TracedSun create(GfxDevice gfx) {
		VulkanDevice vulkan = VulkanDevice.create();
		try {
			if (!vulkan.rayTracing())
				throw new IllegalStateException("the graphics card has no hardware ray tracing");
			return new TracedSun(gfx, vulkan);
		} catch (RuntimeException | Error e) {
			vulkan.close();
			throw e;
		}
	}

	private TracedSun(GfxDevice gfx, VulkanDevice vulkan) {
		this.gfx = gfx;
		this.vulkan = vulkan;
		this.device = vulkan.device();
		staging = buffer(STAGING_BYTES, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		stagingAt = map(staging[1], STAGING_BYTES);
		scratch = buffer(SCRATCH_BYTES + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
		scratchAddress = address(scratch[0]) + 255 & ~255L;
		// (A region for each frame that may be in the GPU's hands at once, here and in the staging buffer. The CPU runs up
		// to three frames ahead of the GPU; with one region, a frame's placements were overwritten by the next frame's
		// before the GPU had read them, structures not yet built among them, and after half a minute the device was lost.)
		long instanceBytes = (long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF * FRAMES;
		instances = buffer(instanceBytes, USE_BUILD_INPUT, true);
		instancesAt = map(instances[1], instanceBytes);
		instancesAddress = address(instances[0]);

		// Every section's quads are indexed the same way (0 1 2, 0 2 3, then the next four), so one list of indices serves all.
		indexedQuads = 1 << 18;
		long indexBytes = (long) indexedQuads * 6 * Integer.BYTES;
		long[] indexStage = buffer(indexBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		long indexAt = map(indexStage[1], indexBytes);
		for (int quad = 0; quad < indexedQuads; quad++) {
			long at = indexAt + quad * 24L;
			int first = quad * 4;
			MemoryUtil.memPutInt(at, first);
			MemoryUtil.memPutInt(at + 4, first + 1);
			MemoryUtil.memPutInt(at + 8, first + 2);
			MemoryUtil.memPutInt(at + 12, first);
			MemoryUtil.memPutInt(at + 16, first + 2);
			MemoryUtil.memPutInt(at + 20, first + 3);
		}
		vkUnmapMemory(device, indexStage[1]);
		indices = buffer(indexBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		vulkan.runAndWait(commandBuffer -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commandBuffer, indexStage[0], indices[0], VkBufferCopy.calloc(1, stack).size(indexBytes));
			}
		});
		indicesAddress = address(indices[0]);

		try (MemoryStack stack = MemoryStack.stackPush()) {
			// the top-level structure: made once, large enough for the most sections there may be, and built again every frame
			VkAccelerationStructureGeometryKHR.Buffer geometry = worldGeometry(stack, 0);
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = worldBuild(stack, geometry);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_INSTANCES), sizes);
			worldStorage = buffer(sizes.accelerationStructureSize(), VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT,
				false);
			worldScratch = buffer(sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			worldScratchAddress = address(worldScratch[0]) + 255 & ~255L;
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(stack)
				.sType$Default()
				.buffer(worldStorage[0])
				.size(sizes.accelerationStructureSize())
				.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR), null, handle), "creating the top-level structure");
			world = handle.get(0);

			PointerBuffer pointer = stack.mallocPointer(FRAMES);
			check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(stack)
				.sType$Default()
				.commandPool(vulkan.commandPool())
				.level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
				.commandBufferCount(FRAMES), pointer), "allocating command buffers");
			for (int i = 0; i < FRAMES; i++) {
				commands[i] = new VkCommandBuffer(pointer.get(i), device);
				check(vkCreateFence(device, VkFenceCreateInfo.calloc(stack).sType$Default(), null, handle), "creating a fence");
				fences[i] = handle.get(0);
			}
			toVulkan = vulkan.createSharedSemaphore();
			toOpenGl = vulkan.createSharedSemaphore();
			glToVulkan = Gl46Sharing.importSemaphore(toVulkan.handle());
			glToOpenGl = Gl46Sharing.importSemaphore(toOpenGl.handle());

			ByteBuffer spirv = VulkanShaderCompiler.compileCompute("traced sun", SHADER);
			try {
				check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, handle), "creating the shader module");
				module = handle.get(0);
			} finally {
				MemoryUtil.memFree(spirv);
			}
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(3, stack);
			bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			check(vkCreateDescriptorSetLayout(device, VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings), null, handle),
				"creating the descriptor layout");
			setLayout = handle.get(0);
			check(vkCreatePipelineLayout(device, VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
				.pSetLayouts(stack.longs(setLayout))
				.pPushConstantRanges(VkPushConstantRange.calloc(1, stack).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(PUSH_BYTES)), null, handle),
				"creating the pipeline layout");
			pipelineLayout = handle.get(0);
			VkComputePipelineCreateInfo.Buffer pipelineInfo = VkComputePipelineCreateInfo.calloc(1, stack)
				.sType$Default()
				.stage(stage -> stage.sType$Default().stage(VK_SHADER_STAGE_COMPUTE_BIT).module(module).pName(stack.UTF8("main")))
				.layout(pipelineLayout);
			check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pipelineInfo, null, handle), "creating the tracing pipeline");
			pipeline = handle.get(0);
			VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(2, stack);
			poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1);
			poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(2);
			check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(poolSizes), null, handle),
				"creating the descriptor pool");
			pool = handle.get(0);
			check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool).pSetLayouts(stack.longs(setLayout)),
				handle), "allocating the descriptor set");
			set = handle.get(0);
			VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
			write.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1)
				.pNext(VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default().pAccelerationStructures(stack.longs(world)).address());
			vkUpdateDescriptorSets(device, write, null);
		}
	}

	private VkAccelerationStructureGeometryKHR.Buffer worldGeometry(MemoryStack stack, int slot) {
		VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
			.geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR)
			.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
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

	@Override
	public void sectionStored(long section, ByteBuffer mesh, int vertexCount) {
		// Kept: every solid quad, and of the cutout ones those that lie along the block grid (leaves, which then cast a
		// whole block's shadow). Left out: cutout quads at a slant, which are plants drawn as two crossed cards, and
		// would cast a card's shadow each.
		int quads = vertexCount / 4;
		long bytesAt = MemoryUtil.nmemAlloc((long) Math.max(quads, 1) * 4 * POSITION_BYTES);
		int kept = 0;
		long from = MemoryUtil.memAddress(mesh);
		for (int quad = 0; quad < quads; quad++) {
			long first = from + (long) quad * 4 * TerrainVertex.BYTES;
			// A thing that gives light casts no shadow where it is as bright as what is round it or brighter: a torch in a
			// cave or under a roof is a flame, not a post. In the open by day it is the dimmer thing, and its post does cast
			// (the owner: "torches wouldn't cast shadows, they are a light source", "only if they are lighter or the same
			// as the area around them"). The mesh does not say which quads are a light's own, so they are known by what
			// they are in every case that matters: drawn with holes in them (torches, lanterns, fires) and lit by block
			// light of thirteen or more at their first corner, which only a light's own block has within it. "Brighter
			// than what is round it" is taken as: its block light is more than the sky light there. That does not change
			// with the hour, so in the open at night a torch's post still casts the moon's shadow, into ground the
			// torch itself lights.
			boolean cutout = (MemoryUtil.memGetByte(first + 19) & TerrainVertex.FLAG_CUTOUT) != 0;
			int blockLight = MemoryUtil.memGetByte(first + 16) & 0xFF, skyLight = MemoryUtil.memGetByte(first + 17) & 0xFF;
			// And a quad with holes in it is kept only if it is a whole face of a block, lying on the block grid: leaves. No
			// texture is read here yet, so a quad counts as solid all over, and the game draws small things as large quads
			// that are mostly hole: a torch is four planes a block square with a post painted in the middle of each. Kept,
			// a torch cast the shadow of those planes, a wedge a block wide that did not meet its foot (the owner: "torches'
			// shadows are an odd shape"). Until rays read textures, such things cast no traced shadow at all.
			if (cutout && (NO_CUTOUT || slanted(first) || blockLight >= 13 * 16 && blockLight > skyLight || !wholeFace(first)))
				continue;
			for (int corner = 0; corner < 4; corner++)
				MemoryUtil.memPutLong(bytesAt + ((long) kept * 4 + corner) * POSITION_BYTES, MemoryUtil.memGetLong(first + (long) corner * TerrainVertex.BYTES));
			kept++;
		}
		if (SHOW_LOG && SectionKey.x(section) == Integer.getInteger("aetheris.devDumpX", Integer.MIN_VALUE) && SectionKey.y(section) == Integer.getInteger("aetheris.devDumpY", 0)
			&& SectionKey.z(section) == Integer.getInteger("aetheris.devDumpZ", 0)) {
			StringBuilder dump = new StringBuilder("traced shadows: quads of the section, " + kept + " kept of " + quads + ":");
			for (int quad = 0; quad < kept; quad++) {
				dump.append(System.lineSeparator()).append("Q");
				for (int corner = 0; corner < 4; corner++)
					for (int axis = 0; axis < 3; axis++)
						dump.append(String.format(Locale.ROOT, " %.4f", (MemoryUtil.memGetShort(bytesAt + ((long) quad * 4 + corner) * POSITION_BYTES + axis * 2L) & 0xFFFF) / 65535f * 20 - 2));
			}
			LOGGER.info("{}", dump);
		}
		int ticket = ++nextTicket;
		tickets.put(section, Integer.valueOf(ticket));
		if (kept == 0 || kept > indexedQuads) {
			MemoryUtil.nmemFree(bytesAt);
			retire(held.remove(section));
			return;
		}
		waiting.add(new Waiting(section, bytesAt, kept * 4 * POSITION_BYTES, kept, ticket));
	}

	/** Whether a quad is a whole face of a block on the block grid: every corner at a whole number of blocks each way. */
	private static boolean wholeFace(long first) {
		for (int corner = 0; corner < 4; corner++)
			for (int axis = 0; axis < 3; axis++) {
				float blocks = (MemoryUtil.memGetShort(first + (long) corner * TerrainVertex.BYTES + axis * 2L) & 0xFFFF) / 65535f * 20;
				if (Math.abs(blocks - Math.round(blocks)) > 0.01f)
					return false;
			}
		return true;
	}

	/** Whether a quad lies at a slant to the block grid: its first two edges' cross product has more than one large part. */
	private static boolean slanted(long first) {
		float[] corner = new float[9];
		for (int i = 0; i < 3; i++)
			for (int axis = 0; axis < 3; axis++)
				corner[i * 3 + axis] = MemoryUtil.memGetShort(first + (long) i * TerrainVertex.BYTES + axis * 2L) & 0xFFFF;
		float ax = corner[3] - corner[0], ay = corner[4] - corner[1], az = corner[5] - corner[2];
		float bx = corner[6] - corner[3], by = corner[7] - corner[4], bz = corner[8] - corner[5];
		float nx = Math.abs(ay * bz - az * by), ny = Math.abs(az * bx - ax * bz), nz = Math.abs(ax * by - ay * bx);
		float most = Math.max(nx, Math.max(ny, nz));
		return nx + ny + nz - most > most * 0.2f;
	}

	@Override
	public void sectionReleased(long section) {
		tickets.remove(section);
		retire(held.remove(section));
	}

	/** A section's geometry is no longer wanted: it is freed three frames on, when no frame still in the GPU's hands can be using it. */
	private void retire(Held old) {
		if (old == null)
			return;
		old.freedAtFrame = frame;
		retired.add(old);
	}

	@Override
	public GpuTexture depthImage(int wantedWidth, int wantedHeight) {
		if (closed || wantedWidth <= 0 || wantedHeight <= 0)
			return null;
		if (wantedWidth != width || wantedHeight != height) {
			releaseImages();
			width = wantedWidth;
			height = wantedHeight;
			// one image, read and written by both: the rays' starts go in, the answers come back in their places
			depthImage = vulkan.createSharedColourImage(width, height, VK_FORMAT_R32G32B32A32_SFLOAT);
			// (the fill leaves each image in the layout in which it changes hands)
			vulkan.fill(depthImage, 1, 1, 1, 1, null, null);
			depthView = view(depthImage.image(), VK_FORMAT_R32G32B32A32_SFLOAT);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(1, stack);
				writes.get(0).sType$Default().dstSet(set).dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
					.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(depthView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
				vkUpdateDescriptorSets(device, writes, null);
			}
			// 0x8814 is GL_RGBA32F: the same format as OpenGL names it
			glDepth = Gl46Sharing.importColourTexture(depthImage.memoryHandle(), depthImage.memoryBytes(), width, height, 0x8814);
			depthTexture = gfx.importTexture("traced sun: rays", glDepth.id());
		}
		return depthTexture;
	}

	private long view(long image, int format) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack).sType$Default().image(image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(format);
			info.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateImageView(device, info, null, handle), "creating an image view");
			return handle.get(0);
		}
	}

	private void releaseImages() {
		if (depthImage == null)
			return;
		waitForAll();
		glDepth.close();
		vkDestroyImageView(device, depthView, null);
		vulkan.destroy(depthImage);
		depthImage = null;
		depthTexture = null;
		width = height = 0;
	}

	private void waitForAll() {
		// (while closing, an error here is not raised: a device that has been lost must still be let go of)
		int waited = vkQueueWaitIdle(vulkan.queue());
		if (!closed)
			check(waited, "waiting for the GPU");
		for (int i = 0; i < FRAMES; i++)
			fenceInUse[i] = false;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int reset = vkResetFences(device, stack.longs(fences));
			if (!closed)
				check(reset, "resetting fences");
		}
	}

	@Override
	public GpuTexture trace(float[] inverseViewProjection, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY,
		float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ) {
		if (closed || depthImage == null)
			return null;
		frame++;
		int slot = frame % FRAMES;
		long t0 = System.nanoTime();
		try (MemoryStack stack = MemoryStack.stackPush()) {
			if (fenceInUse[slot]) {
				check(vkWaitForFences(device, stack.longs(fences[slot]), true, 2_000_000_000L), "waiting for an earlier frame");
				check(vkResetFences(device, stack.longs(fences[slot])), "resetting a fence");
				fenceInUse[slot] = false;
			}
			// what was let go three frames ago is in no frame the GPU still has
			while (!retired.isEmpty() && frame - retired.peekFirst().freedAtFrame >= FRAMES) {
				Held old = retired.pollFirst();
				if (old.structure != 0) {
					vkDestroyAccelerationStructureKHR(device, old.structure, null);
					structures.free(old.structureBlock, old.structureOffset, old.structureBytes);
				}
				vertices.free(old.vertexBlock, old.vertexOffset, old.vertexBytes);
			}

			long t1 = System.nanoTime();
			VkCommandBuffer commandBuffer = commands[slot];
			check(vkResetCommandBuffer(commandBuffer, 0), "resetting a command buffer");
			check(vkBeginCommandBuffer(commandBuffer, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning a command buffer");
			// Nothing of this frame's may begin until everything of the last frame's has finished. The top-level structure,
			// the scratch memory and the slabs are written again by this frame, and without this the GPU is free to start on
			// them while the last frame's rays are still going through the very same structure: at five hundred frames a
			// second they mostly were, and a still scene had dark dashes along its rows where rays had read a structure
			// half rebuilt under them (the owner's picture of a stone floor at a low sun).
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT),
				null, null);
			build(commandBuffer, slot);

			long t2 = System.nanoTime();
			// the top-level structure: every section that has a structure, placed relative to the camera
			int count = 0;
			// (Written in ordinary memory and copied over in one go. Written field by field into the memory the GPU reads,
			// which is slow to read back from and whose flags are set by reading, four thousand of these took 1.6 ms.)
			VkAccelerationStructureInstanceKHR.Buffer placed = VkAccelerationStructureInstanceKHR.create(instancesScratch, MOST_INSTANCES);
			// a position is 0 to 1 over -2 to 18 blocks of its section
			float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
			for (var entry : held.long2ObjectEntrySet()) {
				if (count == MOST_INSTANCES) {
					if (!tooManyLogged) {
						tooManyLogged = true;
						LOGGER.warn("Traced shadows: more than {} sections have solid geometry; the rest cast no traced shadow. Logged once.", MOST_INSTANCES);
					}
					break;
				}
				long section = entry.getLongKey();
				VkAccelerationStructureInstanceKHR instance = placed.get(count++);
				MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
				instance.transform()
					.matrix(0, scale).matrix(3, SectionKey.x(section) * 16 - cameraBlockX + TerrainVertex.POSITION_MIN - cameraFractionX)
					.matrix(5, scale).matrix(7, SectionKey.y(section) * 16 - cameraBlockY + TerrainVertex.POSITION_MIN - cameraFractionY)
					.matrix(10, scale).matrix(11, SectionKey.z(section) * 16 - cameraBlockZ + TerrainVertex.POSITION_MIN - cameraFractionZ);
				// (the section's own place, eight bits each way, for looking at which section a ray was stopped by)
				instance.instanceCustomIndex((SectionKey.x(section) & 0xFF) << 16 | (SectionKey.y(section) & 0xFF) << 8 | SectionKey.z(section) & 0xFF);
				instance.mask(0xFF).flags(0).accelerationStructureReference(entry.getValue().structureAddress);
				if (SHOW_LOG && frame % 2000 == 0) {
					int lx = SectionKey.x(section) & 0xFF, ly = SectionKey.y(section) & 0xFF, lz = SectionKey.z(section) & 0xFF;
					if ((lx == 232 || lx == 233) && (ly == 6 || ly == 7) && (lz >= 31 && lz <= 33) || SectionKey.x(section) == cameraBlockX >> 4
						&& SectionKey.y(section) == (cameraBlockY - 1) >> 4 && SectionKey.z(section) == cameraBlockZ >> 4)
						LOGGER.info("traced shadows: section {} {} {} (label {} {} {}) placed at {} {} {} from the camera, {} quads, structure {}", SectionKey.x(section),
							SectionKey.y(section), SectionKey.z(section), lx, ly, lz, SectionKey.x(section) * 16 - cameraBlockX, SectionKey.y(section) * 16 - cameraBlockY,
							SectionKey.z(section) * 16 - cameraBlockZ, entry.getValue().quads, Long.toHexString(entry.getValue().structureAddress));
				}
			}
			MemoryUtil.memCopy(instancesScratch, instancesAt + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF,
				(long) count * VkAccelerationStructureInstanceKHR.SIZEOF);
			boolean tracing = count > 0;
			long t3 = System.nanoTime();
			if (tracing) {
				VkAccelerationStructureBuildGeometryInfoKHR.Buffer worldBuild = worldBuild(stack, worldGeometry(stack, slot));
				worldBuild.get(0).dstAccelerationStructure(world);
				worldBuild.get(0).scratchData().deviceAddress(worldScratchAddress);
				VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(count);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, worldBuild, stack.pointers(range.address()));
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
					null, null);
				ByteBuffer push = stack.malloc(PUSH_BYTES);
				for (int i = 0; i < 16; i++)
					push.putFloat(i * 4, inverseViewProjection[i]);
				push.putFloat(64, towardsLightX).putFloat(68, towardsLightY).putFloat(72, towardsLightZ).putFloat(76, cameraFractionY);
				vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
				vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
				vkCmdPushConstants(commandBuffer, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				vkCmdDispatch(commandBuffer, (width + 7) / 8, (height + 7) / 8, 1);
			}
			check(vkEndCommandBuffer(commandBuffer), "ending a command buffer");

			VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commandBuffer));
			if (tracing) {
				// (-Daetheris.devTracedSync: each API waits on the CPU for the other to have finished, to tell a fault of
				// timing from any other)
				if (SYNC)
					Gl46Sharing.finish();
				// OpenGL says it has finished drawing the depth; Vulkan starts when the GPU has; and says when it is done
				glToVulkan.signal(glDepth);
				submit.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(toVulkan.semaphore()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
					.pSignalSemaphores(stack.longs(toOpenGl.semaphore()));
			}
			check(vkQueueSubmit(vulkan.queue(), submit, fences[slot]), "submitting the frame's rays");
			fenceInUse[slot] = true;
			if (SYNC)
				vkQueueWaitIdle(vulkan.queue());
			long t4 = System.nanoTime();
			if (tracing)
				glToOpenGl.waitFor(glDepth);
			long t5 = System.nanoTime();
			spent[0] += t1 - t0;
			spent[1] += t2 - t1;
			spent[2] += t3 - t2;
			spent[3] += t4 - t3;
			spent[4] += t5 - t4;
			spentFrames++;
			lastLightY = towardsLightY;
			return tracing ? depthTexture : null;
		}
	}

	/** Sends waiting sections' positions to the GPU and builds their structures, as many as this frame has room for. */
	private void build(VkCommandBuffer commandBuffer, int slot) {
		long stagingSlot = STAGING_BYTES / FRAMES, stagingFrom = slot * stagingSlot;
		if (waiting.isEmpty())
			return;
		int most = Math.min(waiting.size(), MOST_BUILDS_A_FRAME);
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(most);
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds = VkAccelerationStructureBuildGeometryInfoKHR.calloc(most);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(most);
		PointerBuffer rangePointers = MemoryUtil.memAllocPointer(most);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			LongBuffer handle = stack.mallocLong(1);
			long staged = 0, scratched = 0;
			int count = 0;
			while (count < most && !waiting.isEmpty()) {
				Waiting next = waiting.peekFirst();
				// replaced or released since it was put in line
				Integer latest = tickets.get(next.section);
				if (latest == null || latest != next.ticket) {
					waiting.pollFirst();
					MemoryUtil.nmemFree(next.bytesAt);
					continue;
				}
				if (staged + next.bytes > stagingSlot)
					break;
				try (MemoryStack each = stack.push()) {
					VkAccelerationStructureGeometryKHR geometry = geometries.get(count).sType$Default()
						.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
						.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
					geometry.geometry().triangles().sType$Default()
						.vertexFormat(VK_FORMAT_R16G16B16A16_UNORM)
						.vertexStride(POSITION_BYTES)
						.maxVertex(next.quads * 4 - 1)
						.indexType(VK_INDEX_TYPE_UINT32);
					geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
					VkAccelerationStructureBuildGeometryInfoKHR build = builds.get(count).sType$Default()
						.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
						.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
						.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
						.pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(count), 1))
						.geometryCount(1);
					vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build, each.ints(next.quads * 2), sizes);
					long scratchNeeded = sizes.buildScratchSize() + 255 & ~255L;
					if (scratched + scratchNeeded > SCRATCH_BYTES)
						break;

					Held made = new Held();
					made.quads = next.quads;
					made.vertexBytes = next.bytes;
					long[] vertexAt = vertices.allocate(next.bytes);
					made.vertexBlock = (int) vertexAt[0];
					made.vertexOffset = vertexAt[1];
					made.structureBytes = sizes.accelerationStructureSize();
					long[] structureAt = structures.allocate(made.structureBytes);
					made.structureBlock = (int) structureAt[0];
					made.structureOffset = structureAt[1];
					check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(each)
						.sType$Default()
						.buffer(structures.bufferOf(made.structureBlock))
						.offset(made.structureOffset)
						.size(made.structureBytes)
						.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR), null, handle), "creating a section's structure");
					made.structure = handle.get(0);
					made.structureAddress = vkGetAccelerationStructureDeviceAddressKHR(device,
						VkAccelerationStructureDeviceAddressInfoKHR.calloc(each).sType$Default().accelerationStructure(made.structure));

					MemoryUtil.memCopy(next.bytesAt, stagingAt + stagingFrom + staged, next.bytes);
					vkCmdCopyBuffer(commandBuffer, staging[0], vertices.bufferOf(made.vertexBlock),
						VkBufferCopy.calloc(1, each).srcOffset(stagingFrom + staged).dstOffset(made.vertexOffset).size(next.bytes));
					geometry.geometry().triangles().vertexData().deviceAddress(vertices.addressOf(made.vertexBlock) + made.vertexOffset);
					build.dstAccelerationStructure(made.structure);
					build.scratchData().deviceAddress(scratchAddress + scratched);
					ranges.get(count).primitiveCount(next.quads * 2).primitiveOffset(0).firstVertex(0).transformOffset(0);
					rangePointers.put(count, ranges.address(count));

					staged += next.bytes;
					scratched += scratchNeeded;
					count++;
					waiting.pollFirst();
					MemoryUtil.nmemFree(next.bytesAt);
					// (in the top-level structure from this very frame: the build is in the same commands, before it)
					retire(held.put(next.section, made));
				}
			}
			if (count > 0) {
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT), null, null);
				vkCmdBuildAccelerationStructuresKHR(commandBuffer, VkAccelerationStructureBuildGeometryInfoKHR.create(builds.address(), count),
					MemoryUtil.memPointerBuffer(rangePointers.address(), count));
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
						.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
					null, null);
				builtTotal += count;
			}
		} finally {
			MemoryUtil.memFree(rangePointers);
			ranges.free();
			builds.free();
			geometries.free();
		}
	}

	@Override
	public String stats() {
		long quads = 0;
		for (Held section : held.values())
			quads += section.quads;
		double frames = Math.max(spentFrames, 1) * 1.0e6;
		String said = String.format(Locale.ROOT,
			"traced shadows (light's height " + lastLightY + "): %,d sections (%,d triangles) held, %,d waiting, %,d built in all; %d MB of positions, %d MB of structures; CPU ms a frame: %.3f waiting for an "
				+ "earlier frame, %.3f building, %.3f placing sections, %.3f recording and submitting, %.3f handing back to OpenGL",
			held.size(), quads * 2, waiting.size(), builtTotal, vertices.used >> 20, structures.used >> 20, spent[0] / frames, spent[1] / frames, spent[2] / frames,
			spent[3] / frames, spent[4] / frames);
		java.util.Arrays.fill(spent, 0);
		spentFrames = 0;
		return said;
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		vkQueueWaitIdle(vulkan.queue());
		releaseImages();
		for (Waiting next : waiting)
			MemoryUtil.nmemFree(next.bytesAt);
		waiting.clear();
		for (Held section : held.values())
			vkDestroyAccelerationStructureKHR(device, section.structure, null);
		for (Held section : retired)
			if (section.structure != 0)
				vkDestroyAccelerationStructureKHR(device, section.structure, null);
		held.clear();
		retired.clear();
		vkDestroyAccelerationStructureKHR(device, world, null);
		vkDestroyDescriptorPool(device, pool, null);
		vkDestroyPipeline(device, pipeline, null);
		vkDestroyPipelineLayout(device, pipelineLayout, null);
		vkDestroyDescriptorSetLayout(device, setLayout, null);
		vkDestroyShaderModule(device, module, null);
		for (long fence : fences)
			vkDestroyFence(device, fence, null);
		glToVulkan.close();
		glToOpenGl.close();
		vulkan.destroy(toVulkan);
		vulkan.destroy(toOpenGl);
		vkUnmapMemory(device, staging[1]);
		vkUnmapMemory(device, instances[1]);
		MemoryUtil.nmemFree(instancesScratch);
		for (long[] made : buffers) {
			vkDestroyBuffer(device, made[0], null);
			vkFreeMemory(device, made[1], null);
		}
		buffers.clear();
		vulkan.close();
	}

	/** A buffer with memory of its own: {buffer, memory}. Freed when this is closed. */
	private long[] buffer(long bytes, int usage, boolean hostVisible) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(stack).sType$Default().size(bytes).usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE), null, handle),
				"creating a buffer of " + bytes + " bytes");
			long buffer = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetBufferMemoryRequirements(device, buffer, requirements);
			VkMemoryAllocateInfo info = VkMemoryAllocateInfo.calloc(stack).sType$Default()
				.allocationSize(requirements.size())
				.memoryTypeIndex(VulkanDevice.memoryType(vulkan.physical(), requirements.memoryTypeBits(),
					hostVisible ? VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT : VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack));
			if ((usage & VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT) != 0)
				info.pNext(VkMemoryAllocateFlagsInfo.calloc(stack).sType$Default().flags(VK_MEMORY_ALLOCATE_DEVICE_ADDRESS_BIT).address());
			check(vkAllocateMemory(device, info, null, handle), "allocating " + requirements.size() + " bytes");
			long memory = handle.get(0);
			check(vkBindBufferMemory(device, buffer, memory, 0), "binding a buffer's memory");
			long[] made = {buffer, memory};
			buffers.add(made);
			return made;
		}
	}

	private long map(long memory, long bytes) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			PointerBuffer pointer = stack.mallocPointer(1);
			check(vkMapMemory(device, memory, 0, bytes, 0, pointer), "mapping memory");
			return pointer.get(0);
		}
	}

	private long address(long buffer) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			return vkGetBufferDeviceAddress(device, VkBufferDeviceAddressInfo.calloc(stack).sType$Default().buffer(buffer));
		}
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing);
	}

	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");
	private static final int PUSH_BYTES = 80;
	private static final boolean NO_CUTOUT = Boolean.getBoolean("aetheris.devTracedNoCutout");
	private static final boolean SHOW_LOG = Boolean.getBoolean("aetheris.devTracedShow");
	private static final boolean SYNC = Boolean.getBoolean("aetheris.devTracedSync");

	/** One ray towards the light from each start the image holds; the answer goes back into the same pixel. */
	private static final String SHADER = """
		#version 460
		#extension GL_EXT_ray_query : require
		layout(local_size_x = 8, local_size_y = 8) in;
		layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
		layout(set = 0, binding = 1, rgba32f) uniform image2D rays;
		layout(push_constant) uniform Frame {
			mat4 unused;
			vec4 towardsLight;
		} frame;

		void main() {
			ivec2 pixel = ivec2(gl_GlobalInvocationID.xy), size = imageSize(rays);
			if (pixel.x >= size.x || pixel.y >= size.y)
				return;
			// (which pixel of the picture this is, is not known here and must not be used: shaders/trace/depth.comp)
			vec4 start = imageLoad(rays, pixel);
			if (start.w < 0.5) {
				imageStore(rays, pixel, vec4(1.0));
				return;
			}
			// Only faces the ray goes in by are counted. Blocks are closed shapes, so whatever stands in the light's way is
			// gone into before it is come out of; and a ray that starts a hair inside its own block comes out through that
			// block's face without being stopped by it.
			rayQueryEXT query;
			rayQueryInitializeEXT(query, world, gl_RayFlagsOpaqueEXT | gl_RayFlagsTerminateOnFirstHitEXT | gl_RayFlagsCullBackFacingTrianglesEXT, 0xFFu, start.xyz, 0.0,
				frame.towardsLight.xyz, 1024.0);
			while (rayQueryProceedEXT(query)) {}
			float arrives = rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT ? 1.0 : 0.0;
			imageStore(rays, pixel, vec4(arrives));
		}
		""";
}
