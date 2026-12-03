package com.comedymonkey.aetheris.gfx.vk;

/**
 * Resampled lamp selection (LMP8 of docs/engineering-work-list.md, item 11: the ReSTIR family's resampled importance
 * sampling, sized to this engine): which lamps a pixel sends a ray to, where today it sends one to every lamp of its group's
 * list that it is in reach of and faces.
 * <p>
 * <b>Where the lamps' rays cost.</b> Each pixel walks its 8 by 8 group's list in the order of the lamps' numbers and asks
 * each lamp in turn (traced_light.comp's pixelLamps). The 32 pixels of a warp walk the same list together, so a lamp is
 * one step of the loop for the whole warp however many of its pixels ask it: the step takes as long as its slowest ray, and
 * a ray to a lamp from 8 pixels beside one another takes about as long as from 32 (the same lamp, the same way down the
 * structure, the same picture read). So the cost goes with how many lamps a warp asks, not with how many rays: that is why
 * asking faint lamps at one pixel in four (LMP6) and unlisted lamps likewise (LMP4) cut 30 to 50% of the rays in the street
 * and saved nothing that could be measured (batch 11): every lamp was still asked by some pixel of every warp, and those
 * that took a neighbour's answer did so after a wait for the whole group. The measured 3.4 ms of lamps (batch 14, 14.0) is
 * that loop: some 9 to 13 steps a warp in the street, each a ray query (or a picture's read that stops it), the per-lamp
 * set-up and the answer's bookkeeping; the group's list itself and the lamps' pictures are a small part.
 * <p>
 * <b>What changes.</b> Each pixel chooses before it asks: a cheap walk of the same list weighs every lamp it is in reach of
 * and faces by its light if nothing stood in the way (the shader's lampWeight, the lighting pass's own falloff), keeps the
 * {@link #EXACT} strongest for exact rays as today, keeps exact rays too for up to three lamps glass has lately coloured
 * here (open item RT18, so a red window and a blue one still light in their own colours), and draws from all the rest, by
 * their weight, {@link #RAYS} lamps (one or two) through weighted reservoirs: a lamp displaced from the strongest goes into
 * the reservoir then, so every other lamp goes in exactly once. Then it asks only the lamps it chose, each pixel its own,
 * in a loop as long as the most any pixel of the warp chose: three or four steps where there were nine to thirteen.
 * <p>
 * <b>The answer.</b> The passes after the tracer read a bit a lamp (trace/lamps.comp steadies the share of the lamps'
 * unshadowed light that arrives; lib/lighting.glsl and the light in the air read the bits), and stay as they are: a lamp
 * the pixel did not ask takes the answer of the lamp drawn for it. Then the lamps of a reservoir's share, weighed as the
 * draw weighed them, sum to the drawn lamp's answer times their whole weight, whose expectation over the draw is the sum
 * of each lamp's own answer times its weight, the light that arrives: unbiased in expectation, as resampled importance
 * sampling with the whole list as its candidates is. Its grain is gathered as the rays' grain always was, by the steadying
 * (this frame's share from the 3 by 3, its bounds from the 5 by 5, then over time: item 10c), which is the spatial and
 * temporal reuse here. No reservoir is kept from frame to frame or passed between pixels: with every candidate weighed at
 * every pixel the draw is already exactly by the unshadowed weight, the best that reuse with that target could reach, and
 * a pass that kept them would cost 0.2 to 0.4 ms at 4K for nothing; reuse of what the rays found (visibility in the target)
 * is biased without more rays. {@link Reservoir#merge} is here for that should it ever be wanted, and for the tests.
 * <p>
 * <b>What it is not quite.</b> The draw weighs lamps by the tracer's numbers (place and reach, a light-giving block's
 * falloff), the steadying by the lamps' colours and kinds and the far rule's hand-over: where those differ within one
 * reservoir's lamps and some of them are shadowed, the steadied colour leans a little to the drawn ones'. The light in the
 * air reads the shared answers as lamps' own (at its half size it takes a vote of the four pixels each of its own covers, which blurs them a little).
 * A lamp glass colours is kept exact only once a ray of its has met the glass (a frame or two late, held for
 * {@link #GLASS_FRAMES} frames after the last), and only where the lamps are kept (LampKeeping.on).
 * <p>
 * This is the arithmetic, in Java, step for step as vk/traced_light_resampled.glsl has it (the same weights, the same
 * hash and order of draws), so that it can be tested without a graphics card; and the putting of that file into the ray
 * shader ({@link #into}), only with the switch.
 */
