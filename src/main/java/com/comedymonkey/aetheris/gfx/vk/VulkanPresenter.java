package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.vkAcquireNextImageKHR;

import static org.lwjgl.vulkan.VK10.*;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTFullScreenExclusive;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.gl46.Gl46FrameCopy;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;

/**
 * Presents the game's finished picture through a Vulkan swapchain of the mod's own, in place of OpenGL's buffer swap
 * (docs/architecture/13-upscaling-and-frame-generation.md, stage F0; docs/phases/11-presenting-through-vulkan.md).
 * It is what any frame generation needs: NVIDIA's DLSS Frame Generation and the driver's Smooth Motion work only on
 * Direct3D or Vulkan presentation.
 * <p>
 * It is given a Vulkan device made for presenting, which it shares with whatever else uses it (DLSS) and never closes,
 * and owns a child window laid over the game's ({@link PresentWindow}), a surface on that window and a swapchain on the
 * surface. Each frame, at the point the game would swap its buffers:
 * <ol>
 * <li>OpenGL copies the game's finished picture (its main target, GUI and all, as the game's own blit to the window
 * reads it) into an image both APIs share, upside down ({@link Gl46FrameCopy}), and signals a shared semaphore;</li>
 * <li>Vulkan acquires a swapchain image, waits on that semaphore, blits the shared image into the swapchain image,
 * signals a second shared semaphore that OpenGL waits on before it next writes the shared image, and presents.</li>
 * </ol>
 * Neither API waits for the GPU. Two frames may be in flight on the Vulkan side, each with its own command buffer,
 * fence and semaphore for acquiring; the semaphore each swapchain image is presented after is that image's own. The
 * swapchain is made again when the window changes size, when vertical sync is switched, and when Vulkan says it no
 * longer fits ({@link SwapchainState}); the shared image is made again when the window's size changes.
 * <p>
 * With frame generation started ({@link #startGeneration}; docs/phases/12-frame-generation.md), the second step is
 * different: the render thread submits one evaluation of NVIDIA's frame generation (or, in a frame it is not run on, a
 * copy of the frame) into one of two sets of outputs ({@link GeneratedFrames}), and hands the set to a thread of its own
 * ({@link FramePacer}), which shows the generated frame as soon as it is made and the real one half a frame's time after.
 * That thread alone acquires and presents while it runs; the render thread makes the swapchain again only once it is
 * idle. Frame generation failing by itself is let go of at once, with one line said ({@link #onGenerationFailed}), and
 * the real frames are presented as before.
 * <p>
 * While the game is full screen, the swapchain is made to hold exclusive full screen on the game's monitor when asked
 * (application-controlled, where the surface offers it), and asks for it as soon as it is made: the game's full screen
 * is OpenGL's exclusive full screen, which a Vulkan window over it never took over by itself on NVIDIA's Auto present
 * method, so the monitor kept OpenGL's last picture. Whenever it is not held (refused, lost to another window, let go of
 * as the window lost the focus), nothing is presented through Vulkan and OpenGL swaps instead ({@link Outcome#OPENGL}),
 * so the picture is never left frozen; it is asked for again when the window has the focus back, and now and then
 * ({@link ExclusiveMode}). It is let go of the moment the game leaves full screen, before the swapchain is made again to
 * refuse it, and before the swapchain is closed. -Daetheris.presentExclusive=false leaves it to the driver while full
 * screen, as before. One line in the log says each time it is acquired, lost, let go of or refused.
 * <p>
 * Any other failure is thrown, with the reason, for the caller to close this and let OpenGL present again. Windows only.
 * Call everything on the render thread, which is the thread that made the game's window.
 */
public final class VulkanPresenter implements AutoCloseable {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/**
	 * Whether exclusive full screen is held by the swapchain while the game is full screen, acquired and let go of by the
	 * presenter (see the class's description). -Daetheris.presentExclusive=false leaves it to the driver while full
	 * screen, as before. Read once.
	 */
	static final boolean EXCLUSIVE_CONTROLLED = Boolean.parseBoolean(System.getProperty("aetheris.presentExclusive", "true"));
	/** How long to wait for a swapchain image before letting the frame go by unpresented. */
	private static final long ACQUIRE_TIMEOUT_NANOS = 250_000_000L;
	/** How long to wait for the GPU to finish a frame of two frames before: far longer than any frame takes. */
	private static final long FENCE_TIMEOUT_NANOS = 2_000_000_000L;
	/** Frames that may be on their way on the Vulkan side at once. */
	private static final int SLOTS = 2;
	/** How quickly the averaged timings follow a change: about the last hundred frames. */
	private static final double SMOOTHING = 0.02;

	/** What became of a frame. */
	public enum Outcome {
		/** It was handed to the presentation engine. */
		PRESENTED,
		/** Nothing was presented this frame; what is on the screen stays. */
		SKIPPED,
		/**
		 * Nothing was presented through Vulkan, and OpenGL is to swap this frame as the game always does: the game is full
		 * screen and the swapchain does not hold exclusive full screen, without which what it presents is not seen.
		 */
		OPENGL
	}

	private final VulkanDevice device;
	/** The device's surfaces and swapchains (VulkanPresentation). */
	private final VulkanPresentation presentation;
	private final PresentWindow window;
	private final Surface surface;
	private final Gl46FrameCopy copy;
	private final Fence[] fences = new Fence[SLOTS];
	private final Semaphore[] acquired = new Semaphore[SLOTS];
	private final VkCommandBuffer[] commands;
	private final SwapchainState state = new SwapchainState();
	private final String offered;
	private int[] presentModes;
	private Swapchain swapchain;
	/** Whether the game is full screen ({@link #screen}), and whether it was when the swapchain was made. */
	private boolean fullScreen, madeFullScreen;
	/** Exclusive full screen held by the swapchain while the game is full screen; the render thread's alone. */
	private final ExclusiveMode exclusive = new ExclusiveMode();
	/** Set once the log has said the surface does not offer exclusive full screen held when asked. */
	private boolean exclusiveNotOfferedSaid;
	/** One for each swapchain image: signalled when the image's blit is done, waited on by its presenting. */
	private Semaphore[] presentable = new Semaphore[0];
	private SharedFrame frame;
	/** What the frame is written into; kept from window size to window size while it holds the frame (SharedPicture). */
	private SharedPicture picture;
	private int slot;
	/** Around {@link #state}, which the presenting thread of frame generation also uses. */
	private final Object stateLock = new Object();
	/** Frame generation while it runs: what it reads and writes, what the presenting thread uses, and the thread; null while off. */
	private GeneratedFrames generation;
	private Paced paced;
	private FramePacer pacer;
	private final FramePacing pacing = new FramePacing();
	private String generationFailure;
	private java.util.function.Consumer<String> generationFailed;
	/** Whether Vulkan has signalled the semaphore OpenGL must wait on before it next writes the shared image. */
	private boolean vulkanOwes;
	private long presented, skipped, remade, openGlPresented;
	private double handOverMillis, waitMillis, presentMillis;
	private boolean closed;
	/**
	 * Two readings of the GPU's clock round each slot's blit, for the whole frame's ledger (diag.WholeFrame), taken only
	 * while it runs and read once the slot's fence has been waited for; null where the card cannot time its work.
	 */
	private final QueryPool blitStamps;
	private final float stampNanos;
	/** The ledger's frame each slot's blit was submitted in; 0 for not timed. */
	private final long[] blitFrame = new long[SLOTS];

