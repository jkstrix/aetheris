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
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateFlagsInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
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
 * Shadows by hardware ray tracing, of the sun and of the light sources: Vulkan beside the game's OpenGL
 * (docs/architecture/10-phase-plan.md, Vulkan track; docs/phases/07-traced-sun-shadows-step1.md and 08).
 * <p>
 * Each section's solid quads are kept here a second time, sixteen bytes a vertex (where it is, its place in the block
 * atlas, its tint and its marks), and a bottom-level acceleration structure is built from them, a few sections a
 * frame as they are meshed. Quads with holes in them (leaves, plants, torches) are a geometry of their own in that
 * structure, and a ray that meets one reads the atlas there and goes on through a hole. Every frame a top-level
 * structure is built over all sections, placed relative to the camera, and a compute shader sends rays from every
 * pixel: towards the sun or moon, and from each light source in reach to the pixel.
 * <p>
 * One image is shared with OpenGL and both read and write it. OpenGL stores where each pixel's rays are to start and
 * which way its surface faces; the answers come back in the same pixel. Nothing here may depend on which pixel of the
 * picture a piece of that image is: the two APIs lay the image's memory out differently (shaders/trace/depth.comp).
 * <p>
 * Missing still: entities, block entities and moving structures are not in the structures (entities keep their shadow
 * map); far terrain keeps its own shadow map. Windows only.
 */