final class ResampledLamps {
	/**
	 * Whether lamps are resampled (LMP8): each pixel asks its EXACT strongest lamps, those glass lately coloured and RAYS
	 * drawn from the rest, where it asks every lamp in reach. A change to the picture (another grain, which the steadying
	 * gathers; shared answers for the weaker lamps), for the owner to judge in motion: off by default; {@code
	 * -Daetheris.resampledLamps=true} turns it on. With it the ray shader's text is another (into), not the one shipped, and
	 * is compiled at run time, so in a dev run only for now. Read once.
	 */
	static final boolean ON = Boolean.getBoolean("aetheris.resampledLamps");
	/** The most lamps a pixel may keep exact rays for by strength, and the most rays it may send for the rest. */
	static final int MOST_EXACT = 3, MOST_RAYS = 2;
	/**
	 * How many of a pixel's strongest lamps keep exact rays, with lamps resampled: {@code -Daetheris.resampledLamps.exact},
	 * 0 to MOST_EXACT, 2 by default. Read once.
	 */
	static final int EXACT = Math.max(0, Math.min(MOST_EXACT, Integer.getInteger("aetheris.resampledLamps.exact", 2)));
	/**
	 * How many lamps a pixel draws from the rest, a ray each, with lamps resampled: {@code -Daetheris.resampledLamps.rays},
	 * 1 or 2, 1 by default (with two, the rest are split between two reservoirs by a hash that changes every frame). Read
	 * once.
	 */
	static final int RAYS = Math.max(1, Math.min(MOST_RAYS, Integer.getInteger("aetheris.resampledLamps.rays", 1)));
	/** The most lamps glass has lately coloured that keep exact rays ahead of the rest (RT18: as many as a pixel lists). */
	static final int MOST_GLASSY = 3;
	/** The frames a lamp glass coloured keeps exact rays for after its rays last met the glass. */
	static final int GLASS_FRAMES = 8;
	/**
	 * The least weight a lamp in reach is drawn by: one the surface faces nearly edge on weighs nothing by the lighting's
	 * falloff yet is asked today, and must stay drawable for the sum to stay whole.
	 */
	static final float LEAST_WEIGHT = 1.0e-7f;

	private ResampledLamps() {}

	/** The ray shader's text with lamps resampled, by the switches' numbers ({@link #EXACT}, {@link #RAYS}). */
	static String into(String text) {
		return into(text, EXACT, RAYS);
	}

	/**
	 * The ray shader's text with lamps resampled (TracedSun.shaderSource, with the switch): vk/traced_light_resampled.glsl
	 * before pixelLamps, whose walk then gives way to resampledLamps (the walk left whole, called by nothing); no lamp asked
	 * in turn (lampsInTurnThisFrame false: the choice thins the lamps itself, and the group's wait for it is not made); and
	 * a lamp whose ray glass coloured marked (askLamp, resampledGlassSeen). Put in here rather than written into
	 * traced_light.comp so that with the switch off the shader is as it was, to the character, and is the one shipped. Each
	 * place it goes is found once or the text is not made.
	 */
	static String into(String text, int exact, int rays) {
		String file = VulkanShaderFiles.read("traced_light_resampled.glsl").replace("%RESAMPLED_EXACT%", Integer.toString(exact))
			.replace("%RESAMPLED_RAYS%", Integer.toString(rays)).replace("%RESAMPLED_GLASS%", Integer.toString(LampKeeping.GLASS_SEEN))
			.replace("%RESAMPLED_SLOTS%", Integer.toString(LampKeeping.SLOTS)).replace("%RESAMPLED_GLASS_FRAMES%", Integer.toString(GLASS_FRAMES))
			.replace("%RESAMPLED_LEAST%", Float.toString(LEAST_WEIGHT));
		text = once(text, "", "// The lamps on the group's list: each asked about now, or (where lamps are asked in turn, inTurn) left for lampsInTurn.\n", file);
		text = once(text, "void pixelLamps(ivec2 pixel, uvec2 groupList, bool inTurn) {\n", "",
			"\t// (lamps resampled: LMP8)\n\tresampledLamps(pixel, groupList);\n}\n\n"
				+ "// (the walk as it was, called by nothing while lamps are resampled)\nvoid pixelLampsWalked(ivec2 pixel, uvec2 groupList, bool inTurn) {\n");
		text = once(text, "bool lampsInTurnThisFrame(uvec2 groupList) {\n", "",
			"\t// (no lamp asked in turn while lamps are resampled, which chooses for itself: LMP8)\n\treturn false;\n}\n\n"
				+ "// (the rule as it was, called by nothing while lamps are resampled)\nbool lampsInTurnThisFrameAsBefore(uvec2 groupList) {\n");
		text = once(text, "\t\tuvec3 steps = uvec3(clamp((1.0 - tintSeen) * float(LAMP_STEPS) + 0.5, 0.0, float(LAMP_STEPS)));\n", "",
			"\t\t// (glass coloured its light: marked, so that the lamp keeps exact rays for a while, LMP8)\n\t\tif (steps != uvec3(0u))\n\t\t\tresampledGlassSeen(i);\n");
		return text;
	}

