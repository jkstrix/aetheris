package com.comedymonkey.worldrender.integration;

import com.comedymonkey.worldrender.core.EngineMode;
import com.comedymonkey.worldrender.core.EngineSettings;
import com.comedymonkey.worldrender.core.HostEnvironment;
import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.gfx.gl46.Gl46Device;
import com.comedymonkey.worldrender.memory.MemoryBudget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;

/** Minecraft, as the engine's core sees it. */
public final class McHost implements HostEnvironment {
	@Override
	public boolean isModLoaded(String modId) {
		return ModList.get().isLoaded(modId);
	}

	@Override
	public GfxDevice createDevice(MemoryBudget budget, EngineSettings settings) {
		RenderSystem.assertOnRenderThread();
		Gl46Device device = new Gl46Device(budget, settings.gpuDebug());
		device.setHostStateRecord(McStateRecord.find());
		return device;
	}

	@Override
	public java.util.List<String> describeTracingDevice() {
		com.comedymonkey.worldrender.gfx.vk.VulkanProbe.Report report = com.comedymonkey.worldrender.gfx.vk.VulkanProbe.run();
		java.util.List<String> lines = new java.util.ArrayList<>(report.lines());
		// what the driver says it offers is then tried for real
		if (report.available() && report.memorySharing())
			lines.addAll(CrossApiCheck.run());
		return lines;
	}

	@Override
	public com.comedymonkey.worldrender.terrain.TerrainStreamer.Source terrainSource() {
		return new com.comedymonkey.worldrender.integration.terrain.McTerrainSource();
	}

	/** Shader files are ordinary resources, so a resource reload picks up changes to them. */
	@Override
	public com.comedymonkey.worldrender.shader.GlslPreprocessor.SourceLoader shaderSource() {
		return path -> Minecraft.getInstance().getResourceManager()
			.getResource(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(WorldRenderClient.MOD_ID, "shaders/" + path))
			.map(resource -> {
				try (java.io.InputStream in = resource.open()) {
					return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
				} catch (java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			});
	}

	/** The engine draws nothing right with one of its hooks into the game missing, so it does not start without them all. */
	@Override
	public java.util.List<String> startProblems() {
		java.util.List<String> missing = com.comedymonkey.worldrender.mixin.WorldRenderMixinPlugin.missing();
		return missing.isEmpty() ? java.util.List.of()
			: java.util.List.of("this version of the game or another mod has changed what WorldRender hooks into (" + String.join(", ", missing) + ")");
	}

	@Override
	public MainTarget mainTarget() {
		RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
		return new MainTarget(main.width, main.height, main.getDepthTextureId());
	}

	/**
	 * The game rebuilds its chunks when the renderer changes hands, as it does for a video settings change, so each
	 * renderer starts from a clean state; the player is told which is now in use.
	 */
	@Override
	public void onModeChanged(EngineMode mode) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null)
			mc.levelRenderer.allChanged();
		SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
			Component.translatable("worldrender.toast.title"),
			Component.translatable(mode == EngineMode.WORLDRENDER ? "worldrender.toast.on" : "worldrender.toast.off"));
	}
}