public final class TracedSun implements SunTracer {
	/** A vertex here: x, y, z and marks as four unsigned 16-bit numbers, then its place in the atlas, then its tint. */
	private static final int VERTEX_BYTES = 16;
	/** In a vertex's marks: its quad belongs to a thing that gives light, where that light is more than the sky's. */
	private static final int MARK_OWN_LIGHT = 0x100;
	/**
	 * The quad is of blended terrain (stained glass): it stops no light, and colours what passes through it. Such quads
	 * are kept among a section's quads with holes, which are the ones a ray asks about one by one.
	 */
	private static final int MARK_TINTS = 0x200;
	/** With MARK_TINTS: the quad's colour is taken from its middle, all over. */
	private static final int MARK_EVEN = 0x400;
	private static final long SLAB_BYTES = 128L << 20, STAGING_BYTES = 96L << 20, SCRATCH_BYTES = 48L << 20;
	private static final int MOST_INSTANCES = 16384, MOST_BUILDS_A_FRAME = 96, FRAMES = 3, MOST_LIGHTS = 63;
	private static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	private static final int TABLE_ENTRY_BYTES = 16, PUSH_BYTES = 80;
	/** The entities' quads: no more than this many, twelve bytes a corner. */
	private static final int MOST_ENTITY_QUADS = 60_000, ENTITY_VERTEX_BYTES = 12;
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");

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
		long structure, structureAddress, vertexAddress;
		int solidQuads, holedQuads, freedAtFrame;
	}

	/** A section's vertices waiting to go to the GPU: its solid quads first, then those with holes. */
	private record Waiting(long section, long bytesAt, int bytes, int solidQuads, int holedQuads, int ticket) {}

	private final GfxDevice gfx;
	private final VulkanDevice vulkan;
	private final VkDevice device;
	private final Slab vertices = new Slab(USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
	private final Slab structures = new Slab(VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT);
	private final Long2ObjectOpenHashMap<Held> held = new Long2ObjectOpenHashMap<>();
	private final Long2ObjectOpenHashMap<Integer> tickets = new Long2ObjectOpenHashMap<>();
	private final ArrayDeque<Waiting> waiting = new ArrayDeque<>();
	private final ArrayDeque<Held> retired = new ArrayDeque<>();
	private int nextTicket;

	private final long[] staging, scratch, instances, indices, table, lights;
	private final long stagingAt, instancesAt, tableAt, lightsAt, scratchAddress, instancesAddress, indicesAddress;
	private final long instancesScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF);
	private final long tableScratch = MemoryUtil.nmemAlloc((long) MOST_INSTANCES * TABLE_ENTRY_BYTES);
	private final int indexedQuads;
	private final long world, worldScratchAddress;
	private final long[] worldStorage, worldScratch;
	private final VkCommandBuffer[] commands = new VkCommandBuffer[FRAMES];
	private final long[] fences = new long[FRAMES];
	private final boolean[] fenceInUse = new boolean[FRAMES];
	private final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
	private final Gl46Sharing.Semaphore glToVulkan, glToOpenGl;
	private final long module, setLayout, pipelineLayout, pipeline, pool, set, sampler;
	private final List<long[]> buffers = new ArrayList<>();

	// the entities: their corners as last given (in ordinary memory), a region of GPU memory for each frame in flight,
	// and one structure built again whenever they are given anew
	private final long entityScratch = MemoryUtil.nmemAlloc((long) MOST_ENTITY_QUADS * 4 * ENTITY_VERTEX_BYTES);
	private long[] entityVertices, entityStorage, entityBuildScratch;
	private long entityVerticesAt, entityVerticesAddress, entityStructure, entityStructureAddress, entityBuildScratchAddress;
	private int entityQuads, entityQuadsBuilt;
	private boolean entitiesChanged;
	private double entityAnchorX, entityAnchorY, entityAnchorZ;
	private long atlasImage, atlasMemory, atlasView;
	private int width, height, paddedWidth, paddedHeight;
	private VulkanDevice.SharedImage raysImage, mirrorImage;
	private long raysView, mirrorView;
	private Gl46Sharing.Texture glRays, glMirror;
	private GpuTexture raysTexture, mirrorTexture;

	private int frame;
	/** Time spent on the CPU in each part of a frame's work, in nanoseconds, since stats() was last asked. */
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
		// A region for each frame that may be in the GPU's hands at once, in every buffer the CPU writes each frame. The CPU
		// runs up to three frames ahead of the GPU; with one region, a frame's numbers were overwritten by the next frame's
		// before the GPU had read them, and after half a minute the device was lost.
		long instanceBytes = (long) MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF * FRAMES;
		instances = buffer(instanceBytes, USE_BUILD_INPUT, true);
		instancesAt = map(instances[1], instanceBytes);
		instancesAddress = address(instances[0]);
		long tableBytes = (long) MOST_INSTANCES * TABLE_ENTRY_BYTES * FRAMES;
		table = buffer(tableBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		tableAt = map(table[1], tableBytes);
		long lightBytes = (long) (MOST_LIGHTS + 1) * 16 * FRAMES;
		lights = buffer(lightBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		lightsAt = map(lights[1], lightBytes);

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

			check(vkCreateSampler(device, VkSamplerCreateInfo.calloc(stack).sType$Default()
				.magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST).mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST)
				.addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
				.addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE), null, handle), "creating the atlas's sampler");
			sampler = handle.get(0);

			ByteBuffer spirv = VulkanShaderCompiler.compileCompute("traced light", SHADER.replace("%DEBUG_MIRROR%", Boolean.getBoolean("aetheris.devMirrorDebug") ? "true" : "false"));
			try {
				check(vkCreateShaderModule(device, VkShaderModuleCreateInfo.calloc(stack).sType$Default().pCode(spirv), null, handle), "creating the shader module");
				module = handle.get(0);
			} finally {
				MemoryUtil.memFree(spirv);
			}
			VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(6, stack);
			bindings.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(1).binding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(2).binding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(3).binding(3).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(4).binding(4).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
			bindings.get(5).binding(5).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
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
			VkDescriptorPoolSize.Buffer poolSizes = VkDescriptorPoolSize.calloc(4, stack);
			poolSizes.get(0).type(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1);
			poolSizes.get(1).type(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(2);
			poolSizes.get(2).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1);
			poolSizes.get(3).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(2);
			check(vkCreateDescriptorPool(device, VkDescriptorPoolCreateInfo.calloc(stack).sType$Default().maxSets(1).pPoolSizes(poolSizes), null, handle),
				"creating the descriptor pool");
			pool = handle.get(0);
			check(vkAllocateDescriptorSets(device, VkDescriptorSetAllocateInfo.calloc(stack).sType$Default().descriptorPool(pool).pSetLayouts(stack.longs(setLayout)),
				handle), "allocating the descriptor set");
			set = handle.get(0);
			VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
			writes.get(0).sType$Default().dstSet(set).dstBinding(0).descriptorType(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR).descriptorCount(1)
				.pNext(VkWriteDescriptorSetAccelerationStructureKHR.calloc(stack).sType$Default().pAccelerationStructures(stack.longs(world)).address());
			writes.get(1).sType$Default().dstSet(set).dstBinding(3).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
				.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(table[0]).offset(0).range(VK_WHOLE_SIZE));
			writes.get(2).sType$Default().dstSet(set).dstBinding(4).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
				.pBufferInfo(VkDescriptorBufferInfo.calloc(1, stack).buffer(lights[0]).offset(0).range(VK_WHOLE_SIZE));
			vkUpdateDescriptorSets(device, writes, null);
		}
		long entityBytes = (long) MOST_ENTITY_QUADS * 4 * ENTITY_VERTEX_BYTES;
		entityVertices = buffer(entityBytes * FRAMES, USE_BUILD_INPUT, true);
		entityVerticesAt = map(entityVertices[1], entityBytes * FRAMES);
		entityVerticesAddress = address(entityVertices[0]);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureGeometryKHR.Buffer geometry = entityGeometry(stack, 0, MOST_ENTITY_QUADS);
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = entityBuild(stack, geometry);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(MOST_ENTITY_QUADS * 2), sizes);
			entityStorage = buffer(sizes.accelerationStructureSize(), VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			entityBuildScratch = buffer(sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			entityBuildScratchAddress = address(entityBuildScratch[0]) + 255 & ~255L;
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateAccelerationStructureKHR(device, VkAccelerationStructureCreateInfoKHR.calloc(stack)
				.sType$Default()
				.buffer(entityStorage[0])
				.size(sizes.accelerationStructureSize())
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR), null, handle), "creating the entities' structure");
			entityStructure = handle.get(0);
			entityStructureAddress = vkGetAccelerationStructureDeviceAddressKHR(device,
				VkAccelerationStructureDeviceAddressInfoKHR.calloc(stack).sType$Default().accelerationStructure(entityStructure));
		}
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

	private VkAccelerationStructureGeometryKHR.Buffer entityGeometry(MemoryStack stack, int slot, int quads) {
		VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
			.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
			.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
		geometry.geometry().triangles().sType$Default()
			.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
			.vertexStride(ENTITY_VERTEX_BYTES)
			.maxVertex(Math.max(quads * 4 - 1, 0))
			.indexType(VK_INDEX_TYPE_UINT32);
		geometry.geometry().triangles().vertexData().deviceAddress(entityVerticesAddress + (long) slot * MOST_ENTITY_QUADS * 4 * ENTITY_VERTEX_BYTES);
		geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
		return geometry;
	}

	private VkAccelerationStructureBuildGeometryInfoKHR.Buffer entityBuild(MemoryStack stack, VkAccelerationStructureGeometryKHR.Buffer geometry) {
		return VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
			.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
			.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_BUILD_BIT_KHR)
			.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
			.pGeometries(geometry)
			.geometryCount(1);
	}

	@Override
	public void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {
		if (closed)
			return;
		entityQuads = Math.min(Math.max(quadCount, 0), MOST_ENTITY_QUADS);
		if (entityQuads > 0)
			MemoryUtil.memCopy(MemoryUtil.memAddress(corners), entityScratch, (long) entityQuads * 4 * ENTITY_VERTEX_BYTES);
		entityAnchorX = anchorX;
		entityAnchorY = anchorY;
		entityAnchorZ = anchorZ;
		entitiesChanged = true;
	}

	@Override
	public void setAtlas(ByteBuffer pixels, int atlasWidth, int atlasHeight) {
		if (closed)
			return;
		long bytes = (long) atlasWidth * atlasHeight * 4;
		waitForAll();
		long[] stage = buffer(bytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		long at = map(stage[1], bytes);
		MemoryUtil.memCopy(MemoryUtil.memAddress(pixels), at, bytes);
		vkUnmapMemory(device, stage[1]);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			LongBuffer handle = stack.mallocLong(1);
			check(vkCreateImage(device, VkImageCreateInfo.calloc(stack).sType$Default()
				.imageType(VK_IMAGE_TYPE_2D)
				.format(VK_FORMAT_R8G8B8A8_UNORM)
				.extent(extent -> extent.set(atlasWidth, atlasHeight, 1))
				.mipLevels(1).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL)
				.usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
				.sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED), null, handle), "creating the atlas's image");
			long image = handle.get(0);
			VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
			vkGetImageMemoryRequirements(device, image, requirements);
			check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(stack).sType$Default()
				.allocationSize(requirements.size())
				.memoryTypeIndex(VulkanDevice.memoryType(vulkan.physical(), requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack)), null, handle),
				"allocating the atlas's image");
			long memory = handle.get(0);
			check(vkBindImageMemory(device, image, memory, 0), "binding the atlas's image");
			vulkan.runAndWait(commandBuffer -> {
				try (MemoryStack inner = MemoryStack.stackPush()) {
					VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, inner).sType$Default()
						.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
						.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(image);
					barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
					VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, inner);
					region.imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
					region.imageExtent().set(atlasWidth, atlasHeight, 1);
					vkCmdCopyBufferToImage(commandBuffer, stage[0], image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
					barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT).oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
						.newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, null, barrier);
				}
			});
			long view = view(image, VK_FORMAT_R8G8B8A8_UNORM);
			VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
			write.get(0).sType$Default().dstSet(set).dstBinding(2).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1)
				.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).sampler(sampler).imageView(view).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
			vkUpdateDescriptorSets(device, write, null);
			destroyAtlas();
			atlasImage = image;
			atlasMemory = memory;
			atlasView = view;
		}
		buffers.remove(stage);
		vkDestroyBuffer(device, stage[0], null);
		vkFreeMemory(device, stage[1], null);
	}

	private void destroyAtlas() {
		if (atlasImage == 0)
			return;
		vkDestroyImageView(device, atlasView, null);
		vkDestroyImage(device, atlasImage, null);
		vkFreeMemory(device, atlasMemory, null);
		atlasImage = 0;
	}

	/** Whether a quad is of glass with the same glass beside it (its material number says: shaders/lib/glass.glsl). */
	private static boolean joins(long first) {
		int material = MemoryUtil.memGetShort(first + 6) & 0xFFFF, flags = MemoryUtil.memGetByte(first + 19) & 0xFF;
		return (flags & TerrainVertex.FLAG_FLUID) == 0 && (material & 0xFFF0) == 16 && (material & 15) != 0;
	}

	/** Whether a solid mesh's quad is of clear glass that joins up, which is left out of what rays are sent through. */
	private static boolean joinedGlass(long first) {
		return (MemoryUtil.memGetByte(first + 19) & TerrainVertex.FLAG_CUTOUT) != 0 && joins(first);
	}

	@Override
	public void sectionStored(long section, ByteBuffer mesh, int vertexCount, ByteBuffer blended, int blendedCount) {
		int quads = vertexCount / 4;
		long from = mesh == null ? 0 : MemoryUtil.memAddress(mesh);
		// the blended quads that colour light: not water, which is dealt with by itself, nor a portal
		long blendedFrom = blended == null ? 0 : MemoryUtil.memAddress0(blended);
		int blendedQuads = blended == null ? 0 : blendedCount / 4, tinted = 0;
		for (int quad = 0; quad < blendedQuads; quad++)
			if ((MemoryUtil.memGetByte(blendedFrom + (long) quad * 4 * TerrainVertex.BYTES + 19) & (TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_RIFT)) == 0)
				tinted++;
		// (Clear glass that joins up with more of the same has no frame drawn along the join; nor does it cast the
		// frame's thin shadow: such quads are left out, glass with no join keeping its frame and the shadow of it.)
		int holed = 0, left = 0, given = quads;
		for (int quad = 0; quad < given; quad++) {
			long first = from + (long) quad * 4 * TerrainVertex.BYTES;
			if (joinedGlass(first))
				left++;
			else if ((MemoryUtil.memGetByte(first + 19) & TerrainVertex.FLAG_CUTOUT) != 0)
				holed++;
		}
		int solid = quads - holed - left;
		holed += tinted;
		quads += tinted - left;
		int ticket = ++nextTicket;
		tickets.put(section, Integer.valueOf(ticket));
		if (quads == 0 || quads > indexedQuads) {
			retire(held.remove(section));
			return;
		}
		// the solid quads first, then those with holes: the two are separate geometries of the one structure
		long bytesAt = MemoryUtil.nmemAlloc((long) quads * 4 * VERTEX_BYTES);
		int solidAt = 0, holedAt = solid;
		for (int quad = 0; quad < given; quad++) {
			long first = from + (long) quad * 4 * TerrainVertex.BYTES;
			if (joinedGlass(first))
				continue;
			boolean hasHoles = (MemoryUtil.memGetByte(first + 19) & TerrainVertex.FLAG_CUTOUT) != 0;
			// A thing that gives light casts no shadow of the sun's where it is as bright as what is round it or brighter
			// (the owner: "torches wouldn't cast shadows, they are a light source", "only if they are lighter or the same
			// as the area around them"). The mesh does not say which quads are a light's own; they are known as quads with
			// holes (torches, lanterns, fires, lamps' models) lit by block light of thirteen or more, more than the sky
			// light there. Marked, not left out: the same quads shape the light that the thing itself gives.
			int blockLight = MemoryUtil.memGetByte(first + 16) & 0xFF, skyLight = MemoryUtil.memGetByte(first + 17) & 0xFF;
			int marks = MemoryUtil.memGetByte(first + 19) & 0xFF | (hasHoles && blockLight >= 13 * 16 && blockLight > skyLight ? MARK_OWN_LIGHT : 0)
				| blockLight >> 5 << 10 | skyLight >> 5 << 13;
			long to = bytesAt + (long) (hasHoles ? holedAt++ : solidAt++) * 4 * VERTEX_BYTES;
			for (int corner = 0; corner < 4; corner++) {
				long vertex = first + (long) corner * TerrainVertex.BYTES, out = to + (long) corner * VERTEX_BYTES;
				MemoryUtil.memPutInt(out, MemoryUtil.memGetInt(vertex));
				MemoryUtil.memPutShort(out + 4, MemoryUtil.memGetShort(vertex + 4));
				MemoryUtil.memPutShort(out + 6, (short) marks);
				MemoryUtil.memPutInt(out + 8, MemoryUtil.memGetInt(vertex + 8));
				MemoryUtil.memPutInt(out + 12, MemoryUtil.memGetInt(vertex + 12));
			}
		}
		for (int quad = 0; quad < blendedQuads; quad++) {
			long first = blendedFrom + (long) quad * 4 * TerrainVertex.BYTES;
			int flags = MemoryUtil.memGetByte(first + 19) & 0xFF;
			if ((flags & (TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_RIFT)) != 0)
				continue;
			long to = bytesAt + (long) holedAt++ * 4 * VERTEX_BYTES;
			for (int corner = 0; corner < 4; corner++) {
				long vertex = first + (long) corner * TerrainVertex.BYTES, out = to + (long) corner * VERTEX_BYTES;
				MemoryUtil.memPutInt(out, MemoryUtil.memGetInt(vertex));
				MemoryUtil.memPutShort(out + 4, MemoryUtil.memGetShort(vertex + 4));
				// (stained glass that joins up colours the light evenly: its frame's darker line is not in it)
				MemoryUtil.memPutShort(out + 6, (short) (flags | MARK_TINTS | (joins(first) ? MARK_EVEN : 0)));
				MemoryUtil.memPutInt(out + 8, MemoryUtil.memGetInt(vertex + 8));
				MemoryUtil.memPutInt(out + 12, MemoryUtil.memGetInt(vertex + 12));
			}
		}
		waiting.add(new Waiting(section, bytesAt, quads * 4 * VERTEX_BYTES, solid, holed, ticket));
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
			// The images are made a whole number of 256 pixels each way. The two APIs lay an image's memory out in tiles in
			// different orders, and what one stores at a pixel the other finds at some pixel: but only among whole tiles.
			// In the part-tiles along the last rows of an image that was the frame's own size, some pixels one API wrote
			// were ones the other never visited, and the picture had a row of pale rectangles along its top.
			paddedWidth = width + 255 & ~255;
			paddedHeight = height + 255 & ~255;
			// one image, read and written by both: the rays' starts go in, the answers come back in their places
			raysImage = vulkan.createSharedColourImage(paddedWidth, paddedHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
			// (the fill leaves the image in the layout in which it changes hands)
			vulkan.fill(raysImage, 0, 0, 0, 0, null, null);
			raysView = view(raysImage.image(), VK_FORMAT_R32G32B32A32_SFLOAT);
			// and a second, made exactly as the first is, for the mirrored rays
			mirrorImage = vulkan.createSharedColourImage(paddedWidth, paddedHeight, VK_FORMAT_R32G32B32A32_SFLOAT);
			vulkan.fill(mirrorImage, 0, 0, 0, 0, null, null);
			mirrorView = view(mirrorImage.image(), VK_FORMAT_R32G32B32A32_SFLOAT);
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(2, stack);
				writes.get(0).sType$Default().dstSet(set).dstBinding(1).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
					.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(raysView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
				writes.get(1).sType$Default().dstSet(set).dstBinding(5).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_IMAGE).descriptorCount(1)
					.pImageInfo(VkDescriptorImageInfo.calloc(1, stack).imageView(mirrorView).imageLayout(VK_IMAGE_LAYOUT_GENERAL));
				vkUpdateDescriptorSets(device, writes, null);
			}
			// 0x8814 is GL_RGBA32F: the same format as OpenGL names it
			glRays = Gl46Sharing.importColourTexture(raysImage.memoryHandle(), raysImage.memoryBytes(), paddedWidth, paddedHeight, 0x8814);
			raysTexture = gfx.importTexture("traced light: rays", glRays.id());
			glMirror = Gl46Sharing.importColourTexture(mirrorImage.memoryHandle(), mirrorImage.memoryBytes(), paddedWidth, paddedHeight, 0x8814);
			mirrorTexture = gfx.importTexture("traced light: mirrored rays", glMirror.id());
		}
		return raysTexture;
	}

	@Override
	public GpuTexture mirrorImage() {
		return closed ? null : mirrorTexture;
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
		if (raysImage == null)
			return;
		waitForAll();
		glRays.close();
		glMirror.close();
		vkDestroyImageView(device, raysView, null);
		vkDestroyImageView(device, mirrorView, null);
		vulkan.destroy(raysImage);
		vulkan.destroy(mirrorImage);
		raysImage = mirrorImage = null;
		raysTexture = mirrorTexture = null;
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
	public GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY, float cameraFractionZ,
		float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount, float[] mirrorLight) {
		if (closed || raysImage == null)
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
			// Nothing of this frame's may begin until everything of the last frame's has finished: the top-level structure,
			// the scratch memory and the slabs are written again by this frame.
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
				VkMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
					.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_SHADER_READ_BIT
						| VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_TRANSFER_READ_BIT),
				null, null);
			build(commandBuffer, slot);
			if (entitiesChanged) {
				entitiesChanged = false;
				entityQuadsBuilt = entityQuads;
				if (entityQuads > 0) {
					MemoryUtil.memCopy(entityScratch, entityVerticesAt + (long) slot * MOST_ENTITY_QUADS * 4 * ENTITY_VERTEX_BYTES, (long) entityQuads * 4 * ENTITY_VERTEX_BYTES);
					VkAccelerationStructureBuildGeometryInfoKHR.Buffer entityBuild = entityBuild(stack, entityGeometry(stack, slot, entityQuads));
					entityBuild.get(0).dstAccelerationStructure(entityStructure);
					entityBuild.get(0).scratchData().deviceAddress(entityBuildScratchAddress);
					VkAccelerationStructureBuildRangeInfoKHR.Buffer entityRange = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(entityQuads * 2);
					vkCmdBuildAccelerationStructuresKHR(commandBuffer, entityBuild, stack.pointers(entityRange.address()));
					vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0,
						VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
							.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR),
						null, null);
				}
			}

			long t2 = System.nanoTime();
			// the top-level structure: every section that has a structure, placed relative to the camera; and beside it, for
			// each, where its vertices are, for a ray that needs to know what it has met
			int count = 0;
			// (Written in ordinary memory and copied over in one go: written field by field into the memory the GPU reads,
			// four thousand of these took 1.6 ms.)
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
				Held one = entry.getValue();
				long tableEntry = tableScratch + (long) count * TABLE_ENTRY_BYTES;
				MemoryUtil.memPutLong(tableEntry, one.vertexAddress);
				MemoryUtil.memPutInt(tableEntry + 8, one.solidQuads * 4);
				MemoryUtil.memPutInt(tableEntry + 12, 0);
				VkAccelerationStructureInstanceKHR instance = placed.get(count);
				MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
				instance.transform()
					.matrix(0, scale).matrix(3, SectionKey.x(section) * 16 - cameraBlockX + TerrainVertex.POSITION_MIN - cameraFractionX)
					.matrix(5, scale).matrix(7, SectionKey.y(section) * 16 - cameraBlockY + TerrainVertex.POSITION_MIN - cameraFractionY)
					.matrix(10, scale).matrix(11, SectionKey.z(section) * 16 - cameraBlockZ + TerrainVertex.POSITION_MIN - cameraFractionZ);
				instance.instanceCustomIndex(count).mask(0x01).flags(0).accelerationStructureReference(one.structureAddress);
				count++;
			}
			// The entities, placed where they were taken relative to where the camera is now. Their own bit of the mask:
			// rays that only ask whether the light is stopped meet them; rays that ask what a thing looks like (mirrored,
			// bounced) pass them by, their vertices being positions and nothing more. Every face of theirs stops a ray,
			// whichever way it is wound.
			if (entityQuadsBuilt > 0 && count < MOST_INSTANCES) {
				MemoryUtil.memSet(tableScratch + (long) count * TABLE_ENTRY_BYTES, 0, TABLE_ENTRY_BYTES);
				VkAccelerationStructureInstanceKHR instance = placed.get(count);
				MemoryUtil.memSet(instance.address(), 0, VkAccelerationStructureInstanceKHR.SIZEOF);
				instance.transform()
					.matrix(0, 1).matrix(3, (float) (entityAnchorX - cameraX))
					.matrix(5, 1).matrix(7, (float) (entityAnchorY - cameraY))
					.matrix(10, 1).matrix(11, (float) (entityAnchorZ - cameraZ));
				instance.instanceCustomIndex(count).mask(0x02).flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
					.accelerationStructureReference(entityStructureAddress);
				count++;
			}
			MemoryUtil.memCopy(instancesScratch, instancesAt + (long) slot * MOST_INSTANCES * VkAccelerationStructureInstanceKHR.SIZEOF,
				(long) count * VkAccelerationStructureInstanceKHR.SIZEOF);
			MemoryUtil.memCopy(tableScratch, tableAt + (long) slot * MOST_INSTANCES * TABLE_ENTRY_BYTES, (long) count * TABLE_ENTRY_BYTES);
			int lit = Math.min(lightCount, MOST_LIGHTS);
			long lightsTo = lightsAt + (long) slot * (MOST_LIGHTS + 1) * 16;
			for (int i = 0; i < lit * 4; i++)
				MemoryUtil.memPutFloat(lightsTo + i * 4L, lightPlaces[i]);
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
				push.putFloat(0, towardsLightX).putFloat(4, towardsLightY).putFloat(8, towardsLightZ).putFloat(12, frame & 255);
				push.putInt(16, slot * MOST_INSTANCES).putInt(20, slot * (MOST_LIGHTS + 1)).putInt(24, lit).putInt(28, mirrorLight != null ? (int) mirrorLight[10] : 0);
				for (int i = 0; i < 9; i++)
					push.putFloat(32 + (i / 3) * 16 + (i % 3) * 4, mirrorLight != null ? mirrorLight[i] : 0);
				push.putFloat(44, mirrorLight != null ? mirrorLight[9] : 0).putFloat(60, 0).putFloat(76, 0);
				vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
				vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null);
				vkCmdPushConstants(commandBuffer, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
				vkCmdDispatch(commandBuffer, paddedWidth / 8, paddedHeight / 8, 1);
			}
			check(vkEndCommandBuffer(commandBuffer), "ending a command buffer");

			VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commandBuffer));
			if (tracing) {
				// OpenGL says it has finished storing the rays' starts; Vulkan starts when the GPU has; and says when it is done
				glToVulkan.signal(glRays, glMirror);
				submit.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(toVulkan.semaphore()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
					.pSignalSemaphores(stack.longs(toOpenGl.semaphore()));
			}
			check(vkQueueSubmit(vulkan.queue(), submit, fences[slot]), "submitting the frame's rays");
			fenceInUse[slot] = true;
			long t4 = System.nanoTime();
			if (tracing)
				glToOpenGl.waitFor(glRays, glMirror);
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

	/** Sends waiting sections' vertices to the GPU and builds their structures, as many as this frame has room for. */
	private void build(VkCommandBuffer commandBuffer, int slot) {
		if (waiting.isEmpty())
			return;
		long stagingSlot = STAGING_BYTES / FRAMES, stagingFrom = slot * stagingSlot;
		int most = Math.min(waiting.size(), MOST_BUILDS_A_FRAME);
		// (two geometries a section at most: its solid quads, and those with holes)
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(most * 2);
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds = VkAccelerationStructureBuildGeometryInfoKHR.calloc(most);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(most * 2);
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
					int totalQuads = next.solidQuads + next.holedQuads, parts = 0;
					int[] primitives = new int[2];
					for (int part = 0; part < 2; part++) {
						int quads = part == 0 ? next.solidQuads : next.holedQuads;
						if (quads == 0)
							continue;
						VkAccelerationStructureGeometryKHR geometry = geometries.get(count * 2 + parts).sType$Default()
							.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
							// (a quad that colours the light must be asked about once, not twice)
							.flags(part == 0 ? VK_GEOMETRY_OPAQUE_BIT_KHR : org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
						geometry.geometry().triangles().sType$Default()
							.vertexFormat(VK_FORMAT_R16G16B16A16_UNORM)
							.vertexStride(VERTEX_BYTES)
							.maxVertex(totalQuads * 4 - 1)
							.indexType(VK_INDEX_TYPE_UINT32);
						geometry.geometry().triangles().indexData().deviceAddress(indicesAddress);
						ranges.get(count * 2 + parts).primitiveCount(quads * 2).primitiveOffset(0).firstVertex(part == 0 ? 0 : next.solidQuads * 4).transformOffset(0);
						primitives[parts] = quads * 2;
						parts++;
					}
					VkAccelerationStructureBuildGeometryInfoKHR build = builds.get(count).sType$Default()
						.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
						.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
						.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
						.pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(count * 2), parts))
						.geometryCount(parts);
					vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build,
						parts == 2 ? each.ints(primitives[0], primitives[1]) : each.ints(primitives[0]), sizes);
					long scratchNeeded = sizes.buildScratchSize() + 255 & ~255L;
					if (scratched + scratchNeeded > SCRATCH_BYTES)
						break;

					Held made = new Held();
					made.solidQuads = next.solidQuads;
					made.holedQuads = next.holedQuads;
					made.vertexBytes = next.bytes;
					long[] vertexAt = vertices.allocate(next.bytes);
					made.vertexBlock = (int) vertexAt[0];
					made.vertexOffset = vertexAt[1];
					made.vertexAddress = vertices.addressOf(made.vertexBlock) + made.vertexOffset;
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
					for (int part = 0; part < parts; part++)
						geometries.get(count * 2 + part).geometry().triangles().vertexData().deviceAddress(made.vertexAddress);
					build.dstAccelerationStructure(made.structure);
					build.scratchData().deviceAddress(scratchAddress + scratched);
					rangePointers.put(count, ranges.address(count * 2));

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
	}

	@Override
	public String stats() {
		long quads = 0;
		for (Held section : held.values())
			quads += section.solidQuads + section.holedQuads;
		double frames = Math.max(spentFrames, 1) * 1.0e6;
		String said = String.format(Locale.ROOT,
			"traced light: %,d sections (%,d triangles) held, %,d waiting, %,d built in all; %d MB of vertices, %d MB of structures; CPU ms a frame: %.3f waiting for an "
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
		vkDestroyAccelerationStructureKHR(device, entityStructure, null);
		vkUnmapMemory(device, entityVertices[1]);
		MemoryUtil.nmemFree(entityScratch);
		vkDestroyDescriptorPool(device, pool, null);
		vkDestroyPipeline(device, pipeline, null);
		vkDestroyPipelineLayout(device, pipelineLayout, null);
		vkDestroyDescriptorSetLayout(device, setLayout, null);
		vkDestroyShaderModule(device, module, null);
		vkDestroySampler(device, sampler, null);
		destroyAtlas();
		for (long fence : fences)
			vkDestroyFence(device, fence, null);
		glToVulkan.close();
		glToOpenGl.close();
		vulkan.destroy(toVulkan);
		vulkan.destroy(toOpenGl);
		vkUnmapMemory(device, staging[1]);
		vkUnmapMemory(device, instances[1]);
		vkUnmapMemory(device, table[1]);
		vkUnmapMemory(device, lights[1]);
		MemoryUtil.nmemFree(instancesScratch);
		MemoryUtil.nmemFree(tableScratch);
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

		// a section's vertices: four words each (x and y; z and marks; place in the atlas; tint)
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer Vertices {
			uint word[];
		};

		layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
		layout(set = 0, binding = 1, rgba32f) uniform image2D rays;
		layout(set = 0, binding = 2) uniform sampler2D atlas;
		// for each section placed this frame: xy the address of its vertices, z the first vertex of its quads with holes
		layout(set = 0, binding = 3, std430) readonly buffer Table {
			uvec4 section[];
		};
		// xyz: where each light source is, relative to the camera, w: how far its light reaches
		layout(set = 0, binding = 4, std430) readonly buffer Lights {
			vec4 light[];
		};
		// the mirrored rays: where each begins and which way it goes; and, written back, what it found
		layout(set = 0, binding = 5, rgba32f) uniform image2D mirror;
		layout(push_constant) uniform Frame {
			vec4 towardsSun;   // w: the frame's number, for the grain
			ivec4 bases;       // x: this frame's first table entry, y: its first light, z: how many lights, w: 1 for mirrored rays
			vec4 sunLight;     // the sun's or moon's light, as the lighting pass has it
			vec4 overhead;     // the colour of the sky overhead, as the screen has it
			vec4 horizon;      // and of the horizon
		} frame;

		const uint MARK_OWN_LIGHT = 0x100u;
		const uint MARK_TINTS = 0x200u;
		const bool DEBUG_MIRROR = %DEBUG_MIRROR%;

		float hash(vec3 p) {
			p = fract(p * vec3(0.1031, 0.1030, 0.0973));
			p += dot(p, p.yzx + 33.33);
			return fract((p.x + p.y) * p.z);
		}

		// What the stained glass a ray has passed through has made of its light, since this was last set to white.
		vec3 tintSeen = vec3(1.0);

		// Whether the quad a ray has met is solid where it met it, and the quad's marks. Only asked of quads with holes.
		bool solidThere(rayQueryEXT query, out uint marks) {
			uvec4 entry = section[frame.bases.x + rayQueryGetIntersectionInstanceCustomIndexEXT(query, false)];
			Vertices vertices = Vertices(entry.xy);
			int primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, false);
			uint first = entry.z + uint(primitive >> 1) * 4u;
			uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);
			vec2 across = rayQueryGetIntersectionBarycentricsEXT(query, false);
			vec3 share = vec3(1.0 - across.x - across.y, across.x, across.y);
			vec2 place = vec2(0.0);
			for (int i = 0; i < 3; i++) {
				uint squeezed = vertices.word[(first + corner[i]) * 4u + 2u];
				place += share[i] * vec2(squeezed & 0xFFFFu, squeezed >> 16);
			}
			marks = vertices.word[first * 4u + 1u] >> 16;
			// (stained glass that joins up: its colour from the middle of its texture, between two opposite corners)
			if ((marks & 0x600u) == 0x600u) {
				uint one = vertices.word[first * 4u + 2u], other = vertices.word[(first + 2u) * 4u + 2u];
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
		bool blocked(vec3 from, vec3 towards, float reach, bool culling, bool sun) {
			rayQueryEXT query;
			// (mask 3: terrain and entities alike stop the light)
			rayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | (culling ? gl_RayFlagsCullBackFacingTrianglesEXT : 0u), 0x03u, from, 0.0, towards,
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

		// What a ray meets first: its own colour (linear), which way it faces, a place just off it, its marks, and how
		// far off it is. False where the ray meets nothing.
		bool meet(vec3 from, vec3 way, float reach, out vec3 colour, out vec3 normal, out vec3 there, out uint marks, out float far) {
			rayQueryEXT query;
			// (mask 1: terrain only; an entity's vertices say nothing of how it looks)
			rayQueryInitializeEXT(query, world, 0u, 0x01u, from, 0.0, way, reach);
			while (rayQueryProceedEXT(query)) {
				if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
					uint candidate;
					if (solidThere(query, candidate))
						rayQueryConfirmIntersectionEXT(query);
				}
			}
			if (rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionNoneEXT)
				return false;
			uvec4 entry = section[frame.bases.x + rayQueryGetIntersectionInstanceCustomIndexEXT(query, true)];
			Vertices vertices = Vertices(entry.xy);
			int primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, true);
			// (a section's quads with holes are its second geometry when it has solid ones too, and its only one when it
			// has none: either way they begin at the vertex the table gives, which is then nought)
			uint first = (rayQueryGetIntersectionGeometryIndexEXT(query, true) == 0 ? 0u : entry.z) + uint(primitive >> 1) * 4u;
			uvec3 corner = (primitive & 1) == 0 ? uvec3(0u, 1u, 2u) : uvec3(0u, 2u, 3u);
			vec2 across = rayQueryGetIntersectionBarycentricsEXT(query, true);
			vec3 share = vec3(1.0 - across.x - across.y, across.x, across.y);
			vec2 place = vec2(0.0);
			vec3 at[3];
			for (int i = 0; i < 3; i++) {
				uint v = (first + corner[i]) * 4u;
				uint xy = vertices.word[v], zm = vertices.word[v + 1u], uv = vertices.word[v + 2u];
				at[i] = vec3(xy & 0xFFFFu, xy >> 16, zm & 0xFFFFu);
				place += share[i] * vec2(uv & 0xFFFFu, uv >> 16);
			}
			marks = vertices.word[first * 4u + 1u] >> 16;
			uint tint = vertices.word[first * 4u + 3u];
			normal = normalize(cross(at[1] - at[0], at[2] - at[0]));
			if (dot(normal, way) > 0.0)
				normal = -normal;
			colour = pow(texelFetch(atlas, ivec2(place / 65535.0 * vec2(textureSize(atlas, 0))), 0).rgb * vec3(tint & 255u, tint >> 8 & 255u, tint >> 16 & 255u) / 255.0, vec3(2.2));
			far = rayQueryGetIntersectionTEXT(query, true);
			there = from + way * far + normal * 0.03;
			return true;
		}

		// The sun's or moon's own light on a place, where it reaches it.
		vec3 sunOn(vec3 there, vec3 normal) {
			vec3 sun = frame.towardsSun.xyz;
			float facing = max(dot(normal, sun), 0.0);
			if (facing <= 0.0 || max(frame.sunLight.r, max(frame.sunLight.g, frame.sunLight.b)) <= 0.0 || blocked(there, sun, 1024.0, false, true))
				return vec3(0.0);
			return frame.sunLight.rgb * facing;
		}

		// What a mirrored ray brings back: the nearest thing along it, lit by the sun where the sun reaches it and by the
		// sky and the lamps as far as its own light levels say; nothing (alpha 0) where the ray goes off into the sky.
		bool mirrored(ivec2 pixel) {
			vec4 start = imageLoad(mirror, pixel);
			if (start.w < 0.5)
				return false;
			uint squeezed = uint(start.w - 1.0 + 0.5);
			vec3 way = unpackNormal(vec2(squeezed & 2047u, squeezed >> 11 & 2047u) / 2047.0 * 2.0 - 1.0);
			vec3 colour, normal, there;
			uint marks;
			float far;
			if (!meet(start.xyz, way, 256.0, colour, normal, there, marks, far)) {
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
			if (meet(place, way, 48.0, colour, hitNormal, there, marks, far))
				came = colour * sunOn(there, hitNormal);
			imageStore(mirror, pixel, vec4(came, 2.0));
		}

		void main() {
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
			float arrives = 1.0;
			vec3 sunTint = vec3(1.0);
			if (dot(normal, sun) > -0.05) {
				vec3 side = normalize(cross(sun, abs(sun.y) < 0.9 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0))), up = cross(sun, side);
				float turn = grain * 6.2831853;
				const float WIDE = 0.018;
				tintSeen = vec3(1.0);
				float middle = blocked(place, sun, 1024.0, false, true) ? 0.0 : 1.0;
				sunTint = tintSeen;
				float edge = blocked(place, normalize(sun + (side * cos(turn) + up * sin(turn)) * WIDE), 1024.0, false, true) ? 0.0 : 1.0;
				arrives = (middle + edge) * 0.5;
				if (middle != edge) {
					float third = blocked(place, normalize(sun + (side * cos(turn + 2.1) + up * sin(turn + 2.1)) * WIDE), 1024.0, false, true) ? 0.0 : 1.0;
					float fourth = blocked(place, normalize(sun + (side * cos(turn + 4.2) + up * sin(turn + 4.2)) * WIDE * 0.5), 1024.0, false, true) ? 0.0 : 1.0;
					arrives = (middle + edge + third + fourth) * 0.25;
				}
			}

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
				if (far < 0.06 || !blocked(from, way / far, far - 0.05, true, false)) {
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
