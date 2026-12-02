package com.comedymonkey.aetheris.integration;

import org.lwjgl.glfw.GLFW;

import com.comedymonkey.aetheris.core.ActivationBlocker;
import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;
import com.mojang.blaze3d.platform.InputConstants;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;

/**
 * The mod's four keys: F10 switches the engine, F9 cycles the overlay, F8 the debug layer and F7 the engine's lighting.
 * Taken out of AetherisClient (review TD12), which registers them and asks for their presses each tick.
 */
final class KeyPresses {
	private static final KeyMapping TOGGLE_ENGINE = new KeyMapping("key.aetheris.toggle_engine", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F10, "key.categories.aetheris");
	private static final KeyMapping NEXT_LAYER = new KeyMapping("key.aetheris.next_layer", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F8, "key.categories.aetheris");
	private static final KeyMapping TOGGLE_LIGHTING = new KeyMapping("key.aetheris.toggle_lighting", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7, "key.categories.aetheris");
	private static final KeyMapping TOGGLE_OVERLAY = new KeyMapping("key.aetheris.toggle_overlay", KeyConflictContext.IN_GAME,
		InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, "key.categories.aetheris");

	private KeyPresses() {}

	static void register(RegisterKeyMappingsEvent event) {
		event.register(TOGGLE_ENGINE);
		event.register(TOGGLE_OVERLAY);
		event.register(NEXT_LAYER);
		event.register(TOGGLE_LIGHTING);
	}

	/** Acts on every press since the last tick, on the client's tick. */
	static void consume(EngineController controller) {
		while (TOGGLE_LIGHTING.consumeClick()) {
			boolean on = !AetherisConfig.ENGINE_LIGHTING.get();
			AetherisConfig.ENGINE_LIGHTING.set(on);
			AetherisConfig.SPEC.save();
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable(on ? "aetheris.lighting.engine" : "aetheris.lighting.vanilla"), false);
		}
		while (NEXT_LAYER.consumeClick()) {
			Engine engine = controller.engine();
			if (engine == null)
				continue;
			TerrainRenderer.DebugLayer layer = engine.terrainRenderer().debugLayer().next();
			engine.terrainRenderer().setDebugLayer(layer);
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("aetheris.layer", layer.description()), false);
		}
		while (TOGGLE_OVERLAY.consumeClick()) {
			String state = DebugOverlay.cycle();
			AetherisConfig.SPEC.save();
			Minecraft.getInstance().gui.setOverlayMessage(Component.translatable("aetheris.overlay", state), false);
		}
		while (TOGGLE_ENGINE.consumeClick()) {
			boolean on = !AetherisConfig.ENABLED.get();
			AetherisConfig.ENABLED.set(on);
			AetherisConfig.SPEC.save();
			// switching on with something in the way changes nothing the player can see, so say why
			if (on && !controller.blockers().isEmpty()) {
				ActivationBlocker blocker = controller.blockers().get(0);
				Minecraft mc = Minecraft.getInstance();
				SystemToast.addOrUpdate(mc.getToasts(), SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
					Component.translatable("aetheris.toast.title"), Component.translatable("aetheris.toast.blocked", blocker.message()));
			}
		}
	}
}
