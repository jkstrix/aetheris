package com.comedymonkey.aetheris.integration;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.gfx.vk.DeviceShare;
import com.comedymonkey.aetheris.gfx.vk.Dlss;
import com.comedymonkey.aetheris.gfx.vk.DlssFiles;
import com.comedymonkey.aetheris.gfx.vk.Ngx;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;

import net.minecraft.client.Minecraft;

/**
 * The one Vulkan device DLSS, presenting through Vulkan and frame generation share (docs/phases/12-frame-generation.md,
 * step 1; the device work is {@link DeviceShare}'s). Each takes it with the extensions it needs, and the device is made
 * with all of them together; one that needs more than the device has makes it be made again, the others being told to
 * let go first and taking it up again on their next frame. It is closed when the last lets go.
 * <p>
 * Whichever user makes the device first, it is made with what is asked ahead as well ({@link #ahead}): the presenting
 * extensions, and NGX's for DLSS and for frame generation when NVIDIA's library of each is already in its folder. So
 * the device is made once with the union of what its users can ask for, in whatever order DLSS, presenting and frame
 * generation are switched on, and neither it nor NGX is started a second time (reviews VK7 and VK14). Making it again,
 * with every user letting go, is left for what cannot be known up front: a library of NVIDIA's downloaded while the game
 * runs, or a card that cannot have the union. Each user still works alone. The ray tracer's device (gfx.vk.TracedSun) is not this one: it lives and dies with traced shadows.
 * <p>
 * Render thread only, but for a start of DLSS's made on a thread of its own ({@link #aside}: review VK7), which alone
 * touches the share and NGX while it runs: every way in here waits for it first ({@link #settle}), when called from any
 * other thread.
 */
final class VulkanDevices {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The users, by the names the share knows them by. */
	static final String UPSCALING = "DLSS", PRESENTING = "presenting";
	private static final DeviceShare<VulkanDevice> SHARE = new DeviceShare<>(wanted -> VulkanDevice.create(null, wanted), VulkanDevice::close, VulkanDevices::ahead);
	/**
	 * The libraries of NVIDIA whose extensions are asked ahead, when their file is in its folder and is the pinned one:
	 * DLSS's and frame generation's. Not ray reconstruction's: nothing on the shared device uses it yet (its spike's
	 * self-test makes a device of its own), and a file of it in the folder is to change nothing.
	 */
	static final Set<DlssFiles.Nvidia> AHEAD = EnumSet.of(DlssFiles.Nvidia.SUPER_RESOLUTION, DlssFiles.Nvidia.FRAME_GENERATION);
	/**
	 * NGX's extensions for each of NVIDIA's libraries, asked once a session: each asking makes a Vulkan instance to ask
	 * on, and the answer does not change while the game runs.
	 */
	private static final Map<DlssFiles.Nvidia, VulkanDevice.Extensions> NGX_ASKED = new EnumMap<>(DlssFiles.Nvidia.class);
	/** The libraries of NVIDIA whose asking ahead failed this session, not asked ahead again. */
	private static final Set<DlssFiles.Nvidia> NOT_AHEAD = EnumSet.noneOf(DlssFiles.Nvidia.class);

	/** The work under way on a thread of its own ({@link #aside}), and that thread; null when there is none. */
	private static volatile CompletableFuture<?> asideWork;
	private static volatile Thread asideThread;

	private VulkanDevices() {}

	/**
	 * Runs work that takes the share or starts NGX (a start of DLSS's) on a thread of its own, so that the render thread
	 * goes on drawing meanwhile (review VK7). Until it is done, it alone touches the share and NGX: whatever else asks
	 * anything here waits for it first ({@link #settle}), so nothing of the share, NGX's asking or NGX itself is ever used
	 * from two threads at once, and NGX's calls stay one after another as its guides ask ("not thread-safe": they are not
	 * asked to come from one thread, and NGX's asking already runs on Vulkan's set-up thread, gfx.vk.LargeStackThread).
	 * Called only when {@link #mayStartAside} says so, on the render thread.
	 *
	 * @return done with what the work made, or with what it threw
	 */
	static <T> CompletableFuture<T> aside(String name, Callable<T> work) {
		settle();
		CompletableFuture<T> done = new CompletableFuture<>();
		Thread thread = new Thread(() -> {
			T made = null;
			Throwable thrown = null;
			try {
				made = work.call();
			} catch (Throwable t) {
				thrown = t;
			}
			// (no longer aside before it is done: what it did comes before either, for whoever sees either)
			asideWork = null;
			asideThread = null;
			if (thrown != null)
				done.completeExceptionally(thrown);
			else
				done.complete(made);
		}, name);
		thread.setDaemon(true);
		asideThread = thread;
		asideWork = done;
		thread.start();
		return done;
	}

