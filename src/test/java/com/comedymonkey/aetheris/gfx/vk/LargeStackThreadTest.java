package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

/** The helper thread's larger LWJGL scratch stack, reached by plain reflection rather than {@code sun.misc.Unsafe}. */
class LargeStackThreadTest {
	@Test
	void theScratchStacksAreReachedByReflection() throws ReflectiveOperationException {
		MemoryStack.stackGet();
		ThreadLocal<MemoryStack> stacks = LargeStackThread.scratchStacks();
		assertNotNull(stacks);
		assertEquals(MemoryStack.stackGet(), stacks.get(), "the thread-local LWJGL itself reads the stack from");
	}

	@Test
	void theWorkRunsWithTheLargerStack() {
		int size = LargeStackThread.call(() -> MemoryStack.stackGet().getSize());
		assertEquals(4 << 20, size);
		assertTrue(MemoryStack.stackGet().getSize() < size, "the caller's own stack is left as it was");
	}
}
