package com.comedymonkey.aetheris.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.testing.FakeDevice;

class EngineControllerTest {
	/** A game with chosen mods installed, whose devices are fakes the test can break. */
	private static final class Host implements HostEnvironment {
		Set<String> mods = Set.of();
		final List<EngineMode> modeChanges = new ArrayList<>();
		final List<FakeDevice> devices = new ArrayList<>();
		/** Applied to each new device before the engine sees it. */
		java.util.function.Consumer<FakeDevice> setup = device -> {};
		boolean deviceCreationFails;
		List<String> problems = List.of();
		boolean snapshotFails;

		@Override
		public List<String> startProblems() {
			return problems;
		}

		@Override
		public boolean isModLoaded(String modId) {
			return mods.contains(modId);
		}

		@Override
		public GfxDevice createDevice(MemoryBudget budget, EngineSettings settings) {
			if (deviceCreationFails)
				throw new IllegalStateException("no graphics context");
			FakeDevice device = new FakeDevice(budget);
			setup.accept(device);
			devices.add(device);
			return device;
		}

		@Override
		public List<String> describeTracingDevice(GfxDevice device) {
			return List.of("Vulkan: not available (test)");
		}

		@Override
		public com.comedymonkey.aetheris.terrain.TerrainStreamer.Source terrainSource() {
			return new com.comedymonkey.aetheris.terrain.TerrainStreamer.Source() {
				@Override
				public Snapshot snapshot(long section) {
					if (snapshotFails)
						throw new IllegalStateException("the world is not there");
					return Snapshot.EMPTY;
				}

			};
		}

		@Override
		public com.comedymonkey.aetheris.shader.GlslPreprocessor.SourceLoader shaderSource() {
			return path -> java.util.Optional.of("#version 460 core\nvoid main() {}\n");
		}

		@Override
		public MainTarget mainTarget() {
			return new MainTarget(320, 240, 7);
		}

		@Override
		public void onModeChanged(EngineMode mode) {
			modeChanges.add(mode);
		}
	}

	private EngineSettings settings = new EngineSettings(true, 0, false);

	private EngineController controller(Host host) {
		return new EngineController(host, () -> settings);
	}

	@Test
	void switchesOnWhenEnabledAndOffAgainLeavingNothingBehind() {
		Host host = new Host();
		EngineController controller = controller(host);
		assertFalse(controller.isActive(), "nothing happens until a frame starts");

		controller.frameStart(1_000_000);
		assertTrue(controller.isActive());
		assertEquals(EngineMode.AETHERIS, controller.mode());
		assertEquals(List.of(EngineMode.AETHERIS), host.modeChanges);
		Engine engine = controller.engine();
		assertNotNull(engine);
		assertEquals(8L << 30, engine.budget().totalLimit(), "half of the fake card's 16 GB");
		long held = engine.budget().totalUsed();
		assertTrue(held >= 64L << 20 && held < 66L << 20, "the terrain upload buffer and the renderer's small buffers are held, and the self-checks freed what they made: " + held);

		controller.levelStart();
		controller.levelEnd();
		controller.frameEnd();
		controller.frameStart(17_000_000);
		assertEquals(16.0, engine.frameTimes().percentileMillis(0.5), 1e-9);

		settings = new EngineSettings(false, 0, false);
		controller.frameStart(33_000_000);
		assertFalse(controller.isActive());
		assertNull(controller.engine());
		assertEquals(EngineMode.VANILLA, controller.mode());
		assertEquals(List.of(EngineMode.AETHERIS, EngineMode.VANILLA), host.modeChanges);
		assertTrue(host.devices.get(0).closed);
		assertTrue(engine.budget().isEmpty());
	}

	@Test
	void staysOffBesideAModThatReplacesTheRenderer() {
		// (Distant Horizons since review TD1: far terrain is the engine's own, and the two would both be drawn)
		for (String mod : List.of("sodium", "embeddium", "iris", "oculus", "optifine", "distanthorizons")) {
			Host host = new Host();
			host.mods = Set.of(mod, "create");
			EngineController controller = controller(host);
			controller.frameStart(1);
			assertFalse(controller.isActive(), mod);
			assertTrue(host.devices.isEmpty(), "it never touches the graphics device");
			assertEquals(1, controller.blockers().size());
			assertEquals(ActivationBlocker.Kind.INCOMPATIBLE_MOD, controller.blockers().get(0).kind());
		}
		Host host = new Host();
		host.mods = Set.of("create", "veil", "sable", "flywheel");
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertTrue(controller.isActive(), "the mods it is built to work with don't block it");
	}

