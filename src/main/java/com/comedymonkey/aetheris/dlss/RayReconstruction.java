package com.comedymonkey.aetheris.dlss;

import static org.lwjgl.vulkan.VK10.*;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import com.comedymonkey.aetheris.gfx.api.GpuResource;
import com.comedymonkey.aetheris.gfx.vk.Image;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanResources;

/**
 * NVIDIA's DLSS Ray Reconstruction on the mod's own Vulkan device, called through NGX's own interface (the DLSS SDK's
 * nvsdk_ngx_defs_dlssd.h and nvsdk_ngx_helpers_dlssd_vk.h, and its "DLSS-RR Integration Guide", "the RR guide" below).
 * It is DLSS with a denoiser inside: it takes the noisy traced colour at the render size, with the surfaces' albedo,
 * normals and roughness as guides, and gives back a denoised picture at the output size, in place of DLSS and the
 * engine's own denoisers both (RR guide, chapter 1 and 3.2). This is the spike of work list item 10
 * (docs/analysis/2026-12-03-dlss-ray-reconstruction.md): the bridge's calls and a self-test, not wired into the frame.
 * <ol>
 * <li>{@link Dlss.Libraries#load} with {@link DlssFiles.Nvidia#RAY_RECONSTRUCTION} checks NVIDIA's nvngx_dlssd.dll and
 * loads the mod's bridge; {@link Dlss.Libraries#extensions(DlssFiles.Nvidia)} asks NGX what Vulkan extensions it needs
 * and whether the card, driver and Windows can run it at all (RR guide 2.1: the DLSS guide's 2.3 with the feature
 * NVSDK_NGX_Feature_RayReconstruction).</li>
 * <li>{@link #on} asks NGX, started on the device, whether ray reconstruction may run, and why not (RR guide 2.1, the
 * DLSS guide's 5.2.6 with the SuperSamplingDenoising parameters).</li>
 * <li>{@link #optimalSettings} gives the render size for an output size and mode (RR guide 5.5), {@link #createFeature}
 * makes it (5.3), and {@link Feature#evaluate} records one evaluation into the device's batch (5.4).</li>
 * </ol>
 * Each feature has a parameter map of its own in the bridge, so DLSS's map is never touched by it. Not thread-safe: NGX
 * is not. Windows on x86-64 only.
 */
public final class RayReconstruction {
	/** How many images an evaluation hands the bridge (colour, depth, motion, output and six guides), and its arrays' lengths. */
	static final int IMAGES = 10, HANDLES = 2 * IMAGES, INTS = 3 * IMAGES + 4, FLOATS = 5 + 16 + 16;

	private final Ngx ngx;

	private RayReconstruction(Ngx ngx) {
		this.ngx = ngx;
	}

	/**
	 * Ray reconstruction on NGX started already on its device: asks whether it may run (RR guide 2.1).
	 *
	 * @throws Dlss.Unavailable saying why not, in a player's words
	 */
	public static RayReconstruction on(Ngx ngx) throws Dlss.Unavailable {
		ngx.ensureOpen();
		// (NGX looks for its features' libraries once, as it starts: see Ngx.knows)
		if (!ngx.knows(DlssFiles.Nvidia.RAY_RECONSTRUCTION))
			throw new Dlss.Unavailable("NVIDIA's DLSS Ray Reconstruction library (" + DlssFiles.RECONSTRUCTION_NAME
				+ ") was not in its folder when NVIDIA's NGX was started, so NGX cannot run it until it is started again");
		int[] capabilities = new int[5];
		int result = NgxBridge.reconstructionCapabilities(ngx.context, capabilities);
		if (NgxBridge.failed(result))
			throw new Dlss.Unavailable("NVIDIA's driver could not say whether DLSS Ray Reconstruction can run (" + Dlss.describe(result) + ")");
		String problem = capabilityProblem(capabilities);
		if (problem != null)
			throw new Dlss.Unavailable(problem);
		return new RayReconstruction(ngx);
	}

