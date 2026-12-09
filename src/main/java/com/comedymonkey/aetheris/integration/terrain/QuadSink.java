package com.comedymonkey.aetheris.integration.terrain;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.comedymonkey.aetheris.mesh.QuadWriter;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Vec3i;
import net.neoforged.neoforge.client.model.IQuadTransformer;

/**
 * Receives the vertices Minecraft's own block and fluid tessellation produces, and writes them as the engine's
 * vertices. Using Minecraft's tessellation means every mod's models, model data, tints and fluids come out as they do
 * in vanilla; only where the vertices go is different.
 * <p>
 * Block models arrive a quad at a time through {@link #putBulkData}, which is overridden so that ambient occlusion,
 * which Minecraft multiplies into the colour, is kept as a value of its own. Fluids and anything else arrive a vertex
 * at a time through the chained setters.
 * <p>
 * One sink per pass per worker thread.
 */
final class QuadSink implements VertexConsumer {
	private final QuadWriter out;
	/** {@link com.comedymonkey.aetheris.mesh.TerrainVertex} flags for what is being written now. */
	private int flags;
	/** What gives each vertex written through the chained setters its material number; null for none (0). */
	private ShoreDistance shore;
	/** The material number of what follows, where nothing else gives one (McTerrainSource.END_OCEAN, END_FRAME); 0 for none. */
	private int marked;
	/** For the quads that follow, by the direction they face (Direction's order): which sides have the same glass beyond; null for none. */
	private int[] joined;
	/** What the quads that follow carry in place of their colour (red, green, blue, 0 to 255 each); null for their own. */
	private int[] carried;
	/** With FLAG_EMITS set: the only textures whose quads keep it; null for all of them. */
	private java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> glowing;

	// a vertex being assembled through the chained setters
	private boolean pending;
	private float x, y, z, u, v, nx, ny, nz;
	private int red, green, blue, alpha, blockLight, skyLight;

	private final Vector3f position = new Vector3f(), normal = new Vector3f();
	/** A fluid quad's corners so far (see finishPending). */
	private final float[][] held = new float[4][5];
	private final int[][] heldWhole = new int[4][7];
	private int heldCount;

	QuadSink(QuadWriter out) {
		this.out = out;
		// (the quads are marked where their texture is only the normal and specular atlases' fill, as last built)
		out.marks(com.comedymonkey.aetheris.integration.material.McPbrAtlases.fill()::bits);
	}

	/** Sets the flags for the vertices that follow, finishing any vertex in progress first. */
	void flags(int flags) {
		finishPending();
		// (a part-quad left by a broken renderer goes no further)
		heldCount = 0;
		this.flags = flags;
	}

	/** Sets the material number that the vertices that follow carry; 0 for none. Finishes any vertex in progress first. */
	void marked(int marked) {
		finishPending();
		this.marked = marked;
	}

	/** Sets, for glass, which sides of each of its faces have the same glass beyond them (shaders/lib/glass.glsl); null for none. */
	void joined(int[] joined) {
		this.joined = joined;
	}

	/** Sets three numbers for the quads that follow to carry in place of their colour; null for their own colour again. */
	void carried(int[] carried) {
		this.carried = carried;
	}

	/** Sets which textures' quads may be marked as glowing among those that follow; null for any. */
	void glowing(java.util.Set<net.minecraft.client.renderer.texture.TextureAtlasSprite> glowing) {
		this.glowing = glowing;
	}

	/**
	 * Sets what the fluid vertices that follow take their distance from the shore from, finishing any vertex in progress
	 * first; null when what follows is not water.
	 */
	void shore(ShoreDistance shore) {
		finishPending();
		this.shore = shore;
	}

