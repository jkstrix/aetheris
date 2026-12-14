package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;

import com.comedymonkey.aetheris.terrain.TerrainRenderer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.VehicleEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/**
 * The creatures, boats and things lying about that the relighting of what others drew (foreign/light.frag) is to treat
 * apart, given to the renderer each frame as boxes (TerrainRenderer.setEntityBoxes, uEntityBoxes), the nearest to the
 * camera first. The relighting knows nothing of which thing a pixel belongs to; it knows where the pixel is, and so
 * whether it is in one of these boxes.
 * <ul>
 * <li>A thing standing in the block of a light-giving block (a creature in a torch's block, in a lantern's, wading in
 * lava). The relighting takes what is bright and inside such a block for the lamp's lens drawn without the mark of full
 * brightness, and makes it glow; the bright part of a creature there glowed and bloomed (the owner, 2026-12-14:
 * "Entities standing in torches glow and bloom"). In the box, that rule is not used.</li>
 * <li>A thing on or in water: a boat and whoever rides it, something swimming. The relighting stands in for the light
 * where a creature is with the light levels of the terrain round about it on the screen; round a boat that is the lake's
 * bed, seen through water that is drawn only later, and over deep water a bed the water above has darkened. A boat in
 * the sun was then drawn far brighter than its place could make it, and was taken for something glowing (the owner:
 * "Sometimes boats and their passengers glow and bloom"). In the box, the relighting is given the light levels the game
 * drew the thing in.</li>
 * </ul>
 * Each box is the thing's, where it is drawn this frame, a little bigger, for the arms and what is held. Only while the
 * engine relights what others drew; otherwise there are none. Render thread only.
 */
final class EntityLightBoxes {
	/** lib/terrain_frame.glsl's ENTITY_BOX_IN_LAMP and ENTITY_BOX_OWN_LIGHT. */
	static final int IN_LAMP = 1, OWN_LIGHT = 2;
	/** How much bigger than its own box a thing's is made, across and up: for arms held out, a held torch, a hat. */
	static final double WIDER = 0.3, TALLER = 0.1;
	/** How far above and below still water's surface the swell moves what floats on it at most, in blocks (lib/water.glsl). */
	static final double SWELL = 0.75;
	/**
	 * How far from a light-giving block's light (the middle of its block, or a little over lava's surface, as
	 * McTerrainSource places it) the relighting takes something bright for its lens (foreign/light.frag: 0.56), with a
	 * little more.
	 */
	static final double LAMP_REACH = 0.6;
	/** No farther from the camera than this: beyond it the things are too small to see glow. */
	private static final double RANGE = 128;
	/** A thing larger than this, in blocks, each way, is not looked over block by block for lamps it stands in. */
	private static final double LARGEST = 6;

	private static final int NUMBERS = TerrainRenderer.ENTITY_BOX_NUMBERS, MOST = TerrainRenderer.MOST_ENTITY_BOXES;
	private static final double[] boxes = new double[MOST * NUMBERS];
	/** How far each box kept is from the camera, squared, nearest first. */
	private static final double[] apart = new double[MOST];
	private static final double[] scratch = new double[NUMBERS];
	private static final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
	private static int count;

	private EntityLightBoxes() {}