	/**
	 * Why ray reconstruction may not run once NGX has started, from what it reports (RR guide 2.1, the DLSS guide's
	 * 5.2.6), for a player; null when it may. As for frame generation, its being available is what decides: an
	 * initialisation result NGX does not give is no refusal once it says available.
	 *
	 * @param capabilities available, needs a newer driver, the oldest driver's major and minor version, and the feature's
	 *                     initialisation result, each -1 where NGX would not say
	 */
	static String capabilityProblem(int[] capabilities) {
		int available = capabilities[0], needsDriver = capabilities[1], major = capabilities[2], minor = capabilities[3], initResult = capabilities[4];
		if (needsDriver == 1)
			return "DLSS Ray Reconstruction needs a newer NVIDIA graphics driver" + (major >= 0 && minor >= 0 ? " (version " + major + "." + minor + " or later)" : "");
		if (available != 1) {
			if (initResult == NgxBridge.FAIL_DENIED)
				return "NVIDIA's driver does not allow DLSS Ray Reconstruction for Aetheris";
			// (NVSDK_NGX_Result_FAIL_UnableToInitializeFeature)
			if (initResult == 0xBAD0000B)
				return "NVIDIA's driver could not load DLSS Ray Reconstruction's library (" + DlssFiles.RECONSTRUCTION_NAME + ")";
			return "this graphics card or its driver does not offer DLSS Ray Reconstruction (it needs an NVIDIA RTX card)";
		}
		return null;
	}

	/** The version of NVIDIA's library that was checked and handed to NGX, as its file says: "310.9.16.0". */
	public String version() {
		return ngx.libraries().version(DlssFiles.Nvidia.RAY_RECONSTRUCTION);
	}

	/**
	 * The render size ray reconstruction wants for this output size and mode on this card, or null when the mode is not
	 * offered for it (RR guide 3.2 and 5.5: performance, balanced, quality, ultra performance and DLAA).
	 *
	 * @throws IllegalStateException when NGX cannot answer at all
	 */
	public Dlss.RenderSize optimalSettings(int outputWidth, int outputHeight, DlssQuality quality) {
		ngx.ensureOpen();
		int[] out = new int[6];
		int result = NgxBridge.reconstructionOptimalSettings(ngx.context, outputWidth, outputHeight, quality.ngxValue(), out);
		if (NgxBridge.failed(result))
			throw new IllegalStateException("DLSS Ray Reconstruction could not give its render size for " + outputWidth + "x" + outputHeight + " in " + quality + " ("
				+ Dlss.describe(result) + ")");
		if (out[0] == 0 || out[1] == 0)
			return null;
		return new Dlss.RenderSize(out[0], out[1], out[4], out[5], out[2], out[3]);
	}

	/** The video memory ray reconstruction holds, in bytes, or -1 when NGX will not say (RR guide 3.9). */
	public long memoryBytes() {
		ngx.ensureOpen();
		long[] out = new long[3];
		return NgxBridge.failed(NgxBridge.reconstructionStats(ngx.context, out)) ? -1 : out[0];
	}

	/** Whether NVIDIA's library reports itself as a development build, which draws its overlay (RR guide 8.1). */
	public boolean developmentBuild() {
		ngx.ensureOpen();
		long[] out = new long[3];
		return !NgxBridge.failed(NgxBridge.reconstructionStats(ngx.context, out)) && out[2] != 0;
	}

	/**
	 * Makes ray reconstruction for a render size and output size (RR guide 5.3). The render size is to be the optimal one
	 * {@link #optimalSettings} gave for the mode: it has no dynamic resolution (3.3). Making it records work that is
	 * submitted and waited for here, or added to the device's batch if one is begun.
	 *
	 * @param roughnessInNormals whether roughness is read from the normals' alpha (3.4.4), with no image of its own
	 * @param hardwareDepth      whether depth is the depth buffer's, 0 to 1, rather than the distance along the view
	 *                           (3.4.7)
	 * @throws IllegalArgumentException for an output smaller than DLSS's least, or automatic exposure, which ray
	 *                                  reconstruction does not have (3.7)
	 * @throws IllegalStateException    with NGX's reason when it will not
	 */
	public Feature createFeature(String label, int renderWidth, int renderHeight, int outputWidth, int outputHeight, DlssQuality quality, Set<Dlss.Flag> flags,
		boolean roughnessInNormals, boolean hardwareDepth) {
		ngx.ensureOpen();
		if (outputWidth < 64 || outputHeight < 32)
			throw new IllegalArgumentException(label + ": DLSS's output must be at least 64x32, not " + outputWidth + "x" + outputHeight);
		if (flags.contains(Dlss.Flag.AUTO_EXPOSURE))
			throw new IllegalArgumentException(label + ": DLSS Ray Reconstruction has no exposure of any kind (RR guide 3.7)");
		int[] result = new int[1];
		long[] handle = new long[1];
		ngx.device().record(commands -> handle[0] = NgxBridge.reconstructionCreate(ngx.context, commands.address(), renderWidth, renderHeight, outputWidth, outputHeight,
			quality.ngxValue(), Dlss.Flag.bits(flags), roughnessInNormals ? 1 : 0, hardwareDepth ? 1 : 0, result));
		if (handle[0] == 0)
			throw new IllegalStateException(label + ": DLSS Ray Reconstruction would not be made for " + renderWidth + "x" + renderHeight + " to " + outputWidth + "x"
				+ outputHeight + " (" + Dlss.describe(result[0]) + ")");
		return new Feature(label, handle[0], renderWidth, renderHeight, outputWidth, outputHeight, roughnessInNormals);
	}

