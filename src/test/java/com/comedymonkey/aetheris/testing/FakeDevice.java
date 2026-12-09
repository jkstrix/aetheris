package com.comedymonkey.aetheris.testing;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.Capabilities;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.GpuTimer;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.memory.MemoryBudget;

/**
 * A device with no graphics card behind it: buffers are plain memory, and the one compute program the engine's
 * self-check runs is imitated. It counts memory like the real device, and its switches make each kind of failure the
 * engine must survive.
 */
public final class FakeDevice implements GfxDevice {
	private final MemoryBudget budget;

	/** What {@link #capabilities()} reports. */
	public Capabilities capabilities = capabilities(true, OptionalLong.of(16L << 30));
	/** Compute dispatches write wrong values. */
	public boolean brokenCompute;
	/** Framebuffers come out incomplete. */
	public boolean incompleteFramebuffers;
	/** The format of textures made by {@link #importTexture}. */
	public TextureFormat importedFormat = TextureFormat.DEPTH32F;
	/** Creating a timer fails. */
	public boolean failTimers;
	public boolean closed;
	public final List<String> debugGroups = new ArrayList<>();

	/** Everything made by this device and not yet closed, with its label; and everything closed. */
	private final java.util.Map<Object, String> open = new java.util.IdentityHashMap<>();
	private final java.util.Set<Object> shut = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

	private void opened(Object resource, String label) {
		open.put(resource, label);
	}

	private void shut(Object resource) {
		open.remove(resource);
		shut.add(resource);
	}

	/**
	 * Fails if any of these has been closed: a real device would be reading memory it had given back. Bindings are
	 * looked into; null is nothing.
	 */
	private void use(Object... resources) {
		for (Object resource : resources) {
			if (resource instanceof List<?> several)
				use(several.toArray());
			else if (resource instanceof BufferBinding binding)
				use(binding.buffer());
			else if (resource instanceof com.comedymonkey.aetheris.gfx.api.TextureBinding binding)
				use(binding.texture(), binding.sampler());
			else if (resource instanceof com.comedymonkey.aetheris.gfx.api.ImageBinding binding)
				use(binding.texture());
			else if (resource != null && shut.contains(resource))
				throw new IllegalStateException("used after it was closed: " + resource.getClass().getSimpleName() + " " + labelOf(resource));
		}
	}

	private static String labelOf(Object resource) {
		return resource instanceof GpuBuffer buffer ? buffer.label() : resource instanceof GpuTexture texture ? texture.label()
			: resource instanceof GpuFramebuffer target ? target.label() : resource instanceof GpuProgram program ? program.label() : "";
	}

	/** The labels of what was made and never closed: for a test that the engine leaves nothing behind. */
	public List<String> leaked() {
		return open.values().stream().sorted().toList();
	}

	/**
	 * What has been asked of this device that OpenGL 4.1 (all a Mac has) cannot do, each as "kind: label", whatever
	 * {@link #capabilities()} says: compute programs and dispatches, storage buffers bound to a draw, draws whose count
	 * is read on the GPU, and more than {@link #SAMPLERS_41} textures in one draw.
	 */
	public final java.util.SortedSet<String> beyond41 = new java.util.TreeSet<>();
	/**
	 * Buffers that stay mapped, by label. OpenGL 4.1 has none, but a device can stand in for one with memory of its own
	 * that it sends at {@link #flushMapped} or fetches after a fence, so these are kept apart from {@link #beyond41}.
	 */
	public final java.util.SortedSet<String> mapped41 = new java.util.TreeSet<>();
	/** How many textures one shader stage may read in OpenGL 4.1 on a Mac. */
	public static final int SAMPLERS_41 = 16;

	/** A device that reports what a Mac's OpenGL 4.1 has: no compute, no counted draws, no mapped buffers, no draw parameters. */
	public static FakeDevice like41(MemoryBudget budget) {
		FakeDevice device = new FakeDevice(budget);
		device.profile = com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41;
		device.capabilities = new Capabilities("Fake 4.1", "Test", "Fake Mac", "4.1", false, false, false, false, false, false, true, false, false, false,
			false, 16384, OptionalLong.empty());
		return device;
	}

	private void drawn41(GpuProgram program, List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures, List<BufferBinding> storage) {
		if (textures != null && textures.size() > SAMPLERS_41)
			beyond41.add(textures.size() + " textures in a draw: " + program.label());
		// (a device for 4.1 hands a storage buffer to the shaders as a buffer texture: nothing 4.1 lacks)
		if (storage != null && !storage.isEmpty() && profile != com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL41)
			beyond41.add("storage buffers in a draw: " + program.label());
	}

	public FakeDevice(MemoryBudget budget) {
		this.budget = budget;
	}