	/**
	 * The image both APIs share, the same in OpenGL. Kept at the largest window size since it was made, the frame written
	 * into its corner, while frame generation is off (which sizes its own pictures by it): NVIDIA's OpenGL keeps about the
	 * whole of each texture made on shared memory after it is deleted, so one made again at every change of window size
	 * was memory lost for the session (review VK8).
	 */
	private final class SharedPicture implements AutoCloseable {
		final int width, height;
		final VulkanDevice.SharedImage image;
		final Gl46Sharing.Texture texture;

		SharedPicture(int width, int height) {
			this.width = width;
			this.height = height;
			image = device.createSharedImage("presenting: the finished frame", width, height, false);
			try {
				// (Vulkan puts it in the layout both use before OpenGL ever writes it)
				device.runAndWait(commands -> {
					try (MemoryStack stack = MemoryStack.stackPush()) {
						barrier(commands, image.handle(), VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, 0,
							VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_READ_BIT, stack);
					}
				});
				texture = Gl46Sharing.importTexture(image.memoryHandle(), image.memoryBytes(), image.dedicated(), width, height, false);
			} catch (RuntimeException | Error e) {
				image.close();
				throw e;
			}
		}

		boolean holds(int frameWidth, int frameHeight) {
			return frameWidth <= width && frameHeight <= height;
		}

		@Override
		public void close() {
			// OpenGL finishes with the image and lets go of its side before Vulkan frees the memory
			Gl46Sharing.finish();
			texture.close();
			image.close();
		}
	}

	/**
	 * The frame's place in the shared picture and the two semaphores that hand it from one API to the other. Made again
	 * whenever the window changes size, so the semaphores always start unsignalled; the picture is kept if it holds it.
	 */
	private final class SharedFrame implements AutoCloseable {
		final int width, height;
		final VulkanDevice.SharedImage image;
		final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
		final Gl46Sharing.Texture texture;
		final Gl46Sharing.Semaphore openGlDone, vulkanDone;

		SharedFrame(int width, int height, SharedPicture picture) {
			this.width = width;
			this.height = height;
			image = picture.image;
			texture = picture.texture;
			List<AutoCloseable> made = new ArrayList<>();
			try {
				toVulkan = device.createSharedSemaphore("presenting: to Vulkan");
				made.add(toVulkan);
				toOpenGl = device.createSharedSemaphore("presenting: to OpenGL");
				made.add(toOpenGl);
				openGlDone = Gl46Sharing.importSemaphore(toVulkan.windowsHandle());
				made.add(openGlDone);
				vulkanDone = Gl46Sharing.importSemaphore(toOpenGl.windowsHandle());
			} catch (RuntimeException | Error e) {
				// (OpenGL's side first, then Vulkan's, newest first)
				Gl46Sharing.finish();
				for (int i = made.size() - 1; i >= 0; i--)
					closeQuietly(made.get(i));
				throw e;
			}
		}

		@Override
		public void close() {
			// (OpenGL finishes with the semaphores before Vulkan lets go of them; the picture is not this frame's to close)
			Gl46Sharing.finish();
			openGlDone.close();
			vulkanDone.close();
			toVulkan.close();
			toOpenGl.close();
		}
	}

