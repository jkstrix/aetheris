package com.comedymonkey.aetheris.dlss;

import static org.lwjgl.vulkan.VK10.*;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import com.comedymonkey.aetheris.gfx.api.GpuResource;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.Image;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanResources;

/**
 * NVIDIA's DLSS Frame Generation on the mod's own Vulkan device, called through NGX's own interface (the DLSS SDK's
 * nvsdk_ngx_defs_dlssg.h and nvsdk_ngx_helpers_dlssg_vk.h, and its "DLSS-FG Programming Guide"; docs/phases/12-frame-
 * generation.md). It makes one frame between the last drawn frame and this one; the presenter shows that frame first and
 * the drawn one after it, at its own pace (the guide's section 7: "The DLSS-FG feature itself does not handle timing or
 * presentation; this is the responsibility of your application").
 * <ol>
 * <li>{@link Dlss.Libraries#load} with {@link DlssFiles.Nvidia#FRAME_GENERATION} checks NVIDIA's nvngx_dlssg.dll and loads
 * the mod's bridge; {@link Dlss.Libraries#extensions(DlssFiles.Nvidia)} asks NGX what Vulkan extensions it needs, and
 * whether the card, driver and Windows can run it at all (guide 4, before NGX is started).</li>
 * <li>{@link #on} asks NGX, started on the device, whether frame generation is available and why not (guide 4, after).</li>
 * <li>{@link #createFeature} makes it for a backbuffer size and format and the render size of depth and motion (guide 5);
 * {@link Feature#record} records one evaluation into a command buffer of the caller's (guide 6).</li>
 * </ol>
 * Not thread-safe: NGX is not. Windows on x86-64 only.
 */
public final class FrameGeneration {
	private final Ngx ngx;
	private final int mostBetween;

	private FrameGeneration(Ngx ngx, int mostBetween) {
		this.ngx = ngx;
		this.mostBetween = mostBetween;
	}

	/**
	 * Frame generation on NGX started already on its device: asks whether it may run (guide 4, "Querying Feature Support
	 * After Initializing the NGX SDK").
	 *
	 * @throws Dlss.Unavailable saying why not, in a player's words
	 */
	public static FrameGeneration on(Ngx ngx) throws Dlss.Unavailable {
		ngx.ensureOpen();
		int[] capabilities = new int[6];
		int result = NgxBridge.generationCapabilities(ngx.context, capabilities);
		if (NgxBridge.failed(result))
			throw new Dlss.Unavailable("NVIDIA's driver could not say whether frame generation can run (" + Dlss.describe(result) + ")");
		String problem = capabilityProblem(capabilities);
		if (problem != null)
			throw new Dlss.Unavailable(problem);
		// (the guide: "If MultiFrameCountMax is less than or equal to 1, or not set at all, only single-frame generation (2x) is supported")
		return new FrameGeneration(ngx, Math.max(1, capabilities[5]));
	}

	/**
	 * Why frame generation may not run once NGX has started, from what it reports (guide 4; API reference, "Capability
	 * Parameters"), for a player; null when it may.
	 *
	 * @param capabilities available, needs a newer driver, the oldest driver's major and minor version, the feature's
	 *                     initialisation result, and the most frames it makes between two, each -1 where NGX would not say
	 */
	static String capabilityProblem(int[] capabilities) {
		int available = capabilities[0], needsDriver = capabilities[1], major = capabilities[2], minor = capabilities[3], initResult = capabilities[4];
		if (needsDriver == 1)
			return "DLSS Frame Generation needs a newer NVIDIA graphics driver" + (major >= 0 && minor >= 0 ? " (version " + major + "." + minor + " or later)" : "");
		// (the guide: "If this parameter is not present, assume a default value of false")
		if (available != 1) {
			if (initResult == NgxBridge.FAIL_DENIED)
				return "NVIDIA's driver does not allow DLSS Frame Generation for Aetheris";
			if (initResult == 0xBAD0000B)
				return "NVIDIA's driver could not load DLSS Frame Generation's library (nvngx_dlssg.dll)";
			return "this graphics card or its driver does not offer DLSS Frame Generation (it needs an NVIDIA RTX 40-series card or newer)";
		}
		return null;
	}

	/** How many frames NGX could make between two drawn ones here (1 for single-frame generation; 3 on cards that make 4x). */
	public int mostBetween() {
		return mostBetween;
	}

