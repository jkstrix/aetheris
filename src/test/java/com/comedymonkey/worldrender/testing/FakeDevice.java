package com.comedymonkey.worldrender.testing;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

import com.comedymonkey.worldrender.gfx.api.BufferBinding;
import com.comedymonkey.worldrender.gfx.api.BufferDesc;
import com.comedymonkey.worldrender.gfx.api.BufferUsage;
import com.comedymonkey.worldrender.gfx.api.Capabilities;
import com.comedymonkey.worldrender.gfx.api.FramebufferDesc;
import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.gfx.api.GpuBuffer;
import com.comedymonkey.worldrender.gfx.api.GpuFence;
import com.comedymonkey.worldrender.gfx.api.GpuFramebuffer;
import com.comedymonkey.worldrender.gfx.api.GpuProgram;
import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.GpuTimer;
import com.comedymonkey.worldrender.gfx.api.ProgramDesc;
import com.comedymonkey.worldrender.gfx.api.TextureDesc;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.memory.MemoryBudget;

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

	public FakeDevice(MemoryBudget budget) {
		this.budget = budget;
	}

	public static Capabilities capabilities(boolean compute, OptionalLong videoMemory) {
		return new Capabilities("Fake 1.0", "Test", "Fake Card", "1.0", true, compute, true, true, true, true, true, true, false, false, false, 16384, videoMemory);
	}

	@Override
	public Capabilities capabilities() {
		return capabilities;
	}

	@Override
	public GpuBuffer createBuffer(BufferDesc desc) {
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
		return new Texture(label, 320, 240, importedFormat, null);
	}

	@Override
	public GpuFramebuffer createFramebuffer(FramebufferDesc desc) {
		boolean complete = !incompleteFramebuffers;
		return new GpuFramebuffer() {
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
			public void close() {}
		};
	}

	@Override
	public GpuProgram createProgram(ProgramDesc desc) {
		return new GpuProgram() {
			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {}
		};
	}

	@Override
	public GpuTimer createTimer(String label) {
		if (failTimers)
			throw new IllegalStateException("no timers on this device");
		return new GpuTimer() {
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
			public void close() {}
		};
	}

	@Override
	public GpuFence createFence() {
		return new GpuFence() {
			@Override
			public boolean isSignaled() {
				return true;
			}

			@Override
			public String label() {
				return "fence";
			}

			@Override
			public void close() {}
		};
	}

	@Override
	public void writeBuffer(GpuBuffer buffer, long offset, ByteBuffer data) {
		ByteBuffer memory = ((Buffer) buffer).memory;
		memory.put((int) offset, data, data.position(), data.remaining());
	}

	@Override
	public void readBuffer(GpuBuffer buffer, long offset, ByteBuffer into) {
		ByteBuffer memory = ((Buffer) buffer).memory;
		into.put(into.position(), memory, (int) offset, into.remaining());
	}

	@Override
	public void copyBuffer(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long sizeBytes) {
		((Buffer) to).memory.put((int) toOffset, ((Buffer) from).memory, (int) fromOffset, (int) sizeBytes);
	}

	@Override
	public void flushMapped(GpuBuffer buffer, long offset, long sizeBytes) {}

	/** Imitates the self-check's program: value i of the first buffer becomes 7i + 3. */
	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, int groupsX, int groupsY, int groupsZ) {
		ByteBuffer memory = ((Buffer) buffers.get(0).buffer()).memory;
		for (int i = 0; i < memory.capacity() / Integer.BYTES; i++)
			memory.putInt(i * Integer.BYTES, brokenCompute ? 0 : i * 7 + 3);
	}

	@Override
	public com.comedymonkey.worldrender.gfx.api.GpuVertexLayout createVertexLayout(com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc desc) {
		return new com.comedymonkey.worldrender.gfx.api.GpuVertexLayout() {
			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {}
		};
	}

	@Override
	public com.comedymonkey.worldrender.gfx.api.GpuSampler createSampler(com.comedymonkey.worldrender.gfx.api.SamplerDesc desc) {
		return new com.comedymonkey.worldrender.gfx.api.GpuSampler() {
			@Override
			public String label() {
				return desc.label();
			}

			@Override
			public void close() {}
		};
	}

	/** One recorded draw: which vertex buffer, the commands as they were in the command buffer, and whether it blended. */
	public record Draw(String vertices, int[][] commands, boolean blend) {}

	public final List<Draw> draws = new ArrayList<>();

	public int fullscreenDraws, clears, computeDispatches, scopes, textureWrites;

	@Override
	public void writeTexture(GpuTexture texture, int level, ByteBuffer pixels) {
		textureWrites++;
	}

	@Override
	public StateScope preserveState() {
		scopes++;
		return () -> {};
	}

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, List<com.comedymonkey.worldrender.gfx.api.TextureBinding> textures,
		List<com.comedymonkey.worldrender.gfx.api.ImageBinding> images, GpuBuffer uniforms, int groupsX, int groupsY, int groupsZ) {
		computeDispatches++;
	}

	/** One recorded draw whose count is left to the GPU: which vertex buffer and the most commands it may draw. */
	public record CountedDraw(String vertices, long commandOffset, long countOffset, int maxCount) {}

	public final List<CountedDraw> countedDraws = new ArrayList<>();

	@Override
	public void drawIndexedIndirectCount(GpuFramebuffer target, GpuProgram program, com.comedymonkey.worldrender.gfx.api.GpuVertexLayout layout,
		GpuBuffer vertices, GpuBuffer indices, GpuBuffer commands, long commandOffset, GpuBuffer counts, long countOffset, int maxCount,
		List<com.comedymonkey.worldrender.gfx.api.TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms,
		com.comedymonkey.worldrender.gfx.api.DrawState state) {
		countedDraws.add(new CountedDraw(vertices.label(), commandOffset, countOffset, maxCount));
	}

	@Override
	public void clearColor(GpuFramebuffer target, int index, float red, float green, float blue, float alpha) {
		clears++;
	}

	@Override
	public void clearDepth(GpuFramebuffer target, float depth) {
		clears++;
	}

	@Override
	public void setRegion(GpuFramebuffer target, int x, int y, int width, int height) {}

	@Override
	public long nativeHandle(GpuFramebuffer target) {
		return 0;
	}

	@Override
	public void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<com.comedymonkey.worldrender.gfx.api.TextureBinding> textures,
		GpuBuffer uniforms) {
		fullscreenDraws++;
	}

	@Override
	public void drawFullscreenBlended(GpuProgram program, GpuFramebuffer target, List<com.comedymonkey.worldrender.gfx.api.TextureBinding> textures,
		GpuBuffer uniforms) {
		fullscreenDraws++;
	}

	@Override
	public void drawIndexedIndirect(GpuFramebuffer target, GpuProgram program, com.comedymonkey.worldrender.gfx.api.GpuVertexLayout layout,
		GpuBuffer vertices, GpuBuffer indices, GpuBuffer commands, long commandOffset, int commandCount,
		List<com.comedymonkey.worldrender.gfx.api.TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms,
		com.comedymonkey.worldrender.gfx.api.DrawState state) {
		ByteBuffer memory = ((Buffer) commands).memory;
		int[][] read = new int[commandCount][5];
		for (int i = 0; i < commandCount; i++)
			for (int j = 0; j < 5; j++)
				read[i][j] = memory.getInt((int) commandOffset + i * 20 + j * 4);
		draws.add(new Draw(vertices.label(), read, state.blend()));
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
			if (owned != null)
				budget.onFree(owned.category(), owned.sizeBytes());
		}
	}
}
