package com.comedymonkey.aetheris.trace;

import static org.lwjgl.util.shaderc.Shaderc.shaderc_compilation_status_success;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compile_into_spv;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_initialize;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_release;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_set_generate_debug_info;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compile_options_set_target_env;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compiler_initialize;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_compiler_release;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_env_version_vulkan_1_2;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_glsl_compute_shader;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_result_get_bytes;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_result_get_compilation_status;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_result_get_error_message;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_result_release;
import static org.lwjgl.util.shaderc.Shaderc.shaderc_target_env_vulkan;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_ACCESS_2_MICROMAP_READ_BIT_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_ACCESS_2_MICROMAP_WRITE_BIT_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_BUILD_MICROMAP_MODE_BUILD_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_BUILD_MICROMAP_PREFER_FAST_TRACE_BIT_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_BUFFER_USAGE_MICROMAP_BUILD_INPUT_READ_ONLY_BIT_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_BUFFER_USAGE_MICROMAP_STORAGE_BIT_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_MICROMAP_TYPE_OPACITY_MICROMAP_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.VK_PIPELINE_STAGE_2_MICROMAP_BUILD_BIT_EXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.vkCmdBuildMicromapsEXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.vkCreateMicromapEXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.vkDestroyMicromapEXT;
import static org.lwjgl.vulkan.EXTOpacityMicromap.vkGetMicromapBuildSizesEXT;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_TYPE_INSTANCES_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_GEOMETRY_TYPE_TRIANGLES_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.vkCmdBuildAccelerationStructuresKHR;
import static org.lwjgl.vulkan.KHRAccelerationStructure.vkGetAccelerationStructureBuildSizesKHR;
import static org.lwjgl.vulkan.KHRSynchronization2.VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR;
import static org.lwjgl.vulkan.KHRSynchronization2.vkCmdPipelineBarrier2KHR;
import static org.lwjgl.vulkan.NVDeviceDiagnosticCheckpoints.VK_NV_DEVICE_DIAGNOSTIC_CHECKPOINTS_EXTENSION_NAME;
import static org.lwjgl.vulkan.NVDeviceDiagnosticCheckpoints.vkCmdSetCheckpointNV;
import static org.lwjgl.vulkan.NVDeviceDiagnosticCheckpoints.vkGetQueueCheckpointDataNV;
import static org.lwjgl.vulkan.NVDeviceDiagnosticsConfig.VK_NV_DEVICE_DIAGNOSTICS_CONFIG_EXTENSION_NAME;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_INDEX_TYPE_UINT32;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_COMPUTE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_COMPUTE_BIT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCmdBindDescriptorSets;
import static org.lwjgl.vulkan.VK10.vkCmdBindPipeline;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;
import static org.lwjgl.vulkan.VK10.vkCmdPushConstants;
import static org.lwjgl.vulkan.VK10.vkEnumerateDeviceExtensionProperties;
import static org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties;
import static org.lwjgl.vulkan.VK11.vkGetPhysicalDeviceProperties2;
import static org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkAccelerationStructureBuildGeometryInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildRangeInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureBuildSizesInfoKHR;
import org.lwjgl.vulkan.VkAccelerationStructureGeometryKHR;
import org.lwjgl.vulkan.VkAccelerationStructureInstanceKHR;
import org.lwjgl.vulkan.VkAccelerationStructureTrianglesOpacityMicromapEXT;
import org.lwjgl.vulkan.VkCheckpointDataNV;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkMicromapBuildInfoEXT;
import org.lwjgl.vulkan.VkMicromapBuildSizesInfoEXT;
import org.lwjgl.vulkan.VkMicromapCreateInfoEXT;
import org.lwjgl.vulkan.VkMicromapUsageEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceAccelerationStructurePropertiesKHR;
import org.lwjgl.vulkan.VkPhysicalDeviceOpacityMicromapPropertiesEXT;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.vk.AccelerationStructure;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ComputePipeline;
import com.comedymonkey.aetheris.gfx.vk.DescriptorBinding;
import com.comedymonkey.aetheris.gfx.vk.DescriptorLayout;
import com.comedymonkey.aetheris.gfx.vk.DescriptorSet;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * One triangle, one ray, one wait, for the opacity-micromap device loss (work list item 16). Nothing in the game calls
 * this. It is not a unit test. It builds a micromap only when its main is started with a mode other than {@code off},
 * and it refuses to start at all without the argument {@code --i-saved-my-work}.
 * <p>
 * The gradle task {@code ommFaultProbe} does not run unless {@code -PommFaultProbeConfirm=yes}. Do not start it without
 * the owner's go-ahead for that exact mode: a micromap traversal on this driver has hung the machine.
 */