	/** Whether work runs aside ({@link #aside}) now. */
	static boolean busyAside() {
		return asideWork != null;
	}

	/**
	 * Waits for the work running aside, if any, to be done ({@link #aside}); at once on its own thread, and when there is
	 * none. A way in that does not wait (the report) must not touch the share while {@link #busyAside} says so.
	 */
	static void settle() {
		CompletableFuture<?> work = asideWork;
		if (work == null || Thread.currentThread() == asideThread)
			return;
		try {
			work.join();
		} catch (RuntimeException e) {
			// (what it threw is for whoever started it)
		}
	}

	/**
	 * Whether a start of DLSS's may be made aside ({@link #aside}) now: only when nothing it does can reach what another
	 * user is using on the render thread meanwhile. So no NGX started (frame generation, the one other user of NGX, is not
	 * running; it waits for the start if it starts meanwhile), and no device to be made again for DLSS, which would tell
	 * the other users to let go from the start's thread: none made yet, or one made with what DLSS asks for, known from its
	 * asking ahead. Otherwise DLSS starts on the render thread as before: then NGX is started already, a moment's work, or
	 * the device is to be made again, which the other users must let go of on their own thread.
	 *
	 * @param presenting whether DLSS asks for the presenting extensions too (VulkanPresenting.wanted)
	 */
	static boolean mayStartAside(boolean presenting) {
		settle();
		if (SHARE.kept("NGX", Ngx.class) != null)
			return false;
		if (SHARE.device() == null)
			return true;
		VulkanDevice.Extensions known = NGX_ASKED.get(DlssFiles.Nvidia.SUPER_RESOLUTION);
		return known != null && SHARE.made().covers(presenting ? known.with(VulkanDevice.Extensions.PRESENTATION) : known);
	}

	/**
	 * The device, made with at least these extensions, for {@code user}.
	 *
	 * @param letGo what the user does when the device is to be made again for another user: close everything it made on
	 *              it, at once, and take the device up again when next it needs it
	 * @throws IllegalStateException when the device cannot be made (an extension the card does not offer, say)
	 * @throws LinkageError          when the Vulkan binding or the system's Vulkan is missing
	 */
	static VulkanDevice take(String user, VulkanDevice.Extensions wanted, DeviceShare.Holder letGo) {
		settle();
		int before = SHARE.devicesMade();
		boolean had = SHARE.device() != null;
		VulkanDevice device = SHARE.take(user, wanted, letGo);
		if (SHARE.devicesMade() != before)
			LOGGER.info("{} the Vulkan device for {}, on {}, with the instance extensions {} and the device extensions {}", had ? "Made again" : "Made", String.join(" and ",
				SHARE.users()), device.name(), SHARE.made().instance(), SHARE.made().device());
		return device;
	}

	/** {@code user} has closed everything it made on the device and wants it no longer. The last to go closes it. */
	static void release(String user) {
		settle();
		boolean had = SHARE.device() != null;
		SHARE.release(user);
		if (had && SHARE.device() == null)
			LOGGER.info("The Vulkan device for DLSS and presenting is closed: nothing uses it");
	}

	/**
	 * The Vulkan extensions NGX needs for one of NVIDIA's libraries on this card (Dlss.Libraries#extensions), asked once a
	 * session and remembered.
	 *
	 * @throws Dlss.Unavailable when NGX cannot say, or says the card cannot run the feature
	 */
	static VulkanDevice.Extensions ngxExtensions(Dlss.Libraries libraries, DlssFiles.Nvidia library) throws Dlss.Unavailable {
		settle();
		VulkanDevice.Extensions known = NGX_ASKED.get(library);
		if (known != null)
			return known;
		Dlss.Extensions asked = libraries.extensions(library);
		known = new VulkanDevice.Extensions(asked.instance(), asked.device());
		NGX_ASKED.put(library, known);
		return known;
	}

