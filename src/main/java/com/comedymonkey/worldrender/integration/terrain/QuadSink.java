package com.comedymonkey.worldrender.integration.terrain;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import com.comedymonkey.worldrender.mesh.QuadWriter;
import com.comedymonkey.worldrender.mesh.TerrainVertex;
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
	/** {@link com.comedymonkey.worldrender.mesh.TerrainVertex} flags for what is being written now. */
	private int flags;
	/** What gives each vertex written through the chained setters its material number; null for none (0). */
	private ShoreDistance shore;

	// a vertex being assembled through the chained setters
	private boolean pending;
	private float x, y, z, u, v, nx, ny, nz;
	private int red, green, blue, alpha, blockLight, skyLight;

	private final Vector3f position = new Vector3f(), normal = new Vector3f();

	QuadSink(QuadWriter out) {
		this.out = out;
	}

	/** Sets the flags for the vertices that follow, finishing any vertex in progress first. */
	void flags(int flags) {
		finishPending();
		this.flags = flags;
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
		// the chained path carries no separate ambient occlusion: fluids have none
		out.vertex(x, y, z, shore == null ? 0 : shore.at(x, y, z), u, v, red, green, blue, alpha, blockLight, skyLight, 1.0f, flags, nx, ny, nz);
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
		for (int corner = 0; corner < corners; corner++) {
			int at = corner * IQuadTransformer.STRIDE;
			transform.transformPosition(Float.intBitsToFloat(data[at + IQuadTransformer.POSITION]),
				Float.intBitsToFloat(data[at + IQuadTransformer.POSITION + 1]), Float.intBitsToFloat(data[at + IQuadTransformer.POSITION + 2]), position);

			// the quad's own colour is stored red lowest; white unless the model set one
			int baked = readExistingColor ? data[at + IQuadTransformer.COLOR] : 0xFFFFFFFF;
			int r = Math.round((baked & 0xFF) * tintRed), g = Math.round((baked >> 8 & 0xFF) * tintGreen), b = Math.round((baked >> 16 & 0xFF) * tintBlue);
			int a = Math.round((baked >>> 24) * tintAlpha);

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

			out.vertex(position.x, position.y, position.z, 0, Float.intBitsToFloat(data[at + IQuadTransformer.UV0]),
				Float.intBitsToFloat(data[at + IQuadTransformer.UV0 + 1]), Math.min(255, r), Math.min(255, g), Math.min(255, b), Math.min(255, a),
				block, sky, brightness[corner], quadFlags, normal.x, normal.y, normal.z);
		}
	}
}