	/** Finishes the vertex in progress, if any. Call when a block or fluid has been written. */
	void finishPending() {
		if (!pending)
			return;
		pending = false;
		// (water's: its distance from the shore, and living water's flow in the high byte where that is on)
		int material = shore == null ? marked : shore.at(x, y, z) | shore.flowAt(x, y, z) << 8;
		if ((flags & TerrainVertex.FLAG_FLUID) == 0) {
			// the chained path carries no separate ambient occlusion
			out.vertex(x, y, z, material, u, v, red, green, blue, alpha, blockLight, skyLight, 1.0f, flags, nx, ny, nz);
			return;
		}
		// A fluid's vertices are held until its quad is whole, because the game gives every one of them the normal
		// (0, 1, 0), whichever way the face points, and puts the face's shade into its colour instead; the engine meshes
		// with that shade left out, so a fluid's sides arrived here with no direction at all and were lit as level ground.
		// The face's real direction is worked out from its corners.
		float[] corner = held[heldCount];
		corner[0] = x;
		corner[1] = y;
		corner[2] = z;
		corner[3] = u;
		corner[4] = v;
		int[] whole = heldWhole[heldCount];
		whole[0] = material;
		whole[1] = red;
		whole[2] = green;
		whole[3] = blue;
		whole[4] = alpha;
		whole[5] = blockLight;
		whole[6] = skyLight;
		if (++heldCount < 4)
			return;
		heldCount = 0;
		float ax = held[1][0] - held[0][0], ay = held[1][1] - held[0][1], az = held[1][2] - held[0][2];
		float bx = held[3][0] - held[0][0], by = held[3][1] - held[0][1], bz = held[3][2] - held[0][2];
		float faceX = ay * bz - az * by, faceY = az * bx - ax * bz, faceZ = ax * by - ay * bx;
		float length = (float) Math.sqrt(faceX * faceX + faceY * faceY + faceZ * faceZ);
		// A face that is level or nearly so keeps pointing up, as it always has: the top of still water is drawn from
		// both sides, and the shaders know the surface by its pointing up and turn it to face the viewer themselves.
		if (length < 1.0e-6f || Math.abs(faceY) > 0.9f * length) {
			faceX = 0;
			faceY = 1;
			faceZ = 0;
		} else {
			faceX /= length;
			faceY /= length;
			faceZ /= length;
		}
		// (living water's switches and stirring, carried in the face's record, and where falls land and foam is, in each
		// vertex's occlusion: nothing with them off)
		if (shore != null)
			out.nextQuadBits(shore.faceBits(held, faceX, faceY, faceZ));
		for (int i = 0; i < 4; i++)
			out.vertex(held[i][0], held[i][1], held[i][2], heldWhole[i][0], held[i][3], held[i][4], heldWhole[i][1], heldWhole[i][2], heldWhole[i][3],
				heldWhole[i][4], heldWhole[i][5], heldWhole[i][6], shore == null ? 1.0f : shore.livingOcclusion(held[i][0], held[i][1], held[i][2]) / 255f,
				flags, faceX, faceY, faceZ);
	}

	@Override
	public VertexConsumer addVertex(float x, float y, float z) {
		finishPending();
		pending = true;
		this.x = x;
		this.y = y;
		this.z = z;
		red = green = blue = alpha = 255;
		u = v = 0;
		blockLight = skyLight = 0;
		nx = 0;
		ny = 1;
		nz = 0;
		return this;
	}

	@Override
	public VertexConsumer setColor(int red, int green, int blue, int alpha) {
		this.red = red;
		this.green = green;
		this.blue = blue;
		this.alpha = alpha;
		return this;
	}

	@Override
	public VertexConsumer setUv(float u, float v) {
		this.u = u;
		this.v = v;
		return this;
	}

	@Override
	public VertexConsumer setUv1(int u, int v) {
		// the overlay texture (hurt flash): terrain has none
		return this;
	}

	@Override
	public VertexConsumer setUv2(int u, int v) {
		blockLight = u;
		skyLight = v;
		return this;
	}

	@Override
	public VertexConsumer setNormal(float x, float y, float z) {
		nx = x;
		ny = y;
		nz = z;
		return this;
	}

	/**
	 * Whether a quad's model gave it block light of its own ("neoforge_data": {"block_light": 1 to 15} on the face or
	 * its element, which NeoForge bakes into the quad's light coordinates).
	 */
	static boolean declaresLight(BakedQuad quad) {
		int[] data = quad.getVertices();
		return data.length >= IQuadTransformer.STRIDE && (data[IQuadTransformer.UV2] & 0xFFFF) >> 4 > 0;
	}