	/** Each frame, before the world is lit (with the frame's list of entities still held: FrameEntities). */
	static void update(Minecraft mc, TerrainRenderer renderer, float partialTick, double cameraX, double cameraY, double cameraZ) {
		count = 0;
		if (mc.level != null && AetherisConfig.RELIGHT_ENTITIES.get()) {
			EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
			boolean firstPerson = mc.options.getCameraType().isFirstPerson();
			ArrayList<Entity> all = FrameEntities.of(mc.level);
			for (int e = 0; e < all.size(); e++) {
				Entity entity = all.get(e);
				if (!(entity instanceof LivingEntity || entity instanceof VehicleEntity || entity instanceof ItemEntity || entity instanceof Projectile))
					continue;
				// (the one looked out of is not drawn)
				if (firstPerson && entity == mc.getCameraEntity() || entity.isInvisible())
					continue;
				double x = Mth.lerp(partialTick, entity.xOld, entity.getX()), y = Mth.lerp(partialTick, entity.yOld, entity.getY()),
					z = Mth.lerp(partialTick, entity.zOld, entity.getZ());
				double dx = x - cameraX, dy = y - cameraY, dz = z - cameraZ, away = dx * dx + dy * dy + dz * dz;
				if (away > RANGE * RANGE || count == MOST && away >= apart[MOST - 1])
					continue;
				AABB box = entity.getBoundingBox().move(x - entity.getX(), y - entity.getY(), z - entity.getZ()).inflate(WIDER, TALLER, WIDER);
				boolean wet = onWater(mc.level, entity, partialTick);
				int marks = (wet ? OWN_LIGHT : 0) | (inLamp(mc.level, box) ? IN_LAMP : 0);
				if (marks == 0)
					continue;
				// (a boat and its riders are drawn raised and lowered with the swell, as far as this either way: WaterSwell)
				if (wet)
					box = box.inflate(0, SWELL, 0);
				int light = (marks & OWN_LIGHT) != 0 ? dispatcher.getPackedLightCoords(entity, partialTick) : 0;
				scratch[0] = box.minX;
				scratch[1] = box.minY;
				scratch[2] = box.minZ;
				scratch[3] = marks;
				scratch[4] = box.maxX;
				scratch[5] = box.maxY;
				scratch[6] = box.maxZ;
				scratch[7] = LightTexture.block(light) * 16 + LightTexture.sky(light);
				keep(away);
			}
		}
		renderer.setEntityBoxes(boxes, count);
	}

	/** Puts the box in scratch among those kept, in order of distance, the farthest let go of when there is no room. */
	private static void keep(double away) {
		int place = count < MOST ? count++ : MOST - 1;
		while (place > 0 && apart[place - 1] > away) {
			apart[place] = apart[place - 1];
			System.arraycopy(boxes, (place - 1) * NUMBERS, boxes, place * NUMBERS, NUMBERS);
			place--;
		}
		apart[place] = away;
		System.arraycopy(scratch, 0, boxes, place * NUMBERS, NUMBERS);
	}

	/** Whether a thing, or what it rides, is in water or floats on it. */
	static boolean onWater(Level level, Entity entity, float partialTick) {
		Entity root = entity.getRootVehicle();
		at.set(Mth.floor(Mth.lerp(partialTick, root.xOld, root.getX())), Mth.floor(Mth.lerp(partialTick, root.yOld, root.getY())),
			Mth.floor(Mth.lerp(partialTick, root.zOld, root.getZ())));
		if (level.getFluidState(at).is(FluidTags.WATER))
			return true;
		at.move(0, -1, 0);
		return level.getFluidState(at).is(FluidTags.WATER);
	}

	/** Whether a box reaches the place the relighting takes the lens of a light-giving block to be. */
	static boolean inLamp(Level level, AABB box) {
		if (box.getXsize() > LARGEST || box.getYsize() > LARGEST || box.getZsize() > LARGEST)
			return false;
		// (lava's light is a little over its surface: the block below the box is looked at too)
		int fromX = Mth.floor(box.minX - LAMP_REACH), toX = Mth.floor(box.maxX + LAMP_REACH), fromY = Mth.floor(box.minY - LAMP_REACH - 0.55),
			toY = Mth.floor(box.maxY + LAMP_REACH), fromZ = Mth.floor(box.minZ - LAMP_REACH), toZ = Mth.floor(box.maxZ + LAMP_REACH);
		for (int bx = fromX; bx <= toX; bx++)
			for (int by = fromY; by <= toY; by++)
				for (int bz = fromZ; bz <= toZ; bz++) {
					at.set(bx, by, bz);
					BlockState state = level.getBlockState(at);
					if (state.getLightEmission(level, at) <= 0)
						continue;
					double px = bx + 0.5, py = by + (state.getBlock() instanceof LiquidBlock ? 1.05 : 0.5), pz = bz + 0.5;
					if (box.maxX > px - LAMP_REACH && box.minX < px + LAMP_REACH && box.maxY > py - LAMP_REACH && box.minY < py + LAMP_REACH
						&& box.maxZ > pz - LAMP_REACH && box.minZ < pz + LAMP_REACH)
						return true;
				}
		return false;
	}
}
