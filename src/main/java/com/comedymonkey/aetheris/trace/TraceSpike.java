package com.comedymonkey.aetheris.trace;

import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryBarrier;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.vk.AccelerationStructure;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ComputePipeline;
import com.comedymonkey.aetheris.gfx.vk.DescriptorBinding;
import com.comedymonkey.aetheris.gfx.vk.DescriptorLayout;
import com.comedymonkey.aetheris.gfx.vk.DescriptorSet;
import com.comedymonkey.aetheris.gfx.vk.ImageView;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanShaderCompiler;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * A measurement, not a part of the engine: what hardware ray tracing would cost for terrain the size the engine
 * draws, on this machine (docs/architecture/10-phase-plan.md, Vulkan track, steps V2 and V3). Run on request
 * ({@code -Daetheris.devTraceSpike=true}) when the engine switches on, and reported in the log.
 * <p>
 * It makes a stretch of stepped ground like the game's (columns of whole-block height, a top and the sides that show),
 * {@value #SIDE} blocks square, and from it:
 * <ol>
 * <li>one bottom-level acceleration structure for each 16 by 16 chunk of it, as the engine would keep one for each
 * section, timed all together (entering a world) and eight at a time (the sections that change in a frame);</li>
 * <li>a top-level structure over all of them, timed (it is rebuilt whenever anything moves);</li>
 * <li>a compute shader that sends rays through it for every pixel of a picture the size of the screen, with ray
 * queries, timed for one ray a pixel, two, and six;</li>
 * <li>a check that the rays hit what they should: rays sent straight down on known columns must travel exactly as far
 * as the column's height says.</li>
 * </ol>
 * The picture is a shared image, the kind OpenGL can read, so what is timed includes writing into such an image.
 * Handing it to OpenGL is not repeated here: integration.CrossApiCheck does that and times it.
 */
public final class TraceSpike {
	/** The ground is this many blocks square: 64 chunks a side, 4,096 chunks. */
	static final int SIDE = 1024;
	private static final int CHUNK = 16, CHUNKS = SIDE / CHUNK;
	/** Bottom-level structures are built this many to a command, each with scratch memory of its own. */
	private static final int BATCH = 128;
	private static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private final VulkanDevice vulkan;
	private final VkDevice device;
	private final List<Buffer> buffers = new ArrayList<>();

	private TraceSpike(VulkanDevice vulkan) {
		this.vulkan = vulkan;
		this.device = vulkan.device();
	}

	/** The height of the ground at a column, in whole blocks: rolling hills with terraces, as the game's are. */
	static int height(int x, int z) {
		return (int) Math.floor(24 + 14 * Math.sin(x * 0.013) * Math.cos(z * 0.017) + 8 * Math.sin((x + z) * 0.05) + 3 * Math.sin(x * 0.21) * Math.sin(z * 0.19));
	}

	/**
	 * Runs the measurement.
	 *
	 * @param width  the picture's size in pixels
	 * @return what was found, a line for each part
	 */
	public static List<String> run(VulkanDevice vulkan, int width, int height) {
		List<String> lines = new ArrayList<>();
		if (!vulkan.rayTracing()) {
			lines.add("ray tracing spike: not run, the device has no ray tracing");
			return lines;
		}
		TraceSpike spike = new TraceSpike(vulkan);
		try {
			spike.measure(width, height, lines);
		} catch (RuntimeException | OutOfMemoryError e) {
			// (a measurement must never stop the engine starting)
			lines.add("ray tracing spike: FAILED, " + e);
		} finally {
			spike.free();
		}
		return lines;
	}

	private void measure(int width, int height, List<String> lines) {
		// ---- the ground, as triangles
		int[] heights = new int[SIDE * SIDE];
		for (int z = 0; z < SIDE; z++)
			for (int x = 0; x < SIDE; x++)
				heights[z * SIDE + x] = height(x, z);
		int[] chunkQuads = new int[CHUNKS * CHUNKS];
		long quads = 0;
		for (int z = 0; z < SIDE; z++)
			for (int x = 0; x < SIDE; x++) {
				int count = 1 + sides(heights, x, z);
				chunkQuads[(z / CHUNK) * CHUNKS + x / CHUNK] += count;
				quads += count;
			}
		long vertexBytes = quads * 4 * 12, indexBytes = quads * 6 * 4;
		Buffer vertexStage = buffer("trace spike: vertex upload", vertexBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		Buffer indexStage = buffer("trace spike: index upload", indexBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		long vertexAt = vertexStage.mappedAddress(), indexAt = indexStage.mappedAddress();
		int[] chunkFirstIndex = new int[CHUNKS * CHUNKS];
		long quad = 0;
		for (int chunkZ = 0; chunkZ < CHUNKS; chunkZ++)
			for (int chunkX = 0; chunkX < CHUNKS; chunkX++) {
				chunkFirstIndex[chunkZ * CHUNKS + chunkX] = (int) (quad * 6);
				for (int z = chunkZ * CHUNK; z < (chunkZ + 1) * CHUNK; z++)
					for (int x = chunkX * CHUNK; x < (chunkX + 1) * CHUNK; x++) {
						int top = heights[z * SIDE + x];
						quad = quad(vertexAt, indexAt, quad, x, top, z, x, top, z + 1, x + 1, top, z + 1, x + 1, top, z);
						if (x > 0 && heights[z * SIDE + x - 1] < top)
							quad = quad(vertexAt, indexAt, quad, x, heights[z * SIDE + x - 1], z, x, heights[z * SIDE + x - 1], z + 1, x, top, z + 1, x, top, z);
						if (x < SIDE - 1 && heights[z * SIDE + x + 1] < top)
							quad = quad(vertexAt, indexAt, quad, x + 1, heights[z * SIDE + x + 1], z, x + 1, top, z, x + 1, top, z + 1, x + 1, heights[z * SIDE + x + 1], z + 1);
						if (z > 0 && heights[(z - 1) * SIDE + x] < top)
							quad = quad(vertexAt, indexAt, quad, x, heights[(z - 1) * SIDE + x], z, x, top, z, x + 1, top, z, x + 1, heights[(z - 1) * SIDE + x], z);
						if (z < SIDE - 1 && heights[(z + 1) * SIDE + x] < top)
							quad = quad(vertexAt, indexAt, quad, x, heights[(z + 1) * SIDE + x], z + 1, x + 1, heights[(z + 1) * SIDE + x], z + 1, x + 1, top, z + 1, x, top, z + 1);
					}
			}
		Buffer vertices = buffer("trace spike: vertices", vertexBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		Buffer indices = buffer("trace spike: indices", indexBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		vulkan.runAndWait(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commands, vertexStage.handle(), vertices.handle(), VkBufferCopy.calloc(1, stack).size(vertexBytes));
				vkCmdCopyBuffer(commands, indexStage.handle(), indices.handle(), VkBufferCopy.calloc(1, stack).size(indexBytes));
			}
		});
		long vertexAddress = vertices.deviceAddress(), indexAddress = indices.deviceAddress();
		int vertexCount = (int) (quads * 4);
		lines.add(String.format(Locale.ROOT, "ray tracing spike: ground %d blocks square, %,d triangles in %,d chunks (%d MB of vertices and indices)",
			SIDE, quads * 2, CHUNKS * CHUNKS, (vertexBytes + indexBytes) >> 20));

		// ---- whether the engine's own vertices could be built from as they are
		// (mesh.TerrainVertex: the position is three unsigned 16-bit numbers, then a fourth 16-bit number that is not
		// position; read as four, the fourth is ignored. If the card takes that form, structures can be built straight
		// from the terrain's vertex buffers with no second copy of the positions.)
		try (MemoryStack stack = MemoryStack.stackPush()) {
			org.lwjgl.vulkan.VkFormatProperties format = org.lwjgl.vulkan.VkFormatProperties.calloc(stack);
			StringBuilder taken = new StringBuilder();
			int[] formats = {VK_FORMAT_R16G16B16A16_UNORM, VK_FORMAT_R16G16B16_UNORM, VK_FORMAT_R16G16B16A16_SNORM, VK_FORMAT_R32G32B32_SFLOAT};
			String[] names = {"four unsigned 16-bit", "three unsigned 16-bit", "four signed 16-bit", "three 32-bit floats"};
			for (int i = 0; i < formats.length; i++) {
				vkGetPhysicalDeviceFormatProperties(vulkan.physical(), formats[i], format);
				taken.append(i == 0 ? "" : ", ").append(names[i]).append(
					(format.bufferFeatures() & VK_FORMAT_FEATURE_ACCELERATION_STRUCTURE_VERTEX_BUFFER_BIT_KHR) != 0 ? ": yes" : ": no");
			}
			lines.add("  vertex positions the card builds structures from: " + taken);
		}

		// ---- a bottom-level structure for each chunk
		int count = CHUNKS * CHUNKS;
		VkAccelerationStructureGeometryKHR.Buffer geometries = VkAccelerationStructureGeometryKHR.calloc(count);
		VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds = VkAccelerationStructureBuildGeometryInfoKHR.calloc(count);
		VkAccelerationStructureBuildRangeInfoKHR.Buffer ranges = VkAccelerationStructureBuildRangeInfoKHR.calloc(count);
		AccelerationStructure[] structures = new AccelerationStructure[count];
		long[] structureAddress = new long[count];
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			long[] offsets = new long[count], bytes = new long[count];
			long storageBytes = 0, scratchMost = 0;
			IntBuffer primitives = stack.mallocInt(1);
			for (int i = 0; i < count; i++) {
				VkAccelerationStructureGeometryKHR geometry = geometries.get(i).sType$Default()
					.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR)
					.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
				geometry.geometry().triangles().sType$Default()
					.vertexFormat(VK_FORMAT_R32G32B32_SFLOAT)
					.vertexStride(12)
					.maxVertex(vertexCount - 1)
					.indexType(VK_INDEX_TYPE_UINT32);
				geometry.geometry().triangles().vertexData().deviceAddress(vertexAddress);
				geometry.geometry().triangles().indexData().deviceAddress(indexAddress);
				builds.get(i).sType$Default()
					.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR)
					.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
					.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
					.pGeometries(VkAccelerationStructureGeometryKHR.create(geometries.address(i), 1))
					.geometryCount(1);
				ranges.get(i).primitiveCount(chunkQuads[i] * 2).primitiveOffset(chunkFirstIndex[i] * 4).firstVertex(0).transformOffset(0);
				vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, builds.get(i), primitives.put(0, chunkQuads[i] * 2), sizes);
				offsets[i] = storageBytes;
				bytes[i] = sizes.accelerationStructureSize();
				// (a structure must begin at a multiple of 256 bytes in its buffer)
				storageBytes += bytes[i] + 255 & ~255L;
				scratchMost = Math.max(scratchMost, sizes.buildScratchSize());
			}
			long scratchSlot = scratchMost + 255 & ~255L;
			Buffer storage = buffer("trace spike: chunk structures", storageBytes,
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			Buffer scratch = buffer("trace spike: chunk build scratch", scratchSlot * BATCH + 256,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			long scratchAddress = scratch.deviceAddress() + 255 & ~255L;
			for (int i = 0; i < count; i++) {
				structures[i] = vulkan.createAccelerationStructure("trace spike: a chunk's structure", storage, offsets[i], bytes[i], false);
				builds.get(i).dstAccelerationStructure(structures[i].handle());
				builds.get(i).scratchData().deviceAddress(scratchAddress + (long) (i % BATCH) * scratchSlot);
				structureAddress[i] = structures[i].address();
			}
			PointerBuffer rangePointers = MemoryUtil.memAllocPointer(count);
			for (int i = 0; i < count; i++)
				rangePointers.put(i, ranges.address(i));
			try {
				long began = System.nanoTime();
				vulkan.runAndWait(commands -> buildBatches(commands, builds, rangePointers, 0, count));
				double all = (System.nanoTime() - began) / 1.0e6;
				double[] eight = new double[15];
				for (int run = 0; run < eight.length; run++) {
					// eight chunks from the middle of the ground, a different eight each time
					int first = count / 2 + run * 8;
					began = System.nanoTime();
					vulkan.runAndWait(commands -> buildBatches(commands, builds, rangePointers, first, 8));
					eight[run] = (System.nanoTime() - began) / 1.0e6;
				}
				lines.add(String.format(Locale.ROOT,
					"  bottom-level structures: all %,d built in %.0f ms (%.3f ms each; %d MB, not compacted); eight rebuilt in %.2f ms (median of %d, with the wait for the GPU)",
					count, all, all / count, storageBytes >> 20, median(eight), eight.length));
			} finally {
				MemoryUtil.memFree(rangePointers);
			}
		} finally {
			ranges.free();
			builds.free();
			geometries.free();
		}

		// ---- the top-level structure over them
		long instanceBytes = (long) count * VkAccelerationStructureInstanceKHR.SIZEOF;
		Buffer instanceStage = buffer("trace spike: instance upload", instanceBytes, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, true);
		long instancesAt = instanceStage.mappedAddress();
		VkAccelerationStructureInstanceKHR.Buffer instances = VkAccelerationStructureInstanceKHR.create(instancesAt, count);
		for (int i = 0; i < count; i++) {
			VkAccelerationStructureInstanceKHR instance = instances.get(i);
			// (the chunks' triangles are already where they belong in the world: each is placed without moving it)
			instance.transform().matrix(0, 1).matrix(5, 1).matrix(10, 1);
			instance.instanceCustomIndex(i).mask(0xFF).instanceShaderBindingTableRecordOffset(0).flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR)
				.accelerationStructureReference(structureAddress[i]);
		}
		Buffer instanceBuffer = buffer("trace spike: instances", instanceBytes, USE_BUILD_INPUT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		vulkan.runAndWait(commands -> {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				vkCmdCopyBuffer(commands, instanceStage.handle(), instanceBuffer.handle(), VkBufferCopy.calloc(1, stack).size(instanceBytes));
			}
		});
		AccelerationStructure world;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
				.geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR)
				.flags(VK_GEOMETRY_OPAQUE_BIT_KHR);
			geometry.geometry().instances().sType$Default().arrayOfPointers(false);
			geometry.geometry().instances().data().deviceAddress(instanceBuffer.deviceAddress());
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR)
				.flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
				.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR)
				.pGeometries(geometry)
				.geometryCount(1);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(device, VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(count), sizes);
			Buffer storage = buffer("trace spike: top-level structure", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			Buffer scratch = buffer("trace spike: top-level build scratch", sizes.buildScratchSize() + 256,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			world = vulkan.createAccelerationStructure("trace spike: top-level structure", storage, 0, sizes.accelerationStructureSize(), true);
			build.get(0).dstAccelerationStructure(world.handle());
			build.get(0).scratchData().deviceAddress(scratch.deviceAddress() + 255 & ~255L);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(count);
			PointerBuffer rangePointer = stack.pointers(range.address());
			double[] times = new double[15];
			for (int run = 0; run < times.length; run++) {
				long began = System.nanoTime();
				vulkan.runAndWait(commands -> vkCmdBuildAccelerationStructuresKHR(commands, build, rangePointer));
				times[run] = (System.nanoTime() - began) / 1.0e6;
			}
			lines.add(String.format(Locale.ROOT, "  top-level structure over %,d of them: built in %.2f ms (median of %d, with the wait), %d KB", count, median(times), times.length,
				sizes.accelerationStructureSize() >> 10));
		}

		// ---- rays
		VulkanDevice.SharedImage picture = vulkan.createSharedImage("trace spike: picture", width, height, false);
		VulkanDevice.SharedBuffer checks = vulkan.createSharedBuffer(new BufferDesc("trace spike: checks", 64, BufferUsage.GPU_ONLY, MemoryCategory.STAGING));
		ImageView view = null;
		try {
			// (the fill leaves the image in the layout a shader writes it in)
			vulkan.fill(picture, 0, 0, 0, 1, null, null);
			view = vulkan.createImageView("trace spike: picture", picture);
			int[][] probes = {{SIDE / 2, SIDE / 2}, {100, 900}, {777, 333}};
			boolean right = true;
			StringBuilder found = new StringBuilder();
			for (int extra : new int[] {0, 1, 5, 17}) {
				double[] times = trace(world, view, checks, width, height, extra, probes, 12, false);
				int[] travelled = vulkan.readInts(checks, probes.length);
				for (int i = 0; i < probes.length; i++) {
					float expected = 500 - height(probes[i][0], probes[i][1]), got = Float.intBitsToFloat(travelled[i]);
					if (Math.abs(expected - got) > 0.01f) {
						right = false;
						found.append(String.format(Locale.ROOT, " column %d,%d: expected %.2f, got %.2f;", probes[i][0], probes[i][1], expected, got));
					}
				}
				// (No rays-a-second figure is given. Only pixels that found ground send the further rays, and many of those
				// rays end within a hand's breadth, on the face they left; divided out, the figure flattered the card tenfold.)
				lines.add(String.format(Locale.ROOT, "  %d ray%s a pixel at %d by %d: %.2f ms (median of %d, with the wait)", 1 + extra, extra == 0 ? "" : "s", width, height,
					median(times), times.length));
			}
			// once more, not timed, counting what the rays found: the times above mean little if most rays met nothing
			vulkan.runAndWait(commands -> vkCmdFillBuffer(commands, checks.handle(), 0, VK_WHOLE_SIZE, 0));
			trace(world, view, checks, width, height, 1, probes, 1, true);
			int[] counted = vulkan.readInts(checks, 16);
			lines.add(String.format(Locale.ROOT, "  of %,d pixels, %,d found ground along the line of sight (the rest are sky), and %,d of those are in the sun's shadow",
				(long) width * height, Integer.toUnsignedLong(counted[8]), Integer.toUnsignedLong(counted[9])));
			lines.add(right ? "  rays sent straight down on three known columns travelled exactly as far as the ground's height says: passed"
				: "  rays on known columns: FAILED," + found);
		} finally {
			if (view != null)
				view.close();
			checks.close();
			picture.close();
			world.close();
			for (AccelerationStructure structure : structures)
				if (structure != null)
					structure.close();
		}
	}

	/** How many of a column's four sides show: those with a lower column beside them. */
	private static int sides(int[] heights, int x, int z) {
		int top = heights[z * SIDE + x], count = 0;
		if (x > 0 && heights[z * SIDE + x - 1] < top)
			count++;
		if (x < SIDE - 1 && heights[z * SIDE + x + 1] < top)
			count++;
		if (z > 0 && heights[(z - 1) * SIDE + x] < top)
			count++;
		if (z < SIDE - 1 && heights[(z + 1) * SIDE + x] < top)
			count++;
		return count;
	}

	/** Writes one quad, four corners in order round it, as four vertices and two triangles. */
	private static long quad(long vertexAt, long indexAt, long quad, float... corners) {
		long vertex = vertexAt + quad * 48, index = indexAt + quad * 24;
		for (int i = 0; i < 12; i++)
			MemoryUtil.memPutFloat(vertex + i * 4L, corners[i]);
		int first = (int) (quad * 4);
		MemoryUtil.memPutInt(index, first);
		MemoryUtil.memPutInt(index + 4, first + 1);
		MemoryUtil.memPutInt(index + 8, first + 2);
		MemoryUtil.memPutInt(index + 12, first);
		MemoryUtil.memPutInt(index + 16, first + 2);
		MemoryUtil.memPutInt(index + 20, first + 3);
		return quad + 1;
	}

	/** Builds a run of bottom-level structures, a batch to a command, each batch waiting for the one before (they share scratch memory). */
	private static void buildBatches(VkCommandBuffer commands, VkAccelerationStructureBuildGeometryInfoKHR.Buffer builds, PointerBuffer ranges, int first, int count) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack).sType$Default()
				.srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
				.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR | VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR);
			for (int at = first; at < first + count;) {
				// a batch ends where the scratch slots would come round again
				int size = Math.min(first + count - at, BATCH - at % BATCH);
				vkCmdBuildAccelerationStructuresKHR(commands, VkAccelerationStructureBuildGeometryInfoKHR.create(builds.address(at), size),
					MemoryUtil.memPointerBuffer(ranges.address(at), size));
				vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, 0, barrier,
					null, null);
				at += size;
			}
		}
	}

	/**
	 * Sends rays for every pixel of the picture, several times over, and times each.
	 *
	 * @param extra how many rays a pixel beyond the first: the first finds the ground along the line of sight, the
	 *              second goes from there towards the sun (a shadow), the rest go off in spread directions (as light
	 *              from all round, or a reflection, would)
	 */
	private double[] trace(AccelerationStructure world, ImageView view, VulkanDevice.SharedBuffer checks, int width, int height, int extra,
		int[][] probes, int runs, boolean counting) {
		DescriptorLayout layout = vulkan.descriptorLayout(
			new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
			new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
			new DescriptorBinding(2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
		// (each number of rays is a shader of its own; the device builds each once and keeps it)
		ByteBuffer spirv = VulkanShaderCompiler.compileCompute("trace spike", shader(extra, probes, counting));
		ComputePipeline pipeline;
		try {
			pipeline = vulkan.computePipeline("trace spike, " + (1 + extra) + " rays a pixel", spirv, layout, 0);
		} finally {
			MemoryUtil.memFree(spirv);
		}
		try (DescriptorSet set = vulkan.createDescriptorSet("trace spike", layout); MemoryStack stack = MemoryStack.stackPush()) {
			set.writeAccelerationStructure(0, world);
			set.writeStorageImage(1, view);
			set.writeBuffer(2, checks);
			double[] times = new double[runs];
			for (int run = 0; run < runs; run++) {
				long began = System.nanoTime();
				vulkan.runAndWait(commands -> {
					vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
					vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
					vkCmdDispatch(commands, (width + 7) / 8, (height + 7) / 8, 1);
				});
				times[run] = (System.nanoTime() - began) / 1.0e6;
			}
			return times;
		}
	}

	private static String shader(int extra, int[][] probes, boolean counting) {
		StringBuilder probing = new StringBuilder();
		for (int i = 0; i < probes.length; i++)
			probing.append(String.format(Locale.ROOT, "\t\ttravelled[%d] = floatBitsToUint(trace(vec3(%d.5, 500.0, %d.5), vec3(0.0, -1.0, 0.0), 1000.0, false));\n", i, probes[i][0],
				probes[i][1]));
		return String.format(Locale.ROOT, """
			#version 460
			#extension GL_EXT_ray_query : require
			layout(local_size_x = 8, local_size_y = 8) in;
			layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
			layout(set = 0, binding = 1, rgba8) uniform writeonly image2D picture;
			layout(set = 0, binding = 2) buffer Checks { uint travelled[16]; };

			const int EXTRA = %d;
			const bool COUNTING = %s;
			const vec3 EYE = vec3(%d.5, 70.0, %d.5);
			const vec3 SUN = vec3(0.45584, 0.79772, 0.39386);

			// how far a ray goes before it meets the ground, or less than nothing if it never does
			float trace(vec3 from, vec3 towards, float reach, bool any) {
				rayQueryEXT query;
				rayQueryInitializeEXT(query, world, gl_RayFlagsOpaqueEXT | (any ? gl_RayFlagsTerminateOnFirstHitEXT : 0u), 0xFFu, from, 0.001, towards, reach);
				while (rayQueryProceedEXT(query)) {}
				return rayQueryGetIntersectionTypeEXT(query, true) == gl_RayQueryCommittedIntersectionTriangleEXT ? rayQueryGetIntersectionTEXT(query, true) : -1.0;
			}

			float hash(vec2 p) {
				return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
			}

			void main() {
				ivec2 pixel = ivec2(gl_GlobalInvocationID.xy), size = imageSize(picture);
				if (pixel.x >= size.x || pixel.y >= size.y)
					return;
				vec2 across = (vec2(pixel) + 0.5) / vec2(size) * 2.0 - 1.0;
				vec3 forward = normalize(vec3(1.0, -0.22, 0.6)), right = normalize(cross(forward, vec3(0.0, 1.0, 0.0))), up = cross(right, forward);
				vec3 towards = normalize(forward + across.x * right * 0.7 * float(size.x) / float(size.y) - across.y * up * 0.7);
				float far = trace(EYE, towards, 4000.0, false);
				vec3 colour = vec3(0.5, 0.7, 1.0);
				if (far > 0.0) {
					vec3 at = EYE + towards * far - towards * 0.02;
					float light = 0.35;
					if (EXTRA >= 1)
						light = trace(at, SUN, 3000.0, true) < 0.0 ? 1.0 : 0.3;
					if (COUNTING) {
						atomicAdd(travelled[8], 1u);
						if (light < 0.5)
							atomicAdd(travelled[9], 1u);
					}
					float open = 0.0;
					for (int i = 1; i < EXTRA; i++) {
						float turn = 6.2831853 * hash(vec2(pixel) + float(i) * 7.3), lift = 0.2 + 0.8 * hash(vec2(pixel.yx) + float(i) * 3.1);
						vec3 way = normalize(vec3(cos(turn) * (1.0 - lift), lift, sin(turn) * (1.0 - lift)));
						open += trace(at, way, 48.0, true) < 0.0 ? 1.0 : 0.0;
					}
					if (EXTRA > 1)
						light *= 0.4 + 0.6 * open / float(EXTRA - 1);
					colour = vec3(0.45, 0.62, 0.30) * light;
				}
				imageStore(picture, pixel, vec4(colour, 1.0));
				if (pixel == ivec2(0)) {
			%s	}
			}
			""", extra, counting ? "true" : "false", SIDE / 2, SIDE / 2, probing);
	}

	private static double median(double[] values) {
		double[] sorted = values.clone();
		Arrays.sort(sorted);
		return sorted[sorted.length / 2];
	}

	/** A buffer with memory of its own, mapped when the CPU fills it. Closed with everything else when the measurement ends. */
	private Buffer buffer(String label, long bytes, int usage, boolean hostVisible) {
		Buffer made = vulkan.createBuffer(new BufferDesc(label, bytes, hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY,
			hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage);
		buffers.add(made);
		return made;
	}

	private void free() {
		vulkan.waitIdle();
		for (Buffer made : buffers)
			made.close();
		buffers.clear();
	}
}
