package com.comedymonkey.aetheris.terrain;

import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;

/**
 * Something outside the engine that draws its own geometry into the engine's G-buffer, so that it is lit as the
 * terrain is: by the sun with its shadows (traced or from the maps), the light sources, reflections, bloom and the rest
 * (docs/architecture/00-rendering-architecture.md, section 5.3, lane B). Flywheel, through the engine's own Flywheel
 * backend (compat.flywheel), is the one there is.
 * <p>
 * It is asked once in each solid pass, after the terrain's own geometry is in the G-buffer and before the frame is
 * lit; it draws with the graphics API directly, through {@link GfxDevice#drawForeign}. It must never throw: whatever
 * goes wrong in it is its own to catch and to give up on.
 */
@FunctionalInterface
public interface GbufferGuest {
	/**
	 * What the guest needs of this frame.
	 *
	 * @param gbuffer      the G-buffer: colour, normal, material, light and depth layers as terrain/gbuffer.frag writes
	 *                     them, with the game's depth buffer
	 * @param normalAtlas  the block atlas's normal maps, in the atlas's own layout (PbrAtlases)
	 * @param atlasSampler how the terrain samples the atlases
	 * @param engineLit    whether the engine lights the G-buffer (otherwise it is shaded exactly as the game shades)
	 * @param tracer       the ray tracer, while there is one; null otherwise
	 * @param parts        for choosing which of the guest's instanced parts are drawn: their entries sent to the GPU and
	 *                     those in view tested against this frame's depth pyramid, when there is one (PartCulling,
	 *                     PartOcclusion)
	 */
	record Frame(GfxDevice device, GpuFramebuffer gbuffer, GpuTexture normalAtlas, GpuTexture specularAtlas, GpuSampler atlasSampler, TerrainRenderer.View view,
		boolean engineLit, SunTracer tracer, PartOcclusion parts) {}

	void drawIntoGbuffer(Frame frame);

	/**
	 * The renderer it draws for is closing, or has been given another guest: whatever it made on the renderer's device is
	 * to be let go of now (the device goes with the renderer).
	 */
	default void close() {}
}
