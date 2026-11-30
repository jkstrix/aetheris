package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;

/**
 * Something that can say, for each pixel of the frame, whether the sun (or moon) reaches what is drawn there, by
 * sending a ray towards it through the terrain: hardware ray tracing, where the machine has it. The renderer uses it
 * in place of reading its shadow maps for solid terrain when one is set ({@link TerrainRenderer#setSunTracer}); with
 * none set, nothing changes. The shadow maps are still drawn either way: water, glass, entities and the light in the
 * air read them.
 * <p>
 * The terrain's solid meshes are not copied: while a tracer is set, the geometry arena's buffers are memory the tracer
 * gave ({@link #meshBuffers}), and it builds its structures from the meshes where they lie.
 * <p>
 * All of it is called on the render thread.
 */
public interface SunTracer extends AutoCloseable {
	/**
	 * Where the buffers that hold the terrain's solid meshes are to come from while this tracer is set: memory it can
	 * read where the meshes lie. The renderer moves the meshes into such buffers when the tracer is set, and back into
	 * the device's own before it is closed; the tracer must keep the memory of a buffer it gave until the GPU has done
	 * with it after the buffer is closed.
	 */
	GeometryArena.BufferSource meshBuffers();

	/**
	 * A section has a solid mesh, or blended quads, or both, new or replacing what it had.
	 *
	 * @param meshBuffer    the arena buffer its solid mesh is in, one {@link #meshBuffers} gave; null for none
	 * @param meshOffset    where in that buffer the mesh begins, in bytes: packed vertices, four to a quad
	 *                      (mesh.TerrainVertex), not to be changed by anyone until the section is stored again or released
	 * @param solidVertices how many vertices, from the first, are of quads with no holes
	 * @param holedVertices how many follow them, of quads with holes (leaves, plants, torches, glass)
	 * @param blended       the section's blended quads (stained glass and the like), which colour the light that passes
	 *                      through them; null for none. Only read during the call
	 */
	void sectionStored(long section, GpuBuffer meshBuffer, long meshOffset, int solidVertices, int holedVertices, ByteBuffer blended, int blendedCount);

	/** A section's solid mesh and blended quads are gone: its range in the arena may be given to another at once. */
	void sectionReleased(long section);

	/**
	 * A structure that moves (a Create contraption's blocks, one section of a Sable sub-level), new or with a new mesh. It
	 * casts shadows and is mirrored as the terrain is, once it has been placed ({@link #structurePlaced}). Until the new
	 * mesh is ready the old one, if there was one, goes on being shown.
	 *
	 * @param structure a number the caller chooses for it, its own to keep apart from others
	 * @param vertices  its solid and cut-out quads, packed as the terrain's are (mesh.TerrainVertex), positions within the
	 *                  range a section's may have; only read during the call
	 * @param blended   its blended quads, which colour the light that passes through them; null for none. Only read
	 *                  during the call
	 */
	void structureStored(long structure, ByteBuffer vertices, int vertexCount, ByteBuffer blended, int blendedCount);

	/**
	 * Where a moving structure is now, until placed again: a vertex at {@code local} (mesh.TerrainVertex's position in
	 * blocks) is at {@code rotation} times {@code local} plus {@code (x, y, z)} in the world.
	 *
	 * @param rotation three rows of three numbers; only read during the call
	 */
	void structurePlaced(long structure, float[] rotation, double x, double y, double z);

	/** A moving structure is gone. */
	void structureReleased(long structure);

	/**
	 * The image each pixel's rays' start and facing are to be stored in for the tracer (shaders/trace/depth.comp);
	 * made again when the size changes. Null if the tracer cannot work at this size. It is to be written by a
	 * compute shader's image store and not drawn into as a render target: see shaders/trace/depth.comp for why.
	 */
	GpuTexture depthImage(int width, int height);

	/**
	 * The image mirrored rays' starts and directions are to be stored in (shaders/trace/mirror.comp), the same size as
	 * {@link #depthImage}'s, which must have been asked for first. The tracer answers in it: the light that came back
	 * along each ray, and in alpha whether the ray met anything. Null if there is none.
	 */
	GpuTexture mirrorImage();

	/**
	 * The shapes of what moves (entities), for rays to be stopped by: {@code quadCount} quads, four corners each, three
	 * 32-bit floats a corner, relative to the place given (where the camera was when they were taken). They stand
	 * until given again; none for no entities. Only read during the call.
	 */
	void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ);

	/**
	 * The shapes of the block entities (chests, signs, beds, banners: what the game draws with a block entity renderer
	 * and not in the terrain's meshes), as {@link #setEntities} has the entities' and kept apart from them: they stop the
	 * sun's, the moon's and the lamps' light as the terrain does, and are given again only when they change, where the
	 * entities change most frames. Only read during the call; none for no block entities. A tracer that does not take
	 * them lets them go, and block entities then cast no traced shadow.
	 */
	default void setBlockEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

	/**
	 * The block atlas, for rays that meet a quad with holes in it to read: red, green, blue and alpha bytes, row by row.
	 * Only read during the call. Until it is given, every quad counts as solid all over.
	 */
	void setAtlas(ByteBuffer pixels, int width, int height);

	/**
	 * Sends this frame's rays. To be called after the rays' starts have been stored in {@link #depthImage}.
	 *
	 * @param cameraX         where the camera is in the world
	 * @param cameraBlockX    the block the camera is in
	 * @param cameraFractionX and where in that block it is
	 * @param towardsLightX   the direction towards the sun or moon
	 * @param lightPlaces     the light sources, four numbers each: where it is relative to the camera, and how far its
	 *                        light reaches in blocks
	 * @param lightCount      how many of them; no more than 63 are asked about
	 * @param mirrorLight     null for neither mirrored nor bounced rays this frame; else eleven numbers, ten for lighting what such rays meet: the
	 *                        sun's or moon's light (red, green, blue, as the lighting pass has it), the colour of the sky
	 *                        overhead, the colour of the horizon (both as the screen has them), how far it is day (0 to 1); and last which rays are wanted: 1 mirrored, 2 bounced, 3 both. The
	 *                        mirror image must have been given its starts, or cleared, first
	 * @return for each pixel: in alpha how much of the sun's light arrives (0 to 1), and in red, green and blue a bit
	 *         for each light source whose light reaches the place, twenty-one a channel as whole numbers (light 0 is
	 *         red's lowest bit); or null if there is nothing to read this frame, and the shadow maps are to be read
	 */
	GpuTexture trace(double cameraX, double cameraY, double cameraZ, int cameraBlockX, int cameraBlockY, int cameraBlockZ, float cameraFractionX, float cameraFractionY, float cameraFractionZ,
		float towardsLightX, float towardsLightY, float towardsLightZ, float[] lightPlaces, int lightCount, float[] mirrorLight);

	/** What it holds and has done, as a line of text for the log. */
	String stats();

	@Override
	void close();
}
