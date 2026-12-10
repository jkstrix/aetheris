package com.comedymonkey.aetheris.present;

import static org.lwjgl.vulkan.VK10.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkSubmitInfo;

import com.comedymonkey.aetheris.dlss.Dlss;
import com.comedymonkey.aetheris.dlss.FrameGeneration;
import com.comedymonkey.aetheris.dlss.GenerationCamera;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.gl46.Gl46FrameCopy;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;
import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ExportedTexture;
import com.comedymonkey.aetheris.gfx.vk.Fence;
import com.comedymonkey.aetheris.gfx.vk.Image;
import com.comedymonkey.aetheris.gfx.vk.ImageView;
import com.comedymonkey.aetheris.gfx.vk.Texture;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Everything DLSS Frame Generation reads and writes on the presenter's device, and the work that runs it each frame
 * (docs/phases/12-frame-generation.md, steps 3 and 4). Owned by the {@link VulkanPresenter}, made and closed with it.
 * <p>
 * What it is given, each picture the right way up (its first row the top of the screen):
 * <ul>
 * <li>the finished frame as presented: the presenter's own shared image, which OpenGL's copy has already turned over;</li>
 * <li>the frame before the interface was drawn ("HUD-less"), at the window's size: copied by OpenGL, turned over the same
 * way, at the point the world has been brought up to the window's size and before the game draws the interface
 * ({@link #captureHudless});</li>
 * <li>depth and motion at the render size, on two images shared with OpenGL that the engine's pass writes
 * (upscale.Upscaler#frameGenerationPack);</li>
 * <li>the camera ({@link GenerationCamera}).</li>
 * </ul>
 * What it writes, for each of two sets that turn about so that the presenting thread can show one frame's while the next
 * is made: the generated frame and a copy of the real one ("OutputReal", which the guide recommends over keeping the
 * backbuffer: section 7, "Replacing the Present"), both private to Vulkan, and four bytes that say whether NGX left
 * interpolation out.
 * <p>
 * Each frame the render thread records and submits, on the device's one queue, either one evaluation (when this frame's
 * inputs are all there) or a plain copy of the frame into the set's real image (when they are not: no world drawn, a
 * screen open, the first frame), waiting on OpenGL's semaphore and signalling Vulkan's, so the hand-over between the two
 * APIs is the presenter's as before. The presenting thread reads only the set's images and its fence.
 * <p>
 * Render thread for everything but {@link #generated}, {@link #real}, {@link #evaluated} and {@link #leftOut}, which the
 * presenting thread reads for a set handed to it.
 */
public final class GeneratedFrames implements AutoCloseable {
	/** Sets of outputs that turn about: one being shown while the next is made. */
	static final int SETS = 2;
	private static final int FORMAT = VK_FORMAT_R8G8B8A8_UNORM;
	private static final long FENCE_TIMEOUT_NANOS = 2_000_000_000L;

	private final VulkanDevice device;
	private final FrameGeneration generation;
	private final Gl46FrameCopy copy;
	private final VkCommandBuffer[] commands;
	private final Fence[] evaluated = new Fence[SETS];
	private final Buffer[] leftOut = new Buffer[SETS];
	/** At the window's size: the presenter's frame (a view of it only), the frame before the interface, and each set's outputs. */
	private ImageView frameView;
	private VulkanDevice.SharedImage frame;
	private Shared hudless;
	private final Texture[] generated = new Texture[SETS], real = new Texture[SETS];
	/** At the render size: depth and motion, written by OpenGL. */
	private Shared depth, motion;
	/**
	 * Counts the makings of the shared pictures over the whole run, every presenter's together, for OpenGL's side to know a new
	 * picture under a name OpenGL gave out before: never the same number twice.
	 */
	private static final java.util.concurrent.atomic.AtomicLong MAKINGS = new java.util.concurrent.atomic.AtomicLong();
	/** The number of the latest making of this one's pictures. */
	private long makings;
	private FrameGeneration.Feature feature;
	/** This frame's camera and whether its inputs are all written; cleared at each frame's start. */
	private GenerationCamera camera;
	private boolean inputsReady, resetWanted = true;
	private int set = SETS - 1;
	private long evaluations, copies;
	private int lastEvaluatedSet = -1;
	/** The whole frame ledger's frame each set's evaluation was submitted in (diag.WholeFrame), 0 for none to read. */
	private final long[] evaluatedFrame = new long[SETS];

	/**
	 * Frame generation alone failed, before anything of the frame was submitted (NGX would not make the feature or refused
	 * the evaluation): the presenter lets it go and presents this frame and the rest as before.
	 */
	static final class Refused extends RuntimeException {
		private static final long serialVersionUID = 1L;

		Refused(String message, Throwable cause) {
			super(message, cause);
		}
	}

	/** A picture on memory both APIs use: Vulkan's texture (an image and a view of it, for NGX), and OpenGL's texture over it. */
	private record Shared(ExportedTexture vulkan, Gl46Sharing.Texture texture) implements AutoCloseable {
		Image image() {
			return vulkan.image;
		}

		Dlss.View view() {
			return new Dlss.View(vulkan.image, vulkan.view);
		}

		@Override
		public void close() {
			// (OpenGL lets go of its side before Vulkan frees the memory)
			Gl46Sharing.finish();
			texture.close();
			vulkan.close();
		}
	}

	GeneratedFrames(VulkanDevice device, FrameGeneration generation, Gl46FrameCopy copy) {
		this.device = device;
		this.generation = generation;
		this.copy = copy;
		List<AutoCloseable> made = new ArrayList<>();
		try {
			for (int i = 0; i < SETS; i++) {
				// (signalled to begin with: a set is waited on before it is used)
				evaluated[i] = device.createFence("frame generation: set " + i + " evaluated", true);
				made.add(evaluated[i]);
				leftOut[i] = device.createBuffer(new BufferDesc("frame generation: set " + i + " interpolation left out", 16, BufferUsage.CPU_READ_PERSISTENT,
					MemoryCategory.STAGING), leftOutUsage(device.addressesBuffers()));
				made.add(leftOut[i]);
			}
			this.commands = device.allocateCommandBuffers(SETS);
		} catch (RuntimeException | Error e) {
			for (int i = made.size() - 1; i >= 0; i--)
				closeQuietly(made.get(i));
			throw e;
		}
	}

	/**
	 * The uses of the buffer NGX writes "interpolation left out" into. NGX asks for its address on the GPU at every
	 * evaluation, which Vulkan allows only of a buffer made to be addressed: without it Khronos's validation layer
	 * reported each frame that the buffer lacked VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT (review INT-15). A device
	 * without the buffer device address feature cannot make such a buffer; NGX asks for the feature's extension, so the
	 * device frame generation runs on has it.
	 */
	public static int leftOutUsage(boolean deviceAddressesBuffers) {
		return VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT
			| (deviceAddressesBuffers ? org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT : 0);
	}

	/**
	 * The presenter's frame was made (again): the window-size pictures are made to match it, and the feature is made again
	 * at the next evaluation. The presenter has waited for both APIs to be idle.
	 */
	void frameMade(VulkanDevice.SharedImage made) {
		closeWindowSized();
		frame = made;
		List<AutoCloseable> making = new ArrayList<>();
		try {
			frameView = device.createImageView("frame generation: the presented frame", made);
			making.add(frameView);
			hudless = shared("frame generation: the frame before the interface", made.width(), made.height(), TextureFormat.RGBA8);
			making.add(hudless);
			// (each a texture of the device's: an image and a view, in the general layout from the first, written as storage)
			for (int i = 0; i < SETS; i++) {
				generated[i] = device.createTexture(TextureDesc.of("frame generation: set " + i + " generated", made.width(), made.height(), TextureFormat.RGBA8,
					MemoryCategory.FRAME));
				making.add(generated[i]);
				real[i] = device.createTexture(TextureDesc.of("frame generation: set " + i + " real", made.width(), made.height(), TextureFormat.RGBA8,
					MemoryCategory.FRAME));
				making.add(real[i]);
			}
		} catch (RuntimeException | Error e) {
			for (int i = making.size() - 1; i >= 0; i--)
				closeQuietly(making.get(i));
			clearWindowSized();
			throw e;
		}
		makings = MAKINGS.incrementAndGet();
		resetWanted = true;
		inputsReady = false;
	}

	/**
	 * Depth and motion at this render size, made (again) when it changes. The old pictures are let go of only once every
	 * set's last work has finished, since a queued evaluation still names their views.
	 */
	void renderSize(int renderWidth, int renderHeight) {
		if (depth != null && depth.image().width() == renderWidth && depth.image().height() == renderHeight)
			return;
		if (depth != null || motion != null)
			for (int i = 0; i < SETS; i++)
				waitFor(i);
		closeQuietly(depth);
		closeQuietly(motion);
		depth = motion = null;
		Shared madeDepth = shared("frame generation: depth", renderWidth, renderHeight, TextureFormat.R32F);
		try {
			motion = shared("frame generation: motion", renderWidth, renderHeight, TextureFormat.RG16F);
		} catch (RuntimeException | Error e) {
			madeDepth.close();
			throw e;
		}
		depth = madeDepth;
		makings = MAKINGS.incrementAndGet();
		resetWanted = true;
		inputsReady = false;
	}

	/** A texture of the device's on memory OpenGL imports (in the general layout from the first), with OpenGL's texture over it. */
	private Shared shared(String label, int width, int height, TextureFormat format) {
		ExportedTexture vulkan = device.createExportedTexture(TextureDesc.of(label, width, height, format, MemoryCategory.FRAME));
		try {
			Gl46Sharing.Texture texture = Gl46Sharing.importColourTexture(vulkan.memoryHandle(), vulkan.memoryBytes(), vulkan.dedicated(), width, height, format);
			return new Shared(vulkan, texture);
		} catch (RuntimeException | Error e) {
			vulkan.close();
			throw e;
		}
	}

	/** OpenGL's textures of the pictures frame generation is given, for the presenter's hand-over to wait on and signal with its frame. */
	List<Gl46Sharing.Texture> openGlTextures() {
		List<Gl46Sharing.Texture> textures = new ArrayList<>(3);
		for (Shared each : new Shared[] {hudless, depth, motion})
			if (each != null)
				textures.add(each.texture());
		return textures;
	}

	/** OpenGL's name for the depth picture, at the render size; 0 before {@link #renderSize}. */
	long depthTexture() {
		return depth == null ? 0 : depth.texture().id();
	}

	long motionTexture() {
		return motion == null ? 0 : motion.texture().id();
	}

	/** A number that changes whenever the shared pictures are made again. */
	long makings() {
		return makings;
	}

	/**
	 * Copies the frame before the interface into its picture, turned over as the presenter's frame is. OpenGL has already
	 * waited for Vulkan to finish with it (the presenter's hand-over).
	 *
	 * @param source the main target's colour, at the point the world has been brought up to the window's size
	 */
	void captureHudless(int source, int sourceWidth, int sourceHeight) {
		if (hudless != null)
			copy.copyFlipped(source, sourceWidth, sourceHeight, hudless.texture().id(), hudless.image().width(), hudless.image().height());
	}

	/** Everything frame generation is given this frame has been written; this is its camera. */
	void inputsReady(GenerationCamera frameCamera, boolean reset) {
		camera = frameCamera;
		inputsReady = hudless != null && depth != null;
		if (reset)
			resetWanted = true;
	}

	/** A frame of the game starts: what was written for the last is not this one's. */
	void frameStarted() {
		inputsReady = false;
		camera = null;
	}

	/** This frame's inputs are not to be used after all (the presenter made its frame again after they were written). */
	void inputsLost() {
		inputsReady = false;
		resetWanted = true;
	}

	/** Whether this frame's inputs are all there, so that {@link #submit} will evaluate. */
	boolean inputsReady() {
		return inputsReady;
	}

	/**
	 * The set the next frame is to use: the other one. The caller waits until the presenting thread has let go of it.
	 */
	int nextSet() {
		set = (set + 1) % SETS;
		return set;
	}

	/**
	 * Records and submits this frame's work on set {@code set}, after the GPU has finished the last work on it: one
	 * evaluation when the inputs are all there, otherwise a copy of the frame into the set's real image. Waits on
	 * {@code openGlDone} (OpenGL's copy of the frame) and signals {@code vulkanDone} (for OpenGL's next writes) and the
	 * set's fence.
	 *
	 * @return whether a frame was generated (and so is to be shown before the real one)
	 * @throws Refused               when NGX would not make the feature or refused the evaluation; nothing was submitted
	 * @throws IllegalStateException when Vulkan fails
	 */
	boolean submit(int set, VulkanDevice.SharedSemaphore openGlDone, VulkanDevice.SharedSemaphore vulkanDone) {
		com.comedymonkey.aetheris.diag.WholeFrame.enter(com.comedymonkey.aetheris.diag.WholeFrame.WAIT_GENERATION_FENCE);
		waitFor(set);
		com.comedymonkey.aetheris.diag.WholeFrame.leave(com.comedymonkey.aetheris.diag.WholeFrame.WAIT_GENERATION_FENCE);
		// (the set's last evaluation has finished: its GPU time goes to the frame it was submitted in, before this one's
		// recording sets its timestamps again)
		if (evaluatedFrame[set] > 0 && feature != null) {
			double millis = feature.gpuMillis(set);
			if (!Double.isNaN(millis))
				com.comedymonkey.aetheris.diag.WholeFrame.vulkan(evaluatedFrame[set], com.comedymonkey.aetheris.diag.WholeFrame.VK_GENERATION, (long) (millis * 1.0e6));
		}
		evaluatedFrame[set] = 0;
		VkCommandBuffer recording = commands[set];
		boolean generate = inputsReady && camera != null;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			check(vkBeginCommandBuffer(recording, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning frame generation's commands");
			if (generate) {
				FrameGeneration.Images images = new FrameGeneration.Images(new Dlss.View(frame, frameView), depth.view(), motion.view(), hudless.view(),
					Dlss.View.of(generated[set]), Dlss.View.of(real[set]));
				leftOut[set].mapped().putInt(0, 0);
				try {
					ensureFeature();
					feature.record(recording, set, images, camera, leftOut[set], resetWanted, false);
				} catch (RuntimeException e) {
					// (nothing is submitted: the command buffer is ended and left, the hand-over semaphore untouched)
					vkEndCommandBuffer(recording);
					throw new Refused(e.getMessage(), e);
				}
				// (the byte NGX wrote is read by the presenting thread once the fence is signalled: a fence makes only the
				// device's writes available to the device, so a barrier makes them visible to the host)
				vkCmdPipelineBarrier(recording, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
			} else {
				copyFrame(recording, real[set].image, stack);
			}
			check(vkEndCommandBuffer(recording), "ending frame generation's commands");
			long fence = evaluated[set].handle();
			check(vkResetFences(device.device(), stack.longs(fence)), "resetting frame generation's fence");
			VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default()
				.waitSemaphoreCount(1)
				.pWaitSemaphores(stack.longs(openGlDone.semaphore()))
				.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
				.pCommandBuffers(stack.pointers(recording))
				.pSignalSemaphores(stack.longs(vulkanDone.semaphore()));
			check(device.submit(info, fence), "submitting frame generation's work");
		}
		if (generate) {
			resetWanted = false;
			// (once for each frame given: a second hand-over in the same frame, as the game's switch to fullscreen makes, is
			// the real frame alone)
			inputsReady = false;
			evaluations++;
			lastEvaluatedSet = set;
			evaluatedFrame[set] = com.comedymonkey.aetheris.diag.WholeFrame.frame();
		} else {
			// (a gap in the frames handed to frame generation: the next evaluation starts its history afresh)
			resetWanted = true;
			copies++;
		}
		return generate;
	}

	/** The frame copied as it is into an image of the set: for a frame frame generation is not run on. */
	private void copyFrame(VkCommandBuffer recording, Image target, MemoryStack stack) {
		VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
		region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
		region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
		region.extent().set(frame.width(), frame.height(), 1);
		// (what came before on the queue, the presenting thread's reading of the set among it, is done before the copy)
		VkImageMemoryBarrier.Buffer before = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
			.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
			.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(target.handle());
		before.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
		vkCmdPipelineBarrier(recording, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, before);
		vkCmdCopyImage(recording, frame.handle(), VK_IMAGE_LAYOUT_GENERAL, target.handle(), VK_IMAGE_LAYOUT_GENERAL, region);
		VkImageMemoryBarrier.Buffer after = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_MEMORY_READ_BIT)
			.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
			.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(target.handle());
		after.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
		vkCmdPipelineBarrier(recording, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, after);
	}

	/** The feature, made (again) for the window's and the render size as they are now. */
	private void ensureFeature() {
		if (feature != null && feature.width() == frame.width() && feature.height() == frame.height() && feature.renderWidth() == depth.image().width()
			&& feature.renderHeight() == depth.image().height())
			return;
		if (feature != null) {
			feature.close();
			feature = null;
		}
		feature = generation.createFeature("frame generation", frame.width(), frame.height(), FORMAT, depth.image().width(), depth.image().height(), SETS);
		// (the guide: the reset flag "is assumed to be set on the first call to NVSDK_NGX_EvaluateFeature after the feature is created")
		resetWanted = true;
	}

	/** Waits until the GPU has finished the last work recorded on a set, so its command buffer and outputs are free. */
	void waitFor(int which) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int result = vkWaitForFences(device.device(), stack.longs(evaluated[which].handle()), true, FENCE_TIMEOUT_NANOS);
			if (result == VK_TIMEOUT)
				throw new IllegalStateException("the GPU did not finish frame generation's work within " + FENCE_TIMEOUT_NANOS / 1_000_000 + " ms");
			check(result, "waiting for frame generation's work");
		}
	}

	/** A set's generated frame, at the window's size, in the general layout. For the presenting thread. */
	Image generated(int which) {
		return generated[which].image;
	}

	/** A set's real frame. For the presenting thread. */
	Image real(int which) {
		return real[which].image;
	}

	/** The fence a set's work signals. For the presenting thread, which waits on it to show the generated frame as soon as it is made. */
	Fence evaluated(int which) {
		return evaluated[which];
	}

	/** Whether NGX said it left interpolation out of a set's last evaluation (its generated frame is the real one). Read once the set's fence is signalled. */
	boolean leftOut(int which) {
		return leftOut[which].mapped().get(0) != 0;
	}

	/** How long the GPU took over the last evaluation, in milliseconds; NaN before one has run. Does not wait. */
	double gpuMillis() {
		return feature == null || lastEvaluatedSet < 0 ? Double.NaN : feature.gpuMillis(lastEvaluatedSet);
	}

	/** What it has done, for the report. */
	String describe() {
		return String.format(Locale.ROOT, "%d frames generated from, %d only copied; generation %.3f ms GPU", evaluations, copies, gpuMillis());
	}

	private void closeWindowSized() {
		if (feature != null) {
			feature.close();
			feature = null;
		}
		for (int i = 0; i < SETS; i++) {
			closeQuietly(generated[i]);
			closeQuietly(real[i]);
		}
		closeQuietly(hudless);
		closeQuietly(frameView);
		clearWindowSized();
	}

	private void clearWindowSized() {
		for (int i = 0; i < SETS; i++)
			generated[i] = real[i] = null;
		hudless = null;
		frameView = null;
		frame = null;
	}

	/** Lets go of everything, after waiting for the GPU. The presenting thread has stopped. */
	@Override
	public void close() {
		device.waitIdle();
		closeWindowSized();
		closeQuietly(depth);
		closeQuietly(motion);
		depth = motion = null;
		device.freeCommandBuffers(commands);
		for (int i = 0; i < SETS; i++) {
			closeQuietly(leftOut[i]);
			closeQuietly(evaluated[i]);
		}
	}


	private static void closeQuietly(AutoCloseable closing) {
		if (closing == null)
			return;
		try {
			closing.close();
		} catch (Exception e) {
			// (closing goes on whatever one part says: the device names anything left in its report)
		}
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing + (result == VK_ERROR_DEVICE_LOST ? " (device lost)" : ""));
	}
}
