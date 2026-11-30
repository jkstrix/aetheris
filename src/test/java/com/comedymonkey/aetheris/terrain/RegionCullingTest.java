package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.scene.SectionKey;

/**
 * Region-level culling must draw exactly what testing every section by itself draws: a region may be passed over only
 * when every section in it would have failed its own test. There is no graphics card in the tests, so this checks the
 * claim on a model of the shaders: {@link Model} is cull/sections.comp and cull/pyramid.comp written again in Java, line
 * for line and in 32-bit floats, and must be changed with them. The section table and region entries it reads are the
 * real {@link SectionTable}'s bytes, so the packing the CPU writes and the unpacking the shader does are checked against
 * each other too.
 * <p>
 * Each case is a random camera, a random screen size (odd sizes among them, where the depth pyramid's levels do not halve
 * evenly), a random depth buffer of walls at many distances with holes in them down to single pixels, and a few hundred
 * random regions, each filled with sections at random. Every culling pass is run both ways, with the region test (as the
 * shader does now) and without it (as it did before), and the commands written and visibility recorded must agree.
 */
class RegionCullingTest {
	private static final float NEAR = 0.05f, FAR = 1024;

	/** The shader's margin round a region's box, read from the shader itself so that the model cannot drift from it. */
	private static final float REGION_MARGIN = shaderConstant("REGION_MARGIN");

	static float shaderConstant(String name) {
		Path file = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders/cull/sections.comp");
		try {
			Matcher constant = Pattern.compile("const (?:float|uint|int) " + name + " = ([0-9.]+)u?;").matcher(Files.readString(file));
			assertTrue(constant.find(), name + " was not found in cull/sections.comp");
			return Float.parseFloat(constant.group(1));
		} catch (IOException e) {
			throw new java.io.UncheckedIOException(e);
		}
	}

	/** cull/pyramid.comp: each level holds the farthest depth of what it covers, taking in an extra row or column where the level above is odd. */
	static final class Pyramid {
		final float[][] levels;
		final int[] widths, heights;

		Pyramid(float[] depth, int width, int height) {
			// (as TerrainRenderer.ensureGbuffer makes it: half the frame's size, halving down to a single texel)
			int w0 = Math.max(1, width / 2), h0 = Math.max(1, height / 2);
			int count = 32 - Integer.numberOfLeadingZeros(Math.max(w0, h0));
			levels = new float[count][];
			widths = new int[count];
			heights = new int[count];
			float[] source = depth;
			int sourceWidth = width, sourceHeight = height;
			for (int level = 0; level < count; level++) {
				int w = Math.max(1, w0 >> level), h = Math.max(1, h0 >> level);
				float[] target = new float[w * h];
				int reachX = 2 + (sourceWidth & 1), reachY = 2 + (sourceHeight & 1);
				for (int y = 0; y < h; y++)
					for (int x = 0; x < w; x++) {
						float farthest = 0;
						for (int dy = 0; dy < reachY; dy++)
							for (int dx = 0; dx < reachX; dx++)
								farthest = Math.max(farthest, source[Math.min(y * 2 + dy, sourceHeight - 1) * sourceWidth + Math.min(x * 2 + dx, sourceWidth - 1)]);
						target[y * w + x] = farthest;
					}
				levels[level] = target;
				widths[level] = w;
				heights[level] = h;
				source = target;
				sourceWidth = w;
				sourceHeight = h;
			}
		}

		float fetch(int x, int y, int level) {
			return levels[level][y * widths[level] + x];
		}
	}

	/** cull/sections.comp, in Java. */
	static final class Model {
		final Matrix4f viewProjection;
		final float[][] frustum = new float[6][4];
		final Pyramid pyramid;
		final int cameraX, cameraY, cameraZ;
		final float fractionX, fractionY, fractionZ;
		final ByteBuffer slots, regions;
		final int slotCount;
		int[] visibleBefore;
		final Set<Long> commands = new HashSet<>();
		int regionsOutside, regionsHidden, regionsPassed;
		private final Vector4f clip = new Vector4f();

