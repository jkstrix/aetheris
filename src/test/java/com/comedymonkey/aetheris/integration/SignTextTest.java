package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.shader.GlslPreprocessor;
import com.comedymonkey.aetheris.terrain.PreparedText;
import com.comedymonkey.aetheris.testing.FakeDevice;
import com.comedymonkey.aetheris.testing.TestNatives;
import com.mojang.blaze3d.font.GlyphInfo;
import com.mojang.blaze3d.font.SheetGlyphInfo;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.client.gui.font.GlyphRenderTypes;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.client.gui.font.glyphs.EmptyGlyph;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;

/**
 * Sign text as the game draws it and as the engine draws it in its place (SignLayout, SignFaces, SignTexts; open item
 * E13), with the game's own font code:
 * <ul>
 * <li>how many draws the game makes of glowing and plain sign text, counted with the game's own buffer source;</li>
 * <li>that a face laid out by the engine is, quad for quad, what the game's font draws for it, its matrix multiplied
 * in;</li>
 * <li>that a face is laid out once and drawn from what was laid out ever after, laid out again only when what it shows
 * changes, and left to the game when it cannot be laid out;</li>
 * <li>that the font's render types are the ones recognised as its text.</li>
 * </ul>
 * The font is the game's {@code Font} over a font set made here (the game's own needs textures on a graphics card): its
 * letters on one page and its digits on a second, as a glyph first used once the first page is full would be. The signs
 * are drawn as {@code SignRenderer.renderSignText} draws them (it cannot be called itself: it asks
 * {@code Minecraft.getInstance()}).
 */
class SignTextTest {
	/** The game's packed light at full brightness, which a glowing sign's text is drawn in. */
	private static final int FULL_BRIGHT = 15728880;
	private static final ResourceLocation PAGE_0 = ResourceLocation.withDefaultNamespace("default/0"), PAGE_1 = ResourceLocation.withDefaultNamespace("default/1");

	@BeforeAll
	static void ready() {
		TestNatives.ready();
		// (the frame's sorting, which the game's buffer source reads to draw, is read on the render thread only)
		if (!RenderSystem.isOnRenderThread())
			RenderSystem.initRenderThread();
	}

	/** The game's Font over a font set of letters on one page (the first types) and digits on another (the second). */
	private static Font font(GlyphRenderTypes letters, GlyphRenderTypes digits) {
		FontSet glyphs = new FontSet(null, ResourceLocation.withDefaultNamespace("default")) {
			@Override
			public GlyphInfo getGlyphInfo(int codePoint, boolean filterFishy) {
				return codePoint == ' ' ? (GlyphInfo.SpaceGlyphInfo) () -> 4 : new GlyphInfo() {
					@Override
					public float getAdvance() {
						return 6;
					}

					@Override
					public BakedGlyph bake(java.util.function.Function<SheetGlyphInfo, BakedGlyph> stitch) {
						throw new UnsupportedOperationException();
					}
				};
			}

			@Override
			public BakedGlyph getGlyph(int codePoint) {
				if (codePoint == ' ')
					return EmptyGlyph.INSTANCE;
				float u = (codePoint % 16) / 16f, v = (codePoint / 16 % 16) / 16f;
				return new BakedGlyph(Character.isDigit(codePoint) ? digits : letters, u, u + 1 / 16f, v, v + 1 / 16f, 0, 5, 0, 8);
			}

			@Override
			public BakedGlyph whiteGlyph() {
				return new BakedGlyph(letters, 0, 0.01f, 0, 0.01f, 0, 1, 0, 1);
			}
		};
		return new Font(name -> glyphs, false);
	}

	private static FormattedCharSequence[] lines(String... lines) {
		FormattedCharSequence[] four = new FormattedCharSequence[4];
		for (int i = 0; i < 4; i++)
			four[i] = FormattedCharSequence.forward(i < lines.length ? lines[i] : "", Style.EMPTY);
		return four;
	}