	/**
	 * Makes frame generation for a backbuffer and a render size (guide 5, "Creating the Feature"). Making it records work
	 * that is submitted and waited for here. Made again for any change of either size, as the guide asks ("When to
	 * Recreate the Feature").
	 *
	 * @param backbufferFormat the Vulkan format of the backbuffer, and of both outputs
	 * @param timedFrames      how many evaluations may be on their way at once, each with its own pair of timestamps
	 * @throws IllegalStateException with NGX's reason when it will not
	 */
	public Feature createFeature(String label, int width, int height, int backbufferFormat, int renderWidth, int renderHeight, int timedFrames) {
		ngx.ensureOpen();
		// (the guide's limits for the backbuffer: 4 to 8192 wide, 4 to 7680 high)
		if (width < 4 || width > 8192 || height < 4 || height > 7680)
			throw new IllegalArgumentException(label + ": frame generation takes a backbuffer of 4x4 to 8192x7680, not " + width + "x" + height);
		int[] result = new int[1];
		long[] handle = new long[1];
		ngx.device().record(commands -> handle[0] = NgxBridge.generationCreate(ngx.context, commands.address(), width, height, backbufferFormat, renderWidth,
			renderHeight, result));
		if (handle[0] == 0)
			throw new IllegalStateException(label + ": DLSS Frame Generation would not be made for " + width + "x" + height + " from " + renderWidth + "x" + renderHeight
				+ " (" + Dlss.describe(result[0]) + ")");
		return new Feature(label, handle[0], width, height, renderWidth, renderHeight, timedFrames);
	}

	/** What one evaluation reads and writes, each image as Vulkan sees it. */
	public record Images(Dlss.View backbuffer, Dlss.View depth, Dlss.View motion, Dlss.View hudless, Dlss.View generated, Dlss.View real) {}

	/** One frame generation: a backbuffer size and a render size, with its history from frame to frame. */
	public final class Feature implements GpuResource {
		private final long handle;
		private final int width, height, renderWidth, renderHeight;
		private final VulkanResources.Entry entry;
		/** Two timestamps for each evaluation that may be on its way, or 0 where the queue cannot take them. */
		private final long queries;
		private final float timestampNanos;
		private final boolean[] timed;