	/**
	 * The text with {@code added} put between {@code before} and {@code after}, which stand together once in it, or
	 * IllegalStateException: the ray shader has changed, and into must learn where it goes now.
	 */
	private static String once(String text, String before, String after, String added) {
		String place = before + after;
		int at = text.indexOf(place);
		if (at < 0 || text.indexOf(place, at + 1) >= 0)
			throw new IllegalStateException("the ray shader's place for resampled lamps is not there once: " + place.strip());
		return text.substring(0, at + before.length()) + added + text.substring(at + before.length());
	}

	/**
	 * A light's weight at a pixel as the ray shader's lampWeight gives it, a light-giving block's light if nothing stood in the
	 * way (left cubed over 1 + 0.08 d squared, by its reach, and how the surface faces it as though the lamp stood 0.6 off it),
	 * never less than LEAST_WEIGHT; less than nothing where the lamps' loop asks no ray (out of its reach, or behind the
	 * surface by its own test).
	 */
	static float weight(float lampX, float lampY, float lampZ, float reach, float x, float y, float z, float normalX, float normalY, float normalZ) {
		float toX = x - lampX, toY = y - lampY, toZ = z - lampZ;
		float away = (float) Math.sqrt(toX * toX + toY * toY + toZ * toZ);
		if (away >= reach || normalX * (toX - normalX * 0.6f) + normalY * (toY - normalY * 0.6f) + normalZ * (toZ - normalZ * 0.6f) > 0.2f * away)
			return -1.0f;
		float left = 1.0f - away / reach;
		float offX = -toX + normalX * 0.6f, offY = -toY + normalY * 0.6f, offZ = -toZ + normalZ * 0.6f;
		float off = (float) Math.sqrt(offX * offX + offY * offY + offZ * offZ);
		float facing = Math.max((normalX * offX + normalY * offY + normalZ * offZ) / off, 0.0f);
		return Math.max(left * left * left / (1.0f + 0.08f * away * away) * reach * facing, LEAST_WEIGHT);
	}

	/** One step of the draws' hash (PCG's, as the shader's resampledStep): a 32-bit number to the next, unsigned. */
	static int step(int value) {
		int state = value * 747796405 + (int) 2891336453L;
		int word = ((state >>> ((state >>> 28) + 4)) ^ state) * 277803737;
		return (word >>> 22) ^ word;
	}

	/** A hash's 24 high bits as a share of one, from 0 up to but not 1 (the shader's resampledUnit). */
	static float unit(int bits) {
		return (bits >>> 8) * (1.0f / 16777216.0f);
	}

	/**
	 * A pixel's first number for its draws this frame, from its place (relative to the camera, as the tracer has it) and the
	 * frame's stamp, 1 to 256 (the shader's resampledStamp): another every frame and at every place.
	 */
	static int seed(float x, float y, float z, int stamp) {
		return step(Float.floatToRawIntBits(x) ^ step(Float.floatToRawIntBits(y) ^ step(Float.floatToRawIntBits(z) ^ stamp)));
	}

	/** Which of a pixel's reservoirs lamp {@code lamp} goes into, by the pixel's seed: one of two by a hash, or the one. */
	static int reservoirOf(int lamp, int seed, int rays) {
		return rays > 1 ? (lamp * 0x9E3779B1 + seed) >>> 31 : 0;
	}

