package com.comedymonkey.aetheris.exposure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.testing.FakeDevice;

/**
 * The exposure meter without a graphics card: what it makes and when, how many work groups it asks for, which
 * measurement is read when (steps of the game's time, not frames), and that the CPU waits only for a fence frames old.
 * The device is the fake one, with the GPU's part played here: the copy pass writes a histogram whose brightness says
 * which measurement it is.
 */
class ExposureMeterTest {
	private static final GlslPreprocessor.SourceLoader SHADERS = path -> Optional.of("#version 460 core\nvoid main() {}\n");

	private static final class Rig implements AutoCloseable {
		final FakeDevice fake = new FakeDevice(new MemoryBudget(1L << 30));
		final ExposureMeter meter;
		/** The bin the next measurement's histogram has all its weight in. */
		int nextBin;
		/** Whether fences made from now on say at first that the GPU has not got there. */
		boolean slowFences;
		int awaited;
		final List<int[]> histogramGroups = new ArrayList<>();

		Rig() {
			GfxDevice device = (GfxDevice) Proxy.newProxyInstance(GfxDevice.class.getClassLoader(), new Class<?>[] {GfxDevice.class}, (proxy, method, arguments) -> {
				Object result;
				try {
					result = method.invoke(fake, arguments);
				} catch (InvocationTargetException e) {
					throw e.getCause();
				}
				if (method.getName().equals("dispatchCompute") && arguments.length == 8) {
					String program = ((GpuProgram) arguments[0]).label();
					@SuppressWarnings("unchecked")
					List<BufferBinding> buffers = (List<BufferBinding>) arguments[1];
					if (program.equals("exposure/histogram"))
						histogramGroups.add(new int[] {(int) arguments[5], (int) arguments[6]});
					else if (program.equals("exposure/take")) {
						ByteBuffer taken = buffers.get(1).buffer().mapped();
						for (int i = 0; i < ExposureMeter.BINS; i++)
							taken.putInt(i * Integer.BYTES, i == nextBin ? 1000 : 0);
					}
				}
				if (method.getName().equals("createFence") && slowFences) {
					GpuFence real = (GpuFence) result;
					return new GpuFence() {
						@Override
						public boolean isSignaled() {
							return false;
						}

						@Override
						public boolean await(long timeoutNanos) {
							awaited++;
							return true;
						}

						@Override
						public String label() {
							return real.label();
						}

						@Override
						public void close() {
							real.close();
						}
					};
				}
				return result;
			});
			meter = new ExposureMeter(device, SHADERS);
		}

		/** One frame's measurement at this game time, its histogram all in this bin. */
		void measure(double instant, int bin) {
			nextBin = bin;
			meter.measure(7, 1920, 1080, 0.5f, instant);
		}

		@Override
		public void close() {
			meter.close();
			assertEquals(List.of(), fake.leaked(), "left behind on the device");
		}
	}

	private static int binOf(ExposureMeter.Reading reading) {
		for (int i = 0; i < reading.bins().length; i++)
			if (reading.bins()[i] != 0)
				return i;
		return -1;
	}

	@Test
	void nothingIsMadeOrRunUntilTheFirstMeasurement() {
		try (Rig rig = new Rig()) {
			assertEquals(List.of(), rig.fake.leaked());
			assertNull(rig.meter.take(1.0));
			rig.meter.endFrame();
			assertEquals(0, rig.fake.computeDispatches);
			assertTrue(!rig.meter.made());
			rig.measure(1.0, 50);
			assertTrue(rig.meter.made());
			assertEquals(2, rig.fake.computeDispatches);
		}
	}

	@Test
	void theWholePictureIsMeteredInBlocksOfTwoByTwo() {
		try (Rig rig = new Rig()) {
			rig.meter.measure(7, 3840, 2160, 0.62f, 1.0);
			rig.meter.measure(7, 1279, 719, 0.62f, 2.0);
			// 1920 by 1080 samples in groups of 16 by 16; and an odd size rounded up, so its last row and column are metered
			assertEquals(List.of(120, 68), List.of(rig.histogramGroups.get(0)[0], rig.histogramGroups.get(0)[1]));
			assertEquals(List.of(40, 23), List.of(rig.histogramGroups.get(1)[0], rig.histogramGroups.get(1)[1]));
		}
	}

