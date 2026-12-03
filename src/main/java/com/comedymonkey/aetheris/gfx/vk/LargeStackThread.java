package com.comedymonkey.aetheris.gfx.vk;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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
 * thread-local is given a larger stack before the work runs. The private field is read by plain reflection, which
 * works because LWJGL is on the class path (or an automatic module) and so open to the mod; {@code sun.misc.Unsafe}'s
 * field access is kept only as a second try, since it is deprecated for removal and will warn and then throw on newer
 * Java. If both are refused, the work runs with the normal stack and fails as it would have, which the caller reports
 * as Vulkan being unavailable, and a warning names the cause so that the fall-back to OpenGL can be explained. Vulkan
 * objects are not tied to the thread that made them, so what the work creates is used from the render thread
 * afterwards.
 */
public final class LargeStackThread {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** Room for a few thousand extension entries. */
	private static final int STACK_BYTES = 4 << 20;

	private LargeStackThread() {}

	/** Runs {@code work} on a thread with a large scratch stack and returns what it returned, or throws what it threw. */
	public static <T> T call(Supplier<T> work) {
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
	private static void enlargeScratchStack() {
		try {
			// (MemoryStack's static fields hold nothing until the class is initialised, which using it once does)
			MemoryStack.stackGet();
			scratchStacks().set(MemoryStack.create(STACK_BYTES));
		} catch (ReflectiveOperationException | RuntimeException e) {
			// the work then runs with the stack LWJGL gave this thread, which fails on drivers that list many extensions
			LOGGER.warn("Aetheris could not give Vulkan's set-up thread a larger LWJGL scratch stack ({}): if Vulkan then fails with \"Out of stack space\", ray tracing, DLSS, frame generation and Vulkan presenting are off and the engine draws with OpenGL alone", e.toString());
		}
	}

	/**
	 * LWJGL's private thread-local of scratch stacks, read by plain reflection, or through {@code sun.misc.Unsafe} if
	 * the field cannot be made accessible. Package-private for its test.
	 */
	@SuppressWarnings("unchecked")
	static ThreadLocal<MemoryStack> scratchStacks() throws ReflectiveOperationException {
		Field tls = MemoryStack.class.getDeclaredField("TLS");
		try {
			tls.setAccessible(true);
			return (ThreadLocal<MemoryStack>) tls.get(null);
		} catch (IllegalAccessException | RuntimeException refused) {
			// (setAccessible throws InaccessibleObjectException, a RuntimeException, when LWJGL's package is not open)
			try {
				return throughUnsafe(tls);
			} catch (ReflectiveOperationException | RuntimeException alsoRefused) {
				alsoRefused.addSuppressed(refused);
				throw alsoRefused;
			}
		}
	}

	@SuppressWarnings({"unchecked", "deprecation", "removal"})
	private static ThreadLocal<MemoryStack> throughUnsafe(Field tls) throws ReflectiveOperationException {
		Field unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
		unsafeField.setAccessible(true);
		sun.misc.Unsafe unsafe = (sun.misc.Unsafe) unsafeField.get(null);
		return (ThreadLocal<MemoryStack>) unsafe.getObject(unsafe.staticFieldBase(tls), unsafe.staticFieldOffset(tls));
	}
}
