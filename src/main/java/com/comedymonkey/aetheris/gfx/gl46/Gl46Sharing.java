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

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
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
			try (MemoryStack stack = MemoryStack.stackPush()) {
				ByteBuffer pixel = stack.malloc(4);
				// the game leaves pixel-pack state set after screenshots: read with the default alignment
				int alignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
				GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
				GL45.glGetTextureSubImage(texture, 0, 0, 0, 0, 1, 1, 1, depth ? GL11.GL_DEPTH_COMPONENT : GL11.GL_RGBA,
					depth ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, pixel);
				GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, alignment);
				return pixel.getInt(0);
			}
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
			GL11.glFlush();
		}

		private static IntBuffer ids(Collection<GpuBuffer> buffers, MemoryStack stack) {
			IntBuffer ids = stack.mallocInt(buffers.size());
			for (GpuBuffer buffer : buffers)
				ids.put(((Gl46Buffer) buffer).id());
			return ids.flip();
		}

		/** Tells the other API that OpenGL's work on the texture, as submitted so far, is done; and submits it. */
		public void signal(Texture texture) {
			try (MemoryStack stack = MemoryStack.stackPush()) {
				EXTSemaphore.glSignalSemaphoreEXT(semaphore, stack.mallocInt(0), stack.ints(texture.texture), stack.ints(EXTSemaphore.GL_LAYOUT_GENERAL_EXT));
			}
			GL11.glFlush();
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
	 * @param depth        a 32-bit floating-point depth image; otherwise RGBA8
	 */
	public static Texture importTexture(long memoryHandle, long memoryBytes, int width, int height, boolean depth) {
		int memory = importMemory(memoryHandle, memoryBytes);
		int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		EXTMemoryObject.glTextureStorageMem2DEXT(texture, 1, depth ? GL30.GL_DEPTH_COMPONENT32F : GL11.GL_RGBA8, width, height, memory, 0);
		return new Texture(memory, texture, depth);
	}

	/**
	 * A colour texture of any format on another API's memory.
	 *
	 * @param internalFormat the OpenGL format that is the same as the format the other API made the image in (GL_R32F, say)
	 */
	public static Texture importColourTexture(long memoryHandle, long memoryBytes, int width, int height, int internalFormat) {
		int memory = importMemory(memoryHandle, memoryBytes);
		int texture = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		EXTMemoryObject.glTextureStorageMem2DEXT(texture, 1, internalFormat, width, height, memory, 0);
		return new Texture(memory, texture, false);
	}

	/** @param memoryHandle the Windows handle of memory exported by the other API, holding one buffer */
	public static Buffer importBuffer(long memoryHandle, long memoryBytes, long sizeBytes) {
		int memory = importMemory(memoryHandle, memoryBytes);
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
		int memory = importMemory(memoryHandle, memoryBytes);
		int buffer = GL45.glCreateBuffers();
		EXTMemoryObject.glNamedBufferStorageMemEXT(buffer, sizeBytes, memory, 0);
		gl.budget().onAllocate(category, sizeBytes);
		return new Gl46Buffer(buffer, new BufferDesc(label, sizeBytes, BufferUsage.GPU_ONLY, category), null, gl.budget(), () -> {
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

	private static int importMemory(long handle, long bytes) {
		int memory = EXTMemoryObject.glCreateMemoryObjectsEXT();
		// the exporter gave each image and buffer an allocation of its own, and the importer must say so
		EXTMemoryObject.glMemoryObjectParameteriEXT(memory, EXTMemoryObject.GL_DEDICATED_MEMORY_OBJECT_EXT, GL11.GL_TRUE);
		EXTMemoryObjectWin32.glImportMemoryWin32HandleEXT(memory, bytes, EXTMemoryObjectWin32.GL_HANDLE_TYPE_OPAQUE_WIN32_EXT, handle);
		return memory;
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