	@Test
	void aMeasurementIsReadFourStepsOfGameTimeLater() {
		try (Rig rig = new Rig()) {
			for (int step = 0; step < 10; step++) {
				double instant = step * 0.05;
				ExposureMeter.Reading reading = rig.meter.take(instant);
				if (step < ExposureMeter.LAG) {
					assertNull(reading, "step " + step);
				} else {
					assertNotNull(reading, "step " + step);
					assertEquals(step - ExposureMeter.LAG, binOf(reading), "the measurement read at step " + step);
					assertEquals(0.5f, reading.exposure());
				}
				rig.measure(instant, step);
			}
		}
	}

	@Test
	void ofTheFramesDrawnAtOneMomentOnlyTheLastIsRead() {
		// a recording waiting for its terrain draws several frames at one moment of the game's time, as many as the
		// terrain takes, which is not the same from one recording to the next; and a paused game draws any number
		for (int waiting : new int[] {1, 3, 7}) {
			try (Rig rig = new Rig()) {
				List<Integer> read = new ArrayList<>();
				int frame = 0;
				for (int step = 0; step < 8; step++) {
					int frames = step == 2 ? waiting : 1;
					for (int i = 0; i < frames; i++) {
						ExposureMeter.Reading reading = rig.meter.take(step);
						if (reading != null)
							read.add(binOf(reading));
						// the bin says which step it is, and which frame of that step (the last is the step's own picture)
						rig.measure(step, i == frames - 1 ? step : 100 + frame);
						frame++;
					}
				}
				assertEquals(List.of(0, 1, 2, 3), read, "with " + waiting + " frames at step 2");
			}
		}
	}

	@Test
	void forgottenMeasurementsAreNotRead() {
		try (Rig rig = new Rig()) {
			for (int step = 0; step < 6; step++) {
				rig.meter.take(step);
				rig.measure(step, step);
			}
			rig.meter.forget();
			for (int step = 6; step < 6 + ExposureMeter.LAG; step++) {
				assertNull(rig.meter.take(step), "step " + step);
				rig.measure(step, step);
			}
			assertEquals(6, binOf(rig.meter.take(6 + ExposureMeter.LAG)));
		}
	}

	@Test
	void whenNothingIsReadForAWhileTheOldestGiveWay() {
		try (Rig rig = new Rig()) {
			for (int step = 0; step < 20; step++)
				rig.measure(step, step);
			// four of the last measurements before step 20 wait; the one read is four steps back
			assertEquals(16, binOf(rig.meter.take(20)));
		}
	}

	@Test
	void theCpuWaitsOnlyForAFenceFramesOldAndCountsIt() {
		try (Rig rig = new Rig()) {
			rig.slowFences = true;
			for (int step = 0; step < ExposureMeter.LAG; step++)
				rig.measure(step, step);
			assertEquals(0, rig.awaited, "nothing waited for while measuring");
			assertEquals(0, binOf(rig.meter.take(ExposureMeter.LAG)));
			assertEquals(1, rig.awaited);
			assertTrue(rig.meter.describe().contains("1 waited for"), rig.meter.describe());
		}
	}

	@Test
	void releasedItLeavesNothingAndIsMadeAgainWhenNext() {
		try (Rig rig = new Rig()) {
			for (int step = 0; step < 3; step++)
				rig.measure(step, step);
			rig.meter.release();
			assertEquals(List.of(), rig.fake.leaked());
			assertTrue(!rig.meter.made());
			rig.measure(3, 3);
			assertTrue(rig.meter.made());
		}
	}

	@Test
	void aReadingSaysHowBrightTheSceneWasBeforeExposure() {
		long[] bins = new long[ExposureMeter.BINS];
		bins[64] = 1000;
		double middle = ExposureMeter.LOG2_LOW + 64.5 * (ExposureMeter.LOG2_HIGH - ExposureMeter.LOG2_LOW) / ExposureMeter.BINS;
		// drawn at an exposure of a half, the scene was twice as bright as the picture says: one stop
		assertEquals(middle + 1, new ExposureMeter.Reading(bins, 0.5f).sceneLog2(), 1e-9);
		assertTrue(Double.isNaN(new ExposureMeter.Reading(new long[ExposureMeter.BINS], 0.5f).sceneLog2()));
	}

