package com.comedymonkey.aetheris.integration;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import com.comedymonkey.aetheris.mixin.CompositeRenderTypeAccessor;
import com.comedymonkey.aetheris.mixin.CompositeStateAccessor;
import com.comedymonkey.aetheris.mixin.RenderStateShardAccessor;
import com.comedymonkey.aetheris.mixin.TextureStateShardAccessor;

import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/**
 * Which render types are the game's font text, and of which page of glyphs: the render types a sign's text is drawn
 * with, which SignTexts lays out once and the engine then draws itself. The font draws a glowing sign's outline with
 * one kind ({@code text}: no polygon offset) and its letters with the other ({@code text_polygon_offset}); their
 * intensity twins (pages of one channel: TrueType fonts and the unicode fallback) are the same two kinds. Text drawn
 * through walls ({@code text_see_through}: name tags) and text backgrounds are not among them: signs do not use them.
 * <p>
 * A font's text is drawn with one render type of each kind for each page of its glyphs ({@code minecraft:default/0} and
 * so on), made by NeoForge's {@code NeoForgeRenderTypes} when {@code RenderType.text(page)} and the like are asked, and
 * kept, one object for each page. Pages are made as glyphs are first used, so the render types cannot be listed ahead of
 * time; a render type is known as one of them by its name and by being the very object that its maker gives for its own
 * texture. A render type merely named so (another mod's, of other state) is not. The game's own makers, still public and
 * of the same state, are recognised the same way.
 * <p>
 * The answer for each render type is kept. Render thread only.
 */
final class TextKinds {
	/**
	 * A render type of the font's text: its page of glyphs, whether that page has one channel, and whether it is the kind
	 * pulled forward by polygon offset (a sign's letters).
	 */
	record Glyphs(ResourceLocation page, boolean intensity, boolean over) {}

	/** What a render type is known as here: not the font's text. */
	private static final Glyphs NOT_TEXT = new Glyphs(ResourceLocation.withDefaultNamespace("not_text"), false, false);

	private final Function<RenderType, String> nameOf;
	private final Function<RenderType, Optional<ResourceLocation>> textureOf;
	private final Map<RenderType, Glyphs> known = new IdentityHashMap<>();

	/**
	 * @param nameOf    the name a render type was made with
	 * @param textureOf the texture a render type binds, empty where it binds none or is not of the game's usual kind
	 */
	TextKinds(Function<RenderType, String> nameOf, Function<RenderType, Optional<ResourceLocation>> textureOf) {
		this.nameOf = nameOf;
		this.textureOf = textureOf;
	}

	/** Reads the name and the texture with the mod's accessors, which are always applied while the engine is on. */
	static TextKinds fromAccessors() {
		return new TextKinds(type -> ((RenderStateShardAccessor) type).aetheris$name(), type -> {
			if (!((Object) type instanceof CompositeRenderTypeAccessor composite))
				return Optional.empty();
			RenderStateShard.EmptyTextureStateShard shard = ((CompositeStateAccessor) (Object) composite.aetheris$state()).aetheris$textureState();
			return ((TextureStateShardAccessor) shard).aetheris$cutoutTexture();
		});
	}

	/** The font's text this render type draws, or null for a render type that is not the font's text. */
	Glyphs of(RenderType type) {
		Glyphs glyphs = known.get(type);
		if (glyphs == null) {
			glyphs = classify(type);
			known.put(type, glyphs);
		}
		return glyphs == NOT_TEXT ? null : glyphs;
	}

	private Glyphs classify(RenderType type) {
		Function<ResourceLocation, RenderType> maker;
		boolean intensity, over;
		switch (nameOf.apply(type)) {
			// NeoForge's, which RenderType.text and the rest give and the game's fonts use
			case "neoforge_text" -> {
				maker = RenderType::text;
				intensity = false;
				over = false;
			}
			case "neoforge_text_intensity" -> {
				maker = RenderType::textIntensity;
				intensity = true;
				over = false;
			}
			case "neoforge_text_polygon_offset" -> {
				maker = RenderType::textPolygonOffset;
				intensity = false;
				over = true;
			}
			case "neoforge_text_intensity_polygon_offset" -> {
				maker = RenderType::textIntensityPolygonOffset;
				intensity = true;
				over = true;
			}
			// the game's own, which a mod may still ask for by its field
			case "text" -> {
				maker = RenderType.TEXT;
				intensity = false;
				over = false;
			}
			case "text_intensity" -> {
				maker = RenderType.TEXT_INTENSITY;
				intensity = true;
				over = false;
			}
			case "text_polygon_offset" -> {
				maker = RenderType.TEXT_POLYGON_OFFSET;
				intensity = false;
				over = true;
			}
			case "text_intensity_polygon_offset" -> {
				maker = RenderType.TEXT_INTENSITY_POLYGON_OFFSET;
				intensity = true;
				over = true;
			}
			default -> {
				return NOT_TEXT;
			}
		}
		// (the maker keeps one object for each texture: asked for this one's, it gives this one back only if it made it)
		Optional<ResourceLocation> texture = textureOf.apply(type);
		return texture.isPresent() && maker.apply(texture.get()) == type ? new Glyphs(texture.get(), intensity, over) : NOT_TEXT;
	}
}