	/** A device for OpenGL 4.1 is asked only for what such a device needs, and is given no compute self-check. */
	@Test
	void aDeviceForOpenGl41IsNotAskedForWhat41Lacks() {
		Host host = new Host();
		host.setup = device -> {
			FakeDevice mac = FakeDevice.like41(new MemoryBudget(1L << 20));
			device.capabilities = mac.capabilities;
			device.profile = mac.profile;
		};
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertTrue(controller.isActive(), controller.blockers().toString());
		assertFalse(host.devices.get(0).beyond41.stream().anyMatch(asked -> asked.contains("selfcheck/")), host.devices.get(0).beyond41.toString());

		// the same card under the device for 4.6 is refused, as before
		Host full = new Host();
		full.setup = device -> device.capabilities = FakeDevice.like41(new MemoryBudget(1L << 20)).capabilities;
		EngineController refused = controller(full);
		refused.frameStart(1);
		assertFalse(refused.isActive());
		assertEquals(ActivationBlocker.Kind.UNSUPPORTED_DEVICE, refused.blockers().get(0).kind());

		// and a 4.1 device still needs its timers and its texture size
		com.comedymonkey.aetheris.gfx.api.Capabilities small = new com.comedymonkey.aetheris.gfx.api.Capabilities("Fake 4.1", "Test", "Old Mac", "4.1", false,
			false, false, false, false, false, false, false, false, false, false, 4096, OptionalLong.empty());
		assertEquals(2, com.comedymonkey.aetheris.gfx.api.CapabilityRequirements
			.missing(small, com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41).size());
	}

	@Test
	void anUnsupportedDeviceBlocksItForGood() {
		Host host = new Host();
		host.setup = device -> device.capabilities = FakeDevice.capabilities(false, OptionalLong.empty());
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertFalse(controller.isActive());
		assertEquals(ActivationBlocker.Kind.UNSUPPORTED_DEVICE, controller.blockers().get(0).kind());
		assertTrue(controller.blockers().get(0).message().contains("compute shaders"), controller.blockers().get(0).message());
		assertTrue(host.devices.get(0).closed);

		// switching it off and on again doesn't try a device that can't work
		settings = new EngineSettings(false, 0, false);
		controller.frameStart(2);
		settings = new EngineSettings(true, 0, false);
		controller.frameStart(3);
		assertEquals(1, host.devices.size());
		assertTrue(host.modeChanges.isEmpty(), "the game was never told of a change that didn't happen");
	}

	@Test
	void aFailedSelfCheckKeepsVanillaAndSaysWhy() {
		Host broken = new Host();
		broken.setup = device -> device.brokenCompute = true;
		EngineController compute = controller(broken);
		compute.frameStart(1);
		assertFalse(compute.isActive());
		assertTrue(compute.blockers().get(0).message().contains("compute shaders"), compute.blockers().get(0).message());

		Host incomplete = new Host();
		incomplete.setup = device -> device.incompleteFramebuffers = true;
		EngineController depth = controller(incomplete);
		depth.frameStart(1);
		assertFalse(depth.isActive());
		assertTrue(depth.blockers().get(0).message().contains("sharing the game's depth buffer"), depth.blockers().get(0).message());

		Host colour = new Host();
		colour.setup = device -> device.importedFormat = TextureFormat.RGBA8;
		EngineController notDepth = controller(colour);
		notDepth.frameStart(1);
		assertFalse(notDepth.isActive());
		assertEquals(ActivationBlocker.Kind.ENGINE_ERROR, notDepth.blockers().get(0).kind());
	}

	/**
	 * A call the controller guards throws (here the world's own terrain source, while the frame begins): the engine is
	 * switched off with what it was doing as the reason, nothing reaches the game, and nothing made is left open.
	 */
	@Test
	void aGuardedCallThatThrowsSwitchesToVanillaAndLeavesNothingBehind() {
		Host host = new Host();
		host.snapshotFails = true;
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertTrue(controller.isActive());
		controller.engine().terrain().markDirty(1);
		controller.frameStart(2);
		assertFalse(controller.isActive());
		assertEquals(ActivationBlocker.Kind.ENGINE_ERROR, controller.blockers().get(0).kind());
		assertEquals("it failed while beginning the frame: the world is not there", controller.blockers().get(0).message());
		assertTrue(host.devices.get(0).closed);
		assertEquals(List.of(), host.devices.get(0).leaked(), "everything the engine made was closed");
	}