	private VulkanPresenter(VulkanDevice device, PresentWindow window, Surface surface, Gl46FrameCopy copy, SwapchainChoice.Offer offer) {
		this.device = device;
		this.presentation = new VulkanPresentation(device);
		this.window = window;
		this.surface = surface;
		this.copy = copy;
		this.offered = SwapchainChoice.describe(offer);
		this.presentModes = offer.presentModes();
		for (int i = 0; i < SLOTS; i++) {
			// (signalled to begin with: each frame waits on its slot's fence before using the slot)
			fences[i] = device.createFence("presenting: frame " + i + " done", true);
			acquired[i] = device.createSemaphore("presenting: image " + i + " acquired");
		}
		this.commands = device.allocateCommandBuffers(SLOTS);
		QueryPool stamps = null;
		float period = 0;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			org.lwjgl.vulkan.VkPhysicalDeviceProperties properties = org.lwjgl.vulkan.VkPhysicalDeviceProperties.malloc(stack);
			vkGetPhysicalDeviceProperties(device.physical(), properties);
			if (properties.limits().timestampComputeAndGraphics()) {
				period = properties.limits().timestampPeriod();
				stamps = device.createQueryPool("presenting: timestamps", VK_QUERY_TYPE_TIMESTAMP, 2 * SLOTS);
			}
		} catch (RuntimeException e) {
			// (only the ledger's figure for the blit is lost)
			stamps = null;
		}
		this.blitStamps = stamps;
		this.stampNanos = period;
	}

	/**
	 * Makes a presenter over the game's window, on a device made for presenting ({@link VulkanDevice.Extensions#PRESENTATION}
	 * among its extensions), which stays its caller's: the presenter closes what it makes on it and never the device.
	 * Nothing is presented until the first {@link #present}.
	 *
	 * @param parent the game window's Windows handle
	 * @param width  the game window's client width in pixels
	 * @throws IllegalStateException saying what failed; nothing is left made
	 * @throws LinkageError          when the Vulkan binding or the system's Vulkan is missing
	 */
	public static VulkanPresenter create(VulkanDevice device, long parent, int width, int height) {
		VulkanPresentation presentation = new VulkanPresentation(device);
		PresentWindow window = null;
		Surface surface = null;
		Gl46FrameCopy copy = null;
		try {
			window = PresentWindow.create(parent, width, height);
			surface = presentation.createWin32Surface("presenting: the game's window", window.hwnd());
			if (!presentation.canPresentTo(surface))
				throw new IllegalStateException("the Vulkan device's queue cannot present to a window over the game's");
			SwapchainChoice.Offer offer = presentation.surfaceOffer(surface);
			copy = new Gl46FrameCopy();
			return new VulkanPresenter(device, window, surface, copy, offer);
		} catch (RuntimeException | Error e) {
			if (copy != null)
				copy.close();
			if (surface != null)
				closeQuietly(surface);
			if (window != null)
				window.close();
			throw e;
		}
	}

	/**
	 * Tells it how the game's window stands, every frame, minimised or not, before {@link #present}. The swapchain holds
	 * exclusive full screen when asked while the game is full screen, and refuses it otherwise
	 * (VulkanPresentation.createSwapchain); it is made again when that changes. Exclusive full screen held is let go of
	 * here at once, before anything else, when the game is no longer full screen or the window has lost the focus.
	 *
	 * @param fullScreen whether the game is full screen, as its own setting says: that turns false in the frame the game
	 *                   leaves full screen, before GLFW takes the window off the monitor (just after this frame's swap)
	 * @param onMonitor  whether GLFW has the window on the monitor: that turns true only in the frame after the game goes
	 *                   full screen, once the window covers the monitor, which is when exclusive full screen is asked for
	 * @param focused    whether the window has the focus and is not minimised
	 */
	public void screen(boolean fullScreen, boolean onMonitor, boolean focused) {
		// (with the presenter not to control it, as before: the game's own setting alone)
		boolean full = fullScreen && (onMonitor || !EXCLUSIVE_CONTROLLED);
		this.fullScreen = full;
		if (exclusive.screen(full, focused) == ExclusiveMode.Step.RELEASE && !closed && swapchain != null)
			releaseExclusive(full ? "the game's window lost the focus" : "the game is leaving full screen");
	}

	/** What the surface offered when it was made, as a line for the log. */
	public String offered() {
		return offered;
	}

	/**
	 * Hands the finished picture over and presents it. The caller leaves OpenGL's buffer swap out for this frame,
	 * whatever the outcome; on a throw it closes this and lets OpenGL swap.
	 *
	 * @param source       the OpenGL texture the game shows
	 * @param windowWidth  the game window's client width in pixels, which the swapchain is made to; 0 for none
	 * @param vsync        the game's vertical sync setting
	 * @throws IllegalStateException saying why presenting cannot go on
	 */
	public Outcome present(int source, int sourceWidth, int sourceHeight, int windowWidth, int windowHeight, boolean vsync) {
		if (closed)
			throw new IllegalStateException("the presenter is closed");
		if (pacer != null && pacer.failure() != null)
			throw new IllegalStateException("presenting frame generation's frames failed: " + reason(pacer.failure()), pacer.failure());
		long start = System.nanoTime();
		window.fit(windowWidth, windowHeight);
		SwapchainState.Before before;
		boolean lostThere;
		synchronized (stateLock) {
			before = state.before(windowWidth, windowHeight, SwapchainChoice.presentMode(presentModes, vsync));
			lostThere = state.takeExclusiveLost();
		}
		// (exclusive full screen lost on the presenting thread of frame generation since the last frame)
		if (lostThere)
			exclusiveLost(start);
		// (the game went into or out of full screen since the swapchain was made: made again, with exclusive full screen
		// allowed or refused to match: VulkanPresentation.createSwapchain)
		if (before == SwapchainState.Before.PRESENT && swapchain != null && madeFullScreen != fullScreen)
			before = SwapchainState.Before.REMAKE;
		if (before == SwapchainState.Before.REMAKE && pacer != null)
			// (the presenting thread must be idle before the swapchain is touched: it alone uses it while it runs)
			pacer.drain();
		if (before == SwapchainState.Before.SKIP || before == SwapchainState.Before.REMAKE && !remake(windowWidth, windowHeight, vsync, true)) {
			skipped++;
			return Outcome.SKIPPED;
		}

		// Full screen without exclusive full screen held: asked for now and then, and until it is held OpenGL presents, as
		// what Vulkan presents would not be seen. Nothing is handed over.
		if (!exclusive.vulkanPresents()) {
			if (exclusive.beforeFrame(start) == ExclusiveMode.Step.ACQUIRE)
				acquireExclusive(start);
			if (!exclusive.vulkanPresents()) {
				openGlPresented++;
				return Outcome.OPENGL;
			}
		}

		// OpenGL: the picture into the shared image, once Vulkan has finished reading the last one out of it (with frame
		// generation on, OpenGL may have waited already this frame, before writing what frame generation is given)
		Gl46Sharing.Texture[] handed = openGlTextures();
		if (vulkanOwes) {
			WholeFrame.enter(WholeFrame.HAND_PRESENT_BACK);
			frame.vulkanDone.waitFor(handed);
			WholeFrame.leave(WholeFrame.HAND_PRESENT_BACK);
		}
		vulkanOwes = false;
		WholeFrame.enter(WholeFrame.HAND_PRESENT_COPY);
		copy.copyFlipped(source, sourceWidth, sourceHeight, frame.texture.id(), frame.width, frame.height);
		WholeFrame.leave(WholeFrame.HAND_PRESENT_COPY);
		WholeFrame.enter(WholeFrame.HAND_PRESENT_OUT);
		frame.openGlDone.signal(handed);
		WholeFrame.leave(WholeFrame.HAND_PRESENT_OUT);
		long handedOver = System.nanoTime();

		if (generation != null) {
			try {
				int set = generation.nextSet();
				WholeFrame.enter(WholeFrame.WAIT_GENERATION_SET);
				pacer.awaitSet(set);
				WholeFrame.leave(WholeFrame.WAIT_GENERATION_SET);
				if (pacer.failure() != null)
					throw new IllegalStateException("presenting frame generation's frames failed: " + reason(pacer.failure()), pacer.failure());
				WholeFrame.enter(WholeFrame.GENERATION_SUBMIT);
				boolean made = generation.submit(set, frame.toVulkan, frame.toOpenGl);
				vulkanOwes = true;
				pacer.hand(new FramePacer.Job(set, made, System.nanoTime()));
				WholeFrame.leave(WholeFrame.GENERATION_SUBMIT);
				handOverMillis = average(handOverMillis, handedOver - start);
				presentMillis = average(presentMillis, System.nanoTime() - handedOver);
				return Outcome.PRESENTED;
			} catch (GeneratedFrames.Refused e) {
				// Frame generation alone failed, before anything was submitted: it is let go of at once and this frame is
				// presented as every frame was before it, real frames only from now on.
				dropGeneration(e.getMessage());
			}
		}

		// Vulkan: an image to present it in
		slot = (slot + 1) % SLOTS;
		WholeFrame.enter(WholeFrame.WAIT_PRESENT_SLOT);
		waitForSlot();
		WholeFrame.leave(WholeFrame.WAIT_PRESENT_SLOT);
		readBlitStamps();
		int image;
		SwapchainState.AfterAcquire step;
		WholeFrame.enter(WholeFrame.WAIT_ACQUIRE);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer index = stack.mallocInt(1);
			int result = vkAcquireNextImageKHR(device.device(), swapchain.handle(), ACQUIRE_TIMEOUT_NANOS, acquired[slot].handle(), VK_NULL_HANDLE, index);
			step = acquired(result, false);
			if (step == SwapchainState.AfterAcquire.REMAKE_AND_RETRY) {
				if (remake(windowWidth, windowHeight, vsync, false)) {
					result = vkAcquireNextImageKHR(device.device(), swapchain.handle(), ACQUIRE_TIMEOUT_NANOS, acquired[slot].handle(), VK_NULL_HANDLE, index);
					step = acquired(result, true);
				} else {
					step = SwapchainState.AfterAcquire.SKIP;
				}
			}
			image = index.get(0);
		}
		WholeFrame.leave(WholeFrame.WAIT_ACQUIRE);
		long waited = System.nanoTime();

		Outcome outcome;
		if (step == SwapchainState.AfterAcquire.DRAW) {
			blitAndPresent(image);
			presented++;
			outcome = Outcome.PRESENTED;
		} else {
			// the frame handed over is let go of, so that the hand-over between the two APIs stays in step
			release();
			skipped++;
			outcome = Outcome.SKIPPED;
		}
		vulkanOwes = true;
		boolean lost;
		synchronized (stateLock) {
			lost = state.takeExclusiveLost();
		}
		if (lost) {
			// (acquiring or presenting said exclusive full screen was lost: this frame's picture is not seen, so OpenGL
			// swaps it, and goes on swapping until it is held again)
			exclusiveLost(System.nanoTime());
			openGlPresented++;
			outcome = Outcome.OPENGL;
		}
		long end = System.nanoTime();
		handOverMillis = average(handOverMillis, handedOver - start);
		waitMillis = average(waitMillis, waited - handedOver);
		presentMillis = average(presentMillis, end - waited);
		return outcome;
	}

	/** {@link SwapchainState#acquired}, with Vulkan's own number added to a failure's reason. */
	private SwapchainState.AfterAcquire acquired(int result, boolean retried) {
		try {
			synchronized (stateLock) {
				return state.acquired(SwapchainState.classify(result), retried);
			}
		} catch (IllegalStateException e) {
			throw new IllegalStateException(e.getMessage() + " (Vulkan result " + result + ")", e);
		}
	}

	/** Waits until the GPU has finished the frame that last used this slot, so its fence, semaphore and commands are free. */
	private void waitForSlot() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			int result = vkWaitForFences(device.device(), stack.longs(fences[slot].handle()), true, FENCE_TIMEOUT_NANOS);
			if (result == VK_TIMEOUT)
				throw new IllegalStateException("the GPU did not finish presenting a frame within " + FENCE_TIMEOUT_NANOS / 1_000_000 + " ms");
			if (result != VK_SUCCESS)
				throw new IllegalStateException("Vulkan error " + result + " while waiting for a frame to be presented" + (result == VK_ERROR_DEVICE_LOST ? " (device lost)" : ""));
		}
	}

	/**
	 * Gives the ledger the GPU's time for the blit last submitted in this slot, whose fence has just been waited for; a
	 * reading not there (Vulkan says so, never waiting) gives nothing.
	 */
	private void readBlitStamps() {
		long frameNumber = blitFrame[slot];
		blitFrame[slot] = 0;
		if (blitStamps == null || frameNumber <= 0)
			return;
		try (MemoryStack stack = MemoryStack.stackPush()) {
			java.nio.LongBuffer stamps = stack.mallocLong(2);
			if (vkGetQueryPoolResults(device.device(), blitStamps.handle(), 2 * slot, 2, stamps, Long.BYTES, VK_QUERY_RESULT_64_BIT) == VK_SUCCESS
				&& stamps.get(1) >= stamps.get(0))
				WholeFrame.vulkan(frameNumber, WholeFrame.VK_PRESENT_BLIT, (long) ((stamps.get(1) - stamps.get(0)) * (double) stampNanos));
		}
	}

	/** Records and submits the blit of the shared image into swapchain image {@code image}, then presents that image. */
	private void blitAndPresent(int image) {
		long target = swapchain.image(image);
		VkCommandBuffer recording = commands[slot];
		WholeFrame.enter(WholeFrame.PRESENT_SUBMIT);
		try (MemoryStack stack = MemoryStack.stackPush()) {
			check(vkBeginCommandBuffer(recording, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
				"beginning the present's commands");
			// (the GPU's clock round the blit, while the whole frame is being told)
			boolean stamping = blitStamps != null && WholeFrame.on();
			blitFrame[slot] = stamping ? WholeFrame.frame() : 0;
			if (stamping) {
				vkCmdResetQueryPool(recording, blitStamps.handle(), 2 * slot, 2);
				vkCmdWriteTimestamp(recording, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, blitStamps.handle(), 2 * slot);
			}
			// (what the image held before does not matter: all of it is written)
			barrier(recording, target, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, VK_PIPELINE_STAGE_TRANSFER_BIT,
				VK_ACCESS_TRANSFER_WRITE_BIT, stack);
			VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
			region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
			region.srcOffsets(1).set(frame.width, frame.height, 1);
			region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
			region.dstOffsets(1).set(swapchain.width(), swapchain.height(), 1);
			boolean same = frame.width == swapchain.width() && frame.height == swapchain.height();
			// The shared image is read in the general layout, the one both APIs hand it over in. The semaphore waited on
			// below makes OpenGL's writes to it visible to the blit.
			vkCmdBlitImage(recording, frame.image.handle(), VK_IMAGE_LAYOUT_GENERAL, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region,
				same ? VK_FILTER_NEAREST : VK_FILTER_LINEAR);
			barrier(recording, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
				VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, stack);
			if (stamping)
				vkCmdWriteTimestamp(recording, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, blitStamps.handle(), 2 * slot + 1);
			check(vkEndCommandBuffer(recording), "ending the present's commands");

			long fence = fences[slot].handle();
			check(vkResetFences(device.device(), stack.longs(fence)), "resetting a frame's fence");
			VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default()
				.waitSemaphoreCount(2)
				.pWaitSemaphores(stack.longs(acquired[slot].handle(), frame.toVulkan.semaphore()))
				.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT))
				.pCommandBuffers(stack.pointers(recording))
				.pSignalSemaphores(stack.longs(presentable[image].handle(), frame.toOpenGl.semaphore()));
			check(device.submit(info, fence), "submitting the present's commands");
			WholeFrame.leave(WholeFrame.PRESENT_SUBMIT);

			WholeFrame.enter(WholeFrame.WAIT_QUEUE_PRESENT);
			int result = device.present(VkPresentInfoKHR.calloc(stack).sType$Default()
				.pWaitSemaphores(stack.longs(presentable[image].handle()))
				.swapchainCount(1)
				.pSwapchains(stack.longs(swapchain.handle()))
				.pImageIndices(stack.ints(image)));
			WholeFrame.leave(WholeFrame.WAIT_QUEUE_PRESENT);
			try {
				synchronized (stateLock) {
					state.presented(SwapchainState.classify(result));
				}
			} catch (IllegalStateException e) {
				throw new IllegalStateException(e.getMessage() + " (Vulkan result " + result + ")", e);
			}
		}
	}

	/**
	 * Lets go of a frame OpenGL handed over without presenting it: a submission with no commands that waits on OpenGL's
	 * semaphore and signals Vulkan's, as a present would have.
	 */
	private void release() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			long fence = fences[slot].handle();
			check(vkResetFences(device.device(), stack.longs(fence)), "resetting a frame's fence");
			VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default()
				.waitSemaphoreCount(1)
				.pWaitSemaphores(stack.longs(frame.toVulkan.semaphore()))
				.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT))
				.pSignalSemaphores(stack.longs(frame.toOpenGl.semaphore()));
			check(device.submit(info, fence), "letting a frame go by");
		}
	}

	/**
	 * Makes the swapchain again, after waiting for everything Vulkan was doing; and, before a frame is handed over, the
	 * shared image too if the window's size has changed.
	 *
	 * @param withFrame whether the shared image may be made again (not once this frame has been handed over in it)
	 * @return false when no swapchain can be made now (the surface has no size), and nothing is to be presented
	 * @throws IllegalStateException when the surface offers nothing the picture can be presented in, or Vulkan refuses
	 */
	/**
	 * A picture that holds a frame of this size: the one there is if it does and frame generation is off; else one made
	 * again, as large as any window size since while frame generation is off and the window's size exactly while on.
	 */
	private void ensurePicture(int windowWidth, int windowHeight) {
		boolean exact = generation != null;
		if (picture != null && (exact ? picture.width == windowWidth && picture.height == windowHeight : picture.holds(windowWidth, windowHeight)))
			return;
		int width = windowWidth, height = windowHeight;
		if (!exact && picture != null) {
			width = Math.max(width, picture.width);
			height = Math.max(height, picture.height);
		}
		closePicture();
		picture = new SharedPicture(width, height);
	}

	private void closePicture() {
		if (picture != null) {
			SharedPicture old = picture;
			picture = null;
			old.close();
		}
	}

	private boolean remake(int windowWidth, int windowHeight, boolean vsync, boolean withFrame) {
		device.waitIdle();
		if (withFrame && (frame == null || frame.width != windowWidth || frame.height != windowHeight)) {
			if (frame != null) {
				// (the semaphores go with it: the new ones start unsignalled, owed by nobody)
				SharedFrame old = frame;
				frame = null;
				old.close();
			}
			ensurePicture(windowWidth, windowHeight);
			frame = new SharedFrame(windowWidth, windowHeight, picture);
			vulkanOwes = false;
			if (generation != null) {
				try {
					generation.frameMade(frame.image);
				} catch (RuntimeException e) {
					dropGeneration("its pictures could not be made for the window's new size: " + reason(e));
				}
			}
		}
		SwapchainChoice.Offer offer = presentation.surfaceOffer(surface);
		presentModes = offer.presentModes();
		int[] extent = SwapchainChoice.extent(offer, windowWidth, windowHeight);
		if (extent[0] <= 0 || extent[1] <= 0) {
			synchronized (stateLock) {
				state.none();
			}
			return false;
		}
		SwapchainChoice.SurfaceFormat format = SwapchainChoice.surfaceFormat(offer.formats(), presentation::canBlitTo);
		if (format == null)
			throw new IllegalStateException("the window's surface offers no format the picture can be copied into as it is (" + offered + ")");
		if ((offer.supportedUsage() & VK_IMAGE_USAGE_TRANSFER_DST_BIT) == 0)
			throw new IllegalStateException("the window's surface does not let its images be copied into");
		int alpha = SwapchainChoice.compositeAlpha(offer.supportedCompositeAlpha());
		if (alpha == 0)
			throw new IllegalStateException("the window's surface offers no way of treating alpha");
		int mode = SwapchainChoice.presentMode(offer.presentModes(), vsync);
		long monitor = fullScreen && EXCLUSIVE_CONTROLLED ? window.monitor() : 0;
		VulkanPresentation.Exclusive how = exclusiveFor(monitor);
		// (a hold passes to the new swapchain by itself: let go of first when the new one is not to hold it)
		if (exclusive.held() && how != VulkanPresentation.Exclusive.APPLICATION && swapchain != null)
			releaseExclusive("the swapchain is made again without it");
		Swapchain old = swapchain;
		swapchain = null;
		try {
			try {
				swapchain = presentation.createSwapchain("presenting: swapchain", surface, format, extent[0], extent[1],
					SwapchainChoice.imageCount(offer.minImages(), offer.maxImages()), mode, alpha, offer.currentTransform(), old, how, monitor);
			} catch (IllegalStateException e) {
				if (how != VulkanPresentation.Exclusive.APPLICATION)
					throw e;
				// The driver would not make it application-controlled (on the owner's NVIDIA card, Vulkan error -3: the presenting
				// window is a child of the game's, and Windows lets only a top-level window hold exclusive full screen). Not a
				// failure of presenting: made without it, never asked for again, and OpenGL presents while the game is full
				// screen; in a window Vulkan presents as before. (The old swapchain was retired by the refused making: none is
				// passed this time.)
				LOGGER.info("Exclusive full screen refused as the swapchain was made ({}): OpenGL presents while the game is full screen, Vulkan in a window",
					e.getMessage());
				exclusive.unmakeable();
				how = VulkanPresentation.Exclusive.REFUSED;
				swapchain = presentation.createSwapchain("presenting: swapchain", surface, format, extent[0], extent[1],
					SwapchainChoice.imageCount(offer.minImages(), offer.maxImages()), mode, alpha, offer.currentTransform(), null, how, 0);
			}
			madeFullScreen = fullScreen;
			if (fullScreen && exclusive.isUnmakeable())
				exclusive.madeFullScreenWithout();
			else
				exclusive.made(how == VulkanPresentation.Exclusive.APPLICATION);
		} finally {
			// (the old one is retired by the making of the new, whether or not that worked; a failure leaves nothing held)
			if (swapchain == null)
				exclusive.gone();
			if (old != null)
				old.close();
			for (Semaphore each : presentable)
				each.close();
			presentable = new Semaphore[0];
		}
		presentable = new Semaphore[swapchain.imageCount()];
		for (int i = 0; i < presentable.length; i++)
			presentable[i] = device.createSemaphore("presenting: swapchain image " + i + " ready");
		synchronized (stateLock) {
			state.made(windowWidth, windowHeight, mode);
		}
		remade++;
		return true;
	}

	/**
	 * How the swapchain about to be made treats exclusive full screen: refused while the game is not full screen; while it
	 * is, held when asked where the surface offers that on the game's monitor, else left to the driver as before.
	 *
	 * @param monitor the monitor the game's window is on; 0 when not full screen or not to control it
	 */
	private VulkanPresentation.Exclusive exclusiveFor(long monitor) {
		if (!fullScreen)
			return VulkanPresentation.Exclusive.REFUSED;
		if (!EXCLUSIVE_CONTROLLED)
			return VulkanPresentation.Exclusive.DRIVER;
		// (refused once as a swapchain was made: not asked for again; OpenGL presents while full screen)
		if (exclusive.isUnmakeable())
			return VulkanPresentation.Exclusive.REFUSED;
		if (presentation.exclusiveOffered(surface, monitor))
			return VulkanPresentation.Exclusive.APPLICATION;
		if (!exclusiveNotOfferedSaid) {
			exclusiveNotOfferedSaid = true;
			LOGGER.info("Exclusive full screen refused: {}; left to the driver while full screen, as before",
				device.refusesExclusive() ? "the presenting window's surface does not offer it on the game's monitor" : "the Vulkan device has no VK_EXT_full_screen_exclusive");
		}
		return VulkanPresentation.Exclusive.DRIVER;
	}

	/**
	 * Asks for exclusive full screen, with the presenting thread of frame generation idle; while it is refused, OpenGL
	 * presents and it is asked for again later (ExclusiveMode).
	 */
	private void acquireExclusive(long now) {
		if (pacer != null)
			pacer.drain();
		int result = presentation.acquireExclusive(swapchain);
		if (result == VK_SUCCESS) {
			exclusive.acquired();
			LOGGER.info("Exclusive full screen acquired: the Vulkan swapchain has the screen ({}x{}, {}; Vulkan result {})", swapchain.width(), swapchain.height(),
				presentMode(), result);
		} else if (exclusive.refused(result, now)) {
			LOGGER.info("Exclusive full screen refused (Vulkan result {}): OpenGL presents while it is not held, and it is asked for again now and then", result);
		}
	}

	/** Exclusive full screen was lost: OpenGL presents from now, with the presenting thread of frame generation idle, until it is held again. */
	private void exclusiveLost(long now) {
		if (pacer != null)
			pacer.drain();
		if (exclusive.lost(now))
			LOGGER.info("Exclusive full screen lost (Vulkan result {}): OpenGL presents until it is acquired again",
				EXTFullScreenExclusive.VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT);
	}

	/** Lets go of exclusive full screen, with the presenting thread of frame generation idle. */
	private void releaseExclusive(String why) {
		if (pacer != null)
			pacer.drain();
		int result = presentation.releaseExclusive(swapchain);
		exclusive.released();
		LOGGER.info("Exclusive full screen released ({}; Vulkan result {})", why, result);
	}

	/** OpenGL's textures handed over each frame: the frame, and with frame generation on everything it is given. */
	private Gl46Sharing.Texture[] openGlTextures() {
		if (generation == null)
			return new Gl46Sharing.Texture[] {frame.texture};
		List<Gl46Sharing.Texture> all = new ArrayList<>(4);
		all.add(frame.texture);
		all.addAll(generation.openGlTextures());
		return all.toArray(new Gl46Sharing.Texture[0]);
	}

	/**
	 * Starts frame generation (docs/phases/12-frame-generation.md): what it reads and writes is made on this presenter's
	 * device, and the thread that shows its frames is started. From the next frame each frame handed over is generated
	 * from, when what it is given was written ({@link #generationInputs}), and shown in pairs by that thread.
	 *
	 * @param made frame generation on NGX started on this presenter's device
	 * @throws IllegalStateException when Vulkan cannot make what it needs; nothing is left made, and presenting goes on
	 */
	public void startGeneration(FrameGeneration made) {
		if (generation != null)
			return;
		// (frame generation sizes its pictures by the shared image: it must be the window's size exactly)
		if (frame != null && (picture.width != frame.width || picture.height != frame.height)) {
			device.waitIdle();
			int width = frame.width, height = frame.height;
			SharedFrame old = frame;
			frame = null;
			old.close();
			closePicture();
			picture = new SharedPicture(width, height);
			frame = new SharedFrame(width, height, picture);
			vulkanOwes = false;
		}
		GeneratedFrames frames = new GeneratedFrames(device, made, copy);
		Paced screen = null;
		try {
			if (frame != null) {
				device.waitIdle();
				frames.frameMade(frame.image);
			}
			screen = new Paced(frames);
		} catch (RuntimeException | Error e) {
			if (screen != null)
				screen.close();
			frames.close();
			throw e;
		}
		generation = frames;
		paced = screen;
		pacer = new FramePacer(screen, pacing);
		generationFailure = null;
	}

	/** Stops frame generation, after the frame in hand: the thread is stopped and everything it made let go of. Real frames from the next on. */
	public void stopGeneration() {
		if (generation == null)
			return;
		FramePacer stopping = pacer;
		pacer = null;
		RuntimeException failed = null;
		try {
			stopping.close();
			device.waitIdle();
		} catch (RuntimeException e) {
			failed = e;
		}
		failed = closeQuietly(paced, failed);
		failed = closeQuietly(generation, failed);
		paced = null;
		generation = null;
		if (failed != null)
			throw failed;
	}

	/** Frame generation failed by itself: it is stopped, the reason kept and passed on, and presenting goes on with real frames. */
	private void dropGeneration(String why) {
		generationFailure = why;
		try {
			stopGeneration();
		} catch (RuntimeException e) {
			generationFailure = why + "; and letting go of it did not go cleanly: " + reason(e);
		}
		if (generationFailed != null)
			generationFailed.accept(generationFailure);
	}

	/** Who is told, once, when frame generation fails by itself and presenting goes on without it. */
	public void onGenerationFailed(java.util.function.Consumer<String> told) {
		generationFailed = told;
	}

	/** Whether frame generation is running on this presenter. */
	public boolean generating() {
		return generation != null;
	}

	/**
	 * The world is drawn and brought up to the window's size, and the interface is next: OpenGL is to write what frame
	 * generation is given. Makes depth and motion at this render size if they are not, and has OpenGL wait for Vulkan to
	 * finish with every shared picture before it writes any (the hand-over the frame's copy would otherwise wait for).
	 *
	 * @return false, doing nothing, while frame generation is not running or there is no frame yet
	 * @throws IllegalStateException when Vulkan cannot make the pictures; the caller stops frame generation
	 */
	public boolean generationInputs(int renderWidth, int renderHeight) {
		if (generation == null || frame == null)
			return false;
		generation.renderSize(renderWidth, renderHeight);
		if (vulkanOwes) {
			frame.vulkanDone.waitFor(openGlTextures());
			vulkanOwes = false;
		}
		return true;
	}

	/** Copies the frame before the interface for frame generation, turned over as the frame is; after {@link #generationInputs}. */
	public void captureHudless(int source, int sourceWidth, int sourceHeight) {
		generation.captureHudless(source, sourceWidth, sourceHeight);
	}

	/** OpenGL's name of frame generation's depth picture, R32F at the render size; after {@link #generationInputs}. */
	public long generationDepthTexture() {
		return generation.depthTexture();
	}

	/** OpenGL's name of frame generation's motion picture, RG16F at the render size. */
	public long generationMotionTexture() {
		return generation.motionTexture();
	}

	/** A number that changes whenever frame generation's shared pictures are made again. */
	public long generationMakings() {
		return generation.makings();
	}

	/** Everything frame generation is given this frame is written, and this is the camera; the frame handed over next is generated from. */
	public void generationReady(GenerationCamera camera, boolean reset) {
		if (generation != null)
			generation.inputsReady(camera, reset);
	}

	/** A frame of the game starts: frame generation forgets what it was given for the last. */
	public void frameStarted() {
		if (generation != null)
			generation.frameStarted();
	}

	/** Why frame generation last stopped by itself on this presenter, or null. */
	public String generationFailure() {
		return generationFailure;
	}

	/** Frames handed over to be shown in the last whole second, per second (frame generation on). */
	public double drawnPerSecond() {
		return pacing.drawnPerSecond();
	}

	/** Frames presented, generated and real, in the last whole second, per second (frame generation on). */
	public double shownPerSecond() {
		return pacing.shownPerSecond();
	}

	/** Generated frames presented in the last whole second, per second. */
	public double generatedPerSecond() {
		return pacing.generatedPerSecond();
	}

	/** How long real frames are held back between being handed over and presented, smoothed, in milliseconds; NaN before one was. */
	public double heldBackMillis() {
		return pacing.heldBackMillis();
	}

	/** The GPU time of the last generation, in milliseconds; NaN while none has run. */
	public double generationGpuMillis() {
		return generation == null ? Double.NaN : generation.gpuMillis();
	}

	/**
	 * What the presenting thread of frame generation uses on its own: a command pool, and for each of a few presents on
	 * their way at once a command buffer, a fence and a semaphore for acquiring. Everything else it reads (the swapchain,
	 * the semaphore each swapchain image is presented after, the sets' images) is the presenter's, which the render thread
	 * changes only while the thread is idle.
	 */
	private final class Paced implements FramePacer.Screen, AutoCloseable {
		private static final int PRESENTS = 4;
		private final GeneratedFrames frames;
		private final CommandPool pool;
		private final Fence[] done = new Fence[PRESENTS];
		private final Semaphore[] imageAcquired = new Semaphore[PRESENTS];
		private int next;

		Paced(GeneratedFrames frames) {
			this.frames = frames;
			List<AutoCloseable> made = new ArrayList<>();
			try {
				pool = device.createCommandPool("presenting: frame generation's presents", PRESENTS);
				made.add(pool);
				for (int i = 0; i < PRESENTS; i++) {
					done[i] = device.createFence("presenting: frame generation's present " + i + " done", true);
					made.add(done[i]);
					imageAcquired[i] = device.createSemaphore("presenting: frame generation's image " + i + " acquired");
					made.add(imageAcquired[i]);
				}
			} catch (RuntimeException | Error e) {
				for (int i = made.size() - 1; i >= 0; i--)
					closeQuietly(made.get(i), null);
				throw e;
			}
		}

		@Override
		public boolean finished(int set) {
			frames.waitFor(set);
			return !frames.leftOut(set);
		}

		@Override
		public boolean show(int set, boolean generatedFrame) {
			int at = next;
			next = (next + 1) % PRESENTS;
			try (MemoryStack stack = MemoryStack.stackPush()) {
				int waited = vkWaitForFences(device.device(), stack.longs(done[at].handle()), true, FENCE_TIMEOUT_NANOS);
				if (waited != VK_SUCCESS)
					throw new IllegalStateException("the GPU did not finish presenting a frame (Vulkan result " + waited + ")");
				IntBuffer index = stack.mallocInt(1);
				int result = vkAcquireNextImageKHR(device.device(), swapchain.handle(), ACQUIRE_TIMEOUT_NANOS, imageAcquired[at].handle(), VK_NULL_HANDLE, index);
				SwapchainState.AfterAcquire step;
				synchronized (stateLock) {
					// (asked as a second asking: this thread never makes the swapchain again; one out of date is marked for the
					// render thread to make again at its next frame, and this picture goes by)
					step = acquired(result, true);
				}
				if (step != SwapchainState.AfterAcquire.DRAW)
					return false;
				int image = index.get(0);
				long target = swapchain.image(image);
				Image from = generatedFrame ? frames.generated(set) : frames.real(set);
				VkCommandBuffer recording = pool.buffer(at);
				check(vkBeginCommandBuffer(recording, VkCommandBufferBeginInfo.calloc(stack).sType$Default().flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)),
					"beginning a generated frame's present");
				// (the set's work, submitted before on the same queue, has written the picture: made visible to the blit)
				VkImageMemoryBarrier.Buffer source = VkImageMemoryBarrier.calloc(1, stack).sType$Default()
					.srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
					.oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
					.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).image(from.handle());
				source.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
				vkCmdPipelineBarrier(recording, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, source);
				barrier(recording, target, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, VK_PIPELINE_STAGE_TRANSFER_BIT,
					VK_ACCESS_TRANSFER_WRITE_BIT, stack);
				VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
				region.srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
				region.srcOffsets(1).set(from.width(), from.height(), 1);
				region.dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
				region.dstOffsets(1).set(swapchain.width(), swapchain.height(), 1);
				boolean same = from.width() == swapchain.width() && from.height() == swapchain.height();
				vkCmdBlitImage(recording, from.handle(), VK_IMAGE_LAYOUT_GENERAL, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, same ? VK_FILTER_NEAREST : VK_FILTER_LINEAR);
				barrier(recording, target, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_PRESENT_SRC_KHR, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
					VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0, stack);
				check(vkEndCommandBuffer(recording), "ending a generated frame's present");
				check(vkResetFences(device.device(), stack.longs(done[at].handle())), "resetting a present's fence");
				VkSubmitInfo info = VkSubmitInfo.calloc(stack).sType$Default()
					.waitSemaphoreCount(1)
					.pWaitSemaphores(stack.longs(imageAcquired[at].handle()))
					.pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_TRANSFER_BIT))
					.pCommandBuffers(stack.pointers(recording))
					.pSignalSemaphores(stack.longs(presentable[image].handle()));
				check(device.submit(info, done[at].handle()), "submitting a generated frame's present");
				int shown = device.present(VkPresentInfoKHR.calloc(stack).sType$Default()
					.pWaitSemaphores(stack.longs(presentable[image].handle()))
					.swapchainCount(1)
					.pSwapchains(stack.longs(swapchain.handle()))
					.pImageIndices(stack.ints(image)));
				synchronized (stateLock) {
					try {
						// (exclusive full screen lost is marked for the render thread, which lets OpenGL present from its next frame)
						state.presented(SwapchainState.classify(shown));
					} catch (IllegalStateException e) {
						throw new IllegalStateException(e.getMessage() + " (Vulkan result " + shown + ")", e);
					}
				}
				return shown != EXTFullScreenExclusive.VK_ERROR_FULL_SCREEN_EXCLUSIVE_MODE_LOST_EXT;
			}
		}

		/** After the thread has stopped and the GPU is idle. */
		@Override
		public void close() {
			for (int i = 0; i < PRESENTS; i++) {
				closeQuietly(done[i], null);
				closeQuietly(imageAcquired[i], null);
			}
			closeQuietly(pool, null);
		}
	}

	private static String reason(Throwable error) {
		String message = error.getMessage();
		return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
	}

	private static void barrier(VkCommandBuffer commands, long image, int from, int to, int sourceStage, int sourceAccess, int destinationStage, int destinationAccess,
		MemoryStack stack) {
		VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
			.sType$Default()
			.srcAccessMask(sourceAccess)
			.dstAccessMask(destinationAccess)
			.oldLayout(from)
			.newLayout(to)
			.srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
			.image(image);
		barrier.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
		vkCmdPipelineBarrier(commands, sourceStage, destinationStage, 0, null, null, barrier);
	}

	private static double average(double so, long nanos) {
		double millis = nanos / 1.0e6;
		return so == 0 ? millis : so + (millis - so) * SMOOTHING;
	}

	/** The swapchain's present mode as a word ("fifo", "immediate", "mailbox"), or "none" before one is made. */
	public String presentMode() {
		return swapchain == null ? "none" : SwapchainChoice.modeName(swapchain.presentMode());
	}

	/** How things stand, as one line for the log and the overlay. */
	public String describe() {
		String made = swapchain == null ? "no swapchain yet"
			: swapchain.width() + "x" + swapchain.height() + " " + SwapchainChoice.formatName(swapchain.format()) + ", " + swapchain.imageCount() + " images, "
				+ presentMode();
		if (exclusive.controlled())
			made += exclusive.held() ? ", exclusive full screen held"
				: ", exclusive full screen not held (OpenGL presents; refused " + exclusive.refusals() + " times)";
		if (openGlPresented > 0)
			made += ", " + openGlPresented + " frames presented by OpenGL for want of exclusive full screen";
		if (generation != null)
			return String.format(Locale.ROOT, "%s; frame generation: %.0f frames a second drawn, %.0f shown, %.0f of them generated; real frames held back %.2f ms; %s; CPU per frame, averaged: hand-over %.3f ms, generation's submission %.3f ms; swapchain made %d times",
				made, pacing.drawnPerSecond(), pacing.shownPerSecond(), pacing.generatedPerSecond(), pacing.heldBackMillis(), generation.describe(), handOverMillis, presentMillis,
				remade);
		return String.format(Locale.ROOT, "%s; CPU per frame, averaged: hand-over %.3f ms, waiting for an image %.3f ms, blit and present %.3f ms; %d presented, %d not, swapchain made %d times",
			made, handOverMillis, waitMillis, presentMillis, presented, skipped, remade);
	}

	/** The CPU time of the hand-over (OpenGL's copy and signal), averaged, in milliseconds. */
	public double handOverMillis() {
		return handOverMillis;
	}

	/** The CPU time of waiting for a free frame and a swapchain image, averaged, in milliseconds. */
	public double waitMillis() {
		return waitMillis;
	}

	/** The CPU time of recording, submitting and presenting, averaged, in milliseconds. */
	public double presentMillis() {
		return presentMillis;
	}

	/**
	 * For the start-up check: one pixel of the picture, read where it should be in each place it passes through, after
	 * waiting for both APIs to finish. The pixel is away from the corner and from the edges of any block of 8 or 64,
	 * since the fault once found in sharing images (docs/phases/09-vulkan-device-compute.md) shuffled blocks of the image
	 * and left the first pixel where it was. Leaves the presenter fit only to be closed (the semaphores are out of step
	 * after it).
	 *
	 * @param source the texture last presented, which must be the size of the window
	 * @return the pixel's column and row as Vulkan counts them (row 0 at the top), then red, green, blue and alpha as
	 *         bytes with red lowest: in the game's texture (at the same place counted from the bottom), in the shared
	 *         image as OpenGL reads it, and as Vulkan reads it; null before any frame was handed over
	 */
	public int[] readBackForCheck(int source) {
		if (frame == null)
			return null;
		int x = Math.min(frame.width - 1, frame.width * 5 / 8 + 3), y = Math.min(frame.height - 1, frame.height * 3 / 8 + 5);
		Gl46Sharing.finish();
		device.waitIdle();
		// (OpenGL counts rows from the bottom; the copy turned the picture over, so OpenGL finds row y of the shared image
		// counting from its first row, and the game's texture has the same pixel counting from its last)
		return new int[] {x, y, Gl46Sharing.readColourPixel(source, x, frame.height - 1 - y), frame.texture.readPixel(x, y), device.readPixel(frame.image, x, y, null)};
	}

	/**
	 * Lets go of everything it made, waiting first for the GPU: the shared image on both sides, the swapchain, the surface,
	 * and last the window, so the game's own window shows again. The device is its caller's and stays open. The window is
	 * destroyed whatever else fails.
	 *
	 * @throws IllegalStateException after everything is let go of, when some of it failed
	 */
	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		RuntimeException failed = null;
		try {
			try {
				stopGeneration();
			} catch (RuntimeException e) {
				failed = e;
			}
			// (exclusive full screen let go of before the swapchain goes, so the game's own window has the screen again)
			if (exclusive.held() && swapchain != null) {
				try {
					releaseExclusive("presenting through Vulkan is stopping");
				} catch (RuntimeException e) {
					failed = failed != null ? failed : e;
				}
			}
			exclusive.gone();
			try {
				device.waitIdle();
			} catch (RuntimeException e) {
				failed = failed != null ? failed : e;
			}
			if (frame != null)
				failed = closeQuietly(frame, failed);
			if (picture != null)
				failed = closeQuietly(picture, failed);
			failed = closeQuietly(copy, failed);
			for (Semaphore each : presentable)
				failed = closeQuietly(each, failed);
			if (swapchain != null)
				failed = closeQuietly(swapchain, failed);
			for (int i = 0; i < SLOTS; i++) {
				failed = closeQuietly(fences[i], failed);
				failed = closeQuietly(acquired[i], failed);
			}
			// (the device lives on after the presenter, so its command buffers go back to the device's pool now)
			failed = closeQuietly(() -> device.freeCommandBuffers(commands), failed);
			if (blitStamps != null)
				failed = closeQuietly(blitStamps, failed);
			failed = closeQuietly(surface, failed);
		} finally {
			window.close();
		}
		if (failed != null)
			throw failed;
	}

	private static RuntimeException closeQuietly(AutoCloseable closing, RuntimeException failedBefore) {
		try {
			closing.close();
			return failedBefore;
		} catch (Exception e) {
			return failedBefore != null ? failedBefore : e instanceof RuntimeException runtime ? runtime : new IllegalStateException(e);
		}
	}

	private static void closeQuietly(AutoCloseable closing) {
		closeQuietly(closing, null);
	}

	private static void check(int result, String doing) {
		if (result != VK_SUCCESS)
			throw new IllegalStateException("Vulkan error " + result + " while " + doing + (result == VK_ERROR_DEVICE_LOST ? " (device lost)" : ""));
	}
}
