package com.comedymonkey.worldrender.core;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.memory.MemoryBudget;

/**
 * Decides, every frame, whether the engine or vanilla renders, and makes it so
 * (docs/architecture/00-rendering-architecture.md, sections 3 and 10).
 * <p>
 * The engine runs when the player has it switched on and nothing blocks it. Anything that goes wrong while it starts or
 * runs switches it off and is kept as the reason, so a failure costs the player the engine, never the game.
 * <p>
 * All methods are called on the render thread.
 */
public final class EngineController {
	private static final Logger LOGGER = LoggerFactory.getLogger("WorldRender");

	/** The memory budget before the device has said how much memory the card has, and when it never says. */
	static final long DEFAULT_BUDGET_BYTES = 2L << 30;
	/** The share of the card's memory the engine takes when the player hasn't set a budget. */
	static final double AUTO_BUDGET_SHARE = 0.5;

	private final HostEnvironment host;
	private final Supplier<EngineSettings> settings;
	/** Reasons that hold for this whole run of the game. */
	private final List<ActivationBlocker> permanentBlockers = new ArrayList<>();
	/** The engine failed; cleared when the player switches it off, so switching it on again tries again. */
	@Nullable
	private ActivationBlocker failure;
	@Nullable
	private Engine engine;
	private volatile boolean drawsTerrain;

	public EngineController(HostEnvironment host, Supplier<EngineSettings> settings) {
		this.host = host;
		this.settings = settings;
		permanentBlockers.addAll(IncompatibleMods.find(host::isModLoaded));
		for (ActivationBlocker blocker : permanentBlockers)
			LOGGER.warn("WorldRender will stay off: {}", blocker.message());
	}

	/** Whether the engine is rendering. Every hook into the game asks this first and does nothing when it is false. */
	public boolean isActive() {
		return engine != null;
	}

	public EngineMode mode() {
		return engine != null ? EngineMode.WORLDRENDER : EngineMode.VANILLA;
	}

	/** The running engine, or null in vanilla mode. */
	@Nullable
	public Engine engine() {
		return engine;
	}

	/** Why the engine is not running although the player has it switched on. Empty when nothing is in the way. */
	public List<ActivationBlocker> blockers() {
		List<ActivationBlocker> all = new ArrayList<>(permanentBlockers);
		if (failure != null)
			all.add(failure);
		return all;
	}

	/** A frame starts: switch the engine on or off if that is due, then let it begin its frame. */
	public void frameStart(long nowNanos) {
		EngineSettings current = settings.get();
		if (!current.enabled())
			failure = null;
		boolean wanted = current.enabled() && permanentBlockers.isEmpty() && failure == null;
		if (wanted && engine == null)
			activate(current);
		else if (!wanted && engine != null)
			deactivate();
		if (engine != null)
			guarded("beginning the frame", () -> engine.beginFrame(nowNanos));
	}

	public void frameEnd() {
		if (engine != null)
			guarded("ending the frame", () -> engine.endFrame());
	}

	/** The game starts drawing the world. */
	public void levelStart() {
		if (engine != null)
			guarded("starting the level pass", () -> engine.beginLevel());
	}

	/** The game has drawn the world. */
	public void levelEnd() {
		if (engine != null)
			guarded("ending the level pass", () -> engine.endLevel());
	}

	/**
	 * Whether the engine is drawing the world's terrain, so the game must not. Read from the game's chunk-building
	 * threads as well as the render thread.
	 */
	public boolean drawsTerrain() {
		return drawsTerrain;
	}

	/** Draws one pass of the terrain into the frame's current target. */
	public void drawTerrain(com.comedymonkey.worldrender.terrain.TerrainRenderer.Pass pass,
		com.comedymonkey.worldrender.terrain.TerrainRenderer.View view) {
		if (engine != null)
			guarded("drawing terrain", () -> engine.drawTerrain(pass, view));
	}

	/** Switches the engine off because something went wrong, keeping the reason. */
	public void fail(String doing, Throwable error) {
		LOGGER.error("WorldRender failed while {} and has switched to vanilla rendering", doing, error);
		failure = new ActivationBlocker(ActivationBlocker.Kind.ENGINE_ERROR, "it failed while " + doing + ": " + describe(error));
		if (engine != null)
			deactivate();
	}

	private void guarded(String doing, Runnable work) {
		try {
			work.run();
		} catch (RuntimeException | Error e) {
			fail(doing, e);
		}
	}

	private void activate(EngineSettings current) {
		MemoryBudget budget = new MemoryBudget(DEFAULT_BUDGET_BYTES);
		GfxDevice device = null;
		try {
			java.util.List<String> problems = host.startProblems();
			if (!problems.isEmpty())
				throw new EngineException(ActivationBlocker.Kind.ENGINE_ERROR, String.join("; ", problems));
			device = host.createDevice(budget, current);
			budget.resize(budgetBytes(current, device.capabilities().totalVideoMemoryBytes()));
			SelfChecks.run(device, host);
			if (!budget.isEmpty())
				throw new EngineException(ActivationBlocker.Kind.ENGINE_ERROR, "the self-checks left GPU memory allocated");
			java.util.List<String> tracing = host.describeTracingDevice();
			engine = new Engine(device, budget, tracing, host.terrainSource(), host.shaderSource());
			tracing.forEach(LOGGER::info);
			LOGGER.info("OpenGL can import another API's memory: {}", device.capabilities().crossApiSharing() ? "yes" : "no");
		} catch (RuntimeException | Error e) {
			if (device != null)
				device.close();
			if (e instanceof EngineException known && known.kind() == ActivationBlocker.Kind.UNSUPPORTED_DEVICE) {
				LOGGER.warn("WorldRender will stay off: {}", known.getMessage());
				permanentBlockers.add(new ActivationBlocker(known.kind(), known.getMessage()));
			} else {
				LOGGER.error("WorldRender could not start and has stayed on vanilla rendering", e);
				failure = new ActivationBlocker(ActivationBlocker.Kind.ENGINE_ERROR, "it could not start: " + describe(e));
			}
			return;
		}
		drawsTerrain = true;
		LOGGER.info("WorldRender is on: {} ({}), {} MB budget", device.capabilities().renderer(), device.capabilities().api(),
			budget.totalLimit() >> 20);
		host.onModeChanged(EngineMode.WORLDRENDER);
	}

	private void deactivate() {
		Engine closing = engine;
		engine = null;
		drawsTerrain = false;
		try {
			closing.close();
			if (!closing.budget().isEmpty())
				LOGGER.error("WorldRender left GPU memory allocated when it switched off: {}", closing.budget().snapshot());
		} catch (RuntimeException | Error e) {
			LOGGER.error("WorldRender failed while switching off", e);
		}
		LOGGER.info("WorldRender is off: vanilla rendering");
		host.onModeChanged(EngineMode.VANILLA);
	}

	/** The player's budget if they set one; otherwise a share of the card's memory; otherwise the default. */
	static long budgetBytes(EngineSettings settings, OptionalLong cardBytes) {
		if (settings.vramBudgetMb() > 0)
			return (long) settings.vramBudgetMb() << 20;
		if (cardBytes.isPresent() && cardBytes.getAsLong() > 0)
			return (long) (cardBytes.getAsLong() * AUTO_BUDGET_SHARE);
		return DEFAULT_BUDGET_BYTES;
	}

	private static String describe(Throwable error) {
		String message = error.getMessage();
		String first = message == null ? "" : message.lines().findFirst().orElse("");
		return first.isEmpty() ? error.getClass().getSimpleName() : first;
	}
}
