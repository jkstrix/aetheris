package com.comedymonkey.aetheris.gfx.gl41;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

import org.lwjgl.opengl.ARBTextureBarrier;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.NVTextureBarrier;
import org.lwjgl.opengl.NVXGPUMemoryInfo;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.Capabilities;
import com.comedymonkey.aetheris.gfx.api.CapabilityRequirements;
import com.comedymonkey.aetheris.gfx.api.DrawState;
import com.comedymonkey.aetheris.gfx.api.FramebufferDesc;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuFence;
import com.comedymonkey.aetheris.gfx.api.GpuFramebuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.GpuTimer;
import com.comedymonkey.aetheris.gfx.api.GpuTimestamps;
import com.comedymonkey.aetheris.gfx.api.GpuVertexLayout;
import com.comedymonkey.aetheris.gfx.api.ImageBinding;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.ShaderCompileException;
import com.comedymonkey.aetheris.gfx.api.ShaderStage;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.Glsl41;

/**
 * The device on OpenGL 4.1, all a Mac has (Aetheris - OpenGL, stage 3), in the context Minecraft is already using. It
 * calls nothing newer than 4.1, so it runs on any card, and is tried on a PC with {@code -Daetheris.gl41=true}.
 * <p>
 * What 4.1 lacks, and what this does in its place:
 * <ul>
 * <li><b>Changing objects by name.</b> An object is bound to be changed, and what was bound is put back.</li>
 * <li><b>Buffers that stay mapped.</b> Such a buffer has memory of this device's own: what the CPU writes there is
 * sent at {@link #flushMapped}; what the GPU copied into one the CPU reads is fetched when a fence made after the copy
 * has signalled, which is when the reader looks.</li>
 * <li><b>Shader text.</b> Every program is given as GLSL 4.60 and made into 4.10 here ({@link Glsl41}); samplers' units
 * and uniform blocks' binding points are given after linking. A program 4.10 has no form of (a compute shader, one
 * that reads a storage buffer) is made as a program that draws nothing, and said once in the log: the engine's 4.1
 * paths do not ask for them, and until every path is there the rest of the frame is still drawn.</li>
 * <li><b>Many draws in one call.</b> The draw commands are read on the CPU from this device's copy of the command
 * buffer and each is drawn by itself; or, for a program that reads no draw's base instance or number, a mesh buffer's
 * commands in one glMultiDrawElementsBaseVertex ({@link #drawIndexedIndirectRuns}). A draw whose count is left on the
 * GPU draws nothing.</li>
 * <li><b>Reading the texture a pass draws into.</b> By the texture barrier where the context has one (an extension, on
 * most cards and some Macs); where it has none, the pass reads a copy made just before it ({@link #readOwnPixels}).</li>
 * </ul>
 */
public final class Gl41Device implements GfxDevice {
	private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("Aetheris");
	private final Capabilities capabilities;
	private final MemoryBudget budget;
	private final boolean memoryInfo;
	/** A vertex array with no inputs, for full-screen passes; made when first needed. */
	private int fullscreenLayout;
	/** What has been said once in the log already. */
	private final java.util.Set<String> said = new java.util.HashSet<>();
	/** The buffers the CPU reads that the GPU has copied into since they were last fetched. */
	private final List<Buffer> copiedInto = new ArrayList<>();
	/** A dev switch ({@code -Daetheris.gl41NoBarrier=true}): reads a pass's own pixels by the copy even where the context has a barrier. */
	private static final boolean NO_BARRIER = Boolean.getBoolean("aetheris.gl41NoBarrier");
	/** How a pass reads the texture it draws into ({@link #readOwnPixels}): 1 after GL_ARB_texture_barrier, 2 after GL_NV_texture_barrier, 0 from a copy. */
	private final int textureBarrier;

