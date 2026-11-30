package com.comedymonkey.aetheris.integration;

import java.util.IdentityHashMap;
import java.util.Map;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.mixin.CompositeRenderTypeAccessor;
import com.comedymonkey.aetheris.mixin.CompositeStateAccessor;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;

/**
 * What glows on a creature, marked as the game draws it, so that the engine's relighting (foreign/light.frag) leaves it
 * glowing and gives it to bloom, by day as by night.
 * <p>
 * The game draws glowing eyes (a spider's, an enderman's, a phantom's: the render type "eyes") as the creature's head
 * again, with a texture that is clear but for the eyes, added to the picture at full brightness; a breeze's eyes and a
 * warden's glowing parts ("entity_translucent_emissive") likewise, laid over. Neither takes the light texture, so neither
 * carries the mark the engine puts on what is drawn at full brightness (mixin.LightTextureMixin), and the relighting knew
 * them only by their being far brighter than the place's light could make them: in the dark. Where the place is bright
 * that tells nothing, and they were relit as any pixel of the creature and given no bloom: by day they did not glow (open
 * item RT13). The engine's own glow layers (GlowLayer: the drowned's eyes and mouth, a glow squid's bright parts) are drawn
 * as eyes too.
 * <p>
 * So while one of these is drawn, the alpha it leaves in the frame is made a mark, {@link #MARK} of 255: blending takes a
 * texel's alpha times a constant for the frame's alpha (the blend colour's alpha), and the frame's own alpha where the
 * texel is clear. What it adds to the colour is blended as the game blends it, so the picture is as the game's. The
 * relighting knows the mark wherever it is and leaves the pixel as drawn, glowing.
 * <p>
 * Only while the engine draws and relights entities (the frame's alpha is read only then); otherwise nothing changes.
 * Render thread only.
 */
public final class GlowMarks {
	/**
	 * The mark, of 255, left in the frame's alpha by what glows: under the 237 to 252 of the full-brightness mark
	 * (AetherisClient.FULL_BRIGHT_MARK), which foreign/light.frag reads from 237 up, so the two are told apart; a texel
	 * partly clear leaves something between this and the 255 under it, read as full brightness from 237 up.
	 */
	public static final int MARK = 230;

	/** How a render type that glows blends its colour, which is kept as the game has it. */
	enum Blend {
		/** Not marked. */
		NONE,
		/** Added (the game's additive transparency: glowing eyes). */
		ADDED,
		/** Laid over by its alpha (the game's translucent transparency: a breeze's eyes, a warden's glowing parts). */
		OVER
	}

	private static final Map<RenderType, Blend> KNOWN = new IdentityHashMap<>();
	private static RenderStateShard marked;
	private static boolean accessorsMissing;

	private GlowMarks() {}

	/**
	 * How a render type is marked, from its name and the name of the way it blends: the game's glowing kinds, each only
	 * with the blending the game gives it (a mod's render type of the same name blending otherwise is left alone).
	 */
	static Blend blend(String name, String transparency) {
		if ("eyes".equals(name) && "additive_transparency".equals(transparency))
			return Blend.ADDED;
		if ("entity_translucent_emissive".equals(name) && "translucent_transparency".equals(transparency))
			return Blend.OVER;
		return Blend.NONE;
	}

	/** From the mixin: a piece of render state has been set up; if it is a render type that glows, its alpha is marked. */
	public static void setUp(RenderStateShard shard) {
		if (!(shard instanceof RenderType type))
			return;
		Blend blend = blendOf(type);
		if (blend == Blend.NONE || !AetherisClient.drawsTerrain() || !AetherisConfig.RELIGHT_ENTITIES.get())
			return;
		GfxDevice device = device();
		if (device == null)
			return;
		// the colour as the game blends it; the alpha: the texel's times the constant, and the frame's where it is clear
		if (blend == Blend.ADDED)
			RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE, GlStateManager.SourceFactor.CONSTANT_ALPHA,
				GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
		else
			RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
				GlStateManager.SourceFactor.CONSTANT_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
		device.blendConstant(0, 0, 0, MARK / 255f);
		marked = type;
	}

	/** From the mixin: a piece of render state has been cleared; the blend colour goes back to nothing after a marked one. */
	public static void clear(RenderStateShard shard) {
		if (shard != marked)
			return;
		marked = null;
		// (its blending itself was put back by its own transparency, as after any of the game's)
		GfxDevice device = device();
		if (device != null)
			device.blendConstant(0, 0, 0, 0);
	}

	private static GfxDevice device() {
		EngineController controller = AetherisClient.controller();
		return controller == null || controller.engine() == null ? null : controller.engine().device();
	}

	private static Blend blendOf(RenderType type) {
		Blend known = KNOWN.get(type);
		if (known == null) {
			known = Blend.NONE;
			// (by name first: most render types are not of the glowing kinds, and are not looked into further)
			if (blend(type.name, "additive_transparency") != Blend.NONE || blend(type.name, "translucent_transparency") != Blend.NONE)
				known = blend(type.name, transparencyOf(type));
			// (a mod that makes a render type each time it draws would fill this without end)
			if (KNOWN.size() >= 4096)
				KNOWN.clear();
			KNOWN.put(type, known);
		}
		return known;
	}

	/** The name of the way a render type blends, or null where that cannot be found out. */
	private static String transparencyOf(RenderType type) {
		if (accessorsMissing)
			return null;
		try {
			if (!((Object) type instanceof CompositeRenderTypeAccessor composite))
				return null;
			RenderStateShard.TransparencyStateShard transparency = ((CompositeStateAccessor) (Object) composite.aetheris$state()).aetheris$transparencyState();
			return transparency == null ? null : transparency.name;
		} catch (RuntimeException | Error e) {
			// the accessors were not applied (see TextureLooks.textureOf): nothing is marked
			if (e instanceof VirtualMachineError serious)
				throw serious;
			accessorsMissing = true;
			return null;
		}
	}
}
