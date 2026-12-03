package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;

import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;

/**
 * Something that can say, for each pixel of the frame, whether the sun (or moon) reaches what is drawn there, by
 * sending a ray towards it through the terrain: hardware ray tracing, where the machine has it. The renderer uses it
 * in place of reading its shadow maps when one is set ({@link TerrainRenderer#setSunTracer}); with none set, nothing
 * changes. Solid terrain reads the frame's own rays ({@link #trace}); water, glass and what the game drew over the
 * terrain read the late rays, sent once those are drawn ({@link #traceLate}); the light in the air and the hand read
 * the sun's maps traced by rays ({@link #sunMaps}). Far terrain is in the rays' world too when it is given
 * ({@link #farStored}). The sun's drawn shadow maps are drawn, after the rays are asked for, only in a frame that has no
 * traced answer and where far terrain not in the rays' world can read them (TerrainRenderer.drawnMapRead); the light
 * sources' shadow pictures and far terrain's own map as before.
 * <p>
 * The terrain's solid meshes are not copied: while a tracer is set, the geometry arena's buffers are memory the tracer
 * gave ({@link #meshBuffers}), and it builds its structures from the meshes where they lie.
 * <p>
 * All of it is called on the render thread.
 */
public interface SunTracer extends AutoCloseable {
	/**
	 * Whether smooth see-through surfaces other than water (stained glass, ice) are given mirrored rays of their own with
	 * the late rays ({@link #setLateMirrors}), while traced reflections are on: the nearest such surface at each pixel
	 * mirrors what its ray found (shaders/trace/seethrough.frag, trace/late.comp, terrain/forward.frag), where it searched
	 * the screen before, and found pieces of the wrong things there once the pack made glass smooth. On by default;
	 * {@code -Daetheris.glassMirrors=false} leaves them to the screen as before. Read once.
	 */
	boolean GLASS_MIRRORS = Boolean.parseBoolean(System.getProperty("aetheris.glassMirrors", "true"));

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
	 *                      (mesh.TerrainVertex; the quads' records are kept apart, in buffers of the device's own), not to
	 *                      be changed by anyone until the section is stored again or released
	 * @param solidVertices how many vertices, from the first, are of quads with no holes
	 * @param holedVertices how many follow them, of quads with holes (leaves, plants, torches, glass)
	 * @param blended       the section's blended quads (stained glass and the like), which colour the light that passes
	 *                      through them, as a mesh is laid out (their vertices from its start, then their records); null
	 *                      for none. Only read during the call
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
	 * @param vertices  its solid and cut-out quads, packed as the terrain's are (mesh.TerrainVertex: their vertices from its
	 *                  start, then their records), positions within the range a section's may have; only read during the
	 *                  call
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
	 * How much of {@link #depthImage}'s image, from its corner, the tracer reads and answers in for the size last asked
	 * for, as {width, height}: at least that size, and at most the image's own, which may be larger (kept from a larger
	 * size asked for before: review VK8). What fills or reads the images by dispatch covers this much and no more. By
	 * default the image's own size.
	 */
	default int[] imageExtent(GpuTexture image) {
		return new int[] {image.width(), image.height()};
	}

	/**
	 * The image mirrored rays' starts and directions are to be stored in (shaders/trace/mirror.comp), the same size as
	 * {@link #depthImage}'s, which must have been asked for first. The tracer answers in it: the light that came back
	 * along each ray, and in alpha whether the ray met anything. Null if there is none.
	 */
	GpuTexture mirrorImage();

	/**
	 * The colours stained glass gave each lamp's light, beside {@link #trace}'s picture and the same size, written with it
	 * (docs/phases/14-light-through-glass.md): for each pixel where the light of any lamp reached it through glass, the
	 * lamps that give it the most light of those, each with its colour, packed into two 32-bit whole numbers (lamp k's
	 * twenty-one bits from bit 21k: its number in the low six, and how much of red, green and blue glass took out in five
	 * bits each above). How many lamps a pixel lists is in the bits of the picture's red above its lights' (bit 21 and
	 * up), 0 where none is, and the image is then not written there. Null if there is none.
	 */
	default GpuTexture lampColourImage() {
		return null;
	}

	/**
	 * Whether light that passes through glass is bent from the next {@link #trace} on, as light is going into glass and
	 * out of it (docs/phases/14-light-through-glass.md): the sun's light, so the patch glass throws lies where the bent
	 * light falls, and what mirrored and bounced rays see through glass. Off, rays pass glass straight, coloured by it, as
	 * they always did. A tracer that cannot bend light leaves it straight.
	 */
	default void setBentLight(boolean on) {}

	/**
	 * How many of the frame's rays the next {@link #trace} sends, where they are traded for the picture
	 * (docs/phases/15-cost-of-the-frames-rays.md). Both as they were by default.
	 *
	 * @param lampTurn    0: every lamp in reach is asked about at every pixel. 1 or 2: each pixel asks about half of them,
	 *                    those whose number added to the pixel's column and to {@code lampTurn - 1} is even, and the
	 *                    passes that read the answers (trace/lamps.comp, lib/lighting.glsl) take the other half from the
	 *                    pixels beside it; the renderer gives 1 and 2 in turn
	 * @param bounceShare one pixel in this many (1 to 4) is sent a bounced ray each frame, chosen afresh each frame; the
	 *                    others answer 3 in the mirror image's alpha, "not asked" (trace/bounce.frag)
	 */
	default void setRayShares(int lampTurn, int bounceShare) {}

	/**
	 * Lamps too faint at a pixel to matter, traded for the picture (a setting, off by default; open item RT28,
	 * docs/phases/15-culling-the-lights.md, review LMP6): a lamp giving a rough surface less than {@code share} of the light
	 * its lamps would give it if nothing stood in the way is asked about at one pixel of each two by two a frame, in turn,
	 * and the other three take its answer from that one. 0 for every lamp asked at every pixel, the picture as approved.
	 */
	default void setFaintLamps(float share) {}

	/**
	 * What mirrored rays need to draw lava they meet as it is drawn seen straight (lib/lava.glsl): the frame's time as the
	 * look counts it (uTime.x, 0 to 180 seconds) and the look's strength (uLook.x). A look of less than 0 has lava met by a
	 * mirrored ray lit as ground, as it always was (with -Daetheris.lavaInMirrors off, the renderer gives -1).
	 */
	default void setLava(float time, float look) {}

	/**
	 * The lights each cell of the renderer's light grid lists, the only ones the lighting reads in it (ChosenLights; 4-block
	 * cells, 32 by 16 by 32 of them, cell by cell in the order ((z * 16 + y) * 32 + x), a bit a light), and where the grid's
	 * corner is relative to the camera; null while there is no grid. Given before every {@link #trace}. A lamp the cell under
	 * a pixel does not list is asked in turn there, as a faint lamp is (review LMP4): its answer is read there only by the
	 * light in the air and by the steadying of a neighbour in another cell.
	 *
	 * @param made how many times the lists have been made: they are copied again only when it changes
	 */
	default void setLightCells(long[] masks, int made, float cornerX, float cornerY, float cornerZ) {}

	/**
	 * The shapes of what moves (entities), for rays to be stopped by: {@code quadCount} quads, four corners each, three
	 * 32-bit floats a corner, relative to the place given (where the camera was when they were taken). They stand
	 * until given again; none for no entities. Only read during the call.
	 */
	void setEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ);

	/**
	 * The shapes of what another renderer draws and moves on the GPU (Flywheel's kinetic parts and block entity visuals,
	 * Create's contraption actors), for rays to be stopped by, as {@link #setEntities} takes the entities': quads, four
	 * corners each, three floats a corner, relative to the place given. A set of their own beside the entities', so that
	 * neither has to wait for the other to be given again. They stand until given again; none for none. A tracer that
	 * keeps no such set leaves them out.
	 */
	default void setParts(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

	/**
	 * The shapes of the block entities (chests, signs, beds, banners: what the game draws with a block entity renderer
	 * and not in the terrain's meshes), as {@link #setEntities} has the entities' and kept apart from them: they stop the
	 * sun's, the moon's and the lamps' light as the terrain does, and are given again only when they change, where the
	 * entities change most frames. Only read during the call; none for no block entities. A tracer that does not take
	 * them lets them go, and block entities then cast no traced shadow.
	 */
	default void setBlockEntities(ByteBuffer corners, int quadCount, double anchorX, double anchorY, double anchorZ) {}

	/** How a patch of far terrain is in the rays' world ({@link #farShown}): not at all, all of it, or all but where the game draws. */
	int FAR_HIDDEN = 0, FAR_WHOLE = 1, FAR_PARTLY_COVERED = 2;

	/**
	 * A patch of far terrain, new or with a new mesh, for the sun's, the moon's and mirrored rays to meet
	 * (docs/phases/14-far-terrain-in-the-ray-scene.md): its quads as far.render.FarRayMesh packs them, eight bytes a
	 * vertex. It is in the rays' world once {@link #farShown} has said how; until a new mesh is built the old one is.
	 *
	 * @param patch    a number the caller chooses for it
	 * @param vertices only read during the call
	 * @param level    its level of detail: a column is two to that power blocks wide
	 * @param originX  the world's block its first column begins at, east and south
	 */
	default void farStored(long patch, ByteBuffer vertices, int quadCount, int level, long originX, long originZ) {}

	/**
	 * How a patch of far terrain is in the rays' world from now on: {@link #FAR_HIDDEN} (not at all: the game's terrain is
	 * drawn over all of it, or a finer patch has taken its place), {@link #FAR_WHOLE}, or {@link #FAR_PARTLY_COVERED}: in it,
	 * but passed by in the chunks the game's own terrain is drawn for ({@link #farCover}), as far terrain is drawn.
	 */
	default void farShown(long patch, int how) {}

	/** A patch of far terrain is gone. */
	default void farReleased(long patch) {}

	/**
	 * Which chunks the game's own terrain is drawn for, as far terrain is told (far.render.FarTerrainRenderer: a bit a
	 * chunk, 128 by 128, each chunk at its coordinates' lowest seven bits), with what else rays into far terrain need. Given
	 * every frame far terrain is in the rays' world.
	 *
	 * @param cover       2,048 bytes; only read during the call
	 * @param coverBlocks nearer the camera than this many blocks over the ground, far terrain in a chunk the bits mark is passed by
	 * @param clearBlocks nearer the camera than this, over the ground, there is no far terrain a ray could meet
	 * @param topY        the highest block of far terrain in the rays' world
	 */
	default void farCover(ByteBuffer cover, float coverBlocks, float clearBlocks, float topY) {}

	/**
	 * The entities' shapes as {@link #setEntities} takes them, with how each quad looks ({@link ShapeLooks}: its colour,
	 * the light it is drawn in, which way it faces), so that mirrored rays may meet them and bring back what they look like:
	 * creatures and the player seen in water, glass and polished blocks. Only read during the call.
	 *
	 * @param looks       one for each quad, in the order of the corners; null for none known (they are then not mirrored)
	 * @param castShadows whether they stop the sun's, the moon's and the lamps' light; if not, mirrored rays alone meet
	 *                    them (entity shadows off, traced reflections on). A tracer that cannot keep them for mirrors
	 *                    alone then has none
	 */
	default void setEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, boolean castShadows, double anchorX, double anchorY, double anchorZ) {
		if (castShadows)
			setEntities(corners, quadCount, anchorX, anchorY, anchorZ);
		else
			setEntities(null, 0, anchorX, anchorY, anchorZ);
	}

	/** The block entities' shapes as {@link #setBlockEntities} takes them, with how each quad looks, as for the entities. */
	default void setBlockEntities(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		setBlockEntities(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	/** The shapes of what another renderer moves on the GPU as {@link #setParts} takes them, with how each quad looks. */
	default void setParts(ByteBuffer corners, ByteBuffer looks, int quadCount, double anchorX, double anchorY, double anchorZ) {
		setParts(corners, quadCount, anchorX, anchorY, anchorZ);
	}

	/**
	 * Whether this tracer takes the parts found spinning fast apart (setSpinners; LMP20, SpinningParts). One that does not
	 * is given every part by setParts, as before.
	 */
	default boolean takesSpinners() {
		return false;
	}

	/**
	 * The parts found spinning fast (SpinningParts, with -Daetheris.blurredSpinners), given apart from the rest of the parts
	 * (setParts, which then leaves them out), relative to the same place: their quads with how each looks, to be seen in
	 * mirrors as they are and to stop no light; and for each the cylinder it sweeps (SpinningParts.PROXY_BYTES each), which
	 * stops a ray that crosses it with the chance the part covers it. They stand until given again; none for none. Only
	 * read during the call. Asked only of a tracer that takesSpinners.
	 */
	default void setSpinners(ByteBuffer corners, ByteBuffer looks, int quadCount, ByteBuffer proxies, int proxyCount, double anchorX, double anchorY,
		double anchorZ) {}

	/**
	 * The block atlas, for rays that meet a quad with holes in it to read: red, green, blue and alpha bytes, row by row.
	 * Only read during the call. Until it is given, every quad counts as solid all over.
	 */
	void setAtlas(ByteBuffer pixels, int width, int height);

	/**
	 * The block atlas as {@link #setAtlas(ByteBuffer, int, int)} gives it, with its regions (AtlasRegions: the game's
	 * sprites, x, y, width and height each; null for none known), over which a tracer may build opacity micromaps (review
	 * LMP7 and RT-A6). One that does not use them is given the atlas alone.
	 */
	default void setAtlas(ByteBuffer pixels, int width, int height, int[] regions) {
		setAtlas(pixels, width, height);
	}

	/**
	 * Sends this frame's rays. To be called after the rays' starts have been stored in {@link #depthImage}. What it
	 * answers, in the picture, the mirror image, the lamps' colours and the sun's maps, is read only after
	 * {@link #awaitRays}.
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

	/**
	 * Holds OpenGL's later work until this frame's rays ({@link #trace}) are done: to be called after {@link #trace} and
	 * before anything reads its answers, the sun's maps or the mirror image, or writes the terrain's meshes again. A
	 * tracer that holds OpenGL within {@link #trace} itself ({@link #answersLater} false) does nothing here; so does one
	 * called again with nothing more to wait for.
	 */
	default void awaitRays() {}

	/**
	 * Whether {@link #trace} leaves OpenGL's wait for the rays to {@link #awaitRays}, so that work which neither reads
	 * what the rays answer nor writes what they read may be given between the two, for the GPU to do while the rays are
	 * traced (review VK5). False: {@link #trace} holds OpenGL until they are done, as it always did.
	 */
	default boolean answersLater() {
		return false;
	}

	/** The width and height in texels of each of the sun's traced maps ({@link #sunMaps}). */
	int SUN_MAP_SIZE = 1024;

	/**
	 * Asks for the sun's maps to be traced with this frame's rays: the shadow maps' two pictures of the world as the sun
	 * sees it, made by rays, for what reads the world from the sun's side and not from the screen's: the light in the air,
	 * the hand, and whatever has no traced answer of its own on the screen. To be called before {@link #trace}; the maps
	 * are there to be read once it has returned a picture.
	 * <p>
	 * Each map is {@link #SUN_MAP_SIZE} texels square, and each texel holds how far from the map's sunward side (clip
	 * depth -1) a ray sent away from the sun went before it met something, as a share of the map's whole depth, 0 to 1 (1
	 * where it met nothing): the depth a drawn shadow map would hold, with no bias. The first map's texels come first, row
	 * by row from the bottom, then the second's: 32-bit floats.
	 *
	 * @param fromMaps   the two maps' views turned about, column by column: from a map's clip space to a place relative to
	 *                   the camera, sixteen numbers each; only read during the call
	 * @param depthRange how many blocks a map's depth spans from -1 to 1
	 * @return the buffer the maps are traced into, the device's own; null if this tracer has no maps
	 */
	default GpuBuffer sunMaps(float[] fromMaps, float depthRange) {
		return null;
	}

	/**
	 * A count that moves whenever anything the sun's maps' rays can meet ({@link #sunMaps}) has changed since it was last
	 * asked, or may yet change with nothing more given (a structure still waiting to be built): the terrain, the moving
	 * structures, the block entities, the parts and far terrain as given, and the textures' holes; not the entities, which
	 * those rays pass. The same count in two frames, with the same maps' views, the same camera and the same light, means
	 * the same maps (review RT-A3). Less than 0 for a tracer that cannot say, whose maps are then traced every frame.
	 */
	default long sceneChanges() {
		return -1;
	}

	/**
	 * The image for the late rays ({@link #traceLate}), the same size as {@link #depthImage}'s, which must have been asked
	 * for first; null if there is none. It may be the depth image itself, whose answers have been read by the time the late
	 * rays' starts are stored (the lighting pass, in the solid pass) and are not read after. It is to be written by a
	 * compute shader's image store, for the reason {@link #depthImage}'s is: each pixel a start, xyz relative to the
	 * camera, and in w 1 for something the game or another mod drew over the terrain, 2 for the nearest see-through surface
	 * of the terrain, 0 for nothing (shaders/trace/late.comp); for a see-through surface given a mirrored ray
	 * ({@link #setLateMirrors}), 2 plus three times one more than the ray's way, squeezed as shaders/trace/mirror.comp
	 * squeezes it.
	 */
	default GpuTexture lateImage() {
		return null;
	}

	/**
	 * Where the shader that stores the late rays' starts says how many groups of 8 by 8 pixels the late rays are to be sent
	 * in: three 32-bit numbers, the late image's size in groups once it has stored a start, nothing while it has stored
	 * none (shaders/trace/late.comp); put back to nothing by the tracer once read. The device's own buffer, bound to that
	 * shader as storage buffer 0. Null for none: the tracer then sends the late rays over the whole image.
	 */
	default GpuBuffer lateGroups() {
		return null;
	}

	/**
	 * Sends the late rays: rays towards the sun or moon from each start stored in {@link #lateImage}, through what this
	 * frame's {@link #trace} put together, for what was drawn after it was asked (the entities, the water and glass). A
	 * start on something the game drew (an entity, a block entity) is stopped by the terrain and the moving structures
	 * alone, not by its own shape or its like; one on water or glass is stopped by everything the frame's rays are. To be
	 * called after a {@link #trace} that returned a picture, in the same frame.
	 *
	 * @return the late image with each pixel's answer in place of its start: in x the sun's, as the alpha of
	 *         {@link #trace}'s picture has it (how much arrives, halved, plus the colour stained glass gave it as a whole
	 *         number); in y the 1 or 2 its start had, 0 where it had none; null if nothing was sent
	 */
	default GpuTexture traceLate() {
		return null;
	}

	/**
	 * Whether the next {@link #traceLate} is to send, from each start that carries one, a see-through surface's mirrored
	 * ray as well ({@link #GLASS_MIRRORS}), answered in z and w of its pixel (shaders/lib/late_rays.glsl, lateMirror), which
	 * are nothing otherwise. Lit as this frame's mirrored rays are, so only in a frame whose {@link #trace} was given their
	 * light. A tracer without them leaves z and w nothing, and the surfaces search the screen.
	 */
	default void setLateMirrors(boolean on) {}

	/** What it holds and has done, as a line of text for the log. */
	String stats();

	@Override
	void close();
}
