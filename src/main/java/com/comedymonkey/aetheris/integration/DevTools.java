package com.comedymonkey.aetheris.integration;

import java.util.List;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.far.FarTileSource;
import com.comedymonkey.aetheris.far.render.DevFarSource;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Trace;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
import com.comedymonkey.aetheris.trace.TraceSpike;

/**
 * The dev tools' side of DevHooks, found by name by a dev run. Left out of the release jar with the tools it calls
 * (gradle/dev-only.txt), so that a release has its hooks and none of the tools.
 */
final class DevTools implements DevHooks {
	DevTools() {}

	@Override
	public void registerListeners() {
		if (DevScreenshots.devModButtonWanted())
			net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(DevScreenshots::devModButton);
		if (DevNewWorld.wanted())
			net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(DevNewWorld::screenOpened);
	}

	@Override
	public void frameStart() {
		Gl46Trace.frameStart();
	}

	@Override
	public void afterFrame(EngineController controller) {
		DevScreenshots.afterFrame(controller);
		DevRemote.afterFrame(controller);
	}

	@Override
	public boolean reportsWanted() {
		return Boolean.getBoolean("aetheris.devScreenshots") || DevRemote.ENABLED;
	}

	@Override
	public FarTileSource farSource() {
		// (-Daetheris.devFar=true)
		return DevFarSource.ENABLED ? new DevFarSource() : null;
	}

	@Override
	public List<String> traceSpike(VulkanDevice vulkan, int width, int height) {
		return TraceSpike.run(vulkan, width, height);
	}

	@Override
	public List<String> ommRepro(VulkanDevice vulkan) {
		return com.comedymonkey.aetheris.trace.OmmRepro.run(vulkan);
	}
}