	/**
	 * The surfaces as ray reconstruction is told of them, each at the render size (RR guide 3.4).
	 *
	 * @param diffuseAlbedo      the diffuse part of the surface's colour, three channels, linear, not sRGB; (0.5, 0.5,
	 *                           0.5) for the sky (3.4.1)
	 * @param specularAlbedo     the average specular reflectance seen from the camera (the guide's appendix gives the
	 *                           sums); 0 for the sky (3.4.2)
	 * @param normals            the shading normals, in world space unless specular motion vectors are given; 0 for the
	 *                           sky; with roughness in alpha when the feature was made so (3.4.3)
	 * @param roughness          linear roughness in the first channel, 0 for the sky; null when it is in the normals'
	 *                           alpha (3.4.4)
	 * @param specularHitDistance the distance in world units from each surface to what its reflection ray met, 65504 for
	 *                           the sky; null for none (3.4.9). Needs the camera's matrices.
	 * @param specularMotion     motion vectors of what is seen in reflections; null for none (3.4.8)
	 */
	public record Guides(Dlss.View diffuseAlbedo, Dlss.View specularAlbedo, Dlss.View normals, Dlss.View roughness, Dlss.View specularHitDistance,
		Dlss.View specularMotion) {}

	/** An image as the bridge is handed it: its handles, Vulkan format and size, or all 0 for one not given. */
	record Described(long image, long view, int format, int width, int height) {
		static final Described NONE = new Described(0, 0, 0, 0, 0);

		static Described of(Dlss.View view) {
			return view == null ? NONE : new Described(view.image().handle(), view.view().handle(), view.image().format(), view.image().width(), view.image().height());
		}
	}

	/** The handles the bridge reads: each image's image and view, in order. */
	static long[] handles(List<Described> images) {
		requireAll(images);
		long[] handles = new long[HANDLES];
		for (int k = 0; k < IMAGES; k++) {
			handles[2 * k] = images.get(k).image();
			handles[2 * k + 1] = images.get(k).view();
		}
		return handles;
	}

	/** The whole numbers the bridge reads: each image's format, width and height, then the depth's aspect, the render size and the reset. */
	static int[] ints(List<Described> images, int depthAspect, int renderWidth, int renderHeight, boolean reset) {
		requireAll(images);
		int[] ints = new int[INTS];
		for (int k = 0; k < IMAGES; k++) {
			ints[3 * k] = images.get(k).format();
			ints[3 * k + 1] = images.get(k).width();
			ints[3 * k + 2] = images.get(k).height();
		}
		ints[3 * IMAGES] = depthAspect;
		ints[3 * IMAGES + 1] = renderWidth;
		ints[3 * IMAGES + 2] = renderHeight;
		ints[3 * IMAGES + 3] = reset ? 1 : 0;
		return ints;
	}

	/**
	 * The numbers with a point the bridge reads: the jitter, the motion vectors' scale, the time since the last frame, and
	 * the two matrices, each row-major for a row vector on the left, as the RR guide's 3.4.9 says ("All matrices are Row
	 * Major Order and use left multiplication"): a JOML matrix as its {@code get(float[16])} lays it out (column-major for
	 * a column vector on the right, which is the same sixteen numbers; docs/phases/12-frame-generation.md).
	 */
	static float[] floats(float jitterX, float jitterY, float motionScaleX, float motionScaleY, float frameMillis, float[] worldToView, float[] viewToClip) {
		if (worldToView.length != 16 || viewToClip.length != 16)
			throw new IllegalArgumentException("the camera's matrices are sixteen numbers each");
		float[] floats = new float[FLOATS];
		floats[0] = jitterX;
		floats[1] = jitterY;
		floats[2] = motionScaleX;
		floats[3] = motionScaleY;
		floats[4] = frameMillis;
		System.arraycopy(worldToView, 0, floats, 5, 16);
		System.arraycopy(viewToClip, 0, floats, 21, 16);
		return floats;
	}

