package com.comedymonkey.aetheris.integration;

import java.util.List;

import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.Engine;
import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.diag.WholeFrame;
import com.comedymonkey.aetheris.mixin.AetherisMixinPlugin;
import com.comedymonkey.aetheris.terrain.PreparedText;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.blockentity.HangingSignRenderer;
import net.minecraft.client.renderer.blockentity.SignRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.level.block.entity.SignText;

/**
 * The signs' text, drawn by the engine while it is on: each face laid out once (SignLayout, SignFaces) into the engine's
 * buffers (terrain.PreparedText) and drawn from them each frame in a call or two for all the signs, where the game lays
 * every letter out again every frame and draws each line of a glowing sign as two draws of its own (open item E13;
 * docs/phases/15-glowing-sign-text.md).
 * <p>
 * Which signs: those the game itself draws in its block entity pass, with its own renderers for signs and hanging signs
 * (exactly those classes: another mod's sign renderer draws for itself), into the pass's buffer source and with the
 * pass's matrices, when the game's renderer reaches their text (mixin.SignRendererMixin). The game has by then decided,
 * by its own rules (its view test, the 64 blocks a sign is drawn within), that the sign is drawn this frame, and made
 * the matrix the text would be drawn with, which the engine takes as it is, with the game's own test of whether the
 * outline is drawn now (within 16 blocks, black text, or through a spyglass). The engine then draws that face from what
 * it laid out and the game does not draw the text; the game draws the board as ever. A face that cannot be laid out so
 * (obfuscated text, which the game draws differently every frame; anything not drawn with the font's text; a page of
 * glyphs the game has no texture of) is left to the game, as is every sign while the engine is off (F10), while
 * {@code -Daetheris.textAsTheGameDrawsIt} is true (read at the start of every pass; the dev remote's {@code prop} sets it
 * in a running game), while either of the two mixins this needs is not applied, and for the rest of the session once
 * anything here has failed.
 * <p>
 * Text that does not glow is drawn where the game would have drawn it, at the end of the block entity pass, in the light
 * where the sign is, and is relit by the engine with whatever else the game draws, as it always was. Glowing text is
 * drawn once the engine has relit what the game draws: it is shown exactly as bright as the game draws it, is not
 * relit and gives bloom nothing, by the owner's word ("it should glow but cast no light", "no bloom either"). Before
 * this, glowing text went through the relighting as anything drawn at full brightness does: its letters were left as
 * drawn and given to bloom, and its dark outline was partly relit. A glowing sign was never a light of the engine's.
 * <p>
 * Render thread only.
 */
public final class SignTexts {
	/** Set to true, the signs' text is drawn by the game (read at the start of every block entity pass). */
	public static final String SWITCH = "aetheris.textAsTheGameDrawsIt";
	/** The game's packed light of full brightness, which glowing text is drawn in (LightTexture.FULL_BRIGHT). */
	static final int FULL_BRIGHT = 15728880;
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The first page of the game's default font: made anew whenever the fonts are, so a new object here is new fonts. */
	private static final ResourceLocation FIRST_PAGE = ResourceLocation.withDefaultNamespace("default/0");

	/** The fonts' first page the faces were laid out with. */
	private static AbstractTexture fontPage;

	/** Whether the engine is taking the signs' text in the pass now running. */
	private static boolean taking;
	/**
	 * How deep in the game's drawing of the world, and in its block entity passes, the frame is: more than one of either is
	 * a world drawn from within a block entity's drawing (a portal's view), whose signs are left to the game; and whether
	 * the outer pass was taking its signs when the inner one began.
	 */
	private static int levels, passDepth;
	private static boolean outerTaking;
	/** The game's buffer source and matrices the pass draws with: a sign drawn with any other is left to the game. */
	private static Object mainBuffers;
	private static final Matrix4f PASS_MODEL_VIEW = new Matrix4f(), PASS_PROJECTION = new Matrix4f();
	private static final float[] MATRIX = new float[16];
	private static long frame;
	private static boolean failed;
	/**
	 * {@link #SWITCH} as it was read at the start of the frame's outer block entity pass: read once a frame (the dev remote
	 * can still switch it in a running game) and tested as a field after.
	 */
	private static boolean asTheGameDrawsIt;
	/** Counted for the report: faces taken, faces left to the game, faces laid out, passes. */
	private static long taken, left, laidOut, passes;