public final class OmmFaultProbe {
	private static final int LEVEL = 5;
	private static final Set<String> MODES = Set.of("off", "constant", "opaque", "mixed", "onsurface", "mixed-nocommit", "aligned", "mixed32");
	private static final int USE_BUILD = VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_BUILD_INPUT_READ_ONLY_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	private static final int USE_MAP_INPUT = VK_BUFFER_USAGE_MICROMAP_BUILD_INPUT_READ_ONLY_BIT_EXT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;

	private final VulkanDevice vulkan;
	private final boolean checkpoints;
	private final List<Buffer> buffers = new ArrayList<>();
	private final List<ByteBuffer> markers = new ArrayList<>();
	private final PrintWriter log;

	private OmmFaultProbe(VulkanDevice vulkan, boolean checkpoints, PrintWriter log) {
		this.vulkan = vulkan;
		this.checkpoints = checkpoints;
		this.log = log;
	}

	public static void main(String[] args) {
		List<String> arguments = List.of(args);
		if (!arguments.contains("--i-saved-my-work")) {
			System.err.println("Refusing to start. This program can build opacity micromaps on the GPU, which has hung this machine.");
			System.err.println("Usage: OmmFaultProbe <off|constant|opaque|mixed|onsurface|mixed-nocommit|aligned|mixed32> --i-saved-my-work");
			System.err.println("The gradle task adds the second argument only with -PommFaultProbeConfirm=yes. Do not pass it until the owner has approved that mode.");
			System.exit(2);
		}
		String mode = arguments.stream().filter(MODES::contains).findFirst().orElse("");
		if (mode.isEmpty()) {
			System.err.println("Name one mode: " + MODES);
			System.exit(2);
		}
		// Before OpacityMicromapSwitch is loaded, which happens on the first VulkanDevice.create.
		System.setProperty("aetheris.opacityMicromaps", "true");
		System.setProperty("aetheris.opacityMicromaps.unsafe", "true");
		Path logFile = Path.of("omm-fault-probe.log").toAbsolutePath();
		int exit = 1;
		try (PrintWriter log = new PrintWriter(Files.newBufferedWriter(logFile, StandardCharsets.UTF_8))) {
			say(log, "log " + logFile);
			say(log, "mode " + mode + ". One triangle, one dispatch, then a wait. No window and no OpenGL context.");
			ByteBuffer spirv = null;
			VulkanDevice vulkan = null;
			boolean checkpoints = true;
			try {
				spirv = compile(shader());
				say(log, "shader compiled, with debug line info. No GPU work yet.");
				try {
					vulkan = VulkanDevice.create(null, List.of(), List.of(VK_NV_DEVICE_DIAGNOSTICS_CONFIG_EXTENSION_NAME, VK_NV_DEVICE_DIAGNOSTIC_CHECKPOINTS_EXTENSION_NAME));
				} catch (RuntimeException e) {
					say(log, "device diagnostics were not available (" + e.getMessage() + "). The device is created without them.");
					checkpoints = false;
					vulkan = VulkanDevice.create(null, List.of(), List.of());
				}
				OmmFaultProbe probe = new OmmFaultProbe(vulkan, checkpoints, log);
				probe.reportDevice();
				probe.run(mode);
				say(log, "PASSED " + mode);
				exit = 0;
			} catch (Lost lost) {
				say(log, "DEVICE LOST during " + lost.step + ". Stopped. " + lost.getCause().getMessage());
				exit = 1;
			} catch (RuntimeException e) {
				say(log, "FAILED " + e);
				exit = 1;
			} finally {
				if (spirv != null)
					MemoryUtil.memFree(spirv);
				if (vulkan != null)
					try {
						vulkan.close();
					} catch (RuntimeException e) {
						say(log, "closing the device: " + e.getMessage());
					}
			}
		} catch (IOException e) {
			System.err.println("could not write " + logFile + ": " + e.getMessage());
			exit = 1;
		}
		System.exit(exit);
	}

