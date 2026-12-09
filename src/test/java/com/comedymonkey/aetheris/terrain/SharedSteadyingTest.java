package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.GlslCompiling;

class SharedSteadyingTest {
	@AfterEach
	void off() {
		SharedSteadying.set(false);
		RawRays.set(false);
	}

	@Test
	void theSettingSwitchesItUnlessTheDevSwitchHoldsIt() {
		assertFalse(SharedSteadying.on(), "off until told");
		SharedSteadying.set(true);
		assertTrue(SharedSteadying.on());
		SharedSteadying.set(false);
		assertFalse(SharedSteadying.on());
		assertNull(SharedSteadying.held(null), "not given: the setting decides");
		assertEquals(Boolean.TRUE, SharedSteadying.held("true"));
		assertEquals(Boolean.FALSE, SharedSteadying.held("false"));
	}

	/** The labels of the programs a renderer builds as it is made, and closes them. */
	private static List<String> programsBuilt() throws Exception {
		return programsBuilt(true);
	}

	/** The same, for a renderer given a tracer or never given one. */
	private static List<String> programsBuilt(boolean tracer) throws Exception {
		List<String> labels = new ArrayList<>();
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
			if (method.getName().equals("createProgram"))
				labels.add(((ProgramDesc) arguments[0]).label());
			try {
				return method.invoke(fake, arguments);
			} catch (InvocationTargetException e) {
				throw e.getCause();
			}
		});
		TerrainStreamer streamer = new TerrainStreamer(device, section -> TerrainStreamer.Source.Snapshot.EMPTY);
		TerrainRenderer renderer = new TerrainRenderer(device, streamer, GlslCompiling.FILES);
		// (the rays' passes are made with the first tracer)
		if (tracer)
			renderer.setSunTracer(com.comedymonkey.aetheris.testing.IdleTracer.make());
		renderer.close();
		streamer.close();
		return labels;
	}

	@Test
	void aRendererNeverGivenATracerBuildsNoneOfTheRaysPasses() throws Exception {
		List<String> built = programsBuilt(false);
		assertFalse(built.isEmpty());
		assertFalse(built.stream().anyMatch(label -> label.startsWith("trace/")), built.toString());
		assertTrue(programsBuilt(true).stream().anyMatch(label -> label.startsWith("trace/")), "and with one, they are");
	}

	@Test
	void withTheSettingOnTheSharedPassesAreBuiltAndTheOldOnesAreNot() throws Exception {
		SharedSteadying.set(true);
		List<String> shared = programsBuilt();
		assertTrue(shared.contains("trace/steady sun"), shared.toString());
		assertTrue(shared.contains("trace/steady bounce"));
		assertTrue(shared.contains("trace/lamps, steadied on the shared steadying"));
		assertFalse(shared.contains("trace/lamps"), "the lamps' old pass is built only when it is wanted");
		SharedSteadying.set(false);
		List<String> separate = programsBuilt();
		assertTrue(separate.contains("trace/lamps"));
		assertFalse(separate.stream().anyMatch(label -> label.contains("steady")), separate.toString());
	}

	@Test
	void whileRayReconstructionDenoisesTheSeparatePassesAreUsedWhateverTheSetting() throws Exception {
		SharedSteadying.set(true);
		RawRays.set(true);
		List<String> built = programsBuilt();
		assertTrue(built.contains("trace/lamps"), built.toString());
		assertFalse(built.stream().anyMatch(label -> label.contains("steady")), "the separate passes, which pass the raw answers through");
	}
}
