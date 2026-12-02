package com.comedymonkey.aetheris.gfx.gl46;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Collection;

import org.lwjgl.opengl.EXTMemoryObject;
import org.lwjgl.opengl.EXTMemoryObjectWin32;
import org.lwjgl.opengl.EXTSemaphore;
import org.lwjgl.opengl.EXTSemaphoreWin32;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL45;
import org.lwjgl.system.MemoryStack;

import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * The OpenGL side of sharing with Vulkan: textures and buffers whose storage is memory Vulkan allocated, and
 * semaphores that hand work from one API to the other (docs/architecture/00-rendering-architecture.md, section 9.1).
 * <p>
 * Everything is made and used by name, so no binding the game relies on changes. An image changes hands in the
 * "general" layout. Windows only so far.
 */
public final class Gl46Sharing {
	private Gl46Sharing() {}

	/** A texture backed by another API's memory. */
	public static final class Texture implements AutoCloseable {
		private int memory, texture;
		private final boolean depth;

		private Texture(int memory, int texture, boolean depth) {
			this.memory = memory;
			this.texture = texture;
			this.depth = depth;
		}

		/** The texture's OpenGL name, for giving it to the engine's device as a texture of its own. */
		public int id() {
			return texture;
		}

		/** Fills the whole image: a colour image with these bytes (0 to 255), a depth image with {@code depthValue}. */
		public void fill(int red, int green, int blue, int alpha, float depthValue) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				if (depth)
					GL44.glClearTexImage(texture, 0, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT, stack.floats(depthValue));
				else
					GL44.glClearTexImage(texture, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, stack.bytes((byte) red, (byte) green, (byte) blue, (byte) alpha));
			}
		}

		/**
		 * The top-left pixel as the image holds it now, whoever wrote it: for a colour image red, green, blue and alpha as
		 * bytes with red lowest; for a depth image the bits of its floating-point depth. Waits for the GPU.
		 */
		public int readPixel() {
			return pixel(texture, 0, 0, depth);
		}

		/** A colour image's pixel at column x and row y as it holds it now, red lowest. Waits for the GPU. */
		public int readPixel(int x, int y) {
			return pixel(texture, x, y, false);
		}

		@Override
		public void close() {
			if (texture != 0)
				GL11.glDeleteTextures(texture);
			if (memory != 0)
				EXTMemoryObject.glDeleteMemoryObjectsEXT(memory);
			texture = memory = 0;
		}
	}

	/**
	 * Any colour texture's pixel at column x and row y (row 0 is the first OpenGL stores, the bottom of a picture), as
	 * bytes with red lowest. Waits for the GPU.
	 */
	public static int readColourPixel(int texture, int x, int y) {
		return pixel(texture, x, y, false);
	}

	private static int pixel(int texture, int x, int y, boolean depth) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			ByteBuffer pixel = stack.malloc(4);
			// the game leaves pixel-pack state set after screenshots: read with the default alignment
			int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
			GL45.glGetTextureSubImage(texture, 0, x, y, 0, 1, 1, 1, depth ? GL11.GL_DEPTH_COMPONENT : GL11.GL_RGBA, depth ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, pixel);
			GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
			return pixel.getInt(0);
		}
	}

	/** A buffer backed by another API's memory. */
	public static final class Buffer implements AutoCloseable {
		private int memory, buffer;

		private Buffer(int memory, int buffer) {
			this.memory = memory;
			this.buffer = buffer;
		}

		/** The first {@code count} 32-bit values as they are now. Waits for the GPU. */
		public int[] readInts(int count) {
			int[] values = new int[count];
			GL45.glGetNamedBufferSubData(buffer, 0, values);
			return values;
		}

		/** Overwrites the start of the buffer with these 32-bit values, by a GPU-side copy from an ordinary buffer. */
		public void writeInts(int[] values) {
			int scratch = GL45.glCreateBuffers();
			GL45.glNamedBufferStorage(scratch, values, 0);
			GL45.glCopyNamedBufferSubData(scratch, buffer, 0, 0, (long) values.length * Integer.BYTES);
			GL15.glDeleteBuffers(scratch);
		}

		@Override
		public void close() {
			if (buffer != 0)
				GL15.glDeleteBuffers(buffer);
			if (memory != 0)
				EXTMemoryObject.glDeleteMemoryObjectsEXT(memory);
			buffer = memory = 0;
		}
	}

	/** A semaphore shared with another API. */
	public static final class Semaphore implements AutoCloseable {
		private int semaphore;

		private Semaphore(int semaphore) {
			this.semaphore = semaphore;
		}

		/** Holds OpenGL's later use of the texture until the other API has signalled that it is done with it. */
		public void waitFor(Texture texture) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glWaitSemaphoreEXT(semaphore, stack.mallocInt(0), stack.ints(texture.texture), stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
		}

		/**
		 * Holds OpenGL's later use of both textures and of the buffers until the other API has signalled that it is done
		 * with them.
		 *
		 * @param buffers buffers of the engine's own on memory shared with the other API ({@link #importEngineBuffer})
		 */
		public void waitFor(Texture first, Texture second, Collection<GpuBuffer> buffers) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glWaitSemaphoreEXT(semaphore, ids(buffers, stack), stack.ints(first.texture, second.texture),
					stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT, EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
		}

		/**
		 * Tells the other API that OpenGL's work on both textures and on the buffers, as submitted so far, is done; and
		 * submits it. What OpenGL wrote into the buffers before this is what the other API then finds in them.
		 *
		 * @param buffers buffers of the engine's own on memory shared with the other API ({@link #importEngineBuffer})
		 */
		public void signal(Texture first, Texture second, Collection<GpuBuffer> buffers) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, ids(buffers, stack), stack.ints(first.texture, second.texture),
					stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT, EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
			flush();
		}

		/**
		 * Holds OpenGL's later use of the textures and of the buffers until the other API has signalled that it is done
		 * with them.
		 *
		 * @param buffers buffers of the engine's own on memory shared with the other API ({@link #importEngineBuffer})
		 */
		public void waitFor(Collection<GpuBuffer> buffers, Texture... textures) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glWaitSemaphoreEXT(semaphore, ids(buffers, stack), rawIds(textures, stack), generalLayouts(textures.length, stack));
			}
		}

		/**
		 * Tells the other API that OpenGL's work on the textures and on the buffers, as submitted so far, is done; and
		 * submits it.
		 *
		 * @param buffers buffers of the engine's own on memory shared with the other API ({@link #importEngineBuffer})
		 */
		public void signal(Collection<GpuBuffer> buffers, Texture... textures) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, ids(buffers, stack), rawIds(textures, stack), generalLayouts(textures.length, stack));
			}
			flush();
		}

		/**
		 * Holds OpenGL's later use of these textures until the other API has signalled that it is done with them.
		 *
		 * @param textures textures of the engine's own on memory shared with the other API ({@link #importEngineTexture})
		 */
		public void waitForTextures(Collection<GpuTexture> textures) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glWaitSemaphoreEXT(semaphore, stack.mallocInt(0), textureIds(textures, stack), generalLayouts(textures.size(), stack));
			}
		}

		/**
		 * Tells the other API that OpenGL's work on these textures, as submitted so far, is done; and submits it.
		 *
		 * @param textures textures of the engine's own on memory shared with the other API ({@link #importEngineTexture})
		 */
		public void signalTextures(Collection<GpuTexture> textures) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, stack.mallocInt(0), textureIds(textures, stack), generalLayouts(textures.size(), stack));
			}
			flush();
		}

		private static IntBuffer textureIds(Collection<GpuTexture> textures, MemoryStack stack) {
			IntBuffer ids = stack.mallocInt(textures.size());
			for (GpuTexture texture : textures)
				ids.put(((Gl46Texture) texture).id());
			return ids.flip();
		}

		private static IntBuffer generalLayouts(int count, MemoryStack stack) {
			IntBuffer layouts = stack.mallocInt(count);
			for (int i = 0; i < count; i++)
				layouts.put(EXTSemaphore.GL_LAYOUT_GENERAL_EXT);
			return layouts.flip();
		}

		private static IntBuffer ids(Collection<GpuBuffer> buffers, MemoryStack stack) {
			IntBuffer ids = stack.mallocInt(buffers.size());
			for (GpuBuffer buffer : buffers)
				ids.put(((Gl46Buffer) buffer).id());
			return ids.flip();
		}

		/**
		 * Holds OpenGL's later use of these textures until the other API has signalled that it is done with them: the
		 * presenter's frame and everything frame generation reads with it, handed over together.
		 *
		 * @param textures textures on memory shared with the other API ({@link #importTexture}, {@link #importColourTexture})
		 */
		public void waitFor(Texture... textures) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glWaitSemaphoreEXT(semaphore, stack.mallocInt(0), rawIds(textures, stack), generalLayouts(textures.length, stack));
			}
		}

		/** Tells the other API that OpenGL's work on these textures, as submitted so far, is done; and submits it. */
		public void signal(Texture... textures) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, stack.mallocInt(0), rawIds(textures, stack), generalLayouts(textures.length, stack));
			}
			flush();
		}

		private static IntBuffer rawIds(Texture[] textures, MemoryStack stack) {
			IntBuffer ids = stack.mallocInt(textures.length);
			for (Texture texture : textures)
				ids.put(texture.texture);
			return ids.flip();
		}

		/**
		 * Tells the other API that OpenGL's work on the texture and on the buffers, as submitted so far, is done; and submits
		 * it.
		 *
		 * @param buffers buffers of the engine's own on memory shared with the other API ({@link #importEngineBuffer})
		 */
		public void signal(Texture texture, Collection<GpuBuffer> buffers) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, ids(buffers, stack), stack.ints(texture.texture), stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
			flush();
		}

		/**
		 * Holds OpenGL's later use of the texture and of the buffers until the other API has signalled that it is done with
		 * them.
		 */
		public void waitFor(Texture texture, Collection<GpuBuffer> buffers) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glWaitSemaphoreEXT(semaphore, ids(buffers, stack), stack.ints(texture.texture), stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
		}

		/** Tells the other API that OpenGL's work on the texture, as submitted so far, is done; and submits it. */
		public void signal(Texture texture) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, stack.mallocInt(0), stack.ints(texture.texture), stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
			flush();
		}

		@Override
		public void close() {
			if (semaphore != 0)
				EXTSemaphore.glDeleteSemaphoresEXT(semaphore);
			semaphore = 0;
		}
	}

	/**
	 * @param memoryHandle the Windows handle of memory exported by the other API, holding one image with an allocation
	 *                     of its own
	 * @param dedicated    whether the memory was allocated as dedicated to the image, as the exporter says
	 * @param depth        a 32-bit floating-point depth image; otherwise RGBA8
	 */
	public static Texture importTexture(long memoryHandle, long memoryBytes, boolean dedicated, int width, int height, boolean depth) {
		int memory = importMemory(memoryHandle, memoryBytes, dedicated);
		int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		EXTMemoryObject.glTextureStorageMem2DEXT(texture, 1, depth ? GL30.GL_DEPTH_COMPONENT32F : GL11.GL_RGBA8, width, height, memory, 0);
		return new Texture(memory, texture, depth);
	}

	/**
	 * A colour texture of any format on another API's memory.
	 *
	 * @param dedicated      whether the memory was allocated as dedicated to the image, as the exporter says
	 * @param internalFormat the OpenGL format that is the same as the format the other API made the image in (GL_R32F, say)
	 */
	public static Texture importColourTexture(long memoryHandle, long memoryBytes, boolean dedicated, int width, int height, int internalFormat) {
		int memory = importMemory(memoryHandle, memoryBytes, dedicated);
		int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		EXTMemoryObject.glTextureStorageMem2DEXT(texture, 1, internalFormat, width, height, memory, 0);
		return new Texture(memory, texture, false);
	}

	/** As {@link #importColourTexture(long, long, boolean, int, int, int)}, in one of the engine's colour formats. */
	public static Texture importColourTexture(long memoryHandle, long memoryBytes, boolean dedicated, int width, int height, TextureFormat format) {
		return importColourTexture(memoryHandle, memoryBytes, dedicated, width, height, Gl46Formats.internalFormat(format));
	}

	/**
	 * For development (VK8: gfx.vk.SharingLeakCheck): a texture on imported memory made and deleted one of a few ways.
	 * "memfirst": the memory object deleted before the texture; "tiling": the texture told it is optimally tiled before its
	 * storage is given; otherwise as importColourTexture and Texture.close do it.
	 */
	public static void importAndDeleteTexture(long memoryHandle, long memoryBytes, boolean dedicated, int width, int height, int internalFormat, String variant) {
		int memory = importMemory(memoryHandle, memoryBytes, dedicated);
		int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		if (variant.equals("tiling"))
			GL45.glTextureParameteri(texture, EXTMemoryObject.GL_TEXTURE_TILING_EXT, EXTMemoryObject.GL_OPTIMAL_TILING_EXT);
		EXTMemoryObject.glTextureStorageMem2DEXT(texture, 1, internalFormat, width, height, memory, 0);
		if (variant.equals("memfirst")) {
			EXTMemoryObject.glDeleteMemoryObjectsEXT(memory);
			GL11.glDeleteTextures(texture);
		} else {
			GL11.glDeleteTextures(texture);
			EXTMemoryObject.glDeleteMemoryObjectsEXT(memory);
		}
	}

	/** For development (VK8: gfx.vk.SharingLeakCheck): imports memory as a memory object and deletes it, with nothing on it. */
	public static void importAndDeleteMemory(long memoryHandle, long memoryBytes, boolean dedicated) {
		EXTMemoryObject.glDeleteMemoryObjectsEXT(importMemory(memoryHandle, memoryBytes, dedicated));
	}

	/** @param memoryHandle the Windows handle of memory exported by the other API, holding one buffer */
	public static Buffer importBuffer(long memoryHandle, long memoryBytes, long sizeBytes) {
		// (the exporter gives each shared buffer an allocation of its own)
		int memory = importMemory(memoryHandle, memoryBytes, true);
		int buffer = GL45.glCreateBuffers();
		EXTMemoryObject.glNamedBufferStorageMemEXT(buffer, sizeBytes, memory, 0);
		return new Buffer(memory, buffer);
	}

	/**
	 * A buffer on memory another API allocated, made one of the engine's own buffers: the device draws from it and copies
	 * into and out of it as from any other, and it is charged to the device's memory budget. Closing it deletes the
	 * OpenGL buffer and its memory object and then runs {@code released}: the other API may free the memory once the GPU
	 * has finished what was asked of it before then.
	 *
	 * @param device       the engine's device, which must be this package's
	 * @param memoryHandle the Windows handle of memory exported by the other API, holding one buffer with an allocation of
	 *                     its own
	 */
	public static GpuBuffer importEngineBuffer(GfxDevice device, String label, long memoryHandle, long memoryBytes, long sizeBytes, MemoryCategory category,
		Runnable released) {
		if (!(device instanceof Gl46Device gl))
			throw new IllegalArgumentException("not an OpenGL device: " + device);
		int memory = importMemory(memoryHandle, memoryBytes, true);
		int buffer = GL45.glCreateBuffers();
		EXTMemoryObject.glNamedBufferStorageMemEXT(buffer, sizeBytes, memory, 0);
		gl.budget().onAllocate(category, sizeBytes);
		return new Gl46Buffer(buffer, new BufferDesc(label, sizeBytes, BufferUsage.GPU_ONLY, category), null, gl.budget(), () -> {
			EXTMemoryObject.glDeleteMemoryObjectsEXT(memory);
			released.run();
		});
	}

	/**
	 * A texture on memory another API allocated, made one of the engine's own textures: the device samples it, binds it
	 * as an image and attaches it as it does any other, and it is charged to the device's memory budget. Closing it
	 * deletes the OpenGL texture and its memory object and then runs {@code released}: the other API may free the memory
	 * once the GPU has finished what was asked of it before then.
	 *
	 * @param device       the engine's device, which must be this package's
	 * @param desc         what the other API made the image as: its size, the format that is the same bits as the other
	 *                     API's, and one mip level
	 * @param memoryHandle the Windows handle of memory exported by the other API, holding one image
	 * @param dedicated    whether the memory was allocated as dedicated to the image, as the exporter says
	 */
	public static GpuTexture importEngineTexture(GfxDevice device, TextureDesc desc, long memoryHandle, long memoryBytes, boolean dedicated, Runnable released) {
		if (!(device instanceof Gl46Device gl))
			throw new IllegalArgumentException("not an OpenGL device: " + device);
		if (desc.mipLevels() != 1)
			throw new IllegalArgumentException(desc.label() + ": a texture on shared memory has one mip level");
		int memory = importMemory(memoryHandle, memoryBytes, dedicated);
		int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		EXTMemoryObject.glTextureStorageMem2DEXT(texture, 1, Gl46Formats.internalFormat(desc.format()), desc.width(), desc.height(), memory, 0);
		gl.budget().onAllocate(desc.category(), desc.sizeBytes());
		return new Gl46Texture(texture, desc.label(), desc.width(), desc.height(), desc.format(), desc, gl.budget(), () -> {
			EXTMemoryObject.glDeleteMemoryObjectsEXT(memory);
			released.run();
		});
	}

	/** @param handle the Windows handle of a semaphore exported by the other API */
	public static Semaphore importSemaphore(long handle) {
		int semaphore = EXTSemaphore.glGenSemaphoresEXT();
		EXTSemaphoreWin32.glImportSemaphoreWin32HandleEXT(semaphore, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle);
		return new Semaphore(semaphore);
	}

	/**
	 * @param dedicated whether the exporter made the memory as an allocation dedicated to the one image or buffer in it.
	 *                  It must be said exactly as it is: told that an image's memory is dedicated when it is not, the
	 *                  driver lays the image's pixels out differently from the exporter, and each API then finds the
	 *                  other's picture cut into blocks and shuffled (seen on NVIDIA, driver 621.40)
	 */
	private static int importMemory(long handle, long bytes, boolean dedicated) {
		int memory = EXTMemoryObject.glCreateMemoryObjectsEXT();
		EXTMemoryObject.glMemoryObjectParameteriEXT(memory, EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, dedicated ? GL11.GL_TRUE : GL11.GL_FALSE);
		EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(memory, bytes, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle);
		return memory;
	}

	/**
	 * Sends OpenGL's queued work to the GPU, as each hand-over to the other API must for the other's wait to end. Timed as
	 * a wait of its own in the whole frame's ledger: the driver blocks here while its queue of work is full, which with the
	 * picture presented through Vulkan (no buffer swap of OpenGL's to hold the CPU back) is where the CPU waits for the GPU.
	 */
	private static void flush() {
		WholeFrame.enter(WholeFrame.WAIT_FLUSH);
		GL11.glFlush();
		WholeFrame.leave(WholeFrame.WAIT_FLUSH);
	}

	/**
	 * Sends the GPU what OpenGL has been given so far, as a hand-over's signal does, and timed as its flush is: before a
	 * wait for the other API asked for some way after the signal, so that the work given in between is a batch of its
	 * own and is not held with the wait (gfx.vk.TracedSun.awaitRays).
	 */
	public static void flushQueued() {
		flush();
	}

	/** Waits until the GPU has finished everything OpenGL has been asked to do. */
	public static void finish() {
		GL11.glFinish();
	}

	/** Discards OpenGL errors raised by whatever ran before. */
	public static void clearErrors() {
		for (int i = 0; i < 16 && GL11.glGetError() != GL11.GL_NO_ERROR; i++) {
			// not this class's errors
		}
	}

	/** An OpenGL error raised since the last check, as text, or null if there is none. */
	public static String pendingError() {
		int error = GL11.glGetError();
		return error == GL11.GL_NO_ERROR ? null : "0x" + Integer.toHexString(error);
	}
}