	/** A sign's text as SignRenderer.renderSignText draws it, into {@code source} with {@code pose}. */
	private static void signText(Font font, MultiBufferSource source, Matrix4f pose, FormattedCharSequence[] lines, SignLayout.Kind kind, int textColour,
		int darkColour, int light) {
		int lineHeight = 10, top = 4 * lineHeight / 2;
		for (int i = 0; i < 4; i++) {
			float left = (float) (-font.width(lines[i]) / 2);
			if (kind == SignLayout.Kind.OUTLINED)
				font.drawInBatch8xOutline(lines[i], left, (float) (i * lineHeight - top), textColour, darkColour, pose, source, FULL_BRIGHT);
			else
				font.drawInBatch(lines[i], left, (float) (i * lineHeight - top), kind == SignLayout.Kind.LIT ? darkColour : textColour, false, pose, source,
					Font.DisplayMode.POLYGON_OFFSET, 0, kind == SignLayout.Kind.LIT ? light : FULL_BRIGHT);
		}
	}

	// ---- How the game draws it: counted with its own buffer source

	/** A render type of the text's format, mode and sorting that counts its draws instead of drawing (no graphics card here). */
	private static final class Counted extends RenderType {
		int draws;

		Counted(String name) {
			super(name, DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, VertexFormat.Mode.QUADS, 256, false, true, () -> {}, () -> {});
		}

		@Override
		public void draw(MeshData mesh) {
			draws++;
			mesh.close();
		}
	}

	@Test
	void theGameDrawsEachLineOfAGlowingSignAsTwoDrawsAndPlainSignsTogetherAsOne() {
		Counted outline = new Counted("outline"), letters = new Counted("letters"), board = new Counted("board"), through = new Counted("through walls");
		Font font = font(new GlyphRenderTypes(outline, through, letters), new GlyphRenderTypes(outline, through, letters));
		Map<RenderType, ByteBufferBuilder> fixed = new LinkedHashMap<>();
		// (a sign's board is drawn in a render type the game keeps a buffer of its own for: Sheets.signSheet)
		fixed.put(board, new ByteBufferBuilder(256));
		MultiBufferSource.BufferSource game = MultiBufferSource.immediateWithBuffers(new LinkedHashMap<>(fixed), new ByteBufferBuilder(256));
		String[][] signs = {{"Cast Iron", "Lamp Post"}, {"Electric", "Lantern", "Lowered"}, {"Light Strip", "Light Blue", "on the", "wall"}};
		for (String[] sign : signs) {
			VertexConsumer boardQuads = game.getBuffer(board);
			for (int i = 0; i < 4; i++)
				boardQuads.addVertex(i, i, 0).setColor(-1).setUv(0, 0).setLight(FULL_BRIGHT);
			signText(font, game, new Matrix4f(), lines(sign), SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, FULL_BRIGHT);
		}
		game.endBatch(board);
		game.endLastBatch();
		assertEquals(2 + 3 + 4, outline.draws, "an outline draw for every line");
		assertEquals(2 + 3 + 4, letters.draws, "and a letters draw for every line");
		assertEquals(1, board.draws);

		outline.draws = letters.draws = 0;
		for (int i = 0; i < 5; i++)
			signText(font, game, new Matrix4f(), lines("Cast Iron", "Lamp Post"), SignLayout.Kind.GLOWING, 0xFFFFFF, 0x666666, FULL_BRIGHT);
		game.endLastBatch();
		assertEquals(0, outline.draws);
		assertEquals(1, letters.draws, "glowing text beyond its outline's reach, like plain text, is one kind: one draw for all the signs");
	}

	// ---- What the engine lays out is what the game's font draws

	/** A vertex as a buffer source is given it. */
	private record Vertex(RenderType type, float x, float y, float z, int colour, float u, float v) {}

	/** Keeps what the font draws, in order, with the render type of each vertex. */
	private static final class Recording implements MultiBufferSource {
		final List<Vertex> vertices = new ArrayList<>();

