package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.far.render.FarMesher;
import com.comedymonkey.aetheris.far.render.FarQuads;
import com.comedymonkey.aetheris.material.AtlasImage;
import com.comedymonkey.aetheris.material.PbrAtlases;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.mesh.SectionMesh;
import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.TestNatives;

/**
 * Where the picture may be bent (terrain.Bending; terrain/resolve.frag's heat over lava and portals, RT17). The lighting
 * pass now looks for what bends the picture only within two regions of the screen the CPU finds each frame; the look must
 * be exactly what it was. That is proved here the strong way: the pass's own steps, written out again in Java, are run on
 * every pixel of made-up G-buffers drawn from boxes of the world by casting a line of sight through each pixel's middle
 * (which is what drawing them does), and every pixel outside the regions found from those same boxes is shown to find
 * nothing to bend it: no lava below it (the heat is exactly 0) and no portal's mark to either side (nothing drawn in, nothing
 * torn). Inside the regions the pass runs as it did, line for line. So the picture is the same everywhere.
 */
class BendingTest {
	private static final Path ROOT = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	private static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = ROOT.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};
	private static final int VERTEX = TerrainVertex.BYTES, QUAD = 4 * VERTEX;

	// ---- which quads can leave which mark

	/** One quad a block wide, flat at {@code y}, from (x, z), with these flags and this material on every corner. */
	private static void quad(ByteBuffer into, int index, float x, float y, float z, int flags, int material) {
		float[][] corners = {{0, 0}, {0, 1}, {1, 1}, {1, 0}};
		for (int corner = 0; corner < 4; corner++)
			TerrainVertex.put(into, index * QUAD + corner * VERTEX, x + corners[corner][0], y, z + corners[corner][1], material, 0, 0, 255, 255, 255, 255, 0, 240, 1, flags);
	}

	private static ByteBuffer quads(int count) {
		return ByteBuffer.allocateDirect(count * TerrainVertex.MESH_QUAD_BYTES).order(ByteOrder.nativeOrder());
	}

	@Test
	void aMeshOfOrdinaryQuadsCanBendNothing() {
		ByteBuffer mesh = quads(5);
		quad(mesh, 0, 0, 1, 0, 0, 0);
		quad(mesh, 1, 1, 1, 0, TerrainVertex.FLAG_CUTOUT | TerrainVertex.FLAG_EMITS, 7);
		// water, a light-giving face that is not a fluid, and the End portal's frame
		quad(mesh, 2, 2, 1, 0, TerrainVertex.FLAG_FLUID, 0);
		quad(mesh, 3, 3, 1, 0, TerrainVertex.FLAG_EMITS_WHOLE, 0);
		quad(mesh, 4, 4, 1, 0, 0, Bending.END_OCEAN + 1);
		assertNull(Bending.marks(mesh, 20));
		assertNull(Bending.marks(mesh, 0));
	}

	@Test
	void thePortalsMarksComeFromARiftsObsidianAndTheEndPortalsSurfaceAndTheHeatsFromLava() {
		ByteBuffer mesh = quads(5);
		quad(mesh, 0, 3, 5, 2, TerrainVertex.FLAG_RIFT, 0);
		quad(mesh, 1, 7, 9, 1, 0, Bending.END_OCEAN);
		// the End portal's number on a fluid is not its surface (terrain/gbuffer.frag asks that it be no fluid)
		quad(mesh, 2, 12, 2, 12, TerrainVertex.FLAG_FLUID, Bending.END_OCEAN);
		quad(mesh, 3, 10, 3, 4, TerrainVertex.FLAG_FLUID | TerrainVertex.FLAG_EMITS_WHOLE, 0);
		quad(mesh, 4, 0, 0, 0, 0, 0);
		float[] marks = Bending.marks(mesh, 20);
		assertNotNull(marks);
		assertArrayEquals(new float[] {3, 5, 1, 8, 9, 3}, java.util.Arrays.copyOfRange(marks, 0, 6), 1e-3f, "the portals' box: the rift's quad and the End portal's");
		assertArrayEquals(new float[] {10, 3, 4, 11, 3, 5}, java.util.Arrays.copyOfRange(marks, 6, 12), 1e-3f, "the heat's: the lava's quad");
	}

	@Test
	void aQuadCountsIfAnyOfItsCornersSaysSo() {
		// (the G-buffer takes a quad's flags from whichever corner its triangle is drawn by)
		ByteBuffer mesh = quads(1);
		quad(mesh, 0, 2, 2, 2, 0, 0);
		mesh.put(3 * VERTEX + 19, (byte) TerrainVertex.FLAG_RIFT);
		float[] marks = Bending.marks(mesh, 4);
		assertNotNull(marks);
		assertTrue(Bending.has(marks, 0));
		assertFalse(Bending.has(marks, 6));
	}

	@Test
	void theEndPortalsNumberAndTheHeatsReachAndTapsAreTheShadersOwn() throws IOException {
		String gbuffer = Files.readString(ROOT.resolve("terrain/gbuffer.frag")), resolve = Files.readString(ROOT.resolve("terrain/resolve.frag"));
		assertTrue(gbuffer.contains("vMaterial == " + Bending.END_OCEAN + "u && (vFlags & FLAG_FLUID) == 0u"), "the End portal's surface");
		assertTrue(gbuffer.contains("oLight = vec4(vLight, 253.0 / 255.0, 0.0)"), "marked 253 in the glow");
		assertTrue(gbuffer.contains("oNormal.z = 0.25;"), "a rift's quarter");
		assertTrue(gbuffer.contains("glows = (vFlags & FLAG_FLUID) != 0u ? 1.0"), "a fluid that gives light, the most there is");
		assertTrue(resolve.contains("smoothstep(20.0, " + (int) Bending.HOT_REACH + ".0, length(there.xyz / there.w))"), "the heat's reach");
		Matcher taps = Pattern.compile("tap == 0 \\? ([0-9.]+) : tap == 1 \\? ([0-9.]+) : ([0-9.]+)\\) \\* unit").matcher(resolve);
		assertTrue(taps.find(), "the heat's taps");
		assertEquals(Bending.HEAT_LOOKS, Float.parseFloat(taps.group(3)), "the farthest tap down the screen");
		assertTrue(Float.parseFloat(taps.group(1)) < Bending.HEAT_LOOKS && Float.parseFloat(taps.group(2)) < Bending.HEAT_LOOKS);
		assertTrue(resolve.contains("way * int(" + Bending.PORTAL_LOOKS + " * unit)") || resolve.contains("way * int(" + (int) Bending.PORTAL_LOOKS + ".0 * unit)"),
			"the portals' taps");
		assertTrue(resolve.contains("bentHere(pixel, uBendHeat)") && resolve.contains("bentHere(pixel, uBendPortal)"), "each looked for within its region");
	}

	// ---- where a box can be drawn

	/** A view as the game's: a perspective with a sub-pixel jitter in front of it, looking along {@code yaw} and {@code pitch}. */
	private static Matrix4f view(float yaw, float pitch, float jitterX, float jitterY, int width, int height) {
		return new Matrix4f().translate(jitterX / width, jitterY / height, 0).perspective((float) Math.toRadians(70), (float) width / height, 0.05f, 2000f)
			.rotateX((float) Math.toRadians(pitch)).rotateY((float) Math.toRadians(yaw));
	}

	private record Box(float x0, float y0, float z0, float x1, float y1, float z1, int kind) {}

	/**
	 * Every pixel of a screen whose middle a box covers when drawn with this matrix: found by sending the pixel's line of
	 * sight and meeting the box (which is what drawing it does: a pixel is drawn when its middle is inside a triangle).
	 */
	private static boolean[] drawn(Matrix4f matrix, Box box, int width, int height) {
		boolean[] covered = new boolean[width * height];
		Matrix4f back = new Matrix4f(matrix).invert();
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++) {
				float[] ray = ray(back, x, y, width, height);
				covered[y * width + x] = meet(ray, box) < Float.POSITIVE_INFINITY;
			}
		return covered;
	}

	/** A pixel's line of sight: from the camera (0, 0, 0) through its middle, as a direction of unit length, and its way in front. */
	private static float[] ray(Matrix4f back, int x, int y, int width, int height) {
		Vector4f far = new Vector4f((x + 0.5f) / width * 2 - 1, (y + 0.5f) / height * 2 - 1, 1, 1).mul(back), near = new Vector4f((x + 0.5f) / width * 2 - 1,
			(y + 0.5f) / height * 2 - 1, -1, 1).mul(back);
		float fx = far.x / far.w - near.x / near.w, fy = far.y / far.w - near.y / near.w, fz = far.z / far.w - near.z / near.w;
		float length = (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
		return new float[] {fx / length, fy / length, fz / length, near.x / near.w, near.y / near.w, near.z / near.w};
	}

	/** How far along a line of sight it meets a box (from its near plane's point on), or infinity. */
	private static float meet(float[] ray, Box box) {
		float least = 0, most = Float.POSITIVE_INFINITY;
		float[] low = {box.x0, box.y0, box.z0}, high = {box.x1, box.y1, box.z1};
		for (int axis = 0; axis < 3; axis++) {
			float from = ray[3 + axis], way = ray[axis];
			if (Math.abs(way) < 1e-9f) {
				if (from < low[axis] || from > high[axis])
					return Float.POSITIVE_INFINITY;
				continue;
			}
			float a = (low[axis] - from) / way, b = (high[axis] - from) / way;
			least = Math.max(least, Math.min(a, b));
			most = Math.min(most, Math.max(a, b));
		}
		return least <= most ? least : Float.POSITIVE_INFINITY;
	}

	@Test
	void everyPixelABoxIsDrawnOnIsWithinTheRectangleFoundForIt() {
		Random random = new Random(41);
		int width = 320, height = 180;
		Bending bending = new Bending();
		bending.begin(width, height);
		int checked = 0;
		for (int trial = 0; trial < 300; trial++) {
			Matrix4f matrix = view(random.nextFloat() * 360, random.nextFloat() * 120 - 60, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, width, height);
			float x = (float) random.nextGaussian() * 20, y = (float) random.nextGaussian() * 10, z = (float) random.nextGaussian() * 20;
			Box box = new Box(x, y, z, x + 0.1f + random.nextFloat() * 6, y + 0.1f + random.nextFloat() * 6, z + 0.1f + random.nextFloat() * 6, 0);
			boolean[] covered = drawn(matrix, box, width, height);
			int[] rect = new int[4];
			boolean any = bending.covers(matrix, box.x0, box.y0, box.z0, box.x1, box.y1, box.z1, rect);
			for (int py = 0; py < height; py++)
				for (int px = 0; px < width; px++)
					if (covered[py * width + px]) {
						assertTrue(any, "trial " + trial + ": the box is drawn, but was said to be off the screen");
						assertTrue(px >= rect[0] && px <= rect[2] && py >= rect[1] && py <= rect[3],
							"trial " + trial + ": pixel " + px + ", " + py + " is drawn outside " + java.util.Arrays.toString(rect));
						checked++;
					}
		}
		assertTrue(checked > 10_000, "the trials drew enough pixels to mean something: " + checked);
	}

	@Test
	void aBoxBehindTheCameraOrOffToOneSideCoversNothingAndOneAroundTheCameraCoversEverything() {
		int width = 320, height = 180;
		Bending bending = new Bending();
		bending.begin(width, height);
		// looking north (towards -z)
		Matrix4f matrix = view(0, 0, 0, 0, width, height);
		int[] rect = new int[4];
		assertFalse(bending.covers(matrix, -1, -1, 5, 1, 1, 7, rect), "behind");
		assertFalse(bending.covers(matrix, 200, -1, -20, 210, 1, -10, rect), "far off to the right");
		assertTrue(bending.covers(matrix, -2, -2, -2, 2, 2, 2, rect), "round the camera");
		assertArrayEquals(new int[] {0, 0, width - 1, height - 1}, rect);
		assertTrue(bending.covers(matrix, -1, -1, -12, 1, 1, -10, rect), "ahead");
		assertTrue(rect[0] > 0 && rect[2] < width - 1, "and only part of the screen: " + java.util.Arrays.toString(rect));
	}

	@Test
	void lavaFartherThanTheHeatReachesIsLeftOutAndTheRegionsAreWidenedByAsFarAsThePassLooks() {
		int width = 1920, height = 1080;
		Bending bending = new Bending();
		bending.begin(width, height);
		Matrix4f matrix = view(0, 0, 0, 0, width, height);
		bending.add(Bending.HEAT, matrix, -1, -2, -62, 1, -1, -60);
		assertTrue(bending.heat()[0] > bending.heat()[2], "lava sixty blocks off bends nothing");
		bending.add(Bending.HEAT | Bending.PORTAL, matrix, -1, -2, -32, 1, -1, -30);
		int[] heat = bending.heat(), portal = bending.portal(), drawn = new int[4];
		assertTrue(bending.covers(matrix, -1, -2, -32, 1, -1, -30, drawn));
		assertArrayEquals(new int[] {drawn[0], drawn[1], drawn[2], drawn[3] + 91}, heat, "the heat looks ninety rows down: the region goes ninety (and one) up");
		assertArrayEquals(new int[] {drawn[0] - 27, drawn[1] - 27, drawn[2] + 27, drawn[3] + 27}, portal, "the portals look twenty-six to each side");
		bending.begin(width, height);
		bending.portalEverywhere();
		assertArrayEquals(new int[] {0, 0, width - 1, height - 1}, bending.portal());
		assertTrue(bending.heat()[0] > bending.heat()[2]);
		bending.everywhere();
		assertArrayEquals(new int[] {0, 0, width - 1, height - 1}, bending.heat());
		Bending large = new Bending();
		large.begin(3840, 2160);
		assertEquals(181, large.reach(90), "at 2160 rows twice as far");
	}

	// ---- the pass itself, written out again, on made-up G-buffers

	/** What a made-up G-buffer holds at each pixel, as terrain/resolve.frag reads it. */
	private static final class Gbuffer {
		final int width, height;
		final boolean[] terrain;
		final float[] glow, spare, depth, away;

		Gbuffer(int width, int height) {
			this.width = width;
			this.height = height;
			terrain = new boolean[width * height];
			glow = new float[width * height];
			spare = new float[width * height];
			depth = new float[width * height];
			away = new float[width * height];
			java.util.Arrays.fill(depth, Float.POSITIVE_INFINITY);
		}
	}

	private static final int PLAIN = 0, LAVA = 1, END_PORTAL = 2, RIFT = 3;

	/** Draws boxes into a made-up G-buffer: at each pixel the nearest box its line of sight meets, as drawing them would. */
	private static Gbuffer draw(Matrix4f matrix, List<Box> boxes, int width, int height) {
		Gbuffer g = new Gbuffer(width, height);
		Matrix4f back = new Matrix4f(matrix).invert();
		for (int y = 0; y < height; y++)
			for (int x = 0; x < width; x++) {
				float[] ray = ray(back, x, y, width, height);
				float nearest = Float.POSITIVE_INFINITY;
				Box met = null;
				for (Box box : boxes) {
					float t = meet(ray, box);
					if (t < nearest) {
						nearest = t;
						met = box;
					}
				}
				if (met == null)
					continue;
				int at = y * width + x;
				g.terrain[at] = true;
				float hx = ray[3] + ray[0] * nearest, hy = ray[4] + ray[1] * nearest, hz = ray[5] + ray[2] * nearest;
				g.away[at] = (float) Math.sqrt(hx * hx + hy * hy + hz * hz);
				// depth goes as the distance in front of the camera; the pass only ever compares two pixels' depths
				g.depth[at] = new Vector4f(hx, hy, hz, 1).mul(matrix).w;
				g.glow[at] = met.kind == LAVA ? 1.0f : met.kind == END_PORTAL ? 253 / 255f : 0.3f;
				g.spare[at] = met.kind == RIFT ? 0.25f : 0;
			}
		return g;
	}

	private static float smoothstep(float from, float to, float x) {
		float t = Math.min(Math.max((x - from) / (to - from), 0), 1);
		return t * t * (3 - 2 * t);
	}

	/** The heat over lava at a pixel, as terrain/resolve.frag works it out (0 for none). */
	private static float hot(Gbuffer g, int px, int py) {
		float unit = g.height / 1080.0f;
		int here = py * g.width + px;
		boolean molten = g.glow[here] > 0.998f && g.terrain[here];
		float hot = 0;
		for (int tap = 0; tap < 3 && !molten; tap++) {
			int below = Math.max(py - (int) ((tap == 0 ? 14.0f : tap == 1 ? 40.0f : 90.0f) * unit), 0) * g.width + px;
			if (g.glow[below] > 0.998f && g.terrain[below] && g.depth[below] < g.depth[here])
				hot = Math.max(hot, (1.0f - 0.3f * tap) * (1.0f - smoothstep(20.0f, 56.0f, g.away[below])));
		}
		return hot;
	}

	/** Whether a pixel finds a portal's mark to one side of it, as terrain/resolve.frag looks (anything drawn in or torn). */
	private static boolean portal(Gbuffer g, int px, int py) {
		float unit = g.height / 1080.0f;
		int here = py * g.width + px;
		float own = g.glow[here];
		if (own > 0.988f && own < 0.996f || Math.abs(g.spare[here] - 0.25f) <= 0.05f)
			return false;
		int[][] ways = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
		for (int[] way : ways) {
			int ax = Math.min(Math.max(px + way[0] * (int) (26.0f * unit), 0), g.width - 1), ay = Math.min(Math.max(py + way[1] * (int) (26.0f * unit), 0), g.height - 1);
			int at = ay * g.width + ax;
			if (!g.terrain[at])
				continue;
			if (g.glow[at] > 0.988f && g.glow[at] < 0.996f || Math.abs(g.spare[at] - 0.25f) < 0.05f)
				return true;
		}
		return false;
	}

	private static boolean inside(int[] rect, int x, int y) {
		return x >= rect[0] && x <= rect[2] && y >= rect[1] && y <= rect[3];
	}

	@Test
	void outsideItsRegionNoPixelFindsAnythingToBendItSoThePictureIsTheSame() {
		Random random = new Random(1123);
		int[][] sizes = {{320, 180}, {640, 360}, {427, 240}};
		int bentInside = 0, plainOutside = 0;
		for (int trial = 0; trial < 36; trial++) {
			int width = sizes[trial % sizes.length][0], height = sizes[trial % sizes.length][1];
			Matrix4f matrix = view(random.nextFloat() * 360, random.nextFloat() * 60 - 40, random.nextFloat() - 0.5f, random.nextFloat() - 0.5f, width, height);
			// ground, walls, lava near and far, End portals and rifts, scattered round the camera
			List<Box> boxes = new ArrayList<>();
			boxes.add(new Box(-200, -12, -200, 200, -10, 200, PLAIN));
			for (int i = 0; i < 14; i++) {
				float x = (float) random.nextGaussian() * 30, z = (float) random.nextGaussian() * 30, y = -10 + random.nextFloat() * 8;
				int kind = i % 4;
				float size = kind == RIFT ? 1 : 1 + random.nextFloat() * 5;
				boxes.add(new Box(x, y, z, x + size, y + (kind == LAVA ? 0.9f : size * 2), z + (kind == RIFT ? 1 : size), kind));
			}
			// lava past the heat's reach, which bends nothing wherever it is on the screen
			boxes.add(new Box(-80, -10, -80, -60, -9, -60, LAVA));
			Gbuffer g = draw(matrix, boxes, width, height);
			Bending bending = new Bending();
			bending.begin(width, height);
			for (Box box : boxes)
				if (box.kind != PLAIN)
					bending.add(box.kind == LAVA ? Bending.HEAT : Bending.PORTAL, matrix, box.x0, box.y0, box.z0, box.x1, box.y1, box.z1);
			int[] heat = bending.heat(), portal = bending.portal();
			for (int y = 0; y < height; y++)
				for (int x = 0; x < width; x++) {
					float hot = hot(g, x, y);
					boolean torn = portal(g, x, y);
					if (!inside(heat, x, y))
						assertEquals(0.0f, hot, "trial " + trial + ": pixel " + x + ", " + y + " is outside the heat's region but has lava below it");
					if (!inside(portal, x, y))
						assertFalse(torn, "trial " + trial + ": pixel " + x + ", " + y + " is outside the portals' region but finds a portal's mark");
					if (hot > 0 || torn)
						bentInside++;
					else if (!inside(heat, x, y) && !inside(portal, x, y))
						plainOutside++;
				}
		}
		assertTrue(bentInside > 2_000, "the scenes have pixels the look bends: " + bentInside);
		assertTrue(plainOutside > 200_000, "and plenty outside both regions, which now cost nothing: " + plainOutside);
	}

	// ---- where the marks come from: the terrain, a moving structure, far terrain, the specular atlas

	@Test
	void theStreamerKeepsEachSectionsMarksWhileItHasThatMesh() throws InterruptedException {
		FakeDevice device = new FakeDevice(new MemoryBudget(1 << 30));
		int[] copies = new int[1];
		TerrainStreamer.Source source = section -> {
			int copy = ++copies[0];
			return new TerrainStreamer.Source.Snapshot(TerrainStreamer.Source.State.READY, () -> {
				ByteBuffer mesh = quads(2);
				quad(mesh, 0, 0, 0, 0, 0, 0);
				// the first mesh has a rift's quad in it; the second has none
				quad(mesh, 1, 4, 6, 8, copy == 1 ? TerrainVertex.FLAG_RIFT : 0, 0);
				return new SectionMesh(mesh, null, 1_000);
			});
		};
		try (TerrainStreamer streamer = new TerrainStreamer(device, source)) {
			List<Long> seen = new ArrayList<>();
			streamer.markDirty(9);
			settle(streamer);
			streamer.forEachBending((section, marks) -> {
				seen.add(section);
				assertArrayEquals(new float[] {4, 6, 8, 5, 6, 9}, java.util.Arrays.copyOfRange(marks, 0, 6), 1e-3f);
				assertFalse(Bending.has(marks, 6));
			});
			assertEquals(List.of(9L), seen);
			seen.clear();
			streamer.markDirty(9);
			settle(streamer);
			streamer.forEachBending((section, marks) -> seen.add(section));
			assertEquals(List.of(), seen, "meshed again without the rift");
			streamer.markDirty(9);
			settle(streamer);
			streamer.remove(9);
			streamer.forEachBending((section, marks) -> seen.add(section));
			assertEquals(List.of(), seen, "and gone with the section");
		}
	}

	private static void settle(TerrainStreamer streamer) throws InterruptedException {
		for (int i = 0; i < 2000; i++) {
			streamer.frame();
			if (streamer.stats().building() == 0 && i > 2)
				return;
			Thread.sleep(1);
		}
		throw new AssertionError("the streamer never went idle");
	}

	@Test
	void farTerrainsHottestBoxTakesInEveryQuadOfTheStrongestLightAndNothingElse() {
		long lava = FarTile.material(0xD05010, 0xD05010, 0, 15), glow = FarTile.material(0xFFFFA0, 0xFFFFA0, 0, 14), grass = FarTile.material(0x60A040, 0x806040, 0, 0);
		long[] palette = {grass, lava, glow};
		FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
		for (int tileZ = 0; tileZ < FarMesher.TILES; tileZ++)
			for (int tileX = 0; tileX < FarMesher.TILES; tileX++) {
				int[] starts = new int[FarTile.COLUMNS + 1];
				List<Long> runs = new ArrayList<>();
				for (int z = 0; z < FarTile.SIZE; z++)
					for (int x = 0; x < FarTile.SIZE; x++) {
						starts[z * FarTile.SIZE + x] = runs.size();
						int gx = tileX * FarTile.SIZE + x, gz = tileZ * FarTile.SIZE + z;
						// a pool of lava four columns by three at (20, 19), level with the ground and clear of the chunks' edges
						// (where curtains hang); a glowing block elsewhere
						int material = gx >= 20 && gx < 24 && gz >= 19 && gz < 22 ? 1 : gx == 50 && gz == 50 ? 2 : 0;
						runs.add(FarTile.run(60, 64, material, 15, 0));
					}
				starts[FarTile.COLUMNS] = runs.size();
				tiles[(tileZ + 1) * FarMesher.INPUT_TILES + tileX + 1] = new FarTile(new FarTileKey(0, tileX, tileZ), starts, runs.stream().mapToLong(Long::longValue).toArray(),
					palette, 0, FarTile.KIND_SEEN);
			}
		int[] box = FarQuads.hottest(FarMesher.mesh(tiles));
		assertNotNull(box);
		assertArrayEquals(new int[] {20, 64, 19, 24, 64, 22}, box, "the pool's top, and no more (light 14 is not the most)");
	}

	@Test
	void theSpecularAtlasSaysWhetherAnyOfItGivesOffLight() {
		AtlasImage plain = new AtlasImage(32, 32, 2, PbrAtlases.DEFAULT_SPECULAR);
		plain.place(0, 0, 16, 16, (x, y) -> PbrAtlases.pixel(200, 30, 0, 255), 16, 16);
		assertFalse(new PbrAtlases(new AtlasImage(1, 1, 1, PbrAtlases.DEFAULT_NORMAL), plain, 1, 1, 0, 1).anyGlow(), "a map that gives off nothing");
		assertFalse(PbrAtlases.none().anyGlow(), "no maps at all");
		AtlasImage glowing = new AtlasImage(32, 32, 2, PbrAtlases.DEFAULT_SPECULAR);
		glowing.place(16, 16, 16, 16, (x, y) -> PbrAtlases.pixel(200, 30, 0, x == 3 && y == 9 ? 254 : 255), 16, 16);
		assertTrue(new PbrAtlases(new AtlasImage(1, 1, 1, PbrAtlases.DEFAULT_NORMAL), glowing, 1, 1, 0, 1).anyGlow(), "one texel's light is enough");
	}

	// ---- the shader

	@Test
	void theRegionsAreWhereTheRendererWritesThemInTheFramesBlock() throws IOException {
		String source = Files.readString(ROOT.resolve("lib/terrain_frame.glsl"));
		assertEquals(FrameUniforms.BEND_HEAT, offsetOf(source, "uBendHeat"));
		assertEquals(FrameUniforms.BEND_PORTAL, offsetOf(source, "uBendPortal"));
		assertEquals(2816, offsetOf(source, "uEntityShadow"), "and what follows them has not moved");
	}

	/** Where a member of the frame's block is, std140 (mat4 64 bytes, a four-part vector 16, arrays so many of them). */
	static int offsetOf(String source, String name) {
		int start = source.indexOf("uniform TerrainFrame {"), end = source.indexOf("};", start);
		Matcher member = Pattern.compile("^[ \t]*(mat4|vec4|ivec4|uvec4)[ \t]+([A-Za-z0-9_]+)(?:[\\[]([0-9]+)[\\]])?;", Pattern.MULTILINE).matcher(source.substring(start, end));
		int bytes = 0;
		while (member.find()) {
			if (member.group(2).equals(name))
				return bytes;
			bytes += (member.group(1).equals("mat4") ? 64 : 16) * (member.group(3) == null ? 1 : Integer.parseInt(member.group(3)));
		}
		throw new AssertionError(name + " is not in the frame's block");
	}

	@Test
	void theLightingPassCompilesForOpenGL() {
		org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("windows"), "shaderc is here for Windows only");
		TestNatives.ready();
		// as the renderer builds it
		String source = GlslPreprocessor.process("terrain/resolve.frag", FILES, Map.of("FAR_SHADOWS", "")).source();
		long compiler = shaderc_compiler_initialize(), options = shaderc_compile_options_initialize(), result = 0;
		ByteBuffer text = MemoryUtil.memUTF8(source, false), name = MemoryUtil.memUTF8("terrain/resolve.frag"), entry = MemoryUtil.memUTF8("main");
		try {
			shaderc_compile_options_set_target_env(options, shaderc_target_env_opengl, shaderc_env_version_opengl_4_5);
			shaderc_compile_options_set_auto_map_locations(options, true);
			result = shaderc_compile_into_spv(compiler, text, shaderc_glsl_fragment_shader, name, entry, options);
			long made = result;
			assertTrue(made != 0);
			assertEquals(shaderc_compilation_status_success, shaderc_result_get_compilation_status(made), () -> "did not compile:\n" + shaderc_result_get_error_message(made));
		} finally {
			if (result != 0)
				shaderc_result_release(result);
			MemoryUtil.memFree(entry);
			MemoryUtil.memFree(name);
			MemoryUtil.memFree(text);
			shaderc_compile_options_release(options);
			shaderc_compiler_release(compiler);
		}
	}
}