	private static void requireAll(List<Described> images) {
		if (images.size() != IMAGES)
			throw new IllegalArgumentException("ray reconstruction is handed " + IMAGES + " images, not " + images.size());
	}

	/**
	 * What is wrong with an evaluation's guides for a feature, or null: the three ray reconstruction always reads, and
	 * roughness unless the feature reads it from the normals' alpha (RR guide 3.4).
	 */
	static String guideProblem(Guides guides, boolean roughnessInNormals) {
		if (guides.diffuseAlbedo() == null || guides.specularAlbedo() == null || guides.normals() == null)
			return "ray reconstruction needs the diffuse albedo, the specular albedo and the normals";
		if (!roughnessInNormals && guides.roughness() == null)
			return "the feature was made to read roughness from an image of its own, and none was given";
		if (roughnessInNormals && guides.roughness() != null)
			return "the feature was made to read roughness from the normals' alpha, and an image of it was given as well";
		return null;
	}

	/** How many evaluations' timestamps a feature keeps, as for DLSS's ({@link Dlss#TIMED_EVALUATIONS}). */
	public static final int TIMED_EVALUATIONS = Dlss.TIMED_EVALUATIONS;

	/** One ray reconstruction: a render size denoised and brought up to an output size, with its history from frame to frame. */
	public final class Feature implements GpuResource {
		private final long handle;
		private final int renderWidth, renderHeight, outputWidth, outputHeight;
		private final boolean roughnessInNormals;
		private final VulkanResources.Entry entry;
		/** Two timestamps round each evaluation, in a ring as DLSS's feature keeps them, or 0 where the queue cannot take them. */
		private final long queries;
		private final float timestampNanos;
		private int evaluations;
		private final boolean[] timed = new boolean[TIMED_EVALUATIONS];

