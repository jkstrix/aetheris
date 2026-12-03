package com.comedymonkey.aetheris.mesh;

import java.lang.ref.Cleaner;
import java.nio.ByteBuffer;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

import org.lwjgl.system.MemoryUtil;

/**
 * The memory finished meshes are handed over in, on the CPU (review TR11). Each was a fresh
 * {@code ByteBuffer.allocateDirect}, whose native memory comes back only when the collector gets to the buffer: while a
 * long view distance loads, a gigabyte or more passed through the collector's hands that way. These are taken from
 * LWJGL's allocator instead, and given back with {@link #free} the moment the mesh is uploaded (terrain.TerrainStreamer);
 * a buffer nobody frees is given back when the collector finds it unreachable, as before, so a path that keeps a mesh
 * (blended quads kept for sorting, moving structures) needs nothing of its own.
 * <p>
 * A buffer must not be used after {@link #free}. Unlike {@code allocateDirect}, the memory is not zeroed: the mesher
 * writes every byte it hands over. Any thread.
 */
public final class MeshMemory {
	private static final Cleaner CLEANER = Cleaner.create();
	/** The buffers not yet given back, by address: what {@link #free} gives back early. */
	private static final ConcurrentHashMap<Long, Cleaner.Cleanable> LIVE = new ConcurrentHashMap<>();
	private static final AtomicLong BYTES = new AtomicLong();

	private MeshMemory() {}

	/** A buffer of {@code bytes} bytes in the platform's byte order, its contents undefined. */
	public static ByteBuffer allocate(int bytes) {
		ByteBuffer buffer = MemoryUtil.memAlloc(bytes);
		long address = MemoryUtil.memAddress0(buffer);
		BYTES.addAndGet(bytes);
		// (the action holds the address and size only, never the buffer, or the buffer could never become unreachable)
		LIVE.put(address, CLEANER.register(buffer, new Release(address, bytes)));
		return buffer;
	}

	/** Gives the buffer's memory back now. Null, or a buffer not made here or already given back, is ignored. */
	public static void free(ByteBuffer buffer) {
		if (buffer == null || !buffer.isDirect())
			return;
		Cleaner.Cleanable cleanable = LIVE.get(MemoryUtil.memAddress0(buffer));
		// (runs the release at most once, whoever asks first; the collector cannot run it meanwhile, the buffer being
		// reachable from here)
		if (cleanable != null)
			cleanable.clean();
	}

	/** Bytes of meshes on the CPU not yet given back. */
	public static long liveBytes() {
		return BYTES.get();
	}

	private record Release(long address, int bytes) implements Runnable {
		@Override
		public void run() {
			// taken out of the table before the memory is freed: once freed, the address can be handed out again at once,
			// and the new buffer's entry must not be taken out by this one
			LIVE.remove(address);
			BYTES.addAndGet(-bytes);
			MemoryUtil.nmemFree(address);
		}
	}
}