	/**
	 * A weighted reservoir of one lamp (Chao's): each lamp put in with its weight is the one held, at the end, with the
	 * chance of its weight over the whole put in; two may be merged into the reservoir of all their lamps.
	 */
	static final class Reservoir {
		/** The weight of every lamp put in, and how many were. */
		float total;
		int count;
		/** The lamp held; -1 for none. */
		int held = -1;

		/** Puts in a lamp with its weight, by a draw of 0 up to 1. */
		void update(int lamp, float weight, float draw) {
			total += weight;
			count++;
			if (draw * total < weight)
				held = lamp;
		}

		/** Takes in another reservoir's lamps, as though each had been put in here, by a draw of 0 up to 1. */
		void merge(Reservoir other, float draw) {
			total += other.total;
			count += other.count;
			if (other.total > 0.0f && draw * total < other.total)
				held = other.held;
		}
	}

	/**
	 * What a pixel chose: the lamps it asks (a bit each, lamp i's bit i), the lamp each reservoir drew (-1 for none) and the
	 * lamps it holds (with the drawn one), and each reservoir's whole weight.
	 */
	record Choice(long asked, int[] drawn, long[] members, float[] totals) {}

	/**
	 * A pixel's choice, as the shader's resampledLamps makes it: the lamps in the order of their numbers, each in reach
	 * (weights[i] not less than nothing: {@link #weight}) taken as glass coloured (exact, up to MOST_GLASSY), else among the
	 * {@code exact} strongest (the weakest of them, displaced, going into its reservoir then), else into its reservoir.
	 */
	static Choice choose(float[] weights, boolean[] glassy, int exact, int rays, int seed) {
		int[] strongest = new int[MOST_EXACT];
		float[] strongestWeight = new float[MOST_EXACT];
		int strong = 0, glass = 0;
		Reservoir[] reservoirs = new Reservoir[rays];
		long[] members = new long[rays];
		for (int s = 0; s < rays; s++)
			reservoirs[s] = new Reservoir();
		long asked = 0;
		int state = seed;
		for (int i = 0; i < weights.length; i++) {
			float weight = weights[i];
			if (weight < 0.0f)
				continue;
			if (glass < MOST_GLASSY && glassy != null && glassy[i]) {
				asked |= 1L << i;
				glass++;
				continue;
			}
			int fed = i;
			float fedWeight = weight;
			if (exact > 0) {
				if (strong < exact) {
					strongest[strong] = i;
					strongestWeight[strong] = weight;
					strong++;
					fed = -1;
				} else {
					int weakest = 0;
					for (int k = 1; k < exact; k++)
						if (strongestWeight[k] < strongestWeight[weakest])
							weakest = k;
					if (weight > strongestWeight[weakest]) {
						fed = strongest[weakest];
						fedWeight = strongestWeight[weakest];
						strongest[weakest] = i;
						strongestWeight[weakest] = weight;
					}
				}
			}
			if (fed >= 0) {
				int s = reservoirOf(fed, seed, rays);
				members[s] |= 1L << fed;
				state = step(state);
				reservoirs[s].update(fed, fedWeight, unit(state));
			}
		}
		for (int k = 0; k < strong; k++)
			asked |= 1L << strongest[k];
		int[] drawn = new int[rays];
		float[] totals = new float[rays];
		for (int s = 0; s < rays; s++) {
			drawn[s] = reservoirs[s].held;
			totals[s] = reservoirs[s].total;
			if (drawn[s] >= 0)
				asked |= 1L << drawn[s];
		}
		return new Choice(asked, drawn, members, totals);
	}

	/**
	 * The bits a pixel's answers carry for a choice, by what each lamp's own ray would find (reaches[i]): each lamp asked its
	 * own answer, and every other lamp of a reservoir the answer of the lamp it drew.
	 */
	static long answers(Choice choice, boolean[] reaches) {
		long bits = 0;
		for (long left = choice.asked(); left != 0; left &= left - 1) {
			int i = Long.numberOfTrailingZeros(left);
			if (reaches[i])
				bits |= 1L << i;
		}
		for (int s = 0; s < choice.drawn().length; s++) {
			int drawn = choice.drawn()[s];
			if (drawn >= 0 && reaches[drawn])
				bits |= choice.members()[s];
		}
		return bits;
	}
}
