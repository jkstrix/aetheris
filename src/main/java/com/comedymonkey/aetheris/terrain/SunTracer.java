package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

import com.comedymonkey.aetheris.gfx.api.GpuTexture;

/**
 * Something that can say, for each pixel of the frame, whether the sun (or moon) reaches what is drawn there, by
 * sending a ray towards it through the terrain: hardware ray tracing, where the machine has it. The renderer uses it
 * in place of reading its shadow maps for solid terrain when one is set ({@link TerrainRenderer#setSunTracer}); with
 * none set, nothing changes. The shadow maps are still drawn either way: water, glass, entities and the light in the
 * air read them.
 * <p>
 * All of it is called on the render thread.
 */
public interface SunTracer extends AutoCloseable {
	/**
	 * A section has a solid mesh, new or replacing its old one.
	 *
	 * @param vertices the mesh as it goes to the GPU: {@code vertexCount} packed vertices, four to a quad
	 *                 (mesh.TerrainVertex). Only read during the call
	 */
	void sectionStored(long section, ByteBuffer vertices, int vertexCount);

	/** A section's solid mesh is gone. */
	void sectionReleased(long section);

	/**
	 * The image the frame's depth is to be stored in for the tracer to read, one number a pixel as the G-buffer keeps
	 * it; made again when the size changes. Null if the tracer cannot work at this size. It is to be written by a
	 * compute shader's image store and not drawn into as a render target: see shaders/trace/depth.comp for why.
	 */
	GpuTexture depthImage(int width, int height);

	/**
	 * Sends this frame's rays. To be called after the depth has been stored in {@link #depthImage}.
	 *
	 * @param inverseViewProjection from clip space to camera-relative world position, sixteen numbers, column by column
	 * @param cameraBlockX          the block the camera is in
	 * @param cameraFractionX       and where in that block it is
	 * @param towardsLightX         the direction towards the sun or moon
	 * @return for each pixel, in red, how much of the light arrives (0 to 1); or null if there is nothing to read this
	 *         frame (nothing built yet), and the shadow maps are to be read as before
	 */
	GpuTexture trace(float[] inverseViewProjection, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY,
		float cameraFractionZ, float towardsLightX, float towardsLightY, float towardsLightZ);

	/** What it holds and has done, as a line of text for the log. */
	String stats();

	@Override
	void close();
}