	/**
	 * What is laid out into one engine's renderer of prepared text: the renderer, the faces laid out into it, and whether
	 * the glowing text given to it this frame is still to be drawn, with what the game would have drawn it with. Replaced
	 * whole when the engine is (switched off and on): what was laid out was in the old one's buffers, which are gone with
	 * it. One object in place of fields forgotten one by one when a new renderer is noticed (review TD18).
	 */
	private static final class Laid {
		/** The running engine's renderer of prepared text; null while the engine is off. */
		final PreparedText prepared;
		SignFaces faces;
		boolean glowingPending;
		PreparedText.FrameState glowingState;

		Laid(PreparedText prepared) {
			this.prepared = prepared;
		}
	}

	private static Laid laid = new Laid(null);

	private SignTexts() {}

	/** From the mixin: the game begins drawing the world. */
	public static void levelBegins() {
		levels++;
	}

	/**
	 * From the mixin: the game is about to draw its block entities into {@code buffers}, its buffer source. Inside one
	 * pass this is a world drawn from within a block entity's drawing (a portal's view): that pass's signs are left to the
	 * game, and the outer pass goes on as it was when it ends.
	 */
	public static void passBegins(Object buffers) {
		if (passDepth++ > 0) {
			outerTaking = taking;
			taking = false;
			return;
		}
		frame++;
		asTheGameDrawsIt = Boolean.getBoolean(SWITCH);
		PreparedText now = renderer();
		if (now != laid.prepared) {
			// a new engine (switched off and on): what was laid out was in the old one's buffers, which are gone with it
			laid = new Laid(now);
		}
		if (laid.prepared == null || failed || asTheGameDrawsIt || !AetherisMixinPlugin.applied("SignRendererMixin")
			|| !AetherisMixinPlugin.applied("BlockEntityPassMixin"))
			return;
		try {
			if (laid.faces == null)
				laid.faces = new SignFaces(laid.prepared, TextKinds.fromAccessors(), SignTexts::texture);
			// the fonts made anew (resources loaded again, or the font options changed): pages may hold other glyphs now
			AbstractTexture page = Minecraft.getInstance().getTextureManager().getTexture(FIRST_PAGE, null);
			if (page != fontPage) {
				fontPage = page;
				laid.faces.forgetAll();
			}
			laid.prepared.beginFrame();
			mainBuffers = buffers;
			PASS_MODEL_VIEW.set(RenderSystem.getModelViewMatrix());
			PASS_PROJECTION.set(RenderSystem.getProjectionMatrix());
			Engine engine = AetherisClient.controller().engine();
			engine.terrainRenderer().setAfterRelight(SignTexts::afterRelight);
			taking = true;
			passes++;
		} catch (RuntimeException e) {
			fail("starting to take the signs' text", e);
		}
	}

	/** The engine's renderer of prepared text, or null while the engine is off. */
	private static PreparedText renderer() {
		EngineController controller = AetherisClient.controller();
		Engine engine = controller == null ? null : controller.engine();
		return engine == null ? null : engine.terrainRenderer().preparedText();
	}

	/** The game's texture of a page of glyphs, by its name in the graphics API; 0 for one the game has no texture of. */
	private static long texture(TextKinds.Glyphs glyphs) {
		AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(glyphs.page(), null);
		return texture == null ? 0 : texture.getId();
	}

