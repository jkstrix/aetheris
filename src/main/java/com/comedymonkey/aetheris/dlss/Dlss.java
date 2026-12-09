package com.comedymonkey.aetheris.dlss;

import static org.lwjgl.vulkan.VK10.*;

import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import com.comedymonkey.aetheris.gfx.api.GpuResource;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.vk.Image;
import com.comedymonkey.aetheris.gfx.vk.ImageView;
import com.comedymonkey.aetheris.gfx.vk.LargeStackThread;
import com.comedymonkey.aetheris.gfx.vk.Texture;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanFormats;
import com.comedymonkey.aetheris.gfx.vk.VulkanResources;

/**
 * NVIDIA's DLSS Super Resolution on the mod's own Vulkan device (docs/architecture/13-upscaling-and-frame-generation.md,
 * stage N1; docs/phases/11-dlss-bridge.md). In order:
 * <ol>
 * <li>{@link Libraries#load} finds and checks both libraries, unpacks the mod's own and loads it, or says in words a
 * player can read why DLSS is not available ({@link Unavailable}). Nothing is downloaded here: NVIDIA's library is
 * fetched only by {@link DlssDownload}, with the player's consent.</li>
 * <li>{@link Libraries#extensions} asks NGX which Vulkan instance and device extensions it needs on this card, before
 * the device is made; {@link VulkanDevice#create(Path, List, List)} is given them.</li>
 * <li>{@link #open} starts NGX on that device and asks whether DLSS may run here.</li>
 * <li>{@link #optimalSettings} gives the render size for an output size and quality mode, {@link #createFeature} makes
 * DLSS for a render and output size, and {@link Feature#evaluate} records one upscale into the device's current batch,
 * between a hand-over from OpenGL and the hand-back ({@link VulkanDevice#beginBatch}, {@link VulkanDevice#endBatch}).</li>
 * </ol>
 * The NGX instance and every feature are objects of the device's, with labels: closed by their user, features first,
 * and named in the device's report of forgotten objects if they are not.
 * <p>
 * The mod tells NGX who it is with a project id of its own and the custom engine type, which is how the guide says an
 * engine without an application id from NVIDIA is to start NGX (sections 2.3 and 5.2.1). Not thread-safe: NGX is not
 * (section 5.2.4). Windows on x86-64 only.
 */
public final class Dlss implements GpuResource {
	/**
	 * Aetheris's project id for NGX: a GUID made once for the mod, as section 5.2.1 asks of an engine of its own. If
	 * NVIDIA ever issues the mod an application id, NGX is to be started with that instead (the same section).
	 */
	public static final String PROJECT_ID = "70f50dc5-8193-44b3-a404-5c3c766a01fe";

	/** How DLSS is to read what it is given, chosen when a feature is made (DLSS programming guide, sections 3.6.2, 3.8.1, 3.10, 5.3). */
	public enum Flag {
		/** The colour is linear high dynamic range, not 0 to 1 in a perceptual encoding (section 3.1.2). */
		HDR(1),
		/** Motion vectors are at the render size, as the engine's are (section 3.6.2). */
		MOTION_LOW_RES(1 << 1),
		/** Motion vectors include the jitter, which DLSS then takes out (section 3.6.2). */
		MOTION_JITTERED(1 << 2),
		/** Depth is 1 at the near plane and 0 at the far (section 3.8.1). */
		DEPTH_INVERTED(1 << 3),
		/** DLSS works out the exposure itself, and no exposure image is given (section 3.10). */
		AUTO_EXPOSURE(1 << 6);

		final int bit;

		Flag(int bit) {
			this.bit = bit;
		}

		static int bits(Set<Flag> flags) {
			int bits = 0;
			for (Flag flag : flags)
				bits |= flag.bit;
			return bits;
		}
	}

	/** DLSS cannot be used here; {@link #getMessage} says why, for a player. */
	public static final class Unavailable extends Exception {
		private static final long serialVersionUID = 1L;

		public Unavailable(String reason) {
			super(reason);
		}

		Unavailable(String reason, Throwable cause) {
			super(reason, cause);
		}
	}

	/** What NGX needs the Vulkan device made with. */
	public record Extensions(List<String> instance, List<String> device) {}

