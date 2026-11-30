package com.comedymonkey.aetheris.gfx.vk;

/**
 * The mod's native library, {@value DlssFiles#NATIVE_NAME}: thin calls into NVIDIA's NGX for Vulkan (native/aetheris_dlss.cpp
 * says what each does and which section of NVIDIA's DLSS programming guide it follows). Only {@link Dlss} calls it, from
 * one thread, after loading the library with {@link #load}.
 * <p>
 * Results are NGX's result codes; a code is a failure when its top twelve bits are 0xBAD ({@link #failed}).
 */
final class NgxBridge {
	/** The version of the methods below that this class was written for; the library says its own ({@link #abiVersion}). */
	static final int ABI_VERSION = 1;
	/** NVSDK_NGX_Result_Success. */
	static final int SUCCESS = 1;
	/** NVSDK_NGX_Result_FAIL_OutOfDate: NGX in the driver is too old for the call. */
	static final int FAIL_OUT_OF_DATE = 0xBAD0000C;
	/** NVSDK_NGX_Result_FAIL_Denied: NVIDIA has switched the feature off for this application. */
	static final int FAIL_DENIED = 0xBAD00011;
	/** NVSDK_NGX_Result_FAIL_FeatureNotSupported. */
	static final int FAIL_FEATURE_NOT_SUPPORTED = 0xBAD00001;

	private static String loaded;

	private NgxBridge() {}

	/**
	 * Loads the library from a file, once for the whole run (Java cannot load a native library twice). Later calls with
	 * the same file do nothing.
	 *
	 * @throws UnsatisfiedLinkError when Windows will not load it, or a different file was loaded before
	 */
	static synchronized void load(String path) {
		if (path.equals(loaded))
			return;
		if (loaded != null)
			throw new UnsatisfiedLinkError("Aetheris's DLSS library was already loaded from " + loaded);
		System.load(path);
		loaded = path;
	}

	static boolean failed(int result) {
		return (result & 0xFFF00000) == 0xBAD00000;
	}

	static native int abiVersion();

	static native String[] instanceExtensions(String projectId, String engineVersion, String dataPath, String featurePath, int[] result);

	static native String[] deviceExtensions(long instance, long physicalDevice, String projectId, String engineVersion, String dataPath, String featurePath,
		int[] result);

	static native void featureRequirements(long instance, long physicalDevice, String projectId, String engineVersion, String dataPath, String featurePath,
		int[] result);

	static native long init(long instance, long physicalDevice, long device, long getInstanceProcAddr, long getDeviceProcAddr, String projectId,
		String engineVersion, String dataPath, String featurePath, int loggingLevel, int[] result);

	static native void capabilities(long context, int[] out);

	static native int optimalSettings(long context, int outputWidth, int outputHeight, int quality, int[] out);

	static native long createFeature(long context, long commandBuffer, int renderWidth, int renderHeight, int outputWidth, int outputHeight, int quality,
		int flags, int[] result);

	static native int evaluate(long context, long feature, long commandBuffer, long[] handles, int[] ints, float[] floats);

	static native int releaseFeature(long context, long feature);

	static native int stats(long context, long[] out);

	static native int shutdown(long context);

	static native String resultText(int result);

	static native String fileVersion(String path);
}