		Model(Matrix4f viewProjection, Matrix4f frustumOf, Pyramid pyramid, double x, double y, double z, SectionTable table) {
			this.viewProjection = viewProjection;
			Vector4f plane = new Vector4f();
			for (int i = 0; i < 6; i++) {
				frustumOf.frustumPlane(i, plane);
				frustum[i] = new float[] {plane.x, plane.y, plane.z, plane.w};
			}
			this.pyramid = pyramid;
			cameraX = (int) Math.floor(x);
			cameraY = (int) Math.floor(y);
			cameraZ = (int) Math.floor(z);
			fractionX = (float) (x - cameraX);
			fractionY = (float) (y - cameraY);
			fractionZ = (float) (z - cameraZ);
			table.markAllDirty();
			slots = table.dirtyBytes().order(ByteOrder.nativeOrder());
			regions = table.regionDirtyBytes().order(ByteOrder.nativeOrder());
			slotCount = table.slotCount();
		}

		float[] sectionCorner(int x, int y, int z) {
			return new float[] {(float) (x * 16 - cameraX) - fractionX, (float) (y * 16 - cameraY) - fractionY, (float) (z * 16 - cameraZ) - fractionZ};
		}

		boolean outsideView(float[] low, float[] high) {
			for (float[] plane : frustum) {
				float x = plane[0] >= 0 ? high[0] : low[0], y = plane[1] >= 0 ? high[1] : low[1], z = plane[2] >= 0 ? high[2] : low[2];
				if (plane[0] * x + plane[1] * y + plane[2] * z + plane[3] < 0)
					return true;
			}
			return false;
		}

		boolean hidden(float[] low, float[] high) {
			float fromX = 1, fromY = 1, toX = 0, toY = 0, nearest = 1;
			for (int i = 0; i < 8; i++) {
				clip.set((i & 1) != 0 ? high[0] : low[0], (i >> 1 & 1) != 0 ? high[1] : low[1], (i >> 2 & 1) != 0 ? high[2] : low[2], 1);
				viewProjection.transform(clip);
				if (clip.w <= 0.05f)
					return false;
				float px = clip.x / clip.w * 0.5f + 0.5f, py = clip.y / clip.w * 0.5f + 0.5f, pz = clip.z / clip.w * 0.5f + 0.5f;
				fromX = Math.min(fromX, px);
				fromY = Math.min(fromY, py);
				toX = Math.max(toX, px);
				toY = Math.max(toY, py);
				nearest = Math.min(nearest, pz);
			}
			fromX = Math.clamp(fromX, 0f, 1f);
			fromY = Math.clamp(fromY, 0f, 1f);
			toX = Math.clamp(toX, 0f, 1f);
			toY = Math.clamp(toY, 0f, 1f);
			float texelsX = (toX - fromX) * pyramid.widths[0], texelsY = (toY - fromY) * pyramid.heights[0];
			int level = Math.clamp((int) Math.ceil((float) (Math.log(Math.max(Math.max(texelsX, texelsY), 1f)) / Math.log(2))), 0, pyramid.levels.length - 1);
			int w = pyramid.widths[level], h = pyramid.heights[level];
			int ax = Math.clamp((int) (fromX * w), 0, w - 1), ay = Math.clamp((int) (fromY * h), 0, h - 1);
			int bx = Math.clamp((int) (toX * w), 0, w - 1), by = Math.clamp((int) (toY * h), 0, h - 1);
			float farthest = Math.max(Math.max(pyramid.fetch(ax, ay, level), pyramid.fetch(bx, ay, level)),
				Math.max(pyramid.fetch(ax, by, level), pyramid.fetch(bx, by, level)));
			return nearest > farthest;
		}

		/** One culling pass over every slot, with the region test first or without it. */
		void run(int pass, boolean byRegion) {
			for (int slot = 0; slot < slotCount; slot++) {
				if (byRegion) {
					int page = slot / SectionTable.REGION_SECTIONS, at = page * SectionTable.REGION_BYTES;
					int fill = regions.getInt(at + 12);
					if (fill == 0)
						continue;
					int x = regions.getInt(at), y = regions.getInt(at + 4), z = regions.getInt(at + 8);
					float[] low = sectionCorner(x + (fill & 3), y + (fill >> 2 & 3), z + (fill >> 4 & 3));
					float[] high = sectionCorner(x + (fill >> 6 & 3), y + (fill >> 8 & 3), z + (fill >> 10 & 3));
					for (int i = 0; i < 3; i++) {
						low[i] -= 2 + REGION_MARGIN;
						high[i] += 18 + REGION_MARGIN;
					}
					boolean first = slot % SectionTable.REGION_SECTIONS == 0;
					if (outsideView(low, high)) {
						if (pass == 1)
							visibleBefore[slot] = 0;
						regionsOutside += first ? 1 : 0;
						continue;
					}
					if (pass == 1 && hidden(low, high)) {
						visibleBefore[slot] = 0;
						regionsHidden += first ? 1 : 0;
						continue;
					}
					regionsPassed += first ? 1 : 0;
				}
				section(slot, pass);
			}
		}

