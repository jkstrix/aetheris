package com.comedymonkey.worldrender.gfx.gl46;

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
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;
import org.lwjgl.opengl.GL44;
import org.lwjgl.opengl.GL45;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.NVXGPUMemoryInfo;

import com.comedymonkey.worldrender.gfx.api.BufferBinding;
import com.comedymonkey.worldrender.gfx.api.BufferDesc;
import com.comedymonkey.worldrender.gfx.api.BufferUsage;
import com.comedymonkey.worldrender.gfx.api.Capabilities;
import com.comedymonkey.worldrender.gfx.api.DrawState;
import com.comedymonkey.worldrender.gfx.api.FramebufferDesc;
import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.gfx.api.GpuBuffer;
import com.comedymonkey.worldrender.gfx.api.GpuFence;
import com.comedymonkey.worldrender.gfx.api.GpuFramebuffer;
import com.comedymonkey.worldrender.gfx.api.GpuProgram;
import com.comedymonkey.worldrender.gfx.api.GpuSampler;
import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.GpuTimer;
import com.comedymonkey.worldrender.gfx.api.GpuVertexLayout;
import com.comedymonkey.worldrender.gfx.api.ProgramDesc;
import com.comedymonkey.worldrender.gfx.api.SamplerDesc;
import com.comedymonkey.worldrender.gfx.api.ShaderCompileException;
import com.comedymonkey.worldrender.gfx.api.ShaderStage;
import com.comedymonkey.worldrender.gfx.api.TextureBinding;
import com.comedymonkey.worldrender.gfx.api.TextureDesc;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.gfx.api.VertexLayoutDesc;
import com.comedymonkey.worldrender.memory.MemoryBudget;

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

	@Override
	public GpuBuffer createBuffer(BufferDesc desc) {
		int id = GL45.glCreateBuffers();
		ByteBuffer mapped = null;
		switch (desc.usage()) {
			case GPU_ONLY -> GL45.glNamedBufferStorage(id, desc.sizeBytes(), 0);
			case DYNAMIC -> GL45.glNamedBufferStorage(id, desc.sizeBytes(), GL44.GL_DYNAMIC_STORAGE_BIT);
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
	public void readBuffer(GpuBuffer buffer, long offset, ByteBuffer into) {
		checkRange(buffer, offset, into.remaining());
		GL45.glGetNamedBufferSubData(id(buffer), offset, into);
	}

	@Override
	public void copyBuffer(GpuBuffer from, long fromOffset, GpuBuffer to, long toOffset, long sizeBytes) {
		checkRange(from, fromOffset, sizeBytes);
		checkRange(to, toOffset, sizeBytes);
		GL45.glCopyNamedBufferSubData(id(from), id(to), fromOffset, toOffset, sizeBytes);
	}

	@Override
	public void flushMapped(GpuBuffer buffer, long offset, long sizeBytes) {
		if (buffer.usage() != BufferUsage.CPU_WRITE_PERSISTENT)
			throw new IllegalArgumentException(buffer.label() + " is not mapped");
		checkRange(buffer, offset, sizeBytes);
		GL45.glFlushMappedNamedBufferRange(id(buffer), offset, sizeBytes);
	}

	@Override
	public void dispatchCompute(GpuProgram program, List<BufferBinding> buffers, int groupsX, int groupsY, int groupsZ) {
		int previous = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		GL20.glUseProgram(((Gl46Program) program).id);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), id(binding.buffer()));
		GL43.glDispatchCompute(groupsX, groupsY, groupsZ);
		GL42.glMemoryBarrier(GL42.GL_ALL_BARRIER_BITS);
		for (BufferBinding binding : buffers)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
		GL20.glUseProgram(previous);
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
		label(GL43.GL_SAMPLER, id, desc.label());
		return new Gl46Sampler(id, desc.label());
	}

	/**
	 * The graphics state a draw is about to change, read so it can be put back. The game and every other mod draw with
	 * this same context and keep their own records of what is bound and enabled; restoring what was really there keeps
	 * those records true.
	 */
	private final class SavedState {
		private final List<TextureBinding> textures;
		private final boolean target;
		private final int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
		private final int layout = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
		private final int unit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
		private final int commands = GL11.glGetInteger(GL40.GL_DRAW_INDIRECT_BUFFER_BINDING);
		private final int[] boundTextures, boundSamplers;
		private final boolean blend = GL11.glIsEnabled(GL11.GL_BLEND), depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST),
			cull = GL11.glIsEnabled(GL11.GL_CULL_FACE), depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
		private final int depthFunc = GL11.glGetInteger(GL11.GL_DEPTH_FUNC);
		private final int sourceColor = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), targetColor = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB),
			sourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), targetAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
		private int drawFramebuffer;
		private final int[] viewport = new int[4];

		/** @param target the draw goes to a framebuffer of the engine's, so the bound framebuffer and viewport change too */
		SavedState(List<TextureBinding> textures, boolean target) {
			this.textures = textures;
			this.target = target;
			boundTextures = new int[textures.size()];
			boundSamplers = new int[textures.size()];
			for (int i = 0; i < textures.size(); i++) {
				GL13.glActiveTexture(GL13.GL_TEXTURE0 + textures.get(i).unit());
				boundTextures[i] = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
				boundSamplers[i] = GL11.glGetInteger(GL33.GL_SAMPLER_BINDING);
			}
			if (target) {
				drawFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
				GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
			}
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
			for (int i = 0; i < textures.size(); i++) {
				GL45.glBindTextureUnit(textures.get(i).unit(), boundTextures[i]);
				GL33.glBindSampler(textures.get(i).unit(), boundSamplers[i]);
			}
			GL13.glActiveTexture(unit);
			GL30.glBindVertexArray(layout);
			GL20.glUseProgram(program);
		}
	}

	private void bind(GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		if (target != null) {
			Gl46Framebuffer framebuffer = (Gl46Framebuffer) target;
			GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer.id());
			GL11.glViewport(0, 0, framebuffer.width(), framebuffer.height());
		}
		for (TextureBinding binding : textures) {
			GL45.glBindTextureUnit(binding.unit(), id(binding.texture()));
			GL33.glBindSampler(binding.unit(), ((Gl46Sampler) binding.sampler()).id);
		}
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, id(uniforms));
	}

	@Override
	public void clearColor(GpuFramebuffer target, int index, float red, float green, float blue, float alpha) {
		GL45.glClearNamedFramebufferfv(((Gl46Framebuffer) target).id(), GL11.GL_COLOR, index, new float[] {red, green, blue, alpha});
	}

	@Override
	public void drawFullscreen(GpuProgram program, GpuFramebuffer target, List<TextureBinding> textures, GpuBuffer uniforms) {
		SavedState saved = new SavedState(textures, target != null);
		if (fullscreenLayout == 0)
			fullscreenLayout = GL45.glCreateVertexArrays();
		GL20.glUseProgram(((Gl46Program) program).id);
		GL30.glBindVertexArray(fullscreenLayout);
		bind(target, textures, uniforms);
		GL11.glDisable(GL11.GL_DEPTH_TEST);
		GL11.glDepthMask(false);
		GL11.glDisable(GL11.GL_BLEND);
		GL11.glDisable(GL11.GL_CULL_FACE);
		// one triangle that covers the screen; the vertex shader makes its corners from the vertex number
		GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		saved.restore();
	}

	@Override
	public void drawIndexedIndirect(GpuFramebuffer target, GpuProgram program, GpuVertexLayout layout, GpuBuffer vertices, GpuBuffer indices,
		GpuBuffer commands, long commandOffset, int commandCount, List<TextureBinding> textures, List<BufferBinding> storage, GpuBuffer uniforms,
		DrawState state) {
		if (commandCount == 0)
			return;
		Gl46VertexLayout vertexLayout = (Gl46VertexLayout) layout;
		SavedState saved = new SavedState(textures, target != null);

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
		if (state.blend()) {
			GL11.glEnable(GL11.GL_BLEND);
			// colour mixed by alpha; alpha accumulates as coverage, as in the translucent layer the game draws
			GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
		} else {
			GL11.glDisable(GL11.GL_BLEND);
		}

		GL43.glMultiDrawElementsIndirect(GL11.GL_TRIANGLES, GL11.GL_UNSIGNED_INT, commandOffset, commandCount, 20);

		if (uniforms != null)
			GL30.glBindBufferBase(GL31.GL_UNIFORM_BUFFER, 0, 0);
		for (BufferBinding binding : storage)
			GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding.index(), 0);
		saved.restore();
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
			GL43.glObjectLabel(type, id, "worldrender:" + label);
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