	/** From the mixin, before anything else: whether this renderer's text may be taken now (it is the game's own). */
	public static boolean takes(Object renderer) {
		return taking && (renderer.getClass() == SignRenderer.class || renderer.getClass() == HangingSignRenderer.class);
	}

	/**
	 * From the mixin, where the game's renderer would draw a face's text: takes it if it can.
	 *
	 * @param buffers  the buffer source the game would draw the text into
	 * @param matrix   the matrix the game would draw the text with (SignRenderer.translateSignText done)
	 * @param outlined whether the game would draw this glowing text with its outline now (SignRenderer.isOutlineVisible)
	 * @return whether the engine draws it, and the game must not
	 */
	public static boolean take(Object buffers, Font font, SignText text, Matrix4f matrix, int light, int lineHeight, int maxWidth, boolean outlined) {
		// (a sign drawn into another buffer source than the pass's, the one being broken among them, or with other matrices
		// than the pass's, as a mod drawing its own world's block entities might, is drawn by the game as it always is)
		if (buffers != mainBuffers || !PASS_MODEL_VIEW.equals(RenderSystem.getModelViewMatrix()) || !PASS_PROJECTION.equals(RenderSystem.getProjectionMatrix())) {
			left++;
			return false;
		}
		try {
			// as SignRenderer.renderSignText asks for them (the same call: the lines are SignText's, kept)
			FormattedCharSequence[] lines = text.getRenderMessages(Minecraft.getInstance().isTextFilteringEnabled(), component -> {
				List<FormattedCharSequence> split = font.split(component, maxWidth);
				return split.isEmpty() ? FormattedCharSequence.EMPTY : split.get(0);
			});
			// (renderSignText's colours: glowing text in its dye's text colour over the dark one, other text in the dark one)
			boolean glows = text.hasGlowingText();
			SignLayout.Kind kind = glows ? outlined ? SignLayout.Kind.OUTLINED : SignLayout.Kind.GLOWING : SignLayout.Kind.LIT;
			PreparedText.Piece piece = laid.faces.piece(font, lines, lineHeight, kind, text.getColor().getTextColor(), SignRenderer.getDarkColor(text), frame);
			if (piece == null) {
				left++;
				return false;
			}
			taken++;
			// (a face with nothing on it, as the back of most signs: the game would draw nothing either)
			if (piece.quads() == 0)
				return true;
			matrix.get(MATRIX);
			laid.prepared.add(glows ? PreparedText.Batch.GLOWING : PreparedText.Batch.LIT, piece, MATRIX, glows ? FULL_BRIGHT : light);
			return true;
		} catch (RuntimeException e) {
			fail("laying a sign's text out", e);
			return false;
		}
	}

	/**
	 * From the mixin: the game has drawn its block entities and is about to draw the batches it keeps open for them (the
	 * signs' boards among them). The text that does not glow is drawn now, in the state the game would have drawn it in;
	 * glowing text once the engine has relit what the game draws (afterRelight), or now if the engine is not drawing the
	 * terrain this frame.
	 */
	public static void passEnds() {
		if (passDepth == 0)
			return;
		if (--passDepth > 0) {
			taking = outerTaking;
			return;
		}
		if (!taking)
			return;
		taking = false;
		mainBuffers = null;
		if (laid.prepared.frameCount() == 0)
			return;
		WholeFrame.enter(WholeFrame.SIGN_TEXT);
		try {
			PreparedText.FrameState state = frameState();
			laid.prepared.draw(PreparedText.Batch.LIT, state, false);
			laid.glowingPending = laid.prepared.pending(PreparedText.Batch.GLOWING);
			laid.glowingState = state;
			if (laid.glowingPending && !AetherisClient.controller().drawsTerrain())
				drawGlowing(false);
		} catch (RuntimeException e) {
			fail("drawing the signs' text", e);
		} finally {
			WholeFrame.leave(WholeFrame.SIGN_TEXT);
		}
	}

