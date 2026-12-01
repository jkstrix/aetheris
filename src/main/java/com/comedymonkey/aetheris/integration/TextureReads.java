package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Textures' texels turned into their means (TextureMeans) without the render thread waiting for the GPU or doing the
 * sums itself (TextureLooks). Texels the game keeps on the CPU (a DynamicTexture's image) are copied and summed on a
 * worker thread at once; the rest are copied by the GPU into a buffer the CPU can read, and summed on the worker once a
 * fence made after the copy has passed, asked a frame later and never waited for (as terrain.ShapeCapture reads what it
 * captures). The means are the same as reading the texture back there and then gave: the same texels, the same sums.
 * <p>
 * Knows nothing of the game: a texture is any key, its texels bytes. Render thread only, but for the worker.
 */
final class TextureReads {
	/** A texture's means, once read, and what the caller gave with it to know the texture by. */
	record Done(Object tag, TextureMeans means) {}

	/** One read under way: the buffer and fence of a copy by the GPU (none for texels from the CPU), and the sums' job once begun. */
	private static final class Read {
		final Object tag;
		final int width, height;
		GpuBuffer buffer;
		GpuFence fence;
		Future<TextureMeans> job;

		Read(Object tag, int width, int height) {
			this.tag = tag;
			this.width = width;
			this.height = height;
		}
	}

	private final Map<Object, Read> reads = new HashMap<>();
	/** Made when first wanted: one thread, as reads are few and come a couple a frame at most. */
	private ExecutorService worker;

	/** Whether a read of this texture is under way (begun, and not yet taken). */
	boolean reading(Object key) {
		return reads.containsKey(key);
	}

	/** How many reads are under way. */
	int size() {
		return reads.size();
	}

	/**
	 * Begins reading one level of a texture on the GPU, {@code width} by {@code height} texels: copied into a buffer of its
	 * own now, without waiting, and summed once the copy is known to be done ({@link #poll}).
	 *
	 * @param tag kept with the read and given back with its means
	 */
	void readGpu(Object key, Object tag, GfxDevice device, GpuTexture texture, int level, int width, int height) {
		Read read = new Read(tag, width, height);
		read.buffer = device.createBuffer(new BufferDesc("aetheris: a texture read for the ray tracer", (long) width * height * 4, BufferUsage.CPU_READ_PERSISTENT,
			MemoryCategory.STAGING));
		try {
			device.copyTextureToBuffer(texture, level, read.buffer, 0);
			read.fence = device.createFence();
		} catch (RuntimeException e) {
			read.buffer.close();
			throw e;
		}
		reads.put(key, read);
	}

	/**
	 * Begins summing a texture's texels that are on the CPU: {@code width} by {@code height} of them, as the game's
	 * NativeImage.getPixelsRGBA gives them (its memory, red, green, blue and alpha bytes, read as ints in the machine's own
	 * order, and written back here the same way), copied already by the caller so that the game may change its own.
	 */
	void readCpu(Object key, Object tag, int[] texels, int width, int height) {
		Read read = new Read(tag, width, height);
		read.job = worker().submit(() -> {
			ByteBuffer rgba = ByteBuffer.allocate(width * height * 4).order(ByteOrder.nativeOrder());
			rgba.asIntBuffer().put(texels, 0, width * height);
			return meansOf(rgba, width, height);
		});
		reads.put(key, read);
	}

	/** Once a frame: the sums begin for every copy by the GPU that is now known to be done. Never waits. */
	void poll() {
		for (Read read : reads.values()) {
			if (read.job != null || !read.fence.isSignaled())
				continue;
			read.fence.close();
			read.fence = null;
			// (the worker reads the buffer through its mapping; it is closed only once the job is done: take, forget)
			ByteBuffer mapped = read.buffer.mapped().duplicate();
			int width = read.width, height = read.height;
			read.job = worker().submit(() -> meansOf(mapped, width, height));
		}
	}

	/** A texture's means, if its read is done (and the read is then over); null while it is not. */
	Done take(Object key) {
		Read read = reads.get(key);
		if (read == null || read.job == null || !read.job.isDone())
			return null;
		reads.remove(key);
		TextureMeans means = result(read);
		release(read);
		return new Done(read.tag, means);
	}

	/** Every read that is done is over, and given with its texture's key and its means, in no particular order. */
	void takeDone(java.util.function.BiConsumer<Object, Done> each) {
		for (Iterator<Map.Entry<Object, Read>> it = reads.entrySet().iterator(); it.hasNext();) {
			Map.Entry<Object, Read> entry = it.next();
			Read read = entry.getValue();
			if (read.job == null || !read.job.isDone())
				continue;
			it.remove();
			TextureMeans means = result(read);
			release(read);
			each.accept(entry.getKey(), new Done(read.tag, means));
		}
	}

	/** Every read is given up (waiting for a sum under way to end, so that its buffer can be let go of). */
	void forget() {
		for (Iterator<Read> it = reads.values().iterator(); it.hasNext();) {
			Read read = it.next();
			it.remove();
			if (read.job != null)
				result(read);
			release(read);
		}
	}

	private static TextureMeans result(Read read) {
		try {
			return read.job.get();
		} catch (ExecutionException e) {
			org.slf4j.LoggerFactory.getLogger("Aetheris").warn("A texture's colours could not be read for the ray tracer; it is taken as grey", e.getCause());
			return TextureMeans.NONE;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return TextureMeans.NONE;
		}
	}

	private static void release(Read read) {
		if (read.fence != null)
			read.fence.close();
		if (read.buffer != null)
			read.buffer.close();
		read.fence = null;
		read.buffer = null;
	}

	private ExecutorService worker() {
		if (worker == null)
			worker = Executors.newSingleThreadExecutor(job -> {
				Thread thread = new Thread(job, "Aetheris Texture Reads");
				thread.setDaemon(true);
				thread.setPriority(Thread.NORM_PRIORITY - 1);
				return thread;
			});
		return worker;
	}

	/**
	 * The means of a texture's texels, red, green, blue and alpha bytes from the buffer's start. A texture with nothing in
	 * it at all was not read as it is (a level that is not there reads as nothing): it is taken as one that cannot be read,
	 * so that its quads are kept, grey, rather than all left out as holes.
	 */
	static TextureMeans meansOf(ByteBuffer rgba, int width, int height) {
		boolean anything = false;
		for (int at = 3; at < width * height * 4 && !anything; at += 4)
			anything = rgba.get(at) != 0;
		return anything ? TextureMeans.of(rgba, width, height) : TextureMeans.NONE;
	}
}