	private void run(String mode) {
		if (vulkan.opacityMicromapLevels() < 1) {
			say("the device has no opacity micromap level. Nothing was built.");
			throw new IllegalStateException("opacity micromaps are not on");
		}
		say("input-buffer alignment: " + alignmentSample());
		int level = Math.min(LEVEL, vulkan.opacityMicromapLevels());
		say("micromap level " + level + " (asked " + LEVEL + ", device allows " + vulkan.opacityMicromapLevels() + ")");
		MicromapArray maps = null;
		long micromap = VK_NULL_HANDLE;
		int index = 0;
		boolean attach = !mode.equals("off");
		try {
			if (mode.equals("aligned")) {
				micromap = buildAligned(level);
				say("aligned micromap built, one mixed map, index 0");
			} else if (attach) {
				boolean mixed = mode.startsWith("mixed");
				maps = engineMaps(level, mixed);
				index = mode.equals("opaque") ? 1 : mixed ? 3 : 0;
				say("engine micromaps built (" + (mixed ? "three constants plus one mixed map, index 3"
					: mode.equals("opaque") ? "three constant maps, index 1 (all opaque)" : "three constant maps, index 0 (all unknown)")
					+ "), " + maps.deviceBytes + " bytes on the device");
			} else {
				say("no micromap attached");
			}
			trace(maps == null ? micromap : maps.handle, attach, index, flagsOf(mode), gridOf(mode));
		} finally {
			if (maps != null)
				maps.close();
			if (micromap != VK_NULL_HANDLE)
				vkDestroyMicromapEXT(vulkan.device(), micromap, null);
			for (ByteBuffer marker : markers)
				MemoryUtil.memFree(marker);
			markers.clear();
			for (Buffer buffer : buffers)
				try {
					buffer.close();
				} catch (RuntimeException e) {
					say("closing a buffer: " + e.getMessage());
				}
			buffers.clear();
		}
	}

