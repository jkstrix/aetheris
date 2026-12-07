package com.comedymonkey.aetheris.integration.terrain;

/**
 * Living water: water moved by its own flow, laid over the water as it was (shaders/lib/living_water.glsl). The owner,
 * 2026-12-06, of the water: "The water should immediately be recognisable as the existing renderer, but feel significantly
 * more alive, reactive, physical and believable", every part of it "switchable at a fairly granular level". These are the
 * switches as the mesher writes them into each water face (the second word of its record, bits 8 to 15; ShoreDistance,
 * QuadSink), with the flow into each water corner (its material's high byte) and how stirred the water is there (the
 * record's bits 16 to 31, four to a corner). With every switch off nothing of it is written, and the water is drawn as it
 * was; a change of the switches meshes the world again ({@link #set}).
 */
public final class LivingWater {
	/** The flow's motion on the water: ripples carried with it, drawn out along it, and the light on the bed moving with it. */
	public static final int FLOW = 1;
	/** Eddies where the water is stirred (where flows turn, meet, split on something, or run down towards a fall). */
	public static final int TURBULENCE = 2;
	/** Waterfalls' faces sheeting down. */
	public static final int FALLS = 4;
	/** What is seen through the water bent by the flow's motion too. */
	public static final int REFRACTION = 8;
	/** Fast water's shine broken up by its flow. */
	public static final int HIGHLIGHTS = 16;
	/** Not a switch: written on the faces of falling water, for {@link #FALLS}. */
	static final int FALLING = 32;
	/** Where a fall lands in water: rings spreading from it, the water churned and pushed out, what is seen through it shaken. */
	public static final int IMPACTS = 64;
	/** Foam where the water is stirred hard and where falls land, carried off down the flow and breaking up as it goes. */
	public static final int FOAM = 128;

	private static volatile int bits;

	private LivingWater() {}

	/** The switches on now, as the mesher writes them; 0 with every one off. */
	static int bits() {
		return bits;
	}

	/**
	 * Sets which switches are on. The parts that ride on the flow need it on: with {@link #FLOW} off they are off too.
	 * (Batch 2 of the water's work, 2026-12-06: {@link #IMPACTS} and {@link #FOAM}, off until the owner has seen them.)
	 *
	 * @return whether that changed anything, in which case the world is to be meshed again
	 */
	public static boolean set(boolean flow, boolean turbulence, boolean falls, boolean refraction, boolean highlights, boolean impacts, boolean foam) {
		int now = (flow ? FLOW | (turbulence ? TURBULENCE : 0) | (refraction ? REFRACTION : 0) | (highlights ? HIGHLIGHTS : 0) | (impacts ? IMPACTS : 0)
			| (foam ? FOAM : 0) : 0) | (falls ? FALLS : 0);
		if (now == bits)
			return false;
		bits = now;
		return true;
	}
}
