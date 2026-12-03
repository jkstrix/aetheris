package com.comedymonkey.aetheris.dlss;

import static org.lwjgl.vulkan.VK10.vkGetInstanceProcAddr;

import java.util.Locale;
import java.util.Set;

import org.lwjgl.vulkan.VK;
import org.lwjgl.vulkan.VkInstance;

import com.comedymonkey.aetheris.gfx.api.GpuResource;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.gfx.vk.VulkanResources;

/**
 * NVIDIA's NGX started on one Vulkan device: what DLSS Super Resolution ({@link Dlss}) and DLSS Frame Generation
 * ({@link FrameGeneration}) both run on. NGX is started once for each device (DLSS programming guide, section 5.2; the
 * frame generation guide's API reference, NVSDK_NGX_Init: "If using the NGX SDK on multiple devices, the SDK needs to be
 * initialized independently for each device"), so on the device DLSS and presenting share it is one object both use,
 * kept by the share (integration.VulkanDevices) and closed before the device.
 * <p>
 * It is an object of the device's, with a label: closed by its owner after every feature made on it, and named in the
 * device's report of forgotten objects if it is not. NGX is told who the mod is by its project id ({@link Dlss#PROJECT_ID})
 * with the custom engine type. Not thread-safe: NGX is not (DLSS guide 5.2.4; frame generation guide 1, "General Usage").
 */
public final class Ngx implements GpuResource {
	private final VulkanDevice device;
	private final Dlss.Libraries libraries;
	/** The libraries of NVIDIA that were in its folder when it started: the only ones it can run. */
	private final Set<DlssFiles.Nvidia> found;
	final long context;
	private final VulkanResources.Entry entry;

	private Ngx(VulkanDevice device, Dlss.Libraries libraries, Set<DlssFiles.Nvidia> found, long context) {
		this.device = device;
		this.libraries = libraries;
		this.found = found;
		this.context = context;
		this.entry = device.track("NGX instance", "NGX on " + device.name(), () -> NgxBridge.shutdown(context));
	}

	/**
	 * Starts NGX on a device made with the extensions it asked for ({@link Dlss.Libraries#extensions}): DLSS programming
	 * guide, section 5.2; frame generation guide 2.
	 *
	 * @throws Dlss.Unavailable saying why not, in a player's words
	 */
	public static Ngx open(VulkanDevice device, Dlss.Libraries libraries) throws Dlss.Unavailable {
		int[] result = new int[1];
		// (looked at before it starts: a file that arrives while it is starting is taken as not found, and it is started again)
		Set<DlssFiles.Nvidia> found = libraries.present();
		VkInstance instance = device.instance();
		long getInstanceProcAddr = VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
		long getDeviceProcAddr = vkGetInstanceProcAddr(instance, "vkGetDeviceProcAddr");
		long context = NgxBridge.init(instance.address(), device.physical().address(), device.device().address(), getInstanceProcAddr, getDeviceProcAddr,
			Dlss.PROJECT_ID, libraries.engineVersion(), libraries.dataPath(), libraries.featurePath(), loggingLevel(), result);
		if (context == 0)
			throw new Dlss.Unavailable(Dlss.startProblem(result[0], libraries.dataPath()));
		return new Ngx(device, libraries, found, context);
	}

	/** -Daetheris.ngxLog=on (or verbose) has NGX write its log files into the mod's NGX folder (DLSS programming guide, section 3.19). */
	private static int loggingLevel() {
		return switch (System.getProperty("aetheris.ngxLog", "").toLowerCase(Locale.ROOT)) {
			case "on" -> 1;
			case "verbose" -> 2;
			default -> 0;
		};
	}

	/** The device NGX was started on. */
	public VulkanDevice device() {
		return device;
	}

	/**
	 * Whether this library of NVIDIA was in its folder when NGX started. NGX looks for the libraries of its features
	 * once, as it starts: a feature whose library arrives later (downloaded while the game runs) is made without
	 * complaint, reports that the card can do less than it can, and is refused when run (seen on the card with frame
	 * generation: "up to 1" frame where the card makes 5, then NVSDK_NGX_Result_FAIL_InvalidParameter at the first
	 * evaluation). NGX must be started again for such a library.
	 */
	public boolean knows(DlssFiles.Nvidia library) {
		return found.contains(library);
	}

	/** The libraries it was started with. */
	public Dlss.Libraries libraries() {
		return libraries;
	}

	@Override
	public String label() {
		return entry.label();
	}

	/** Whether it is still started. */
	public boolean isOpen() {
		return entry.isOpen();
	}

	void ensureOpen() {
		if (!entry.isOpen())
			throw new IllegalStateException(label() + " was shut down");
	}

	/** Shuts NGX down on the device. Every feature made on it must be closed first (DLSS programming guide, section 5.6). */
	@Override
	public void close() {
		entry.release();
	}
}