	public static Capabilities capabilities(boolean compute, OptionalLong videoMemory) {
		return new Capabilities("Fake 1.0", "Test", "Fake Card", "1.0", true, compute, true, true, true, true, true, true, false, false, false, 16384, videoMemory);
	}

	/** What {@link #profile()} answers. */
	public com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile profile = com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile.GL46;

	@Override
	public com.comedymonkey.aetheris.gfx.api.CapabilityRequirements.Profile profile() {
		return profile;
	}

	@Override
	public Capabilities capabilities() {
		return capabilities;
	}

	@Override
	public GpuBuffer createBuffer(BufferDesc desc) {
		if (desc.usage() == BufferUsage.CPU_WRITE_PERSISTENT || desc.usage() == BufferUsage.CPU_READ_PERSISTENT)
			mapped41.add(desc.label());
		budget.onAllocate(desc.category(), desc.sizeBytes());
		return new Buffer(desc);
	}

	@Override
	public GpuTexture createTexture(TextureDesc desc) {
		budget.onAllocate(desc.category(), desc.sizeBytes());
		return new Texture(desc.label(), desc.width(), desc.height(), desc.format(), desc);
	}

	@Override
	public GpuTexture importTexture(String label, long nativeHandle) {
		// (the game's colour texture is a colour texture, whatever format the test asks imported textures to have)
		return new Texture(label, 320, 240, label.contains("colour") ? TextureFormat.RGBA8 : importedFormat, null);
	}

