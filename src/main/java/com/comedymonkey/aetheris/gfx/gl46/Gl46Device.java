package com.comedymonkey.aetheris.gfx.gl46;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;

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
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL45;
import org.lwjgl.opengl.GL46;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.NVXGPUMemoryInfo;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.Capabilities;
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

/**
 * The device on OpenGL 4.6, in the context Minecraft is already using.
 * <p>
 * It shares that context with Minecraft and every other mod, so it changes as little bound state as it can: objects are
 * created and changed by name (direct state access), and the one binding it must change to run a compute shader, the
 * current program, is put back afterwards.
 */
public final class Gl46Device implements GfxDevice {
	private final Capabilities capabilities;
	private final MemoryBudget budget;
	private final boolean debugLabels;
	private final boolean memoryInfo;
	/** A vertex array with no inputs, for full-screen passes; made when first needed. */
	private int fullscreenLayout;

	/**
	 * @param budget      where every allocation and release is reported
	 * @param debugLabels name objects and passes for graphics debuggers
	 */
	public Gl46Device(MemoryBudget budget, boolean debugLabels) {
		this.budget = budget;
		this.debugLabels = debugLabels;
		Gl46DeviceIdentity.rememberCurrent();
		GLCapabilities gl = GL.getCapabilities();
		this.memoryInfo = gl.GL_NVX_gpu_memory_info;
		this.capabilities = detect(gl);
	}