	/**
	 * One quad of a block model. {@code brightness} is, per corner, ambient occlusion times directional shade; meshing
	 * runs with the shade switched off ({@link UnshadedRegion}), so it is ambient occlusion alone and is stored as such.
	 */
	@Override
	public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness, float tintRed, float tintGreen, float tintBlue,
		float tintAlpha, int[] lightmap, int packedOverlay, boolean readExistingColor) {
		finishPending();
		int[] data = quad.getVertices();
		Vec3i face = quad.getDirection().getNormal();
		Matrix4f transform = pose.pose();
		int corners = data.length / IQuadTransformer.STRIDE;
		int quadFlags = quad.isShade() ? flags : flags | TerrainVertex.FLAG_UNSHADED;
		// (nor is anything guessed of a texture whose own map says what of it glows)
		if (glowing != null && !glowing.contains(quad.getSprite())
			|| (quadFlags & TerrainVertex.FLAG_EMITS) != 0 && com.comedymonkey.aetheris.integration.material.McPbrAtlases.saysWhatGlows(quad.getSprite()))
			quadFlags &= ~TerrainVertex.FLAG_EMITS;
		// A quad whose model gives it block light of its own is one its maker says gives off light: all of it glows, and
		// the guess made for the rest of a light-giving block (the bright parts of its texture) is not made for it.
		if (declaresLight(quad))
			quadFlags = quadFlags & ~TerrainVertex.FLAG_EMITS | TerrainVertex.FLAG_EMITS_WHOLE;
		for (int corner = 0; corner < corners; corner++) {
			int at = corner * IQuadTransformer.STRIDE;
			transform.transformPosition(Float.intBitsToFloat(data[at + IQuadTransformer.POSITION]),
				Float.intBitsToFloat(data[at + IQuadTransformer.POSITION + 1]), Float.intBitsToFloat(data[at + IQuadTransformer.POSITION + 2]), position);

			// the quad's own colour is stored red lowest; white unless the model set one
			int baked = readExistingColor ? data[at + IQuadTransformer.COLOR] : 0xFFFFFFFF;
			int r = Math.round((baked & 0xFF) * tintRed), g = Math.round((baked >> 8 & 0xFF) * tintGreen), b = Math.round((baked >> 16 & 0xFF) * tintBlue);
			int a = Math.round((baked >>> 24) * tintAlpha);
			if (carried != null) {
				r = carried[0];
				g = carried[1];
				b = carried[2];
			}

			// the brighter of the world's light and any light baked into the quad (emissive model parts), per channel
			int world = lightmap[corner], own = data[at + IQuadTransformer.UV2];
			int block = Math.max(world & 0xFFFF, own & 0xFFFF), sky = Math.max(world >> 16 & 0xFFFF, own >> 16 & 0xFFFF);

			// a normal baked into the quad wins over the face direction, as in Minecraft
			int packedNormal = data[at + IQuadTransformer.NORMAL];
			if ((packedNormal & 0xFFFFFF) != 0)
				normal.set((byte) (packedNormal & 0xFF) / 127.0f, (byte) (packedNormal >> 8 & 0xFF) / 127.0f, (byte) (packedNormal >> 16 & 0xFF) / 127.0f);
			else
				normal.set(face.getX(), face.getY(), face.getZ());
			pose.transformNormal(normal.x, normal.y, normal.z, normal);

			out.vertex(position.x, position.y, position.z, joined == null ? marked : 16 | joined[quad.getDirection().ordinal()], Float.intBitsToFloat(data[at + IQuadTransformer.UV0]),
				Float.intBitsToFloat(data[at + IQuadTransformer.UV0 + 1]), Math.min(255, r), Math.min(255, g), Math.min(255, b), Math.min(255, a),
				block, sky, brightness[corner], quadFlags, normal.x, normal.y, normal.z);
		}
	}
}
