package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.gfx.api.BufferBinding;
import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.DrawState;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.gfx.api.GpuProgram;
import com.comedymonkey.aetheris.gfx.api.GpuSampler;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.GpuVertexLayout;
import com.comedymonkey.aetheris.gfx.api.ProgramDesc;
import com.comedymonkey.aetheris.gfx.api.SamplerDesc;
import com.comedymonkey.aetheris.gfx.api.TextureBinding;
import com.comedymonkey.aetheris.gfx.api.VertexLayoutDesc;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;

/**
 * Text laid out once and drawn from the engine's buffers: the signs' text (integration.SignTexts, open item E13;
 * docs/phases/15-glowing-sign-text.md). Each piece of text is handed over once as the quads the game's font would draw
 * for it, in the space the font draws in, a run for each page of glyphs it uses; each frame each piece to be drawn is
 * given only the matrix the game would have drawn it with and the light it would have been drawn in. All the pieces of
 * a batch are then drawn in one call for each page of glyphs, a command for each piece, in the order they were given:
 * no work for each letter, and none for each piece but its matrix and light.
 * <p>
 * What is drawn is what the game's text shaders draw ({@code rendertype_text}, {@code rendertype_text_intensity}): the
 * glyph's texel (its red channel taken for all four for a page of one channel) times the vertex colour times the
 * light texture's texel for the light, times the shader colour, dropped below an alpha of 0.1, then the game's linear
 * fog by the distance its fog shape says; blended over what is there by its alpha, depth tested and written, back faces
 * dropped, as the game's text render types draw. The letters drawn over a glowing outline are pulled towards the eye as
 * the game's polygon offset of (-1, -10) pulls them, worked in the fragment shader so that outline and letters stay in
 * one draw in the order the game draws them (text/prepared.frag).
 * <p>
 * Two batches a frame: text lit as the game lights it, drawn where the game would have drawn it (with the block
 * entities), and glowing text, drawn after the engine has relit what the game draws (TerrainRenderer.drawTranslucent),
 * so that it is shown exactly as bright as the game draws it, is not relit and gives bloom nothing: a glowing sign is a
 * look, not a light. Glowing text is drawn with the light texture's alpha taken as whole, as the game's own light texture
 * has it: the engine marks the texel of full brightness with an alpha a shade under (mixin.LightTextureMixin), which the
 * relighting and bloom read, and which would otherwise let a sixteenth of what is behind show through the letters.
 * <p>
 * Render thread only. Nothing of the game's: the game's textures come as their names in the graphics API.
 */
public final class PreparedText implements AutoCloseable {
	/** Bytes a vertex: x, y, z (floats), colour (red in the low byte), u, v (floats), flags, and a word unused. */
	public static final int VERTEX_BYTES = 32;
	/** The flag of a vertex of letters drawn over an outline: pulled forward as polygon offset pulls them. */
	public static final int FLAG_OVER = 1;
	/** Bytes an instance: its matrix (sixteen floats, columns first), then its light as the game packs it, and its flags. */
	static final int INSTANCE_BYTES = 80;
	/** The flag of an instance of glowing text: the light texture's alpha is taken as whole. */
	static final int INSTANCE_GLOWS = 1;
	private static final int UNIFORM_BYTES = 2 * 64 + 4 * 16;

	/** The two batches of a frame (see the class's note). */
	public enum Batch {
		LIT, GLOWING
	}

	/** A page of glyphs: the game's texture by its name in the graphics API, and whether it has one channel (TrueType, unifont). */
	public record Page(long texture, boolean intensity) {}

	/** A piece of text in the engine's buffers: for each page it uses, where its vertices are. */
	public static final class Piece {
		private final Page[] pages;
		private final int[] counts;
		private final int[] firsts;
		private final ByteBuffer[] vertices;
		private boolean released;

		private Piece(Page[] pages, ByteBuffer[] vertices) {
			this.pages = pages;
			this.vertices = vertices;
			this.counts = new int[pages.length];
			this.firsts = new int[pages.length];
			for (int i = 0; i < pages.length; i++)
				counts[i] = vertices[i].remaining() / VERTEX_BYTES;
		}

		/** Quads in all, over its pages. */
		public int quads() {
			int quads = 0;
			for (int count : counts)
				quads += count / 4;
			return quads;
		}
	}

	/** What the game would have drawn a batch's text with, taken where it would have drawn it. */
	public record FrameState(float[] modelView, float[] projection, float[] colorModulator, float fogStart, float fogEnd, float[] fogColor, int fogShape,
		long lightmap, boolean linearText) {}

