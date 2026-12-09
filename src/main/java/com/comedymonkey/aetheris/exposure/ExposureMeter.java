package com.comedymonkey.aetheris.exposure;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.comedymonkey.aetheris.diag.StageTimings;
import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * The exposure meter (docs/phases/13-automatic-exposure.md): measures how bright the finished picture of the world is,
 * once a frame, on the GPU, and hands the measurement back to the CPU some frames later without the CPU waiting for it.
 * <p>
 * Two compute passes: a histogram of the picture's brightness (shaders/exposure/histogram.comp), and a copy of it into
 * one of a few buffers the CPU can read, with a fence after it (shaders/exposure/take.comp). A measurement is read
 * {@link #LAG} steps of the game's time after it was made. Steps, not frames: of the frames drawn at one moment of the
 * game's time (a paused game, a recording waiting for its terrain before it takes a picture) only the last is kept, so
 * which measurement is read at which moment depends on the game's time alone, and a recording made at a fixed step of
 * game time reads the same measurements however fast it is made. Four steps back the GPU has finished the measurement
 * in all but the rarest frame (the driver lets the CPU run at most three frames ahead); should it not have, the wait is
 * for work frames old, and it is counted in the report.
 * <p>
 * Nothing is made until the first measurement, and {@link #release} lets go of all of it: with automatic exposure off,
 * nothing of this exists and nothing runs.
 * <p>
 * Where there is no compute (OpenGL 4.1, a Mac) one fragment pass (shaders/exposure/meter.frag) writes each sample's bin
 * to a small picture, four samples to a pixel; that picture is copied to the buffer the CPU reads, and the CPU adds the
 * histogram up from it, with the weights the compute pass gives. The samples, their bins and their weights are the same,
 * so the reading is.
 */
public final class ExposureMeter implements AutoCloseable {
	/**
	 * The histogram's bins, and the brightness they cover: the base-2 logarithm of a pixel's light before it was fitted
	 * to the screen, times the exposure it was drawn with. The darkest value an 8-bit picture can hold above black is
	 * about -17.6, the brightest the curve can say apart about +2.3.
	 */
	public static final int BINS = 128;
	public static final float LOG2_LOW = -18, LOG2_HIGH = 3;
	/** A sample's weight at the middle of the picture, in whole units (a quarter of it in the corners); shaders/exposure/histogram.comp. */
	static final int CENTRE_WEIGHT = 64;
	/** How many steps of the game's time after it was made a measurement is read. */
	public static final int LAG = 4;
	private static final int SLOTS = LAG + 1;
	/** Each work group meters 16 by 16 samples, each the average of a block of 2 by 2 pixels. */
	private static final int GROUP = 16, BLOCK = 2;
	/** How long reading a measurement may wait for the GPU before it is given up as lost. */
	private static final long WAIT_LIMIT_NANOS = 1_000_000_000L;
	private static final int UNIFORM_BYTES = 16;

	/**
	 * One measurement: the histogram's weights, darkest first, and the exposure the picture was drawn with.
	 */
	public record Reading(long[] bins, float exposure) {
		/** How bright the scene was, before exposure, in the meter's units (EyeAdaptation); NaN when nothing was metered. */
		public double sceneLog2() {
			return EyeAdaptation.trimmedMeanLog2(bins, LOG2_LOW, LOG2_HIGH) - EyeAdaptation.log2(exposure);
		}
	}

	/** One of the buffers a measurement is read from, and what is waiting in it. */
	private static final class Slot {
		final GpuBuffer taken;
		GpuFence fence;
		float exposure;
		double instant;

		Slot(GpuBuffer taken) {
			this.taken = taken;
		}
	}

	private final GfxDevice device;
	private final GlslPreprocessor.SourceLoader shaders;
	/** Whether the bins are drawn to a picture the CPU adds up (shaders/exposure/meter.frag), where there is no compute. */
	private final boolean drawn;
	private GpuProgram histogramProgram, takeProgram;
	/** Drawn: each sample's bin, four samples to a pixel; and how many samples there are across and up. */
	private GpuTexture binPicture;
	private com.comedymonkey.aetheris.gfx.api.GpuFramebuffer binTarget;
	private int samplesX, samplesY;
	private GpuSampler smooth;
	private GpuBuffer histogram, uniforms;
	private StageTimings timings;
	private final ByteBuffer uniformBytes = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
	private final Slot[] slots = new Slot[SLOTS];
	/** Measurements made and not yet read, oldest first; and the slots free for the next. */
	private final ArrayDeque<Slot> pending = new ArrayDeque<>(), free = new ArrayDeque<>();
	/** The picture as last imported, by the identifier and size it was imported for. */
	private GpuTexture picture;
	private long pictureHandle = -1;
	private int meteredWidth, meteredHeight;
	private long measured, read, waits, lost;

	public ExposureMeter(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.shaders = shaders;
		this.drawn = device.profile() == com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41;
	}

	/**
	 * Measures the picture: call once the world is drawn and before the hand is. A measurement made at the same moment of
	 * the game's time as the one before it takes that one's place.
	 *
	 * @param pictureHandle the colour texture the world was drawn into, as an identifier in the graphics API; at the size
	 *                      the world is drawn at, which may be smaller than the window's
	 * @param exposure      the exposure the picture was drawn with
	 * @param instant       the game's time of the frame, in seconds; never less than at the last measurement
	 */
	public void measure(long pictureHandle, int width, int height, float exposure, double instant) {
		if (width <= 0 || height <= 0)
			return;
		ensure();
		GpuTexture from = picture(pictureHandle, width, height);
		if (width != meteredWidth || height != meteredHeight) {
			uniformBytes.putFloat(0, width).putFloat(4, height).putFloat(8, 1f / width).putFloat(12, 1f / height);
			device.writeBuffer(uniforms, 0, uniformBytes);
			meteredWidth = width;
			meteredHeight = height;
			if (drawn)
				sizeDrawn(width, height);
		}
		Slot last = pending.peekLast();
		if (last != null && last.instant >= instant)
			release(pending.pollLast());
		// (with every slot waiting, the oldest measurement gives way: it was never read, as when nothing has been read
		// for a while; a slot is written again only by work the GPU does after whatever wrote it before)
		if (free.isEmpty())
			release(pending.pollFirst());
		Slot slot = free.pop();
		int groupsX = ((width + BLOCK - 1) / BLOCK + GROUP - 1) / GROUP, groupsY = ((height + BLOCK - 1) / BLOCK + GROUP - 1) / GROUP;
		GfxDevice.StateScope scope = device.preserveState(1);
		try {
			timings.begin(0);
			device.pushDebugGroup("exposure meter");
			if (drawn) {
				device.drawFullscreen(histogramProgram, binTarget, List.of(new TextureBinding(0, from, smooth)), uniforms);
				device.copyTextureToBuffer(binPicture, 0, slot.taken, 0);
			} else {
				device.dispatchCompute(histogramProgram, List.of(new BufferBinding(0, histogram)), List.of(new TextureBinding(0, from, smooth)), List.of(), uniforms,
					groupsX, groupsY, 1);
				device.dispatchCompute(takeProgram, List.of(new BufferBinding(0, histogram), new BufferBinding(1, slot.taken)), List.of(), List.of(), null, 1, 1, 1);
			}
			device.popDebugGroup();
			timings.end(0);
		} finally {
			scope.close();
		}
		slot.fence = device.createFence();
		slot.exposure = exposure;
		slot.instant = instant;
		pending.addLast(slot);
		measured++;
	}

	/**
	 * The measurement {@link #LAG} steps of the game's time before {@code instant}, if there is one not read yet: once
	 * that many measurements made before this moment are waiting, the oldest is read (any older still are passed over).
	 *
	 * @param instant the game's time of the frame about to be drawn, in seconds
	 * @return null when there is none to read
	 */
	public Reading take(double instant) {
		Slot chosen = null;
		while (madeBefore(instant) >= LAG) {
			if (chosen != null)
				release(chosen);
			chosen = pending.pollFirst();
		}
		if (chosen == null)
			return null;
		try {
			if (!chosen.fence.isSignaled()) {
				waits++;
				if (!chosen.fence.await(WAIT_LIMIT_NANOS)) {
					lost++;
					return null;
				}
			}
			ByteBuffer bytes = chosen.taken.mapped();
			long[] bins = new long[BINS];
			if (drawn)
				addUp(bytes, samplesX, samplesY, meteredWidth, meteredHeight, bins);
			else
				for (int i = 0; i < BINS; i++)
					bins[i] = Integer.toUnsignedLong(bytes.getInt(i * Integer.BYTES));
			read++;
			return new Reading(bins, chosen.exposure);
		} finally {
			release(chosen);
		}
	}

	/**
	 * The histogram of a picture of bins as shaders/exposure/meter.frag draws it (four samples to a pixel, in its four
	 * bytes; a byte of BINS or more is no sample), each sample counted with the weight shaders/exposure/histogram.comp
	 * gives it: {@link #CENTRE_WEIGHT} at the middle of the picture, falling to a quarter of it in the corners.
	 *
	 * @param samplesX how many samples across; the picture is a quarter of that wide, rounded up
	 * @param width    the metered picture's size in pixels, two to a sample
	 */
	static void addUp(ByteBuffer pixels, int samplesX, int samplesY, int width, int height, long[] bins) {
		int across = (samplesX + 3) / 4;
		for (int y = 0; y < samplesY; y++) {
			float offsetY = (y * 2 + 1) * (2f / height) - 1;
			int row = y * across * 4;
			for (int x = 0; x < samplesX; x++) {
				int bin = pixels.get(row + x) & 255;
				if (bin >= BINS)
					continue;
				float offsetX = (x * 2 + 1) * (2f / width) - 1;
				bins[bin] += Math.round((1 - 0.375f * (offsetX * offsetX + offsetY * offsetY)) * CENTRE_WEIGHT);
			}
		}
	}

	/** Drawn: the picture of bins and the buffers it is read from, for a metered picture of this size. Nothing waiting is kept. */
	private void sizeDrawn(int width, int height) {
		forget();
		free.clear();
		closeDrawn();
		samplesX = (width + BLOCK - 1) / BLOCK;
		samplesY = (height + BLOCK - 1) / BLOCK;
		int across = (samplesX + 3) / 4;
		binPicture = device.createTexture(com.comedymonkey.aetheris.gfx.api.TextureDesc.of("exposure meter/bins", across, samplesY,
			com.comedymonkey.aetheris.gfx.api.TextureFormat.RGBA8, MemoryCategory.FRAME));
		binTarget = device.createFramebuffer(new com.comedymonkey.aetheris.gfx.api.FramebufferDesc("exposure meter/bins", List.of(binPicture), null));
		for (int i = 0; i < SLOTS; i++) {
			slots[i] = new Slot(device.createBuffer(new BufferDesc("exposure meter/read-back " + i, (long) across * samplesY * 4, BufferUsage.CPU_READ_PERSISTENT,
				MemoryCategory.STAGING)));
			free.push(slots[i]);
		}
	}

	private void closeDrawn() {
		for (int i = 0; i < SLOTS; i++) {
			if (slots[i] != null)
				slots[i].taken.close();
			slots[i] = null;
		}
		if (binTarget != null)
			binTarget.close();
		if (binPicture != null)
			binPicture.close();
		binTarget = null;
		binPicture = null;
	}

	/** How many waiting measurements were made before this moment of the game's time. */
	private int madeBefore(double instant) {
		int count = 0;
		for (Slot slot : pending) {
			if (slot.instant >= instant)
				break;
			count++;
		}
		return count;
	}

	/** Drops every measurement not yet read: they are of a place the camera has left. */
	public void forget() {
		while (!pending.isEmpty())
			release(pending.pollFirst());
	}

	private void release(Slot slot) {
		if (slot.fence != null) {
			slot.fence.close();
			slot.fence = null;
		}
		free.push(slot);
	}

	/** Makes what the meter needs, the first time it is asked to measure after being made or released. */
	private void ensure() {
		if (histogramProgram != null)
			return;
		Map<String, String> numbers = Map.of("BINS", Integer.toString(BINS), "LOG2_LOW", "(" + LOG2_LOW + ")", "LOG2_HIGH", "(" + LOG2_HIGH + ")",
			"CENTRE_WEIGHT", Integer.toString(CENTRE_WEIGHT));
		try {
			if (drawn)
				histogramProgram = device.createProgram(ProgramDesc.graphics("exposure/meter", GlslPreprocessor.process("lib/fullscreen.vert", shaders, Map.of()).source(),
					GlslPreprocessor.process("exposure/meter.frag", shaders, numbers).source()));
			else {
				histogramProgram = device.createProgram(ProgramDesc.compute("exposure/histogram", GlslPreprocessor.process("exposure/histogram.comp", shaders, numbers).source()));
				takeProgram = device.createProgram(ProgramDesc.compute("exposure/take", GlslPreprocessor.process("exposure/take.comp", shaders, numbers).source()));
			}
			smooth = device.createSampler(new SamplerDesc("exposure meter/picture", true, SamplerDesc.Mips.NONE));
			timings = new StageTimings(device, "exposure meter");
			uniforms = device.createBuffer(new BufferDesc("exposure meter/uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
			// (drawn, there is no histogram on the card, and the buffers read from are made for the picture's size: sizeDrawn)
			if (!drawn) {
				histogram = device.createBuffer(new BufferDesc("exposure meter/histogram", (long) BINS * Integer.BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
				device.writeBuffer(histogram, 0, ByteBuffer.allocateDirect(BINS * Integer.BYTES).order(ByteOrder.nativeOrder()));
			}
			for (int i = 0; i < SLOTS && !drawn; i++) {
				slots[i] = new Slot(device.createBuffer(new BufferDesc("exposure meter/read-back " + i, (long) BINS * Integer.BYTES, BufferUsage.CPU_READ_PERSISTENT,
					MemoryCategory.STAGING)));
				free.push(slots[i]);
			}
		} catch (RuntimeException | Error e) {
			release();
			throw e;
		}
		meteredWidth = meteredHeight = 0;
	}

	/** The picture, imported again when its identifier or its size changes. */
	private GpuTexture picture(long handle, int width, int height) {
		if (picture != null && handle == pictureHandle && picture.width() == width && picture.height() == height)
			return picture;
		if (picture != null)
			picture.close();
		picture = null;
		picture = device.importTexture("exposure meter/the world as drawn", handle);
		pictureHandle = handle;
		return picture;
	}

	/** The game has remade its targets: an identifier may now be another texture's, so nothing imported is trusted. */
	public void targetsRemade() {
		pictureHandle = -1;
	}

	/** Moves the timing on, once a frame; does nothing while nothing has been made. */
	public void endFrame() {
		if (timings != null)
			timings.endFrame();
	}

	/** Whether the meter's GPU time is measured: only while it is shown or written down. */
	public void setTimed(boolean timed) {
		if (timings != null)
			timings.setWanted(timed);
	}

	/** The GPU time of both passes, smoothed, in milliseconds (while timed). */
	public double gpuMillis() {
		return timings == null ? 0 : timings.gpuMillis(0);
	}

	/** Whether anything of the meter exists now. */
	public boolean made() {
		return histogramProgram != null;
	}

	/** The meter's counts in words, for the report. */
	public String describe() {
		return String.format(Locale.ROOT, "%,d measured, %,d read %d steps late, %d waited for, %d lost", measured, read, LAG, waits, lost);
	}

	/** Lets go of everything the meter made; it is made again at the next measurement. */
	public void release() {
		forget();
		free.clear();
		closeDrawn();
		if (picture != null)
			picture.close();
		picture = null;
		pictureHandle = -1;
		if (histogram != null)
			histogram.close();
		if (uniforms != null)
			uniforms.close();
		histogram = uniforms = null;
		if (timings != null)
			timings.close();
		timings = null;
		if (smooth != null)
			smooth.close();
		smooth = null;
		if (takeProgram != null)
			takeProgram.close();
		takeProgram = null;
		if (histogramProgram != null)
			histogramProgram.close();
		histogramProgram = null;
	}

	@Override
	public void close() {
		release();
	}
}