	/** What {@link MicromapArray} builds: constant maps, then one mixed map when asked. The triangle index selects one. */
	private MicromapArray engineMaps(int level, boolean mixed) {
		int bytes = OpacityMicromaps.bytesOf(level);
		int count = mixed ? 4 : 3;
		ByteBuffer data = MemoryUtil.memCalloc(count * bytes);
		for (int i = 0; i < bytes; i++) {
			data.put(OpacityMicromaps.ALL_UNKNOWN * bytes + i, (byte) 0xFF);
			data.put(OpacityMicromaps.ALL_OPAQUE * bytes + i, (byte) 0x55);
			data.put(OpacityMicromaps.ALL_TRANSPARENT * bytes + i, (byte) 0);
			if (mixed)
				data.put(3 * bytes + i, (byte) (i * 37 + 11));
		}
		OpacityMicromaps.Plan plan = new OpacityMicromaps.Plan(level, count, data, new int[2], 1, 31, 1, 16, 16, 0, 1, mixed ? 1 : 0);
		try {
			// The array closes the buffers it keeps, and closes the build inputs itself. They are not in `buffers`.
			return MicromapArray.build(vulkan, (label, size, usage, hostVisible) -> vulkan.createBuffer(new BufferDesc(label, size,
				hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY, hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage),
				Buffer::close, plan);
		} finally {
			plan.free();
		}
	}

	/**
	 * One mixed map, with the data and triangle-array addresses rounded up to 256 bytes. The spec requires that
	 * (VUID-vkCmdBuildMicromapsEXT-pInfos-07515). {@link MicromapArray} passes the buffer address through.
	 */
	private long buildAligned(int level) {
		int bytes = OpacityMicromaps.bytesOf(level);
		ByteBuffer bits = MemoryUtil.memCalloc(bytes);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			for (int i = 0; i < bytes; i++)
				bits.put(i, (byte) (i * 37 + 11));
			Buffer data = held("omm fault probe: data", bytes + 512L, USE_MAP_INPUT, true);
			Buffer triangles = held("omm fault probe: triangles", 8 + 512L, USE_MAP_INPUT, true);
			long dataAt = align256(data.deviceAddress());
			long trianglesAt = align256(triangles.deviceAddress());
			say(String.format(Locale.ROOT, "data address %% 256 = %d, using offset %d; triangle array %% 256 = %d, using offset %d",
				data.deviceAddress() & 255, dataAt - data.deviceAddress(), triangles.deviceAddress() & 255, trianglesAt - triangles.deviceAddress()));
			MemoryUtil.memCopy(MemoryUtil.memAddress(bits), data.mappedAddress() + (dataAt - data.deviceAddress()), bytes);
			MemoryUtil.memPutInt(triangles.mappedAddress() + (trianglesAt - triangles.deviceAddress()), 0);
			MemoryUtil.memPutShort(triangles.mappedAddress() + (trianglesAt - triangles.deviceAddress()) + 4, (short) level);
			MemoryUtil.memPutShort(triangles.mappedAddress() + (trianglesAt - triangles.deviceAddress()) + 6, (short) VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);

			VkMicromapUsageEXT.Buffer usage = VkMicromapUsageEXT.calloc(1, stack);
			usage.get(0).count(1).subdivisionLevel(level).format(VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);
			VkMicromapBuildInfoEXT.Buffer info = VkMicromapBuildInfoEXT.calloc(1, stack);
			info.get(0).sType$Default().type(VK_MICROMAP_TYPE_OPACITY_MICROMAP_EXT).flags(VK_BUILD_MICROMAP_PREFER_FAST_TRACE_BIT_EXT)
				.mode(VK_BUILD_MICROMAP_MODE_BUILD_EXT).usageCountsCount(usage.remaining()).pUsageCounts(usage).triangleArrayStride(8);
			info.get(0).data().deviceAddress(dataAt);
			info.get(0).triangleArray().deviceAddress(trianglesAt);
			VkMicromapBuildSizesInfoEXT sizes = VkMicromapBuildSizesInfoEXT.calloc(stack).sType$Default();
			vkGetMicromapBuildSizesEXT(vulkan.device(), VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, info.get(0), sizes);
			say("aligned micromap device size " + sizes.micromapSize() + " bytes");
			Buffer storage = held("omm fault probe: micromap", sizes.micromapSize(), VK_BUFFER_USAGE_MICROMAP_STORAGE_BIT_EXT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			int scratchAlign = Math.max(256, scratchAlignment());
			Buffer scratch = held("omm fault probe: micromap scratch", sizes.buildScratchSize() + scratchAlign,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			LongBuffer made = stack.mallocLong(1);
			int result = vkCreateMicromapEXT(vulkan.device(), VkMicromapCreateInfoEXT.calloc(stack).sType$Default().buffer(storage.handle()).offset(0)
				.size(sizes.micromapSize()).type(VK_MICROMAP_TYPE_OPACITY_MICROMAP_EXT), null, made);
			if (result != VK_SUCCESS)
				throw new IllegalStateException("Vulkan error " + result + " while making the aligned micromap");
			long handle = made.get(0);
			try {
				info.get(0).dstMicromap(handle);
				info.get(0).scratchData().deviceAddress(align(scratch.deviceAddress(), scratchAlign));
				step("aligned micromap build", () -> vulkan.runAndWait(commands -> {
					mark(commands, "aligned-build-begin");
					vkCmdBuildMicromapsEXT(commands, info);
					try (MemoryStack inner = MemoryStack.stackPush()) {
						vkCmdPipelineBarrier2KHR(commands, VkDependencyInfo.calloc(inner).sType$Default().pMemoryBarriers(VkMemoryBarrier2.calloc(1, inner).sType$Default()
							.srcStageMask(VK_PIPELINE_STAGE_2_MICROMAP_BUILD_BIT_EXT).srcAccessMask(VK_ACCESS_2_MICROMAP_WRITE_BIT_EXT)
							.dstStageMask(VK_PIPELINE_STAGE_2_ACCELERATION_STRUCTURE_BUILD_BIT_KHR).dstAccessMask(VK_ACCESS_2_MICROMAP_READ_BIT_EXT)));
					}
					mark(commands, "aligned-build-end");
				}));
				return handle;
			} catch (RuntimeException e) {
				vkDestroyMicromapEXT(vulkan.device(), handle, null);
				throw e;
			}
		} finally {
			MemoryUtil.memFree(bits);
		}
	}

	private void trace(long micromap, boolean attach, int micromapIndex, int flags, int grid) {
		Buffer vertices = held("omm fault probe: vertices", 36, USE_BUILD, true);
		Buffer indices = held("omm fault probe: indices", 12, USE_BUILD, true);
		Buffer mapIndices = held("omm fault probe: micromap indices", 4, USE_BUILD, true);
		float[] corners = {0, 0, 0, 1, 0, 0, 0, 1, 0};
		for (int i = 0; i < 9; i++)
			MemoryUtil.memPutFloat(vertices.mappedAddress() + i * 4L, corners[i]);
		for (int i = 0; i < 3; i++)
			MemoryUtil.memPutInt(indices.mappedAddress() + i * 4L, i);
		MemoryUtil.memPutInt(mapIndices.mappedAddress(), micromapIndex);

		AccelerationStructure structure = null;
		AccelerationStructure world = null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkAccelerationStructureGeometryKHR.Buffer geometry = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default()
				.geometryType(VK_GEOMETRY_TYPE_TRIANGLES_KHR).flags(VK_GEOMETRY_NO_DUPLICATE_ANY_HIT_INVOCATION_BIT_KHR);
			geometry.geometry().triangles().sType$Default().vertexFormat(VK_FORMAT_R32G32B32_SFLOAT).vertexStride(12).maxVertex(2).indexType(VK_INDEX_TYPE_UINT32);
			geometry.geometry().triangles().vertexData().deviceAddress(vertices.deviceAddress());
			geometry.geometry().triangles().indexData().deviceAddress(indices.deviceAddress());
			if (attach) {
				VkMicromapUsageEXT.Buffer usage = VkMicromapUsageEXT.calloc(1, stack);
				usage.get(0).count(1).subdivisionLevel(Math.min(LEVEL, vulkan.opacityMicromapLevels())).format(VK_OPACITY_MICROMAP_FORMAT_4_STATE_EXT);
				VkAccelerationStructureTrianglesOpacityMicromapEXT attached = VkAccelerationStructureTrianglesOpacityMicromapEXT.calloc(stack).sType$Default()
					.indexType(VK_INDEX_TYPE_UINT32).indexStride(4).baseTriangle(0).usageCountsCount(usage.remaining())
					.micromap(micromap).pUsageCounts(usage);
				attached.indexBuffer().deviceAddress(mapIndices.deviceAddress());
				geometry.geometry().triangles().pNext(attached.address());
			}
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer build = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_BOTTOM_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
				.mode(org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).pGeometries(geometry).geometryCount(1);
			VkAccelerationStructureBuildSizesInfoKHR sizes = VkAccelerationStructureBuildSizesInfoKHR.calloc(stack).sType$Default();
			vkGetAccelerationStructureBuildSizesKHR(vulkan.device(), VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, build.get(0), stack.ints(1), sizes);
			int scratchAlign = Math.max(256, scratchAlignment());
			Buffer storage = held("omm fault probe: structure", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			Buffer scratch = held("omm fault probe: scratch", sizes.buildScratchSize() + scratchAlign,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			structure = vulkan.createAccelerationStructure("omm fault probe: structure", storage, 0, sizes.accelerationStructureSize(), false);
			build.get(0).dstAccelerationStructure(structure.handle()).scratchData().deviceAddress(align(scratch.deviceAddress(), scratchAlign));
			VkAccelerationStructureBuildRangeInfoKHR.Buffer range = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(1);
			AccelerationStructure blas = structure;
			step("bottom level", () -> vulkan.runAndWait(commands -> {
				mark(commands, "blas-begin");
				vkCmdBuildAccelerationStructuresKHR(commands, build, stack.pointers(range.address()));
				mark(commands, "blas-end");
			}));

			Buffer instance = held("omm fault probe: instance", VkAccelerationStructureInstanceKHR.SIZEOF, USE_BUILD, true);
			VkAccelerationStructureInstanceKHR.create(instance.mappedAddress()).transform(t -> t.matrix(0, 1).matrix(5, 1).matrix(10, 1)).instanceCustomIndex(0).mask(0xFF)
				.flags(VK_GEOMETRY_INSTANCE_TRIANGLE_FACING_CULL_DISABLE_BIT_KHR).accelerationStructureReference(blas.address());
			VkAccelerationStructureGeometryKHR.Buffer top = VkAccelerationStructureGeometryKHR.calloc(1, stack).sType$Default().geometryType(VK_GEOMETRY_TYPE_INSTANCES_KHR);
			top.geometry().instances().sType$Default().arrayOfPointers(false);
			top.geometry().instances().data().deviceAddress(instance.deviceAddress());
			VkAccelerationStructureBuildGeometryInfoKHR.Buffer topBuild = VkAccelerationStructureBuildGeometryInfoKHR.calloc(1, stack).sType$Default()
				.type(VK_ACCELERATION_STRUCTURE_TYPE_TOP_LEVEL_KHR).flags(VK_BUILD_ACCELERATION_STRUCTURE_PREFER_FAST_TRACE_BIT_KHR)
				.mode(org.lwjgl.vulkan.KHRAccelerationStructure.VK_BUILD_ACCELERATION_STRUCTURE_MODE_BUILD_KHR).pGeometries(top).geometryCount(1);
			vkGetAccelerationStructureBuildSizesKHR(vulkan.device(), VK_ACCELERATION_STRUCTURE_BUILD_TYPE_DEVICE_KHR, topBuild.get(0), stack.ints(1), sizes);
			Buffer topStorage = held("omm fault probe: world", sizes.accelerationStructureSize(),
				VK_BUFFER_USAGE_ACCELERATION_STRUCTURE_STORAGE_BIT_KHR | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			Buffer topScratch = held("omm fault probe: world scratch", sizes.buildScratchSize() + scratchAlign,
				VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT, false);
			world = vulkan.createAccelerationStructure("omm fault probe: world", topStorage, 0, sizes.accelerationStructureSize(), true);
			topBuild.get(0).dstAccelerationStructure(world.handle()).scratchData().deviceAddress(align(topScratch.deviceAddress(), scratchAlign));
			VkAccelerationStructureBuildRangeInfoKHR.Buffer topRange = VkAccelerationStructureBuildRangeInfoKHR.calloc(1, stack).primitiveCount(1);
			step("top level", () -> vulkan.runAndWait(commands -> {
				mark(commands, "tlas-begin");
				vkCmdBuildAccelerationStructuresKHR(commands, topBuild, stack.pointers(topRange.address()));
				try (MemoryStack inner = MemoryStack.stackPush()) {
					vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ACCELERATION_STRUCTURE_BUILD_BIT_KHR, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
						VkMemoryBarrier.calloc(1, inner).sType$Default().srcAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_WRITE_BIT_KHR)
							.dstAccessMask(VK_ACCESS_ACCELERATION_STRUCTURE_READ_BIT_KHR), null, null);
				}
				mark(commands, "tlas-end");
			}));
			dispatch(world, flags, grid);
		} finally {
			if (world != null)
				world.close();
			if (structure != null)
				structure.close();
		}
	}

	private void dispatch(AccelerationStructure world, int flags, int grid) {
		DescriptorLayout layout = vulkan.descriptorLayout(new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
			new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
		ByteBuffer spirv = compile(shader());
		ComputePipeline pipeline;
		try {
			pipeline = vulkan.computePipeline("omm fault probe", spirv, layout, 8);
		} finally {
			MemoryUtil.memFree(spirv);
		}
		Buffer counts = held("omm fault probe: counts", 8, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
		MemoryUtil.memSet(counts.mappedAddress(), 0, 8);
		try (DescriptorSet set = vulkan.createDescriptorSet("omm fault probe", layout); MemoryStack stack = MemoryStack.stackPush()) {
			set.writeAccelerationStructure(0, world);
			set.writeBuffer(1, counts);
			step("trace", () -> vulkan.runAndWait(commands -> {
				mark(commands, "trace-begin");
				vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
				vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
				vkCmdPushConstants(commands, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, stack.ints(flags, grid));
				vkCmdDispatch(commands, grid, grid, 1);
				mark(commands, "trace-end");
			}));
			int hits = MemoryUtil.memGetInt(counts.mappedAddress());
			int candidates = MemoryUtil.memGetInt(counts.mappedAddress() + 4);
			say("rays that confirmed a hit: " + hits + "; candidate callbacks: " + candidates);
		}
	}

	private void reportDevice() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
			vkGetPhysicalDeviceProperties(vulkan.physical(), properties);
			int version = properties.driverVersion();
			say(String.format(Locale.ROOT, "device %s, Vulkan API %d.%d.%d, driver version raw %d (NVIDIA packing %d.%d.%d)",
				properties.deviceNameString(), org.lwjgl.vulkan.VK10.VK_API_VERSION_MAJOR(properties.apiVersion()),
				org.lwjgl.vulkan.VK10.VK_API_VERSION_MINOR(properties.apiVersion()), org.lwjgl.vulkan.VK10.VK_API_VERSION_PATCH(properties.apiVersion()),
				version, version >>> 22, (version >>> 14) & 0xFF, (version >>> 6) & 0xFF));
			VkPhysicalDeviceOpacityMicromapPropertiesEXT limits = VkPhysicalDeviceOpacityMicromapPropertiesEXT.calloc(stack).sType$Default();
			VkPhysicalDeviceAccelerationStructurePropertiesKHR structures = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default()
				.pNext(limits.address());
			vkGetPhysicalDeviceProperties2(vulkan.physical(), VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(structures.address()));
			say("max 4-state level " + limits.maxOpacity4StateSubdivisionLevel() + ", max 2-state level " + limits.maxOpacity2StateSubdivisionLevel()
				+ ", scratch alignment " + structures.minAccelerationStructureScratchOffsetAlignment());
			say("VK_KHR_opacity_micromap is " + (offers("VK_KHR_opacity_micromap") ? "offered" : "not offered")
				+ ". This probe uses VK_EXT_opacity_micromap, which is the binding LWJGL 3.3.3 has.");
			say("device-loss checkpoints: " + (checkpoints ? "on" : "off"));
		}
	}

	/** A buffer of the micromap input usage, created and freed, so its device address's alignment is known before any build. */
	private String alignmentSample() {
		Buffer sample = vulkan.createBuffer(new BufferDesc("omm fault probe: alignment", 256, BufferUsage.CPU_WRITE_PERSISTENT, MemoryCategory.STAGING), USE_MAP_INPUT);
		try {
			long address = sample.deviceAddress();
			return String.format(Locale.ROOT, "device address 0x%x, mod 256 = %d", address, address & 255);
		} finally {
			sample.close();
		}
	}

	private boolean offers(String name) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer count = stack.mallocInt(1);
			vkEnumerateDeviceExtensionProperties(vulkan.physical(), (ByteBuffer) null, count, null);
			if (count.get(0) == 0)
				return false;
			// Too large for the stack: a few hundred entries of 260 bytes (VulkanDevice.extensions).
			VkExtensionProperties.Buffer found = VkExtensionProperties.malloc(count.get(0));
			try {
				vkEnumerateDeviceExtensionProperties(vulkan.physical(), (ByteBuffer) null, count, found);
				for (int i = 0; i < count.get(0); i++)
					if (name.equals(found.get(i).extensionNameString()))
						return true;
				return false;
			} finally {
				found.free();
			}
		}
	}

