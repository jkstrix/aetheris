package com.comedymonkey.aetheris.integration;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4f;

import com.comedymonkey.aetheris.terrain.PreparedText;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

/**
 * A sign's face laid out as the game's font draws it, once, for the engine to draw from its own buffers ever after
 * (SignTexts, terrain.PreparedText; open item E13).
 * <p>
 * The face is drawn exactly as {@code SignRenderer.renderSignText} draws it, by the game's own font code: each of its four
 * lines at {@code -font.width(line) / 2} across and {@code i * lineHeight - 4 * lineHeight / 2} down; glowing text near
 * enough for its outline by {@code Font.drawInBatch8xOutline} in the text's colour over the dark one, glowing text farther
 * off by {@code Font.drawInBatch} in the text's colour, and text that does not glow by {@code Font.drawInBatch} in the dark
 * colour, both with the polygon offset display mode. What the font hands its buffer source is kept instead of drawn: in
 * the font's own space (the matrix given it is the identity: the sign's matrix is multiplied in when it is drawn, as the
 * game multiplies it in on the CPU), vertex by vertex in the order the font gives them, a run for each page of glyphs.
 * The light is left out (each face is drawn in the light of its frame); everything else is the font's.
 */
final class SignLayout {
	/** The three ways the game draws a face. */
	enum Kind {
		/** Glowing, near enough for its outline (SignRenderer.isOutlineVisible). */
		OUTLINED,
		/** Glowing, beyond the outline's reach. */
		GLOWING,
		/** Not glowing: in the dark colour, in the light where the sign is. */
		LIT
	}

	/** A face laid out: for each page of glyphs it uses, in the order first used, the page and its vertices. */
	record Laid(List<TextKinds.Glyphs> pages, List<ByteBuffer> vertices) {
		int quads() {
			int quads = 0;
			for (ByteBuffer run : vertices)
				quads += run.remaining() / PreparedText.VERTEX_BYTES / 4;
			return quads;
		}
	}

	private static final Matrix4f IDENTITY = new Matrix4f();

	private SignLayout() {}

	/**
	 * Lays a face out.
	 *
	 * @param lines      the face's four lines as the game renders them (SignText.getRenderMessages)
	 * @param textColour the text's colour (its dye's text colour)
	 * @param darkColour the dark colour (SignRenderer.getDarkColor)
	 * @return the face; null where it cannot be laid out to be drawn so: a style drawn differently every frame (obfuscated
	 *         text), or anything drawn with a render type other than the font's text
	 */
	static Laid layOut(Font font, FormattedCharSequence[] lines, int lineHeight, Kind kind, int textColour, int darkColour, TextKinds kinds) {
		for (FormattedCharSequence line : lines)
			if (obfuscated(line))
				return null;
		Capture capture = new Capture(kinds);
		int top = 4 * lineHeight / 2;
		for (int i = 0; i < 4; i++) {
			FormattedCharSequence line = lines[i];
			float left = (float) (-font.width(line) / 2);
			if (kind == Kind.OUTLINED)
				font.drawInBatch8xOutline(line, left, (float) (i * lineHeight - top), textColour, darkColour, IDENTITY, capture, SignTexts.FULL_BRIGHT);
			else
				font.drawInBatch(line, left, (float) (i * lineHeight - top), kind == Kind.LIT ? darkColour : textColour, false, IDENTITY, capture,
					Font.DisplayMode.POLYGON_OFFSET, 0, kind == Kind.LIT ? 0 : SignTexts.FULL_BRIGHT);
		}
		return capture.finish();
	}

	/** Whether any of a line's characters is obfuscated: the game draws a random glyph for it every frame. */
	static boolean obfuscated(FormattedCharSequence line) {
		boolean[] found = {false};
		line.accept((index, style, codePoint) -> {
			if (style.isObfuscated())
				found[0] = true;
			return !found[0];
		});
		return found[0];
	}

	/** Keeps what the font draws, a run for each page, in place of a buffer source. */
	private static final class Capture implements MultiBufferSource {
		private final TextKinds kinds;
		private final Map<TextKinds.Glyphs, Run> runs = new LinkedHashMap<>();
		/** Set when something not the font's text was asked for. */
		private boolean foreign;
		private final Run discard = new Run(0);

		Capture(TextKinds kinds) {
			this.kinds = kinds;
		}

		@Override
		public VertexConsumer getBuffer(RenderType type) {
			TextKinds.Glyphs glyphs = kinds.of(type);
			if (glyphs == null) {
				foreign = true;
				return discard;
			}
			// (the outline's kind and the letters' kind of one page are one run: drawn in one call, in the font's order)
			TextKinds.Glyphs page = new TextKinds.Glyphs(glyphs.page(), glyphs.intensity(), false);
			Run run = runs.computeIfAbsent(page, key -> new Run(64));
			run.over = glyphs.over();
			return run;
		}

		Laid finish() {
			if (foreign)
				return null;
			List<TextKinds.Glyphs> pages = new ArrayList<>();
			List<ByteBuffer> vertices = new ArrayList<>();
			for (Map.Entry<TextKinds.Glyphs, Run> entry : runs.entrySet()) {
				ByteBuffer bytes = entry.getValue().finish();
				if (bytes.remaining() == 0)
					continue;
				pages.add(entry.getKey());
				vertices.add(bytes);
			}
			return new Laid(pages, vertices);
		}
	}

	/**
	 * A page's vertices as PreparedText reads them. A vertex is written once its last value is known: when the next is
	 * begun, or at the end.
	 */
	private static final class Run implements VertexConsumer {
		private ByteBuffer bytes;
		/** Whether what is drawn now is the kind pulled forward by polygon offset (set as the font asks for its buffer). */
		boolean over;
		private boolean open;
		private float x, y, z, u, v;
		private int colour, flags;

		Run(int vertices) {
			bytes = ByteBuffer.allocate(Math.max(1, vertices) * PreparedText.VERTEX_BYTES).order(ByteOrder.nativeOrder());
		}

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			close();
			open = true;
			this.x = x;
			this.y = y;
			this.z = z;
			colour = 0;
			u = v = 0;
			flags = over ? PreparedText.FLAG_OVER : 0;
			return this;
		}

		@Override
		public VertexConsumer setColor(int red, int green, int blue, int alpha) {
			// (as the game's buffers keep it: a byte each, red first)
			colour = red & 0xFF | (green & 0xFF) << 8 | (blue & 0xFF) << 16 | (alpha & 0xFF) << 24;
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			this.u = u;
			this.v = v;
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			// (the light: each face is drawn in its frame's)
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}

		private void close() {
			if (!open)
				return;
			open = false;
			if (bytes.remaining() < PreparedText.VERTEX_BYTES) {
				ByteBuffer bigger = ByteBuffer.allocate(bytes.capacity() * 2).order(ByteOrder.nativeOrder());
				bytes.flip();
				bytes = bigger.put(bytes);
			}
			bytes.putFloat(x).putFloat(y).putFloat(z).putInt(colour).putFloat(u).putFloat(v).putInt(flags).putInt(0);
		}

		ByteBuffer finish() {
			close();
			ByteBuffer done = bytes.duplicate().order(ByteOrder.nativeOrder());
			done.flip();
			return done;
		}
	}
}