		@Override
		public VertexConsumer getBuffer(RenderType type) {
			return new VertexConsumer() {
				float x, y, z, u, v;
				int colour;
				boolean open;

				private void close() {
					if (open)
						vertices.add(new Vertex(type, x, y, z, colour, u, v));
					open = false;
				}

				@Override
				public VertexConsumer addVertex(float x, float y, float z) {
					close();
					this.x = x;
					this.y = y;
					this.z = z;
					open = true;
					// (the last corner of a glyph is written when the next begins, or when the font asks for the next buffer)
					return this;
				}

				@Override
				public VertexConsumer setColor(int red, int green, int blue, int alpha) {
					colour = red & 0xFF | (green & 0xFF) << 8 | (blue & 0xFF) << 16 | (alpha & 0xFF) << 24;
					return this;
				}

				@Override
				public VertexConsumer setUv(float u, float v) {
					this.u = u;
					this.v = v;
					// (uv is set after the colour: the vertex is complete but for its light)
					close();
					return this;
				}

				@Override
				public VertexConsumer setUv1(int u, int v) {
					return this;
				}

				@Override
				public VertexConsumer setUv2(int u, int v) {
					return this;
				}

				@Override
				public VertexConsumer setNormal(float x, float y, float z) {
					return this;
				}
			};
		}
	}

	/** The kinds of text as the engine tells them, the name and texture read here by reflection (the accessors are mixins, which the tests' launcher does not apply). */
	private static TextKinds gameKinds() {
		return new TextKinds(type -> (String) read(RenderStateShard.class, type, "name"), type -> {
			try {
				Field state = type.getClass().getDeclaredField("state");
				state.setAccessible(true);
				Object composite = state.get(type);
				Object shard = read(composite.getClass(), composite, "textureState");
				Method texture = RenderStateShard.EmptyTextureStateShard.class.getDeclaredMethod("cutoutTexture");
				texture.setAccessible(true);
				@SuppressWarnings("unchecked")
				Optional<ResourceLocation> found = (Optional<ResourceLocation>) texture.invoke(shard);
				return found;
			} catch (NoSuchFieldException e) {
				return Optional.empty();
			} catch (ReflectiveOperationException e) {
				throw new AssertionError(e);
			}
		});
	}