	@Override
	public GpuFramebuffer createFramebuffer(FramebufferDesc desc) {
		boolean complete = !incompleteFramebuffers;
		use(desc.colors(), desc.depth());
		return new GpuFramebuffer() {
			{
				opened(this, "framebuffer " + desc.label());
			}

			@Override
			public int width() {
				return 320;
			}

			@Override
			public int height() {
				return 240;
			}

			@Override
			public boolean isComplete() {
				return complete;
			}

			@Override
			public String status() {
				return complete ? "complete" : "this combination of formats is not supported";
			}

			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	@Override
	public GpuProgram createProgram(ProgramDesc desc) {
		if (desc.sources().containsKey(com.comedymonkey.aetheris.gfx.api.ShaderStage.COMPUTE))
			beyond41.add("compute program: " + desc.label());
		return new GpuProgram() {
			{
				opened(this, "program " + desc.label());
			}

			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	@Override
	public GpuTimer createTimer(String label) {
		if (failTimers)
			throw new IllegalStateException("no timers on this device");
		return new GpuTimer() {
			{
				opened(this, "timer " + label);
			}

			@Override
			public void begin() {}

			@Override
			public void end() {}

			@Override
			public OptionalLong poll() {
				return OptionalLong.empty();
			}

			@Override
			public String label() {
				return label;
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	/**
	 * The fake GPU's clock, in nanoseconds: what a timestamp asked for now will read. A test moves it on to stand for the
	 * GPU's work between two points.
	 */
	public long gpuClock;
	/** Whether readings asked for have arrived; a test holds them back to stand for a GPU a few frames behind. */
	public boolean timestampsArrive = true;
	/** How many timestamps have been asked for, in all. */
	public int timestampsAsked;

	@Override
	public com.comedymonkey.aetheris.gfx.api.GpuTimestamps createTimestamps(String label, int size) {
		return new com.comedymonkey.aetheris.gfx.api.GpuTimestamps() {
			private final long[] readings = new long[size];
			private final boolean[] arrived = new boolean[size];
			{
				opened(this, "timestamps " + label);
			}

			@Override
			public int size() {
				return size;
			}

			@Override
			public void stamp(int index) {
				use(this);
				timestampsAsked++;
				readings[index] = gpuClock;
				arrived[index] = false;
			}

			@Override
			public boolean ready(int index) {
				use(this);
				// (a reading arrives once the test lets them, and stays arrived)
				if (timestampsArrive)
					arrived[index] = true;
				return arrived[index];
			}

			@Override
			public long read(int index) {
				use(this);
				if (!arrived[index])
					throw new IllegalStateException("a timestamp was read before it arrived: a real device would have waited for the GPU");
				return readings[index];
			}

			@Override
			public String label() {
				return label;
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	@Override
	public GpuFence createFence() {
		return new GpuFence() {
			{
				opened(this, "fence");
			}

			@Override
			public boolean isSignaled() {
				return true;
			}

			@Override
			public boolean await(long timeoutNanos) {
				return true;
			}

			@Override
			public String label() {
				return "fence";
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	@Override
	public void writeBuffer(GpuBuffer buffer, long offset, ByteBuffer data) {
		use(buffer);
		ByteBuffer memory = ((Buffer) buffer).memory;
		memory.put((int) offset, data, data.position(), data.remaining());
	}

	@Override
	public void readTexture(GpuTexture texture, int level, ByteBuffer into) {
		use(texture);
	}

	/** Texels given to a fake texture, by texture, for {@link #copyTextureToBuffer} to copy (a fake texture has none of its own). */
	public final java.util.Map<GpuTexture, ByteBuffer> texels = new java.util.IdentityHashMap<>();
	/** How many textures have been copied into buffers. */
	public int textureCopies;

	@Override
	public void copyTextureToBuffer(GpuTexture texture, int level, GpuBuffer to, long offset) {
		use(texture, to);
		textureCopies++;
		ByteBuffer given = texels.get(texture);
		if (given != null)
			((Buffer) to).memory.put((int) offset, given, 0, given.capacity());
	}

	@Override
	public void readBuffer(GpuBuffer buffer, long offset, ByteBuffer into) {
		use(buffer);
		ByteBuffer memory = ((Buffer) buffer).memory;
		into.put(into.position(), memory, (int) offset, into.remaining());
	}

	@Override
	public void copyBuffer(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long sizeBytes) {
		use(from, to);
		((Buffer) to).memory.put((int) toOffset, ((Buffer) from).memory, (int) fromOffset, (int) sizeBytes);
	}

	@Override
	public void flushMapped(GpuBuffer buffer, long offset, long sizeBytes) {}

	/** Imitates the self-check's program: value i of the first buffer becomes 7i + 3. */
	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, int groupsX, int groupsY, int groupsZ) {
		use(program, buffers);
		beyond41.add("compute dispatch: " + program.label());
		ByteBuffer memory = ((Buffer) buffers.get(0).buffer()).memory;
		for (int i = 0; i < memory.capacity() / Integer.BYTES; i++)
			memory.putInt(i * Integer.BYTES, brokenCompute ? 0 : i * 7 + 3);
	}

	@Override
	public com.comedymonkey.aetheris.gfx.api.GpuVertexLayout createVertexLayout(com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc desc) {
		return new com.comedymonkey.aetheris.gfx.api.GpuVertexLayout() {
			{
				opened(this, "layout " + desc.label());
			}

			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	@Override
	public com.comedymonkey.aetheris.gfx.api.GpuSampler createSampler(com.comedymonkey.aetheris.gfx.api.SamplerDesc desc) {
		return new com.comedymonkey.aetheris.gfx.api.GpuSampler() {
			{
				opened(this, "sampler " + desc.label());
			}

			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {
				shut(this);
			}
		};
	}

	/**
	 * One recorded draw: which vertex buffer, the commands as they were in the command buffer, whether it blended, and the
	 * program and storage buffers it drew with.
	 */
	public record Draw(String vertices, int[][] commands, boolean blend, String program, List<BufferBinding> storage) {}

	public final List<Draw> draws = new ArrayList<>();

	public int fullscreenDraws, clears, computeDispatches, scopes, textureWrites, textureRowWrites;

	/** One recorded compute dispatch (of the kind with textures and images): the program, what was bound, and how many groups. */
	public record Dispatch(String program, List<BufferBinding> buffers, List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures, int groupsX) {}

	public final List<Dispatch> dispatches = new ArrayList<>();
	/** Of the full-screen draws, those that write a target's depth. */
	public int depthDraws;

	@Override
	public void writeTexture(GpuTexture texture, int level, ByteBuffer pixels) {
		use(texture);
		textureWrites++;
	}

	@Override
	public void writeTextureRows(GpuTexture texture, int y, int rows, ByteBuffer pixels) {
		use(texture);
		if (y < 0 || rows <= 0 || y + rows > texture.height())
			throw new IllegalArgumentException(texture.label() + ": rows " + y + " to " + (y + rows) + " of " + texture.height());
		textureRowWrites++;
	}

	@Override
	public StateScope preserveState() {
		scopes++;
		return () -> {};
	}

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures,
		List<com.comedymonkey.aetheris.gfx.api.ImageBinding> images, GpuBuffer uniforms, int groupsX, int groupsY, int groupsZ) {
		use(program, buffers, textures, images, uniforms);
		beyond41.add("compute dispatch: " + program.label());
		computeDispatches++;
		dispatches.add(new Dispatch(program.label(), List.copyOf(buffers), List.copyOf(textures), groupsX));
	}

	/** One recorded draw whose count is left to the GPU: which vertex buffer and the most commands it may draw. */
	public record CountedDraw(String vertices, long commandOffset, long countOffset, int maxCount) {}

	public final List<CountedDraw> countedDraws = new ArrayList<>();

	@Override
	public void drawIndexedIndirectCount(GpuFramebuffer target, GpuProgram program, com.comedymonkey.aetheris.gfx.api.GpuVertexLayout layout,
		GpuBuffer vertices, GpuBuffer indices, GpuBuffer commands, long commandOffset, GpuBuffer counts, long countOffset, int maxCount,
		List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms,
		com.comedymonkey.aetheris.gfx.api.DrawState state) {
		use(target, program, layout, vertices, indices, commands, counts, textures, storage, uniforms);
		beyond41.add("counted draw: " + program.label());
		drawn41(program, textures, storage);
		countedDraws.add(new CountedDraw(vertices.label(), commandOffset, countOffset, maxCount));
	}

	@Override
	public void clearColor(GpuFramebuffer target, int index, float red, float green, float blue, float alpha) {
		use(target);
		clears++;
	}

	@Override
	public void clearDepth(GpuFramebuffer target, float depth) {
		use(target);
		clears++;
	}

	@Override
	public void setRegion(GpuFramebuffer target, int x, int y, int width, int height) {}

	@Override
	public long nativeHandle(GpuFramebuffer target) {
		return 0;
	}

	@Override
	public void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures,
		GpuBuffer uniforms) {
		use(program, target, textures, uniforms);
		drawn41(program, textures, null);
		fullscreenDraws++;
	}

	@Override
	public void drawFullscreenBlended(GpuProgram program, GpuFramebuffer target, List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures,
		GpuBuffer uniforms) {
		use(program, target, textures, uniforms);
		drawn41(program, textures, null);
		fullscreenDraws++;
	}

	@Override
	public void drawFullscreenDepth(GpuProgram program, GpuFramebuffer target, List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures,
		List<BufferBinding> buffers, GpuBuffer uniforms) {
		use(program, target, textures, buffers, uniforms);
		drawn41(program, textures, buffers);
		fullscreenDraws++;
		depthDraws++;
	}

	@Override
	public void drawIndexedIndirect(GpuFramebuffer target, GpuProgram program, com.comedymonkey.aetheris.gfx.api.GpuVertexLayout layout,
		GpuBuffer vertices, GpuBuffer indices, GpuBuffer commands, long commandOffset, int commandCount,
		List<com.comedymonkey.aetheris.gfx.api.TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms,
		com.comedymonkey.aetheris.gfx.api.DrawState state) {
		use(target, program, layout, vertices, indices, commands, textures, storage, uniforms);
		drawn41(program, textures, storage);
		ByteBuffer memory = ((Buffer) commands).memory;
		int[][] read = new int[commandCount][5];
		for (int i = 0; i < commandCount; i++)
			for (int j = 0; j < 5; j++)
				read[i][j] = memory.getInt((int) commandOffset + i * 20 + j * 4);
		draws.add(new Draw(vertices.label(), read, state.blend(), program.label(), List.copyOf(storage)));
	}

	@Override
	public void pushDebugGroup(String name) {
		debugGroups.add(name);
	}

	@Override
	public void popDebugGroup() {}

	@Override
	public OptionalLong availableVideoMemoryBytes() {
		return OptionalLong.empty();
	}

	@Override
	public void close() {
		closed = true;
	}

	private final class Buffer implements GpuBuffer {
		final BufferDesc desc;
		final ByteBuffer memory;
		boolean closed;

		Buffer(BufferDesc desc) {
			this.desc = desc;
			this.memory = ByteBuffer.allocateDirect((int) desc.sizeBytes()).order(ByteOrder.nativeOrder());
			opened(this, "buffer " + desc.label());
		}

		@Override
		public String label() {
			return desc.label();
		}

		@Override
		public long sizeBytes() {
			return desc.sizeBytes();
		}

		@Override
		public BufferUsage usage() {
			return desc.usage();
		}

		@Override
		public ByteBuffer mapped() {
			if (desc.usage() != BufferUsage.CPU_WRITE_PERSISTENT && desc.usage() != BufferUsage.CPU_READ_PERSISTENT)
				throw new IllegalStateException(desc.label() + " is not a mapped buffer");
			return memory;
		}

		@Override
		public void close() {
			if (closed)
				return;
			closed = true;
			shut(this);
			budget.onFree(desc.category(), desc.sizeBytes());
		}
	}

	private final class Texture implements GpuTexture {
		final String label;
		final int width, height;
		final TextureFormat format;
		final TextureDesc owned;
		boolean closed;

		Texture(String label, int width, int height, TextureFormat format, TextureDesc owned) {
			this.label = label;
			this.width = width;
			this.height = height;
			this.format = format;
			opened(this, "texture " + label);
			this.owned = owned;
		}

		@Override
		public String label() {
			return label;
		}

		@Override
		public int width() {
			return width;
		}

		@Override
		public int height() {
			return height;
		}

		@Override
		public TextureFormat format() {
			return format;
		}

		@Override
		public boolean owned() {
			return owned != null;
		}

		@Override
		public void close() {
			if (closed)
				return;
			closed = true;
			shut(this);
			if (owned != null)
				budget.onFree(owned.category(), owned.sizeBytes());
		}
	}
}