		/** The test of one section by itself, as it always was. */
		private void section(int slot, int pass) {
			int at = slot * SectionTable.SLOT_BYTES;
			if (slots.getInt(at + 12) == 0)
				return;
			float[] origin = sectionCorner(slots.getInt(at), slots.getInt(at + 4), slots.getInt(at + 8));
			float[] low = {origin[0] - 2, origin[1] - 2, origin[2] - 2}, high = {origin[0] + 18, origin[1] + 18, origin[2] + 18};
			if (outsideView(low, high)) {
				if (pass == 1)
					visibleBefore[slot] = 0;
				return;
			}
			if (pass >= 2) {
				commands.add((long) pass << 32 | slot);
				return;
			}
			if (pass == 0) {
				if (visibleBefore[slot] != 0)
					commands.add((long) slot);
				return;
			}
			boolean visible = !hidden(low, high);
			if (visible && visibleBefore[slot] == 0)
				commands.add(1L << 32 | slot);
			visibleBefore[slot] = visible ? 1 : 0;
		}
	}

	/** The depth a surface this far in front of the camera leaves in the depth buffer, by the game's kind of projection. */
	private static float depthAt(float distance) {
		float ndc = (FAR + NEAR) / (FAR - NEAR) - 2 * FAR * NEAR / ((FAR - NEAR) * distance);
		return ndc * 0.5f + 0.5f;
	}

	/** Walls at random distances over random parts of the screen, nearest drawn last, then holes through to the sky. */
	private static float[] depthBuffer(Random random, int width, int height) {
		float[] depth = new float[width * height];
		java.util.Arrays.fill(depth, depthAt(6 + random.nextFloat() * 40));
		int walls = random.nextInt(12);
		for (int wall = 0; wall < walls; wall++) {
			int x0 = random.nextInt(width), y0 = random.nextInt(height), x1 = x0 + random.nextInt(width - x0) + 1, y1 = y0 + random.nextInt(height - y0) + 1;
			float value = random.nextInt(5) == 0 ? 1 : depthAt(3 + random.nextFloat() * random.nextFloat() * 600);
			for (int y = y0; y < y1; y++)
				for (int x = x0; x < x1; x++)
					depth[y * width + x] = value;
		}
		// holes down to single pixels, the hardest case for the pyramid's coverage
		int holes = random.nextBoolean() ? 0 : random.nextInt(width * height / 1000 + 1);
		for (int hole = 0; hole < holes; hole++) {
			int x = random.nextInt(width), y = random.nextInt(height), size = random.nextInt(4) == 0 ? 1 + random.nextInt(6) : 1;
			for (int dy = 0; dy < size && y + dy < height; dy++)
				for (int dx = 0; dx < size && x + dx < width; dx++)
					depth[(y + dy) * width + x + dx] = random.nextBoolean() ? 1 : depthAt(50 + random.nextFloat() * 900);
		}
		return depth;
	}