	/**
	 * The render size DLSS wants for an output size and mode, and the range it accepts while running (DLSS programming
	 * guide, sections 3.2.2 and 5.2.8): the optimal size is what a feature is to be made for.
	 */
	public record RenderSize(int width, int height, int minWidth, int minHeight, int maxWidth, int maxHeight) {}

	/** An image as DLSS is handed it: the image and a view of the whole of it. */
	public record View(Image image, ImageView view) {
		/** The Vulkan side of a texture of the Vulkan device: what a device link's {@code onSecond()} hands out. */
		public static View of(GpuTexture texture) {
			if (!(texture instanceof Texture vulkan))
				throw new IllegalArgumentException(texture.label() + " is not a texture of a Vulkan device");
			return new View(vulkan.image, vulkan.view);
		}
	}

	/** Both libraries, found, checked and loaded: ready to ask NGX what it needs and to start it on a device. */
	public static final class Libraries {
		private final DlssFiles files;
		private final String engineVersion;

		private Libraries(DlssFiles files, String engineVersion) {
			this.files = files;
			this.engineVersion = engineVersion;
		}

		/**
		 * Checks NVIDIA's library (it must be the pinned version), unpacks the mod's own bridge from the jar if the copy in
		 * the game's folder is not the same, and loads the bridge. Downloads nothing.
		 *
		 * @param gameDirectory the game's folder
		 * @param engineVersion the mod's version, which NGX is told as the engine's (DLSS programming guide, section 5.2.3)
		 * @throws Unavailable saying why not, in words a player can read
		 */
		public static Libraries load(Path gameDirectory, String engineVersion) throws Unavailable {
			return load(gameDirectory, engineVersion, Set.of(DlssFiles.Nvidia.SUPER_RESOLUTION));
		}

		/**
		 * As {@link #load(Path, String)}, checking the NVIDIA libraries named: DLSS's for DLSS, frame generation's for frame
		 * generation, each feature needing only its own.
		 *
		 * @throws Unavailable saying why not, in words a player can read
		 */
		public static Libraries load(Path gameDirectory, String engineVersion, Set<DlssFiles.Nvidia> needed) throws Unavailable {
			if (!DlssFiles.platformSupported())
				throw new Unavailable("DLSS needs 64-bit Windows on an Intel or AMD processor");
			DlssFiles files = new DlssFiles(gameDirectory);
			for (DlssFiles.Nvidia library : DlssFiles.Nvidia.values()) {
				if (!needed.contains(library))
					continue;
				DlssFiles.NvidiaState state = files.state(library);
				if (state != DlssFiles.NvidiaState.READY)
					throw new Unavailable(files.problem(library, state));
			}
			byte[] bridge;
			try {
				bridge = DlssFiles.nativeFromJar();
			} catch (IOException e) {
				throw new Unavailable("Aetheris could not read its DLSS library from its own jar: " + e.getMessage(), e);
			}
			if (bridge == null)
				throw new Unavailable("this build of Aetheris was made without its DLSS library");
			Path unpacked;
			try {
				unpacked = files.unpackNative(bridge);
				Files.createDirectories(files.ngxDataFolder());
			} catch (IOException e) {
				throw new Unavailable("Aetheris could not put its DLSS library in " + files.nativeFolder() + ": " + e.getMessage(), e);
			}
			try {
				NgxBridge.load(unpacked.toAbsolutePath().toString());
				int abi = NgxBridge.abiVersion();
				if (abi != NgxBridge.ABI_VERSION)
					throw new Unavailable("Aetheris's DLSS library is from another version of the mod (" + abi + " where " + NgxBridge.ABI_VERSION + " was expected)");
			} catch (UnsatisfiedLinkError e) {
				throw new Unavailable("Windows would not load Aetheris's DLSS library: " + e.getMessage(), e);
			}
			return new Libraries(files, engineVersion);
		}

		/** The file version of NVIDIA's DLSS library, "310.9.16.0", or null if it has none. */
		public String nvidiaVersion() {
			return version(DlssFiles.Nvidia.SUPER_RESOLUTION);
		}

		/** The file version of one of NVIDIA's libraries, "310.9.16.0", or null if it has none or is not there. */
		public String version(DlssFiles.Nvidia library) {
			return NgxBridge.fileVersion(files.file(library).toAbsolutePath().toString());
		}

		public DlssFiles files() {
			return files;
		}