	/** From the engine, once it has relit what the game draws and before its water and glass: the glowing text. */
	private static void afterRelight() {
		if (!laid.glowingPending)
			return;
		WholeFrame.enter(WholeFrame.SIGN_TEXT);
		try {
			drawGlowing(true);
		} catch (RuntimeException e) {
			fail("drawing the signs' glowing text", e);
		} finally {
			WholeFrame.leave(WholeFrame.SIGN_TEXT);
		}
	}

	private static void drawGlowing(boolean inScope) {
		laid.glowingPending = false;
		laid.prepared.draw(PreparedText.Batch.GLOWING, laid.glowingState, inScope);
	}

	/**
	 * From the mixin: the game has drawn the world. Glowing text still not drawn (the engine's blended pass did not run
	 * this frame) is drawn now, late, rather than not at all. What has gone undrawn for long is let go.
	 */
	public static void levelEnded() {
		if (--levels > 0)
			return;
		levels = 0;
		if (passDepth > 0) {
			// (the end of the pass was never reached: what was taken is let go, and nothing more is taken this session)
			passDepth = 0;
			taking = false;
			mainBuffers = null;
			if (laid.prepared != null)
				laid.prepared.beginFrame();
			laid.glowingPending = false;
			failed = true;
			LOGGER.warn("The end of the game's block entity pass was not reached; the signs' text is drawn by the game from now on");
			return;
		}
		if (laid.glowingPending) {
			try {
				drawGlowing(false);
			} catch (RuntimeException e) {
				fail("drawing the signs' glowing text", e);
			}
		}
		if (laid.faces != null && (frame & 255) == 0)
			laid.faces.forgetUnseen(frame);
	}

	/** What the game would have drawn the text with now: its matrices, shader colour, fog, light texture and filtering. */
	private static PreparedText.FrameState frameState() {
		float[] modelView = new float[16], projection = new float[16];
		RenderSystem.getModelViewMatrix().get(modelView);
		RenderSystem.getProjectionMatrix().get(projection);
		// (as the engine's own passes find the light texture: asking for the light layer makes the game publish it)
		Minecraft.getInstance().gameRenderer.lightTexture().turnOnLightLayer();
		return new PreparedText.FrameState(modelView, projection, RenderSystem.getShaderColor().clone(), RenderSystem.getShaderFogStart(),
			RenderSystem.getShaderFogEnd(), RenderSystem.getShaderFogColor().clone(), RenderSystem.getShaderFogShape().getIndex(), RenderSystem.getShaderTexture(2),
			net.neoforged.neoforge.client.NeoForgeRenderTypes.enableTextTextureLinearFiltering);
	}

	/** Something went wrong: the signs' text is drawn by the game for the rest of the session, which is said once. */
	private static void fail(String doing, RuntimeException e) {
		if (!failed)
			LOGGER.warn("Aetheris failed while {} and leaves the signs' text to the game from now on", doing, e);
		failed = true;
		taking = false;
		laid.glowingPending = false;
	}

	/** For the engine's report: faces taken and laid out, on average over the passes since it last asked. */
	static String describe() {
		String line;
		if (failed)
			line = "signs' text: drawn by the game (something failed: see the log)";
		else if (passes == 0)
			line = "signs' text: drawn by the game (" + (asTheGameDrawsIt ? SWITCH + " is true" : "the engine took none") + ")";
		else {
			long[] counts = laid.faces == null ? new long[2] : laid.faces.takeCounts();
			laidOut += counts[0];
			line = String.format(java.util.Locale.ROOT,
				"signs' text: a pass on average %.1f faces drawn by the engine, %.1f left to the game; %d laid out, %d refused since; %d faces kept; %s",
				taken / (double) passes, left / (double) passes, laidOut, counts[1], laid.faces == null ? 0 : laid.faces.size(), laid.prepared == null ? "" : laid.prepared.describe());
		}
		taken = left = laidOut = passes = 0;
		return line;
	}
}
