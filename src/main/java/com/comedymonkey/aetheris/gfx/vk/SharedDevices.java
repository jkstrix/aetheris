package com.comedymonkey.aetheris.gfx.vk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.comedymonkey.aetheris.gfx.api.ComputeDevice;
import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Sharing;

/**
 * The engine's OpenGL device and a Vulkan device beside it, linked: textures made in Vulkan's memory and imported into
 * OpenGL, and the frame's work passed between them through two semaphores both can see, one for each direction, so
 * that neither API waits for the GPU. This is what lets the render graph put a pass on either device.
 * <p>
 * Neither device is the link's to close. Windows only so far, as the Vulkan device is.
 */
public final class SharedDevices implements DeviceLink {
	private final GfxDevice drawing;
	private final VulkanDevice vulkan;
	private final VulkanDevice.SharedSemaphore toVulkan, toOpenGl;
	private final Gl46Sharing.Semaphore openGlDone, vulkanDone;
	private boolean closed;

	/**
	 * @param drawing the engine's OpenGL device
	 * @param vulkan  a Vulkan device on the same card
	 */
	public SharedDevices(GfxDevice drawing, VulkanDevice vulkan) {
		this.drawing = drawing;
		this.vulkan = vulkan;
		VulkanDevice.SharedSemaphore first = vulkan.createSharedSemaphore("device link: to Vulkan"), second = null;
		Gl46Sharing.Semaphore firstImported = null;
		try {
			second = vulkan.createSharedSemaphore("device link: to OpenGL");
			firstImported = Gl46Sharing.importSemaphore(first.windowsHandle());
			this.vulkanDone = Gl46Sharing.importSemaphore(second.windowsHandle());
		} catch (RuntimeException | Error e) {
			if (firstImported != null)
				firstImported.close();
			if (second != null)
				second.close();
			first.close();
			throw e;
		}
		this.toVulkan = first;
		this.toOpenGl = second;
		this.openGlDone = firstImported;
	}

	@Override
	public ComputeDevice second() {
		return vulkan;
	}

	@Override
	public SharedTexture createSharedTexture(TextureDesc desc) {
		VulkanDevice.ExportedTexture made = vulkan.createExportedTexture(desc);
		GpuTexture imported;
		try {
			imported = Gl46Sharing.importEngineTexture(drawing, desc, made.memoryHandle(), made.memoryBytes(), made.dedicated(), () -> {});
		} catch (RuntimeException | Error e) {
			made.close();
			throw e;
		}
		return new Both(imported, made);
	}

	@Override
	public void toSecond(Collection<SharedTexture> textures) {
		openGlDone.signalTextures(onDrawing(textures));
		vulkan.beginBatch(toVulkan);
	}

	@Override
	public void toDrawing(Collection<SharedTexture> textures) {
		vulkan.endBatch(toOpenGl);
		vulkanDone.waitForTextures(onDrawing(textures));
	}

	private static List<GpuTexture> onDrawing(Collection<SharedTexture> textures) {
		List<GpuTexture> seen = new ArrayList<>(textures.size());
		for (SharedTexture texture : textures)
			seen.add(texture.onDrawing());
		return seen;
	}

	@Override
	public void close() {
		if (closed)
			return;
		closed = true;
		// OpenGL lets go of its side before Vulkan frees what it was looking at
		Gl46Sharing.finish();
		openGlDone.close();
		vulkanDone.close();
		toVulkan.close();
		toOpenGl.close();
	}

	private static final class Both implements SharedTexture {
		private final GpuTexture imported;
		private final VulkanDevice.ExportedTexture made;
		private boolean closed;

		Both(GpuTexture imported, VulkanDevice.ExportedTexture made) {
			this.imported = imported;
			this.made = made;
		}

		@Override
		public GpuTexture onDrawing() {
			return imported;
		}

		@Override
		public GpuTexture onSecond() {
			return made;
		}

		@Override
		public void close() {
			if (closed)
				return;
			closed = true;
			// (OpenGL finishes what it was asked to do with the texture, and lets go of it, before Vulkan frees the memory)
			Gl46Sharing.finish();
			imported.close();
			made.close();
		}
	}
}