	@Test
	void theRegionTestDrawsExactlyWhatTestingEverySectionDraws() {
		Random random = new Random(20261130);
		int outside = 0, hidden = 0, passed = 0, drawn = 0;
		for (int trial = 0; trial < 400; trial++) {
			int width = 17 + random.nextInt(380), height = 11 + random.nextInt(260);
			double x = (random.nextDouble() - 0.5) * 2_000_000, y = random.nextDouble() * 300 - 60, z = (random.nextDouble() - 0.5) * 2_000_000;
			float yaw = random.nextFloat() * 6.2832f, pitch = (random.nextFloat() - 0.5f) * 3f;
			Matrix4f viewProjection = new Matrix4f().setPerspective((float) Math.toRadians(30 + random.nextInt(80)), (float) width / height, NEAR, FAR)
				.rotateX(pitch).rotateY(yaw);
			Pyramid pyramid = new Pyramid(depthBuffer(random, width, height), width, height);

			// regions round the camera, from the one it stands in to some 600 blocks off, each with sections at random
			SectionTable table = new SectionTable(64);
			int sectionX = (int) Math.floor(x / 16), sectionY = (int) Math.floor(y / 16), sectionZ = (int) Math.floor(z / 16);
			int regions = 40 + random.nextInt(200);
			for (int region = 0; region < regions; region++) {
				int reach = random.nextInt(4) == 0 ? 3 : 40;
				int cornerX = (sectionX + random.nextInt(2 * reach + 1) - reach) & ~3, cornerY = (sectionY + random.nextInt(13) - 6) & ~3,
					cornerZ = (sectionZ + random.nextInt(2 * reach + 1) - reach) & ~3;
				int count = random.nextInt(3) == 0 ? 1 : 1 + random.nextInt(64);
				for (int i = 0; i < count; i++)
					table.put(SectionKey.pack(cornerX + random.nextInt(4), cornerY + random.nextInt(4), cornerZ + random.nextInt(4)), random.nextInt(3), 0, 6);
			}

			Model before = new Model(viewProjection, viewProjection, pyramid, x, y, z, table);
			Model now = new Model(viewProjection, viewProjection, pyramid, x, y, z, table);
			int[] seen = new int[table.slotCount()];
			for (int slot = 0; slot < seen.length; slot++)
				seen[slot] = random.nextInt(2);
			before.visibleBefore = seen.clone();
			now.visibleBefore = seen.clone();
			for (int pass = 0; pass < 2; pass++) {
				before.run(pass, false);
				now.run(pass, true);
			}
			sameCommands(before.commands, now.commands, "case " + trial + ", the view's two passes");
			for (int slot = 0; slot < seen.length; slot++)
				if (before.slots.getInt(slot * SectionTable.SLOT_BYTES + 12) != 0)
					assertEquals(before.visibleBefore[slot], now.visibleBefore[slot], "case " + trial + ": the same visibility recorded for slot " + slot);

			// a shadow map's pass: everything within its flat bounds, which stand in for the view's planes, and no occlusion
			Matrix4f map = new Matrix4f().setOrtho(-96, 96, -96, 96, -256, 256).lookAlong(random.nextFloat() - 0.5f, -1, random.nextFloat() - 0.5f, 0, 1, 0);
			Model mapBefore = new Model(viewProjection, map, pyramid, x, y, z, table), mapNow = new Model(viewProjection, map, pyramid, x, y, z, table);
			mapBefore.visibleBefore = seen.clone();
			mapNow.visibleBefore = seen.clone();
			mapBefore.run(2, false);
			mapNow.run(2, true);
			sameCommands(mapBefore.commands, mapNow.commands, "case " + trial + ", a shadow map");

			// one face of a light's shadow pictures: a small frustum round a light a few blocks from the camera
			Matrix4f face = new Matrix4f().setPerspective((float) (Math.PI / 2), 1, 0.25f, 15)
				.lookAlong(random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, 1, 0, 1, 0)
				.translate(random.nextFloat() * 20 - 10, random.nextFloat() * 20 - 10, random.nextFloat() * 20 - 10);
			Model faceBefore = new Model(viewProjection, face, pyramid, x, y, z, table), faceNow = new Model(viewProjection, face, pyramid, x, y, z, table);
			faceBefore.visibleBefore = seen.clone();
			faceNow.visibleBefore = seen.clone();
			faceBefore.run(4, false);
			faceNow.run(4, true);
			sameCommands(faceBefore.commands, faceNow.commands, "case " + trial + ", a light's shadow picture");

			outside += now.regionsOutside + mapNow.regionsOutside + faceNow.regionsOutside;
			hidden += now.regionsHidden;
			passed += now.regionsPassed;
			drawn += now.commands.size();
		}
		// the comparison above means something only if all three ways through the region test were taken many times
		assertTrue(outside > 50_000, "regions outside the view: " + outside);
		assertTrue(hidden > 1500, "regions hidden: " + hidden);
		assertTrue(passed > 8000, "regions tested section by section: " + passed);
		assertTrue(drawn > 50_000, "sections drawn: " + drawn);
	}

	/** Fails with the first few commands written one way and not the other, each as its pass and slot. */
	private static void sameCommands(Set<Long> before, Set<Long> now, String where) {
		Set<Long> lost = new HashSet<>(before), gained = new HashSet<>(now);
		lost.removeAll(now);
		gained.removeAll(before);
		if (!lost.isEmpty() || !gained.isEmpty())
			throw new AssertionError(where + ": drawn without the region test and not with it " + describe(lost) + "; drawn only with it " + describe(gained));
	}

	private static String describe(Set<Long> commands) {
		return commands.stream().limit(8).map(command -> "pass " + (command >> 32) + " slot " + (command & 0xFFFFFFFFL)).toList() + " of " + commands.size();
	}
}
