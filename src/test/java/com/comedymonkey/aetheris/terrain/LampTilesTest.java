package com.comedymonkey.aetheris.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

/**
 * The lights the light in the air goes through in each tile of its picture (LampTiles, review SH13): every pixel whose line
 * of sight passes through a light's reach, by the test sky/volumetric.frag's lampGlow makes first, finds that light's bit
 * in its tile, so exactly the same lights glow; and the shader reads the bits as they are written.
 */
class LampTilesTest {
	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");

	@Test
	void everyPixelWhoseLineOfSightPassesThroughALightsReachFindsItsBit() {
		for (int[] size : new int[][] {{1920, 1080}, {3840, 2160}, {1281, 721}}) {
			int frameWidth = size[0], frameHeight = size[1], width = Math.max(1, frameWidth / 2), height = Math.max(1, frameHeight / 2);
			Random random = new Random(frameWidth);
			for (int turn = 0; turn < 6; turn++) {
				Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70 + turn * 5), (float) frameWidth / frameHeight, 0.05f, 2000f);
				Matrix4f viewProjection = projection.mul(new Matrix4f().rotateX((float) (random.nextDouble() - 0.5)).rotateY((float) (random.nextDouble() * 6.28)),
					new Matrix4f());
				Matrix4f inverse = viewProjection.invert(new Matrix4f());
				float[][] lights = new float[63][];
				LampTiles tiles = new LampTiles();
				tiles.begin(frameWidth, frameHeight, width, height);
				for (int i = 0; i < lights.length; i++) {
					// (some round the camera, the eye inside their reach, and some close beside it)
					float spread = i < 4 ? 1.5f : i < 12 ? 8 : 60;
					lights[i] = new float[] {(float) (random.nextDouble() - 0.5) * 2 * spread, (float) (random.nextDouble() - 0.5) * spread,
						(float) (random.nextDouble() - 0.5) * 2 * spread, 1 + (float) random.nextDouble() * 14};
					tiles.add(i, viewProjection, lights[i][0], lights[i][1], lights[i][2], lights[i][3]);
				}
				int found = 0;
				for (int n = 0; n < 20_000; n++) {
					int x = random.nextInt(width), y = random.nextInt(height);
					// the line of sight as the pass makes it: its place on the screen, unprojected
					Vector4f clip = new Vector4f(((x + 0.5f) / width) * 2 - 1, ((y + 0.5f) / height) * 2 - 1, 0.5f, 1).mul(inverse);
					float dx = clip.x / clip.w, dy = clip.y / clip.w, dz = clip.z / clip.w, length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
					dx /= length;
					dy /= length;
					dz /= length;
					for (int i = 0; i < lights.length; i++) {
						float[] one = lights[i];
						float along = one[0] * dx + one[1] * dy + one[2] * dz;
						float aside = Math.max(one[0] * one[0] + one[1] * one[1] + one[2] * one[2] - along * along, 0);
						if (aside >= one[3] * one[3])
							continue;
						float span = (float) Math.sqrt(one[3] * one[3] - aside);
						// (from the eye on: a reach wholly behind it is passed by)
						if (along + span <= 0)
							continue;
						found++;
						assertTrue(tiles.holds(x, y, i), "light " + i + " is seen from pixel " + x + ", " + y + " of " + width + " by " + height);
					}
				}
				assertTrue(found > 1000, "the lights are seen from many pixels: " + found);
			}
		}
	}

	@Test
	void aLightOutOfViewIsInNoTileAndOneRoundTheEyeIsInAll() {
		Matrix4f viewProjection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9, 0.05f, 2000f);
		LampTiles tiles = new LampTiles();
		tiles.begin(1920, 1080, 960, 540);
		// (the camera looks down -z: one far behind it, one round it)
		tiles.add(5, viewProjection, 0, 0, 80, 10);
		tiles.add(40, viewProjection, 0.3f, -0.2f, 0.1f, 6);
		for (int y = 0; y < 540; y += 37)
			for (int x = 0; x < 960; x += 41) {
				assertFalse(tiles.holds(x, y, 5));
				assertTrue(tiles.holds(x, y, 40));
			}
		assertEquals(30, tiles.columns());
		assertEquals(17, tiles.rows());
		assertEquals(30 * 17 * 8, tiles.bytes().remaining(), "two texels of four bytes a tile");
	}

	@Test
	void theShaderReadsTheBitsAsTheyAreWrittenAndIsGivenThemWhereItLooks() throws IOException {
		String air = Files.readString(SHADERS.resolve("sky/volumetric.frag")).replaceAll("\\s+", " ");
		assertTrue(air.contains("const int LAMP_TILE = " + LampTiles.TILE + ";"));
		assertTrue(air.contains("ivec2 tile = ivec2(gl_FragCoord.xy) / LAMP_TILE;"));
		assertTrue(air.contains("uvec2 seen = uvec2(low.r | low.g << 8u | low.b << 16u | low.a << 24u, high.r | high.g << 8u | high.b << 16u | high.a << 24u);"));
		assertTrue(air.contains("texelFetch(uLampTiles, ivec2(tile.x * 2, tile.y), 0)") && air.contains("texelFetch(uLampTiles, ivec2(tile.x * 2 + 1, tile.y), 0)"));
		// (the first test of the loop, which LampTiles answers for)
		assertTrue(air.contains("float along = dot(at, direction); float aside = max(dot(at, at) - along * along, 0.0); if (aside >= reach * reach) continue;"));
		// a light's bit, low byte first in its number
		LampTiles tiles = new LampTiles();
		tiles.begin(64, 64, 32, 32);
		tiles.add(37, new Matrix4f().perspective(1.2f, 1, 0.05f, 100f), 0, 0, 0.1f, 5);
		int high = tiles.bytes().get(4) & 0xFF | (tiles.bytes().get(5) & 0xFF) << 8 | (tiles.bytes().get(6) & 0xFF) << 16 | (tiles.bytes().get(7) & 0xFF) << 24;
		assertEquals(1 << 5, high);
		assertEquals(0, tiles.bytes().getInt(0));
		// the renderer: the same lights, in the same order, from where the frame's numbers put them
		String renderer = Files.readString(Path.of(System.getProperty("aetheris.mainSources"), "com/comedymonkey/aetheris/terrain/TerrainRenderer.java")).replaceAll("\\s+", " ");
		assertTrue(renderer.contains("lampTiles.add(i, matrix, (float) (lights.lightPlace[i * 3] - view.cameraX()), (float) (lights.lightPlace[i * 3 + 1] - view.cameraY()), "
			+ "(float) (lights.lightPlace[i * 3 + 2] - view.cameraZ()), lights.lightLook[i * 4]);"));
		String chosen = Files.readString(Path.of(System.getProperty("aetheris.mainSources"), "com/comedymonkey/aetheris/terrain/ChosenLights.java")).replaceAll("\\s+", " ");
		assertTrue(chosen.contains("u.putFloat(FrameUniforms.LIGHT_PLACE + i * 16, (float) (lightPlace[i * 3] - view.cameraX()))"));
		assertTrue(chosen.contains(".putFloat(FrameUniforms.LIGHT_PLACE + 12 + i * 16, lightLook[i * 4]);"));
		assertTrue(renderer.contains("asked.add(bound(PassBindings.FOR_SHAFTS, 5, lampTiles(view), layerSampler));"));
		assertTrue(TerrainRenderer.volumetricDefines().containsKey("AIR_LAMP_TILES") == TerrainRenderer.AIR_LAMP_TILES);
		assertTrue(TerrainRenderer.volumetricDefines().containsKey("HAZE_DRIFT_ANCHORS") == TerrainRenderer.HAZE_DRIFT_ANCHORS);
	}
}