		/**
		 * The Vulkan extensions NGX needs on this card (DLSS programming guide, section 2.3.1). The device ones depend on the
		 * card, so a Vulkan instance is made just to ask, on the card {@link VulkanDevice#create} will choose, and let go
		 * of again. NGX is also asked here whether the card, driver and Windows can run DLSS at all (section 2.3).
		 *
		 * @throws Unavailable when NGX cannot say, Vulkan is missing, or the system cannot run DLSS
		 */
		public Extensions extensions() throws Unavailable {
			return extensions(DlssFiles.Nvidia.SUPER_RESOLUTION);
		}

		/**
		 * As {@link #extensions()}, for one feature of NGX's: DLSS, or DLSS Frame Generation (frame generation guide 4, and
		 * its API reference for the two extension queries).
		 *
		 * @throws Unavailable when NGX cannot say, Vulkan is missing, or the system cannot run the feature
		 */
		public Extensions extensions(DlssFiles.Nvidia feature) throws Unavailable {
			int[] result = new int[3];
			String[] instance = NgxBridge.instanceExtensions(feature.ngxFeature(), PROJECT_ID, engineVersion, dataPath(), featurePath(), result);
			if (instance == null)
				throw new Unavailable("NVIDIA's driver could not say what " + feature.feature() + " needs from Vulkan (" + describe(result[0]) + ")");
			List<String> instanceList = List.of(instance);
			Object[] device;
			try {
				// (making an instance needs LWJGL's large scratch stack: see LargeStackThread)
				device = LargeStackThread.call(() -> askDevice(feature, instanceList));
			} catch (LinkageError | RuntimeException | OutOfMemoryError e) {
				// (LWJGL reports a scratch stack too small for the card's extension list as running out of memory)
				throw new Unavailable("Vulkan is not available: " + e.getMessage(), e);
			}
			if (device[0] instanceof String problem)
				throw new Unavailable(problem);
			return new Extensions(instanceList, List.of((String[]) device[1]));
		}

