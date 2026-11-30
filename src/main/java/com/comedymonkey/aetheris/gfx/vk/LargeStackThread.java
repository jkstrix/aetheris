package com.comedymonkey.aetheris.gfx.vk;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.lwjgl.system.MemoryStack;

/**
 * Runs a piece of Vulkan set-up on its own short-lived thread that has a large LWJGL scratch stack.
 * <p>
 * Why: the Vulkan binding for the LWJGL that Minecraft 1.21.1 ships (3.3.3, and every 3.3.x) lists a card's extensions
 * into the calling thread's scratch stack while it constructs a {@code VkInstance}. That stack is 64 KB, each entry is
 * 260 bytes, and current NVIDIA drivers list more than 252 extensions, so the constructor fails with "Out of stack
 * space" (seen on an RTX 5090, driver 621.40). LWJGL 3.4 allocates that list elsewhere, but needs a newer LWJGL than
 * the game has. The stack's size is fixed when LWJGL first loads, long before any mod runs, and the only other way to
 * change it is a JVM argument the player would have to add.
 * <p>
 * How: LWJGL keeps each thread's scratch stack in a private thread-local. On the helper thread, and only there, that
 * thread-local is given a larger stack before the work runs. Reaching the private field needs {@code sun.misc.Unsafe};
 * if that is ever refused, the work runs with the normal stack and fails as it would have, which the caller reports
 * as Vulkan being unavailable. Vulkan objects are not tied to the thread that made them, so what the work creates is
 * used from the render thread afterwards.
 */
final class LargeStackThread {
	/** Room for a few thousand extension entries. */
	private static final int STACK_BYTES = 4 << 20;

	private LargeStackThread() {}

	/** Runs {@code work} on a thread with a large scratch stack and returns what it returned, or throws what it threw. */
	static <T> T call(Supplier<T> work) {
		AtomicReference<T> result = new AtomicReference<>();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		Thread thread = new Thread(() -> {
			try {
				enlargeScratchStack();
				result.set(work.get());
			} catch (Throwable t) {
				failure.set(t);
			}
		}, "Aetheris Vulkan set-up");
		thread.setDaemon(true);
		thread.start();
		try {
			thread.join();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("interrupted while setting up Vulkan", e);
		}
		Throwable thrown = failure.get();
		if (thrown instanceof RuntimeException runtime)
			throw runtime;
		if (thrown instanceof Error error)
			throw error;
		if (thrown != null)
			throw new IllegalStateException(thrown);
		return result.get();
	}

	/** Gives the current thread a larger LWJGL scratch stack; leaves it as it is if that can't be done. */
	@SuppressWarnings({"unchecked", "deprecation"})
	private static void enlargeScratchStack() {
		try {
			// (MemoryStack's static fields hold nothing until the class is initialised, which using it once does)
			MemoryStack.stackGet();
			Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
			unsafeField.setAccessible(true);
			sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
			Field tls = MemoryStack.class.getDeclaredField("TLS");
			ThreadLocal<MemoryStack> stacks = (ThreadLocal<MemoryStack>) unsafe.getObject(unsafe.staticFieldBase(tls), unsafe.staticFieldOffset(tls));
			stacks.set(MemoryStack.create(STACK_BYTES));
		} catch (ReflectiveOperationException | RuntimeException e) {
			// the work then runs with the stack LWJGL gave this thread
		}
	}
}
