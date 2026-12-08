package com.comedymonkey.aetheris.integration;

import java.util.IdentityHashMap;

import com.comedymonkey.aetheris.integration.material.McPbrAtlases;
import com.comedymonkey.aetheris.integration.terrain.TextureLights;
import com.comedymonkey.aetheris.material.TextureGlow;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * The light an item or a piece of armour gives by the glowing parts of its texture ({@link ItemGlow}, {@link ArmourGlow}):
 * a weapon held or lying on the ground, armour worn. As a torch's is: the player's own is part of the light carried
 * (AetherisClient.heldLight), another's and one on the ground or in a frame are lights of {@link CreatureLights}, under
 * the same settings. It is drawing only: the game's light levels are not touched.
 * <p>
 * How far it reaches is by how much of the texture glows and how brightly, as for a block's glowing texture
 * ({@link TextureLights#reach}); its colour is the glow's ({@link TextureLights#lampColour}). Worked out once for each
 * kind of item, and again when the resource packs change. Not for items that are blocks, which give the light of their
 * block. Render thread only.
 */
final class GlowLights {
	private static final float[] NONE = new float[0];
	/** A texture giving off less than this gives no light worth a lamp (TextureLights has the same for blocks). */
	static final float LEAST_POWER = 0.004f;
	private static final IdentityHashMap<Item, float[]> KNOWN = new IdentityHashMap<>();
	private static long signature = Long.MIN_VALUE;

	private GlowLights() {}

	/** The resource packs have changed: every item's light is worked out again when next wanted. */
	static void forget() {
		KNOWN.clear();
	}

	/**
	 * The light an item gives by its glowing texture: how far it reaches in blocks (as a block's light level), and its
	 * colour as a lamp's (red, green, blue); or null for none. The same array each time for one kind of item.
	 */
	static float[] of(ItemStack stack) {
		if (stack.isEmpty() || stack.getItem() instanceof BlockItem)
			return null;
		long now = McPbrAtlases.lightsSignature();
		if (now != signature) {
			KNOWN.clear();
			signature = now;
		}
		float[] known = KNOWN.get(stack.getItem());
		if (known == null) {
			try {
				known = light(stack);
			} catch (RuntimeException e) {
				known = NONE;
			}
			KNOWN.put(stack.getItem(), known);
		}
		return known == NONE ? null : known;
	}

	private static float[] light(ItemStack stack) {
		Minecraft mc = Minecraft.getInstance();
		Sum sum = new Sum();
		BakedModel model = mc.getItemRenderer().getModel(stack, null, null, 0);
		RandomSource random = RandomSource.create(42);
		java.util.Set<TextureAtlasSprite> seen = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
		Direction[] sides = Direction.values();
		for (int side = 0; side <= sides.length; side++)
			for (BakedQuad quad : model.getQuads(null, side < sides.length ? sides[side] : null, random))
				if (quad.getSprite() != null && seen.add(quad.getSprite()))
					sum.add(McPbrAtlases.lightOf(quad.getSprite()));
		if (stack.getItem() instanceof ArmorItem armour)
			for (ArmorMaterial.Layer layer : armour.getMaterial().value().layers())
				sum.add(ArmourGlow.lightOf(layer.texture(armour.getEquipmentSlot() == EquipmentSlot.LEGS)));
		return lamp(sum.power, sum.red, sum.green, sum.blue);
	}

	/** The glows of an item's textures together: as strong as the strongest, of all their colours by their strengths. */
	private static final class Sum {
		float power, red, green, blue;

		void add(TextureGlow.Light light) {
			if (light == null)
				return;
			power = Math.max(power, light.power());
			red += light.power() * light.red();
			green += light.power() * light.green();
			blue += light.power() * light.blue();
		}
	}

	/** A glow of this power and colour (linear) as a lamp: its reach and colour, or NONE for one too faint. */
	static float[] lamp(float power, float red, float green, float blue) {
		if (!(power >= LEAST_POWER))
			return NONE;
		float[] colour = TextureLights.lampColour(red, green, blue);
		return new float[] {Math.min(15, TextureLights.reach(Math.min(power, 1))), colour[0], colour[1], colour[2]};
	}

	/** Whether {@link #lamp} gave no light. */
	static boolean none(float[] lamp) {
		return lamp == NONE;
	}
}