	/**
	 * Where there is no compute the CPU adds the histogram up from a picture of bins (shaders/exposure/meter.frag): four
	 * samples to a pixel, each counted with the weight the compute pass gives it, and a byte that is no bin passed over.
	 */
	@Test
	void aPictureOfBinsAddsUpToTheHistogramTheComputePassMakes() {
		// a picture 12 by 4 pixels: 6 samples across (two pixels of the target, the last two bytes of the second no sample), 2 up
		int width = 12, height = 4, samplesX = 6, samplesY = 2;
		java.nio.ByteBuffer pixels = java.nio.ByteBuffer.allocateDirect(2 * samplesY * 4);
		for (int y = 0; y < samplesY; y++)
			for (int x = 0; x < 8; x++)
				pixels.put((y * 2) * 4 + x, (byte) (x < samplesX ? (x == 0 ? 5 : 90) : 255));
		long[] bins = new long[ExposureMeter.BINS];
		ExposureMeter.addUp(pixels, samplesX, samplesY, width, height, bins);
		long[] expected = new long[ExposureMeter.BINS];
		for (int y = 0; y < samplesY; y++)
			for (int x = 0; x < samplesX; x++) {
				// (as shaders/exposure/histogram.comp: the corner the sample's four pixels share, as an offset from the middle)
				float offsetX = (x * 2 + 1) * 2f / width - 1, offsetY = (y * 2 + 1) * 2f / height - 1;
				expected[x == 0 ? 5 : 90] += Math.round((1 - 0.375f * (offsetX * offsetX + offsetY * offsetY)) * 64);
			}
		org.junit.jupiter.api.Assertions.assertArrayEquals(expected, bins);
		long counted = 0;
		for (long each : bins)
			counted += each;
		org.junit.jupiter.api.Assertions.assertTrue(counted > 12 * 16 && counted <= 12 * 64, "twelve samples, each between a quarter and the whole of the weight: " + counted);
	}

	/** The drawn meter finds a sample's bin by the very lines the compute pass does, and gives the middle the same weight. */
	@Test
	void theDrawnMetersBinsAreFoundByTheComputePasssLines() throws java.io.IOException {
		java.nio.file.Path shaders = com.comedymonkey.aetheris.testing.GlslCompiling.ROOT.resolve("exposure");
		java.util.List<String> compute = java.nio.file.Files.readAllLines(shaders.resolve("histogram.comp")).stream().map(String::strip).toList();
		java.util.List<String> drawn = java.nio.file.Files.readAllLines(shaders.resolve("meter.frag")).stream().map(String::strip).toList();
		for (String line : java.util.List.of("const vec3 LUMA = vec3(0.299, 0.587, 0.114);", "vec2 corner = vec2(gl_GlobalInvocationID.xy) * 2.0 + 1.0;",
			"if (corner.x - 1.0 < uSize.x && corner.y - 1.0 < uSize.y) {", "float weight = 1.0 - 0.375 * dot(offset, offset);"))
			org.junit.jupiter.api.Assertions.assertTrue(compute.contains(line), "exposure/histogram.comp no longer has: " + line);
		for (String line : java.util.List.of("const vec3 LUMA = vec3(0.299, 0.587, 0.114);", "vec2 place = corner * uSize.zw;",
			"vec3 shown = textureLod(uPicture, place, 0.0).rgb;", "vec3 light = -log(max(1.0 - pow(shown, vec3(2.2)), vec3(1.0e-3)));",
			"float brightness = dot(light, LUMA);",
			"int bin = brightness > 0.0 ? clamp(int(floor((log2(brightness) - LOG2_LOW) * (float(BINS) / (LOG2_HIGH - LOG2_LOW)))), 0, BINS - 1) : 0;")) {
			org.junit.jupiter.api.Assertions.assertTrue(compute.contains(line), "exposure/histogram.comp no longer has: " + line);
			org.junit.jupiter.api.Assertions.assertTrue(drawn.contains(line), "exposure/meter.frag has not: " + line);
		}
	}
}