	private int scratchAlignment() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			VkPhysicalDeviceAccelerationStructurePropertiesKHR structures = VkPhysicalDeviceAccelerationStructurePropertiesKHR.calloc(stack).sType$Default();
			vkGetPhysicalDeviceProperties2(vulkan.physical(), VkPhysicalDeviceProperties2.calloc(stack).sType$Default().pNext(structures.address()));
			return Math.max(1, structures.minAccelerationStructureScratchOffsetAlignment());
		}
	}

	private void step(String name, Runnable work) {
		say("step " + name);
		try {
			work.run();
		} catch (RuntimeException e) {
			if (lost(e)) {
				say("  lost during " + name);
				say("  checkpoints: " + checkpoints());
				throw new Lost(name, e);
			}
			throw e;
		}
		say("  " + name + " passed");
	}

	private void mark(org.lwjgl.vulkan.VkCommandBuffer commands, String name) {
		if (!checkpoints)
			return;
		ByteBuffer text = MemoryUtil.memUTF8(name);
		markers.add(text);
		vkCmdSetCheckpointNV(commands, MemoryUtil.memAddress(text));
	}

	private String checkpoints() {
		if (!checkpoints)
			return "not enabled";
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer count = stack.mallocInt(1);
			vkGetQueueCheckpointDataNV(vulkan.queue(), count, null);
			int n = count.get(0);
			if (n <= 0)
				return "none recorded";
			VkCheckpointDataNV.Buffer data = VkCheckpointDataNV.calloc(n);
			try {
				for (int i = 0; i < n; i++)
					data.get(i).sType$Default();
				data.position(0);
				count.put(0, n);
				vkGetQueueCheckpointDataNV(vulkan.queue(), count, data);
				StringBuilder text = new StringBuilder();
				int got = count.get(0);
				for (int i = 0; i < got; i++) {
					long marker = data.get(i).pCheckpointMarker();
					if (i > 0)
						text.append(", ");
					text.append(marker == 0 ? "(none)" : MemoryUtil.memUTF8(marker));
				}
				return text.toString();
			} finally {
				data.free();
			}
		} catch (RuntimeException e) {
			return "could not be read (" + e.getMessage() + ")";
		}
	}

	private Buffer held(String label, long bytes, int usage, boolean hostVisible) {
		Buffer made = vulkan.createBuffer(new BufferDesc(label, bytes, hostVisible ? BufferUsage.CPU_WRITE_PERSISTENT : BufferUsage.GPU_ONLY,
			hostVisible ? MemoryCategory.STAGING : MemoryCategory.MESH), usage);
		buffers.add(made);
		return made;
	}

	private void say(String line) {
		say(log, line);
	}

	private static void say(PrintWriter log, String line) {
		System.out.println(line);
		System.out.flush();
		log.println(line);
		log.flush();
	}

	private static boolean lost(RuntimeException e) {
		String message = e.getMessage();
		return message != null && (message.contains("error -4") || message.contains("DEVICE_LOST"));
	}

	private static int flagsOf(String mode) {
		return switch (mode) {
			case "onsurface" -> 1;
			case "mixed-nocommit" -> 2;
			default -> 0;
		};
	}

	private static int gridOf(String mode) {
		return mode.equals("mixed32") ? 32 : 1;
	}

	private static long align256(long address) {
		return align(address, 256);
	}

	private static long align(long address, int alignment) {
		long mask = alignment - 1L;
		return (address + mask) & ~mask;
	}

	private static ByteBuffer compile(String source) {
		long compiler = shaderc_compiler_initialize();
		if (compiler == 0)
			throw new IllegalStateException("the shader compiler would not start");
		long options = shaderc_compile_options_initialize();
		shaderc_compile_options_set_target_env(options, shaderc_target_env_vulkan, shaderc_env_version_vulkan_1_2);
		shaderc_compile_options_set_generate_debug_info(options);
		ByteBuffer sourceBytes = MemoryUtil.memUTF8(source, false);
		ByteBuffer name = MemoryUtil.memUTF8("omm-fault-probe.comp");
		ByteBuffer entry = MemoryUtil.memUTF8("main");
		long result = 0;
		try {
			result = shaderc_compile_into_spv(compiler, sourceBytes, shaderc_glsl_compute_shader, name, entry, options);
			if (result == 0 || shaderc_result_get_compilation_status(result) != shaderc_compilation_status_success)
				throw new IllegalStateException("the probe shader did not compile:\n" + (result == 0 ? "no result" : shaderc_result_get_error_message(result)));
			ByteBuffer spirv = shaderc_result_get_bytes(result);
			ByteBuffer copy = MemoryUtil.memAlloc(spirv.remaining());
			copy.put(spirv).flip();
			return copy;
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
			MemoryUtil.memFree(sourceBytes);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(entry);
		}
	}

	/** flags 0: one ray from above, confirming. 1: the ray starts just in front of the triangle and points through it, with NoOpaque. 2: from above, never confirming. */
	private static String shader() {
		return """
			#version 460
			#extension GL_EXT_ray_query : require
			layout(local_size_x = 1, local_size_y = 1) in;
			layout(set = 0, binding = 0) uniform accelerationStructureEXT world;
			layout(set = 0, binding = 1) buffer Counts { uint hits; uint candidates; };
			layout(push_constant) uniform Job { int flags; int grid; } job;

			void main() {
				uvec2 pixel = gl_GlobalInvocationID.xy;
				if (pixel.x >= uint(job.grid) || pixel.y >= uint(job.grid))
					return;
				float u = (float(pixel.x) + 0.5) / float(job.grid) * 0.5;
				float v = (float(pixel.y) + 0.5) / float(job.grid) * 0.5;
				bool onSurface = job.flags == 1;
				vec3 from = onSurface ? vec3(u, v, 0.05) : vec3(u, v, 1.0);
				vec3 way = vec3(0.0, 0.0, -1.0);
				uint rayFlags = gl_RayFlagsTerminateOnFirstHitEXT;
				if (onSurface)
					rayFlags |= gl_RayFlagsNoOpaqueEXT;
				rayQueryEXT query;
				rayQueryInitializeEXT(query, world, rayFlags, 0xFFu, from, 0.0, way, 4.0);
				while (rayQueryProceedEXT(query)) {
					atomicAdd(candidates, 1u);
					if (job.flags != 2 && rayQueryGetIntersectionTypeEXT(query, false) == gl_RayQueryCandidateIntersectionTriangleEXT)
						rayQueryConfirmIntersectionEXT(query);
				}
				if (rayQueryGetIntersectionTypeEXT(query, true) != gl_RayQueryCommittedIntersectionNoneEXT)
					atomicAdd(hits, 1u);
			}
			""";
	}

	private static final class Lost extends RuntimeException {
		private static final long serialVersionUID = 1L;
		final String step;

		Lost(String step, RuntimeException cause) {
			super(cause);
			this.step = step;
		}
	}
}
