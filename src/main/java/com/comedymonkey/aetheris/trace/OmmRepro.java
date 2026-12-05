package com.comedymonkey.aetheris.trace;

import static org.lwjgl.vulkan.EXTOpacityMicromap.*;
import static org.lwjgl.vulkan.KHRAccelerationStructure.*;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkAccelerationStructureTrianglesOpacityMicromapEXT;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMicromapUsageEXT;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.vk.AccelerationStructure;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ComputePipeline;
import com.comedymonkey.aetheris.gfx.vk.DescriptorBinding;
import com.comedymonkey.aetheris.gfx.vk.DescriptorLayout;
import com.comedymonkey.aetheris.gfx.vk.DescriptorSet;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanShaderCompiler;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * While opacity micromaps are debugged (item 16): the smallest scene that uses them as the tracer does, to tell a fault of
 * the driver's from one of the engine's. Run on request ({@code -Daetheris.devOmmRepro=true}, with
 * {@code -Daetheris.opacityMicromaps=true} and {@code .unsafe=true} so the start-up check's device is made with them)
 * inside the start-up check, and reported in the log.
 * <p>
 * One structure of {@value #SIDE} by {@value #SIDE} quads with holes (non-opaque, no duplicate any-hit, as RayScene makes
 * them), a micromap array as MicromapArray builds the engine's (three constants, then regions of random states, all of
 * level {@value #LEVEL}, four states), and a compute shader that sends a ray a pixel through it with ray queries,
 * confirming candidates as the ray shader does, with half the rays starting on the quads themselves (as a lamp's ray
 * starts inside its own block). It is run in turn with no micromaps attached, with every triangle on the constants, and
 * with the triangles on the regions' micromaps; each for {@value #DISPATCHES} dispatches, waiting after each, so that a
 * lost device is seen in the case that lost it. A dev run's tool: not in the jars (gradle/dev-only.txt).
 */
public final class OmmRepro {
	static final int SIDE = 128, LEVEL = 5, REGIONS = 512, DISPATCHES = 240, WIDTH = 1920, HEIGHT = 1080;
	private static final int USE_BUILD_INPUT = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private final VulkanDevice vulkan;
	private final List<Buffer> buffers = new ArrayList<>();

	private OmmRepro(VulkanDevice vulkan) {
		this.vulkan = vulkan;
	}

	public static List<String> run(VulkanDevice vulkan) {
		List<String> lines = new ArrayList<>();
		if (!vulkan.rayTracing() || vulkan.opacityMicromapLevels() < LEVEL) {
			lines.add("micromap repro: not run, the start-up check's device has no opacity micromaps (-Daetheris.opacityMicromaps=true and .unsafe=true)");
			return lines;
		}
		OmmRepro repro = new OmmRepro(vulkan);
		MicromapArray maps = null;
		try {
			maps = repro.micromaps();
			lines.add(String.format(Locale.ROOT, "micromap repro: %d quads, %d micromaps at level %d built", SIDE * SIDE, 3 + REGIONS * OpacityMicromaps.VARIANTS, LEVEL));
			for (String mode : new String[] {"none", "constants", "regions", "regions, no confirm", "regions, plain sun rays"}) {
				String result = repro.trial(maps, mode);
				lines.add("  " + mode + ": " + result);
				if (result.startsWith("LOST"))
					break;
			}
		} catch (RuntimeException e) {
			lines.add("micromap repro: FAILED, " + e);
		} finally {
			try {
				if (maps != null)
					maps.close();
			} catch (RuntimeException e) {
				lines.add("micromap repro: closing, " + e);
			}
			repro.free();
		}
		return lines;
	}

	private MicromapArray micromaps() {
		int count = 3 + REGIONS * OpacityMicromaps.VARIANTS, bytes = OpacityMicromaps.bytesOf(LEVEL);
		ByteBuffer data = MemoryUtil.memCalloc(count * bytes);
		Random random = new Random(7);
		for (int i = 0; i < bytes; i++) {
			data.put(OpacityMicromaps.ALL_UNKNOWN * bytes + i, (byte) 0xFF);
			data.put(OpacityMicromaps.ALL_OPAQUE * bytes + i, (byte) 0x55);
			data.put(OpacityMicromaps.ALL_TRANSPARENT * bytes + i, (byte) 0);
		}
		for (int i = 3 * bytes; i < count * bytes; i++)
			data.put(i, (byte) random.nextInt(256));
		OpacityMicromaps.Plan plan = new OpacityMicromaps.Plan(LEVEL, count, data, new int[2], 1, 31, 1, 16, 16, 0, REGIONS, REGIONS);
		try {
			// (the micromaps' own buffers, which they give back themselves when closed)
			return MicromapArray.build(vulkan, (label, size, usage, hostVisible) -> vulkan.createBuffer(new BufferDesc(label, size,
				hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY, hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage), Buffer::close, plan);
		} finally {
			plan.free();
		}
	}

	/** Builds the structure for one mode, traces through it, and says how it went. */
	private String trial(MicromapArray maps, String mode) {
		int quads = SIDE * SIDE, triangles = quads * 2;
		Buffer vertices = buffer("micromap repro: vertices", (long) quads * 4 * 12, USE_BUILD_INPUT, true);
		Buffer indices = buffer("micromap repro: indices", (long) quads * 6 * 4, USE_BUILD_INPUT, true);
		Buffer mapIndices = buffer("micromap repro: micromap indices", (long) triangles * 4, USE_BUILD_INPUT, true);
		long v = vertices.mappedAddress(), x = indices.mappedAddress(), m = mapIndices.mappedAddress();
		boolean regions = mode.startsWith("regions");
		for (int q = 0; q < quads; q++) {
			float qx = q % SIDE, qy = q / SIDE;
			float[] corners = {qx, qy, 0, qx + 1, qy, 0, qx + 1, qy + 1, 0, qx, qy + 1, 0};
			for (int i = 0; i < 12; i++)
				MemoryUtil.memPutFloat(v + q * 48L + i * 4L, corners[i]);
			int[] order = {0, 1, 2, 0, 2, 3};
			for (int i = 0; i < 6; i++)
				MemoryUtil.memPutInt(x + q * 24L + i * 4L, q * 4 + order[i]);
			for (int t = 0; t < 2; t++) {
				int region = (q * 7 + t * 3) % REGIONS;
				int index = regions ? 3 + region * OpacityMicromaps.VARIANTS + (q + t) % OpacityMicromaps.VARIANTS : (q + t) % 3;
				MemoryUtil.memPutInt(m + (q * 2L + t) * 4, index);
			}
		}
		AccelerationStructure structure = null, world = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
				.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
			geometry.geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12).maxVertex(quads * 4 - 1)
				.indexType(VK_INDEX_TYPE_UINT32);
			geometry.geometry().triangles().vertexData().deviceAddress(vertices.deviceAddress());
			geometry.geometry().triangles().indexData().deviceAddress(indices.deviceAddress());
			if (!mode.equals("none")) {
				VkMicromapUsageEXT.Buffer usage = VkMicromapUsageEXT.calloc(1, stack);
				usage.get(0).count(triangles).subdivisionLevel(LEVEL).format(VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);
				VkAccelerationStructureTrianglesOpacityMicromapEXT attached = VkAccelerationStructureTrianglesOpacityMicromapEXT.calloc(stack).sType$Default()
					.indexType(VK_INDEX_TYPE_UINT32).indexStride(4).baseTriangle(0).usageCountsCount(usage.remaining())
					.micromap(maps.handle).pUsageCounts(usage);
				attached.indexBuffer().deviceAddress(mapIndices.deviceAddress());
				geometry.geometry().triangles().pNext(attached.address());
			}
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
				.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).pGeometries(geometry).geometryCount(1);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(vulkan.device(), VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(triangles), sizes);
			Buffer storage = buffer("micromap repro: structure", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			Buffer scratch = buffer("micromap repro: scratch", sizes.buildScratchSize() + 256, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			structure = vulkan.createAccelerationStructure("micromap repro: structure", storage, 0, sizes.accelerationStructureSize(), false);
			build.get(0).dstAccelerationStructure(structure.handle()).scratchData().deviceAddress(scratch.deviceAddress() + 255 & ~255L);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(triangles);
			vulkan.runAndWait(commands -> vkCmdBuildAccelerationStructuresKHR(commands, build, stack.pointers(range.address())));

			Buffer instance = buffer("micromap repro: instance", VkAccelerationStructureInstanceKHR.SIZEOF, USE_BUILD_INPUT, true);
			VkAccelerationStructureInstanceKHR.create(instance.mappedAddress()).transform(t -> t.matrix(0, 1).matrix(5, 1).matrix(10, 1)).instanceCustomIndex(0).mask(0xFF)
				.flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR).accelerationStructureReference(structure.address());
			VkAccelerationStructureGeometryKHR.Buffer top = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
			top.geometry().instances().sType$Default().arrayOfPointers(false);
			top.geometry().instances().data().deviceAddress(instance.deviceAddress());
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer topBuild = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
				.mode(VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).pGeometries(top).geometryCount(1);
			vkGetAccelerationStructureBuildSizesKHR(vulkan.device(), VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, topBuild.get(0), stack.ints(1), sizes);
			Buffer topStorage = buffer("micromap repro: world", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			Buffer topScratch = buffer("micromap repro: world scratch", sizes.buildScratchSize() + 256,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			world = vulkan.createAccelerationStructure("micromap repro: world", topStorage, 0, sizes.accelerationStructureSize(), true);
			topBuild.get(0).dstAccelerationStructure(world.handle()).scratchData().deviceAddress(topScratch.deviceAddress() + 255 & ~255L);
			VkAccelerationStructureBuildRangeInfoKHR.Buffer topRange = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(1);
			vulkan.runAndWait(commands -> {
				try (MemoryStack inner = MemoryStack.stackPush()) {
					vkCmdBuildAccelerationStructuresKHR(commands, topBuild, inner.pointers(topRange.address()));
					vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
						VkMemoryBarrier.calloc(1, inner).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
							.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR), null, null);
				}
			});
			return trace(world, mode);
		} catch (RuntimeException e) {
			return (e.getMessage() != null && e.getMessage().contains("error -4") ? "LOST while building, " : "failed while building, ") + e.getMessage();
		} finally {
			if (world != null)
				world.close();
			if (structure != null)
				structure.close();
		}
	}

	private String trace(AccelerationStructure world, String mode) {
		DescriptorLayout layout = vulkan.descriptorLayout(new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
			new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
		ByteBuffer spirv = VulkanShaderCompiler.compileCompute("micromap repro", shader(!mode.endsWith("no confirm"), mode.endsWith("plain sun rays")));
		ComputePipeline pipeline;
		try {
			pipeline = vulkan.computePipeline("micromap repro, " + mode, spirv, layout, 4);
		} finally {
			MemoryUtil.memFree(spirv);
		}
		Buffer counts = buffer("micromap repro: counts", 16, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
		try (DescriptorSet set = vulkan.createDescriptorSet("micromap repro", layout); MemoryStack stack = MemoryStack.stackPush()) {
			set.writeAccelerationStructure(0, world);
			set.writeBuffer(1, counts);
			long began = System.nanoTime();
			for (int run = 0; run < DISPATCHES; run++) {
				int frame = run;
				if (run == DISPATCHES - 1)
					MemoryUtil.memSet(counts.mappedAddress(), 0, 16);
				try {
					vulkan.runAndWait(commands -> {
						vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
						vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
						vkCmdPushConstants(commands, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.ints(frame));
						vkCmdDispatch(commands, (WIDTH + 7) / 8, (HEIGHT + 7) / 8, 1);
					});
				} catch (RuntimeException e) {
					return String.format(Locale.ROOT, "LOST at dispatch %d of %d: %s", run + 1, DISPATCHES, e.getMessage());
				}
			}
			long hits = Integer.toUnsignedLong(MemoryUtil.memGetInt(counts.mappedAddress())), rays = Integer.toUnsignedLong(MemoryUtil.memGetInt(counts.mappedAddress() + 4));
			return String.format(Locale.ROOT, "passed, %d dispatches in %.0f ms; %d of %d rays of the last met a quad", DISPATCHES, (System.nanoTime() - began) / 1.0e6, hits,
				rays);
		}
	}

	private static String shader(boolean confirm, boolean plain) {
		return String.format(Locale.ROOT, """
			#version 460
			#extension GL_EXT_ray_query : require
			layout(local_size_x = 8, local_size_y = 8) in;
			layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
			layout(set = 0, binding = 1) buffer Counts { uint hits; uint rays; };
			layout(push_constant) uniform Job { int frame; } job;

			float hash(vec2 p) {
				return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
			}

			void main() {
				uvec2 pixel = gl_GlobalInvocationID.xy;
				if (pixel.x >= %du || pixel.y >= %du)
					return;
				vec2 at = (vec2(pixel) + 0.5) / vec2(%d.0, %d.0) * %d.0;
				float h = hash(vec2(pixel) + float(job.frame) * 0.37);
				// half the rays start on the quads themselves and leave them on a slant, as a lamp's ray leaves its block
				bool onQuad = (pixel.x + pixel.y + uint(job.frame)) %% 2u == 0u;
				vec3 from = onQuad ? vec3(at, 0.0) : vec3(at + vec2(h - 0.5) * 4.0, -6.0);
				vec3 way = onQuad ? normalize(vec3(h - 0.5, 0.3, h > 0.5 ? 1.0 : -1.0)) : normalize(vec3(0.3 * (h - 0.5), 0.2, 1.0));
				rayQueryEXT query;
				rayQueryInitializeEXT(query, world, gl_RayFlagsTerminateOnFirstHitEXT | (%s ? 0u : gl_RayFlagsNoOpaqueEXT), 0xFFu, from, 0.0, way, 12.0);
				while (rayQueryProceedEXT(query)) {
					if (rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT) {
						int primitive = rayQueryGetIntersectionPrimitiveIndexEXT(query, false);
						vec2 bary = rayQueryGetIntersectionBarycentricsEXT(query, false);
						if (%s && (primitive %% 3 != 0 || bary.x > 0.5))
							rayQueryConfirmIntersectionEXT(query);
					}
				}
				if (rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT)
					atomicAdd(hits, 1u);
				atomicAdd(rays, 1u);
			}
			""", WIDTH, HEIGHT, WIDTH, HEIGHT, SIDE, plain ? "true" : "false", confirm ? "true" : "false");
	}

	private Buffer buffer(String label, long bytes, int usage, boolean hostVisible) {
		Buffer made = vulkan.createBuffer(new BufferDesc(label, bytes, hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY,
			hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage);
		buffers.add(made);
		return made;
	}

	private void free() {
		try {
			vulkan.waitIdle();
		} catch (RuntimeException e) {
			// (a lost device: what can be let go of still is)
		}
		for (Buffer made : buffers)
			try {
				made.close();
			} catch (RuntimeException e) {
				// (likewise)
			}
		buffers.clear();
	}
}
