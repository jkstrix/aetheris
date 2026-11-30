package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

import com.comedymonkey.aetheris.terrain.PreparedText;

import net.minecraft.client.gui.Font;
import net.minecraft.util.FormattedCharSequence;

/**
 * The signs' faces laid out for the engine to draw (SignTexts), each once, and kept while it is drawn: laid out again only
 * when what it shows may have changed, and let go when it has gone undrawn for a while.
 * <p>
 * A face is known by the lines the game renders it from, the array {@code SignText.getRenderMessages} gives: a SignText
 * keeps one array until text filtering is switched, and anything else a face shows (its text, its colour, its glow) is
 * changed by putting a new SignText in its place, with an array of its own. The line height, the text's colour and the
 * dark colour are kept with it and compared all the same. Each of the three ways the game draws a face
 * (SignLayout.Kind: glowing with its outline near by, glowing farther off, not glowing) is laid out when first wanted
 * and kept, so a sign coming into and going out of its outline's reach is laid out twice at most. A face that cannot be
 * laid out so is remembered as refused, and left to the game without being tried again.
 * <p>
 * Render thread only.
 */
final class SignFaces {
	/** Frames a face may go undrawn before what was laid out for it is let go. */
	static final int KEPT_UNSEEN = 1200;

	private static final class Face {
		final PreparedText.Piece[] pieces = new PreparedText.Piece[SignLayout.Kind.values().length];
		final boolean[] refused = new boolean[SignLayout.Kind.values().length];
		final int lineHeight, textColour, darkColour;
		long seen;

		Face(int lineHeight, int textColour, int darkColour) {
			this.lineHeight = lineHeight;
			this.textColour = textColour;
			this.darkColour = darkColour;
		}
	}

	private final PreparedText prepared;
	private final TextKinds kinds;
	/** The game's texture of a page of glyphs by its name in the graphics API; 0 for a page the game has no texture of. */
	private final ToLongFunction<TextKinds.Glyphs> textures;
	private final Map<FormattedCharSequence[], Face> faces = new IdentityHashMap<>();
	/** Counted for the report and the tests: faces laid out, and faces refused, since they were last taken. */
	private long laidOut, refused;

	SignFaces(PreparedText prepared, TextKinds kinds, ToLongFunction<TextKinds.Glyphs> textures) {
		this.prepared = prepared;
		this.kinds = kinds;
		this.textures = textures;
	}

	/**
	 * The face drawn from these lines in this way, laid out now if it was not already.
	 *
	 * @param frame the frame's number, to tell which faces have gone undrawn
	 * @return the face in the engine's buffers; null for a face left to the game
	 */
	PreparedText.Piece piece(Font font, FormattedCharSequence[] lines, int lineHeight, SignLayout.Kind kind, int textColour, int darkColour, long frame) {
		Face face = faces.get(lines);
		if (face == null || face.lineHeight != lineHeight || face.textColour != textColour || face.darkColour != darkColour) {
			if (face != null)
				release(face);
			face = new Face(lineHeight, textColour, darkColour);
			faces.put(lines, face);
		}
		face.seen = frame;
		int k = kind.ordinal();
		if (face.refused[k])
			return null;
		if (face.pieces[k] == null) {
			SignLayout.Laid laid = SignLayout.layOut(font, lines, lineHeight, kind, textColour, darkColour, kinds);
			List<PreparedText.Page> pages = laid == null ? null : pages(laid);
			if (pages == null) {
				face.refused[k] = true;
				refused++;
				return null;
			}
			face.pieces[k] = prepared.prepare(pages, laid.vertices());
			laidOut++;
		}
		return face.pieces[k];
	}

	private List<PreparedText.Page> pages(SignLayout.Laid laid) {
		List<PreparedText.Page> pages = new ArrayList<>();
		for (TextKinds.Glyphs glyphs : laid.pages()) {
			long texture = textures.applyAsLong(glyphs);
			if (texture == 0)
				return null;
			pages.add(new PreparedText.Page(texture, glyphs.intensity()));
		}
		return pages;
	}

	/** Lets go of the faces not drawn for {@link #KEPT_UNSEEN} frames before {@code frame}. */
	void forgetUnseen(long frame) {
		for (Iterator<Face> it = faces.values().iterator(); it.hasNext();) {
			Face face = it.next();
			if (frame - face.seen > KEPT_UNSEEN) {
				release(face);
				it.remove();
			}
		}
	}

	/** Lets go of every face: the fonts were made anew, and every page may hold other glyphs where they were. */
	void forgetAll() {
		for (Face face : faces.values())
			release(face);
		faces.clear();
		prepared.forgetTextures();
	}

	private void release(Face face) {
		for (PreparedText.Piece piece : face.pieces)
			if (piece != null)
				prepared.release(piece);
	}

	int size() {
		return faces.size();
	}

	/** Faces laid out and faces refused since this was last asked; the counts start again. */
	long[] takeCounts() {
		long[] counts = {laidOut, refused};
		laidOut = refused = 0;
		return counts;
	}
}