	public Gl41Device(MemoryBudget budget) {
		this.budget = budget;
		GLCapabilities gl = GL.getCapabilities();
		this.memoryInfo = gl.GL_NVX_gpu_memory_info;
		int major = GL11.glGetInteger(GL30.GL_MAJOR_VERSION), minor = GL11.glGetInteger(GL30.GL_MINOR_VERSION);
		OptionalLong totalMemory = memoryInfo ? OptionalLong.of(GL11.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX) * 1024L)
			: OptionalLong.empty();
		// (what the card could do is not what this device uses: it reports none of what 4.1 lacks)
		this.capabilities = new Capabilities("OpenGL " + major + "." + minor + ", used as 4.1", String.valueOf(GL11.glGetString(GL11.GL_VENDOR)),
			String.valueOf(GL11.glGetString(GL11.GL_RENDERER)), String.valueOf(GL11.glGetString(GL11.GL_VERSION)), false, false, false, false, false, false,
			gl.OpenGL33 || gl.GL_ARB_timer_query, false, false, false, false, GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE), totalMemory);
		this.textureBarrier = NO_BARRIER ? 0 : gl.GL_ARB_texture_barrier ? 1 : gl.GL_NV_texture_barrier ? 2 : 0;
		LOGGER.info("Aetheris - OpenGL (4.1): a pass reads the texture it draws into {}", switch (textureBarrier) {
			case 1 -> "after GL_ARB_texture_barrier";
			case 2 -> "after GL_NV_texture_barrier";
			default -> "from a copy made just before it (the context has no texture barrier" + (NO_BARRIER ? ", or -Daetheris.gl41NoBarrier=true)" : ")");
		});
	}

	@Override
	public Capabilities capabilities() {
		return capabilities;
	}

	@Override
	public CapabilityRequirements.Profile profile() {
		return CapabilityRequirements.Profile.GL41;
	}

	/** A dev check ({@code -Daetheris.gl41Samplers=true}): each draw's samplers against the textures at their units, said once each. */
	private static final boolean CHECK_SAMPLERS = Boolean.getBoolean("aetheris.gl41Samplers");

	private final Map<Integer, String> programLabels = new java.util.HashMap<>();
	private final Map<String, String> samplerStates = new java.util.HashMap<>();

	private void checkSamplers() {
		int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM), active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		String label = programLabels.getOrDefault(program, "program " + program);
		try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
			java.nio.IntBuffer size = stack.mallocInt(1), type = stack.mallocInt(1);
			for (int i = 0, count = GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS); i < count; i++) {
				String name = GL20.glGetActiveUniform(program, i, size, type);
				int kind = type.get(0);
				boolean shadow = kind == GL20.GL_SAMPLER_2D_SHADOW, plain = kind == GL20.GL_SAMPLER_2D;
				if (!shadow && !plain)
					continue;
				int unit = GL20.glGetUniformi(program, GL20.glGetUniformLocation(program, name));
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
				int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
				int depth = texture == 0 ? 0 : GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL14.GL_TEXTURE_DEPTH_SIZE);
				int sampler = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
				int compare = sampler != 0 ? GL33.glGetSamplerParameteri(sampler, GL14.GL_TEXTURE_COMPARE_MODE)
					: texture == 0 ? 0 : GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE);
				boolean wrong = texture == 0 || shadow != (depth > 0 && compare != GL11.GL_NONE);
				String state = texture == 0 ? "no texture" : (depth > 0 ? "a depth texture" : "a colour texture") + (compare != GL11.GL_NONE ? ", compared" : ", not compared");
				String key = label + ": " + (shadow ? "sampler2DShadow " : "sampler2D ") + name + " at unit " + unit;
				String was = samplerStates.put(key, state);
				// (said when it is wrong, and when it changes after having been said)
				if (was == null ? wrong : !was.equals(state))
					LOGGER.info("Aetheris - OpenGL (4.1): samplers: {} has {}{}", key, state, wrong ? "" : " (right)");
			}
		}
		GL13.glActiveTexture(active);
	}

	private void sayOnce(String what) {
		if (said.add(what))
			LOGGER.info("Aetheris - OpenGL (4.1): {}", what);
	}

	// ---- buffers

	private final class Buffer implements GpuBuffer {
		final int id;
		final BufferDesc desc;
		/**
		 * This device's own memory for the buffer: what a mapped buffer's {@link #mapped} is, and for a buffer written
		 * by {@link Gl41Device#writeBuffer} a copy of what it holds, for reading draw commands; null until wanted.
		 */
		ByteBuffer memory;
		/** Whether {@link #memory} is what the buffer holds: not after the GPU has copied into the buffer. */
		boolean memoryTrue;
		boolean closed;
		/** The buffer as a buffer texture, for each way a shader may read one (floats, whole numbers, whole numbers without sign); 0 until wanted. */
		final int[] views = new int[3];

		Buffer(int id, BufferDesc desc) {
			this.id = id;
			this.desc = desc;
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
			copiedInto.remove(this);
			for (int view : views)
				if (view != 0)
					GL11.glDeleteTextures(view);
			GL15.glDeleteBuffers(id);
			budget.onFree(desc.category(), desc.sizeBytes());
		}
	}

	@Override
	public GpuBuffer createBuffer(BufferDesc desc) {
		int id = GL15.glGenBuffers();
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, id);
		int hint = switch (desc.usage()) {
			case GPU_ONLY -> GL15.GL_STATIC_COPY;
			case DYNAMIC, CPU_WRITE_PERSISTENT -> GL15.GL_DYNAMIC_DRAW;
			case CPU_READ_PERSISTENT -> GL15.GL_DYNAMIC_READ;
		};
		GL15.glBufferData(GL31.GL_COPY_WRITE_BUFFER, desc.sizeBytes(), hint);
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
		Buffer buffer = new Buffer(id, desc);
		if (desc.usage() == BufferUsage.CPU_WRITE_PERSISTENT || desc.usage() == BufferUsage.CPU_READ_PERSISTENT) {
			buffer.memory = ByteBuffer.allocateDirect(Math.toIntExact(desc.sizeBytes())).order(ByteOrder.nativeOrder());
			buffer.memoryTrue = true;
		}
		budget.onAllocate(desc.category(), desc.sizeBytes());
		return buffer;
	}

	@Override
	public void writeBuffer(GpuBuffer buffer, long offset, ByteBuffer data) {
		if (buffer.usage() != BufferUsage.DYNAMIC)
			throw new IllegalArgumentException(buffer.label() + " is not a dynamic buffer");
		checkRange(buffer, offset, data.remaining());
		Buffer own = (Buffer) buffer;
		// (kept here too once it has been wanted, for the draw commands read from it)
		if (own.memory != null && own.memoryTrue)
			own.memory.put((int) offset, data, data.position(), data.remaining());
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, own.id);
		GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, offset, data);
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
	}

	@Override
	public void readBuffer(GpuBuffer buffer, long offset, ByteBuffer into) {
		checkRange(buffer, offset, into.remaining());
		GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, ((Buffer) buffer).id);
		GL15.glGetBufferSubData(GL31.GL_COPY_READ_BUFFER, offset, into);
		GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
	}

	@Override
	public void copyBuffer(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long sizeBytes) {
		checkRange(from, fromOffset, sizeBytes);
		checkRange(to, toOffset, sizeBytes);
		GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, ((Buffer) from).id);
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, ((Buffer) to).id);
		GL31.glCopyBufferSubData(GL31.GL_COPY_READ_BUFFER, GL31.GL_COPY_WRITE_BUFFER, fromOffset, toOffset, sizeBytes);
		GL15.glBindBuffer(GL31.GL_COPY_READ_BUFFER, 0);
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
		gpuWrote((Buffer) to);
	}

	/** The GPU has written into a buffer: this device's memory for it is no longer what it holds. */
	private void gpuWrote(Buffer to) {
		if (to.desc.usage() == BufferUsage.CPU_READ_PERSISTENT) {
			if (!copiedInto.contains(to))
				copiedInto.add(to);
		} else
			to.memoryTrue = false;
	}

	@Override
	public void flushMapped(GpuBuffer buffer, long offset, long sizeBytes) {
		if (buffer.usage() != BufferUsage.CPU_WRITE_PERSISTENT)
			throw new IllegalArgumentException(buffer.label() + " is not mapped");
		checkRange(buffer, offset, sizeBytes);
		Buffer own = (Buffer) buffer;
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, own.id);
		GL15.glBufferSubData(GL31.GL_COPY_WRITE_BUFFER, offset, own.memory.slice((int) offset, (int) sizeBytes));
		GL15.glBindBuffer(GL31.GL_COPY_WRITE_BUFFER, 0);
	}

	/** This device's copy of what a buffer holds, fetched from the card if it has none or the GPU has written since. */
	private ByteBuffer contents(Buffer buffer) {
		if (buffer.memory == null)
			buffer.memory = ByteBuffer.allocateDirect(Math.toIntExact(buffer.desc.sizeBytes())).order(ByteOrder.nativeOrder());
		else if (buffer.memoryTrue)
			return buffer.memory;
		readBuffer(buffer, 0, buffer.memory.duplicate().clear());
		buffer.memoryTrue = true;
		return buffer.memory;
	}

	// ---- fences

	private final class Fence implements GpuFence {
		private long sync = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
		/** The buffers the GPU had copied into for the CPU when this was made: fetched once it has signalled. */
		private List<Buffer> toFetch = List.copyOf(copiedInto);
		private boolean signaled;

		Fence() {
			copiedInto.clear();
		}

		private boolean passed(int status) {
			if (status == GL32.GL_ALREADY_SIGNALED || status == GL32.GL_CONDITION_SATISFIED) {
				signaled = true;
				for (Buffer buffer : toFetch)
					if (!buffer.closed)
						readBuffer(buffer, 0, buffer.memory.duplicate().clear());
				toFetch = List.of();
			}
			return signaled;
		}

		@Override
		public boolean isSignaled() {
			return signaled || sync != 0 && passed(GL32.glClientWaitSync(sync, 0, 0));
		}

		@Override
		public boolean await(long timeoutNanos) {
			return signaled || sync != 0 && passed(GL32.glClientWaitSync(sync, GL32.GL_SYNC_FLUSH_COMMANDS_BIT, timeoutNanos));
		}

		@Override
		public String label() {
			return "fence";
		}

		@Override
		public void close() {
			if (sync != 0) {
				// (what it was to fetch is still owed to its readers: left for the next fence)
				for (Buffer buffer : toFetch)
					if (!buffer.closed && !copiedInto.contains(buffer))
						copiedInto.add(buffer);
				GL32.glDeleteSync(sync);
				sync = 0;
			}
		}
	}

	@Override
	public GpuFence createFence() {
		return new Fence();
	}

	// ---- textures

	private final class Texture implements GpuTexture {
		final int id;
		final String label;
		final int width, height;
		final TextureFormat format;
		final TextureDesc owned;
		boolean closed;

		Texture(int id, String label, int width, int height, TextureFormat format, TextureDesc owned) {
			this.id = id;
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
			if (closed || owned == null)
				return;
			closed = true;
			GL11.glDeleteTextures(id);
			budget.onFree(owned.category(), owned.sizeBytes());
		}
	}

	/** A format as OpenGL names it: how it is stored, and the layout and type of pixels that may be given for it. */
	private static int[] format(TextureFormat format) {
		return switch (format) {
			case RGBA8 -> new int[] {GL11.GL_RGBA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE};
			case RGBA8_SRGB -> new int[] {GL21.GL_SRGB8_ALPHA8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE};
			case RGB10_A2 -> new int[] {GL11.GL_RGB10_A2, GL11.GL_RGBA, GL12.GL_UNSIGNED_INT_2_10_10_10_REV};
			case R11G11B10F -> new int[] {GL30.GL_R11F_G11F_B10F, GL11.GL_RGB, GL11.GL_FLOAT};
			case RGBA16F -> new int[] {GL30.GL_RGBA16F, GL11.GL_RGBA, GL11.GL_FLOAT};
			case RGBA32F -> new int[] {GL30.GL_RGBA32F, GL11.GL_RGBA, GL11.GL_FLOAT};
			case R32F -> new int[] {GL30.GL_R32F, GL11.GL_RED, GL11.GL_FLOAT};
			case RG32F -> new int[] {GL30.GL_RG32F, GL30.GL_RG, GL11.GL_FLOAT};
			case RG16F -> new int[] {GL30.GL_RG16F, GL30.GL_RG, GL11.GL_FLOAT};
			case R8UI -> new int[] {GL30.GL_R8UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_BYTE};
			case RG32UI -> new int[] {GL30.GL_RG32UI, GL30.GL_RG_INTEGER, GL11.GL_UNSIGNED_INT};
			case DEPTH24 -> new int[] {GL14.GL_DEPTH_COMPONENT24, GL11.GL_DEPTH_COMPONENT, GL11.GL_UNSIGNED_INT};
			case DEPTH32F -> new int[] {GL30.GL_DEPTH_COMPONENT32F, GL11.GL_DEPTH_COMPONENT, GL11.GL_FLOAT};
			case DEPTH24_STENCIL8 -> new int[] {GL30.GL_DEPTH24_STENCIL8, GL30.GL_DEPTH_STENCIL, GL30.GL_UNSIGNED_INT_24_8};
			case DEPTH32F_STENCIL8 -> new int[] {GL30.GL_DEPTH32F_STENCIL8, GL30.GL_DEPTH_STENCIL, GL30.GL_FLOAT_32_UNSIGNED_INT_24_8_REV};
		};
	}

	/** Binds a texture to the unit now active for changing or reading it, and says what was bound there, to put back. */
	private static int edit(int texture) {
		int before = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
		return before;
	}

	@Override
	public GpuTexture createTexture(TextureDesc desc) {
		int id = GL11.glGenTextures();
		int before = edit(id);
		int[] format = format(desc.format());
		int width = desc.width(), height = desc.height();
		for (int level = 0; level < desc.mipLevels(); level++) {
			GL11.glTexImage2D(GL11.GL_TEXTURE_2D, level, format[0], width, height, 0, format[1], format[2], (ByteBuffer) null);
			width = Math.max(1, width / 2);
			height = Math.max(1, height / 2);
		}
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, desc.mipLevels() - 1);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, desc.mipLevels() > 1 ? GL11.GL_NEAREST_MIPMAP_NEAREST : GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, before);
		budget.onAllocate(desc.category(), desc.sizeBytes());
		return new Texture(id, desc.label(), desc.width(), desc.height(), desc.format(), desc);
	}

	@Override
	public GpuTexture importTexture(String label, long nativeHandle) {
		int id = Math.toIntExact(nativeHandle);
		if (!GL11.glIsTexture(id))
			throw new IllegalArgumentException(label + ": " + id + " is not a texture");
		int before = edit(id);
		int width = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
		int height = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
		// (depth textures are told apart by what they store, as the 4.6 device tells them: the game's has an unsized format)
		TextureFormat format = TextureFormat.RGBA8;
		if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL14.GL_TEXTURE_DEPTH_SIZE) > 0) {
			boolean stencil = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL30.GL_TEXTURE_STENCIL_SIZE) > 0;
			boolean floating = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL30.GL_TEXTURE_DEPTH_TYPE) == GL11.GL_FLOAT;
			format = stencil ? floating ? TextureFormat.DEPTH32F_STENCIL8 : TextureFormat.DEPTH24_STENCIL8 : floating ? TextureFormat.DEPTH32F : TextureFormat.DEPTH24;
		} else {
			int internal = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
			for (TextureFormat each : TextureFormat.values())
				if (each.kind() == TextureFormat.Kind.COLOR && format(each)[0] == internal)
					format = each;
		}
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, before);
		return new Texture(id, label, width, height, format, null);
	}

	/** The game's settings for moving pixels to or from memory, put to the defaults for one transfer and put back after. */
	private static void transfer(boolean pack, int buffer, Runnable transfer) {
		int[] names = pack ? new int[] {GL12.GL_PACK_ROW_LENGTH, GL12.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_SKIP_ROWS, GL11.GL_PACK_ALIGNMENT}
			: new int[] {GL12.GL_UNPACK_ROW_LENGTH, GL12.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_ALIGNMENT};
		int[] defaults = {0, 0, 0, 1}, previous = new int[names.length];
		int target = pack ? GL21.GL_PIXEL_PACK_BUFFER : GL21.GL_PIXEL_UNPACK_BUFFER;
		int previousBuffer = GL11.glGetInteger(pack ? GL21.GL_PIXEL_PACK_BUFFER_BINDING : GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
		for (int i = 0; i < names.length; i++) {
			previous[i] = GL11.glGetInteger(names[i]);
			GL11.glPixelStorei(names[i], defaults[i]);
		}
		GL15.glBindBuffer(target, buffer);
		transfer.run();
		GL15.glBindBuffer(target, previousBuffer);
		for (int i = 0; i < names.length; i++)
			GL11.glPixelStorei(names[i], previous[i]);
	}

	@Override
	public void readTexture(GpuTexture texture, int level, ByteBuffer into) {
		int width = Math.max(1, texture.width() >> level), height = Math.max(1, texture.height() >> level);
		if (into.remaining() < width * height * 4)
			throw new IllegalArgumentException(texture.label() + " level " + level + " needs " + width * height * 4 + " bytes, given " + into.remaining());
		int before = edit(id(texture));
		transfer(true, 0, () -> GL11.glGetTexImage(GL11.GL_TEXTURE_2D, level, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, into));
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, before);
	}

	/** A framebuffer of the device's own that a texture is attached to while it is copied to a buffer; 0 until the first. */
	private int readThrough;

	@Override
	public void copyTextureToBuffer(GpuTexture texture, int level, GpuBuffer to, long offset) {
		int width = Math.max(1, texture.width() >> level), height = Math.max(1, texture.height() >> level);
		checkRange(to, offset, (long) width * height * 4);
		TextureFormat format = texture.format();
		if (format.kind() == TextureFormat.Kind.COLOR && format != TextureFormat.R8UI && format != TextureFormat.RG32UI) {
			// (a colour texture is read as a framebuffer's pixels: with a pixel-pack buffer bound the driver writes there in its
			// own time. Apple's driver does that for glReadPixels, and not for glGetTexImage, which waited for all the GPU had
			// been given: 14.7 ms of a frame in the exposure meter on an M5, measured 2026-12-09)
			if (readThrough == 0)
				readThrough = GL30.glGenFramebuffers();
			int beforeRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readThrough);
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, id(texture), level);
			GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
			transfer(true, ((Buffer) to).id, () -> GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, offset));
			GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
			GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, beforeRead);
		} else {
			int before = edit(id(texture));
			transfer(true, ((Buffer) to).id, () -> GL11.glGetTexImage(GL11.GL_TEXTURE_2D, level, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, offset));
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, before);
		}
		gpuWrote((Buffer) to);
	}

	@Override
	public void writeTexture(GpuTexture texture, int level, ByteBuffer pixels) {
		int width = Math.max(1, texture.width() >> level), height = Math.max(1, texture.height() >> level);
		// (an RGBA32F texture is given four floats a pixel, as it holds them; any other, four bytes)
		boolean floats = texture.format() == TextureFormat.RGBA32F;
		int bytes = floats ? 16 : 4;
		if (pixels.remaining() < width * height * bytes)
			throw new IllegalArgumentException(texture.label() + " level " + level + " needs " + width * height * bytes + " bytes, given " + pixels.remaining());
		int before = edit(id(texture));
		transfer(false, 0, () -> GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, level, 0, 0, width, height, GL11.GL_RGBA, floats ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, pixels));
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, before);
	}

	@Override
	public void writeTextureRows(GpuTexture texture, int y, int rows, ByteBuffer pixels) {
		boolean floats = texture.format() == TextureFormat.RGBA32F;
		int width = texture.width(), bytes = floats ? 16 : 4;
		if (y < 0 || rows <= 0 || y + rows > texture.height())
			throw new IllegalArgumentException(texture.label() + ": rows " + y + " to " + (y + rows) + " of " + texture.height());
		if (pixels.remaining() < width * rows * bytes)
			throw new IllegalArgumentException(texture.label() + " rows " + y + " to " + (y + rows) + " need " + width * rows * bytes + " bytes, given " + pixels.remaining());
		int before = edit(id(texture));
		transfer(false, 0, () -> GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, y, width, rows, GL11.GL_RGBA, floats ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, pixels));
		GL11.glBindTexture(GL11.GL_TEXTURE_2D, before);
	}

	// ---- framebuffers

	private static final class Framebuffer implements GpuFramebuffer {
		final int id, status, width, height;
		final String label;
		int regionX, regionY, regionWidth, regionHeight;

		Framebuffer(int id, String label, int status, int width, int height) {
			this.id = id;
			this.label = label;
			this.status = status;
			this.width = width;
			this.height = height;
			this.regionWidth = width;
			this.regionHeight = height;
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
		public boolean isComplete() {
			return status == GL30.GL_FRAMEBUFFER_COMPLETE;
		}

		@Override
		public String status() {
			return isComplete() ? "complete" : "status 0x" + Integer.toHexString(status);
		}

		@Override
		public String label() {
			return label;
		}

		@Override
		public void close() {
			GL30.glDeleteFramebuffers(id);
		}
	}

	@Override
	public GpuFramebuffer createFramebuffer(FramebufferDesc desc) {
		int id = GL30.glGenFramebuffers();
		int before = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, id);
		List<GpuTexture> colors = desc.colors();
		int[] drawBuffers = new int[colors.size()];
		for (int i = 0; i < colors.size(); i++) {
			GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL11.GL_TEXTURE_2D, id(colors.get(i)), 0);
			drawBuffers[i] = GL30.GL_COLOR_ATTACHMENT0 + i;
		}
		if (drawBuffers.length == 0)
			GL11.glDrawBuffer(GL11.GL_NONE);
		else
			GL20.glDrawBuffers(drawBuffers);
		if (desc.depth() != null) {
			int attachment = desc.depth().format().kind() == TextureFormat.Kind.DEPTH_STENCIL ? GL30.GL_DEPTH_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
			GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, id(desc.depth()), 0);
		}
		int status = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, before);
		GpuTexture sized = colors.isEmpty() ? desc.depth() : colors.get(0);
		return new Framebuffer(id, desc.label(), status, sized.width(), sized.height());
	}

	@Override
	public long nativeHandle(GpuFramebuffer target) {
		return ((Framebuffer) target).id;
	}

	@Override
	public void setRegion(GpuFramebuffer target, int x, int y, int width, int height) {
		Framebuffer framebuffer = (Framebuffer) target;
		framebuffer.regionX = x;
		framebuffer.regionY = y;
		framebuffer.regionWidth = width;
		framebuffer.regionHeight = height;
	}

	private final float[] clearValue = new float[4];
	private final ByteBuffer clearMask = ByteBuffer.allocateDirect(4);

	@Override
	public void clearColor(GpuFramebuffer target, int index, float red, float green, float blue, float alpha) {
		// a clear obeys the scissor box and the colour mask, either of which the game may have left set
		boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, clearMask);
		int before = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		GL11.glDisable(GL11.GL_SCISSOR_TEST);
		GL11.glColorMask(true, true, true, true);
		clearValue[0] = red;
		clearValue[1] = green;
		clearValue[2] = blue;
		clearValue[3] = alpha;
		if (COUNT_PASSES)
			notePass(target, "clear");
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, ((Framebuffer) target).id);
		GL30.glClearBufferfv(GL11.GL_COLOR, index, clearValue);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, before);
		GL11.glColorMask(clearMask.get(0) != 0, clearMask.get(1) != 0, clearMask.get(2) != 0, clearMask.get(3) != 0);
		if (scissor)
			GL11.glEnable(GL11.GL_SCISSOR_TEST);
	}

	@Override
	public void clearDepth(GpuFramebuffer target, float depth) {
		Framebuffer framebuffer = (Framebuffer) target;
		// a clear obeys the depth write switch, which the game may have left off, and is limited by the scissor box, which
		// is how one part of a framebuffer is cleared
		boolean writes = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		int[] box = new int[4];
		GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, box);
		int before = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		GL11.glDepthMask(true);
		GL11.glEnable(GL11.GL_SCISSOR_TEST);
		GL11.glScissor(framebuffer.regionX, framebuffer.regionY, framebuffer.regionWidth, framebuffer.regionHeight);
		if (COUNT_PASSES)
			notePass(target, "clear depth");
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer.id);
		GL30.glClearBufferfv(GL11.GL_DEPTH, 0, new float[] {depth});
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, before);
		GL11.glScissor(box[0], box[1], box[2], box[3]);
		if (!scissor)
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
		GL11.glDepthMask(writes);
	}

	// ---- programs

	private static final class Program implements GpuProgram {
		/** The program, or 0 for one OpenGL 4.1 has no form of: it draws nothing. */
		final int id;
		final String label;
		/** Where the vertex shader is told each draw's base instance and its number among the draws of one call; -1 for a shader that asks neither. */
		final int baseInstance, drawId;
		/**
		 * For each storage binding the shaders read as a buffer texture (at unit {@link #STORAGE_UNITS} plus the binding): 1, 2
		 * or 3 for floats, whole numbers, or whole numbers without sign; 0 for a binding they do not read.
		 */
		final int[] storage = new int[16];

		Program(int id, String label, int baseInstance, int drawId) {
			this.id = id;
			this.label = label;
			this.baseInstance = baseInstance;
			this.drawId = drawId;
		}

		@Override
		public String label() {
			return label;
		}

		@Override
		public void close() {
			if (id != 0)
				GL20.glDeleteProgram(id);
		}
	}

	@Override
	public GpuProgram createProgram(ProgramDesc desc) {
		if (desc.sources().containsKey(ShaderStage.COMPUTE)) {
			sayOnce("no compute shaders: " + desc.label() + " does nothing");
			return new Program(0, desc.label(), -1, -1);
		}
		Map<String, Integer> samplers = new java.util.LinkedHashMap<>(), blocks = new java.util.LinkedHashMap<>();
		Map<ShaderStage, String> sources = new java.util.EnumMap<>(ShaderStage.class);
		try {
			for (Map.Entry<ShaderStage, String> stage : desc.sources().entrySet()) {
				Glsl41.Result made = Glsl41.convert(stage.getValue(), Glsl41.THE_RAYS_ANSWERS);
				sources.put(stage.getKey(), made.source());
				samplers.putAll(made.samplers());
				blocks.putAll(made.blocks());
			}
		} catch (Glsl41.Unsupported e) {
			sayOnce(desc.label() + " draws nothing: " + e.getMessage().replace('\n', ' '));
			return new Program(0, desc.label(), -1, -1);
		}
		int program = GL20.glCreateProgram();
		List<Integer> shaders = new ArrayList<>();
		try {
			for (Map.Entry<ShaderStage, String> stage : sources.entrySet()) {
				int shader = GL20.glCreateShader(stage.getKey() == ShaderStage.VERTEX ? GL20.GL_VERTEX_SHADER : GL20.GL_FRAGMENT_SHADER);
				shaders.add(shader);
				GL20.glShaderSource(shader, stage.getValue());
				GL20.glCompileShader(shader);
				if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE)
					throw new ShaderCompileException(desc.label(), stage.getKey() + " stage did not compile as GLSL 4.10", GL20.glGetShaderInfoLog(shader));
				GL20.glAttachShader(program, shader);
			}
			GL20.glLinkProgram(program);
			if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE)
				throw new ShaderCompileException(desc.label(), "program did not link", GL20.glGetProgramInfoLog(program));
		} catch (RuntimeException e) {
			for (int shader : shaders)
				GL20.glDeleteShader(shader);
			GL20.glDeleteProgram(program);
			throw e;
		}
		for (int shader : shaders) {
			GL20.glDetachShader(program, shader);
			GL20.glDeleteShader(shader);
		}
		// what 4.20's binding qualifier would have said: each sampler's unit and each uniform block's binding point
		int before = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		GL20.glUseProgram(program);
		for (Map.Entry<String, Integer> sampler : samplers.entrySet()) {
			int location = GL20.glGetUniformLocation(program, sampler.getKey());
			if (location >= 0)
				GL20.glUniform1i(location, sampler.getValue());
		}
		for (Map.Entry<String, Integer> block : blocks.entrySet()) {
			int index = GL31.glGetUniformBlockIndex(program, block.getKey());
			if (index != GL31.GL_INVALID_INDEX)
				GL31.glUniformBlockBinding(program, index, block.getValue());
		}
		GL20.glUseProgram(before);
		programLabels.put(program, desc.label());
		Program made = new Program(program, desc.label(), GL20.glGetUniformLocation(program, Glsl41.BASE_INSTANCE), GL20.glGetUniformLocation(program, Glsl41.DRAW_ID));
		// which storage bindings it reads as buffer textures, and how: by each such sampler's type and unit
		try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
			java.nio.IntBuffer size = stack.mallocInt(1), type = stack.mallocInt(1);
			for (int i = 0, count = GL20.glGetProgrami(program, GL20.GL_ACTIVE_UNIFORMS); i < count; i++) {
				String name = GL20.glGetActiveUniform(program, i, size, type);
				int kind = type.get(0) == GL31.GL_SAMPLER_BUFFER ? 1 : type.get(0) == GL31.GL_INT_SAMPLER_BUFFER ? 2 : type.get(0) == GL31.GL_UNSIGNED_INT_SAMPLER_BUFFER ? 3 : 0;
				Integer unit = samplers.get(name);
				if (kind != 0 && unit != null && unit >= STORAGE_UNITS && unit < STORAGE_UNITS + made.storage.length)
					made.storage[unit - STORAGE_UNITS] = kind;
			}
		}
		return made;
	}

	/**
	 * OpenGL 4.1 has no storage buffers. A shader's 4.1 form reads one as a buffer texture, four numbers a texel, at this
	 * texture unit plus the storage binding: above every unit the engine's and the game's own textures use.
	 */
	public static final int STORAGE_UNITS = 48;

	/** Binds the storage buffers a program reads as buffer textures, or with {@code bind} false lets go of them. */
	private void bindStorage(Program program, List<BufferBinding> storage, boolean bind) {
		for (BufferBinding binding : storage) {
			int kind = binding.index() < program.storage.length ? program.storage[binding.index()] : 0;
			if (kind == 0)
				continue;
			Buffer buffer = (Buffer) binding.buffer();
			GL13.glActiveTexture(GL13.GL_TEXTURE0 + STORAGE_UNITS + binding.index());
			if (bind && buffer.views[kind - 1] == 0) {
				buffer.views[kind - 1] = GL11.glGenTextures();
				GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, buffer.views[kind - 1]);
				GL31.glTexBuffer(GL31.GL_TEXTURE_BUFFER, kind == 1 ? GL30.GL_RGBA32F : kind == 2 ? GL30.GL_RGBA32I : GL30.GL_RGBA32UI, buffer.id);
			} else
				GL11.glBindTexture(GL31.GL_TEXTURE_BUFFER, bind ? buffer.views[kind - 1] : 0);
		}
	}

	// ---- samplers, vertex layouts, timers

	private static final class Sampler implements GpuSampler {
		final int id;
		final String label;

		Sampler(int id, String label) {
			this.id = id;
			this.label = label;
		}

		@Override
		public String label() {
			return label;
		}

		@Override
		public void close() {
			GL33.glDeleteSamplers(id);
		}
	}

	@Override
	public GpuSampler createSampler(SamplerDesc desc) {
		int id = GL33.glGenSamplers();
		int magnify = desc.linear() ? GL11.GL_LINEAR : GL11.GL_NEAREST;
		int minify = switch (desc.mips()) {
			case NONE -> magnify;
			case NEAREST_BLENDED -> GL11.GL_NEAREST_MIPMAP_LINEAR;
		};
		GL33.glSamplerParameteri(id, GL11.GL_TEXTURE_MIN_FILTER, minify);
		GL33.glSamplerParameteri(id, GL11.GL_TEXTURE_MAG_FILTER, magnify);
		GL33.glSamplerParameteri(id, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL33.glSamplerParameteri(id, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		if (desc.compare()) {
			GL33.glSamplerParameteri(id, GL14.GL_TEXTURE_COMPARE_MODE, GL30.GL_COMPARE_REF_TO_TEXTURE);
			GL33.glSamplerParameteri(id, GL14.GL_TEXTURE_COMPARE_FUNC, GL11.GL_LEQUAL);
		}
		return new Sampler(id, desc.label());
	}

	private static final class Layout implements GpuVertexLayout {
		final int id;
		final VertexLayoutDesc desc;
		/**
		 * The vertex and index buffers its attributes were last pointed into: 4.1 says where an attribute is with its buffer
		 * bound. The buffers themselves and not their numbers, which OpenGL gives again to a new buffer once one is deleted.
		 */
		Buffer vertices, indices;

		Layout(int id, VertexLayoutDesc desc) {
			this.id = id;
			this.desc = desc;
		}

		@Override
		public String label() {
			return desc.label();
		}

		@Override
		public void close() {
			GL30.glDeleteVertexArrays(id);
		}
	}

	@Override
	public GpuVertexLayout createVertexLayout(VertexLayoutDesc desc) {
		return new Layout(GL30.glGenVertexArrays(), desc);
	}

	/** Binds a layout with its attributes read from these buffers. The vertex array binding is the scope's to put back. */
	private static void bind(Layout layout, GpuBuffer vertices, GpuBuffer indices) {
		GL30.glBindVertexArray(layout.id);
		if (layout.vertices != vertices) {
			int before = GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, ((Buffer) vertices).id);
			for (VertexLayoutDesc.Attribute attribute : layout.desc.attributes()) {
				int type = switch (attribute.type()) {
					case U8 -> GL11.GL_UNSIGNED_BYTE;
					case I8 -> GL11.GL_BYTE;
					case U16 -> GL11.GL_UNSIGNED_SHORT;
				};
				GL20.glEnableVertexAttribArray(attribute.location());
				if (attribute.conversion() == VertexLayoutDesc.Conversion.INTEGER)
					GL30.glVertexAttribIPointer(attribute.location(), attribute.components(), type, layout.desc.stride(), attribute.offset());
				else
					GL20.glVertexAttribPointer(attribute.location(), attribute.components(), type, true, layout.desc.stride(), attribute.offset());
			}
			GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, before);
			layout.vertices = (Buffer) vertices;
		}
		if (layout.indices != indices) {
			// (the index buffer's binding belongs to the vertex array, so nothing of the game's is changed)
			GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ((Buffer) indices).id);
			layout.indices = (Buffer) indices;
		}
	}

	@Override
	public GpuTimer createTimer(String label) {
		return new Gl41Timer(label);
	}

	@Override
	public GpuTimestamps createTimestamps(String label, int size) {
		return new GpuTimestamps() {
			@Override
			public int size() {
				return size;
			}

			@Override
			public void stamp(int index) {}

			@Override
			public boolean ready(int index) {
				return false;
			}

			@Override
			public long read(int index) {
				return 0;
			}

			@Override
			public String label() {
				return label;
			}

			@Override
			public void close() {}
		};
	}

	// ---- state

	/** The texture units a pass may bind to; a scope saves all of them, since it cannot know which its calls will use. */
	private static final int SCOPE_UNITS = 17;
	/** The scope in progress, whose saved state every call inside it shares; null outside one. */
	private SavedState scope;
	private float[] offsetBefore;

	/**
	 * The graphics state a draw is about to change, asked of the driver so it can be put back: the game and every other
	 * mod draw with this same context and keep their own records of what is bound and enabled. As the 4.6 device's, without
	 * the game's own record in the driver's place (that saving of time is for later).
	 */
	private final class SavedState implements StateScope {
		final int[] units;
		final boolean target;
		final int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM), layout = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING),
			unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		final int[] boundTextures, boundSamplers;
		final boolean blend = GL11.glIsEnabled(GL11.GL_BLEND), depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST), cull = GL11.glIsEnabled(GL11.GL_CULL_FACE),
			depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK), scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST),
			offset = GL11.glIsEnabled(GL11.GL_POLYGON_OFFSET_FILL), stencil = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
		final int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC), sourceColor = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB),
			targetColor = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB), sourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA),
			targetAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA), cullMode = GL11.glGetInteger(GL11.GL_CULL_FACE_MODE),
			frontFace = GL11.glGetInteger(GL11.GL_FRONT_FACE), blendColor = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB),
			blendAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
		final ByteBuffer colorMask = ByteBuffer.allocateDirect(4);
		final int uniformPoint = GL30.glGetIntegeri(GL31.GL_UNIFORM_BUFFER_BINDING, 0), uniformGeneral = GL11.glGetInteger(GL31.GL_UNIFORM_BUFFER_BINDING);
		int drawFramebuffer;
		final int[] viewport = new int[4];
		SavedState replacedBy;

		SavedState(int[] units, boolean target) {
			this.units = units;
			this.target = target;
			GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, colorMask);
			boundTextures = new int[units.length];
			boundSamplers = new int[units.length];
			for (int i = 0; i < units.length; i++) {
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + units[i]);
				boundTextures[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
				boundSamplers[i] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
			}
			if (target) {
				drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
				GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
			}
			// what the engine's draws never set but always depend on
			GL11.glColorMask(true, true, true, true);
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
			GL11.glDisable(GL11.GL_STENCIL_TEST);
			GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
			GL11.glFrontFace(GL11.GL_CCW);
			GL11.glCullFace(GL11.GL_BACK);
			GL14.glBlendEquation(GL14.GL_FUNC_ADD);
		}

		void restore() {
			if (target) {
				GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
				GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
			}
			set(GL11.GL_BLEND, blend);
			GL14.glBlendFuncSeparate(sourceColor, targetColor, sourceAlpha, targetAlpha);
			GL20.glBlendEquationSeparate(blendColor, blendAlpha);
			GL11.glColorMask(colorMask.get(0) != 0, colorMask.get(1) != 0, colorMask.get(2) != 0, colorMask.get(3) != 0);
			if (scissor)
				GL11.glEnable(GL11.GL_SCISSOR_TEST);
			if (stencil)
				GL11.glEnable(GL11.GL_STENCIL_TEST);
			if (offset)
				GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
			GL11.glFrontFace(frontFace);
			GL11.glCullFace(cullMode);
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, uniformPoint);
			GL15.glBindBuffer(GL31.GL_UNIFORM_BUFFER, uniformGeneral);
			set(GL11.GL_CULL_FACE, cull);
			GL11.glDepthMask(depthMask);
			GL11.glDepthFunc(depthFunc);
			set(GL11.GL_DEPTH_TEST, depthTest);
			for (int i = 0; i < units.length; i++) {
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + units[i]);
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, boundTextures[i]);
				GL33.glBindSampler(units[i], boundSamplers[i]);
			}
			GL13.glActiveTexture(unit);
			GL30.glBindVertexArray(layout);
			GL20.glUseProgram(program);
		}

		@Override
		public void close() {
			if (replacedBy != null) {
				replacedBy.close();
				return;
			}
			if (scope == this) {
				scope = null;
				restore();
			}
		}
	}

	private static void set(int what, boolean on) {
		if (on)
			GL11.glEnable(what);
		else
			GL11.glDisable(what);
	}

	@Override
	public StateScope preserveState() {
		return preserveState(SCOPE_UNITS);
	}

	@Override
	public StateScope preserveState(int unitCount) {
		if (scope != null)
			throw new IllegalStateException("a state scope is already open");
		if (unitCount < 0 || unitCount > SCOPE_UNITS)
			throw new IllegalArgumentException(unitCount + " texture units");
		int[] units = new int[unitCount];
		for (int i = 0; i < unitCount; i++)
			units[i] = i;
		scope = new SavedState(units, true);
		return scope;
	}

	/** Saves state for one call, unless a scope is open and has already saved it. */
	private SavedState save(List<TextureBinding> textures, boolean target) {
		if (scope != null)
			return null;
		int[] units = new int[textures.size()];
		for (int i = 0; i < units.length; i++)
			units[i] = textures.get(i).unit();
		return new SavedState(units, target);
	}

	private static void restore(SavedState saved) {
		if (saved != null)
			saved.restore();
	}

	private void bindTextures(List<TextureBinding> textures) {
		for (TextureBinding binding : textures) {
			GL13.glActiveTexture(GL13.GL_TEXTURE0 + binding.unit());
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, id(binding.texture()));
			GL33.glBindSampler(binding.unit(), ((Sampler) binding.sampler()).id);
		}
	}

	/** A dev count ({@code -Daetheris.gl41Passes=true}): the targets the engine's draws and clears go to, in order, each frame. */
	private static final boolean COUNT_PASSES = Boolean.getBoolean("aetheris.gl41Passes");
	private final List<String> passes = new ArrayList<>();
	private String lastPass = "";
	private int passFrames, passCalls;

	private void notePass(GpuFramebuffer target, String what) {
		String label = target == null ? "(the frame's)" : ((Framebuffer) target).label;
		passCalls++;
		if (!label.equals(lastPass)) {
			passes.add(label + " [" + what + "]");
			lastPass = label;
		}
		if (what.startsWith("terrain/resolve")) {
			if (++passFrames % 300 == 0)
				LOGGER.info("Aetheris - OpenGL (4.1): passes: {} changes of target in {} draws and clears a frame: {}", passes.size(), passCalls, String.join(" > ", passes));
			passes.clear();
			passCalls = 0;
		}
	}

	private void bind(GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		if (COUNT_PASSES)
			notePass(target, programLabels.getOrDefault(GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM), "?"));
		if (target != null) {
			Framebuffer framebuffer = (Framebuffer) target;
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer.id);
			GL11.glViewport(framebuffer.regionX, framebuffer.regionY, framebuffer.regionWidth, framebuffer.regionHeight);
		} else if (scope != null) {
			// "the frame's current target" is the one that was bound when the scope began, whatever a call since has bound
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scope.drawFramebuffer);
			GL11.glViewport(scope.viewport[0], scope.viewport[1], scope.viewport[2], scope.viewport[3]);
		}
		bindTextures(textures);
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, ((Buffer) uniforms).id);
	}

	/**
	 * OpenGL 4.1 itself has no way to say a texture being drawn into may be read. The texture barrier, where the context
	 * has it, is what the 4.6 device calls. Where it has none, the next draw reads a copy of each texture it also draws
	 * into, made just before it ({@link #readAside}): the same pixels, and no more textures for the shader to read.
	 */
	@Override
	public void readOwnPixels() {
		switch (textureBarrier) {
			case 1 -> ARBTextureBarrier.glTextureBarrier();
			case 2 -> NVTextureBarrier.glTextureBarrierNV();
			default -> ownPixels = true;
		}
	}

	/** Whether {@link #readOwnPixels} was said, without a barrier, and no draw has been made since. */
	private boolean ownPixels;
	/** Two framebuffers of this device's own, to copy one texture into another; 0 until wanted. */
	private int asideFrom, asideTo;
	/** The copies a draw reads in the place of what it draws into: the textures themselves, kept for the next frame. */
	private final List<Texture> aside = new ArrayList<>();
	private int colorAttachments;

	/**
	 * After {@link #readOwnPixels}, without a barrier, with the draw's target bound and its textures bound: each of those
	 * textures that is also a colour of the target is copied aside, and the copy is bound in its place. The draw then reads
	 * what the earlier draws wrote and never the texture it writes.
	 */
	private void readAside(List<TextureBinding> textures) {
		ownPixels = false;
		int target = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
		if (target == 0)
			return;
		if (colorAttachments == 0)
			colorAttachments = GL11.glGetInteger(GL30.GL_MAX_COLOR_ATTACHMENTS);
		// (asked of the framebuffer bound, as the frame's own target is not one of this device's)
		int[] colors = new int[colorAttachments];
		for (int i = 0; i < colors.length; i++)
			if (GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) == GL11.GL_TEXTURE)
				colors[i] = GL30.glGetFramebufferAttachmentParameteri(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0 + i, GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
		Map<Texture, Texture> copied = new java.util.HashMap<>();
		for (TextureBinding binding : textures) {
			Texture source = (Texture) binding.texture();
			boolean drawn = false;
			for (int color : colors)
				drawn |= color == source.id;
			if (!drawn)
				continue;
			Texture copy = copied.get(source);
			if (copy == null) {
				copy = asideFor(source, copied.values());
				copyAside(source, copy, target);
				copied.put(source, copy);
			}
			GL13.glActiveTexture(GL13.GL_TEXTURE0 + binding.unit());
			GL11.glBindTexture(GL11.GL_TEXTURE_2D, copy.id);
		}
	}

	/** A texture of the same size and format as {@code source} that is not one of {@code taken}; one of a size no longer drawn at is let go of. */
	private Texture asideFor(Texture source, java.util.Collection<Texture> taken) {
		for (Texture each : aside)
			if (!taken.contains(each) && each.format == source.format && each.width == source.width && each.height == source.height)
				return each;
		aside.removeIf(each -> {
			boolean stale = !taken.contains(each) && each.format == source.format;
			if (stale)
				each.close();
			return stale;
		});
		Texture made = (Texture) createTexture(TextureDesc.of("read aside: " + source.label, source.width, source.height, source.format, MemoryCategory.FRAME));
		aside.add(made);
		return made;
	}

	/** Copies the first level of one texture into another of its size, and puts the draw framebuffer back to {@code target}. */
	private void copyAside(Texture from, Texture to, int target) {
		if (asideFrom == 0) {
			asideFrom = GL30.glGenFramebuffers();
			asideTo = GL30.glGenFramebuffers();
		}
		int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
		// (a copy between framebuffers obeys the scissor box; and with sRGB writing on, it would convert an sRGB texture)
		boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST), srgb = GL11.glIsEnabled(GL30.GL_FRAMEBUFFER_SRGB);
		GL11.glDisable(GL11.GL_SCISSOR_TEST);
		GL11.glDisable(GL30.GL_FRAMEBUFFER_SRGB);
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, asideFrom);
		GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, from.id, 0);
		GL11.glReadBuffer(GL30.GL_COLOR_ATTACHMENT0);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, asideTo);
		GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, to.id, 0);
		GL11.glDrawBuffer(GL30.GL_COLOR_ATTACHMENT0);
		GL30.glBlitFramebuffer(0, 0, from.width, from.height, 0, 0, to.width, to.height, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
		// (neither keeps hold of a texture that may later be deleted)
		GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
		GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, 0, 0);
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, target);
		GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
		if (srgb)
			GL11.glEnable(GL30.GL_FRAMEBUFFER_SRGB);
		if (scissor)
			GL11.glEnable(GL11.GL_SCISSOR_TEST);
	}

	@Override
	public void blendConstant(float red, float green, float blue, float alpha) {
		GL14.glBlendColor(red, green, blue, alpha);
	}

	@Override
	public void drawForeign(GpuFramebuffer target, List<TextureBinding> textures, List<BufferBinding> storage, Runnable draw) {
		SavedState open = scope;
		SavedState around = null;
		if (open != null) {
			// (the foreign code binds and enables by the game's record: the state is made what that record says first)
			scope = null;
			open.restore();
		} else {
			around = save(textures, true);
			around.restore();
		}
		Framebuffer framebuffer = (Framebuffer) target;
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer.id);
		GL11.glViewport(framebuffer.regionX, framebuffer.regionY, framebuffer.regionWidth, framebuffer.regionHeight);
		int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		bindTextures(textures);
		GL13.glActiveTexture(active);
		if (!storage.isEmpty())
			sayOnce("no storage buffers: what another mod's shaders were to read from them is not there");
		try {
			draw.run();
		} finally {
			active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
			for (TextureBinding binding : textures) {
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + binding.unit());
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
				GL33.glBindSampler(binding.unit(), 0);
			}
			GL13.glActiveTexture(active);
			if (open != null) {
				GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, open.drawFramebuffer);
				GL11.glViewport(open.viewport[0], open.viewport[1], open.viewport[2], open.viewport[3]);
				// (the state as the foreign code left it is what its record now says; the scope goes on from here)
				SavedState fresh = new SavedState(open.units, true);
				open.replacedBy = fresh;
				scope = fresh;
			} else {
				around.restore();
			}
		}
	}

	// ---- draws

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, int groupsX, int groupsY, int groupsZ) {
		sayOnce("a compute pass was asked for and not run: " + program.label());
	}

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, List<TextureBinding> textures, List<ImageBinding> images, GpuBuffer uniforms,
		int groupsX, int groupsY, int groupsZ) {
		sayOnce("a compute pass was asked for and not run: " + program.label());
	}

	/** Whether this program can draw; one that cannot is said once. */
	private boolean draws(GpuProgram program) {
		if (((Program) program).id != 0)
			return true;
		sayOnce("a draw was asked of " + program.label() + ", which OpenGL 4.1 has no form of yet");
		return false;
	}

	@Override
	public void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		drawFullscreen(program, target, textures, uniforms, false, false, null);
	}

	@Override
	public void drawFullscreenBlended(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		drawFullscreen(program, target, textures, uniforms, true, false, null);
	}

	@Override
	public void drawFullscreenWithin(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms, boolean blend, int x, int y,
		int width, int height) {
		drawFullscreen(program, target, textures, uniforms, blend, false, new int[] {x, y, width, height});
	}

	@Override
	public void drawFullscreenDepth(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, List<BufferBinding> buffers, GpuBuffer uniforms) {
		drawFullscreen(program, target, textures, uniforms, false, true, null);
	}

	/** The scissor box as it was before a draw limited to a rectangle (drawFullscreenWithin). */
	private final int[] scissorBox = new int[4];

	/** @param within the pixels to run at, x, y, width and height, as the scissor test takes them; null for every pixel */
	private void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms, boolean blend, boolean depth,
		int[] within) {
		if (!draws(program))
			return;
		SavedState saved = save(textures, target != null);
		if (fullscreenLayout == 0)
			fullscreenLayout = GL30.glGenVertexArrays();
		GL20.glUseProgram(((Program) program).id);
		GL30.glBindVertexArray(fullscreenLayout);
		bind(target, textures, uniforms);
		if (ownPixels)
			readAside(textures);
		if (CHECK_SAMPLERS)
			checkSamplers();
		if (depth) {
			// (depth is written only while the test is on: so it is on, and always passes)
			GL11.glEnable(GL11.GL_DEPTH_TEST);
			GL11.glDepthFunc(GL11.GL_ALWAYS);
			GL11.glDepthMask(true);
		} else {
			GL11.glDisable(GL11.GL_DEPTH_TEST);
			GL11.glDepthMask(false);
		}
		if (blend) {
			GL11.glEnable(GL11.GL_BLEND);
			// colour mixed by the new alpha; the frame's own alpha is kept, since others read it as coverage
			GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);
		} else {
			GL11.glDisable(GL11.GL_BLEND);
		}
		GL11.glDisable(GL11.GL_CULL_FACE);
		// (after the copy aside above, which the scissor test must not limit; the saved state has the test off, and puts it
		// back on after if the game had it on: its box is put back here)
		if (within != null) {
			GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissorBox);
			GL11.glEnable(GL11.GL_SCISSOR_TEST);
			GL11.glScissor(within[0], within[1], within[2], within[3]);
		}
		// one triangle that covers the screen; the vertex shader makes its corners from the vertex number
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
		if (within != null) {
			GL11.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
		}
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		restore(saved);
	}

	@Override
	public void drawIndexedIndirect(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices, GpuBuffer commands,
		long commandOffset, int commandCount, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state) {
		if (commandCount == 0 || !draws(program))
			return;
		Program own = (Program) program;
		SavedState saved = beginIndirect(target, own, layout, vertices, indices, textures, storage, uniforms, state);
		// each command by itself, read here: its count of indices, of instances, its first index, base vertex and base instance
		ByteBuffer read = contents((Buffer) commands);
		for (int i = 0; i < commandCount; i++) {
			int at = Math.toIntExact(commandOffset) + i * 20;
			int count = read.getInt(at), instances = read.getInt(at + 4);
			if (count == 0 || instances == 0)
				continue;
			if (own.baseInstance >= 0)
				GL20.glUniform1i(own.baseInstance, read.getInt(at + 16));
			if (own.drawId >= 0)
				GL20.glUniform1i(own.drawId, i);
			GL32.glDrawElementsBaseVertex(GL11.GL_TRIANGLES, count, GL11.GL_UNSIGNED_INT, (long) read.getInt(at + 8) * Integer.BYTES, read.getInt(at + 12));
		}
		endIndirect(saved, own, storage, uniforms);
	}

	/** Each run's draws, gathered from its commands for one call: index counts, first indices in bytes, base vertices. */
	private java.nio.IntBuffer multiCounts = org.lwjgl.BufferUtils.createIntBuffer(1024), multiBases = org.lwjgl.BufferUtils.createIntBuffer(1024);
	private org.lwjgl.PointerBuffer multiFirsts = org.lwjgl.BufferUtils.createPointerBuffer(1024);

	/**
	 * What the runs share is bound once; then for each run its vertex buffer and its own storage buffers, and all its
	 * commands drawn in one call, in their order, as glMultiDrawElementsBaseVertex draws them one after another: the draws
	 * {@link #drawIndexedIndirect} makes for each run, and the same pixels. One call gives no draw a base instance or a
	 * number of its own, so a program that reads either, and a draw whose count is left on the GPU, go as before.
	 */
	@Override
	public void drawIndexedIndirectRuns(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer indices, GpuBuffer commands,
		GpuBuffer counts, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state, List<IndirectRun> runs) {
		Program own = (Program) program;
		if (counts != null || own.baseInstance >= 0 || own.drawId >= 0) {
			GfxDevice.super.drawIndexedIndirectRuns(target, program, layout, indices, commands, counts, textures, storage, uniforms, state, runs);
			return;
		}
		IndirectRun first = null;
		for (IndirectRun run : runs)
			if (run.commandCount() > 0) {
				first = run;
				break;
			}
		if (first == null || !draws(program))
			return;
		sayOnce("a mesh buffer's draws in one call: " + own.label);
		SavedState saved = beginIndirect(target, own, layout, first.vertices(), indices, textures, storage, uniforms, state);
		ByteBuffer read = contents((Buffer) commands);
		List<BufferBinding> runStorage = new ArrayList<>(2);
		for (IndirectRun run : runs) {
			if (run.commandCount() == 0)
				continue;
			if (multiCounts.capacity() < run.commandCount()) {
				int room = Integer.highestOneBit(run.commandCount() - 1) * 2;
				multiCounts = org.lwjgl.BufferUtils.createIntBuffer(room);
				multiBases = org.lwjgl.BufferUtils.createIntBuffer(room);
				multiFirsts = org.lwjgl.BufferUtils.createPointerBuffer(room);
			}
			multiCounts.clear();
			multiFirsts.clear();
			multiBases.clear();
			// (a command that draws nothing is left out, as drawIndexedIndirect leaves it out)
			int drawn = 0;
			for (int i = 0; i < run.commandCount(); i++) {
				int at = Math.toIntExact(run.commandOffset()) + i * 20;
				int count = read.getInt(at), instances = read.getInt(at + 4);
				if (count == 0 || instances == 0)
					continue;
				multiCounts.put(drawn, count);
				multiFirsts.put(drawn, (long) read.getInt(at + 8) * Integer.BYTES);
				multiBases.put(drawn, read.getInt(at + 12));
				drawn++;
			}
			if (drawn == 0)
				continue;
			bind((Layout) layout, run.vertices(), indices);
			runStorage.clear();
			runStorage.add(run.storage());
			if (run.more() != null)
				runStorage.add(run.more());
			bindStorage(own, runStorage, true);
			multiCounts.limit(drawn);
			multiFirsts.limit(drawn);
			multiBases.limit(drawn);
			GL32.glMultiDrawElementsBaseVertex(GL11.GL_TRIANGLES, multiCounts, GL11.GL_UNSIGNED_INT, multiFirsts, multiBases);
		}
		// (the runs' own bindings let go of as the shared ones are: each run's are at the same units)
		bindStorage(own, runStorage, false);
		endIndirect(saved, own, storage, uniforms);
	}

	/** Binds what an indirect draw reads and sets the state it draws with; what it returns is for {@link #endIndirect}. */
	private SavedState beginIndirect(GpuFramebuffer target, Program own, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state) {
		SavedState saved = save(textures, target != null);
		GL20.glUseProgram(own.id);
		bind((Layout) layout, vertices, indices);
		bind(target, textures, uniforms);
		if (ownPixels)
			readAside(textures);
		if (CHECK_SAMPLERS)
			checkSamplers();
		bindStorage(own, storage, true);
		GL11.glEnable(GL11.GL_DEPTH_TEST);
		GL11.glDepthFunc(GL11.GL_LEQUAL);
		GL11.glDepthMask(state.depthWrite());
		GL11.glEnable(GL11.GL_CULL_FACE);
		if (state.offset()) {
			offsetBefore = new float[] {GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_FACTOR), GL11.glGetFloat(GL11.GL_POLYGON_OFFSET_UNITS)};
			GL11.glPolygonOffset(state.offsetSlope(), state.offsetUnits());
			GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
		}
		if (state.blend()) {
			GL11.glEnable(GL11.GL_BLEND);
			// colour mixed by alpha; alpha accumulates as coverage, as in the translucent layer the game draws
			GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
		} else {
			GL11.glDisable(GL11.GL_BLEND);
		}
		return saved;
	}

	private void endIndirect(SavedState saved, Program own, List<BufferBinding> storage, GpuBuffer uniforms) {
		if (offsetBefore != null) {
			GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
			GL11.glPolygonOffset(offsetBefore[0], offsetBefore[1]);
			offsetBefore = null;
		}
		bindStorage(own, storage, false);
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		restore(saved);
	}

	@Override
	public void drawIndexedIndirectCount(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		GpuBuffer commands, long commandOffset, GpuBuffer counts, long countOffset, int maxCount, List<TextureBinding> textures, List<BufferBinding> storage,
		GpuBuffer uniforms, DrawState state) {
		sayOnce("a draw whose count is left on the GPU was asked for and not drawn: " + program.label());
	}

	@Override
	public void pushDebugGroup(String name) {}

	@Override
	public void popDebugGroup() {}

	@Override
	public OptionalLong availableVideoMemoryBytes() {
		return memoryInfo ? OptionalLong.of(GL11.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX) * 1024L) : OptionalLong.empty();
	}

	@Override
	public void close() {
		if (readThrough != 0) {
			GL30.glDeleteFramebuffers(readThrough);
			readThrough = 0;
		}
		if (fullscreenLayout != 0) {
			GL30.glDeleteVertexArrays(fullscreenLayout);
			fullscreenLayout = 0;
		}
		for (Texture each : aside)
			each.close();
		aside.clear();
		if (asideFrom != 0) {
			GL30.glDeleteFramebuffers(asideFrom);
			GL30.glDeleteFramebuffers(asideTo);
			asideFrom = asideTo = 0;
		}
	}

	private static void checkRange(GpuBuffer buffer, long offset, long size) {
		if (offset < 0 || size < 0 || offset + size > buffer.sizeBytes())
			throw new IndexOutOfBoundsException(buffer.label() + ": " + offset + "+" + size + " is outside its " + buffer.sizeBytes() + " bytes");
	}

	private static int id(GpuTexture texture) {
		return ((Texture) texture).id;
	}
}