	private final GfxDevice device;
	private final GpuProgram program;
	private final GpuVertexLayout layout;
	private final GpuSampler nearest, linear;
	private final GpuBuffer uniforms;
	private final ByteBuffer uniformBytes = ByteBuffer.allocateDirect(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
	private final Map<Long, GpuTexture> textures = new HashMap<>();

	// The glyphs: every live piece's vertices, one after another, written once when the piece is handed over. A released
	// piece leaves a gap, and when gaps are most of the buffer the live pieces are written into a new one.
	private final List<Piece> pieces = new ArrayList<>();
	private GpuBuffer glyphs;
	private int glyphCapacity, glyphsUsed, glyphsLive;

	// The quads' indices, the same six for every quad, for as many quads as the largest run.
	private GpuBuffer indices;
	private int indexedQuads;

	// The frame's pieces, in the order given: their instances (matrix, light, flags) and, per batch, which they are.
	private final List<Piece> framePieces = new ArrayList<>();
	private final List<Batch> frameBatches = new ArrayList<>();
	private ByteBuffer instanceBytes = ByteBuffer.allocateDirect(64 * INSTANCE_BYTES).order(ByteOrder.nativeOrder());
	private ByteBuffer commandBytes = ByteBuffer.allocateDirect(64 * 20).order(ByteOrder.nativeOrder());
	private GpuBuffer instances, commands;
	private int instanceCapacity, commandCapacity;
	/** Where each batch's commands begin and how many there are, page by page, once the frame's are written. */
	private final Map<Batch, LinkedHashMap<Page, int[]>> batchCommands = new HashMap<>();
	private boolean uploaded;
	/** Counted for the report: pieces, quads and calls drawn since it last asked, and frames. */
	private long drawnPieces, drawnQuads, drawnCalls, frames;

	public PreparedText(GfxDevice device, GlslPreprocessor.SourceLoader shaders) {
		this.device = device;
		this.program = device.createProgram(ProgramDesc.graphics("text/prepared", GlslPreprocessor.process("text/prepared.vert", shaders, Map.of()).source(),
			GlslPreprocessor.process("text/prepared.frag", shaders, Map.of()).source()));
		// (the vertices are read from a storage buffer by number: the layout has no inputs)
		this.layout = device.createVertexLayout(new VertexLayoutDesc("text/prepared", VERTEX_BYTES, List.of()));
		this.nearest = device.createSampler(new SamplerDesc("text, nearest", false, SamplerDesc.Mips.NONE));
		this.linear = device.createSampler(new SamplerDesc("text, linear", true, SamplerDesc.Mips.NONE));
		this.uniforms = device.createBuffer(new BufferDesc("text/prepared uniforms", UNIFORM_BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
	}

	/**
	 * Hands a piece of text over: for each page it uses, its vertices ({@link #VERTEX_BYTES} each, four to a quad, in the
	 * order the game's font draws them). The buffers are read now and kept (to be written again when the glyphs' buffer is
	 * made anew).
	 */
	public Piece prepare(List<Page> pages, List<ByteBuffer> vertices) {
		ByteBuffer[] kept = new ByteBuffer[vertices.size()];
		for (int i = 0; i < kept.length; i++) {
			ByteBuffer from = vertices.get(i);
			kept[i] = ByteBuffer.allocateDirect(from.remaining()).order(ByteOrder.nativeOrder()).put(from.duplicate()).flip();
		}
		Piece piece = new Piece(pages.toArray(Page[]::new), kept);
		int needed = 0;
		for (int count : piece.counts)
			needed += count;
		if (glyphsUsed + needed > glyphCapacity)
			remake(needed);
		write(piece);
		pieces.add(piece);
		glyphsLive += needed;
		for (int count : piece.counts)
			if (count / 4 > indexedQuads)
				reserveIndices(count / 4);
		return piece;
	}

	/** The piece is not wanted again; its place in the glyphs' buffer is given up. */
	public void release(Piece piece) {
		if (piece.released)
			return;
		piece.released = true;
		pieces.remove(piece);
		for (int count : piece.counts)
			glyphsLive -= count;
	}

	/** The game's textures may be other ones now (its resources were loaded again): they are looked up again when next used. */
	public void forgetTextures() {
		textures.clear();
	}

	private void write(Piece piece) {
		for (int i = 0; i < piece.pages.length; i++) {
			piece.firsts[i] = glyphsUsed;
			if (piece.counts[i] > 0)
				device.writeBuffer(glyphs, (long) glyphsUsed * VERTEX_BYTES, piece.vertices[i].duplicate());
			glyphsUsed += piece.counts[i];
		}
	}

	/** Makes the glyphs' buffer anew, room for every live piece and {@code more} vertices, and writes the live pieces into it. */
	private void remake(int more) {
		int capacity = Math.max(4096, Math.max(2 * (glyphsLive + more), glyphCapacity));
		// (a buffer still read by draws already made is let go by the graphics API only when they are done)
		if (glyphs != null)
			glyphs.close();
		glyphs = device.createBuffer(new BufferDesc("text/prepared glyphs", (long) capacity * VERTEX_BYTES, BufferUsage.DYNAMIC, MemoryCategory.MESH));
		glyphCapacity = capacity;
		glyphsUsed = 0;
		for (Piece piece : pieces)
			write(piece);
	}

	private void reserveIndices(int quads) {
		int count = Math.max(quads, Math.max(256, indexedQuads * 2));
		ByteBuffer bytes = ByteBuffer.allocateDirect(count * 6 * 4).order(ByteOrder.nativeOrder());
		// (as the game's buffers index a quad: its first three corners, then the third, the fourth and the first)
		for (int quad = 0; quad < count; quad++) {
			int first = quad * 4;
			bytes.putInt(first).putInt(first + 1).putInt(first + 2).putInt(first + 2).putInt(first + 3).putInt(first);
		}
		bytes.flip();
		if (indices != null)
			indices.close();
		indices = device.createBuffer(new BufferDesc("text/prepared indices", bytes.remaining(), BufferUsage.DYNAMIC, MemoryCategory.MESH));
		device.writeBuffer(indices, 0, bytes);
		indexedQuads = count;
	}

	/** A frame begins: nothing is to be drawn yet. */
	public void beginFrame() {
		framePieces.clear();
		frameBatches.clear();
		instanceBytes.clear();
		batchCommands.clear();
		uploaded = false;
		frames++;
	}

	/**
	 * A piece is to be drawn this frame, in {@code batch}, with the matrix the game would have drawn it with (sixteen
	 * floats, columns first) and in {@code light}, packed as the game packs it (block light times sixteen in the low half,
	 * sky light times sixteen in the high).
	 */
	public void add(Batch batch, Piece piece, float[] matrix, int light) {
		if (instanceBytes.remaining() < INSTANCE_BYTES)
			instanceBytes = grow(instanceBytes, instanceBytes.capacity() * 2);
		for (float value : matrix)
			instanceBytes.putFloat(value);
		instanceBytes.putInt(light & 0xFFFF).putInt(light >>> 16 & 0xFFFF).putInt(batch == Batch.GLOWING ? INSTANCE_GLOWS : 0).putInt(0);
		framePieces.add(piece);
		frameBatches.add(batch);
	}

	/** How many pieces have been given this frame, in both batches. */
	public int frameCount() {
		return framePieces.size();
	}

	/** Whether pieces of a batch were given this frame and are still to be drawn. */
	public boolean pending(Batch batch) {
		if (!uploaded)
			return frameBatches.contains(batch);
		LinkedHashMap<Page, int[]> pages = batchCommands.get(batch);
		return pages != null && !pages.isEmpty();
	}

	/**
	 * Draws a batch's pieces, a call for each page, into the target the frame has bound. The first batch drawn in a frame
	 * writes the frame's instances and commands for both; a batch is drawn once.
	 *
	 * @param state     what the game would have drawn this batch's text with, taken where it would have drawn it
	 * @param inScope   whether a state scope of the device's is open already (the terrain's passes run in one), which then
	 *                  puts the state back; otherwise one is opened here
	 */
	public void draw(Batch batch, FrameState state, boolean inScope) {
		if (!uploaded)
			upload();
		LinkedHashMap<Page, int[]> pages = batchCommands.remove(batch);
		if (pages == null || pages.isEmpty())
			return;
		FrameState drawState = state;
		GpuTexture lightmap = texture(drawState.lightmap());
		GfxDevice.StateScope scope = inScope ? null : device.preserveState(2);
		try {
			for (Map.Entry<Page, int[]> entry : pages.entrySet()) {
				Page page = entry.getKey();
				writeUniforms(drawState, page.intensity());
				int[] range = entry.getValue();
				device.drawIndexedIndirect(null, program, layout, glyphs, indices, commands, (long) range[0] * 20, range[1],
					List.of(new TextureBinding(TextureUnits.SignText.PAGE, texture(page.texture()), drawState.linearText() ? linear : nearest),
						new TextureBinding(TextureUnits.SignText.LIGHTMAP, lightmap, nearest)),
					List.of(new BufferBinding(0, glyphs), new BufferBinding(1, instances)), uniforms, DrawState.TRANSLUCENT);
				drawnCalls++;
			}
		} finally {
			if (scope != null)
				scope.close();
		}
	}

	/** Writes the frame's instances and, for each batch, its commands grouped by page, each page's in the order given. */
	private void upload() {
		uploaded = true;
		if (framePieces.isEmpty())
			return;
		commandBytes.clear();
		int command = 0;
		for (Batch batch : Batch.values()) {
			LinkedHashMap<Page, List<int[]>> byPage = new LinkedHashMap<>();
			for (int i = 0; i < framePieces.size(); i++) {
				if (frameBatches.get(i) != batch)
					continue;
				Piece piece = framePieces.get(i);
				if (piece.released)
					continue;
				drawnPieces++;
				for (int p = 0; p < piece.pages.length; p++) {
					if (piece.counts[p] == 0)
						continue;
					// index count, instance count, first index, base vertex, base instance
					byPage.computeIfAbsent(piece.pages[p], key -> new ArrayList<>()).add(new int[] {piece.counts[p] / 4 * 6, 1, 0, piece.firsts[p], i});
					drawnQuads += piece.counts[p] / 4;
				}
			}
			LinkedHashMap<Page, int[]> ranges = new LinkedHashMap<>();
			for (Map.Entry<Page, List<int[]>> entry : byPage.entrySet()) {
				ranges.put(entry.getKey(), new int[] {command, entry.getValue().size()});
				for (int[] values : entry.getValue()) {
					if (commandBytes.remaining() < 20)
						commandBytes = grow(commandBytes, commandBytes.capacity() * 2);
					for (int value : values)
						commandBytes.putInt(value);
					command++;
				}
			}
			batchCommands.put(batch, ranges);
		}
		instanceBytes.flip();
		commandBytes.flip();
		if (instances == null || instanceBytes.remaining() > instanceCapacity) {
			if (instances != null)
				instances.close();
			instanceCapacity = Math.max(instanceBytes.remaining(), 2 * instanceCapacity);
			instances = device.createBuffer(new BufferDesc("text/prepared instances", instanceCapacity, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		}
		if (commandBytes.remaining() > 0 && (commands == null || commandBytes.remaining() > commandCapacity)) {
			if (commands != null)
				commands.close();
			commandCapacity = Math.max(commandBytes.remaining(), 2 * commandCapacity);
			commands = device.createBuffer(new BufferDesc("text/prepared commands", commandCapacity, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
		}
		device.writeBuffer(instances, 0, instanceBytes);
		if (commandBytes.remaining() > 0)
			device.writeBuffer(commands, 0, commandBytes);
	}

	/**
	 * The uniform block (text/prepared.vert): the game's model-view and projection matrices, the shader colour, the fog's
	 * colour, and its start, end and shape with whether the page has one channel.
	 */
	private void writeUniforms(FrameState state, boolean intensity) {
		uniformBytes.clear();
		for (float value : state.modelView())
			uniformBytes.putFloat(value);
		for (float value : state.projection())
			uniformBytes.putFloat(value);
		for (int i = 0; i < 4; i++)
			uniformBytes.putFloat(state.colorModulator()[i]);
		for (int i = 0; i < 4; i++)
			uniformBytes.putFloat(state.fogColor()[i]);
		uniformBytes.putFloat(state.fogStart()).putFloat(state.fogEnd()).putFloat(state.fogShape()).putFloat(intensity ? 1 : 0);
		uniformBytes.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
		uniformBytes.flip();
		device.writeBuffer(uniforms, 0, uniformBytes);
	}

	private GpuTexture texture(long handle) {
		GpuTexture texture = textures.get(handle);
		if (texture == null) {
			texture = device.importTexture("game text page " + handle, handle);
			textures.put(handle, texture);
		}
		return texture;
	}

	private static ByteBuffer grow(ByteBuffer bytes, int capacity) {
		ByteBuffer bigger = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
		bytes.flip();
		return bigger.put(bytes);
	}

	/** For the engine's report: pieces, quads and draw calls a frame, on average since it last asked; the counts start again. */
	public String describe() {
		long counted = Math.max(frames, 1);
		String line = String.format(java.util.Locale.ROOT, "%d pieces of text held (%d of %d vertices of their buffer in use); a frame on average %.1f drawn, %.0f quads, in %.1f calls",
			pieces.size(), glyphsLive, glyphCapacity, drawnPieces / (double) counted, drawnQuads / (double) counted, drawnCalls / (double) counted);
		drawnPieces = drawnQuads = drawnCalls = frames = 0;
		return line;
	}

	@Override
	public void close() {
		program.close();
		layout.close();
		nearest.close();
		linear.close();
		uniforms.close();
		if (glyphs != null)
			glyphs.close();
		if (indices != null)
			indices.close();
		if (instances != null)
			instances.close();
		if (commands != null)
			commands.close();
		textures.clear();
	}
}
