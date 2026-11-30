package com.comedymonkey.aetheris.integration;

/**
 * What the mod reads and writes of a game render target beyond its public fields: the identifiers of its colour and
 * depth textures, which the game keeps protected. Implemented on {@code RenderTarget} by mixin.RenderTargetMixin, for
 * {@link RenderSize}, which lends the game's main target the textures of a smaller one while the world is drawn.
 */
public interface TargetTextures {
	int aetheris$colourTexture();

	int aetheris$depthTexture();

	void aetheris$setTextures(int colour, int depth);
}
