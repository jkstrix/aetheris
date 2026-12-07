package com.comedymonkey.aetheris.integration.terrain;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import com.comedymonkey.aetheris.mixin.LightTextureAccessor;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.particle.ParticleRenderType;
import net.minecraft.client.particle.TextureSheetParticle;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * A piece of water thrown up where a waterfall lands (Waterfall Spray and Waterfall Mist: WaterfallSpray): a flat square
 * of one, two or three of the world's texels (sixteenths of a block), white or the palest aqua, with a hard edge and
 * nothing soft about it. The owner's brief, 2026-12-07: "chunky and pixel-art, like it belongs in Minecraft: square or
 * pixel-cluster droplets, readable against the blocks"; "Colour is white and very pale aqua only".
 * <p>
 * It is thrown, rises, and falls back to the water it came from, and is gone as it lands: nothing more ("Spray is thrown
 * up and out in arcs with real gravity, and each droplet lives well under a second. Nothing drifts upward in a steady
 * stream"). So it asks the world nothing as it flies: no collisions, and it is as bright as the light it was thrown in. A piece
 * of three texels has a highlight, a smaller square of white up and to one side of it; all of them are a size smaller for
 * their last moments, as a drop breaking up is.
 * <p>
 * Made here, not registered with the game (a client's own particle type would part it from servers that do not have it),
 * and drawn from one white texel of the game's own particle sheet. There are never more than {@link #MOST} of them
 * ("Hard cap on live particles").
 */
final class WaterParticle extends TextureSheetParticle {
	/** The most of them alive at once. */
	static final int MOST = 2000;

	/** White, and the palest aqua. */
	private static final float[] WHITE = {0.96f, 0.98f, 1.0f}, AQUA = {0.78f, 0.91f, 0.94f};
	/** Half the width of a texel of the world, in blocks. */
	private static final float HALF_TEXEL = 1 / 32f;

	/** How many were ticked since {@link #room} was last asked: how many are alive. */
	private static int ticked;

	private final int texels;
	/** The light it was thrown in, and what its colour is times to take that light's colour out of it. */
	private final int light;
	private final float[] tint;
	private final float fall;
	private final double floor;
	/** Which way its highlight lies, for one of three texels: -1 or 1 across. */
	private final int highlight;

	private WaterParticle(ClientLevel level, double x, double y, double z, double speedX, double speedY, double speedZ, int texels, float fall, double floor,
		int light) {
		super(level, x, y, z);
		this.texels = texels;
		this.fall = fall;
		this.floor = floor;
		// Its colour is its own, only darker in the dark. Through the game's light texture the afternoon's sun made the white
		// cream and the aqua grey ("Colour is white and very pale aqua only"), so the light's colour is taken out of it here,
		// by what the light texture holds for its light now, and its brightness left. (Never at the full light of both
		// kinds: the engine takes what is drawn so as glowing, and the spray stood in a haze of its own bloom.)
		int block = Math.min(LightTexture.block(light), 14), sky = Math.min(LightTexture.sky(light), 15);
		this.light = LightTexture.pack(block, sky);
		float red = 1, green = 1, blue = 1;
		try {
			int pixel = ((LightTextureAccessor) Minecraft.getInstance().gameRenderer.lightTexture()).aetheris$lightPixels().getPixelRGBA(block, sky);
			float r = Math.max(pixel & 255, 8), g = Math.max(pixel >> 8 & 255, 8), b = Math.max(pixel >> 16 & 255, 8);
			red = g / r;
			blue = g / b;
			// (no part of a colour is over 1: all three brought down together where one would be)
			float most = Math.max(1, Math.max(red, blue));
			red /= most;
			green /= most;
			blue /= most;
		} catch (RuntimeException | LinkageError e) {
			// (the light texture as the game keeps it could not be read: its colour stays in)
		}
		this.tint = new float[] {red, green, blue};
		this.xd = speedX;
		this.yd = speedY;
		this.zd = speedZ;
		this.hasPhysics = false;
		this.quadSize = texels * HALF_TEXEL;
		this.highlight = random.nextBoolean() ? 1 : -1;
		// how long it flies: up, and down again to where it lands
		double down = Math.max(0, y - floor);
		this.lifetime = Math.max(2, Mth.ceil((speedY + Math.sqrt(speedY * speedY + 2 * fall * down)) / fall));
		// (the small ones are either; the larger white, and the largest aqua under a white highlight)
		float[] colour = texels >= 3 || texels == 1 && random.nextFloat() < 0.4f ? AQUA : WHITE;
		setColor(colour[0] * tint[0], colour[1] * tint[1], colour[2] * tint[2]);
		setSprite(((TextureAtlas) Minecraft.getInstance().getTextureManager().getTexture(TextureAtlas.LOCATION_PARTICLES))
				.getSprite(ResourceLocation.withDefaultNamespace("generic_7")));
	}

	/**
	 * How many more there is room for now. Asked once a tick, before any are added in it.
	 */
	static int room() {
		int alive = ticked;
		ticked = 0;
		return Math.max(0, MOST - alive);
	}

	/**
	 * A piece thrown from a place at a speed (blocks a tick), added to the game's; with no level, nothing.
	 *
	 * @param texels how large: one, two or three texels of the world across
	 * @param fall how fast it is pulled down, in blocks a tick each tick
	 * @param floor the height at which it lands and is gone
	 * @param light the light it is seen in (LevelRenderer.getLightColor's)
	 */
	static void add(Minecraft mc, double x, double y, double z, double speedX, double speedY, double speedZ, int texels, float fall, double floor, int light) {
		if (mc.level == null)
			return;
		mc.particleEngine.add(new WaterParticle(mc.level, x, y, z, speedX, speedY, speedZ, texels, fall, floor, light));
	}

	@Override
	public ParticleRenderType getRenderType() {
		return ParticleRenderType.PARTICLE_SHEET_OPAQUE;
	}

	@Override
	public void tick() {
		ticked++;
		xo = x;
		yo = y;
		zo = z;
		if (age++ >= lifetime || y <= floor && yd < 0) {
			remove();
			return;
		}
		yd -= fall;
		setPos(x + xd, y + yd, z + zd);
		// breaking up, for its last moments
		if (lifetime - age <= 2 && texels > 1)
			quadSize = (texels - 1) * HALF_TEXEL;
	}

	@Override
	public void render(VertexConsumer buffer, Camera camera, float partial) {
		super.render(buffer, camera, partial);
		if (texels < 3 || lifetime - age <= 2)
			return;
		// its highlight: a square of white, a texel smaller, up and to one side, a little nearer the eye
		Vector3f eye = camera.getPosition().toVector3f();
		Vector3f left = camera.getLeftVector(), up = camera.getUpVector(), look = camera.getLookVector();
		float px = (float) Mth.lerp(partial, xo, x) - eye.x, py = (float) Mth.lerp(partial, yo, y) - eye.y, pz = (float) Mth.lerp(partial, zo, z) - eye.z;
		float across = highlight * HALF_TEXEL, over = HALF_TEXEL, nearer = 0.004f;
		float size = quadSize, red = rCol, green = gCol, blue = bCol;
		quadSize = (texels - 1) * HALF_TEXEL;
		setColor(WHITE[0] * tint[0], WHITE[1] * tint[1], WHITE[2] * tint[2]);
		Quaternionf facing = new Quaternionf();
		getFacingCameraMode().setRotation(facing, camera, partial);
		renderRotatedQuad(buffer, facing, px + left.x * across + up.x * over - look.x * nearer, py + left.y * across + up.y * over - look.y * nearer,
			pz + left.z * across + up.z * over - look.z * nearer, partial);
		quadSize = size;
		setColor(red, green, blue);
	}

	// one texel of the sheet, its white middle: a flat square, whatever its size
	@Override
	protected float getU0() {
		return sprite.getU(0.5f);
	}

	@Override
	protected float getU1() {
		return sprite.getU(0.5f);
	}

	@Override
	protected float getV0() {
		return sprite.getV(0.5f);
	}

	@Override
	protected float getV1() {
		return sprite.getV(0.5f);
	}

	/** The light it was thrown in: the open air beside the fall, not the falling water's own shade. */
	@Override
	protected int getLightColor(float partial) {
		return light;
	}
}
