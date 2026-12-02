package com.comedymonkey.aetheris.far.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.comedymonkey.aetheris.far.FarTile;
import com.comedymonkey.aetheris.far.FarTileKey;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * Where the work of the "far" stage goes (docs/phases/15-far-terrain-culling-and-shader.md), counted on the made-up world
 * (DevFarSource) at the default reach and detail, with the game's terrain twelve chunks round the camera, from a camera a
 * few blocks over a lake and from one on the ground in a valley, at the render size of 3840 by 2160 with DLSS at quality
 * (2560 by 1440).
 * <p>
 * Far terrain is drawn through the fake device exactly as the renderer draws it, and what it sent (every command, every
 * quad, every patch's numbers) is read back and drawn again here by a small rasteriser on the CPU, with the shader's own
 * rules for what it leaves out (the game's chunks, the bands between levels, the dissolve at the end). The game's own
 * terrain is stood in for by the made-up world's ground at level 0 in the chunks the game draws. From that it counts, for
 * four directions of view: the triangles sent; those facing away; those that cover no pixel's centre; those wholly in the
 * game's chunks; fragments rasterised and shaded with and without the depth test before the shader; and the patches, and
 * their triangles, that the occlusion test would leave out against the depth of the game's terrain alone and against the
 * whole frame's.
 * <p>
 * It asserts nothing and takes a minute, so it is left out of the normal test run. From Git Bash:
 * <pre>
 * AETHERIS_MEASURE=1 ./gradlew test --tests "com.comedymonkey.aetheris.far.render.FarCullMeasurements"
 * </pre>
 */
@EnabledIfEnvironmentVariable(named = "AETHERIS_MEASURE", matches = "1")
class FarCullMeasurements {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");
	static final int WIDTH = 2560, HEIGHT = 1440;
	/** (AETHERIS_DETAIL sets the detail distance, to count what a coarser one would draw.) */
	private static final int NEAR = 12, REACH = 96, DETAIL = Integer.parseInt(System.getenv().getOrDefault("AETHERIS_DETAIL", "384"));

	@Test
	void whereTheFarStagesWorkGoes() throws InterruptedException {
		// a lake: the deepest point of the made-up world's water within 600 blocks of the middle, on a grid of 8
		int lakeX = 0, lakeZ = 0, deepest = Integer.MAX_VALUE;
		for (int z = -600; z <= 600; z += 8)
			for (int x = -600; x <= 600; x += 8) {
				int ground = DevFarSource.ground(x, z);
				if (ground < deepest) {
					deepest = ground;
					lakeX = x;
					lakeZ = z;
				}
			}
		System.out.printf(Locale.ROOT, "over a lake (the bed %d blocks down):%n", DevFarSource.SEA + 6 - deepest);
		measureFrom(lakeX + 0.5, DevFarSource.SEA + 6.6, lakeZ + 0.5, new int[][] {{20, 4}, {110, 4}, {200, 4}, {290, 4}});
		// (AETHERIS_LAKE_ONLY: only the views over the lake)
		if (System.getenv("AETHERIS_LAKE_ONLY") != null)
			return;
		System.out.printf(Locale.ROOT, "%n125 blocks over the lake, straight down and at 45 degrees:%n");
		measureFrom(lakeX + 0.5, DevFarSource.SEA + 125.6, lakeZ + 0.5, new int[][] {{20, 90}, {20, 45}});
		System.out.printf(Locale.ROOT, "%n300 blocks over the lake, at 45 degrees:%n");
		measureFrom(lakeX + 0.5, DevFarSource.SEA + 300.6, lakeZ + 0.5, new int[][] {{20, 45}});
		// a valley: dry ground standing lowest against the ground 200 blocks round it, the eye where a player's is
		int valleyX = 0, valleyZ = 0;
		double sunk = -Double.MAX_VALUE;
		for (int z = -600; z <= 600; z += 16)
			for (int x = -600; x <= 600; x += 16) {
				int ground = DevFarSource.ground(x, z);
				if (ground <= DevFarSource.SEA + 2)
					continue;
				double round = 0;
				for (int i = 0; i < 16; i++)
					round += DevFarSource.ground(x + (int) (200 * Math.cos(i * Math.PI / 8)), z + (int) (200 * Math.sin(i * Math.PI / 8))) / 16.0;
				if (round - ground > sunk) {
					sunk = round - ground;
					valleyX = x;
					valleyZ = z;
				}
			}
		System.out.printf(Locale.ROOT, "%non the ground in a valley (the ground 200 blocks round %.0f blocks higher on average):%n", sunk);
		measureFrom(valleyX + 0.5, DevFarSource.ground(valleyX, valleyZ) + 1.62, valleyZ + 0.5, new int[][] {{20, 4}, {110, 4}, {200, 4}, {290, 4}});
	}

	/** @param views the directions looked in: yaw and how far down, in degrees */
	private static void measureFrom(double cameraX, double cameraY, double cameraZ, int[][] views) throws InterruptedException {
		System.out.printf(Locale.ROOT, "camera at %.1f %.1f %.1f%n", cameraX, cameraY, cameraZ);
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 33));
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, SHADERS); DevFarSource source = new DevFarSource()) {
			far.want(source, true, 1, NEAR, REACH, DETAIL);
			Set<Long> covered = new HashSet<>();
			int chunkX = (int) Math.floor(cameraX / 16), chunkZ = (int) Math.floor(cameraZ / 16);
			for (int dz = -NEAR; dz <= NEAR; dz++)
				for (int dx = -NEAR; dx <= NEAR; dx++)
					if (dx * dx + dz * dz <= NEAR * NEAR) {
						far.nearChunk(chunkX + dx, chunkZ + dz, 1);
						covered.add(chunk(chunkX + dx, chunkZ + dz));
					}
			settle(far, cameraX, cameraY, cameraZ);
			Thread.sleep(400);
			settle(far, cameraX, cameraY, cameraZ);
			System.out.println("far terrain: " + far.describe());

			GpuFramebuffer target = fake.createFramebuffer(new FramebufferDesc("g-buffer", List.of(),
				fake.createTexture(TextureDesc.of("depth", WIDTH, HEIGHT, TextureFormat.DEPTH32F, MemoryCategory.FRAME))));
			GpuBuffer indices = fake.createBuffer(new BufferDesc("indices", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			GpuBuffer uniforms = fake.createBuffer(new BufferDesc("uniforms", 4, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			for (int view = 0; view < views.length; view++) {
				float yaw = (float) Math.toRadians(views[view][0]);
				Matrix4f matrix = new Matrix4f().perspective((float) Math.toRadians(70), WIDTH / (float) HEIGHT, 0.05f, REACH * 16 + 64)
					.rotateX((float) Math.toRadians(views[view][1])).rotateY(yaw);
				fake.draws.clear();
				far.frame(cameraX, cameraY, cameraZ);
				int triangles = far.draw(target, matrix, indices, uniforms);
				Scene scene = Scene.read(fake, far, cameraX, cameraY, cameraZ, covered);
				int commands = 0;
				for (FakeDevice.Draw draw : fake.draws)
					commands += draw.commands().length;
				System.out.printf(Locale.ROOT, "%nview %d (yaw %d, %d degrees down): %d patches drawn in %d calls, %d commands, %,d triangles%n", view, views[view][0], views[view][1],
					far.patchesDrawnLastFrame(), far.drawCalls(), commands, triangles);
				scene.measure(matrix, cameraX, cameraY, cameraZ, covered, far);
			}
		}
	}

	static long chunk(int x, int z) {
		return (long) x << 32 | z & 0xFFFFFFFFL;
	}

	/** Runs frames until nothing more is meshed for a while. */
	/**
	 * Runs frames until far terrain says it has no work in hand (FarTerrainRenderer.settlement: meshes on the workers,
	 * patches waiting to be meshed, patches waiting only for the rays). A wait on what the renderer reports, in place of
	 * a fixed pause that a busy machine may outlast (review TD13).
	 */
	static void awaitIdle(FarTerrainRenderer far, double x, double y, double z) throws InterruptedException {
		long giveUp = System.nanoTime() + 60_000_000_000L;
		while (far.settlement().workPending() > 0 && System.nanoTime() < giveUp) {
			far.frame(x, y, z);
			Thread.sleep(1);
		}
		org.junit.jupiter.api.Assertions.assertEquals(0, far.settlement().workPending(), "far terrain's work came to an end");
	}

	static void settle(FarTerrainRenderer far, double x, double y, double z) throws InterruptedException {
		long meshed = -1;
		int still = 0;
		for (int i = 0; i < 200000 && still < 400; i++) {
			far.frame(x, y, z);
			long now = far.patchesMeshed();
			still = now == meshed && now > 0 ? still + 1 : 0;
			meshed = now;
			Thread.sleep(1);
		}
	}

	/** One quad as drawn: its corners relative to the camera, its face, flags and the numbers of its patch. */
	record Quad(double[] corners, int face, boolean curtain, int patch, int command, boolean whole, boolean water, int call) {}

	/** One patch as drawn: its place and level relative to the camera, and its numbers for the shader. */
	record DrawnPatch(int index, double originX, double originY, double originZ, int level, float[] fade, int[] cells) {}

	/** What far terrain sent in one frame, read back from the fake device. */
	static final class Scene {
		final List<Quad> quads = new ArrayList<>();
		final List<DrawnPatch> patches = new ArrayList<>();
		final List<int[]> commands = new ArrayList<>();

		static Scene read(FakeDevice fake, FarTerrainRenderer far, double cameraX, double cameraY, double cameraZ, Set<Long> covered) {
			Scene scene = new Scene();
			double fractionX = cameraX - Math.floor(cameraX), fractionY = cameraY - Math.floor(cameraY), fractionZ = cameraZ - Math.floor(cameraZ);
			int[] corners = new int[12];
			boolean patchesRead = false;
			for (int call = 0; call < fake.draws.size(); call++) {
				FakeDevice.Draw draw = fake.draws.get(call);
				GpuBuffer patchBuffer = null, quadBuffer = null;
				for (BufferBinding binding : draw.storage()) {
					if (binding.index() == 3)
						quadBuffer = binding.buffer();
					if (binding.index() == 4)
						patchBuffer = binding.buffer();
				}
				boolean whole = draw.program().endsWith("whole");
				if (!patchesRead) {
					ByteBuffer bytes = ByteBuffer.allocateDirect((int) patchBuffer.sizeBytes()).order(ByteOrder.nativeOrder());
					fake.readBuffer(patchBuffer, 0, bytes);
					for (int i = 0; i < far.patchesDrawnLastFrame(); i++) {
						int at = i * 48;
						int level = bytes.getInt(at + 12) & 255;
						scene.patches.add(new DrawnPatch(i, bytes.getInt(at) - fractionX, bytes.getInt(at + 4) - fractionY, bytes.getInt(at + 8) - fractionZ, level,
							new float[] {bytes.getFloat(at + 16), bytes.getFloat(at + 20), bytes.getFloat(at + 24)},
							new int[] {bytes.getInt(at + 32), bytes.getInt(at + 36), bytes.getInt(at + 40), bytes.getInt(at + 44)}));
					}
					patchesRead = true;
				}
				ByteBuffer quadBytes = ByteBuffer.allocateDirect((int) quadBuffer.sizeBytes()).order(ByteOrder.nativeOrder());
				fake.readBuffer(quadBuffer, 0, quadBytes);
				for (int[] command : draw.commands()) {
					int commandIndex = scene.commands.size();
					scene.commands.add(command);
					DrawnPatch patch = scene.patches.get(command[4]);
					int first = command[3] / 4, count = command[0] / 6;
					for (int q = first; q < first + count; q++) {
						int word0 = quadBytes.getInt(q * 16), word1 = quadBytes.getInt(q * 16 + 4), word2 = quadBytes.getInt(q * 16 + 8);
						FarQuads.corners(word0, word1, corners);
						double[] world = new double[12];
						// (with AETHERIS_FLOOR set, curtains end at that floor, as aetheris.farShortCurtains has them end)
						String floor = System.getenv("AETHERIS_FLOOR");
						for (int c = 0; c < 4; c++) {
							world[c * 3] = patch.originX + ((long) corners[c * 3] << patch.level);
							world[c * 3 + 1] = patch.originY + (floor != null && FarQuads.curtain(word1) ? Math.max(corners[c * 3 + 1], Integer.parseInt(floor)) : corners[c * 3 + 1]);
							world[c * 3 + 2] = patch.originZ + ((long) corners[c * 3 + 2] << patch.level);
						}
						scene.quads.add(new Quad(world, FarQuads.face(word0), FarQuads.curtain(word1), command[4], commandIndex, whole,
							(FarQuads.materialFlags(word2) & FarTile.MATERIAL_WATER) != 0, call));
					}
				}
			}
			return scene;
		}

		void measure(Matrix4f matrix, double cameraX, double cameraY, double cameraZ, Set<Long> covered, FarTerrainRenderer far) {
			float coverBlocks = far.coverBlocks(), reach = far.reachBlocks(), dissolve = far.dissolveBlocks(), band = far.bandShare();
			Raster raster = new Raster(matrix, WIDTH, HEIGHT);
			// the game's own terrain: the made-up world's ground at level 0 in the chunks it draws
			List<double[]> nearQuads = new ArrayList<>();
			List<Integer> nearFaces = new ArrayList<>();
			int fromPatchX = (int) Math.floor((cameraX - NEAR * 16 - 16) / 64), toPatchX = (int) Math.floor((cameraX + NEAR * 16 + 16) / 64);
			int fromPatchZ = (int) Math.floor((cameraZ - NEAR * 16 - 16) / 64), toPatchZ = (int) Math.floor((cameraZ + NEAR * 16 + 16) / 64);
			int[] corners = new int[12];
			for (int pz = fromPatchZ; pz <= toPatchZ; pz++)
				for (int px = fromPatchX; px <= toPatchX; px++) {
					FarTile[] tiles = new FarTile[FarMesher.INPUT_TILES * FarMesher.INPUT_TILES];
					for (int tz = 0; tz < FarMesher.INPUT_TILES; tz++)
						for (int tx = 0; tx < FarMesher.INPUT_TILES; tx++)
							tiles[tz * FarMesher.INPUT_TILES + tx] = DevFarSource.tile(new FarTileKey(0, px * FarMesher.TILES + tx - 1, pz * FarMesher.TILES + tz - 1));
					FarMesher.Mesh mesh = FarMesher.mesh(tiles);
					for (int q = 0; q < mesh.faceStarts()[FarMesher.CURTAINS]; q++) {
						FarQuads.corners(mesh.quads().getInt(q * 16), mesh.quads().getInt(q * 16 + 4), corners);
						double[] world = new double[12];
						for (int c = 0; c < 4; c++) {
							world[c * 3] = px * 64.0 + corners[c * 3] - cameraX;
							world[c * 3 + 1] = corners[c * 3 + 1] - cameraY;
							world[c * 3 + 2] = pz * 64.0 + corners[c * 3 + 2] - cameraZ;
						}
						nearQuads.add(world);
						nearFaces.add(FarQuads.face(mesh.quads().getInt(q * 16)));
					}
				}
			for (int i = 0; i < nearQuads.size(); i++) {
				int face = nearFaces.get(i);
				raster.quad(nearQuads.get(i), face, (x, y, z) -> isCovered(covered, cameraX + x - NORMALS[face][0] * 0.03, cameraZ + z - NORMALS[face][2] * 0.03), true);
			}
			float[] nearDepth = raster.depth.clone();

			// which patches can leave nothing out (FarTerrainRenderer.mayDiscard), and how far each is
			boolean[] curtained = new boolean[patches.size()], whole = new boolean[patches.size()];
			double[] nearestOf = new double[patches.size()];
			for (Quad quad : quads)
				curtained[quad.patch] |= quad.curtain;
			long wholeTriangles = 0;
			int wholePatches = 0;
			for (DrawnPatch patch : patches) {
				double size = FarMesher.COLUMNS << patch.level;
				double nearest = FarRings.nearest(0, 0, patch.originX, patch.originZ, size), farthest = FarRings.farthest(0, 0, patch.originX, patch.originZ, size);
				nearestOf[patch.index] = nearest;
				whole[patch.index] = !FarTerrainRenderer.mayDiscard(nearest, farthest, curtained[patch.index], coverBlocks, patch.fade[0], patch.fade[1], patch.fade[2],
					(patch.cells[0] | patch.cells[1]) != 0, band, dissolve);
				wholePatches += whole[patch.index] ? 1 : 0;
			}
			int disagree = 0;
			for (Quad quad : quads)
				disagree += quad.whole != whole[quad.patch] ? 1 : 0;
			if (disagree > 0)
				System.out.printf(Locale.ROOT, "  (the renderer chose the shader otherwise than worked out here for %,d quads)%n", disagree);
			for (Quad quad : quads)
				wholeTriangles += whole[quad.patch] ? 2 : 0;

			// far terrain, in the order it is drawn, with the shader's own rules for what it leaves out
			long back = 0, offScreen = 0, noCentre = 0, inCovered = 0, rasterised = 0, shadedEarly = 0, blocks = 0, quadsTotal = quads.size();
			long wholeRasterised = 0, wholePassed = 0, wholeBlocks = 0, otherBlocks = 0, otherPassedBlocks = 0, wholePassedBlocks = 0;
			long[] kindQuads = new long[3], kindPixels = new long[3], kindPassed = new long[3], kindShown = new long[3];
			for (Quad quad : quads) {
				DrawnPatch patch = patches.get(quad.patch);
				if (wholeInCovered(quad, covered, cameraX, cameraZ, coverBlocks))
					inCovered++;
				Raster.Counts counts = raster.quad(quad.corners, quad.face, (x, y, z) -> kept(quad, patch, x, y, z, cameraX, cameraY, cameraZ, covered, coverBlocks, reach, dissolve,
					band, raster.fragX, raster.fragY), true);
				if (counts.back())
					back++;
				else if (counts.outside())
					offScreen++;
				else if (counts.pixels() == 0)
					noCentre++;
				rasterised += counts.pixels();
				shadedEarly += counts.passed();
				int kind = quad.curtain ? 0 : quad.water ? 1 : 2;
				kindQuads[kind]++;
				kindPixels[kind] += counts.pixels();
				kindPassed[kind] += counts.passed();
				if (!counts.back() && !counts.outside() && counts.pixels() > 0)
					kindShown[kind]++;
				blocks += counts.blocks();
				if (whole[quad.patch]) {
					wholeRasterised += counts.pixels();
					wholePassed += counts.passed();
					wholeBlocks += counts.blocks();
					wholePassedBlocks += counts.passedBlocks();
				} else {
					otherBlocks += counts.blocks();
					otherPassedBlocks += counts.passedBlocks();
				}
			}
			String[] kinds = {"curtains", "water", "the rest"};
			for (int kind = 0; kind < 3; kind++)
				System.out.printf(Locale.ROOT, "  %s: %,d quads (%,d covering a pixel's centre), %,d fragments rasterised, %,d passing the depth test%n", kinds[kind], kindQuads[kind],
					kindShown[kind], kindPixels[kind], kindPassed[kind]);
			System.out.printf(Locale.ROOT, "  drawable without leaving anything out: %d of %d patches, %,d of %,d triangles (%.1f%%), %,d of %,d fragments rasterised (%.1f%%), %,d of %,d passing%n",
				wholePatches, patches.size(), wholeTriangles, quadsTotal * 2, 100.0 * wholeTriangles / Math.max(quadsTotal * 2, 1), wholeRasterised, rasterised,
				100.0 * wholeRasterised / Math.max(rasterised, 1), wholePassed, shadedEarly);
			System.out.printf(Locale.ROOT, "  2x2 blocks shaded: depth test before every shader %,d; every shader that may discard tested after it runs %,d; and the whole patches tested before %,d%n",
				wholePassedBlocks + otherPassedBlocks, wholeBlocks + otherBlocks, wholePassedBlocks + otherBlocks);
			// the same, the patches strictly nearest first
			Raster ordered = new Raster(matrix, WIDTH, HEIGHT);
			System.arraycopy(nearDepth, 0, ordered.depth, 0, nearDepth.length);
			List<Quad> byDistance = new ArrayList<>(quads);
			byDistance.sort(java.util.Comparator.comparingDouble(quad -> nearestOf[quad.patch]));
			long orderedPassed = 0;
			for (Quad quad : byDistance) {
				DrawnPatch patch = patches.get(quad.patch);
				orderedPassed += ordered.quad(quad.corners, quad.face, (x, y, z) -> kept(quad, patch, x, y, z, cameraX, cameraY, cameraZ, covered, coverBlocks, reach, dissolve, band,
					ordered.fragX, ordered.fragY), true).passed();
			}
			System.out.printf(Locale.ROOT, "  fragments passing the depth test when drawn: %,d in the order drawn, %,d with the patches strictly nearest first%n", shadedEarly, orderedPassed);
			long farPixels = 0;
			for (int i = 0; i < raster.depth.length; i++)
				if (raster.depth[i] < nearDepth[i])
					farPixels++;
			System.out.printf(Locale.ROOT, "  quads %,d: facing away %,d (%.1f%%), off the screen %,d (%.1f%%), covering no pixel's centre %,d (%.1f%%), wholly in the game's chunks %,d (%.1f%%)%n",
				quadsTotal, back, 100.0 * back / quadsTotal, offScreen, 100.0 * offScreen / quadsTotal, noCentre, 100.0 * noCentre / quadsTotal, inCovered, 100.0 * inCovered / quadsTotal);
			System.out.printf(Locale.ROOT, "  fragments: %,d rasterised (in %,d blocks of 2 by 2, %.2f fragments shaded a pixel rasterised), %,d passing the depth test when drawn, far terrain shows in %,d pixels (%.1f%% of the screen)%n",
				rasterised, blocks, 4.0 * blocks / Math.max(rasterised, 1), shadedEarly, farPixels, 100.0 * farPixels / (WIDTH * HEIGHT));

			// the occlusion test: each patch's box (and its curtains' apart) against the depth of the game's terrain alone, and
			// against the whole frame's (what the second test of two sees once the patches seen last frame are drawn)
			PyramidMirror nearPyramid = PyramidMirror.build(nearDepth, WIDTH, HEIGHT), framePyramid = PyramidMirror.build(raster.depth, WIDTH, HEIGHT);
			double[][] boxes = new double[patches.size() * 2][];
			long[] trianglesOf = new long[patches.size() * 2];
			for (Quad quad : quads) {
				int slot = quad.patch * 2 + (quad.curtain ? 1 : 0);
				double[] box = boxes[slot] == null ? boxes[slot] = new double[] {1e9, 1e9, 1e9, -1e9, -1e9, -1e9} : boxes[slot];
				for (int c = 0; c < 4; c++)
					for (int axis = 0; axis < 3; axis++) {
						box[axis] = Math.min(box[axis], quad.corners[c * 3 + axis]);
						box[axis + 3] = Math.max(box[axis + 3], quad.corners[c * 3 + axis]);
					}
				trianglesOf[slot] += 2;
			}
			long trianglesAll = 0, nearHiddenTriangles = 0, frameHiddenTriangles = 0;
			int nearHiddenPatches = 0, frameHiddenPatches = 0, curtainBoxes = 0;
			for (int i = 0; i < patches.size(); i++) {
				boolean nearAll = true, frameAll = true;
				for (int part = 0; part < 2; part++) {
					double[] box = boxes[i * 2 + part];
					if (box == null)
						continue;
					curtainBoxes += part;
					trianglesAll += trianglesOf[i * 2 + part];
					boolean byNear = nearPyramid.hidden(box, matrix, WIDTH, HEIGHT), byFrame = framePyramid.hidden(box, matrix, WIDTH, HEIGHT);
					nearHiddenTriangles += byNear ? trianglesOf[i * 2 + part] : 0;
					frameHiddenTriangles += byFrame ? trianglesOf[i * 2 + part] : 0;
					nearAll &= byNear;
					frameAll &= byFrame;
				}
				nearHiddenPatches += nearAll ? 1 : 0;
				frameHiddenPatches += frameAll ? 1 : 0;
			}
			System.out.printf(Locale.ROOT, "  occlusion: of %d patches (%d with curtains drawn), %d wholly hidden by the game's terrain (%,d triangles, %.1f%%), %d by the whole frame (%,d triangles, %.1f%%)%n",
				patches.size(), curtainBoxes, nearHiddenPatches, nearHiddenTriangles, 100.0 * nearHiddenTriangles / Math.max(trianglesAll, 1), frameHiddenPatches,
				frameHiddenTriangles, 100.0 * frameHiddenTriangles / Math.max(trianglesAll, 1));
		}
	}

	static final double[][] NORMALS = {{0, 1, 0}, {0, -1, 0}, {1, 0, 0}, {-1, 0, 0}, {0, 0, 1}, {0, 0, -1}};

	static boolean isCovered(Set<Long> covered, double x, double z) {
		return covered.contains(chunk((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4));
	}

	/** Whether every chunk the quad reaches into (a tenth of a block wider all round) is the game's, and all of it is near enough for that to be asked. */
	static boolean wholeInCovered(Quad quad, Set<Long> covered, double cameraX, double cameraZ, float coverBlocks) {
		double lowX = Double.MAX_VALUE, lowZ = Double.MAX_VALUE, highX = -Double.MAX_VALUE, highZ = -Double.MAX_VALUE;
		for (int c = 0; c < 4; c++) {
			lowX = Math.min(lowX, quad.corners[c * 3]);
			highX = Math.max(highX, quad.corners[c * 3]);
			lowZ = Math.min(lowZ, quad.corners[c * 3 + 2]);
			highZ = Math.max(highZ, quad.corners[c * 3 + 2]);
		}
		lowX -= 0.1;
		lowZ -= 0.1;
		highX += 0.1;
		highZ += 0.1;
		double farX = Math.max(Math.abs(lowX), Math.abs(highX)), farZ = Math.max(Math.abs(lowZ), Math.abs(highZ));
		if (Math.sqrt(farX * farX + farZ * farZ) >= coverBlocks)
			return false;
		for (int z = (int) Math.floor(cameraZ + lowZ) >> 4; z <= (int) Math.floor(cameraZ + highZ) >> 4; z++)
			for (int x = (int) Math.floor(cameraX + lowX) >> 4; x <= (int) Math.floor(cameraX + highX) >> 4; x++)
				if (!covered.contains(chunk(x, z)))
					return false;
		return true;
	}

	static double smoothstep(double edge0, double edge1, double x) {
		double t = Math.min(1, Math.max(0, (x - edge0) / (edge1 - edge0)));
		return t * t * (3 - 2 * t);
	}

	static double fract(double value) {
		return value - Math.floor(value);
	}

	/** far/terrain.frag's rules for leaving a fragment out, in doubles: whether this fragment is kept. */
	static boolean kept(Quad quad, DrawnPatch patch, double x, double y, double z, double cameraX, double cameraY, double cameraZ, Set<Long> covered, float coverBlocks,
		float reach, float dissolve, float band, double fragX, double fragY) {
		double[] normal = NORMALS[quad.face];
		double away = Math.sqrt(x * x + z * z);
		double insideX = cameraX + x - normal[0] * 0.03, insideZ = cameraZ + z - normal[2] * 0.03;
		if (away < coverBlocks) {
			if (isCovered(covered, insideX, insideZ))
				return false;
			if (quad.curtain && !isCovered(covered, insideX + normal[0] * 0.5, insideZ + normal[2] * 0.5))
				return false;
		} else if (quad.curtain) {
			return false;
		}
		double pixelNumber = fract(52.9829189 * fract(fragX * 0.06711056 + fragY * 0.00583715));
		double mine = patch.fade[2] * (1 - smoothstep(patch.fade[1], patch.fade[1] * (1 + band), away));
		if (pixelNumber >= mine)
			return false;
		if (patch.fade[0] > 0) {
			double scale = 1 << patch.level;
			double withinX = (x - patch.originX) / scale - normal[0] * 0.03, withinZ = (z - patch.originZ) / scale - normal[2] * 0.03;
			int cellX = Math.min(7, Math.max(0, (int) Math.floor(withinX / 8))), cellZ = Math.min(7, Math.max(0, (int) Math.floor(withinZ / 8)));
			int bit = cellZ * 8 + cellX;
			if (((bit < 32 ? patch.cells[0] >>> bit : patch.cells[1] >>> (bit - 32)) & 1) != 0) {
				int quarter = (cellX >> 2) | (cellZ >> 2) << 1;
				double arrived = (patch.cells[2] >>> (quarter * 8) & 255) / 255.0;
				double theirs = arrived * (1 - smoothstep(patch.fade[0], patch.fade[0] * (1 + band), away));
				if (pixelNumber < theirs - 0.8 * theirs * (1 - theirs))
					return false;
			}
		}
		return !(away > dissolve && pixelNumber > 1 - smoothstep(dissolve, reach, away));
	}

	/** A place relative to the camera, for a fragment's rules. */
	@FunctionalInterface
	interface FragmentRule {
		boolean kept(double x, double y, double z);
	}

	/** A small rasteriser of quads into a depth buffer: pixel centres, depth tested nearer or equal, back faces dropped. */
	static final class Raster {
		final Matrix4f matrix;
		final int width, height;
		final float[] depth;
		/** The fragment being looked at, as gl_FragCoord has it (from the bottom left, at the pixel's middle). */
		double fragX, fragY;

		record Counts(boolean back, boolean outside, int pixels, int passed, int blocks, int passedBlocks) {}

		Raster(Matrix4f matrix, int width, int height) {
			this.matrix = matrix;
			this.width = width;
			this.height = height;
			depth = new float[width * height];
			java.util.Arrays.fill(depth, 1);
		}

		/**
		 * Rasterises a quad (corners in far/quad.glsl's order, relative to the camera), writing depth where the rule keeps
		 * the fragment and the depth test passes.
		 *
		 * @param test whether to test and write depth (otherwise only counted)
		 */
		Counts quad(double[] corners, int face, FragmentRule rule, boolean test) {
			double[] normal = NORMALS[face];
			if (normal[0] * corners[0] + normal[1] * corners[1] + normal[2] * corners[2] >= 0)
				return new Counts(true, false, 0, 0, 0, 0);
			double[][] clip = new double[4][];
			for (int c = 0; c < 4; c++) {
				double x = corners[c * 3], y = corners[c * 3 + 1], z = corners[c * 3 + 2];
				clip[c] = new double[] {matrix.m00() * x + matrix.m10() * y + matrix.m20() * z + matrix.m30(), matrix.m01() * x + matrix.m11() * y + matrix.m21() * z + matrix.m31(),
					matrix.m02() * x + matrix.m12() * y + matrix.m22() * z + matrix.m32(), matrix.m03() * x + matrix.m13() * y + matrix.m23() * z + matrix.m33()};
			}
			// off the screen: every corner beyond one plane of the view
			for (int axis = 0; axis < 3; axis++)
				for (int sign = -1; sign <= 1; sign += 2) {
					boolean all = true;
					for (int c = 0; c < 4 && all; c++)
						all = sign * clip[c][axis] > clip[c][3];
					if (all)
						return new Counts(false, true, 0, 0, 0, 0);
				}
			for (int c = 0; c < 4; c++)
				if (clip[c][3] < 0.05)
					return new Counts(false, false, 0, 0, 0, 0);
			int[] totals = new int[2];
			Set<Long> blocks = new HashSet<>(), passedBlocks = new HashSet<>();
			triangle(clip, corners, 0, 1, 2, rule, test, totals, blocks, passedBlocks);
			triangle(clip, corners, 0, 2, 3, rule, test, totals, blocks, passedBlocks);
			return new Counts(false, false, totals[0], totals[1], blocks.size(), passedBlocks.size());
		}

		private void triangle(double[][] clip, double[] corners, int a, int b, int c, FragmentRule rule, boolean test, int[] totals, Set<Long> blocks, Set<Long> passedBlocks) {
			int[] ids = {a, b, c};
			double[] sx = new double[3], sy = new double[3], sz = new double[3], iw = new double[3];
			for (int i = 0; i < 3; i++) {
				double[] p = clip[ids[i]];
				sx[i] = (p[0] / p[3] * 0.5 + 0.5) * width;
				sy[i] = (p[1] / p[3] * 0.5 + 0.5) * height;
				sz[i] = p[2] / p[3] * 0.5 + 0.5;
				iw[i] = 1 / p[3];
			}
			double area = (sx[1] - sx[0]) * (sy[2] - sy[0]) - (sx[2] - sx[0]) * (sy[1] - sy[0]);
			if (area == 0)
				return;
			int fromX = Math.max(0, (int) Math.ceil(Math.min(sx[0], Math.min(sx[1], sx[2])) - 0.5)), toX = Math.min(width - 1, (int) Math.floor(Math.max(sx[0], Math.max(sx[1], sx[2])) - 0.5));
			int fromY = Math.max(0, (int) Math.ceil(Math.min(sy[0], Math.min(sy[1], sy[2])) - 0.5)), toY = Math.min(height - 1, (int) Math.floor(Math.max(sy[0], Math.max(sy[1], sy[2])) - 0.5));
			for (int py = fromY; py <= toY; py++)
				for (int px = fromX; px <= toX; px++) {
					double cx = px + 0.5, cy = py + 0.5;
					double w0 = ((sx[1] - cx) * (sy[2] - cy) - (sx[2] - cx) * (sy[1] - cy)) / area;
					double w1 = ((sx[2] - cx) * (sy[0] - cy) - (sx[0] - cx) * (sy[2] - cy)) / area;
					double w2 = 1 - w0 - w1;
					if (w0 < 0 || w1 < 0 || w2 < 0)
						continue;
					totals[0]++;
					blocks.add((long) (py >> 1) << 32 | px >> 1);
					double d = w0 * sz[0] + w1 * sz[1] + w2 * sz[2];
					int at = py * width + px;
					if (test && d > depth[at])
						continue;
					totals[1]++;
					passedBlocks.add((long) (py >> 1) << 32 | px >> 1);
					// the place, perspective correct
					double p0 = w0 * iw[0], p1 = w1 * iw[1], p2 = w2 * iw[2], sum = p0 + p1 + p2;
					double x = (p0 * corners[ids[0] * 3] + p1 * corners[ids[1] * 3] + p2 * corners[ids[2] * 3]) / sum;
					double y = (p0 * corners[ids[0] * 3 + 1] + p1 * corners[ids[1] * 3 + 1] + p2 * corners[ids[2] * 3 + 1]) / sum;
					double z = (p0 * corners[ids[0] * 3 + 2] + p1 * corners[ids[1] * 3 + 2] + p2 * corners[ids[2] * 3 + 2]) / sum;
					fragX = cx;
					fragY = cy;
					if (rule != null && !rule.kept(x, y, z))
						continue;
					if (test)
						depth[at] = (float) d;
				}
		}
	}
}