	private static Object read(Class<?> owner, Object from, String name) {
		try {
			Field field = owner.getDeclaredField(name);
			field.setAccessible(true);
			return field.get(from);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

	/** The game's font with its real render types: a page of colour glyphs and a page of one channel. */
	private static Font realFont() {
		return font(GlyphRenderTypes.createForColorTexture(PAGE_0), GlyphRenderTypes.createForIntensityTexture(PAGE_1));
	}

	/** A sign's matrix as the game makes it (a block's place from the camera, its turn, the text's offset and scale). */
	private static Matrix4f signMatrix() {
		return new Matrix4f().translate(12.5f, -3.25f, 40.5f).rotateY((float) Math.toRadians(-90)).translate(0, -0.3125f, -0.4375f)
			.translate(0, 0.33333334f, 0.046666667f).scale(0.010416667f, -0.010416667f, 0.010416667f);
	}

	@Test
	void aFaceLaidOutIsQuadForQuadWhatTheGamesFontDrawsForIt() {
		Font font = realFont();
		TextKinds kinds = gameKinds();
		// a line with digits on the second page, coloured, bold and underlined text, and an empty line
		FormattedCharSequence styled = FormattedCharSequence.composite(FormattedCharSequence.forward("Lamp ", Style.EMPTY),
			FormattedCharSequence.forward("No 12", Style.EMPTY.withColor(TextColor.fromRgb(0xFF4020)).withBold(true).withUnderlined(true)));
		FormattedCharSequence[] lines = {FormattedCharSequence.forward("Cast Iron", Style.EMPTY), styled, FormattedCharSequence.EMPTY,
			FormattedCharSequence.forward("Lowered 2", Style.EMPTY)};
		Matrix4f matrix = signMatrix();
		for (SignLayout.Kind kind : SignLayout.Kind.values()) {
			Recording game = new Recording();
			signText(font, game, matrix, lines, kind, 0xFFFFFF, 0x666666, 0x00A000B0);
			SignLayout.Laid laid = SignLayout.layOut(font, lines, 10, kind, 0xFFFFFF, 0x666666, kinds);
			assertNotNull(laid, kind + " is laid out");
			int compared = 0;
			for (int p = 0; p < laid.pages().size(); p++) {
				TextKinds.Glyphs page = laid.pages().get(p);
				List<Vertex> games = game.vertices.stream().filter(vertex -> {
					TextKinds.Glyphs of = kinds.of(vertex.type());
					return of.page().equals(page.page()) && of.intensity() == page.intensity();
				}).toList();
				ByteBuffer run = laid.vertices().get(p).duplicate().order(java.nio.ByteOrder.nativeOrder());
				assertEquals(games.size(), run.remaining() / PreparedText.VERTEX_BYTES, kind + ": the same number of vertices on " + page.page());
				for (int i = 0; i < games.size(); i++) {
					Vertex expected = games.get(i);
					int at = i * PreparedText.VERTEX_BYTES;
					// the engine's vertex is in the font's space; the GPU multiplies the matrix in, as the game did on the CPU
					Vector3f placed = matrix.transformPosition(run.getFloat(at), run.getFloat(at + 4), run.getFloat(at + 8), new Vector3f());
					assertEquals(expected.x(), placed.x, 1e-5, kind + " vertex " + i);
					assertEquals(expected.y(), placed.y, 1e-5, kind + " vertex " + i);
					assertEquals(expected.z(), placed.z, 1e-5, kind + " vertex " + i);
					assertEquals(expected.colour(), run.getInt(at + 12), kind + " vertex " + i + "'s colour");
					assertEquals(expected.u(), run.getFloat(at + 16), kind + " vertex " + i);
					assertEquals(expected.v(), run.getFloat(at + 20), kind + " vertex " + i);
					boolean over = kinds.of(expected.type()).over();
					assertEquals(over ? PreparedText.FLAG_OVER : 0, run.getInt(at + 24), kind + " vertex " + i + ": pulled forward as the game's polygon offset");
					compared++;
				}
			}
			assertEquals(game.vertices.size(), compared, kind + ": every vertex the game drew is laid out");
			assertTrue(compared > 0);
		}
	}

	@Test
	void anOutlinedFaceIsTheEightCopiesAndTheLettersOverThemLineByLineAsTheGameDrawsThem() {
		Font font = realFont();
		SignLayout.Laid laid = SignLayout.layOut(font, lines("Cast Iron", "Lamp Post"), 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, gameKinds());
		// 8 + 8 letters (the spaces draw nothing), each nine times: eight copies of the outline and the letters
		assertEquals((8 + 8) * 9, laid.quads());
		ByteBuffer run = laid.vertices().get(0);
		// the first line's outline (8 copies of 8 letters), then its letters over it, then the second line's
		for (int quad = 0; quad < laid.quads(); quad++) {
			int inLine = quad % (8 * 9);
			int flags = run.getInt(quad * 4 * PreparedText.VERTEX_BYTES + 24);
			assertEquals(inLine >= 8 * 8 ? PreparedText.FLAG_OVER : 0, flags, "quad " + quad);
		}
		assertEquals(8 + 8, SignLayout.layOut(font, lines("Cast Iron", "Lamp Post"), 10, SignLayout.Kind.GLOWING, 0xFFFFFF, 0x666666, gameKinds()).quads(),
			"beyond the outline's reach, the letters alone");
	}

	@Test
	void aFaceTheGameDrawsDifferentlyEveryFrameOrWithAnythingButTheFontsTextIsNotLaidOut() {
		Font font = realFont();
		FormattedCharSequence[] obfuscated = lines("Cast Iron");
		obfuscated[1] = FormattedCharSequence.forward("secret", Style.EMPTY.withObfuscated(true));
		assertNull(SignLayout.layOut(font, obfuscated, 10, SignLayout.Kind.LIT, 0xFFFFFF, 0x666666, gameKinds()), "obfuscated text: random glyphs every frame");
		Font odd = font(GlyphRenderTypes.createForColorTexture(PAGE_0),
			new GlyphRenderTypes(RenderType.entityCutout(PAGE_1), RenderType.entityCutout(PAGE_1), RenderType.entityCutout(PAGE_1)));
		assertNull(SignLayout.layOut(odd, lines("Lamp 2"), 10, SignLayout.Kind.LIT, 0xFFFFFF, 0x666666, gameKinds()), "a glyph drawn with another render type");
		assertNotNull(SignLayout.layOut(odd, lines("Lamp"), 10, SignLayout.Kind.LIT, 0xFFFFFF, 0x666666, gameKinds()));
	}

	// ---- Laid out once, drawn ever after

	private static final Path SHADERS = Path.of(System.getProperty("aetheris.mainSources")).resolveSibling("resources").resolve("assets/aetheris/shaders");
	static final GlslPreprocessor.SourceLoader FILES = path -> {
		Path file = SHADERS.resolve(path);
		try {
			return Files.isRegularFile(file) ? Optional.of(Files.readString(file)) : Optional.empty();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	};

	@Test
	void aFaceIsLaidOutOnceAndAgainOnlyWhenWhatItShowsChanges() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		PreparedText prepared = new PreparedText(device, FILES);
		Map<ResourceLocation, Long> handles = new HashMap<>(Map.of(PAGE_0, 7L, PAGE_1, 9L));
		SignFaces faces = new SignFaces(prepared, gameKinds(), glyphs -> handles.getOrDefault(glyphs.page(), 0L));
		Font font = realFont();
		FormattedCharSequence[] street = lines("Cast Iron", "Lamp Post");

		PreparedText.Piece first = faces.piece(font, street, 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, 1);
		assertNotNull(first);
		for (long frame = 2; frame < 100; frame++)
			assertSame(first, faces.piece(font, street, 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, frame), "drawn from what was laid out");
		assertEquals(1, faces.takeCounts()[0], "laid out once in a hundred frames");

		// out of the outline's reach and back: each way laid out once and kept
		PreparedText.Piece far = faces.piece(font, street, 10, SignLayout.Kind.GLOWING, 0xFFFFFF, 0x666666, 100);
		assertNotSame(first, far);
		assertSame(first, faces.piece(font, street, 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, 101));
		assertSame(far, faces.piece(font, street, 10, SignLayout.Kind.GLOWING, 0xFFFFFF, 0x666666, 102));
		assertEquals(1, faces.takeCounts()[0]);

		// new text is a new SignText, whose lines are another array: laid out anew
		FormattedCharSequence[] changed = lines("Cast Iron", "Lamp Post 2");
		assertNotSame(first, faces.piece(font, changed, 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, 103));
		// a colour changed under the same lines (as text filtering does not, but checked all the same): laid out anew
		PreparedText.Piece red = faces.piece(font, street, 10, SignLayout.Kind.OUTLINED, 0xFF0000, 0x660000, 104);
		assertNotSame(first, red);
		assertEquals(2, faces.takeCounts()[0]);

		// a face undrawn for long is let go; one drawn is kept
		faces.piece(font, changed, 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, 104 + SignFaces.KEPT_UNSEEN);
		faces.forgetUnseen(105 + SignFaces.KEPT_UNSEEN);
		assertEquals(1, faces.size());

		// a page the game has no texture of: left to the game, and not tried again
		handles.remove(PAGE_1);
		FormattedCharSequence[] digits = lines("Step 3");
		assertNull(faces.piece(font, digits, 10, SignLayout.Kind.LIT, 0xFFFFFF, 0x666666, 2000));
		assertNull(faces.piece(font, digits, 10, SignLayout.Kind.LIT, 0xFFFFFF, 0x666666, 2001));
		long[] counts = faces.takeCounts();
		assertEquals(0, counts[0]);
		assertEquals(1, counts[1], "refused once");

		faces.forgetAll();
		assertEquals(0, faces.size());
		prepared.close();
	}

	@Test
	void eachFrameTheSignsAreTheirMatricesAndLightAloneAndOneDrawForEachPage() {
		FakeDevice device = new FakeDevice(new MemoryBudget(1L << 30));
		PreparedText prepared = new PreparedText(device, FILES);
		SignFaces faces = new SignFaces(prepared, gameKinds(), glyphs -> glyphs.page().equals(PAGE_0) ? 7L : 9L);
		Font font = realFont();
		List<FormattedCharSequence[]> signs = new ArrayList<>();
		for (int i = 0; i < 75; i++)
			signs.add(lines("Lamp", "No " + i));
		float[] matrix = new float[16];
		PreparedText.FrameState state = new PreparedText.FrameState(new float[16], new float[16], new float[] {1, 1, 1, 1}, 0, 100, new float[4], 0, 3, false);
		for (long frame = 1; frame <= 3; frame++) {
			device.draws.clear();
			prepared.beginFrame();
			for (FormattedCharSequence[] sign : signs)
				prepared.add(PreparedText.Batch.GLOWING, faces.piece(font, sign, 10, SignLayout.Kind.OUTLINED, 0xFFFFFF, 0x666666, frame), matrix, FULL_BRIGHT);
			prepared.draw(PreparedText.Batch.LIT, state, false);
			assertTrue(device.draws.isEmpty(), "no text that does not glow");
			assertTrue(prepared.pending(PreparedText.Batch.GLOWING));
			prepared.draw(PreparedText.Batch.GLOWING, state, false);
			assertFalse(prepared.pending(PreparedText.Batch.GLOWING));
			// 75 signs with letters on one page and digits on the other: two draws, a command for each sign in each
			assertEquals(2, device.draws.size(), "a draw for each page");
			assertEquals(75, device.draws.get(0).commands().length);
			assertEquals(75, device.draws.get(1).commands().length);
		}
		assertEquals(75, faces.takeCounts()[0], "each sign laid out once, in the first frame");
		prepared.close();
	}

	// ---- The game's own render types

	@Test
	void theFontsRenderTypesAreTheOnesRecognisedAsItsTextAndTheyAreTheSameObjectsEachTime() {
		GlyphRenderTypes colour = GlyphRenderTypes.createForColorTexture(PAGE_0), intensity = GlyphRenderTypes.createForIntensityTexture(PAGE_0);
		assertSame(RenderType.text(PAGE_0), colour.select(Font.DisplayMode.NORMAL));
		assertSame(RenderType.textPolygonOffset(PAGE_0), colour.select(Font.DisplayMode.POLYGON_OFFSET));
		assertSame(RenderType.textIntensity(PAGE_0), intensity.select(Font.DisplayMode.NORMAL));
		assertSame(RenderType.textIntensityPolygonOffset(PAGE_0), intensity.select(Font.DisplayMode.POLYGON_OFFSET));

		TextKinds kinds = gameKinds();
		assertEquals(new TextKinds.Glyphs(PAGE_0, false, false), kinds.of(colour.select(Font.DisplayMode.NORMAL)), "a glowing sign's outline");
		assertEquals(new TextKinds.Glyphs(PAGE_0, false, true), kinds.of(colour.select(Font.DisplayMode.POLYGON_OFFSET)), "a sign's letters");
		assertEquals(new TextKinds.Glyphs(PAGE_0, true, false), kinds.of(intensity.select(Font.DisplayMode.NORMAL)));
		assertEquals(new TextKinds.Glyphs(PAGE_0, true, true), kinds.of(intensity.select(Font.DisplayMode.POLYGON_OFFSET)));
		assertEquals(new TextKinds.Glyphs(PAGE_0, false, false), kinds.of(RenderType.TEXT.apply(PAGE_0)), "the game's own maker, of the same state");
		assertEquals(new TextKinds.Glyphs(PAGE_0, false, true), kinds.of(RenderType.TEXT_POLYGON_OFFSET.apply(PAGE_0)));
		// not the font's text: through walls, backgrounds, anything else
		assertNull(kinds.of(colour.select(Font.DisplayMode.SEE_THROUGH)));
		assertNull(kinds.of(intensity.select(Font.DisplayMode.SEE_THROUGH)));
		assertNull(kinds.of(RenderType.textBackground()));
		assertNull(kinds.of(RenderType.entityCutoutNoCull(PAGE_0)));
		// a render type merely named as NeoForge's text, made elsewhere
		RenderType lookalike = RenderType.create("neoforge_text", DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, VertexFormat.Mode.QUADS, 256, false, true,
			RenderType.CompositeState.builder().setTextureState(new RenderStateShard.TextureStateShard(PAGE_0, false, false)).createCompositeState(false));
		assertNull(kinds.of(lookalike));
	}
}
