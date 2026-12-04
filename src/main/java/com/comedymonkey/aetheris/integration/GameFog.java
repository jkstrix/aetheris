package com.comedymonkey.aetheris.integration;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.terrain.NetherAtmosphere;
import com.comedymonkey.aetheris.terrain.SkyModel;
import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.DimensionSpecialEffects;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.material.FogType;
import net.neoforged.neoforge.client.event.ViewportEvent;

/**
 * The game's fog while the engine draws: how far it reaches, and its colour. Taken out of AetherisClient (review TD12),
 * which registers the two listeners. It keeps nothing of its own. Render thread only.
 */
final class GameFog {
	/** The game's own fog colour this frame, where the Nether's far colour took its place; null otherwise. */
	private static float[] netherGameColour;

	private GameFog() {}

	/** The game's own fog colour this frame, where the Nether's far colour took its place (for lava, terrain.NetherAtmosphere); null otherwise. */
	static float[] netherGameColour() {
		return netherGameColour;
	}

	/**
	 * While the engine draws far terrain the game's fog stands back to where far terrain ends; left where it is, at the
	 * render distance, it would hide all of it. Only the ordinary fog of distance in the open air is moved: fog in water
	 * or lava, or from blindness or darkness, ends much nearer and is left alone.
	 */
	static void distance(ViewportEvent.RenderFog event) {
		Minecraft mc = Minecraft.getInstance();
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		// Under water the game's fog is put out of sight altogether while the engine lights the world: the water's own
		// colouring of what is seen through it is the engine's (shaders/lib/look.glsl, lookWater), on the terrain and on
		// the creatures alike. Left in, the game's fog painted every squid and fish one flat blue in water that was no
		// longer that blue (the owner: "we should really get rid of the blue on the things, it looks dumb").
		if (engine != null && controller.drawsTerrain() && mc.level != null && AetherisConfig.ENGINE_LIGHTING.get() && event.getType() == FogType.WATER) {
			event.setNearPlaneDistance(4096);
			event.setFarPlaneDistance(8192);
			event.setCanceled(true);
			return;
		}
		if (engine == null || !controller.drawsTerrain() || mc.level == null || !engine.terrainRenderer().drawsFarTerrain()
			|| event.getMode() != FogRenderer.FogMode.FOG_TERRAIN || event.getType() != FogType.NONE
			|| event.getFarPlaneDistance() < mc.options.getEffectiveRenderDistance() * 16 * 0.9f)
			return;
		float reach = engine.terrainRenderer().farReachBlocks();
		// the air's haze gathers gently over the whole distance (the engine's own, sky/volumetric.frag); the fog that takes
		// the end of the world into the sky's colour keeps to the last third of it, and is complete just before far terrain
		// thins out against the sky (far/terrain.frag)
		event.setNearPlaneDistance(reach * 0.62f);
		event.setFarPlaneDistance(reach * 0.97f);
		event.setCanceled(true);
	}

	/**
	 * The fog colour the game is about to use. While the engine draws the sky, fog is the colour of that sky's horizon in
	 * the direction looked in, so that terrain, and what the game and other mods draw with the game's fog, fade into the
	 * sky that is actually there. Left alone under water, in lava and the like, where the game's colour is the fluid's.
	 */
	static void colour(ViewportEvent.ComputeFogColor event) {
		Minecraft mc = Minecraft.getInstance();
		EngineController controller = AetherisClient.controller();
		netherGameColour = null;
		// In the Nether with its atmosphere (work list O4, N3), the fog's look is replaced and its reach kept (decision 3): its
		// colour is the Nether's far colour, tinted by the biome's own (decision 1), and the game's own is kept for lava, which
		// is fogged with it as it always was (terrain.NetherAtmosphere). Left alone in lava, in powder snow, blind or in the dark.
		if (controller != null && controller.drawsTerrain() && mc.level != null && mc.player != null && NetherAtmosphere.AIR && NetherLook.on(mc)
			&& event.getCamera().getFluidInCamera() == FogType.NONE && !mc.player.hasEffect(MobEffects.BLINDNESS) && !mc.player.hasEffect(MobEffects.DARKNESS)) {
			netherGameColour = new float[] {event.getRed(), event.getGreen(), event.getBlue()};
			float[] far = NetherAtmosphere.farColour(event.getRed(), event.getGreen(), event.getBlue());
			event.setRed(far[0]);
			event.setGreen(far[1]);
			event.setBlue(far[2]);
			return;
		}
		if (controller == null || !controller.drawsTerrain() || mc.level == null || !AetherisConfig.SKY.get() || !AetherisConfig.ENGINE_LIGHTING.get()
			|| mc.level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL || event.getCamera().getFluidInCamera() != FogType.NONE)
			return;
		float partial = (float) event.getPartialTick();
		float[] sun = SkyLight.sun(mc.level, partial);
		org.joml.Vector3f look = event.getCamera().getLookVector();
		// (with automatic exposure's change, which is exactly 1 while it is off)
		float[] colour = SkyModel.horizon(sun[0], sun[1], sun[2], look.x, look.z, TerrainRenderer.exposure(AetherisClient.daylight(mc, partial)) * AutoExposure.gain());
		event.setRed(colour[0]);
		event.setGreen(colour[1]);
		event.setBlue(colour[2]);
	}
}
