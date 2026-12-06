package com.comedymonkey.aetheris.integration;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;

/**
 * The flames of the mod's torches (BuiltInTorches) stand upright wherever a torch is drawn turned: in the hand, held up
 * by another mod (Amendments draws a held torch's block model, tilted), in a frame, carried by someone in the world. A
 * flame's planes are drawn turned back about their foot so that their up is the world's up, keeping the size the torch
 * is drawn at and turning with it about the upright. The owner, 2026-12-06: "flames should always point upwards".
 * <p>
 * A placed torch's flame is upright in its model already (and the engine meshes it without this: integration.terrain.
 * QuadSink draws quads its own way). Nothing else is touched: only quads of the flames' own textures taller than the
 * ember, and only on the render thread, where the camera is known; a quad drawn unturned (a block of the world, built
 * without rotation) is left as it is.
 */
public final class UprightFlames {
	private static final ResourceLocation FLAME = ResourceLocation.fromNamespaceAndPath("aetheris", "block/torch_flame");
	private static final ResourceLocation SOUL_FLAME = ResourceLocation.fromNamespaceAndPath("aetheris", "block/soul_torch_flame");
	/** Taller than this (a block's sixteenths: the ember is one) is a flame's plane. */
	private static final float PLANE_HEIGHT = 2.0f / 16;
	private static final int STRIDE = 8, UV0 = 4, UV2 = 6, COLOR = 3;

	private UprightFlames() {}

	/**
	 * From the mixin, for each quad given to a vertex consumer whole: draws it upright if it is a flame drawn turned.
	 *
	 * @return whether it was drawn here (and is not to be drawn as it was given)
	 */
	public static boolean draw(VertexConsumer out, PoseStack.Pose pose, BakedQuad quad, float red, float green, float blue, float alpha,
		int[] lights, int overlay, boolean readExistingColor) {
		ResourceLocation texture = quad.getSprite().contents().name();
		if (!FLAME.equals(texture) && !SOUL_FLAME.equals(texture))
			return false;
		if (!RenderSystem.isOnRenderThread())
			return false;
		int[] data = quad.getVertices();
		int corners = data.length / STRIDE;
		if (corners != 4)
			return false;
		// the plane's foot: the middle of its two lowest corners
		int low = 0, next = -1;
		float least = Float.MAX_VALUE, most = -Float.MAX_VALUE;
		for (int i = 0; i < 4; i++) {
			float y = Float.intBitsToFloat(data[i * STRIDE + 1]);
			most = Math.max(most, y);
			least = Math.min(least, y);
		}
		if (most - least <= PLANE_HEIGHT)
			return false;
		low = -1;
		for (int i = 0; i < 4; i++) {
			if (Float.intBitsToFloat(data[i * STRIDE + 1]) < least + 1.0e-4f) {
				if (low < 0)
					low = i;
				else if (next < 0)
					next = i;
			}
		}
		if (next < 0)
			return false;
		Vector3f foot = new Vector3f(
			(Float.intBitsToFloat(data[low * STRIDE]) + Float.intBitsToFloat(data[next * STRIDE])) * 0.5f, least,
			(Float.intBitsToFloat(data[low * STRIDE + 2]) + Float.intBitsToFloat(data[next * STRIDE + 2])) * 0.5f);

		Matrix4f matrix = pose.pose();
		Vector3f modelUp = matrix.transformDirection(0, 1, 0, new Vector3f());
		float size = modelUp.length();
		if (size < 1.0e-6f)
			return false;
		modelUp.div(size);
		// the world's up where the vertices go: the camera's turn undone, then what the game will still turn them by
		Quaternionf camera = Minecraft.getInstance().gameRenderer.getMainCamera().rotation();
		Vector3f up = new Vector3f(0, 1, 0).rotate(new Quaternionf(camera).conjugate());
		new Matrix3f(RenderSystem.getModelViewMatrix()).invert().transform(up);
		if (up.lengthSquared() < 1.0e-8f)
			return false;
		up.normalize();
		// (drawn upright already: as it was given)
		if (modelUp.dot(up) > 0.9995f)
			return false;
		// across: the model's across, laid level; and the third way, so that the three turn as the model's do
		Vector3f across = matrix.transformDirection(1, 0, 0, new Vector3f());
		across.sub(new Vector3f(up).mul(across.dot(up)));
		if (across.lengthSquared() < 1.0e-8f) {
			across = matrix.transformDirection(0, 0, 1, new Vector3f());
			across.sub(new Vector3f(up).mul(across.dot(up)));
			if (across.lengthSquared() < 1.0e-8f)
				return false;
			across.normalize();
			// (the model's depth was used: across is the turn of that by a quarter about the upright)
			across = new Vector3f(up).cross(across).normalize();
		} else
			across.normalize();
		Vector3f deep = new Vector3f(across).cross(up);
		Vector3f placed = matrix.transformPosition(foot, new Vector3f());

		Vector3f at = new Vector3f(), normal = new Vector3f();
		int alphaByte = (int) (alpha * 255.0f);
		for (int i = 0; i < 4; i++) {
			int o = i * STRIDE;
			float dx = (Float.intBitsToFloat(data[o]) - foot.x) * size;
			float dy = (Float.intBitsToFloat(data[o + 1]) - foot.y) * size;
			float dz = (Float.intBitsToFloat(data[o + 2]) - foot.z) * size;
			at.set(placed).fma(dx, across).fma(dy, up).fma(dz, deep);
			// (facing up: the game's light for items and creatures shades a face by the way it faces, whatever the model
			// says, and a flame's plane facing sideways came out darker than drawn, too dark for the engine to take it as
			// glowing; up is the way that light leaves whole. Seen with Amendments 2.2.7, which draws a held torch through
			// the game's item renderer: the owner, "Flame is not blooming")
			normal.set(up);
			int colour = data[o + COLOR];
			float r = readExistingColor ? (colour & 0xFF) * red : red * 255.0f;
			float g = readExistingColor ? (colour >> 8 & 0xFF) * green : green * 255.0f;
			float b = readExistingColor ? (colour >> 16 & 0xFF) * blue : blue * 255.0f;
			int a = readExistingColor ? (int) (alpha * (colour >>> 24 & 0xFF)) : alphaByte;
			int light = lights[i], baked = data[o + UV2];
			int lit = Math.max(light & 0xFFFF, baked & 0xFFFF) | Math.max(light >>> 16, baked >>> 16) << 16;
			out.addVertex(at.x, at.y, at.z, FastColor.ARGB32.color(a, (int) r, (int) g, (int) b),
				Float.intBitsToFloat(data[o + UV0]), Float.intBitsToFloat(data[o + UV0 + 1]), overlay, lit, normal.x, normal.y, normal.z);
		}
		return true;
	}
}