		private Feature(String label, long handle, int renderWidth, int renderHeight, int outputWidth, int outputHeight, boolean roughnessInNormals) {
			this.handle = handle;
			this.renderWidth = renderWidth;
			this.renderHeight = renderHeight;
			this.outputWidth = outputWidth;
			this.outputHeight = outputHeight;
			this.roughnessInNormals = roughnessInNormals;
			VulkanDevice device = ngx.device();
			long pool = 0;
			float period = 0;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
				vkGetPhysicalDeviceProperties(device.physical(), properties);
				if (properties.limits().timestampComputeAndGraphics()) {
					LongBuffer made = stack.mallocLong(1);
					if (vkCreateQueryPool(device.device(), VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2 * TIMED_EVALUATIONS),
						null, made) == VK_SUCCESS) {
						pool = made.get(0);
						period = properties.limits().timestampPeriod();
					}
				}
			}
			this.queries = pool;
			this.timestampNanos = period;
			long own = pool;
			this.entry = device.track("ray reconstruction feature", label + " (" + renderWidth + "x" + renderHeight + " to " + outputWidth + "x" + outputHeight + ")", () -> {
				// (released only when no evaluation of it is still on the GPU, and not once NGX is shut down: as DLSS's feature)
				device.waitIdleUnlessClosing();
				if (ngx.isOpen())
					NgxBridge.reconstructionRelease(ngx.context, handle);
				if (own != 0)
					vkDestroyQueryPool(device.device(), own, null);
			});
		}

		@Override
		public String label() {
			return entry.label();
		}

		public int renderWidth() {
			return renderWidth;
		}

		public int renderHeight() {
			return renderHeight;
		}

		public int outputWidth() {
			return outputWidth;
		}

		public int outputHeight() {
			return outputHeight;
		}

		/**
		 * Records one evaluation into the device's batch, as DLSS's feature records its own ({@link Dlss.Feature#evaluate}):
		 * every image in the general layout before and after, the inputs moved to the layout for being read and back.
		 *
		 * @param colour       the noisy traced frame at render size, linear (RR guide 3.4.5)
		 * @param depth        its depth at render size, as the feature was made to read it
		 * @param motion       motion vectors at render size, as DLSS takes them (3.4.6)
		 * @param output       where the denoised frame is written, at output size, made with storage use (3.4.16)
		 * @param worldToView  the camera's world-to-view matrix ({@link #floats} says how it is laid out); read with a
		 *                     specular hit distance
		 * @param viewToClip   its view-to-clip matrix, likewise
		 * @param frameMillis  the time since the last frame in milliseconds, 0 when not known
		 * @param reset        true for the first frame after a cut: the history is forgotten (3.8)
		 * @throws IllegalArgumentException for a guide missing, a scale of 0, or an image smaller than the feature's sizes
		 * @throws IllegalStateException    with NGX's reason when the evaluation is refused
		 */
		public void evaluate(Dlss.View colour, Dlss.View depth, Dlss.View motion, Dlss.View output, Guides guides, float[] worldToView, float[] viewToClip,
			float jitterX, float jitterY, float motionScaleX, float motionScaleY, float frameMillis, boolean reset) {
			ngx.ensureOpen();
			if (!entry.isOpen())
				throw new IllegalStateException(label() + " was closed");
			String problem = guideProblem(guides, roughnessInNormals);
			if (problem != null)
				throw new IllegalArgumentException(label() + ": " + problem);
			if (motionScaleX == 0 || motionScaleY == 0)
				throw new IllegalArgumentException(label() + ": a motion vector scale of 0 (DLSS takes 1 for unscaled)");
			List<Dlss.View> views = Arrays.asList(colour, depth, motion, output, guides.diffuseAlbedo(), guides.specularAlbedo(), guides.normals(), guides.roughness(),
				guides.specularHitDistance(), guides.specularMotion());
			String[] names = {"colour", "depth", "motion vectors", "output", "diffuse albedo", "specular albedo", "normals", "roughness", "specular hit distance",
				"specular motion vectors"};
			List<Described> described = new ArrayList<>(IMAGES);
			List<Image> inputs = new ArrayList<>(IMAGES);
			for (int k = 0; k < IMAGES; k++) {
				Dlss.View view = views.get(k);
				if (view != null) {
					boolean isOutput = k == 3;
					requireSize(view, isOutput ? outputWidth : renderWidth, isOutput ? outputHeight : renderHeight, names[k]);
					if (!isOutput)
						inputs.add(view.image());
				}
				described.add(Described.of(view));
			}
			long[] handles = handles(described);
			// (depth with the aspect its image was made with: colour for the game's R32F, depth for the start-up check's)
			int[] ints = ints(described, depth == null ? VK_IMAGE_ASPECT_DEPTH_BIT : Dlss.aspect(depth.image()), renderWidth, renderHeight, reset);
			float[] floats = floats(jitterX, jitterY, motionScaleX, motionScaleY, frameMillis, worldToView, viewToClip);
			int[] result = new int[1];
			int pair = evaluations % TIMED_EVALUATIONS;
			ngx.device().record(commands -> {
				try (MemoryStack stack = MemoryStack.stackPush()) {
					Dlss.layouts(commands, inputs, List.of(output.image()), VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, stack);
					if (queries != 0) {
						vkCmdResetQueryPool(commands, queries, 2 * pair, 2);
						vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, 2 * pair);
					}
					result[0] = NgxBridge.reconstructionEvaluate(ngx.context, handle, commands.address(), handles, ints, floats);
					if (queries != 0)
						vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, 2 * pair + 1);
					Dlss.layouts(commands, inputs, List.of(output.image()), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
				}
			});
			timed[pair] = queries != 0 && !NgxBridge.failed(result[0]);
			evaluations++;
			if (NgxBridge.failed(result[0]))
				throw new IllegalStateException(label() + ": DLSS Ray Reconstruction refused the evaluation (" + Dlss.describe(result[0]) + ")");
		}

		/**
		 * How long the GPU took over the last evaluation, in milliseconds, once it has run; NaN before then, or where the
		 * card cannot time it. Does not wait.
		 */
		public double lastGpuMillis() {
			int evaluation = evaluations - 1;
			if (evaluation < 0 || !entry.isOpen())
				return Double.NaN;
			int pair = evaluation % TIMED_EVALUATIONS;
			if (!timed[pair])
				return Double.NaN;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer stamps = stack.mallocLong(2);
				if (vkGetQueryPoolResults(ngx.device().device(), queries, 2 * pair, 2, stamps, Long.BYTES, VK_QUERY_RESULT_64_BIT) != VK_SUCCESS)
					return Double.NaN;
				return (stamps.get(1) - stamps.get(0)) * (double) timestampNanos / 1.0e6;
			}
		}

		/** Releases the feature, after waiting for the GPU to finish with it. */
		@Override
		public void close() {
			entry.release();
		}

		private void requireSize(Dlss.View view, int width, int height, String what) {
			if (view.image().width() < width || view.image().height() < height)
				throw new IllegalArgumentException(label() + ": the " + what + " image is " + view.image().width() + "x" + view.image().height() + ", smaller than " + width
					+ "x" + height);
		}
	}
}
