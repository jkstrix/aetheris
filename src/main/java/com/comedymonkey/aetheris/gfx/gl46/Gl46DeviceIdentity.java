package com.comedymonkey.aetheris.gfx.gl46;

import java.nio.ByteBuffer;

import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

/**
 * Identifiers of the adapter the current OpenGL context runs on, for matching a {@code VkPhysicalDevice} when Vulkan
 * shares memory with this context.
 */
public final class Gl46DeviceIdentity {
	public static final int UUID_BYTES = EXTMemoryObject.GL_UUID_SIZE_EXT;
	public static final int LUID_BYTES = EXTMemoryObjectWin32.GL_LUID_SIZE_EXT;

	private static volatile Gl46DeviceIdentity remembered;

	private final byte[] deviceUuid;
	private final byte[] driverUuid;
	private final byte[] deviceLuid;
	private final int deviceNodeMask;

	private Gl46DeviceIdentity(byte[] deviceUuid, byte[] driverUuid, byte[] deviceLuid, int deviceNodeMask) {
		this.deviceUuid = deviceUuid;
		this.driverUuid = driverUuid;
		this.deviceLuid = deviceLuid;
		this.deviceNodeMask = deviceNodeMask;
	}

	public byte[] deviceUuid() {
		return deviceUuid;
	}

	public byte[] driverUuid() {
		return driverUuid;
	}

	public byte[] deviceLuid() {
		return deviceLuid;
	}

	public int deviceNodeMask() {
		return deviceNodeMask;
	}

	/**
	 * Reads the adapter of the context current on this thread and keeps it, so a Vulkan device made later on another
	 * thread can be matched to it. Called when the OpenGL device is made, on the render thread.
	 */
	public static void rememberCurrent() {
		Gl46DeviceIdentity identity = tryCurrent();
		if (identity != null)
			remembered = identity;
	}

	/** What {@link #rememberCurrent} kept, or else the context current on this thread; null when neither is known. */
	public static Gl46DeviceIdentity forVulkanMatching() {
		Gl46DeviceIdentity cached = remembered;
		if (cached != null)
			return cached;
		return tryCurrent();
	}

	/**
	 * Read from the OpenGL context current on this thread, or null when there is none or its driver does not offer
	 * {@code GL_EXT_memory_object} (without which nothing can be shared with Vulkan anyway). The LUID and node mask are
	 * read only where {@code GL_EXT_memory_object_win32} is offered, and are null and 0 otherwise.
	 */
	public static Gl46DeviceIdentity tryCurrent() {
		GLCapabilities gl;
		try {
			gl = GL.getCapabilities();
		} catch (IllegalStateException e) {
			// no OpenGL context on this thread
			return null;
		}
		if (!gl.GL_EXT_memory_object)
			return null;
		// the game's own errors are not ours; what is raised after this is
		Gl46Sharing.clearErrors();
		// (the buffers must be off the Java heap: LWJGL hands their address to the driver, and a heap buffer's is not one)
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer device = stack.calloc(UUID_BYTES);
			ByteBuffer driver = stack.calloc(UUID_BYTES);
			EXTMemoryObject.glGetUnsignedBytevEXT(EXTMemoryObject.GL_DEVICE_UUID_EXT, device);
			EXTMemoryObject.glGetUnsignedBytevEXT(EXTMemoryObject.GL_DRIVER_UUID_EXT, driver);
			if (Gl46Sharing.pendingError() != null) {
				Gl46Sharing.clearErrors();
				return null;
			}
			byte[] luid = null;
			int nodeMask = 0;
			if (gl.GL_EXT_memory_object_win32) {
				ByteBuffer luidBuffer = stack.calloc(LUID_BYTES);
				EXTMemoryObject.glGetUnsignedBytevEXT(EXTMemoryObjectWin32.GL_DEVICE_LUID_EXT, luidBuffer);
				int mask = GL11.glGetInteger(EXTMemoryObjectWin32.GL_DEVICE_NODE_MASK_EXT);
				if (Gl46Sharing.pendingError() == null) {
					luid = new byte[LUID_BYTES];
					luidBuffer.get(0, luid);
					nodeMask = mask;
				} else
					Gl46Sharing.clearErrors();
			}
			byte[] deviceUuid = new byte[UUID_BYTES];
			byte[] driverUuid = new byte[UUID_BYTES];
			device.get(0, deviceUuid);
			driver.get(0, driverUuid);
			return new Gl46DeviceIdentity(deviceUuid, driverUuid, luid, nodeMask);
		}
	}

	/** For unit tests of Vulkan device matching only. */
	public static Gl46DeviceIdentity forTest(byte[] deviceUuid, byte[] driverUuid, byte[] deviceLuid, int deviceNodeMask) {
		return new Gl46DeviceIdentity(deviceUuid, driverUuid, deviceLuid, deviceNodeMask);
	}

	@Override
	public String toString() {
		return "device " + hex(deviceUuid) + ", driver " + hex(driverUuid) + (deviceLuid == null ? "" : ", LUID " + hex(deviceLuid) + " node mask " + deviceNodeMask);
	}

	static String hex(byte[] bytes) {
		StringBuilder text = new StringBuilder(bytes.length * 2);
		for (byte b : bytes)
			text.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
		return text.toString();
	}
}