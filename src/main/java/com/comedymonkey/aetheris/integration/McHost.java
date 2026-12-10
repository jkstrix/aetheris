package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.core.EngineMode;
import com.comedymonkey.aetheris.core.EngineSettings;
import com.comedymonkey.aetheris.core.HostEnvironment;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.gl46.Gl46Device;
import com.comedymonkey.aetheris.memory.MemoryBudget;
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
		if (Backend.GL41)
			return new com.comedymonkey.aetheris.gfx.gl41.Gl41Device(budget);
		Gl46Device device = new Gl46Device(budget, settings.gpuDebug());
		device.setHostStateRecord(McStateRecord.find());
		return device;
	}

	@Override
	public java.util.List<String> describeTracingDevice(GfxDevice device) {
		// Aetheris - OpenGL: Vulkan is not asked about at all, and nothing below is tried
		if (!AetherisConfig.vulkan())
			return java.util.List.of("Vulkan: not used (Aetheris - OpenGL)");
		com.comedymonkey.aetheris.gfx.vk.VulkanProbe.Report report = com.comedymonkey.aetheris.gfx.vk.VulkanProbe.run();
		java.util.List<String> lines = new java.util.ArrayList<>(report.lines());
		// what the driver says it offers is then tried for real
		if (report.available() && report.memorySharing()) {
			// (once a card and driver build: see CheckPass; the trace spike runs inside the check, so it forces it)
			java.nio.file.Path passFile = Minecraft.getInstance().gameDirectory.toPath().resolve(AetherisClient.MOD_ID).resolve("cross-api-check.txt");
			boolean forced = com.comedymonkey.aetheris.gfx.vk.CheckPass.forced() || Boolean.getBoolean("aetheris.devTraceSpike") || Boolean.getBoolean("aetheris.devOmmRepro");
			if (!forced && com.comedymonkey.aetheris.gfx.vk.CheckPass.passedBefore(passFile, report.checkKey()))
				lines.add("sharing with Vulkan: passed before on this card and driver, not run again (-Daetheris.crossApiCheck=always runs it)");
			else {
				java.util.List<String> check = CrossApiCheck.run(device);
				lines.addAll(check);
				if (com.comedymonkey.aetheris.gfx.vk.CheckPass.passed(check)) {
					try {
						com.comedymonkey.aetheris.gfx.vk.CheckPass.record(passFile, report.checkKey());
					} catch (java.io.IOException e) {
						lines.add("sharing with Vulkan: the pass could not be recorded (" + e.getMessage() + "), so the check runs again next time");
					}
				}
			}
			// presenting the finished picture through Vulkan, tried only when it is switched on (it shows on the window)
			if (PresentCheck.wanted())
				lines.addAll(PresentCheck.run());
			// DLSS is tried only when NVIDIA's library is in the game's folder already; nothing is downloaded here
			// (and only when asked for, -Daetheris.devDlssCheck=true: starting NVIDIA's library takes seconds)
			if (Boolean.getBoolean("aetheris.devDlssCheck") && com.comedymonkey.aetheris.dlss.DlssFiles.platformSupported())
				lines.addAll(DlssCheck.run(device, Minecraft.getInstance().gameDirectory.toPath(), ModList.get().getModContainerById(AetherisClient.MOD_ID)
					.map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown")));
			// DLSS Ray Reconstruction's self-test, the spike of work list item 10: only with -Daetheris.dlssRayReconstruction=true
			// (off by default; RayReconstructionCheck), and only with NVIDIA's nvngx_dlssd.dll in the game's folder already
			if (RayReconstructionCheck.wanted() && com.comedymonkey.aetheris.dlss.DlssFiles.platformSupported())
				lines.addAll(RayReconstructionCheck.run(device, Minecraft.getInstance().gameDirectory.toPath(), ModList.get().getModContainerById(AetherisClient.MOD_ID)
					.map(mod -> mod.getModInfo().getVersion().toString()).orElse("unknown")));
		}
		return lines;
	}

	@Override
	public com.comedymonkey.aetheris.terrain.TerrainStreamer.Source terrainSource() {
		return new com.comedymonkey.aetheris.integration.terrain.McTerrainSource();
	}

	/**
	 * Shader files are ordinary resources, read through the game's resource manager. They are read when the renderers are
	 * made, as the engine switches on, and nothing makes the programs again on a resource reload: a changed shader is
	 * seen after a restart of the game (review TD17). The Vulkan side's own shaders (shaders/vk) are not read through here
	 * at all but from the mod's jar, and the game uses the SPIR-V built from them (gfx.vk.ShippedSpirv).
	 */
	@Override
	public com.comedymonkey.aetheris.shader.GlslPreprocessor.SourceLoader shaderSource() {
		return path -> Minecraft.getInstance().getResourceManager()
			.getResource(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(AetherisClient.MOD_ID, "shaders/" + path))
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
		java.util.List<String> missing = com.comedymonkey.aetheris.mixin.AetherisMixinPlugin.missing();
		return missing.isEmpty() ? java.util.List.of()
			: java.util.List.of("this version of the game or another mod has changed what Aetheris hooks into (" + String.join(", ", missing) + ")");
	}

	@Override
	public MainTarget mainTarget() {
		RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
		return new MainTarget(main.width, main.height, main.getDepthTextureId());
	}

	/**
	 * The game rebuilds its chunks when the renderer changes hands, as it does for a video settings change, so each
	 * renderer starts from a clean state; the player is told which is now in use, and which of Aetheris's two modes.
	 */
	@Override
	public void onModeChanged(EngineMode mode) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != null)
			mc.levelRenderer.allChanged();
		if (mode == EngineMode.AETHERIS) {
			modeTold = AetherisConfig.vulkan();
			tell(mc, modeTold ? "aetheris.toast.vulkan" : "aetheris.toast.openGl");
		} else {
			modeTold = null;
			tell(mc, "aetheris.toast.off");
		}
	}

	/** Which of Aetheris's modes the player was last told is drawing: true Aetheris - Vulkan, false Aetheris - OpenGL, null neither. */
	private static Boolean modeTold;

	/**
	 * Called each frame Aetheris draws, with whether it is Aetheris - Vulkan: a change from one of its modes to the other
	 * is told as its being switched on and off is (onModeChanged), which a change of the setting alone does not pass through.
	 */
	static void modeDrawing(boolean vulkan) {
		if (modeTold != null && modeTold == vulkan)
			return;
		modeTold = vulkan;
		tell(Minecraft.getInstance(), vulkan ? "aetheris.toast.vulkan" : "aetheris.toast.openGl");
	}

	private static void tell(Minecraft mc, String key) {
		SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION, Component.translatable("aetheris.toast.title"),
			Component.translatable(key));
	}
}