		private Feature(String label, long handle, int width, int height, int renderWidth, int renderHeight, int timedFrames) {
			this.handle = handle;
			this.width = width;
			this.height = height;
			this.renderWidth = renderWidth;
			this.renderHeight = renderHeight;
			this.timed = new boolean[timedFrames];
			VulkanDevice device = ngx.device();
			long pool = 0;
			float period = 0;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
				vkGetPhysicalDeviceProperties(device.physical(), properties);
				if (properties.limits().timestampComputeAndGraphics()) {
					LongBuffer made = stack.mallocLong(1);
					if (vkCreateQueryPool(device.device(), VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2 * timedFrames),
						null, made) == VK_SUCCESS) {
						pool = made.get(0);
						period = properties.limits().timestampPeriod();
					}
				}
			}
			this.queries = pool;
			this.timestampNanos = period;
			long own = pool;
			this.entry = device.track("frame generation feature", label + " (" + width + "x" + height + ", depth and motion " + renderWidth + "x" + renderHeight + ")", () -> {
				// (released only when no evaluation of it is still on the GPU: guide 5, "Destroying the Feature")
				device.waitIdleUnlessClosing();
				// (not once NGX is shut down, as for DLSS's feature: Dlss.Feature)
				if (ngx.isOpen())
					NgxBridge.generationRelease(ngx.context, handle);
				if (own != 0)
					vkDestroyQueryPool(device.device(), own, null);
			});
		}

		@Override
		public String label() {
			return entry.label();
		}

		public int width() {
			return width;
		}

		public int height() {
			return height;
		}

		public int renderWidth() {
			return renderWidth;
		}

		public int renderHeight() {
			return renderHeight;
		}

		/**
		 * Records one evaluation into a command buffer of the caller's, which the caller submits (guide 6). The inputs are
		 * in the general layout, as the shared images are when they change hands, and are moved to the layout for being
		 * read and back round it; the outputs stay in the general layout, which a storage image needs (guide 6: inputs "in
		 * a state suitable for reading", outputs "in a state suitable for writing"). NGX itself moves the backbuffer to the
		 * general layout inside the evaluation, so that one is not moved back ({@link #movedBack}). The barriers cover all
		 * stages, since what NGX records inside is its own.
		 *
		 * @param slot      which of the timed evaluations this is, 0 to timedFrames - 1
		 * @param leftOut   a buffer of at least 4 bytes the CPU can read, into whose first byte NGX writes whether it left
		 *                  interpolation out this frame (API reference, NVSDK_NGX_DLSSG_Parameter_OutputDisableInterpolation),
		 *                  or null
		 * @param reset     true when this frame has nothing to do with the last (guide 6: "Set this to true whenever a scene
		 *                  change occurs")
		 * @throws IllegalStateException with NGX's reason when the evaluation is refused; nothing is recorded that needs
		 *                               undoing beyond the barriers, which leave every image as it was
		 */
		public void record(VkCommandBuffer commands, int slot, Images images, GenerationCamera camera, Buffer leftOut, boolean reset,
			boolean notGameFrames) {
			if (!entry.isOpen())
				throw new IllegalStateException(label() + " was closed");
			ngx.ensureOpen();
			requireSize(images.backbuffer(), width, height, "backbuffer");
			requireSize(images.generated(), width, height, "generated frame");
			requireSize(images.depth(), renderWidth, renderHeight, "depth");
			requireSize(images.motion(), renderWidth, renderHeight, "motion vectors");
			long[] handles = {images.backbuffer().image().handle(), images.backbuffer().view().handle(), images.depth().image().handle(), images.depth().view().handle(),
				images.motion().image().handle(), images.motion().view().handle(), images.hudless() == null ? 0 : images.hudless().image().handle(),
				images.hudless() == null ? 0 : images.hudless().view().handle(), images.generated().image().handle(), images.generated().view().handle(),
				images.real() == null ? 0 : images.real().image().handle(), images.real() == null ? 0 : images.real().view().handle(), leftOut == null ? 0 : leftOut.handle()};
			int[] ints = {viewFormat(images.backbuffer()), viewWidth(images.backbuffer()), viewHeight(images.backbuffer()), viewFormat(images.depth()), viewWidth(images.depth()),
				viewHeight(images.depth()), viewFormat(images.motion()), viewWidth(images.motion()), viewHeight(images.motion()), viewFormat(images.hudless()), viewWidth(images.hudless()),
				viewHeight(images.hudless()), viewFormat(images.generated()), viewWidth(images.generated()), viewHeight(images.generated()), viewFormat(images.real()), viewWidth(images.real()),
				viewHeight(images.real()), leftOut == null ? 0 : (int) leftOut.sizeBytes(), reset ? 1 : 0,
				// depth 0 near and 1 far; the motion vectors carry the camera's motion as well as anything's own
				0, 1, notGameFrames ? 1 : 0};
			float[] floats = camera.packed();
			List<Image> inputs = images.hudless() == null ? List.of(images.backbuffer().image(), images.depth().image(), images.motion().image())
				: List.of(images.backbuffer().image(), images.depth().image(), images.motion().image(), images.hudless().image());
			List<Image> outputs = images.real() == null ? List.of(images.generated().image()) : List.of(images.generated().image(), images.real().image());
			int result;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				Dlss.layouts(commands, inputs, outputs, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, stack);
				if (queries != 0) {
					vkCmdResetQueryPool(commands, queries, 2 * slot, 2);
					vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, 2 * slot);
				}
				result = NgxBridge.generationEvaluate(ngx.context, handle, commands.address(), handles, ints, floats);
				if (queries != 0)
					vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, 2 * slot + 1);
				Dlss.layouts(commands, movedBack(inputs), leftGeneral(inputs, outputs), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
			}
			timed[slot] = queries != 0 && !NgxBridge.failed(result);
			if (NgxBridge.failed(result))
				throw new IllegalStateException(label() + ": DLSS Frame Generation refused the evaluation (" + Dlss.describe(result) + ")");
		}

		/**
		 * How long the GPU took over the evaluation last recorded in this slot, in milliseconds, once it has run; NaN before
		 * then, or where the card cannot time it. Does not wait.
		 */
		public double gpuMillis(int slot) {
			if (!timed[slot] || !entry.isOpen())
				return Double.NaN;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer stamps = stack.mallocLong(2);
				if (vkGetQueryPoolResults(ngx.device().device(), queries, 2 * slot, 2, stamps, Long.BYTES, VK_QUERY_RESULT_64_BIT) != VK_SUCCESS)
					return Double.NaN;
				return (stamps.get(1) - stamps.get(0)) * (double) timestampNanos / 1.0e6;
			}
		}

		/** Releases the feature, after waiting for the GPU to finish with it. */
		@Override
		public void close() {
			entry.release();
		}

		private void requireSize(Dlss.View view, int wanted, int wantedHeight, String what) {
			if (view.image().width() != wanted || view.image().height() != wantedHeight)
				throw new IllegalArgumentException(label() + ": the " + what + " image is " + view.image().width() + "x" + view.image().height() + ", not " + wanted + "x"
					+ wantedHeight);
		}
	}

	/**
	 * Of an evaluation's inputs (the backbuffer first), those to move back from the layout for reading to the general
	 * layout once it is recorded: all but the backbuffer. NGX's frame generation leaves the backbuffer in the general
	 * layout itself: Khronos's validation layer saw it there after every evaluation, and a barrier from the layout for
	 * reading was a finding each frame (review INT-15). The other inputs it leaves as it found them.
	 */
	static <T> List<T> movedBack(List<T> inputs) {
		return inputs.subList(1, inputs.size());
	}

	/** What is in the general layout once an evaluation is recorded, and is only made visible, not moved: the backbuffer and the outputs. */
	static <T> List<T> leftGeneral(List<T> inputs, List<T> outputs) {
		List<T> left = new ArrayList<>(1 + outputs.size());
		left.add(inputs.get(0));
		left.addAll(outputs);
		return left;
	}

	private static int viewFormat(Dlss.View view) {
		return view == null ? 0 : view.image().format();
	}

	private static int viewWidth(Dlss.View view) {
		return view == null ? 0 : view.image().width();
	}

	private static int viewHeight(Dlss.View view) {
		return view == null ? 0 : view.image().height();
	}
}
