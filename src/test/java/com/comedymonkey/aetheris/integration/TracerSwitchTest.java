package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Proxy;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.terrain.SunTracer;

/**
 * Traced shadows switched on and off from the setting, frame after frame, with a machine that can trace, one that
 * cannot (no ray tracing on the card, no Vulkan at all), and one that can only some of the time.
 */
class TracerSwitchTest {
	private final TracerSwitch tracers = new TracerSwitch();
	private int made;

	/** A tracer that is nothing but itself. */
	private static SunTracer tracer() {
		return (SunTracer) Proxy.newProxyInstance(SunTracer.class.getClassLoader(), new Class<?>[] {SunTracer.class}, (proxy, method, arguments) -> null);
	}

	private final Supplier<SunTracer> works = () -> {
		made++;
		return tracer();
	};

	private Supplier<SunTracer> fails(Throwable why) {
		return () -> {
			made++;
			if (why instanceof RuntimeException e)
				throw e;
			throw (Error) why;
		};
	}

	@Test
	void switchedOnATracerIsMadeOnceAndKeptAndSwitchedOffItIsLetGo() {
		assertNull(tracers.next(false, null, works), "off: none");
		assertEquals(0, made);
		SunTracer one = tracers.next(true, null, works);
		assertEquals(1, made);
		assertSame(one, tracers.next(true, one, works), "kept, frame after frame");
		assertSame(one, tracers.next(true, one, works));
		assertEquals(1, made, "and not made again");
		assertNull(tracers.next(false, one, works), "off again: the renderer is to have none, and closes the one it had");
		SunTracer two = tracers.next(true, null, works);
		assertEquals(2, made, "on again: a new one");
		assertSame(two, tracers.next(true, two, works));
	}

	@Test
	void aMachineThatCannotTraceIsAskedOnceAndNotEveryFrameUntilSwitchedOffAndOn() {
		Supplier<SunTracer> cannot = fails(new IllegalStateException("the graphics card has no hardware ray tracing"));
		assertNull(tracers.next(true, null, cannot), "no tracer: the shadow maps are used");
		for (int frame = 0; frame < 10; frame++)
			assertNull(tracers.next(true, null, cannot));
		assertEquals(1, made, "it was tried once");

		tracers.next(false, null, cannot);
		assertNull(tracers.next(true, null, cannot));
		assertEquals(2, made, "switched off and on, it is tried again");
	}

	@Test
	void noVulkanAtAllIsTakenAsAMachineThatCannotTraceAndNotAsAFailureOfTheGame() {
		Supplier<SunTracer> noVulkan = fails(new UnsatisfiedLinkError("vulkan-1.dll"));
		assertNull(tracers.next(true, null, noVulkan));
		assertNull(tracers.next(true, null, noVulkan));
		assertEquals(1, made);
		Supplier<SunTracer> noBinding = fails(new NoClassDefFoundError("org/lwjgl/vulkan/VK10"));
		tracers.next(false, null, noBinding);
		assertNull(tracers.next(true, null, noBinding));
		assertEquals(2, made);
	}

	@Test
	void aTracerThatStartsAfterAnEarlierFailureIsKept() {
		assertNull(tracers.next(true, null, fails(new IllegalStateException("the driver refused"))));
		// (the player switches it off and on, having updated the driver)
		tracers.next(false, null, works);
		SunTracer one = tracers.next(true, null, works);
		assertSame(one, tracers.next(true, one, works));
	}
}