		/** @return a problem in [0], or null there and the device extensions in [1] */
		private Object[] askDevice(DlssFiles.Nvidia feature, List<String> instanceExtensions) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				PointerBuffer names = stack.mallocPointer(instanceExtensions.size());
				for (String name : instanceExtensions)
					names.put(stack.UTF8(name));
				VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack).sType$Default()
					.pApplicationInfo(VkApplicationInfo.calloc(stack).sType$Default().pApplicationName(stack.UTF8("Aetheris")).apiVersion(VK12.VK_API_VERSION_1_2))
					.ppEnabledExtensionNames(names.flip());
				PointerBuffer pointer = stack.mallocPointer(1);
				int made = vkCreateInstance(info, null, pointer);
				if (made != VK_SUCCESS)
					return new Object[] {"Vulkan would not make an instance with the extensions DLSS needs (error " + made + ")", null};
				VkInstance instance = new VkInstance(pointer.get(0), info);
				try {
					VkPhysicalDevice physical = VulkanDevice.openGlPhysicalDevice(instance, VkPhysicalDeviceProperties.malloc(stack), stack);
					int[] result = new int[3];
					NgxBridge.featureRequirements(feature.ngxFeature(), instance.address(), physical.address(), PROJECT_ID, engineVersion, dataPath(), featurePath(),
						result);
					if (!NgxBridge.failed(result[0]) && result[1] != 0)
						return new Object[] {requirementProblem(result[1], feature), null};
					String[] device = NgxBridge.deviceExtensions(feature.ngxFeature(), instance.address(), physical.address(), PROJECT_ID, engineVersion, dataPath(),
						featurePath(), result);
					if (device == null)
						return new Object[] {"NVIDIA's driver could not say what " + feature.feature() + " needs from this graphics card (" + describe(result[0]) + ")", null};
					return new Object[] {null, device};
				} finally {
					vkDestroyInstance(instance, null);
				}
			}
		}

		/** The libraries of NVIDIA that are in their folder now, whatever their version: what NGX finds if it starts now. */
		public Set<DlssFiles.Nvidia> present() {
			return files.present();
		}

		String dataPath() {
			return files.ngxDataFolder().toAbsolutePath().toString();
		}

		String featurePath() {
			return files.nvidiaFolder().toAbsolutePath().toString();
		}

		String engineVersion() {
			return engineVersion;
		}
	}

	private final Ngx ngx;
	/** Whether NGX was started for this alone, and is shut down with it. */
	private final boolean ownsNgx;
	private final VulkanDevice device;
	private final Libraries libraries;
	private final long context;
	private boolean closed;

	private Dlss(Ngx ngx, boolean ownsNgx) {
		this.ngx = ngx;
		this.ownsNgx = ownsNgx;
		this.device = ngx.device();
		this.libraries = ngx.libraries();
		this.context = ngx.context;
	}

	/**
	 * Starts NGX on a device made with the {@link Libraries#extensions extensions} it asked for (DLSS programming guide,
	 * section 5.2), for DLSS alone, and asks whether DLSS may run (section 5.2.6). Closing it shuts NGX down. The start-up
	 * check uses this; the frame uses {@link #on} with the NGX it shares with frame generation.
	 *
	 * @throws Unavailable saying why not
	 */
	public static Dlss open(VulkanDevice device, Libraries libraries) throws Unavailable {
		Ngx ngx = Ngx.open(device, libraries);
		try {
			return on(ngx, true);
		} catch (Unavailable | RuntimeException e) {
			ngx.close();
			throw e;
		}
	}

	/**
	 * DLSS on NGX started already, and shared: asks whether DLSS may run (DLSS programming guide, section 5.2.6). Closing
	 * it leaves NGX started, for its owner to shut down.
	 *
	 * @throws Unavailable saying why not
	 */
	public static Dlss on(Ngx ngx) throws Unavailable {
		return on(ngx, false);
	}

	private static Dlss on(Ngx ngx, boolean owns) throws Unavailable {
		ngx.ensureOpen();
		int[] capabilities = new int[5];
		NgxBridge.capabilities(ngx.context, capabilities);
		String problem = capabilityProblem(capabilities);
		if (problem != null)
			throw new Unavailable(problem);
		return new Dlss(ngx, owns);
	}

	@Override
	public String label() {
		return "DLSS on " + device.name();
	}

	/** The version of NVIDIA's library that was checked and handed to NGX, as its file says: "310.9.16.0". */
	public String version() {
		return libraries.nvidiaVersion();
	}

	/**
	 * The render size DLSS wants for this output size and mode on this card, or null when the mode is not offered for
	 * it (DLSS programming guide, section 5.2.8).
	 *
	 * @throws IllegalStateException when NGX cannot answer at all
	 */
	public RenderSize optimalSettings(int outputWidth, int outputHeight, DlssQuality quality) {
		ensureOpen();
		int[] out = new int[6];
		int result = NgxBridge.optimalSettings(context, outputWidth, outputHeight, quality.ngxValue(), out);
		if (NgxBridge.failed(result))
			throw new IllegalStateException("DLSS could not give its render size for " + outputWidth + "x" + outputHeight + " in " + quality + " (" + describe(result) + ")");
		if (out[0] == 0 || out[1] == 0)
			return null;
		return new RenderSize(out[0], out[1], out[4], out[5], out[2], out[3]);
	}

	/**
	 * Makes DLSS for a render size and output size (DLSS programming guide, section 5.3). The render size is to be the
	 * optimal one {@link #optimalSettings} gave for the mode. Making it records work that is submitted and waited for
	 * here, or added to the device's batch if one is begun.
	 *
	 * @throws IllegalStateException with NGX's reason when it will not
	 */
	public Feature createFeature(String label, int renderWidth, int renderHeight, int outputWidth, int outputHeight, DlssQuality quality, Set<Flag> flags) {
		ensureOpen();
		// (the guide's limit: at least 64 wide and 32 high, section 5.3)
		if (outputWidth < 64 || outputHeight < 32)
			throw new IllegalArgumentException(label + ": DLSS's output must be at least 64x32, not " + outputWidth + "x" + outputHeight);
		int[] result = new int[1];
		long[] handle = new long[1];
		device.record(commands -> handle[0] = NgxBridge.createFeature(context, commands.address(), renderWidth, renderHeight, outputWidth, outputHeight,
			quality.ngxValue(), Flag.bits(flags), result));
		if (handle[0] == 0)
			throw new IllegalStateException(label + ": DLSS would not be made for " + renderWidth + "x" + renderHeight + " to " + outputWidth + "x" + outputHeight + " ("
				+ describe(result[0]) + ")");
		return new Feature(label, handle[0], renderWidth, renderHeight, outputWidth, outputHeight, flags.isEmpty() ? EnumSet.noneOf(Flag.class) : EnumSet.copyOf(flags));
	}

	/** The video memory DLSS holds over all its features, in bytes, or -1 when NGX will not say (DLSS programming guide, section 3.14). */
	public long memoryBytes() {
		ensureOpen();
		long[] out = new long[3];
		return NgxBridge.failed(NgxBridge.stats(context, out)) ? -1 : out[0];
	}

	/** Whether NVIDIA's library reports itself as a development build, which draws a watermark (DLSS programming guide, section 3.18). */
	public boolean developmentBuild() {
		ensureOpen();
		long[] out = new long[3];
		return !NgxBridge.failed(NgxBridge.stats(context, out)) && out[2] != 0;
	}

	/**
	 * Done with DLSS: every feature must be closed first (DLSS programming guide, section 5.6). NGX is shut down with it
	 * only when it was started for DLSS alone ({@link #open}).
	 */
	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		if (ownsNgx)
			ngx.close();
	}

	private void ensureOpen() {
		if (closed || !ngx.isOpen())
			throw new IllegalStateException(label() + " was closed");
	}

	/** How many evaluations' timestamps a feature keeps. */
	public static final int TIMED_EVALUATIONS = 4;

	/** One DLSS: a render size upscaled to an output size, with its history from frame to frame. */
	public final class Feature implements GpuResource {
		private final long handle;
		private final int renderWidth, renderHeight, outputWidth, outputHeight;
		private final Set<Flag> flags;
		private final VulkanResources.Entry featureEntry;
		/**
		 * Two timestamps around each evaluation, in a ring of {@link #TIMED_EVALUATIONS} pairs so that an evaluation's are
		 * still there to read when the GPU has done it, a frame or two later; or 0 where the queue cannot take them.
		 */
		private final long queries;
		private final float timestampNanos;
		/** Evaluations recorded so far; each pair's evaluation was timed (NGX accepted it). */
		private int evaluations;
		private final boolean[] timed = new boolean[TIMED_EVALUATIONS];

		private Feature(String label, long handle, int renderWidth, int renderHeight, int outputWidth, int outputHeight, Set<Flag> flags) {
			this.handle = handle;
			this.renderWidth = renderWidth;
			this.renderHeight = renderHeight;
			this.outputWidth = outputWidth;
			this.outputHeight = outputHeight;
			this.flags = flags;
			long pool = 0;
			float period = 0;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.malloc(stack);
				vkGetPhysicalDeviceProperties(device.physical(), properties);
				if (properties.limits().timestampComputeAndGraphics()) {
					LongBuffer made = stack.mallocLong(1);
					if (vkCreateQueryPool(device.device(), VkQueryPoolCreateInfo.calloc(stack).sType$Default().queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2 * TIMED_EVALUATIONS), null,
						made) == VK_SUCCESS) {
						pool = made.get(0);
						period = properties.limits().timestampPeriod();
					}
				}
			}
			this.queries = pool;
			this.timestampNanos = period;
			long own = pool;
			this.featureEntry = device.track("DLSS feature", label + " (" + renderWidth + "x" + renderHeight + " to " + outputWidth + "x" + outputHeight + ")", () -> {
				// (a feature is released only when no evaluation of it is still on the GPU: section 5.5)
				device.waitIdleUnlessClosing();
				// (not once NGX is shut down: shutting down releases its features, and a call after it is into a library
				// that has let go of everything; the device's own sweep at close can come after NGX's)
				if (ngx.isOpen())
					NgxBridge.releaseFeature(context, handle);
				if (own != 0)
					vkDestroyQueryPool(device.device(), own, null);
			});
		}

		@Override
		public String label() {
			return featureEntry.label();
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
		 * Records one upscale into the device's batch, so that it runs between a hand-over from OpenGL and the hand-back
		 * (outside a batch it is submitted and waited for). Every image is in the general layout before and after, as the
		 * device's shared images are when they change hands; for DLSS the inputs are moved to the layout for being read
		 * and back (DLSS programming guide, section 3.4).
		 * <p>
		 * The render area is the feature's render size, from the top-left of each input.
		 *
		 * @param colour       the frame at render size, made with sampled use
		 * @param depth        its depth, at render size; 0 near and 1 far unless the feature was made with
		 *                     {@link Flag#DEPTH_INVERTED}
		 * @param motion       motion vectors, two 16- or 32-bit floats: for each pixel, how far in render pixels to where it
		 *                     was the frame before (section 3.6.1)
		 * @param output       where the upscaled frame is written, at output size, made with storage use
		 * @param exposure     a 1x1 image whose first channel is the exposure (section 3.9); null when the colour is not
		 *                     {@link Flag#HDR} or the feature works it out itself ({@link Flag#AUTO_EXPOSURE})
		 * @param jitterX      this frame's jitter in render pixels, -0.5 to 0.5, in the directions of the motion vectors
		 *                     ({@link DlssJitter}; section 3.7.3)
		 * @param motionScaleX what each motion vector is multiplied by to make it render pixels: 1 when it is already
		 *                     (section 3.6.3); never 0
		 * @param reset        true for the first frame after a cut, a teleport or a change of size: DLSS forgets its history
		 *                     (section 3.13)
		 * @throws IllegalArgumentException for an exposure image missing where it is needed, a scale of 0, or an image
		 *                                  smaller than the feature's sizes
		 * @throws IllegalStateException    with NGX's reason when the evaluation is refused
		 */
		public void evaluate(View colour, View depth, View motion, View output, View exposure, float jitterX, float jitterY, float motionScaleX, float motionScaleY,
			boolean reset) {
			evaluate(colour, depth, motion, output, exposure, null, jitterX, jitterY, motionScaleX, motionScaleY, reset);
		}

		/**
		 * The same, with a mask of the pixels at which DLSS is to lean on this frame's colour rather than its history
		 * (pInBiasCurrentColorMask; review VK9): a single channel at render size, 1 for the pixels whose motion vectors may be
		 * wrong, 0 elsewhere; null for none, as the evaluation above.
		 */
		public void evaluate(View colour, View depth, View motion, View output, View exposure, View biasMask, float jitterX, float jitterY, float motionScaleX,
			float motionScaleY, boolean reset) {
			ensureOpen();
			if (!featureEntry.isOpen())
				throw new IllegalStateException(label() + " was closed");
			if (exposure == null && flags.contains(Flag.HDR) && !flags.contains(Flag.AUTO_EXPOSURE))
				throw new IllegalArgumentException(label() + ": high dynamic range colour needs an exposure image, or the feature made with automatic exposure");
			if (motionScaleX == 0 || motionScaleY == 0)
				throw new IllegalArgumentException(label() + ": a motion vector scale of 0 (DLSS takes 1 for unscaled)");
			requireSize(colour, renderWidth, renderHeight, "colour");
			requireSize(depth, renderWidth, renderHeight, "depth");
			requireSize(motion, renderWidth, renderHeight, "motion vectors");
			requireSize(output, outputWidth, outputHeight, "output");
			if (biasMask != null)
				requireSize(biasMask, renderWidth, renderHeight, "mask of pixels to lean on this frame");
			long[] handles = {colour.image().handle(), colour.view().handle(), depth.image().handle(), depth.view().handle(), motion.image().handle(), motion.view().handle(),
				output.image().handle(), output.view().handle(), exposure == null ? 0 : exposure.image().handle(), exposure == null ? 0 : exposure.view().handle(),
				biasMask == null ? 0 : biasMask.image().handle(), biasMask == null ? 0 : biasMask.view().handle()};
			int[] ints = {colour.image().format(), colour.image().width(), colour.image().height(), depth.image().format(), depth.image().width(), depth.image().height(),
				aspect(depth.image()), motion.image().format(), motion.image().width(), motion.image().height(), output.image().format(), output.image().width(),
				output.image().height(), exposure == null ? 0 : exposure.image().format(), renderWidth, renderHeight, reset ? 1 : 0,
				biasMask == null ? 0 : biasMask.image().format(), biasMask == null ? 0 : biasMask.image().width(), biasMask == null ? 0 : biasMask.image().height()};
			float[] floats = {jitterX, jitterY, motionScaleX, motionScaleY};
			List<Image> inputs = new ArrayList<>(List.of(colour.image(), depth.image(), motion.image()));
			if (exposure != null)
				inputs.add(exposure.image());
			if (biasMask != null)
				inputs.add(biasMask.image());
			int[] result = new int[1];
			int pair = evaluations % TIMED_EVALUATIONS;
			device.record(commands -> {
				try (MemoryStack stack = MemoryStack.stackPush()) {
					layouts(commands, inputs, output.image(), VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, stack);
					if (queries != 0) {
						vkCmdResetQueryPool(commands, queries, 2 * pair, 2);
						vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, queries, 2 * pair);
					}
					result[0] = NgxBridge.evaluate(context, handle, commands.address(), handles, ints, floats);
					if (queries != 0)
						vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, queries, 2 * pair + 1);
					layouts(commands, inputs, output.image(), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_GENERAL, stack);
				}
			});
			timed[pair] = queries != 0 && !NgxBridge.failed(result[0]);
			evaluations++;
			if (NgxBridge.failed(result[0]))
				throw new IllegalStateException(label() + ": DLSS refused the evaluation (" + describe(result[0]) + ")");
		}

		/** The number of the last evaluation recorded, counting from 0; -1 before the first. */
		public int lastEvaluation() {
			return evaluations - 1;
		}

		/**
		 * How long the GPU took over evaluation {@code evaluation} ({@link #lastEvaluation} as it was just after it), in
		 * milliseconds, once it has run; NaN before then, once {@link #TIMED_EVALUATIONS} later ones have taken its
		 * timestamps' places, or where the card cannot time it. Does not wait.
		 */
		public double gpuMillis(int evaluation) {
			if (evaluation < 0 || evaluation >= evaluations || evaluations - evaluation > TIMED_EVALUATIONS || !featureEntry.isOpen())
				return Double.NaN;
			int pair = evaluation % TIMED_EVALUATIONS;
			if (!timed[pair])
				return Double.NaN;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				LongBuffer stamps = stack.mallocLong(2);
				if (vkGetQueryPoolResults(device.device(), queries, 2 * pair, 2, stamps, Long.BYTES, VK_QUERY_RESULT_64_BIT) != VK_SUCCESS)
					return Double.NaN;
				return (stamps.get(1) - stamps.get(0)) * (double) timestampNanos / 1.0e6;
			}
		}

		/**
		 * How long the GPU took over the last evaluation, in milliseconds, once it has run; NaN before then, or where the
		 * card cannot time it. Does not wait.
		 */
		public double lastGpuMillis() {
			return gpuMillis(evaluations - 1);
		}

		/** Releases the feature, after waiting for the GPU to finish with it. */
		@Override
		public void close() {
			featureEntry.release();
		}

		private void requireSize(View view, int width, int height, String what) {
			if (view.image().width() < width || view.image().height() < height)
				throw new IllegalArgumentException(label() + ": the " + what + " image is " + view.image().width() + "x" + view.image().height() + ", smaller than " + width + "x"
					+ height);
		}
	}

	/**
	 * Moves the inputs from one layout to the other and makes every write before seen by everything after, the output
	 * staying in the general layout. Done on all stages: what NGX records inside is its own.
	 */
	private static void layouts(VkCommandBuffer commands, List<Image> inputs, Image output, int from, int to, MemoryStack stack) {
		layouts(commands, inputs, List.of(output), from, to, stack);
	}

	/** As above, for any number of outputs, all staying in the general layout (frame generation writes two). */
	static void layouts(VkCommandBuffer commands, List<Image> inputs, List<Image> outputs, int from, int to, MemoryStack stack) {
		VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(inputs.size() + outputs.size(), stack);
		for (int i = 0; i < inputs.size() + outputs.size(); i++) {
			boolean isOutput = i >= inputs.size();
			Image image = isOutput ? outputs.get(i - inputs.size()) : inputs.get(i);
			barriers.get(i)
				.sType$Default()
				.srcAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
				.dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
				.oldLayout(isOutput ? VK_IMAGE_LAYOUT_GENERAL : from)
				.newLayout(isOutput ? VK_IMAGE_LAYOUT_GENERAL : to)
				.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
				.image(image.handle());
			barriers.get(i).subresourceRange().aspectMask(aspect(image)).levelCount(1).layerCount(1);
		}
		vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barriers);
	}

	/**
	 * The aspect an image was made with, as its views and NGX's resource for it are to name it. The depth DLSS reads in
	 * game is a colour image (R32F), and only the start-up check's is a depth image (DEPTH32F).
	 */
	static int aspect(Image image) {
		return !image.depth() ? VK_IMAGE_ASPECT_COLOR_BIT
			: VulkanFormats.hasStencil(image.format()) ? VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT : VK_IMAGE_ASPECT_DEPTH_BIT;
	}

	/** NGX's words for a result, with its code. */
	static String describe(int result) {
		String text = null;
		try {
			text = NgxBridge.resultText(result);
		} catch (UnsatisfiedLinkError e) {
			// (only before the library is loaded, which nothing here does)
		}
		return (text == null ? "NGX result" : text) + String.format(Locale.ROOT, ", 0x%08X", result);
	}

	/**
	 * Why NGX would not start, for a player.
	 *
	 * @param dataPath the folder NGX was given to write in
	 */
	static String startProblem(int result, String dataPath) {
		String said = "(" + describe(result) + ")";
		if (result == NgxBridge.FAIL_OUT_OF_DATE)
			return "DLSS needs a newer NVIDIA graphics driver " + said;
		if (result == NgxBridge.FAIL_DENIED)
			return "NVIDIA's driver does not allow DLSS for Aetheris " + said;
		if (result == NgxBridge.FAIL_FEATURE_NOT_SUPPORTED)
			return "this graphics card does not support DLSS " + said;
		if (result == 0xBAD0000F)
			return "NVIDIA's driver could not write to " + dataPath + " " + said;
		return "NVIDIA's driver would not start DLSS " + said;
	}

	/**
	 * Why the system cannot run DLSS, from NGX's feature requirements (DLSS programming guide, section 2.3), for a
	 * player; null when nothing stands in the way.
	 *
	 * @param bits NVSDK_NGX_Feature_Support_Result's bits: 1 no check, 2 driver, 4 graphics card, 8 Windows, 16 not built
	 */
	static String requirementProblem(int bits) {
		return requirementProblem(bits, DlssFiles.Nvidia.SUPER_RESOLUTION);
	}

	/**
	 * As {@link #requirementProblem(int)}, for one feature of NGX's, by its name and the cards it needs: any RTX card for
	 * DLSS, an RTX 40-series card or newer for frame generation (frame generation guide, "System Requirements").
	 */
	static String requirementProblem(int bits, DlssFiles.Nvidia feature) {
		if (bits == 0)
			return null;
		String name = feature.feature();
		List<String> reasons = new ArrayList<>();
		if ((bits & 4) != 0)
			reasons.add("this graphics card does not support " + name + " (it needs an NVIDIA RTX "
				+ (feature == DlssFiles.Nvidia.FRAME_GENERATION ? "40-series card or newer" : "card") + ")");
		if ((bits & 2) != 0)
			reasons.add(name + " needs a newer NVIDIA graphics driver");
		if ((bits & 8) != 0)
			reasons.add(name + " needs a newer version of Windows");
		if ((bits & 16) != 0)
			reasons.add("NVIDIA's driver does not offer " + name + " for Vulkan here");
		if ((bits & 1) != 0 && reasons.isEmpty())
			reasons.add("NVIDIA's driver could not check whether this system can run " + name);
		if (reasons.isEmpty())
			reasons.add("NVIDIA's driver says this system cannot run " + name + " (reason " + bits + ")");
		return String.join("; ", reasons);
	}

	/**
	 * Why DLSS may not run once NGX has started, from what it reports (DLSS programming guide, section 5.2.6), for a
	 * player; null when it may.
	 *
	 * @param capabilities available, needs a newer driver, the oldest driver's major and minor version, and the feature's
	 *                     initialisation result, each -1 where NGX would not say
	 */
	static String capabilityProblem(int[] capabilities) {
		int available = capabilities[0], needsDriver = capabilities[1], major = capabilities[2], minor = capabilities[3], initResult = capabilities[4];
		if (needsDriver == 1)
			return "DLSS needs a newer NVIDIA graphics driver" + (major >= 0 && minor >= 0 ? " (version " + major + "." + minor + " or later)" : "");
		if (available != 1)
			return "this graphics card or its driver does not offer DLSS";
		// (the guide treats a result NGX will not give as a refusal too)
		if (initResult <= 0)
			return "NVIDIA's driver does not allow DLSS for Aetheris";
		return null;
	}
}
