package com.comedymonkey.aetheris.far.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The cover's bits (FarCover; review FAR8): each question asked a word at a time gives what asking the bits one at a time
 * gives, wherever the run begins and however it wraps round; they are written as the shaders read them; and the renderer,
 * bringing them up to date by what has changed, keeps them as working them out afresh from every chunk would.
 */
class FarCoverTest {
	/** Bits the old way, one at a time, in the layout the shaders read. */
	private static boolean bit(int[] words, long x, long z) {
		int at = (int) (z & 127) * 128 + (int) (x & 127);
		return (words[at >> 5] >>> (at & 31) & 1) != 0;
	}

	@Test
	void eachQuestionAWordAtATimeIsTheAnswerOfTheBitsOneAtATime() {
		Random random = new Random(11);
		for (int round = 0; round < 40; round++) {
			FarCover cover = new FarCover();
			int[] words = new int[512];
			// some rounds nearly empty, some nearly full, so that "all" and "any" both go each way
			double share = round % 4 == 0 ? 0.02 : round % 4 == 1 ? 0.98 : random.nextDouble();
			for (int z = 0; z < 128; z++)
				for (int x = 0; x < 128; x++)
					if (random.nextDouble() < share) {
						// (anywhere in the world: the bits wrap round)
						int worldX = x + 128 * (random.nextInt(9) - 4), worldZ = z + 128 * (random.nextInt(9) - 4);
						assertTrue(cover.set(worldX, worldZ, true));
						words[(z * 128 + x) >> 5] |= 1 << (z * 128 + x & 31);
					}
			ByteBuffer written = ByteBuffer.allocateDirect(2048).order(ByteOrder.nativeOrder());
			cover.write(written);
			for (int i = 0; i < 512; i++)
				assertEquals(words[i], written.getInt(i * 4), "written as the shaders read it");
			for (int ask = 0; ask < 400; ask++) {
				long line = random.nextInt(400) - 200, other = random.nextInt(400) - 200, from = random.nextInt(600) - 300;
				long to = from + random.nextInt(ask % 10 == 0 ? 300 : 40) - 1;
				boolean all = true, any = false, cutRows = false, cutColumns = false;
				for (long at = from; at <= to; at++) {
					all &= bit(words, at, line);
					any |= bit(words, at, line);
					cutRows |= !bit(words, at, line) && bit(words, at, other);
					cutColumns |= !bit(words, line, at) && bit(words, other, at);
				}
				assertEquals(all, cover.allInRow(line, from, to), "all of row " + line + " from " + from + " to " + to);
				assertEquals(any, cover.anyInRow(line, from, to), "any");
				assertEquals(cutRows, cover.cut(false, line, other, from, to), "cut along a row");
				assertEquals(cutColumns, cover.cut(true, line, other, from, to), "cut along a column");
				assertEquals(bit(words, from, line), cover.covered((int) from, (int) line));
			}
			// cleared one by one, the columns follow the rows
			for (int z = 0; z < 128; z++)
				for (int x = 0; x < 128; x++)
					if (bit(words, x, z) && random.nextBoolean()) {
						assertTrue(cover.set(x, z, false));
						words[(z * 128 + x) >> 5] &= ~(1 << (z * 128 + x & 31));
					}
			for (int ask = 0; ask < 100; ask++) {
				long line = random.nextInt(128), other = random.nextInt(128), from = random.nextInt(128), to = from + random.nextInt(130);
				boolean cutColumns = false;
				for (long at = from; at <= to; at++)
					cutColumns |= !bit(words, line, at) && bit(words, other, at);
				assertEquals(cutColumns, cover.cut(true, line, other, from, to), "the columns cleared with the rows");
			}
		}
	}

	@Test
	void theRendererKeepsTheBitsAsWorkingThemOutAfreshWould() throws InterruptedException {
		FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 31));
		try (FarTerrainRenderer far = new FarTerrainRenderer(fake, path -> Optional.of("#version 460 core\nvoid main() {}\n"));
			DevFarSource source = new DevFarSource()) {
			far.want(source, true, 1, 8, 16, 384);
			Random random = new Random(7);
			int[][] sections = new int[40][40];
			double x = 8, z = 8;
			for (int frame = 0; frame < 160; frame++) {
				// sections stored and released round the camera, a chunk at a time (one released and stored again in a frame too)
				for (int change = 0; change < 30; change++) {
					int cx = random.nextInt(40), cz = random.nextInt(40);
					if (sections[cx][cz] > 0 && random.nextInt(3) == 0) {
						far.nearChunk(cx - 20, cz - 20, -1);
						sections[cx][cz]--;
					} else {
						far.nearChunk(cx - 20, cz - 20, 1);
						sections[cx][cz]++;
					}
				}
				// and now and then into another chunk, or far enough that some chunks fall out of what the bits can tell apart
				if (frame % 7 == 0)
					x += 16 * (random.nextInt(3) - 1);
				if (frame == 80)
					z += 16 * 60;
				if (frame == 100)
					z -= 16 * 60;
				far.frame(x, 70, z);
				assertTrue(far.coverAsWorkedOutAfresh(), "frame " + frame);
				Thread.sleep(random.nextInt(20));
			}
			// once everything has waited out its while
			Thread.sleep(400);
			far.frame(x, 70, z);
			assertTrue(far.coverAsWorkedOutAfresh(), "at the end");
		}
	}
}