	/**
	 * What every shared device is made with besides what its users ask for, if it can be: the presenting extensions, and
	 * NGX's for each library of {@link #AHEAD} whose file is in its folder and is the pinned one (checked as before
	 * loading it). Nothing elsewhere than on Windows, where neither presenting nor DLSS runs. Asked by the share each time
	 * it makes a device, on the render thread.
	 */
	private static VulkanDevice.Extensions ahead() {
		if (!DlssFiles.platformSupported())
			return VulkanDevice.Extensions.NONE;
		VulkanDevice.Extensions ahead = VulkanDevice.Extensions.PRESENTATION;
		Minecraft mc = Minecraft.getInstance();
		DlssFiles files = new DlssFiles(mc.gameDirectory.toPath());
		Dlss.Libraries libraries = null;
		for (DlssFiles.Nvidia library : AHEAD) {
			if (NOT_AHEAD.contains(library))
				continue;
			VulkanDevice.Extensions known = NGX_ASKED.get(library);
			if (known == null) {
				// (a file missing now may be downloaded later and asked for then)
				if (files.state(library) != DlssFiles.NvidiaState.READY)
					continue;
				try {
					if (libraries == null)
						libraries = Dlss.Libraries.load(mc.gameDirectory.toPath(), modVersion(), Set.of());
					known = ngxExtensions(libraries, library);
				} catch (Dlss.Unavailable | LinkageError | RuntimeException e) {
					NOT_AHEAD.add(library);
					LOGGER.info("What {} needs of Vulkan is not asked ahead: {}", library.feature(), e.getMessage());
					continue;
				}
			}
			ahead = ahead.with(known);
		}
		return ahead;
	}

	private static String modVersion() {
		return net.neoforged.fml.ModList.get().getModContainerById(AetherisClient.MOD_ID).map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown");
	}

	/** The share itself, for what users share on the device (NGX's instance). */
	static DeviceShare<VulkanDevice> share() {
		settle();
		return SHARE;
	}

	/**
	 * NGX started on the device as it is now, for DLSS and frame generation to share: NVIDIA's library is started once for
	 * each device (gfx.vk.Ngx says where the guides say so). Started on the first asking, with the libraries of whichever
	 * asks first (both are the same bridge and the same folders), and shut down before the device is closed or made
	 * again. Ask only while holding the device.
	 *
	 * @throws Dlss.Unavailable when NGX will not start, in a player's words
	 */
	static Ngx ngx(Dlss.Libraries libraries) throws Dlss.Unavailable {
		settle();
		return SHARE.shared("NGX", Ngx.class, device -> Ngx.open(device, libraries));
	}

	/**
	 * Has NGX started again when it was started before this library of NVIDIA was in its folder (downloaded since, while
	 * the game runs): NGX finds its libraries once, as it starts, and a feature whose library came later is refused when
	 * run ({@link Ngx#knows}). The device is closed with NGX, every user letting go and keeping its place, and each takes
	 * up the new device, and NGX started anew on it, when next it needs them. Call it holding nothing made on the device.
	 *
	 * @return whether it was: the device is then gone, to be taken again
	 */
	static boolean startNgxAgainFor(com.comedymonkey.aetheris.gfx.vk.DlssFiles.Nvidia library) {
		settle();
		Ngx kept = SHARE.kept("NGX", Ngx.class);
		if (kept == null || kept.knows(library))
			return false;
		LOGGER.info("The {} library of NVIDIA came after NVIDIA's NGX was started, which then cannot run it: NGX is started again, on a Vulkan device made anew",
			library.feature());
		SHARE.makeAnew();
		return true;
	}

	/** Who uses the device, for the report: "DLSS and presenting", or "nobody". */
	static String users() {
		// (the report does not wait for a start made aside)
		if (busyAside())
			return "DLSS, starting";
		return SHARE.users().isEmpty() ? "nobody" : String.join(" and ", SHARE.users());
	}
}