	private Capabilities detect(GLCapabilities gl) {
		int major = GL11.glGetInteger(GL30.GL_MAJOR_VERSION), minor = GL11.glGetInteger(GL30.GL_MINOR_VERSION);
		OptionalLong totalMemory = memoryInfo
			? OptionalLong.of(GL11.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_DEDICATED_VIDMEM_NVX) * 1024L)
			: OptionalLong.empty();
		return new Capabilities(
			"OpenGL " + major + "." + minor,
			String.valueOf(GL11.glGetString(GL11.GL_VENDOR)),
			String.valueOf(GL11.glGetString(GL11.GL_RENDERER)),
			String.valueOf(GL11.glGetString(GL11.GL_VERSION)),
			gl.OpenGL45 || gl.GL_ARB_direct_state_access,
			gl.OpenGL43 || (gl.GL_ARB_compute_shader && gl.GL_ARB_shader_storage_buffer_object),
			gl.OpenGL46 || gl.GL_ARB_indirect_parameters,
			gl.OpenGL44 || gl.GL_ARB_buffer_storage,
			gl.OpenGL46 || gl.GL_ARB_shader_draw_parameters,
			gl.OpenGL45 || gl.GL_ARB_clip_control,
			gl.OpenGL33 || gl.GL_ARB_timer_query,
			gl.OpenGL43 || gl.GL_ARB_texture_view,
			gl.GL_KHR_parallel_shader_compile || gl.GL_ARB_parallel_shader_compile,
			gl.GL_ARB_sparse_buffer,
			gl.GL_EXT_memory_object && gl.GL_EXT_semaphore
				&& (gl.GL_EXT_memory_object_win32 && gl.GL_EXT_semaphore_win32 || gl.GL_EXT_memory_object_fd && gl.GL_EXT_semaphore_fd),
			GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE),
			totalMemory);
	}

	@Override
	public Capabilities capabilities() {
		return capabilities;
	}

	/** Where allocations are reported, for buffers made in this package on memory shared with another API (Gl46Sharing). */
	MemoryBudget budget() {
		return budget;
	}

	@Override
	public GpuBuffer createBuffer(BufferDesc desc) {
		int id = GL45.glCreateBuffers();
		ByteBuffer mapped = null;
		switch (desc.usage()) {
			case GPU_ONLY -> GL45.glNamedBufferStorage(id, desc.sizeBytes(), 0);
			case DYNAMIC -> GL45.glNamedBufferStorage(id, desc.sizeBytes(), GL44.GL_DYNAMIC_STORAGE_BIT);
			case CPU_READ_PERSISTENT -> {
				GL45.glNamedBufferStorage(id, desc.sizeBytes(), GL30.GL_MAP_READ_BIT | GL44.GL_MAP_PERSISTENT_BIT);
				mapped = GL45.glMapNamedBufferRange(id, 0, desc.sizeBytes(), GL30.GL_MAP_READ_BIT | GL44.GL_MAP_PERSISTENT_BIT);
				if (mapped == null) {
					GL15.glDeleteBuffers(id);
					throw new IllegalStateException("the driver would not map " + desc.label());
				}
			}
			case CPU_WRITE_PERSISTENT -> {
				GL45.glNamedBufferStorage(id, desc.sizeBytes(), GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT);
				mapped = GL45.glMapNamedBufferRange(id, 0, desc.sizeBytes(),
					GL30.GL_MAP_WRITE_BIT | GL44.GL_MAP_PERSISTENT_BIT | GL30.GL_MAP_FLUSH_EXPLICIT_BIT);
				if (mapped == null) {
					GL15.glDeleteBuffers(id);
					throw new IllegalStateException("the driver would not map " + desc.label());
				}
			}
		}
		label(GL43.GL_BUFFER, id, desc.label());
		budget.onAllocate(desc.category(), desc.sizeBytes());
		return new Gl46Buffer(id, desc, mapped, budget);
	}

	@Override
	public GpuTexture createTexture(TextureDesc desc) {
		int id = GL45.glCreateTextures(GL11.GL_TEXTURE_2D);
		GL45.glTextureStorage2D(id, desc.mipLevels(), Gl46Formats.internalFormat(desc.format()), desc.width(), desc.height());
		GL45.glTextureParameteri(id, GL11.GL_TEXTURE_MIN_FILTER, desc.mipLevels() > 1 ? GL11.GL_NEAREST_MIPMAP_NEAREST : GL11.GL_NEAREST);
		GL45.glTextureParameteri(id, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
		GL45.glTextureParameteri(id, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
		GL45.glTextureParameteri(id, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
		label(GL11.GL_TEXTURE, id, desc.label());
		budget.onAllocate(desc.category(), desc.sizeBytes());
		return new Gl46Texture(id, desc.label(), desc.width(), desc.height(), desc.format(), desc, budget);
	}

	@Override
	public GpuTexture importTexture(String label, long nativeHandle) {
		int id = Math.toIntExact(nativeHandle);
		if (!GL11.glIsTexture(id))
			throw new IllegalArgumentException(label + ": " + id + " is not a texture");
		int width = GL45.glGetTextureLevelParameteri(id, 0, GL11.GL_TEXTURE_WIDTH);
		int height = GL45.glGetTextureLevelParameteri(id, 0, GL11.GL_TEXTURE_HEIGHT);
		TextureFormat format = Gl46Formats.describe(id);
		return new Gl46Texture(id, label, width, height, format, null, null);
	}

	@Override
	public GpuFramebuffer createFramebuffer(FramebufferDesc desc) {
		int id = GL45.glCreateFramebuffers();
		List<GpuTexture> colors = desc.colors();
		int[] drawBuffers = new int[colors.size()];
		for (int i = 0; i < colors.size(); i++) {
			GL45.glNamedFramebufferTexture(id, GL30.GL_COLOR_ATTACHMENT0 + i, id(colors.get(i)), 0);
			drawBuffers[i] = GL30.GL_COLOR_ATTACHMENT0 + i;
		}
		if (drawBuffers.length == 0)
			GL45.glNamedFramebufferDrawBuffer(id, GL11.GL_NONE);
		else
			GL45.glNamedFramebufferDrawBuffers(id, drawBuffers);
		if (desc.depth() != null) {
			int attachment = desc.depth().format().kind() == TextureFormat.Kind.DEPTH_STENCIL
				? GL30.GL_DEPTH_STENCIL_ATTACHMENT : GL30.GL_DEPTH_ATTACHMENT;
			GL45.glNamedFramebufferTexture(id, attachment, id(desc.depth()), 0);
		}
		label(GL30.GL_FRAMEBUFFER, id, desc.label());
		int status = GL45.glCheckNamedFramebufferStatus(id, GL30.GL_DRAW_FRAMEBUFFER);
		GpuTexture sized = colors.isEmpty() ? desc.depth() : colors.get(0);
		return new Gl46Framebuffer(id, desc.label(), status, sized.width(), sized.height());
	}

	@Override
	public GpuProgram createProgram(ProgramDesc desc) {
		int program = GL20.glCreateProgram();
		int[] shaders = new int[desc.sources().size()];
		int count = 0;
		try {
			for (Map.Entry<ShaderStage, String> stage : desc.sources().entrySet()) {
				int shader = GL20.glCreateShader(Gl46Formats.shaderType(stage.getKey()));
				shaders[count++] = shader;
				GL20.glShaderSource(shader, stage.getValue());
				GL20.glCompileShader(shader);
				if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE)
					throw new ShaderCompileException(desc.label(), stage.getKey() + " stage did not compile", GL20.glGetShaderInfoLog(shader));
				GL20.glAttachShader(program, shader);
			}
			GL20.glLinkProgram(program);
			if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE)
				throw new ShaderCompileException(desc.label(), "program did not link", GL20.glGetProgramInfoLog(program));
		} catch (RuntimeException e) {
			for (int i = 0; i < count; i++)
				GL20.glDeleteShader(shaders[i]);
			GL20.glDeleteProgram(program);
			throw e;
		}
		for (int i = 0; i < count; i++) {
			GL20.glDetachShader(program, shaders[i]);
			GL20.glDeleteShader(shaders[i]);
		}
		label(GL43.GL_PROGRAM, program, desc.label());
		return new Gl46Program(program, desc.label());
	}

	@Override
	public GpuTimer createTimer(String label) {
		return new Gl46Timer(label);
	}

	@Override
	public com.comedymonkey.aetheris.gfx.api.GpuTimestamps createTimestamps(String label, int size) {
		return new Gl46Timestamps(label, size);
	}

	@Override
	public GpuFence createFence() {
		return new Gl46Fence(GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0));
	}

	@Override
	public void writeBuffer(GpuBuffer buffer, long offset, ByteBuffer data) {
		if (buffer.usage() != BufferUsage.DYNAMIC)
			throw new IllegalArgumentException(buffer.label() + " is not a dynamic buffer");
		checkRange(buffer, offset, data.remaining());
		GL45.glNamedBufferSubData(id(buffer), offset, data);
	}

	@Override
	public void readTexture(GpuTexture texture, int level, ByteBuffer into) {
		int width = Math.max(1, texture.width() >> level), height = Math.max(1, texture.height() >> level);
		if (into.remaining() < width * height * 4)
			throw new IllegalArgumentException(texture.label() + " level " + level + " needs " + width * height * 4 + " bytes, given " + into.remaining());
		getTextureImage(0, () -> GL45.glGetTextureImage(id(texture), level, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, into));
	}

	@Override
	public void copyTextureToBuffer(GpuTexture texture, int level, GpuBuffer to, long offset) {
		int width = Math.max(1, texture.width() >> level), height = Math.max(1, texture.height() >> level);
		long bytes = (long) width * height * 4;
		checkRange(to, offset, bytes);
		// (with a pixel-pack buffer bound the driver writes there in its own time, and the call does not wait for the GPU)
		getTextureImage(id(to), () -> GL45.glGetTextureImage(id(texture), level, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (int) bytes, offset));
		// as copyBuffer: what the GPU writes into a buffer mapped without MAP_COHERENT_BIT is seen there only after this
		if (to.usage() == BufferUsage.CPU_READ_PERSISTENT)
			GL42.glMemoryBarrier(GL44.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT);
	}

	/** Runs a read of a texture with the default pixel-pack state and {@code packBuffer} bound to pack into (0 for none). */
	private static void getTextureImage(int packBuffer, Runnable read) {
		// the game leaves pixel-pack state set after screenshots: read with the defaults, and put its own back
		int[] names = {GL12.GL_PACK_ROW_LENGTH, GL12.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_SKIP_ROWS, GL11.GL_PACK_ALIGNMENT};
		int[] defaults = {0, 0, 0, 1}, previous = new int[names.length];
		int previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
		for (int i = 0; i < names.length; i++) {
			previous[i] = GL11.glGetInteger(names[i]);
			GL11.glPixelStorei(names[i], defaults[i]);
		}
		GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, packBuffer);
		read.run();
		GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, previousBuffer);
		for (int i = 0; i < names.length; i++)
			GL11.glPixelStorei(names[i], previous[i]);
	}

	@Override
	public void readBuffer(GpuBuffer buffer, long offset, ByteBuffer into) {
		checkRange(buffer, offset, into.remaining());
		GL45.glGetNamedBufferSubData(id(buffer), offset, into);
	}

	@Override
	public void copyBuffer(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long sizeBytes) {
		checkRange(from, fromOffset, sizeBytes);
		checkRange(to, toOffset, sizeBytes);
		GL45.glCopyNamedBufferSubData(id(from), id(to), fromOffset, toOffset, sizeBytes);
		// A buffer read by the CPU is mapped without MAP_COHERENT_BIT, and OpenGL then makes what the GPU writes into it
		// visible to the mapping only after this barrier, issued before the fence the reader waits for (OpenGL 4.6, 6.2,
		// "MAP_PERSISTENT_BIT"); without it the CPU may read what was there before. It does not wait.
		if (to.usage() == BufferUsage.CPU_READ_PERSISTENT)
			GL42.glMemoryBarrier(GL44.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT);
	}

	@Override
	public void flushMapped(GpuBuffer buffer, long offset, long sizeBytes) {
		if (buffer.usage() != BufferUsage.CPU_WRITE_PERSISTENT)
			throw new IllegalArgumentException(buffer.label() + " is not mapped");
		checkRange(buffer, offset, sizeBytes);
		GL45.glFlushMappedNamedBufferRange(id(buffer), offset, sizeBytes);
	}

	/**
	 * What a compute dispatch's writes must be made visible to: it can have written only the storage buffers and images it
	 * was given. For buffers every way a buffer is read later (as vertices, indices, uniforms, draw commands, storage, by a
	 * copy or a pixel transfer, as a buffer texture), and for a mapped one the CPU's reads too; for images every way an
	 * image is read later (as an image, a texture, a framebuffer, by a copy). Was every bit there is after every dispatch,
	 * images and framebuffers after one that wrote a buffer alone (review, item 18).
	 */
	static int barrierBits(List<BufferBinding> buffers, List<ImageBinding> images) {
		int bits = 0;
		if (!buffers.isEmpty()) {
			bits |= GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL42.GL_ELEMENT_ARRAY_BARRIER_BIT | GL42.GL_UNIFORM_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT
				| GL42.GL_PIXEL_BUFFER_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT | GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_ATOMIC_COUNTER_BARRIER_BIT
				| GL42.GL_TEXTURE_FETCH_BARRIER_BIT | org.lwjgl.opengl.GL44.GL_QUERY_BUFFER_BARRIER_BIT;
			for (BufferBinding binding : buffers)
				if (binding.buffer().usage() != BufferUsage.GPU_ONLY && binding.buffer().usage() != BufferUsage.DYNAMIC)
					bits |= org.lwjgl.opengl.GL44.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT;
		}
		if (!images.isEmpty())
			bits |= GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42.GL_FRAMEBUFFER_BARRIER_BIT
				| GL42.GL_PIXEL_BUFFER_BARRIER_BIT;
		return bits == 0 ? GL42.GL_ALL_BARRIER_BITS : bits;
	}

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, int groupsX, int groupsY, int groupsZ) {
		int previous = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		GL20.glUseProgram(((Gl46Program) program).id);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), id(binding.buffer()));
		GL43.glDispatchCompute(groupsX, groupsY, groupsZ);
		GL42.glMemoryBarrier(barrierBits(buffers, List.of()));
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
		GL20.glUseProgram(previous);
	}

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, List<TextureBinding> textures, List<ImageBinding> images,
		GpuBuffer uniforms, int groupsX, int groupsY, int groupsZ) {
		SavedState saved = save(textures, false);
		GL20.glUseProgram(((Gl46Program) program).id);
		bindForCompute(textures, uniforms);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), id(binding.buffer()));
		for (ImageBinding image : images)
			GL42.glBindImageTexture(image.unit(), id(image.texture()), image.level(), false, 0, GL15.GL_WRITE_ONLY,
				Gl46Formats.internalFormat(image.texture().format()));
		GL43.glDispatchCompute(groupsX, groupsY, groupsZ);
		GL42.glMemoryBarrier(barrierBits(buffers, images));
		for (ImageBinding image : images)
			GL42.glBindImageTexture(image.unit(), 0, 0, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32F);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		restore(saved);
	}

	/** Textures and uniforms for a compute dispatch, which draws into nothing and so leaves the framebuffer alone. */
	private void bindForCompute(List<TextureBinding> textures, GpuBuffer uniforms) {
		for (TextureBinding binding : textures) {
			GL45.glBindTextureUnit(binding.unit(), id(binding.texture()));
			GL33.glBindSampler(binding.unit(), ((Gl46Sampler) binding.sampler()).id);
		}
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, id(uniforms));
	}

	@Override
	public GpuVertexLayout createVertexLayout(VertexLayoutDesc desc) {
		int id = GL45.glCreateVertexArrays();
		for (VertexLayoutDesc.Attribute attribute : desc.attributes()) {
			int type = switch (attribute.type()) {
				case U8 -> GL11.GL_UNSIGNED_BYTE;
				case I8 -> GL11.GL_BYTE;
				case U16 -> GL11.GL_UNSIGNED_SHORT;
			};
			GL45.glEnableVertexArrayAttrib(id, attribute.location());
			if (attribute.conversion() == VertexLayoutDesc.Conversion.INTEGER)
				GL45.glVertexArrayAttribIFormat(id, attribute.location(), attribute.components(), type, attribute.offset());
			else
				GL45.glVertexArrayAttribFormat(id, attribute.location(), attribute.components(), type, true, attribute.offset());
			GL45.glVertexArrayAttribBinding(id, attribute.location(), 0);
		}
		label(GL11.GL_VERTEX_ARRAY, id, desc.label());
		return new Gl46VertexLayout(id, desc.stride(), desc.label());
	}

	@Override
	public GpuSampler createSampler(SamplerDesc desc) {
		int id = GL45.glCreateSamplers();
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
			GL33.glSamplerParameteri(id, org.lwjgl.opengl.GL14.GL_TEXTURE_COMPARE_MODE, GL30.GL_COMPARE_REF_TO_TEXTURE);
			GL33.glSamplerParameteri(id, org.lwjgl.opengl.GL14.GL_TEXTURE_COMPARE_FUNC, GL11.GL_LEQUAL);
		}
		label(GL43.GL_SAMPLER, id, desc.label());
		return new Gl46Sampler(id, desc.label());
	}

	/** The texture units a pass may bind to; a scope saves all of them, since it cannot know which its calls will use. */
	private static final int[] SCOPE_UNITS = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};

	private final java.nio.ByteBuffer clearMask = java.nio.ByteBuffer.allocateDirect(4);
	/**
	 * Where the driver writes the colour mask for a saved state to take (SavedState.colorMask): one for the device, read
	 * from at once, where each saved state made a direct buffer of its own, some thirty a frame.
	 */
	private final java.nio.ByteBuffer maskRead = java.nio.ByteBuffer.allocateDirect(4);
	private final float[] clearValue = new float[4];

	/** The scope in progress, whose saved state every call inside it shares; null outside one. */
	private SavedState scope;
	/** The depth offset's two numbers as they stood before an indirect draw that set its own (DrawState.offset), until it ends. */
	private float[] offsetBefore;

	/**
	 * The graphics state a draw is about to change, read so it can be put back. The game and every other mod draw with
	 * this same context and keep their own records of what is bound and enabled; restoring what was really there keeps
	 * those records true.
	 * <p>
	 * Reading state is slow: each query makes the driver wait for its own work to catch up. A pass with hundreds of
	 * calls must therefore share one of these ({@link #preserveState}) and not make one per call.
	 */
	private final class SavedState implements StateScope {
		private final int[] units;
		private final boolean target;
		private final int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		private final int layout = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
		private int unit;
		private final int commands = GL11.glGetInteger(GL40.GL_DRAW_INDIRECT_BUFFER_BINDING);
		private final int[] boundTextures, boundSamplers;
		// The switches and their settings below come from the host's own record when it has one that has proved true
		// (readSwitches), and from the driver otherwise.
		private boolean blend, depthTest, cull, depthMask;
		private int depthFunc, sourceColor, targetColor, sourceAlpha, targetAlpha;
		private int drawFramebuffer;
		private final int[] viewport = new int[4];
		// What the engine's draws never set but always depend on: whoever drew last may have left any of these in a state
		// that spoils them (a colour mask, a scissor box, a stencil test, a depth offset, faces wound the other way). They
		// are read, put to what the engine's draws assume for the length of the scope, and put back after.
		private boolean scissor, offset;
		private final boolean stencil = GL11.glIsEnabled(GL11.GL_STENCIL_TEST);
		private int cullMode;
		private final int frontFace = GL11.glGetInteger(GL11.GL_FRONT_FACE),
			blendColor = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_RGB), blendAlpha = GL11.glGetInteger(GL20.GL_BLEND_EQUATION_ALPHA);
		/** Which of red, green, blue and alpha are written, a bit each from 1 (read through the device's one buffer, maskRead). */
		private int colorMask;
		// the uniform block the engine's programs read is bound at point 0, which another mod may be using too
		private final int uniformPoint = GL30.glGetIntegeri(GL31.GL_UNIFORM_BUFFER_BINDING, 0), uniformGeneral = GL11.glGetInteger(GL31.GL_UNIFORM_BUFFER_BINDING);

		/**
		 * @param units  the texture units that will be bound to
		 * @param target the bound framebuffer and viewport will change too
		 */
		SavedState(int[] units, boolean target) {
			this.units = units;
			this.target = target;
			readSwitches();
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
			GL11.glColorMask(true, true, true, true);
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
			GL11.glDisable(GL11.GL_STENCIL_TEST);
			GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
			GL11.glFrontFace(GL11.GL_CCW);
			GL11.glCullFace(GL11.GL_BACK);
			GL14.glBlendEquation(GL14.GL_FUNC_ADD);
		}

		/**
		 * Fourteen of the values a scope saves are ones the game keeps its own record of. Asking the driver for them is
		 * the slow way (each question makes the driver catch up with its own work), so the record is used instead, for
		 * as long as it is true: one scope in every 256 asks the driver as well and compares, and at the first
		 * difference the record is given up for good. (Measured with Create, Flywheel, Sable and Veil loaded: these
		 * values agreed in every one of some tens of thousands of scopes. The record's texture bindings did not: units
		 * 6 and 7 differed in every scope, something else binding there without telling the game. So textures and
		 * samplers are always asked of the driver, and a pass says which units it will use to keep the asking short.)
		 */
		private void readSwitches() {
			boolean check = (++scopesOpened & 255) == 0;
			boolean fromRecord = hostRecord != null && recordTrusted && hostRecord.read(recorded);
			if (!fromRecord || check) {
				unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
				blend = GL11.glIsEnabled(GL11.GL_BLEND);
				depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
				cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
				depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
				depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
				sourceColor = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
				targetColor = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
				sourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
				targetAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
				scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
				offset = GL11.glIsEnabled(GL11.GL_POLYGON_OFFSET_FILL);
				cullMode = GL11.glGetInteger(GL11.GL_CULL_FACE_MODE);
				GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, maskRead);
				colorMask = (maskRead.get(0) != 0 ? 1 : 0) | (maskRead.get(1) != 0 ? 2 : 0) | (maskRead.get(2) != 0 ? 4 : 0) | (maskRead.get(3) != 0 ? 8 : 0);
				if (fromRecord)
					for (int i = 0; i < HostStateRecord.FIRST_TEXTURE; i++)
						if (recorded[i] != switchesAsRecorded(i)) {
							recordTrusted = false;
							org.slf4j.LoggerFactory.getLogger("Aetheris").info(
								"The game's record of graphics state differs from the driver's (value {}: {} against {}); the driver is asked from now on", i,
								recorded[i], switchesAsRecorded(i));
							break;
						}
				return;
			}
			unit = GL13.GL_TEXTURE0 + recorded[HostStateRecord.ACTIVE_UNIT];
			blend = recorded[HostStateRecord.BLEND] != 0;
			depthTest = recorded[HostStateRecord.DEPTH_TEST] != 0;
			cull = recorded[HostStateRecord.CULL] != 0;
			depthMask = recorded[HostStateRecord.DEPTH_MASK] != 0;
			depthFunc = recorded[HostStateRecord.DEPTH_FUNC];
			sourceColor = recorded[HostStateRecord.BLEND_SOURCE_COLOR];
			targetColor = recorded[HostStateRecord.BLEND_TARGET_COLOR];
			sourceAlpha = recorded[HostStateRecord.BLEND_SOURCE_ALPHA];
			targetAlpha = recorded[HostStateRecord.BLEND_TARGET_ALPHA];
			scissor = recorded[HostStateRecord.SCISSOR] != 0;
			offset = recorded[HostStateRecord.POLYGON_OFFSET] != 0;
			cullMode = recorded[HostStateRecord.CULL_MODE];
			colorMask = recorded[HostStateRecord.COLOR_MASK] & 15;
		}

		/** One of the switches as this state holds it, numbered as a HostStateRecord numbers them. */
		private int switchesAsRecorded(int which) {
			return switch (which) {
				case HostStateRecord.BLEND -> blend ? 1 : 0;
				case HostStateRecord.BLEND_SOURCE_COLOR -> sourceColor;
				case HostStateRecord.BLEND_TARGET_COLOR -> targetColor;
				case HostStateRecord.BLEND_SOURCE_ALPHA -> sourceAlpha;
				case HostStateRecord.BLEND_TARGET_ALPHA -> targetAlpha;
				case HostStateRecord.DEPTH_TEST -> depthTest ? 1 : 0;
				case HostStateRecord.DEPTH_MASK -> depthMask ? 1 : 0;
				case HostStateRecord.DEPTH_FUNC -> depthFunc;
				case HostStateRecord.CULL -> cull ? 1 : 0;
				case HostStateRecord.CULL_MODE -> cullMode;
				case HostStateRecord.SCISSOR -> scissor ? 1 : 0;
				case HostStateRecord.POLYGON_OFFSET -> offset ? 1 : 0;
				case HostStateRecord.COLOR_MASK -> colorMask;
				default -> unit - GL13.GL_TEXTURE0;
			};
		}

		/** What was read from the driver, laid out as a HostStateRecord is; Integer.MIN_VALUE for what was not read. */
		int[] asRecorded() {
			int[] real = new int[HostStateRecord.SIZE];
			real[HostStateRecord.BLEND] = blend ? 1 : 0;
			real[HostStateRecord.BLEND_SOURCE_COLOR] = sourceColor;
			real[HostStateRecord.BLEND_TARGET_COLOR] = targetColor;
			real[HostStateRecord.BLEND_SOURCE_ALPHA] = sourceAlpha;
			real[HostStateRecord.BLEND_TARGET_ALPHA] = targetAlpha;
			real[HostStateRecord.DEPTH_TEST] = depthTest ? 1 : 0;
			real[HostStateRecord.DEPTH_MASK] = depthMask ? 1 : 0;
			real[HostStateRecord.DEPTH_FUNC] = depthFunc;
			real[HostStateRecord.CULL] = cull ? 1 : 0;
			real[HostStateRecord.CULL_MODE] = cullMode;
			real[HostStateRecord.SCISSOR] = scissor ? 1 : 0;
			real[HostStateRecord.POLYGON_OFFSET] = offset ? 1 : 0;
			real[HostStateRecord.COLOR_MASK] = colorMask;
			real[HostStateRecord.ACTIVE_UNIT] = unit - GL13.GL_TEXTURE0;
			for (int i = 0; i < HostStateRecord.TEXTURES; i++)
				real[HostStateRecord.FIRST_TEXTURE + i] = Integer.MIN_VALUE;
			for (int i = 0; i < units.length; i++)
				if (units[i] < HostStateRecord.TEXTURES)
					real[HostStateRecord.FIRST_TEXTURE + units[i]] = boundTextures[i];
			return real;
		}

		void restore() {
			if (target) {
				GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawFramebuffer);
				GL11.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
			}
			if (blend)
				GL11.glEnable(GL11.GL_BLEND);
			else
				GL11.glDisable(GL11.GL_BLEND);
			GL14.glBlendFuncSeparate(sourceColor, targetColor, sourceAlpha, targetAlpha);
			GL20.glBlendEquationSeparate(blendColor, blendAlpha);
			GL11.glColorMask((colorMask & 1) != 0, (colorMask & 2) != 0, (colorMask & 4) != 0, (colorMask & 8) != 0);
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
			if (cull)
				GL11.glEnable(GL11.GL_CULL_FACE);
			else
				GL11.glDisable(GL11.GL_CULL_FACE);
			GL11.glDepthMask(depthMask);
			GL11.glDepthFunc(depthFunc);
			if (depthTest)
				GL11.glEnable(GL11.GL_DEPTH_TEST);
			else
				GL11.glDisable(GL11.GL_DEPTH_TEST);
			GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, commands);
			for (int i = 0; i < units.length; i++) {
				// (not glBindTextureUnit: given no texture, that one empties every kind of texture the unit holds, and
				// another mod may keep a buffer or array texture on the same unit)
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + units[i]);
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, boundTextures[i]);
				GL33.glBindSampler(units[i], boundSamplers[i]);
			}
			GL13.glActiveTexture(unit);
			GL30.glBindVertexArray(layout);
			GL20.glUseProgram(program);
		}

		/**
		 * The state saved in this one's place when foreign code drew in the middle of its scope (drawForeign), which the
		 * scope ends with instead; null while there is none.
		 */
		private SavedState replacedBy;

		/** Ends the scope this state was saved for. */
		@Override
		public void close() {
			if (replacedBy != null) {
				replacedBy.close();
				return;
			}
			if (scope == this) {
				scope = null;
				long began = MEASURE_SCOPES ? System.nanoTime() : 0;
				restore();
				if (MEASURE_SCOPES) {
					scopeRestoreNanos += System.nanoTime() - began;
					if (++scopesMeasured == 4000) {
						org.slf4j.LoggerFactory.getLogger("Aetheris").info("state scope: {} microseconds to save and {} to restore, on average over {} scopes",
							String.format(java.util.Locale.ROOT, "%.1f", scopeSaveNanos / 1000.0 / scopesMeasured), String.format(java.util.Locale.ROOT, "%.1f", scopeRestoreNanos / 1000.0 / scopesMeasured), scopesMeasured);
						org.slf4j.LoggerFactory.getLogger("Aetheris").info("state scope: the game's record disagreed with the driver {} times in those scopes (by value: {}); unread {} times",
							java.util.Arrays.stream(recordWrong).sum(), java.util.Arrays.toString(recordWrong), recordUnread);
						java.util.Arrays.fill(recordWrong, 0);
						recordUnread = 0;
						scopeSaveNanos = scopeRestoreNanos = scopesMeasured = 0;
					}
				}
			}
		}
	}

	@Override
	public void readOwnPixels() {
		GL45.glTextureBarrier();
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
			// The foreign code keeps its own record of the game's state (through the game's GlStateManager) and binds and
			// enables by it: the state is made what that record says first, which is what it was when the scope began.
			scope = null;
			open.restore();
		} else {
			int[] units = new int[textures.size()];
			for (int i = 0; i < units.length; i++)
				units[i] = textures.get(i).unit();
			around = new SavedState(units, true);
			// (a SavedState sets what the engine's own draws assume; foreign code expects the game's state, so it goes back)
			around.restore();
		}
		Gl46Framebuffer framebuffer = (Gl46Framebuffer) target;
		GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer.id());
		GL11.glViewport(framebuffer.regionX, framebuffer.regionY, framebuffer.regionWidth, framebuffer.regionHeight);
		for (TextureBinding binding : textures) {
			GL45.glBindTextureUnit(binding.unit(), id(binding.texture()));
			GL33.glBindSampler(binding.unit(), ((Gl46Sampler) binding.sampler()).id);
		}
		for (BufferBinding binding : storage)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), id(binding.buffer()));
		try {
			draw.run();
		} finally {
			// what the foreign shaders wrote to the storage buffers is seen by copies and shaders that come after
			if (!storage.isEmpty())
				GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
			for (BufferBinding binding : storage)
				GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
			// (the unit the foreign code left active is what the game's record says, and is put back after the unbinding)
			int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
			for (TextureBinding binding : textures) {
				// (not glBindTextureUnit with no texture, which empties every kind of texture the unit holds)
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + binding.unit());
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
				GL33.glBindSampler(binding.unit(), 0);
			}
			GL13.glActiveTexture(active);
			if (open != null) {
				GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, open.drawFramebuffer);
				GL11.glViewport(open.viewport[0], open.viewport[1], open.viewport[2], open.viewport[3]);
				// The state as the foreign code left it is what its record (and the game's) now says; the scope goes on from
				// here, and puts this back when it ends.
				SavedState fresh = new SavedState(open.units, true);
				open.replacedBy = fresh;
				scope = fresh;
			} else {
				around.restore();
			}
		}
	}

	@Override
	public StateScope preserveState() {
		return preserveState(SCOPE_UNITS.length);
	}

	@Override
	public StateScope preserveState(int unitCount) {
		if (scope != null)
			throw new IllegalStateException("a state scope is already open");
		if (unitCount < 0 || unitCount > SCOPE_UNITS.length)
			throw new IllegalArgumentException(unitCount + " texture units");
		long began = MEASURE_SCOPES ? System.nanoTime() : 0;
		scope = new SavedState(unitCount == SCOPE_UNITS.length ? SCOPE_UNITS : java.util.Arrays.copyOf(SCOPE_UNITS, unitCount), true);
		if (MEASURE_SCOPES) {
			scopeSaveNanos += System.nanoTime() - began;
			checkRecord(scope);
		}
		return scope;
	}

	/** Development: what saving and restoring state costs, logged now and then (-Daetheris.devScreenshots=true). */
	private static final boolean MEASURE_SCOPES = Boolean.getBoolean("aetheris.devScreenshots");
	private long scopeSaveNanos, scopeRestoreNanos, scopesMeasured;
	private HostStateRecord hostRecord;
	/** Whether the host's record has so far agreed with the driver every time the two were compared. */
	private boolean recordTrusted = true;
	private int scopesOpened;
	private final int[] recorded = new int[HostStateRecord.SIZE];
	/** Development: how often each recorded value differed from what the driver said, since the last log line. */
	private final int[] recordWrong = new int[HostStateRecord.SIZE];
	private int recordUnread;

	/** The host's own record of the state it has set, or null for none (see HostStateRecord). */
	public void setHostStateRecord(HostStateRecord record) {
		hostRecord = record;
	}

	/** Development: compares the host's record with what the driver has just been asked. */
	private void checkRecord(SavedState saved) {
		if (hostRecord == null || !hostRecord.read(recorded)) {
			recordUnread++;
			return;
		}
		int[] real = saved.asRecorded();
		for (int i = HostStateRecord.FIRST_TEXTURE; i < real.length; i++)
			if (real[i] != recorded[i] && real[i] != Integer.MIN_VALUE)
				recordWrong[i]++;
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

	private void bind(GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		if (target != null) {
			Gl46Framebuffer framebuffer = (Gl46Framebuffer) target;
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer.id());
			GL11.glViewport(framebuffer.regionX, framebuffer.regionY, framebuffer.regionWidth, framebuffer.regionHeight);
		} else if (scope != null) {
			// "the frame's current target" is the one that was bound when the scope began, whatever a call since has bound
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scope.drawFramebuffer);
			GL11.glViewport(scope.viewport[0], scope.viewport[1], scope.viewport[2], scope.viewport[3]);
		}
		for (TextureBinding binding : textures) {
			GL45.glBindTextureUnit(binding.unit(), id(binding.texture()));
			GL33.glBindSampler(binding.unit(), ((Gl46Sampler) binding.sampler()).id);
		}
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, id(uniforms));
	}

	/**
	 * The game leaves its own settings for reading pixels from memory in force (row length, rows and pixels to skip: it
	 * sets them to upload parts of images), and they would be applied to this upload too. They are set to the defaults
	 * for the upload and put back after.
	 */
	@Override
	public void writeTexture(GpuTexture texture, int level, ByteBuffer pixels) {
		int width = Math.max(1, texture.width() >> level), height = Math.max(1, texture.height() >> level);
		// (an RGBA32F texture is given four floats a pixel, as it holds them; any other, four bytes)
		boolean floats = texture.format() == TextureFormat.RGBA32F;
		int bytes = floats ? 16 : 4;
		if (pixels.remaining() < width * height * bytes)
			throw new IllegalArgumentException(texture.label() + " level " + level + " needs " + width * height * bytes + " bytes, given " + pixels.remaining());
		int[] names = {GL12.GL_UNPACK_ROW_LENGTH, GL12.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_ALIGNMENT};
		int[] defaults = {0, 0, 0, 1}, previous = new int[names.length];
		int previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
		for (int i = 0; i < names.length; i++) {
			previous[i] = GL11.glGetInteger(names[i]);
			GL11.glPixelStorei(names[i], defaults[i]);
		}
		GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
		GL45.glTextureSubImage2D(id(texture), level, 0, 0, width, height, GL11.GL_RGBA, floats ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, pixels);
		GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousBuffer);
		for (int i = 0; i < names.length; i++)
			GL11.glPixelStorei(names[i], previous[i]);
	}

	@Override
	public void writeTextureRows(GpuTexture texture, int y, int rows, ByteBuffer pixels) {
		boolean floats = texture.format() == TextureFormat.RGBA32F;
		int width = texture.width(), bytes = floats ? 16 : 4;
		if (y < 0 || rows <= 0 || y + rows > texture.height())
			throw new IllegalArgumentException(texture.label() + ": rows " + y + " to " + (y + rows) + " of " + texture.height());
		if (pixels.remaining() < width * rows * bytes)
			throw new IllegalArgumentException(texture.label() + " rows " + y + " to " + (y + rows) + " need " + width * rows * bytes + " bytes, given " + pixels.remaining());
		int[] names = {GL12.GL_UNPACK_ROW_LENGTH, GL12.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_SKIP_ROWS, GL11.GL_UNPACK_ALIGNMENT};
		int[] defaults = {0, 0, 0, 1}, previous = new int[names.length];
		int previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
		for (int i = 0; i < names.length; i++) {
			previous[i] = GL11.glGetInteger(names[i]);
			GL11.glPixelStorei(names[i], defaults[i]);
		}
		GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
		GL45.glTextureSubImage2D(id(texture), 0, 0, y, width, rows, GL11.GL_RGBA, floats ? GL11.GL_FLOAT : GL11.GL_UNSIGNED_BYTE, pixels);
		GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousBuffer);
		for (int i = 0; i < names.length; i++)
			GL11.glPixelStorei(names[i], previous[i]);
	}

	@Override
	public void clearColor(GpuFramebuffer target, int index, float red, float green, float blue, float alpha) {
		// a clear obeys the scissor box and the colour mask, either of which the game may have left set
		boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, clearMask);
		GL11.glDisable(GL11.GL_SCISSOR_TEST);
		GL11.glColorMask(true, true, true, true);
		clearValue[0] = red;
		clearValue[1] = green;
		clearValue[2] = blue;
		clearValue[3] = alpha;
		GL45.glClearNamedFramebufferfv(((Gl46Framebuffer) target).id(), GL11.GL_COLOR, index, clearValue);
		GL11.glColorMask(clearMask.get(0) != 0, clearMask.get(1) != 0, clearMask.get(2) != 0, clearMask.get(3) != 0);
		if (scissor)
			GL11.glEnable(GL11.GL_SCISSOR_TEST);
	}

	@Override
	public void clearDepth(GpuFramebuffer target, float depth) {
		// a clear obeys the depth write switch, which the game may have left off
		Gl46Framebuffer framebuffer = (Gl46Framebuffer) target;
		boolean writes = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		// a clear is limited by the scissor box, which is how one part of a framebuffer is cleared
		boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
		int[] box = new int[4];
		GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, box);
		GL11.glDepthMask(true);
		GL11.glEnable(GL11.GL_SCISSOR_TEST);
		GL11.glScissor(framebuffer.regionX, framebuffer.regionY, framebuffer.regionWidth, framebuffer.regionHeight);
		GL45.glClearNamedFramebufferfv(framebuffer.id(), GL11.GL_DEPTH, 0, new float[] {depth});
		GL11.glScissor(box[0], box[1], box[2], box[3]);
		if (!scissor)
			GL11.glDisable(GL11.GL_SCISSOR_TEST);
		GL11.glDepthMask(writes);
	}

	@Override
	public long nativeHandle(GpuFramebuffer target) {
		return ((Gl46Framebuffer) target).id();
	}

	@Override
	public void setRegion(GpuFramebuffer target, int x, int y, int width, int height) {
		Gl46Framebuffer framebuffer = (Gl46Framebuffer) target;
		framebuffer.regionX = x;
		framebuffer.regionY = y;
		framebuffer.regionWidth = width;
		framebuffer.regionHeight = height;
	}

	@Override
	public void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		drawFullscreen(program, target, textures, uniforms, false, null);
	}

	@Override
	public void drawFullscreenBlended(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		drawFullscreen(program, target, textures, uniforms, true, null);
	}

	@Override
	public void drawFullscreenWithin(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms, boolean blend, int x, int y,
		int width, int height) {
		drawFullscreen(program, target, textures, uniforms, blend, new int[] {x, y, width, height});
	}

	@Override
	public void drawFullscreenDepth(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, List<BufferBinding> buffers, GpuBuffer uniforms) {
		SavedState saved = save(textures, target != null);
		if (fullscreenLayout == 0)
			fullscreenLayout = GL45.glCreateVertexArrays();
		GL20.glUseProgram(((Gl46Program) program).id);
		GL30.glBindVertexArray(fullscreenLayout);
		bind(target, textures, uniforms);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), id(binding.buffer()));
		// (depth is written only while the test is on: so it is on, and always passes)
		GL11.glEnable(GL11.GL_DEPTH_TEST);
		GL11.glDepthFunc(GL11.GL_ALWAYS);
		GL11.glDepthMask(true);
		GL11.glDisable(GL11.GL_BLEND);
		GL11.glDisable(GL11.GL_CULL_FACE);
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
		restore(saved);
	}

	/** @param within the pixels to run at, x, y, width and height, as the scissor test takes them; null for every pixel */
	private void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms, boolean blend, int[] within) {
		SavedState saved = save(textures, target != null);
		if (fullscreenLayout == 0)
			fullscreenLayout = GL45.glCreateVertexArrays();
		GL20.glUseProgram(((Gl46Program) program).id);
		GL30.glBindVertexArray(fullscreenLayout);
		bind(target, textures, uniforms);
		GL11.glDisable(GL11.GL_DEPTH_TEST);
		GL11.glDepthMask(false);
		if (blend) {
			GL11.glEnable(GL11.GL_BLEND);
			// colour mixed by the new alpha; the frame's own alpha is kept, since others read it as coverage
			GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);
		} else {
			GL11.glDisable(GL11.GL_BLEND);
		}
		GL11.glDisable(GL11.GL_CULL_FACE);
		// (the saved state has the scissor test off, and puts it back on after if the game had it on: its box is put back
		// here, the game's own record of it being nothing the engine reads)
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

	/** The scissor box as it was before a draw limited to a rectangle (drawFullscreenWithin). */
	private final int[] scissorBox = new int[4];

	@Override
	public void drawIndexedIndirect(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		GpuBuffer commands, long commandOffset, int commandCount, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms,
		DrawState state) {
		if (commandCount == 0)
			return;
		SavedState saved = beginIndirect(target, program, layout, vertices, indices, commands, textures, storage, uniforms, state);
		GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, commandOffset, commandCount, 20);
		endIndirect(saved, storage, uniforms);
	}

	@Override
	public void drawIndexedIndirectCount(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		GpuBuffer commands, long commandOffset, GpuBuffer counts, long countOffset, int maxCount, List<TextureBinding> textures,
		List<BufferBinding> storage, GpuBuffer uniforms, DrawState state) {
		if (maxCount == 0)
			return;
		SavedState saved = beginIndirect(target, program, layout, vertices, indices, commands, textures, storage, uniforms, state);
		// nothing else in the game uses this binding point, so it is left at zero afterwards
		GL15.glBindBuffer(GL46.GL_PARAMETER_BUFFER, id(counts));
		GL46.glMultiDrawElementsIndirectCount(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, commandOffset, countOffset, maxCount, 20);
		GL15.glBindBuffer(GL46.GL_PARAMETER_BUFFER, 0);
		endIndirect(saved, storage, uniforms);
	}

	@Override
	public void drawIndexedIndirectRuns(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer indices, GpuBuffer commands,
		GpuBuffer counts, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state, List<IndirectRun> runs) {
		IndirectRun first = null;
		for (IndirectRun run : runs)
			if (run.commandCount() > 0) {
				first = run;
				break;
			}
		if (first == null)
			return;
		// what the runs share, bound once; then for each run only its vertex buffer, its own storage buffer and the draw
		SavedState saved = beginIndirect(target, program, layout, first.vertices(), indices, commands, textures, storage, uniforms, state);
		Gl46VertexLayout vertexLayout = (Gl46VertexLayout) layout;
		GpuBuffer boundVertices = first.vertices();
		// (the storage binding points the runs used, each let go of afterwards as endIndirect lets go of the shared ones)
		java.util.BitSet runPoints = new java.util.BitSet();
		if (counts != null)
			GL15.glBindBuffer(GL46.GL_PARAMETER_BUFFER, id(counts));
		for (IndirectRun run : runs) {
			if (run.commandCount() == 0)
				continue;
			if (run.vertices() != boundVertices) {
				GL45.glVertexArrayVertexBuffer(vertexLayout.id, 0, id(run.vertices()), 0, vertexLayout.stride);
				boundVertices = run.vertices();
			}
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, run.storage().index(), id(run.storage().buffer()));
			runPoints.set(run.storage().index());
			if (run.more() != null) {
				GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, run.more().index(), id(run.more().buffer()));
				runPoints.set(run.more().index());
			}
			if (counts == null)
				GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, run.commandOffset(), run.commandCount(), 20);
			else
				GL46.glMultiDrawElementsIndirectCount(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, run.commandOffset(), run.countOffset(), run.commandCount(), 20);
		}
		// (nothing else in the game uses the parameter binding point, so it is left at zero afterwards)
		if (counts != null)
			GL15.glBindBuffer(GL46.GL_PARAMETER_BUFFER, 0);
		for (int point = runPoints.nextSetBit(0); point >= 0; point = runPoints.nextSetBit(point + 1))
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, point, 0);
		endIndirect(saved, storage, uniforms);
	}

	private SavedState beginIndirect(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		GpuBuffer commands, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms, DrawState state) {
		Gl46VertexLayout vertexLayout = (Gl46VertexLayout) layout;
		SavedState saved = save(textures, target != null);
		GL20.glUseProgram(((Gl46Program) program).id);
		GL45.glVertexArrayVertexBuffer(vertexLayout.id, 0, id(vertices), 0, vertexLayout.stride);
		GL45.glVertexArrayElementBuffer(vertexLayout.id, id(indices));
		GL30.glBindVertexArray(vertexLayout.id);
		bind(target, textures, uniforms);
		for (BufferBinding binding : storage)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), id(binding.buffer()));
		GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, id(commands));
		GL11.glEnable(GL11.GL_DEPTH_TEST);
		GL11.glDepthFunc(GL11.GL_LEQUAL);
		GL11.glDepthMask(state.depthWrite());
		GL11.glEnable(GL11.GL_CULL_FACE);
		if (state.offset()) {
			// (the state scope has turned the offset off and puts its switch back after; the game keeps its own record of
			// the two numbers and skips setting them when it believes they are set already, so they are read here and put
			// back by endIndirect)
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

	private void endIndirect(SavedState saved, List<BufferBinding> storage, GpuBuffer uniforms) {
		if (offsetBefore != null) {
			// off again, as the scope keeps it between draws
			GL11.glDisable(GL11.GL_POLYGON_OFFSET_FILL);
			GL11.glPolygonOffset(offsetBefore[0], offsetBefore[1]);
			offsetBefore = null;
		}
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		for (BufferBinding binding : storage)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
		restore(saved);
	}

	@Override
	public void pushDebugGroup(String name) {
		if (debugLabels)
			GL43.glPushDebugGroup(GL43.GL_DEBUG_SOURCE_APPLICATION, 0, name);
	}

	@Override
	public void popDebugGroup() {
		if (debugLabels)
			GL43.glPopDebugGroup();
	}

	@Override
	public OptionalLong availableVideoMemoryBytes() {
		return memoryInfo
			? OptionalLong.of(GL11.glGetInteger(NVXGPUMemoryInfo.GL_GPU_MEMORY_INFO_CURRENT_AVAILABLE_VIDMEM_NVX) * 1024L)
			: OptionalLong.empty();
	}

	@Override
	public void close() {
		// the context is Minecraft's; the device's one object of its own goes
		if (fullscreenLayout != 0) {
			GL30.glDeleteVertexArrays(fullscreenLayout);
			fullscreenLayout = 0;
		}
	}

	private void label(int type, int id, String label) {
		if (debugLabels)
			GL43.glObjectLabel(type, id, "aetheris:" + label);
	}

	private static void checkRange(GpuBuffer buffer, long offset, long size) {
		if (offset < 0 || size < 0 || offset + size > buffer.sizeBytes())
			throw new IndexOutOfBoundsException(buffer.label() + ": " + offset + "+" + size + " is outside its " + buffer.sizeBytes() + " bytes");
	}

	private static int id(GpuBuffer buffer) {
		return ((Gl46Buffer) buffer).id();
	}

	private static int id(GpuTexture texture) {
		return ((Gl46Texture) texture).id();
	}
}