	/** A hook into the game that did not take: the engine stays off and says which, and no device is made. */
	@Test
	void aMissingHookKeepsVanillaAndSaysWhy() {
		Host host = new Host();
		host.problems = List.of("the game has changed what Aetheris hooks into (LevelRendererMixin)");
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertFalse(controller.isActive());
		assertEquals(ActivationBlocker.Kind.ENGINE_ERROR, controller.blockers().get(0).kind());
		assertTrue(controller.blockers().get(0).message().contains("LevelRendererMixin"), controller.blockers().get(0).message());
		assertTrue(host.devices.isEmpty());
	}

	@Test
	void aFailureIsRetriedOnlyAfterThePlayerSwitchesItOffAndOn() {
		Host host = new Host();
		host.deviceCreationFails = true;
		EngineController controller = controller(host);
		controller.frameStart(1);
		controller.frameStart(2);
		assertFalse(controller.isActive());
		assertEquals(1, controller.blockers().size(), "one failure, not one per frame");
		assertEquals(ActivationBlocker.Kind.ENGINE_ERROR, controller.blockers().get(0).kind());

		host.deviceCreationFails = false;
		controller.frameStart(3);
		assertFalse(controller.isActive(), "still off: it doesn't retry by itself");

		settings = new EngineSettings(false, 0, false);
		controller.frameStart(4);
		assertTrue(controller.blockers().isEmpty());
		settings = new EngineSettings(true, 0, false);
		controller.frameStart(5);
		assertTrue(controller.isActive());
	}

	@Test
	void aFailureWhileRunningSwitchesToVanilla() {
		Host host = new Host();
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertTrue(controller.isActive());
		controller.fail("drawing terrain", new IllegalStateException("lost the plot\nsecond line"));
		assertFalse(controller.isActive());
		assertTrue(host.devices.get(0).closed);
		assertEquals(List.of(EngineMode.AETHERIS, EngineMode.VANILLA), host.modeChanges);
		assertEquals("it failed while drawing terrain: lost the plot", controller.blockers().get(0).message());
		// hooks called after the failure do nothing
		controller.levelStart();
		controller.levelEnd();
		controller.frameEnd();
	}

	@Test
	void aDeviceThatFailsAfterTheChecksIsClosed() {
		Host host = new Host();
		host.setup = device -> device.failTimers = true;
		EngineController controller = controller(host);
		controller.frameStart(1);
		assertFalse(controller.isActive());
		assertTrue(host.devices.get(0).closed);
	}

	@Test
	void theBudgetIsThePlayersOrHalfTheCardOrTheDefault() {
		assertEquals(4096L << 20, EngineController.budgetBytes(new EngineSettings(true, 4096, false), OptionalLong.of(32L << 30)));
		assertEquals(16L << 30, EngineController.budgetBytes(new EngineSettings(true, 0, false), OptionalLong.of(32L << 30)));
		assertEquals(EngineController.DEFAULT_BUDGET_BYTES, EngineController.budgetBytes(new EngineSettings(true, 0, false), OptionalLong.empty()));
	}

	@Test
	void theReportSaysWhatIsRunningOrWhyNot() {
		Host host = new Host();
		EngineController controller = controller(host);
		assertEquals(List.of("Aetheris: off (vanilla rendering)"), EngineReport.lines(controller, false));
		controller.frameStart(1);
		List<String> on = EngineReport.lines(controller, true);
		assertEquals("Aetheris: on", on.get(0));
		assertEquals("Fake Card, Fake 1.0", on.get(1));
		assertTrue(on.stream().anyMatch(line -> line.startsWith("engine video memory: 64 of 8192 MB")), on.toString());
		assertTrue(on.stream().anyMatch(line -> line.startsWith("terrain: 0 sections known")), on.toString());

		Host blocked = new Host();
		blocked.mods = Set.of("iris");
		List<String> off = EngineReport.lines(controller(blocked), true);
		assertEquals(2, off.size());
		assertTrue(off.get(1).contains("Iris is installed"), off.get(1));
	}
}
