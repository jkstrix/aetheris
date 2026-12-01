package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import com.comedymonkey.aetheris.mesh.TerrainVertex;
import com.comedymonkey.aetheris.scene.SectionKey;
import com.comedymonkey.aetheris.terrain.StructureBook;

/**
 * The lamps' rays, kept where they can be (open item RT27; docs/phases/15-the-lamps-rays.md). Every pixel sent a ray to
 * every lamp in whose reach it lies and which its surface faces: in the owner's street of 63 lamps at native 3840 by 2160
 * that was 8.2 ms of the GPU a frame, four fifths of the frame's rays. A lamp does not move, and nor does most of the
 * world; so a lamp's ray is split in two where it leaves a sphere of {@link #NEAR_REACH} blocks round the lamp's middle,
 * and each half is answered as cheaply as gives the same answers.
 * <p>
 * <b>Within the sphere: the lamp's fitting, kept in a picture made by rays.</b> There are the lamp's own model, a pendant
 * lamp's shade, a bollard's cap and louvres, the top of a post, and the lamps' rules for what counts so near (a lamp's own
 * fitting: the long comment in TracedSun's lamps' loop). For each lamp that is kept, a picture of six faces of
 * {@link #NEAR_SIZE} by NEAR_SIZE texels, one looking each way along the world's axes, holds for each way out of the lamp
 * the share of its little ball from which a ray that way is stopped before it leaves the sphere, by the lamps' rules, a
 * ray counting as thrown down with the chance the lamps' loop gives it (by its slope, against a grain). It is made by the
 * tracer's own rays ({@link #MODE_NEAR}), by those same rules, from {@link #NEAR_SAMPLES} places on the ball for each
 * texel, so holes in a lantern's model, a shade drawn by a block entity, louvres and all are as the rays find them. (The
 * rule is folded into the share, not chosen apart by the pixel: whether a ray counts as thrown down goes with its slope from
 * its place on the ball, and so may what stops it, a bollard's horizontal slats; kept apart, the two drifted a percent
 * from what the rays give, LampFittingsModelTest.) A pixel's rays from the ball all meet at the pixel, so the nearer the
 * pixel the narrower a fitting's soft edge on it (by 1 - s / d, for a thing s from the lamp and a pixel d): so there are
 * two such shares a texel, one from rays that run side by side (a pixel far off) and one from rays that meet
 * {@link #NEAR_MEET} out (the nearest a pixel beyond the sphere can be), and a pixel takes between them by NEAR_MEET / d, as
 * the edge's width goes. A pixel whose lamp is kept draws its answer within the sphere from that share with a grain of its
 * own each frame, as its ray's place on the ball was chosen afresh each frame; the steadying (trace/lamps.comp) gathers it
 * as it did. A texel any of whose rays met glass is not believed (its colour cannot be kept in a share): pixels that way
 * send their whole ray as before.
 * <p>
 * <b>Beyond the sphere: proven clear, or asked.</b> A grid of a bit for each block of a window of {@link #WINDOW} sections
 * each way round the camera's says where anything a lamp's ray could meet lies: the terrain's quads (solid, with holes
 * and stained glass: every quad of every section's structure), and, apart and made again every frame, the entities', the
 * block entities' and Flywheel's parts' quads and the moving structures'. A ray whose stretch beyond the sphere passes
 * through no block with anything in it cannot be stopped there, and is not sent; any other is sent from the sphere on,
 * everything counting as it did there. So the answers are the rays' own wherever there is anything to meet, and a ray
 * through empty air costs a walk through a few dozen bits.
 * <p>
 * <b>What keeps them true.</b> The grids are conservative: a quad marks every block its corners' box touches, except that
 * a face lying flat across an axis is marked in the block behind it alone (a floor's top marks the floor's block, not the
 * air above, which is where rays to the floor end); and where a float cannot be trusted to say which side of a block's side
 * a stretch is on, the walk asks the blocks on both. A section's bits are cleared and its quads and its neighbours' marked again
 * whenever it is built, let go of, or comes into the window; until then it and its neighbours are "not known", and a ray
 * through them is sent. The shapes' grid is made afresh each frame. A lamp's picture is not believed while a section
 * whose quads may reach into its sphere has changed since the picture was made (then it is made again), nor while the
 * shapes within its sphere are not those it was made with (a sum of their quads' hashes, their corners measured from the
 * lamp to a 64th of a block, compared on the GPU every frame:
 * a creature walking past a lamp has its ray sent whole that frame). A lamp that moves (another mod's light carried about)
 * is never kept. With the switch {@code aetheris.lampRaysEveryPixel} (the dev remote's {@code prop
 * aetheris.lampRaysEveryPixel true}, read every frame) nothing here runs and every ray is sent whole, as before, to compare.
 */
final class LampKeeping {
	/** The sphere round a lamp's middle within which its picture answers, in blocks. */
	static final float NEAR_REACH = 0.95f;
	/** How much wider than the sphere a quad must keep away to have no part in the picture: the ball, and a margin. */
	static final float NEAR_MARGIN = 0.1f;
	/** A face of a lamp's picture is this many texels each way, and each texel is made from this many places on the ball. */
	static final int NEAR_SIZE = 128, NEAR_SAMPLES = 48;
	/** Where the rays of a picture's second share meet: the nearest a pixel whose ray is answered by the picture can be. */
	static final float NEAR_MEET = 1.0f;
	static final int NEAR_TEXELS = 6 * NEAR_SIZE * NEAR_SIZE;
	/** How many lamps' pictures are kept at once: the lights rays are asked about (63) and one to turn about with. */
	static final int SLOTS = 64;
	/** The lights a frame tells of (TracedSun.MOST_LIGHTS + 1, the size of a frame's region of its lights). */
	static final int LAMPS = 64;
	/** The window of sections the grids cover, each way, round the camera's (an odd number: the camera's in the middle). */
	static final int WINDOW = 13, WINDOW_REACH = WINDOW / 2, PLACES = WINDOW * WINDOW * WINDOW;
	/** A section's bits: 4,096, in this many 32-bit numbers. */
	static final int SECTION_WORDS = 128;
	/** Added to a section's number before it is taken modulo WINDOW, so the number is never below 0 (GLSL's % is not defined for it). */
	static final int WRAP = 200_000;
	/** The states, one a place of the window, rounded up to four. */
	static final int STATES = PLACES + 3 & ~3;
	/** Where in a frame's region (the shaders' KeptFrame) the lights' entries, their places and the window's states begin. */
	static final int LAMP_ENTRIES = 96, LAMP_PLACES = LAMP_ENTRIES + LAMPS * 16, STATE_WORDS = LAMP_PLACES + LAMPS * 16;
	/** One frame's region of what the shaders are told (the shaders' KeptFrame). */
	static final int FRAME_BYTES = STATE_WORDS + STATES * 4;
	/** A job of the keeping shader (its Job): seven times sixteen bytes. */
	static final int JOB_BYTES = 112, MOST_JOBS = 4096, QUADS_A_JOB = 2048;
	static final int JOB_CLEAR = 1, JOB_PACKED = 2, JOB_CORNERS = 3, JOB_COMPARE = 4, JOB_TERRAIN = 5;
	/**
	 * The words of the buffer of what lies near each lamp (open item RT28, docs/phases/15-culling-the-lights.md): the shapes'
	 * hash near each light this frame, and near each picture's lamp when it was begun; the terrain's hash near each picture's
	 * lamp as it is now, and when the picture was begun; for each light whether its picture is to be believed this frame,
	 * as the comparison found (1) or not (0); and for each light how many groups of the frame's pixels have a surface within
	 * its reach, counted by the rays (in the card's own memory: some two million additions a frame at native 3840 by 2160,
	 * which over the bus into memory the CPU reads would be a cost of their own) and copied to what the CPU is told once
	 * the rays are done (afterRays).
	 */
	static final int SHAPES_NOW = 0, SHAPES_MADE = LAMPS, TERRAIN_NOW = LAMPS + SLOTS, TERRAIN_MADE = LAMPS + 2 * SLOTS, TRUST = LAMPS + 3 * SLOTS,
		SEEN = 2 * LAMPS + 3 * SLOTS;
	/**
	 * And after those: for each picture, which bins of its texels hold anything but "nothing stops a ray", and which hold
	 * anything but "everything stops a ray" (BIN_WORDS a picture: two marks, each six faces of 16 by 16 bins of 8 by 8
	 * texels, a bit a bin, set as the picture is made); and where the rays count
	 * how each lamp's question at a pixel was answered (COUNT_KINDS numbers in each of COUNT_SPREAD places, a group of pixels
	 * adding into one of them by its number, so that no one place is added to by every group).
	 */
	static final int BIN_WORDS = 96, COUNT_KINDS = 20, COUNT_SPREAD = 64;
	/**
	 * And the shapes' hash within each light's volume this frame (REACH_NOW), and within each picture's lamp's volume when
	 * the volume was made (REACH_MADE): a volume is read only while they agree (the comparison's TRUST, its second bit).
	 */
	static final int REACH_NOW = 3 * LAMPS + 3 * SLOTS, REACH_MADE = REACH_NOW + LAMPS;
	/**
	 * And for each light, whether a creature (a thing that moves: the entities' set, the player among them) comes within its
	 * sphere this frame (MOVERS, put back to nothing each frame): its picture is made without them, and they are asked of
	 * by a ray of their own (the comparison's TRUST_MOVERS).
	 */
	static final int MOVERS = REACH_MADE + SLOTS;
	/**
	 * And the box round those creatures' quads near each light (MOVER_BOX: three numbers a light for the least corner, then
	 * three a light for the most, from 3 x LAMPS on, in blocks from the window's first block, as a float's bits; put back
	 * each frame, the least corners to the most a float can be and the most to nothing): a ray that does not come near the box is not asked of them. On the card the player
	 * standing within two lamps' spheres cost every pixel those lamps lit a query of its own, 1.0 ms.
	 */
	static final int MOVER_BOX = MOVERS + LAMPS;
	static final int BINS = MOVER_BOX + 6 * LAMPS, COUNTS = BINS + SLOTS * BIN_WORDS, HASH_WORDS = COUNTS + COUNT_KINDS * COUNT_SPREAD;
	/**
	 * How a lamp's question at a pixel was answered, as the rays count them: by the lamp's volume alone (its bit "nothing in
	 * the way and nothing of the fitting toward here"), by the fitting's picture (stopped there), by the picture and the
	 * volume's bit "nothing in the way beyond the sphere", by a walk through the grid of blocks (or, by the setting, taken as
	 * stopped where faint), by a query, or by the whole ray as it always was.
	 */
	static final int HOW_VOLUME = 0, HOW_PICTURE = 1, HOW_BEYOND = 2, HOW_WALK = 3, HOW_QUERY = 4, HOW_WHOLE = 5;
	/**
	 * And, counted where asked for (aetheris.lampWhy), why a lamp's question asked by a query could not be answered more
	 * cheaply. The walk stopped at a block of the terrain's grid, or of the shapes' (entities, block entities, Flywheel's
	 * parts, moving structures), within 1.5 blocks of the lamp's middle, within 1.5 of the pixel's end, or between; at a
	 * section not known (being built, or the window's edge); or it ran out of steps. And where the lamp has a volume: none was
	 * made for it this frame, the pixel's end was outside the cube or by a block's side, or its block was not clear. Then,
	 * from the keeping shader, the shapes' grid: the blocks its quads marked, the largest box one quad marked (in blocks),
	 * the quads marked.
	 */
	static final int WHY_TERRAIN_AT_LAMP = 6, WHY_TERRAIN_BETWEEN = 7, WHY_TERRAIN_AT_PIXEL = 8, WHY_SHAPES_AT_LAMP = 9, WHY_SHAPES_BETWEEN = 10,
		WHY_SHAPES_AT_PIXEL = 11, WHY_UNKNOWN = 12, WHY_STEPS = 13, WHY_NO_VOLUME = 14, WHY_VOLUME_EDGE = 15, WHY_VOLUME_NOT_CLEAR = 16, SHAPE_BLOCKS = 17,
		SHAPE_LARGEST = 18, SHAPE_QUADS = 19;
	/** The switch that asks for those counts: the ray shader is then compiled with them (TracedSun's variant), and costs more. */
	static final String WHY = "aetheris.lampWhy";

	/** Whether the rays count how each lamp was answered and why (the switch WHY). */
	static boolean countingOn() {
		return Boolean.getBoolean(WHY);
	}
	/**
	 * Each lamp's volume (open item RT28, second round; docs/phases/15-culling-the-lights.md): a cube of VOLUME_SIDE blocks
	 * each way round the block the lamp is known in, two bits a block (the low "nothing a ray could meet lies between any
	 * place in this block and the lamp's sphere", the high "and nothing of the fitting stops a ray toward any place in it"),
	 * made afresh every frame on the GPU from the grids of blocks. VOLUME_WORDS numbers a lamp, one region a light.
	 */
	static final int VOLUME_HALF = 16, VOLUME_SIDE = 2 * VOLUME_HALF + 1, VOLUME_CELLS = VOLUME_SIDE * VOLUME_SIDE * VOLUME_SIDE,
		VOLUME_BIT_WORDS = (VOLUME_CELLS + 31) / 32, VOLUME_WORDS = (VOLUME_CELLS * 2 + 31) / 32;
	/**
	 * How far a lamp's true middle may be from the place its picture and volume are known by (a sixteenth of a block, so
	 * up to 0.054 off), and a margin: the sphere is taken this much wider and narrower in making the volume.
	 */
	static final float VOLUME_SLACK = 0.07f;
	/**
	 * How far from the lamp's known place, along each axis, the point a pixel's ray is sent from may be: the little ball's
	 * half width (0.035), the known place's rounding to a sixteenth (1/32) and a margin.
	 */
	static final float VOLUME_BALL = 0.035f + 1 / 32f + 0.004f;
	/** How far along its longest axis a block's sweep toward the lamp goes from one box to the next (VOLUME_SOURCE). */
	static final float SWEEP_STEP = 0.5f;
	/**
	 * How many groups of 256 work out one light's volume, each a share of its blocks (each reading the cube's blocks
	 * itself): one group a light was 63 groups for the whole card.
	 */
	static final int VOLUME_PARTS = 4;
	/**
	 * Within this much of a block's side, a pixel's end of its ray is not answered by the volume (the walk's ties, and the
	 * end being worked out from the lamp's middle, not from the place on its ball: at most 0.003 off where the volume answers).
	 */
	static final float END_MARGIN = 0.004f;
	/**
	 * The volume's high bit only for blocks at least this far from the lamp's middle: a pixel there always has a stretch
	 * beyond the sphere (it is more than a twentieth of a block past where its ray leaves the sphere, from anywhere on the
	 * ball, the lamp's place a sixteenth off, and the pixel's place up to a twentieth off its ray's end).
	 */
	static final float FULL_FROM = NEAR_REACH + 0.34f;
	/** How much wider a block is taken in finding the texels a pixel in it may read: its place off its end, the lamp's middle off its known place. */
	static final float FITTING_SPREAD = 0.12f;
	/**
	 * What the GPU tells the CPU of each frame, a region a frame in flight: for each picture, why it is out of date (1 the
	 * shapes near its lamp, 2 the terrain); for each light, why its picture was not believed though the CPU said it could be
	 * (the same bits); and for each light, how many groups of the frame's pixels have a surface within its reach.
	 */
	static final int TOLD_STALE = 0, TOLD_DISTRUST = SLOTS, TOLD_SEEN = SLOTS + LAMPS, TOLD_COUNTS = SLOTS + 2 * LAMPS,
		TOLD_WORDS = TOLD_COUNTS + COUNT_KINDS * COUNT_SPREAD;
	static final int STALE_SHAPES = 1, STALE_TERRAIN = 2, STALE_REACH = 4;
	/** The comparison's word a light (TRUST): its picture is to be believed (1), and its volume too (2). */
	static final int TRUST_PICTURE = 1, TRUST_VOLUME = 2;
	/** And (open item RT28, fourth round) a creature within the light's sphere this frame, to be asked of by a ray of its own. */
	static final int TRUST_MOVERS = 4;
	/**
	 * How many lamps' volumes are made in a frame at most. A volume is kept, and made again only once something it was made
	 * from has changed: a section in its reach, the picture of its lamp's fitting, or the shapes in its reach (the card:
	 * making all 62 every frame cost 1.1 ms where they answered nothing).
	 */
	static final int VOLUMES_A_FRAME = 4;
	/**
	 * Why the CPU says a light's picture is not to be read this frame (a light's entry, the shaders' KeptLamp.why): it has
	 * none (a light that moves, or one seen for the first time), it is being made, a section near the lamp is waiting to be
	 * built (the rays' world does not yet hold what the picture would be made from), or there was not room for every
	 * shape's quads.
	 */
	static final int WHY_READY = 0, WHY_NO_SLOT = 1, WHY_MAKING = 2, WHY_WAITING = 3, WHY_FULL = 4;
	/**
	 * How far from a lamp's middle a quad must come for its hash to be counted in what lies near the lamp: the sphere's
	 * reach, which no ray of the picture leaves, and a margin for the lamp's place being taken to a sixteenth of a block
	 * (at most 0.054 off) and for the floats.
	 */
	static final float HASH_REACH = NEAR_REACH + 0.07f;
	/** The ray shader's mode for making a lamp's picture (TracedSun's MODE_ numbers: 4, 8 and 16 are taken). */
	static final int MODE_NEAR = 32;
	/** How far off its plane a face lying flat across an axis is put, into the block behind it. */
	static final float EDGE = 0.002f;
	/**
	 * How much narrower than its corners' box a quad's box is taken, each way, for the blocks it marks: more than the
	 * terrain's packing moves a corner (half of 20 / 65535 blocks), so that a face meant to end on a block's side does not
	 * spill into the block beside it.
	 */
	static final float PACKING = 3.0e-4f;
	/**
	 * Within this much of a block's side, in blocks, the walk does not trust a float to say which side a stretch is on: where
	 * it begins or ends that near a side, or leaves a block that near two of its sides at once, the blocks it might be in
	 * instead are asked too.
	 */
	static final float TIE = 2.0e-4f;
	/**
	 * How many faces of lamps' pictures are made in a frame at most (a picture is made a face at a time, and is read only
	 * once all six are made), and how many sections' bits are made again.
	 */
	static final int FACES_A_FRAME = 2, SECTIONS_A_FRAME = 32;
	/** Marks no picture: a lamp not kept. */
	static final int NO_SLOT = -1;
	static final String SWITCH = "aetheris.lampRaysEveryPixel";
	/**
	 * The switches to compare RT28's parts with what was before them, each read every frame (the dev remote's {@code prop}):
	 * a section built again near a lamp has its picture made again whatever it holds, as RT27 had it; every lamp is given a
	 * picture, nearest first, whether anything on the screen is within its reach or not.
	 */
	static final String REMAKE_ON_SECTION_CHANGE = "aetheris.lampsRemakeOnSectionChange", PICTURES_NEAREST_FIRST = "aetheris.lampPicturesNearestFirst";
	/** And the switch by which every pixel walks every lamp of the frame, as before the lamps were listed by groups of pixels. */
	static final String WALK_EVERY_LAMP = "aetheris.lampsWalkAll";
	/** And the switch by which a kept lamp's ray not proven clear is asked from its sphere's edge, as RT27 asked it. */
	static final String QUERY_FROM_SPHERE = "aetheris.lampQueryFromSphere";
	/**
	 * And the switches by which the walk works out its section and reads its words again at every block, as RT27's did;
	 * and the shapes near a lamp are hashed in the box round its sphere, as RT27 hashed them.
	 */
	static final String WALK_UNKEPT = "aetheris.lampWalkUnkept", SHAPES_BY_BOX = "aetheris.lampShapesByBox";
	/** The bits of a frame's flags (KeptFrame.feedback.z): the switches to compare. */
	static final int FLAG_WALK_ALL = 1, FLAG_FROM_SPHERE = 2, FLAG_WALK_UNKEPT = 4, FLAG_SHAPES_BY_BOX = 8, FLAG_NO_FITTING_BIT = 16, FLAG_WHY = 32,
		FLAG_VOLUMES = 64, FLAG_MOVERS_IN = 128;
	/**
	 * And this round's (the lamps' volumes): no volumes at all, every lamp's rays walked or asked as the first round had
	 * them; the volumes' low bit alone, the fitting's picture always read; and one switch that puts the first round back
	 * whole (no volumes).
	 */
	static final String VOLUMES_ON = "aetheris.lampVolumes", VOLUMES_OFF = "aetheris.lampVolumesOff", NO_FITTING_BIT = "aetheris.lampVolumesNoFittingBit",
		AS_FIRST_ROUND = "aetheris.lampsAsFirstRound";
	/**
	 * The fourth round's switch (on the card): the creatures in the lamps' pictures and their hashes again, as before. Without
	 * it a creature near a lamp (the player walking past, a cat sitting under it) is left out of the lamp's picture and of
	 * what the picture is held to, and each ray within its sphere asks the creatures alone, by a short query of their own:
	 * in the street, the player standing between two lamps had them made again some ten times a second, each time three
	 * frames of whole rays and a picture's 11 million short rays (frame rays 10.0 to 11.2 ms, against 8.2 with no player).
	 * And without it a lamp whose shapes keep changing while its picture is made, or soon after (its own fitting turns: the
	 * street's warning beacon, made again fifteen times in four seconds, never finished, its rays whole all the while), has
	 * every shape near it so left out and asked apart (a slot's {@code apart}, after APART_AFTER such changes).
	 */
	static final String MOVERS_IN_PICTURE = "aetheris.lampMoversInPicture";
	/** How many times running a lamp's shapes must be found changed while its picture is made or soon after, to be put apart. */
	static final int APART_AFTER = 3;
	/** A light's entry's second word (KeptLamp.ready): its picture may be read (1), and its shapes are apart (2). */
	static final int ENTRY_READY = 1, ENTRY_APART = 2;
	/** What may stop a lamp's ray that its picture is made without, for a lamp apart: every shape (entities, block entities, Flywheel's parts). */
	static final int MASK_SHAPES = 0x0E;

	/**
	 * Whether the lamps' volumes are made and read this frame: only where asked for (VOLUMES_ON), since on the card they
	 * made the street's frame rays slower, not faster (docs/phases/15-culling-the-lights.md, third round); never by the
	 * switches that put the first round back.
	 */
	static boolean volumesOn() {
		return Boolean.getBoolean(VOLUMES_ON) && !Boolean.getBoolean(VOLUMES_OFF) && !Boolean.getBoolean(AS_FIRST_ROUND);
	}
	/**
	 * The walk through the grids of blocks, before a kept lamp's ray the picture did not stop is asked by a query: gone by
	 * default since the fourth round, on the card; this switch puts it back (TracedSun's variant with LAMP_WALK). Without it
	 * the ray is asked from the sphere's edge at once, with the same answer. On the card the walk cost far more than the
	 * queries it saved: frame rays in the street 8.04 ms with it, 6.34 without (it proved 2% of the questions clear there);
	 * and on open ground with sixteen torches set out, where it was meant to pay, 5.65 with it and 2.26 without. The card's
	 * own ray queries, which find nothing near quickly, beat a walk block by block. (Kept only for a faint lamp, by the setting
	 * tracedFaintLamps: a faint lamp's ray is never asked, and is taken as stopped where the walk cannot prove it clear.)
	 */
	static final String WALK = "aetheris.lampWalk";

	/**
	 * The fourth round's measuring switch (on the card), {@code prop aetheris.lampMeasure N}: each bit takes a piece of the
	 * lamps' work out of the frame's rays, to weigh it. It changes the picture, and is for measuring only. 1: no fitting's
	 * picture read (every kept lamp's ray goes on to the walk); 2: no query (a ray not proven clear is taken to reach); 4:
	 * every lamp in reach of a pixel and facing it taken to reach it, with nothing asked (what is left is walking the
	 * group's list and the tests of reach); 8: the query takes every face as solid, asking the shader of none (what quads
	 * with holes cost it). Each is its own variant of the ray shader (TracedSun's MEASURES).
	 */
	static final String MEASURE = "aetheris.lampMeasure";
	static final int MEASURE_NO_PICTURE = 1, MEASURE_NO_QUERY = 2, MEASURE_NOTHING_ASKED = 4, MEASURE_ALL_SOLID = 8;

	/** The measuring switch's bits this frame (MEASURE), 0 by default. */
	static int measure() {
		return Integer.getInteger(MEASURE, 0) & 15;
	}

	/** Whether the walk is made for every kept lamp's ray (the switch WALK), not for a faint lamp's alone. */
	static boolean walkOn() {
		return Boolean.getBoolean(WALK);
	}
	/**
	 * The faint lamps' share given by the setting at "Not for Faint Lamps" (tracedFaintLamps): a lamp giving a pixel less
	 * than this of the light its lamps would give it if nothing stood in the way is not asked where its way is not proven
	 * clear, and taken as stopped. RT27's count: 8.9 of a pixel's 13.1 lamps in the model street give less than this.
	 */
	static final float FAINT_SHARE = 0.02f;
	/** And the dev remote's way to try other shares on the card ({@code prop aetheris.faintLampShare 0.001}), over the setting. */
	static final String FAINT_SHARE_SWITCH = "aetheris.faintLampShare";

	/** The faint lamps' share this frame: the switch's where it is given, else the setting's (0 for every lamp asked). */
	static float faintShare(float setting) {
		String given = System.getProperty(FAINT_SHARE_SWITCH);
		if (given != null && !given.isBlank())
			try {
				return Math.max(0, Math.min(1, Float.parseFloat(given.trim())));
			} catch (NumberFormatException e) {
				return setting;
			}
		return setting;
	}

	/** Whether the lamps' rays are kept: not when the switch to compare with every ray sent whole is thrown. */
	static boolean on() {
		return !Boolean.getBoolean(SWITCH);
	}

	// ---- the shaders' text

	/**
	 * What the ray shader is given beside its own (TracedSun.SHADER, between its beginning and the rest): what it is told
	 * each frame of the lamps kept, how it reads a lamp's picture, makes one, and proves a ray's stretch clear. The numbers
	 * are this class's.
	 */
	static final String RAY_SOURCE = numbered("""
		// ---- the lamps' rays, kept where they can be (gfx.vk.LampKeeping; docs/phases/15-the-lamps-rays.md)
		//
		// A lamp does not move, and nor does most of the world. A lamp's ray is split where it leaves a sphere of NEAR_REACH
		// round the lamp's middle. Within it, a picture made by rays by the lamps' own rules says for each way out of the lamp
		// what share of its little ball a ray to a pixel that way is stopped from; a pixel draws its answer from that share,
		// with a grain of its own each frame, as its ray's place on the ball was chosen afresh each frame. Beyond it, a ray
		// that passes through no block in which anything a ray could meet lies cannot be stopped there, and is not sent; any
		// other is sent from the sphere on, everything counting as it did there.
		const int NEAR_SIZE = %NEAR_SIZE%, NEAR_SAMPLES = %NEAR_SAMPLES%, NEAR_TEXELS = %NEAR_TEXELS%;
		const float NEAR_REACH = %NEAR_REACH%, NEAR_MEET = %NEAR_MEET%;
		// (a share is kept in sixteen bits, of NEAR_WHOLE; NEAR_UNKNOWN for a texel not to be believed)
		const uint NEAR_UNKNOWN = 0xFFFFu;
		const float NEAR_WHOLE = 65534.0;
		const int WINDOW = %WINDOW%, SECTION_WORDS = %SECTION_WORDS%, WRAP = %WRAP%, KEPT_LAMPS = %LAMPS%;
		const int MODE_NEAR = %MODE_NEAR%;
		const float TIE = %TIE%;
		// (the words of what lies near each lamp: LampKeeping's SHAPES_NOW and the rest)
		const int SHAPES_MADE = %SHAPES_MADE%, TERRAIN_NOW = %TERRAIN_NOW%, TERRAIN_MADE = %TERRAIN_MADE%, TRUST = %TRUST%;
		const int SEEN = %SEEN%;
		const uint TRUST_PICTURE = %TRUST_PICTURE%u, TRUST_VOLUME = %TRUST_VOLUME%u, TRUST_MOVERS = %TRUST_MOVERS%u;
		const uint FLAG_WALK_ALL = %FLAG_WALK_ALL%u, FLAG_FROM_SPHERE = %FLAG_FROM_SPHERE%u, FLAG_WALK_UNKEPT = %FLAG_WALK_UNKEPT%u;
		const uint FLAG_MOVERS_IN = %FLAG_MOVERS_IN%u, ENTRY_APART = %ENTRY_APART%u, MASK_SHAPES = %MASK_SHAPES%u;
		const int MOVER_BOX = %MOVER_BOX%;
		const int VOLUME_HALF = %VOLUME_HALF%, VOLUME_SIDE = %VOLUME_SIDE%, VOLUME_WORDS = %VOLUME_WORDS%, BINS = %BINS%, BIN_WORDS = %BIN_WORDS%;
		const float END_MARGIN = %END_MARGIN%;
		const int COUNT_KINDS = %COUNT_KINDS%, COUNT_SPREAD = %COUNT_SPREAD%;
		const uint HOW_VOLUME = %HOW_VOLUME%u, HOW_PICTURE = %HOW_PICTURE%u, HOW_BEYOND = %HOW_BEYOND%u, HOW_WALK = %HOW_WALK%u, HOW_QUERY = %HOW_QUERY%u,
			HOW_WHOLE = %HOW_WHOLE%u;
		const uint WHY_TERRAIN_AT_LAMP = %WHY_TERRAIN_AT_LAMP%u, WHY_SHAPES_AT_LAMP = %WHY_SHAPES_AT_LAMP%u, WHY_UNKNOWN = %WHY_UNKNOWN%u, WHY_STEPS = %WHY_STEPS%u,
			WHY_NO_VOLUME = %WHY_NO_VOLUME%u, WHY_VOLUME_EDGE = %WHY_VOLUME_EDGE%u, WHY_VOLUME_NOT_CLEAR = %WHY_VOLUME_NOT_CLEAR%u;
		#if LAMP_COUNTING
		// How keptAnswer answered (HOW_), for the rays' counts; this pixel's counts, eight bits a kind (LampKeeping's COUNT_
		// kinds), added into its group's by countGroup; where the last walk stopped and at what (1 a section not known, 2 the
		// terrain's grid, 3 the shapes', 4 out of steps); why the volume could not say (a WHY_ kind).
		uint keptHow = HOW_WHOLE;
		uint counted[5] = uint[5](0u, 0u, 0u, 0u, 0u);
		uint walkWhy = 0u, volumeWhy = WHY_NO_VOLUME;
		ivec3 walkStop = ivec3(0);
		void count(uint kind) {
			counted[kind >> 2] += 1u << ((kind & 3u) * 8u);
		}
		#define KEPT_HOW(x) keptHow = (x)
		#else
		#define KEPT_HOW(x)
		#endif

		layout(buffer_reference, std430, buffer_reference_align = 4) buffer KeptWords {
			uint word[];
		};

		// For each light of the frame: the picture kept for it (NO_SLOT, all bits set, for none), and 1 when the CPU says it
		// may be read (made, and no section near the lamp waiting to be built), and why not where it may not (WHY_). Whether it
		// stands for what lies near the lamp now is the comparison's to say (the keeping shader's JOB_COMPARE, into TRUST).
		struct KeptLamp {
			uint slot;
			uint ready;
			uint why;
			uint volume;    // 1 where the light's volume is made this frame (LampKeeping's VOLUME_SOURCE)
		};
		struct KeptFrame {
			uvec4 maps;     // xy: the lamps' pictures, zw: the terrain's grid (addresses)
			uvec4 grids;    // xy: the shapes' grid, zw: what lies near each lamp (LampKeeping's SHAPES_NOW and the rest)
			ivec4 window;   // xyz: the section the window is round; w: 1 while the lamps' rays are kept
			ivec4 offset;   // xyz: the camera's block less the window's first block; w: how many lights
			uvec4 feedback; // xy: where the rays count what they found (LampKeeping's SEEN words), 0 for nowhere; z: FLAG_ bits (the switches to
			                // compare); w: the faint lamps' share (a float: a lamp giving a pixel less of its lamps' light is not asked where its
			                // way is not proven clear: the setting tracedFaintLamps), 0 for none
			uvec4 volumes;  // xy: the lights' volumes; zw: where the rays count how each lamp was answered (COUNTS), 0 for nowhere
			KeptLamp lamp[KEPT_LAMPS];
			vec4 lampAt[KEPT_LAMPS];  // where each light is from the window's first block, and how far round it the shapes count (for the keeping shader)
			uint state[%STATES%];     // 1 for a place of the window whose terrain's bits are known, by the place (each axis's section number modulo WINDOW)
		};
		layout(set = 0, binding = 11, std430) readonly buffer KeptFrames {
			KeptFrame kept[];
		};

		int keptFrameAt() {
			return frame.bases.x / MOST_INSTANCES;
		}

		// How far along a ray from `from` (within the lamp's little ball) going `way` it leaves the sphere round the lamp's
		// middle, `centre`.
		float nearEnd(vec3 from, vec3 way, vec3 centre) {
			vec3 off = from - centre;
			float along = dot(way, off);
			return -along + sqrt(max(along * along - dot(off, off) + NEAR_REACH * NEAR_REACH, 0.0));
		}

		// The share of a lamp's little ball from which a ray to a pixel `away` from the lamp's middle the way `way` goes is
		// stopped within its sphere, as its picture has it; less than nothing where the picture does not say (glass near the
		// lamp). Read at one of the four texels round the way, within its face, drawn by the weights a blend would give them; and between the share from rays side by side
		// (the low sixteen bits) and that from rays meeting NEAR_MEET out (the high) by NEAR_MEET / away: a fitting's soft
		// edge on a pixel is as wide as the ball's rays to it are apart where they pass the fitting, which goes with 1 / away.
		// Read `jitter` texels off the way (each -1 to 1, a grain of the pixel's each frame): each texel's share is from so
		// many places on the ball and a little off the truth, and read always at the same texels that would be a still pattern
		// in a fitting's soft light; read a little off each frame, the texels' errors are gathered away over the frames as the
		// rays' grain is, for a fitting's edge softer by about a texel.
		float nearStops(uint slot, vec3 way, float away, vec2 jitter) {
			vec3 size = abs(way);
			int axis = size.x >= size.y && size.x >= size.z ? 0 : size.y >= size.z ? 1 : 2;
			int face = axis * 2 + (way[axis] >= 0.0 ? 0 : 1);
			vec2 across = vec2(way[(axis + 1) % 3], way[(axis + 2) % 3]) / size[axis];
			vec2 at = (across * 0.5 + 0.5) * float(NEAR_SIZE) - 0.5 + jitter;
			// One of the four texels round `at`, drawn with the weights blending would give them (rounded up each way with the
			// chance of that way's fraction), and its share alone: the caller draws a yes or no from the share, so this is the
			// same chance as the blend of all four, read in one word in place of four (review LMP11). The grain is from the
			// jitter, which is the pixel's own each frame.
			vec2 pick = vec2(hash(vec3(jitter, away) * 173.0), hash(vec3(jitter.yx, away) * 191.0));
			ivec2 texel = clamp(ivec2(floor(at + pick)), ivec2(0), ivec2(NEAR_SIZE - 1));
			KeptWords maps = KeptWords(kept[keptFrameAt()].maps.xy);
			uint base = slot * uint(NEAR_TEXELS) + uint(face * NEAR_SIZE * NEAR_SIZE);
			uint word = maps.word[base + uint(texel.y * NEAR_SIZE + texel.x)];
			if ((word & 0xFFFFu) == NEAR_UNKNOWN)
				return -1.0;
			float meet = clamp(NEAR_MEET / away, 0.0, 1.0);
			return mix(float(word & 0xFFFFu), float(word >> 16), meet) / NEAR_WHOLE;
		}

		// Whether a block (from the window's first block) can be said to hold nothing a ray could meet: in the window and not
		// on its edge, in a section whose bits are known, and its bit clear in the terrain's grid and the shapes'. What it
		// found of the last section and the last word asked is kept (walkSection and the rest, put back by clearUntil for
		// each stretch): a walk stays in one section for most of its blocks and in one word for runs of them, and the
		// section's place in the window (three divisions), whether it is known and the two grids' words were worked out and
		// read again at every block (open item RT28: some eighty blocks a pixel in the street). The same answers.
		ivec3 walkSection;
		bool walkKnown, walkUnkept;
		uint walkBase, walkWordAt, walkWord;

		bool blockEmpty(ivec3 cell, int at, ivec3 centre, KeptWords terrain, KeptWords shapes) {
			ivec3 inWindow = cell >> 4;
			if (inWindow != walkSection || walkUnkept) {
				walkSection = inWindow;
				walkWordAt = 0xFFFFFFFFu;
				walkKnown = all(greaterThanEqual(inWindow, ivec3(1))) && all(lessThanEqual(inWindow, ivec3(WINDOW - 2)));
				if (walkKnown) {
					uvec3 wrapped = uvec3(centre - WINDOW / 2 + inWindow + WINDOW * WRAP) % uint(WINDOW);
					uint place = (wrapped.x * uint(WINDOW) + wrapped.y) * uint(WINDOW) + wrapped.z;
					walkKnown = kept[at].state[place] != 0u;
					walkBase = place * uint(SECTION_WORDS);
				}
			}
			if (!walkKnown) {
				#if LAMP_COUNTING
				walkWhy = 1u;
				walkStop = cell;
				#endif
				return false;
			}
			ivec3 local = cell & 15;
			uint bit = uint((local.y * 16 + local.z) * 16 + local.x), word = walkBase + (bit >> 5);
			if (word != walkWordAt || walkUnkept) {
				walkWordAt = word;
				walkWord = terrain.word[word] | shapes.word[word];
			}
			bool empty = (walkWord >> (bit & 31u) & 1u) == 0u;
			#if LAMP_COUNTING
			if (!empty) {
				walkWhy = (terrain.word[word] >> (bit & 31u) & 1u) != 0u ? 2u : 3u;
				walkStop = cell;
			}
			#endif
			return empty;
		}

		// How far along a stretch from `begin` to `end` (places from the window's first block) nothing a ray could meet can
		// lie, as a share of the stretch: 1 or more where every block it passes through is empty (blockEmpty: the whole
		// stretch is clear), else where it comes into the first block that cannot be said to be empty (0 where that cannot
		// be said of where it begins). The blocks are visited in the order the stretch passes into them (Amanatides and Woo's
		// walk); and where a float cannot be trusted to say which side of a block's side the stretch is on (within TIE of it:
		// where it begins or ends, or where it leaves a block near two or three of its sides at once and the order it crosses
		// them in is in doubt), the blocks it might be in instead are asked too. (It said only whether the whole was clear;
		// where it was not, the query was asked from the sphere's edge, through blocks already found empty: open item RT28.)
		float clearUntil(vec3 begin, vec3 end) {
			int at = keptFrameAt();
			ivec3 centre = kept[at].window.xyz;
			KeptWords terrain = KeptWords(kept[at].maps.zw), shapes = KeptWords(kept[at].grids.xy);
			vec3 span = end - begin;
			float stretch = length(span);
			// (nothing kept of an earlier stretch's walk, blockEmpty; nor anything at all by the switch to compare)
			walkSection = ivec3(-0x40000000);
			#if LAMP_COUNTING
			walkWhy = 0u;
			#endif
			walkUnkept = (kept[at].feedback.z & FLAG_WALK_UNKEPT) != 0u;
			ivec3 cell = ivec3(floor(begin)), last = ivec3(floor(end));
			ivec3 step = ivec3(sign(span));
			vec3 next, delta;
			for (int k = 0; k < 3; k++) {
				ivec3 across = ivec3(0);
				across[k] = 1;
				float b = begin[k] - float(cell[k]), e = end[k] - float(last[k]);
				if (b < TIE && !blockEmpty(cell - across, at, centre, terrain, shapes) || b > 1.0 - TIE && !blockEmpty(cell + across, at, centre, terrain, shapes))
					return 0.0;
				if (e < TIE && !blockEmpty(last - across, at, centre, terrain, shapes) || e > 1.0 - TIE && !blockEmpty(last + across, at, centre, terrain, shapes))
					return 0.0;
				if (step[k] == 0) {
					// (never crossed: the stretch runs from 0 to 1)
					next[k] = 2.0;
					delta[k] = 2.0;
				} else {
					next[k] = (float(cell[k] + (step[k] > 0 ? 1 : 0)) - begin[k]) / span[k];
					delta[k] = abs(1.0 / span[k]);
				}
			}
			if (!blockEmpty(cell, at, centre, terrain, shapes))
				return 0.0;
			for (int guard = 0; guard < 96; guard++) {
				if (all(equal(cell, last)))
					return 2.0;
				int k = next.x <= next.y && next.x <= next.z ? 0 : next.y <= next.z ? 1 : 2;
				if (next[k] > 1.0)
					return 2.0;
				float crossing = next[k];
				ivec3 tied = ivec3(0);
				for (int j = 0; j < 3; j++)
					if (j != k && step[j] != 0 && (next[j] - next[k]) * stretch < TIE) {
						tied[j] = step[j];
						ivec3 instead = cell;
						instead[j] += step[j];
						if (!blockEmpty(instead, at, centre, terrain, shapes))
							return crossing;
					}
				if (tied != ivec3(0) && tied.x * tied.x + tied.y * tied.y + tied.z * tied.z == 2 && !blockEmpty(cell + tied, at, centre, terrain, shapes))
					return crossing;
				cell[k] += step[k];
				next[k] += delta[k];
				if (!blockEmpty(cell, at, centre, terrain, shapes))
					return crossing;
			}
			#if LAMP_COUNTING
			walkWhy = 4u;
			#endif
			return 0.0;
		}

		#if LAMP_COUNTING
		// Why a lamp's ray is asked by a query: where its walk stopped (walkWhy, walkStop), and how far that block is from the
		// lamp's middle and from the pixel's end (places from the window's first block).
		void countWalkWhy(vec3 lamp, vec3 end) {
			if (walkWhy == 1u || walkWhy == 0u) {
				count(WHY_UNKNOWN);
				return;
			}
			if (walkWhy == 4u) {
				count(WHY_STEPS);
				return;
			}
			vec3 middle = vec3(walkStop) + 0.5;
			uint where = distance(middle, lamp) <= 1.5 ? 0u : distance(middle, end) <= 1.5 ? 2u : 1u;
			count((walkWhy == 2u ? WHY_TERRAIN_AT_LAMP : WHY_SHAPES_AT_LAMP) + where);
		}
		#endif

		// What a lamp's volume says of a pixel (LampKeeping's VOLUME_SOURCE, made this frame): 3 where nothing at all stands
		// between any place in the pixel's block and the lamp, its fitting included (the lamp's light reaches the pixel, with
		// no ray and no picture read); 2 where the fitting stops every ray toward the block (stopped, likewise); 1 where nothing
		// stands in the way beyond the lamp's sphere (only the fitting's picture is to be read); 0 where it cannot say (no volume, the pixel's block not clear, or the end of its ray within END_MARGIN of
		// its block's side). The end is worked out from the lamp's middle, not from the place on its ball the ray is sent
		// from: at most 0.003 off where the volume answers, which the margin covers. One number read, by neighbouring pixels
		// mostly the same one.
		#if LAMP_VOLUMES
		uint volumeAnswer(int i, vec3 place, vec3 centre) {
			int at = keptFrameAt();
			#if LAMP_COUNTING
			volumeWhy = WHY_NO_VOLUME;
			#endif
			if (kept[at].window.w == 0 || i >= KEPT_LAMPS || (KeptWords(kept[at].grids.zw).word[uint(TRUST + i)] & TRUST_VOLUME) == 0u)
				return 0u;
			#if LAMP_COUNTING
			volumeWhy = WHY_VOLUME_EDGE;
			#endif
			vec3 end = place - normalize(place - centre) * 0.05 + vec3(kept[at].offset.xyz) + farFrames[at].within.xyz;
			vec3 within = end - floor(end);
			if (any(lessThan(within, vec3(END_MARGIN))) || any(greaterThan(within, vec3(1.0 - END_MARGIN))))
				return 0u;
			ivec3 cell = ivec3(floor(end)) - (ivec3(floor(kept[at].lampAt[i].xyz)) - VOLUME_HALF);
			if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, ivec3(VOLUME_SIDE))))
				return 0u;
			#if LAMP_COUNTING
			volumeWhy = WHY_VOLUME_NOT_CLEAR;
			#endif
			uint n = uint((cell.z * VOLUME_SIDE + cell.y) * VOLUME_SIDE + cell.x);
			return KeptWords(kept[at].volumes.xy).word[kept[at].lamp[i].slot * uint(VOLUME_WORDS) + (n >> 4)] >> ((n & 15u) * 2u) & 3u;
		}

		// A lamp's ray where its volume says nothing stands in the way beyond its sphere (volumeAnswer's 1): its fitting's
		// picture alone, read as keptAnswer reads it, with the same grains: 1 stopped, 0 reaches, -1 where the picture is not to
		// be believed (glass near the lamp that way, or not believed this frame), to be sent as it always was. No place on the
		// ball is chosen and no ray formed: the picture holds the share over the whole ball, and the volume says so only of
		// blocks far enough off (FULL_FROM) that the ray always has a stretch beyond the sphere.
		int keptPicture(int i, vec3 centre, vec3 place, float turn) {
			int at = keptFrameAt();
			if ((KeptWords(kept[at].grids.zw).word[uint(TRUST + i)] & (TRUST_PICTURE | TRUST_MOVERS)) != TRUST_PICTURE)
				return -1;
			vec3 toPixel = place - centre;
			float away = length(toPixel);
			vec2 jitter = vec2(hash(place * 61.0 + float(i) + 2.0 + turn), hash(place * 47.0 + float(i) + 9.0 + turn)) * 2.0 - 1.0;
			float stops = nearStops(kept[at].lamp[i].slot, toPixel / away, away, jitter);
			if (stops < 0.0)
				return -1;
			return hash(place * 83.0 + float(i) + 5.0 + turn) < stops ? 1 : 0;
		}
		#endif

		// A lamp's ray answered from what is kept: 1 stopped, 0 reaches, and -1 where it is to be sent whole as it always was
		// (no picture kept for the lamp, or not one to be believed: made before what is near the lamp changed, or glass near
		// it that way; or the surface within the lamp's sphere). The arguments are the lamps' loop's own: light i's middle, the
		// ray's place on the ball and way, how far it goes, and the pixel's place and the frame, for the grain. (The grain that
		// draws the answer within the sphere is a hash of its own, apart from the one that chose the ray's place on the ball.
		// Whether the ray counts as thrown down is not asked here: it matters only within the sphere, where the picture has it
		// folded in, as the lamps' loop draws it.)
		int keptAnswer(int i, vec3 centre, vec3 from, vec3 along, float reach, vec3 place, float turn, bool faint) {
			int at = keptFrameAt();
			KEPT_HOW(HOW_WHOLE);
			if (kept[at].window.w == 0 || i >= KEPT_LAMPS)
				return -1;
			// (whether the picture is to be believed this frame: the CPU said it may be read, and what lies near the lamp, the
			// shapes and the terrain, is what lay there when it was begun; the comparison put that in one word, open item RT28)
			KeptWords hashes = KeptWords(kept[at].grids.zw);
			uint trust = hashes.word[uint(TRUST + i)];
			if ((trust & TRUST_PICTURE) == 0u)
				return -1;
			uint slot = kept[at].lamp[i].slot;
			float near = nearEnd(from, along, centre);
			if (reach <= near + 0.05)
				return -1;
			// (by the way from the lamp's middle to the pixel: the picture's rays from all over the ball, to a pixel that way)
			vec3 toPixel = place - centre;
			float away = length(toPixel);
			vec2 jitter = vec2(hash(place * 61.0 + float(i) + 2.0 + turn), hash(place * 47.0 + float(i) + 9.0 + turn)) * 2.0 - 1.0;
			#if (LAMP_MEASURE & 1) == 0
			float stops = nearStops(slot, toPixel / away, away, jitter);
			if (stops < 0.0)
				return -1;
			KEPT_HOW(HOW_PICTURE);
			if (hash(place * 83.0 + float(i) + 5.0 + turn) < stops)
				return 1;
			#endif
			// (A creature within the sphere this frame, which the picture was made without, or for a lamp apart any shape: the ray
			// within the sphere asks them alone, by the lamps' loop's rules. Thrown down, nothing but the terrain counts in the lamp's own block,
			// so only from where the ray leaves it; any other ray, all the way from the lamp. The same grain says which.)
			vec3 shift = vec3(kept[at].offset.xyz) + farFrames[at].within.xyz;
			if ((trust & TRUST_MOVERS) != 0u) {
				bool down = -along.y >= 0.15 + 0.35 * hash(place * 29.0 + float(i) + 11.0 + turn);
				float begin = down ? min(0.49 / max(abs(along.x), max(abs(along.y), abs(along.z))), near) : 0.0;
				// (only a ray that comes near the box round them, MOVER_BOX, a hundredth wider each way, the stretch within the
				// sphere as a slab test)
				uint box = uint(MOVER_BOX + i * 3), most = box + uint(3 * KEPT_LAMPS);
				vec3 low = uintBitsToFloat(uvec3(hashes.word[box], hashes.word[box + 1u], hashes.word[box + 2u])) - 0.01 - from - shift;
				vec3 high = uintBitsToFloat(uvec3(hashes.word[most], hashes.word[most + 1u], hashes.word[most + 2u])) + 0.01 - from - shift;
				vec3 inverse = 1.0 / along;
				vec3 one = low * inverse, other = high * inverse;
				vec3 nearer = min(one, other), further = max(one, other);
				float enters = max(max(nearer.x, nearer.y), max(nearer.z, begin)), leaves = min(min(further.x, further.y), min(further.z, near));
				if (enters <= leaves) {
					queryFrom = begin;
					bool met = blocked(from, along, near, true, false, (kept[at].lamp[i].ready & ENTRY_APART) != 0u ? MASK_SHAPES : MASK_ENTITIES);
					queryFrom = 0.0;
					if (met)
						return 1;
				}
			}
			KEPT_HOW(HOW_WALK);
			#if LAMP_WALK
			float until = clearUntil(from + along * near + shift, from + along * reach + shift);
			if (until >= 1.0)
				return 0;
			#else
			// (no walk, as by default since the fourth round: every ray the picture did not stop asked from the sphere; but for a
			// faint lamp, which is not asked and is taken as stopped where the walk cannot prove it clear, by the setting)
			float until = 0.0;
			if (faint) {
				until = clearUntil(from + along * near + shift, from + along * reach + shift);
				if (until >= 1.0)
					return 0;
			}
			#endif
			// (A lamp too faint at this pixel to matter, by the setting (tracedFaintLamps; off by default), whose way the walk
			// could not prove clear: taken as stopped, not asked. Its light is lost only where something lies near its way
			// without standing in it, and never leaks into a shadow.)
			if (faint)
				return 1;
			// (Beyond the sphere every face counts, a quad with holes by what its texture says there, as for any lamp's ray
			// beyond the lamp's own block. Asked from where the walk came into the first block it could not say was empty, a
			// hundredth of a block before: nothing can be met in the blocks before it. By the switch to compare, from the
			// sphere's edge, as RT27 asked it.)
			KEPT_HOW(HOW_QUERY);
			#if (LAMP_MEASURE & 2) != 0
			return 0;
			#endif
			#if LAMP_COUNTING && LAMP_WALK
			countWalkWhy(centre + shift, from + along * reach + shift);
			#endif
			queryFrom = (kept[at].feedback.z & FLAG_FROM_SPHERE) != 0u ? near : near + max(until * (reach - near) - 0.01, 0.0);
			#if (LAMP_MEASURE & 8) != 0
			// (measuring: every face taken as solid, none asked of the shader, to weigh what asking quads with holes costs)
			rayQueryEXT measured;
			rayQueryInitializeEXT(measured, world, gl_RayFlagsTerminateOnFirstHitEXT | gl_RayFlagsOpaqueEXT | gl_RayFlagsCullBackFacingTrianglesEXT, MASK_ALL,
				from, queryFrom, along, reach);
			rayQueryProceedEXT(measured);
			bool stopped = rayQueryGetIntersectionTypeEXT(measured, true) != gl_RayQueryCommittedIntersectionNoneEXT;
			#else
			bool stopped = blocked(from, along, reach, true, false, MASK_ALL);
			#endif
			queryFrom = 0.0;
			return stopped ? 1 : 0;
		}

		float radicalInverse(int k, int base) {
			float inverse = 1.0 / float(base), result = 0.0, scale = inverse;
			while (k > 0) {
				result += float(k % base) * scale;
				k /= base;
				scale *= inverse;
			}
			return result;
		}

		// One texel of a face of a lamp's picture (MODE_NEAR: texel x across the face, y down it; which face in
		// frame.towardsSun.x; the lamp's middle in frame.sunLight.xyz, relative to the camera; its picture's number in
		// frame.bases.y, the light's number in frame.bases.z). A picture is made a face a frame or so, and read once all six
		// are made. From NEAR_SAMPLES places on the little ball (spread evenly, as Hammersley's points are, shifted by a
		// grain of the texel's own), rays to where they leave the sphere: the texel's way from each place (side by side, as to a
		// pixel far off), and from each place towards the point NEAR_MEET out the texel's way (meeting there, as to the nearest
		// pixel). Each is asked by the rule for a ray thrown down and by the rule for one not, and counted by the chance the
		// lamps' loop gives it of counting as thrown down, its slope against a grain of 0.15 to 0.5 (only the rule it surely
		// is, where its slope says: most ways need one). The shares of them stopped, of NEAR_WHOLE: side by side in the low
		// sixteen bits, meeting in the high.
		void makeNear(ivec2 texel) {
			if (texel.x >= NEAR_SIZE || texel.y >= NEAR_SIZE)
				return;
			int face = int(frame.towardsSun.x + 0.5), axis = face / 2;
			vec2 across = (vec2(texel) + 0.5) / float(NEAR_SIZE) * 2.0 - 1.0;
			vec3 way = vec3(0.0);
			way[axis] = (face & 1) == 0 ? 1.0 : -1.0;
			way[(axis + 1) % 3] = across.x;
			way[(axis + 2) % 3] = across.y;
			way = normalize(way);
			vec3 centre = frame.sunLight.xyz;
			// (without the creatures, which are asked of apart where one comes near the lamp, keptAnswer; for a lamp apart, without
			// any shape; with them all by the switch)
			uint mask = (kept[keptFrameAt()].feedback.z & FLAG_MOVERS_IN) != 0u ? MASK_ALL
				: (kept[keptFrameAt()].lamp[frame.bases.z].ready & ENTRY_APART) != 0u ? MASK_TERRAIN : MASK_NOT_ENTITIES;
			vec3 shift = vec3(hash(vec3(texel, face + 1) * 1.37), hash(vec3(texel, face + 7) * 2.11), hash(vec3(texel, face + 13) * 3.07));
			vec2 stopped = vec2(0.0);
			bool glass = false;
			for (int k = 0; k < NEAR_SAMPLES; k++) {
				vec3 spread = fract(vec3((float(k) + 0.5) / float(NEAR_SAMPLES), radicalInverse(k, 2), radicalInverse(k, 3)) + shift);
				vec3 from = centre + (spread - 0.5) * 0.07;
				for (int meeting = 0; meeting < 2; meeting++) {
					vec3 going = meeting == 0 ? way : normalize(centre + way * NEAR_MEET - from);
					float reach = nearEnd(from, going, centre), clear = 0.49 / max(abs(going.x), max(abs(going.y), abs(going.z)));
					// (the lamps' loop: thrown down where -going.y is at least 0.15 + 0.35 x a grain of 0 to 1)
					float downChance = clamp((-going.y - 0.15) / 0.35, 0.0, 1.0);
					float stops = 0.0;
					if (downChance < 1.0) {
						tintSeen = vec3(1.0);
						glassMet = false;
						holesCountFrom = clear;
						if (blocked(from, going, reach, true, false, mask))
							stops += 1.0 - downChance;
						holesCountFrom = 0.0;
						glass = glass || glassMet;
					}
					if (downChance > 0.0) {
						glassMet = false;
						if (blockedThrownDown(from, going, reach, clear, mask))
							stops += downChance;
						glass = glass || glassMet;
					}
					stopped[meeting] += stops;
				}
			}
			uvec2 shares = uvec2(stopped * NEAR_WHOLE / float(NEAR_SAMPLES) + 0.5);
			uint word = glass ? 0xFFFFFFFFu : shares.x | shares.y << 16;
			int at = keptFrameAt();
			KeptWords maps = KeptWords(kept[at].maps.xy);
			maps.word[uint(frame.bases.y) * uint(NEAR_TEXELS) + uint((face * NEAR_SIZE + texel.y) * NEAR_SIZE + texel.x)] = word;
			// (a texel that stops anything, or is not to be believed, marks its bin of 8 by 8: the lamp's volume says "nothing of
			// the fitting stops a ray toward here" only of blocks whose texels all lie in bins with no mark, VOLUME_SOURCE)
			// (and one that does not stop every ray, both shares whole, its bin in the second mark: the volume says "the fitting
			// stops every ray toward here" only of blocks whose texels all lie in bins with no such mark)
			uint bin = uint(face * 256 + (texel.y >> 3) * 16 + (texel.x >> 3));
			uint binAt = uint(BINS) + uint(frame.bases.y) * uint(BIN_WORDS) + (bin >> 5);
			if (word != 0u)
				atomicOr(KeptWords(kept[at].grids.zw).word[binAt], 1u << (bin & 31u));
			if (word != (65534u | 65534u << 16))
				atomicOr(KeptWords(kept[at].grids.zw).word[binAt + uint(BIN_WORDS / 2)], 1u << (bin & 31u));
			// (and what lay near the lamp as its first face was made, the shapes and the terrain, which the comparison holds what
			// lies near it against each frame: shapes that move or terrain that changes while it is made leave it out of date,
			// and it is made again)
			if (face == 0 && texel.x == 0 && texel.y == 0) {
				KeptWords hashes = KeptWords(kept[at].grids.zw);
				hashes.word[uint(SHAPES_MADE + frame.bases.y)] = hashes.word[uint(frame.bases.z)];
				hashes.word[uint(TERRAIN_MADE + frame.bases.y)] = hashes.word[uint(TERRAIN_NOW + frame.bases.y)];
			}
		}

		""");

	/**
	 * The keeping shader: the grids' bits and the shapes' hashes, by jobs the CPU lists ({@link #putJob}), one group of 64
	 * a job. A job clears a section's bits; marks the blocks a run of quads touches (the terrain's packed vertices, or the
	 * shapes' bare corners), each quad's corners taken to blocks from the window's first block by the job's three rows, and
	 * adds each quad's hash to every light whose sphere it comes near; or, last, finds each light whose picture was made
	 * with other shapes near it than lie there now, for the CPU to make it again.
	 */
	static final String KEEPING_SOURCE = numbered("""
		#version 460
		#extension GL_EXT_buffer_reference : require
		#extension GL_EXT_buffer_reference_uvec2 : require
		layout(local_size_x = 64) in;

		const int WINDOW = %WINDOW%, SECTION_WORDS = %SECTION_WORDS%, WRAP = %WRAP%, KEPT_LAMPS = %LAMPS%;
		const uint JOB_CLEAR = %JOB_CLEAR%u, JOB_PACKED = %JOB_PACKED%u, JOB_CORNERS = %JOB_CORNERS%u, JOB_COMPARE = %JOB_COMPARE%u, JOB_TERRAIN = %JOB_TERRAIN%u;
		const float EDGE = %EDGE%, PACKING = %PACKING%;
		const int SHAPES_MADE = %SHAPES_MADE%, TERRAIN_NOW = %TERRAIN_NOW%, TERRAIN_MADE = %TERRAIN_MADE%, TRUST = %TRUST%;
		const int TOLD_DISTRUST = %TOLD_DISTRUST%;
		const uint FLAG_SHAPES_BY_BOX = %FLAG_SHAPES_BY_BOX%u;
		const uint STALE_SHAPES = %STALE_SHAPES%u, STALE_TERRAIN = %STALE_TERRAIN%u;
		const uint FLAG_WHY = %FLAG_WHY%u, SHAPE_BLOCKS = %SHAPE_BLOCKS%u, SHAPE_LARGEST = %SHAPE_LARGEST%u, SHAPE_QUADS = %SHAPE_QUADS%u;
		const uint FLAG_VOLUMES = %FLAG_VOLUMES%u, STALE_REACH = %STALE_REACH%u, TRUST_PICTURE = %TRUST_PICTURE%u, TRUST_VOLUME = %TRUST_VOLUME%u;
		const int REACH_NOW = %REACH_NOW%, REACH_MADE = %REACH_MADE%, VOLUME_HALF = %VOLUME_HALF%;
		const int MOVERS = %MOVERS%, MOVER_BOX = %MOVER_BOX%;
		const uint FLAG_MOVERS_IN = %FLAG_MOVERS_IN%u, TRUST_MOVERS = %TRUST_MOVERS%u, ENTRY_READY = %ENTRY_READY%u, ENTRY_APART = %ENTRY_APART%u;
		// While volumes are kept (FLAG_VOLUMES): this group's sum of its shapes' quads' hashes within each light's volume, added
		// into REACH_NOW once its quads are done (one addition a light a group, not one a quad).
		shared uint groupReach[KEPT_LAMPS];
		// Where asked for (FLAG_WHY): this group's count of the blocks its shapes' quads marked, the largest box one marked,
		// and the quads (for the report: whether the shapes' grid is full of a few huge quads, or of the lamps' own heads).
		shared uint groupBlocks, groupLargest, groupQuads;

		layout(buffer_reference, std430, buffer_reference_align = 4) buffer KeptWords {
			uint word[];
		};
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer KeptFloats {
			float value[];
		};
		// One job: head (what it is, its first quad, how many, whether its quads are hashed into the lights near them: 1, or 2
		// for the creatures', which are told apart, MOVERS);
		// where (its vertices' address, the grid's); the least and most block it may mark, from the window's first block
		// (and in low.w the place a clear is of); and three rows taking a vertex as it is kept to blocks from there.
		struct Job {
			uvec4 head;
			uvec4 where;
			ivec4 low;
			ivec4 high;
			vec4 rows[3];
		};
		layout(buffer_reference, std430, buffer_reference_align = 16) readonly buffer KeptJobs {
			Job job[];
		};
		struct KeptLamp {
			uint slot;
			uint ready;
			uint why;
			uint volume;
		};
		struct KeptFrame {
			uvec4 maps;
			uvec4 grids;
			ivec4 window;
			ivec4 offset;
			uvec4 feedback;
			uvec4 volumes;
			KeptLamp lamp[KEPT_LAMPS];
			vec4 lampAt[KEPT_LAMPS];
			uint state[%STATES%];
		};
		layout(set = 0, binding = 11, std430) readonly buffer KeptFrames {
			KeptFrame kept[];
		};
		layout(push_constant) uniform Work {
			uvec2 jobs;
			uint first;
			uint frameAt;
		} work;

		// Sets a block's bit in a grid, where the block is in the window.
		void markBlock(KeptWords grid, ivec3 cell, ivec3 centre) {
			ivec3 inWindow = cell >> 4;
			if (any(lessThan(inWindow, ivec3(0))) || any(greaterThanEqual(inWindow, ivec3(WINDOW))))
				return;
			uvec3 wrapped = uvec3(centre - WINDOW / 2 + inWindow + WINDOW * WRAP) % uint(WINDOW);
			uint place = (wrapped.x * uint(WINDOW) + wrapped.y) * uint(WINDOW) + wrapped.z;
			ivec3 local = cell & 15;
			uint bit = uint((local.y * 16 + local.z) * 16 + local.x);
			atomicOr(grid.word[place * uint(SECTION_WORDS) + (bit >> 5)], 1u << (bit & 31u));
		}

		// Corner k of quad q, in blocks from the window's first block.
		vec3 cornerOf(Job one, uint q, uint k) {
			vec4 kept;
			if (one.head.x == JOB_PACKED || one.head.x == JOB_TERRAIN) {
				// (mesh.TerrainVertex: seven words; x and y, then z and the material, sixteen bits each)
				KeptWords vertices = KeptWords(one.where.xy);
				uint at = (q * 4u + k) * 7u;
				uint xy = vertices.word[at], zm = vertices.word[at + 1u];
				kept = vec4(float(xy & 0xFFFFu) / 65535.0, float(xy >> 16) / 65535.0, float(zm & 0xFFFFu) / 65535.0, 1.0);
			} else {
				KeptFloats corners = KeptFloats(one.where.xy);
				uint at = (q * 4u + k) * 3u;
				kept = vec4(corners.value[at], corners.value[at + 1u], corners.value[at + 2u], 1.0);
			}
			return vec3(dot(one.rows[0], kept), dot(one.rows[1], kept), dot(one.rows[2], kept));
		}

		uint mixed(uint x) {
			x ^= x >> 16;
			x *= 0x7feb352du;
			x ^= x >> 15;
			x *= 0x846ca68bu;
			x ^= x >> 16;
			return x;
		}

		// A quad's hash for a lamp, from its corners measured from the lamp, to a 64th of a block. (From the lamp, which does
		// not move: measured from the window's first block, every lamp's hashes changed as the camera went into another
		// section, and every picture with a shape near it was out of date every sixteen blocks. To a 64th: a model's corners
		// are at sixteenths, and a lamp at a block's middle, so the corners measured from it are whole numbers of 64ths, as far
		// from where they would round otherwise as can be, whatever the floats' last places.)
		uint quadHash(vec3 c0, vec3 c1, vec3 c2, vec3 c3, vec3 lamp) {
			uint h = 0x9e3779b9u;
			for (int k = 0; k < 4; k++) {
				vec3 c = (k == 0 ? c0 : k == 1 ? c1 : k == 2 ? c2 : c3) - lamp;
				ivec3 q = ivec3(floor(c * 64.0 + 0.5));
				h = mixed(h ^ uint(q.x));
				h = mixed(h ^ uint(q.y) * 0x85ebca6bu);
				h = mixed(h ^ uint(q.z) * 0xc2b2ae35u);
			}
			return h;
		}

		// Whether a box comes within `reach` of a point: the sphere a lamp's picture is made in, and what can lie in it. (A box
		// test, as it first was, counted quads up to 1.05 x the square root of three away in a corner, and a block entity whose
		// far part moved there, outside the sphere, had the lamp's picture made again for nothing.)
		bool nearPoint(vec3 low, vec3 high, vec3 point, float reach) {
			vec3 off = max(max(low - point, point - high), vec3(0.0));
			return dot(off, off) < reach * reach;
		}

		// A quad of the terrain's hash, for what lies near a lamp (JOB_TERRAIN): from the very words its corners are kept in
		// and the section they are kept relative to, not from places worked out with floats. A section built again with the
		// same blocks is the same words, and its hash is the same however far the camera has gone; a section built again
		// with only its light levels changed (a lamp lit or put out near by, which builds every section round it again) is
		// too, the light being in words of the vertex not taken. What a lamp's ray asks of a quad is where it is and, for a
		// quad with holes, where in the atlas it is read, what it is made of (the game's glass) and its flags (a fluid, a
		// thing's own light): those are taken, and its kind.
		uint terrainHash(KeptWords vertices, uint q, uint kind, ivec3 section) {
			uint h = mixed(0x9e3779b9u ^ uint(section.x) * 0x85ebca6bu ^ uint(section.y) * 0xc2b2ae35u ^ uint(section.z) * 0x27d4eb2fu ^ kind);
			for (uint k = 0u; k < 4u; k++) {
				uint at = (q * 4u + k) * 7u;
				h = mixed(h ^ vertices.word[at]);
				h = mixed(h ^ (vertices.word[at + 1u] & (kind == 1u ? 0xFFFFFFFFu : 0xFFFFu)) * 0x85ebca6bu);
				if (kind == 1u)
					h = mixed(h ^ vertices.word[at + 2u] * 0xc2b2ae35u);
			}
			if (kind == 1u)
				h = mixed(h ^ (vertices.word[q * 28u + 4u] >> 24));
			return h;
		}

		void markQuad(Job one, uint q, ivec3 centre, int lamps, uint at, KeptWords hashes) {
			vec3 c0 = cornerOf(one, q, 0u), c1 = cornerOf(one, q, 1u), c2 = cornerOf(one, q, 2u), c3 = cornerOf(one, q, 3u);
			// Every block its corners' box touches, the box a hair narrower each way than the corners (PACKING: a face meant to
			// end on a block's side, moved a hair over it by the terrain's packing, does not spill into the block beside it).
			// A face lying flat across one of the world's axes is marked in the block behind it alone, a hair off its plane the
			// way it does not face: a floor's top marks the floor's block, not the air over it, where rays to the floor end.
			// (The terrain's quads are wound outwards, as the game draws them: the cross of the first two edges points the way
			// the face faces.)
			vec3 low = min(min(c0, c1), min(c2, c3)), high = max(max(c0, c1), max(c2, c3)), middle = (low + high) * 0.5;
			vec3 lowAll = low, highAll = high;
			vec3 thick = high - low;
			low = min(low + PACKING, middle);
			high = max(high - PACKING, middle);
			vec3 normal = cross(c1 - c0, c2 - c0);
			float size = length(normal);
			if (size > 1.0e-10) {
				normal /= size;
				for (int a = 0; a < 3; a++)
					if (abs(normal[a]) > 0.9999 && thick[a] < 0.001) {
						float behind = middle[a] - sign(normal[a]) * EDGE;
						low[a] = behind;
						high[a] = behind;
					}
			}
			ivec3 from = max(ivec3(floor(low)), one.low.xyz), to = min(ivec3(floor(high)), one.high.xyz);
			if (one.head.w != 0u && (kept[at].feedback.z & FLAG_WHY) != 0u && all(lessThanEqual(from, to))) {
				ivec3 span = to - from + 1;
				atomicAdd(groupBlocks, uint(span.x * span.y * span.z));
				atomicMax(groupLargest, uint(max(span.x, max(span.y, span.z))));
				atomicAdd(groupQuads, 1u);
			}
			KeptWords grid = KeptWords(one.where.zw);
			for (int z = from.z; z <= to.z; z++)
				for (int y = from.y; y <= to.y; y++)
					for (int x = from.x; x <= to.x; x++)
						markBlock(grid, ivec3(x, y, z), centre);
			if (one.head.w == 0u)
				return;
			// (the lights whose sphere it comes into: its hash for each added to that light's; each light's place is where its
			// picture is known by, to a sixteenth of a block, and the sphere taken so much wider)
			// (by the switch to compare, in the box round the sphere and its margin, 1.05 each way, as RT27 hashed them)
			bool byBox = (kept[at].feedback.z & FLAG_SHAPES_BY_BOX) != 0u;
			bool volumes = (kept[at].feedback.z & FLAG_VOLUMES) != 0u;
			// (a creature's quad is not hashed: it says only that a creature is near, and the light's rays ask of it apart; nor,
			// for a lamp apart, any shape's)
			bool creature = one.head.w == 2u && (kept[at].feedback.z & FLAG_MOVERS_IN) == 0u;
			bool shape = one.head.x == JOB_CORNERS;
			for (int i = 0; i < lamps; i++) {
				vec4 lamp = kept[at].lampAt[i];
				if (lamp.w <= 0.0)
					continue;
				bool mover = creature || shape && (kept[at].lamp[i].ready & ENTRY_APART) != 0u;
				bool near = byBox ? all(lessThanEqual(lowAll, lamp.xyz + lamp.w + 0.03)) && all(greaterThanEqual(highAll, lamp.xyz - lamp.w - 0.03))
					: nearPoint(lowAll, highAll, lamp.xyz, lamp.w);
				// (within the light's volume, its cube of blocks: the hash the volume is held to)
				vec3 cube = floor(lamp.xyz) - float(VOLUME_HALF);
				bool inCube = volumes && all(lessThanEqual(lowAll, cube + float(2 * VOLUME_HALF + 1))) && all(greaterThanEqual(highAll, cube));
				if (near || inCube) {
					uint h = quadHash(c0, c1, c2, c3, lamp.xyz);
					if (near && mover) {
						atomicOr(hashes.word[uint(MOVERS) + i], 1u);
						// (and its box into theirs: places in the window are never less than nothing, and a float's bits that are not
						// less than nothing go up as it does)
						uint box = uint(MOVER_BOX + i * 3);
						for (int a = 0; a < 3; a++) {
							atomicMin(hashes.word[box + uint(a)], floatBitsToUint(max(lowAll[a], 0.0)));
							atomicMax(hashes.word[box + uint(3 * KEPT_LAMPS + a)], floatBitsToUint(max(highAll[a], 0.0)));
						}
					}
					else if (near)
						atomicAdd(hashes.word[i], h);
					if (inCube)
						atomicAdd(groupReach[i], h);
				}
			}
		}

		void main() {
			Job one = KeptJobs(work.jobs).job[work.first + gl_WorkGroupID.x];
			uint at = work.frameAt;
			uint kind = one.head.x;
			KeptWords hashes = KeptWords(kept[at].grids.zw);
			int lamps = kept[at].offset.w;
			if (kind == JOB_CLEAR) {
				KeptWords grid = KeptWords(one.where.zw);
				uint base = uint(one.low.w) * uint(SECTION_WORDS);
				for (uint k = gl_LocalInvocationID.x; k < uint(SECTION_WORDS); k += 64u)
					grid.word[base + k] = 0u;
				return;
			}
			if (kind == JOB_COMPARE) {
				// For each light: whether its picture is to be believed this frame (the CPU says it may be read, and what lies near
				// its lamp, the shapes and the terrain, is what lay there when it was begun), for the rays; and where it is out of
				// date, why, told to the CPU to make it again (by the picture) and to count (by the light).
				uint i = gl_LocalInvocationID.x;
				if (int(i) >= KEPT_LAMPS)
					return;
				uint slot = kept[at].lamp[i].slot, trusted = 0u;
				if (int(i) < lamps && slot != 0xFFFFFFFFu) {
					uint stale = (hashes.word[i] != hashes.word[uint(SHAPES_MADE) + slot] ? STALE_SHAPES : 0u)
						| (hashes.word[uint(TERRAIN_NOW) + slot] != hashes.word[uint(TERRAIN_MADE) + slot] ? STALE_TERRAIN : 0u);
					KeptWords told = KeptWords(one.where.xy);
					// (written, not added with an atomic: what the CPU is told may lie in memory over the bus, where atomics are not
					// to be relied on; two lights with one picture are at one place, and find the same)
					if (stale != 0u)
						told.word[slot] = stale;
					if ((kept[at].lamp[i].ready & ENTRY_READY) != 0u)
						told.word[uint(TOLD_DISTRUST) + i] = stale;
					trusted = (kept[at].lamp[i].ready & ENTRY_READY) != 0u && stale == 0u ? TRUST_PICTURE : 0u;
					// (and a creature near it, which its rays ask of apart)
					if (trusted != 0u && hashes.word[uint(MOVERS) + i] != 0u)
						trusted |= TRUST_MOVERS;
					// (and its volume, where one is held for it and was made with the shapes in its reach that lie there now)
					if (kept[at].lamp[i].volume != 0u) {
						if (hashes.word[uint(REACH_NOW) + i] != hashes.word[uint(REACH_MADE) + slot])
							told.word[slot] = stale | STALE_REACH;
						else if (trusted != 0u)
							trusted |= TRUST_VOLUME;
					}
				}
				hashes.word[uint(TRUST) + i] = trusted;
				return;
			}
			if (kind == JOB_TERRAIN) {
				// The terrain's quads near one lamp's picture, hashed into its word (TERRAIN_NOW: put back to nothing before these
				// jobs): one.head.w the picture, one.where.xy the section's vertices, one.where.z the first of its quads with holes
				// there, one.where.w 1 for its stained glass; one.low the section; one.high the lamp's place from the window's
				// first block and how far round it a quad counts, as floats.
				KeptWords vertices = KeptWords(one.where.xy);
				vec3 lamp = intBitsToFloat(one.high.xyz);
				float reach = intBitsToFloat(one.high.w);
				for (uint q = one.head.y + gl_LocalInvocationID.x; q < one.head.y + one.head.z; q += 64u) {
					vec3 c0 = cornerOf(one, q, 0u), c1 = cornerOf(one, q, 1u), c2 = cornerOf(one, q, 2u), c3 = cornerOf(one, q, 3u);
					if (!nearPoint(min(min(c0, c1), min(c2, c3)), max(max(c0, c1), max(c2, c3)), lamp, reach))
						continue;
					uint quadKind = one.where.w != 0u ? 2u : q >= one.where.z ? 1u : 0u;
					atomicAdd(hashes.word[uint(TERRAIN_NOW) + one.head.w], terrainHash(vertices, q, quadKind, one.low.xyz));
				}
				return;
			}
			ivec3 centre = kept[at].window.xyz;
			bool why = one.head.w != 0u && (kept[at].feedback.z & FLAG_WHY) != 0u;
			if (why && gl_LocalInvocationID.x == 0u) {
				groupBlocks = 0u;
				groupLargest = 0u;
				groupQuads = 0u;
			}
			groupReach[gl_LocalInvocationID.x] = 0u;
			memoryBarrierShared();
			barrier();
			for (uint q = one.head.y + gl_LocalInvocationID.x; q < one.head.y + one.head.z; q += 64u)
				markQuad(one, q, centre, lamps, at, hashes);
			memoryBarrierShared();
			barrier();
			if (groupReach[gl_LocalInvocationID.x] != 0u)
				atomicAdd(hashes.word[uint(REACH_NOW) + gl_LocalInvocationID.x], groupReach[gl_LocalInvocationID.x]);
			uvec2 counts = kept[at].volumes.zw;
			if (why && gl_LocalInvocationID.x == 0u && (counts.x | counts.y) != 0u) {
				atomicAdd(KeptWords(counts).word[SHAPE_BLOCKS], groupBlocks);
				atomicMax(KeptWords(counts).word[SHAPE_LARGEST], groupLargest);
				atomicAdd(KeptWords(counts).word[SHAPE_QUADS], groupQuads);
			}
		}
		""");

	/**
	 * The volumes shader (open item RT28, second round): one group of 256 a light, made every frame after the grids, the
	 * comparison and the pictures, before the rays. For each block of a cube of VOLUME_SIDE round the block the lamp is known
	 * in, whether nothing a ray could meet lies between any place in it and the lamp's sphere (the walk's own question,
	 * clearUntil, answered once for a block in place of once for every pixel and lamp), and whether besides nothing of the
	 * fitting stops a ray toward any place in it (the picture's bins). Worked out for each block by sweeping a box from it to
	 * the lamp (see the comments); blocks it cannot say are clear are 0, and pixels there walk or ask as before.
	 */
	static final String VOLUME_SOURCE = numbered("""
		#version 460
		#extension GL_EXT_buffer_reference : require
		#extension GL_EXT_buffer_reference_uvec2 : require
		layout(local_size_x = 256) in;

		const int WINDOW = %WINDOW%, SECTION_WORDS = %SECTION_WORDS%, WRAP = %WRAP%, KEPT_LAMPS = %LAMPS%;
		const int VOLUME_HALF = %VOLUME_HALF%, VOLUME_SIDE = %VOLUME_SIDE%, VOLUME_CELLS = %VOLUME_CELLS%, VOLUME_BIT_WORDS = %VOLUME_BIT_WORDS%,
			VOLUME_WORDS = %VOLUME_WORDS%;
		const int BINS = %BINS%, BIN_WORDS = %BIN_WORDS%, TRUST = %TRUST%, NEAR_SIZE = %NEAR_SIZE%, VOLUME_PARTS = %VOLUME_PARTS%;
		const float NEAR_REACH = %NEAR_REACH%, TIE = %TIE%, VOLUME_SLACK = %VOLUME_SLACK%, VOLUME_BALL = %VOLUME_BALL%, FULL_FROM = %FULL_FROM%,
			FITTING_SPREAD = %FITTING_SPREAD%, SWEEP_STEP = %SWEEP_STEP%;
		const uint FLAG_NO_FITTING_BIT = %FLAG_NO_FITTING_BIT%u, TRUST_PICTURE = %TRUST_PICTURE%u;
		const int REACH_NOW = %REACH_NOW%, REACH_MADE = %REACH_MADE%;

		layout(buffer_reference, std430, buffer_reference_align = 4) buffer KeptWords {
			uint word[];
		};
		struct KeptLamp {
			uint slot;
			uint ready;
			uint why;
			uint volume;
		};
		struct KeptFrame {
			uvec4 maps;
			uvec4 grids;
			ivec4 window;
			ivec4 offset;
			uvec4 feedback;
			uvec4 volumes;
			KeptLamp lamp[KEPT_LAMPS];
			vec4 lampAt[KEPT_LAMPS];
			uint state[%STATES%];
		};
		layout(set = 0, binding = 11, std430) readonly buffer KeptFrames {
			KeptFrame kept[];
		};
		layout(push_constant) uniform Work {
			uvec2 jobs;
			uint first;
			uint frameAt;
		} work;

		// A bit a block of the cube: whether it holds nothing a ray could meet (or lies wholly within the sphere). And the
		// light's picture's bins (makeNear's marks), read once.
		shared uint pictureBins[BIN_WORDS];
		shared uint clearBits[VOLUME_BIT_WORDS];

		// Whether a block (from the window's first block) holds nothing a ray could meet: the ray shader's blockEmpty.
		bool emptyBlock(ivec3 cell, uint at, ivec3 centre, KeptWords terrain, KeptWords shapes) {
			ivec3 inWindow = cell >> 4;
			if (any(lessThan(inWindow, ivec3(1))) || any(greaterThan(inWindow, ivec3(WINDOW - 2))))
				return false;
			uvec3 wrapped = uvec3(centre - WINDOW / 2 + inWindow + WINDOW * WRAP) % uint(WINDOW);
			uint place = (wrapped.x * uint(WINDOW) + wrapped.y) * uint(WINDOW) + wrapped.z;
			if (kept[at].state[place] == 0u)
				return false;
			ivec3 local = cell & 15;
			uint bit = uint((local.y * 16 + local.z) * 16 + local.x), word = place * uint(SECTION_WORDS) + (bit >> 5);
			return ((terrain.word[word] | shapes.word[word]) >> (bit & 31u) & 1u) == 0u;
		}

		float nearestTo(vec3 low, vec3 high, vec3 p) {
			return length(max(max(low - p, p - high), vec3(0.0)));
		}

		float farthestFrom(vec3 low, vec3 high, vec3 p) {
			return length(max(abs(low - p), abs(high - p)));
		}

		ivec3 cellOf(uint n) {
			return ivec3(int(n % uint(VOLUME_SIDE)), int(n / uint(VOLUME_SIDE) % uint(VOLUME_SIDE)), int(n / uint(VOLUME_SIDE * VOLUME_SIDE)));
		}

		bool mayBeClear(uint n) {
			return (clearBits[n >> 5] >> (n & 31u) & 1u) != 0u;
		}

		// A block wholly within the sphere (taken VOLUME_SLACK narrower, and a hundredth more): no stretch comes near it, every
		// one beginning on the sphere and going out (the lamp's own block, for a lamp at a block's middle: its corners 0.87
		// from the middle, the sphere 0.95).
		bool within(vec3 low, vec3 high, vec3 c) {
			return farthestFrom(low, high, c) <= NEAR_REACH - VOLUME_SLACK - 0.01;
		}

		// Whether every texel nearStops may read for a way from the lamp into a box (taken FITTING_SPREAD wider: a texel off
		// each way for its grain, and the next for its blending) lies in a bin unmarked in one of the picture's marks (from
		// mark: 0, no texel of it stops anything; BIN_WORDS / 2, every texel of it stops every ray). The box's corners all on one face (the ways whose largest part is along one
		// axis, one way, are a convex cone: the box between its corners is in it too, and seen on the face, within the corners'
		// rectangle); a box seen across a face's edge is not said to be open. (The light's picture's bins are in pictureBins.)
		bool fittingAll(vec3 low, vec3 high, vec3 c, int mark) {
			int face = -1;
			vec2 least = vec2(1.0e9), most = vec2(-1.0e9);
			for (int k = 0; k < 8; k++) {
				vec3 w = vec3((k & 1) != 0 ? high.x : low.x, (k & 2) != 0 ? high.y : low.y, (k & 4) != 0 ? high.z : low.z) - c;
				vec3 size = abs(w);
				int axis = size.x >= size.y && size.x >= size.z ? 0 : size.y >= size.z ? 1 : 2;
				int f = axis * 2 + (w[axis] >= 0.0 ? 0 : 1);
				if (size[axis] <= 0.0 || face >= 0 && f != face)
					return false;
				face = f;
				vec2 across = vec2(w[(axis + 1) % 3], w[(axis + 2) % 3]) / size[axis];
				vec2 at = (across * 0.5 + 0.5) * float(NEAR_SIZE) - 0.5;
				least = min(least, at);
				most = max(most, at);
			}
			ivec2 first = clamp(ivec2(floor(least)) - 1, ivec2(0), ivec2(NEAR_SIZE - 1)), last = clamp(ivec2(floor(most)) + 2, ivec2(0), ivec2(NEAR_SIZE - 1));
			ivec2 binFirst = first >> 3, binLast = last >> 3;
			for (int by = binFirst.y; by <= binLast.y; by++)
				for (int bx = binFirst.x; bx <= binLast.x; bx++) {
					uint bin = uint(face * 256 + by * 16 + bx);
					if ((pictureBins[uint(mark) + (bin >> 5)] >> (bin & 31u) & 1u) != 0u)
						return false;
				}
			return true;
		}

		void main() {
			uint i = work.first, part = gl_WorkGroupID.y, at = work.frameAt, t = gl_LocalInvocationIndex;
			uint slot = kept[at].lamp[i].slot;
			if (int(i) >= kept[at].offset.w || slot == 0xFFFFFFFFu)
				return;
			vec3 c = kept[at].lampAt[i].xyz;
			ivec3 base = ivec3(floor(c)) - VOLUME_HALF, centre = kept[at].window.xyz;
			KeptWords terrain = KeptWords(kept[at].maps.zw), shapes = KeptWords(kept[at].grids.xy), words = KeptWords(kept[at].grids.zw);
			float inner = NEAR_REACH - VOLUME_SLACK;
			for (uint w = t; w < uint(VOLUME_BIT_WORDS); w += 256u)
				clearBits[w] = 0u;
			memoryBarrierShared();
			barrier();
			// The cube's blocks that hold nothing a ray could meet, a bit each: those the grids say are empty, and those wholly
			// within the sphere, which no stretch comes near.
			for (uint n = t; n < uint(VOLUME_CELLS); n += 256u) {
				ivec3 cell = base + cellOf(n);
				vec3 low = vec3(cell);
				if (within(low, low + 1.0, c) || emptyBlock(cell, at, centre, terrain, shapes))
					atomicOr(clearBits[n >> 5], 1u << (n & 31u));
			}
			memoryBarrierShared();
			barrier();
			// Then for each block, whether every stretch from a place in it toward the lamp comes within TIE of empty blocks
			// alone. A stretch goes from its end (a place in the block, at least 0.001 from its sides: volumeAnswer's margin less
			// how far the end may be from where it is worked out) toward the point on the little ball its ray was sent from, and
			// stops where it meets the sphere. Every such stretch at a share t of the way lies in a box: its middle between the
			// block's middle and the lamp's known place, t of the way, its half width between the block's (0.499) and the ball's
			// (VOLUME_BALL), t of the way, each axis apart. So the stretches all lie within the boxes from t 0 to 1; between two of
			// them SWEEP_STEP apart along the longest axis, within the box round both (their middles and half widths go evenly
			// with t). Every block such a box comes within TIE of is to be empty, but those wholly within the sphere; and from
			// the box wholly within the sphere (taken VOLUME_SLACK narrower) on, there is nothing more to ask. This is the walk's
			// question (clearUntil: every block it visits lies within TIE of its stretch) asked once for a block, for every
			// stretch from it at once, in place of once for every pixel and lamp. (Worked out first, as it was proposed, by
			// asking of each block that its neighbours toward the lamp be clear: any stretch from a block may pass through every
			// block of the box between it and the lamp that way, and a lamp's post beside it left nothing clear in the model street.)
			bool fitting = (words.word[uint(TRUST) + i] & TRUST_PICTURE) != 0u && (kept[at].feedback.z & FLAG_NO_FITTING_BIT) == 0u;
			// (the shapes within its reach as it is made: it is read only while they are what lies there)
			if (part == 0u && t == 0u)
				words.word[uint(REACH_MADE) + slot] = words.word[uint(REACH_NOW) + i];
			if (t < uint(BIN_WORDS))
				pictureBins[t] = fitting ? words.word[uint(BINS) + slot * uint(BIN_WORDS) + t] : 0xFFFFFFFFu;
			memoryBarrierShared();
			barrier();
			KeptWords written = KeptWords(kept[at].volumes.xy);
			uint partWords = (uint(VOLUME_WORDS) + uint(VOLUME_PARTS) - 1u) / uint(VOLUME_PARTS);
			for (uint w = part * partWords + t; w < min((part + 1u) * partWords, uint(VOLUME_WORDS)); w += 256u) {
				uint word = 0u;
				for (uint k = 0u; k < 16u; k++) {
					uint n = w * 16u + k;
					if (n >= uint(VOLUME_CELLS))
						continue;
					ivec3 v = cellOf(n);
					vec3 low = vec3(base + v), high = low + 1.0;
					if (within(low, high, c) || nearestTo(low, high, c) >= float(VOLUME_HALF))
						continue;
					vec3 middle = low + 0.5, span = c - middle;
					int steps = max(int(ceil(max(abs(span.x), max(abs(span.y), abs(span.z))) / SWEEP_STEP)), 1);
					bool clear = mayBeClear(n);
					vec3 boxLow = middle - 0.499, boxHigh = middle + 0.499;
					for (int s = 1; s <= steps && clear; s++) {
						float along = float(s) / float(steps), halfWide = mix(0.499, VOLUME_BALL, along);
						vec3 nextLow = middle + span * along - halfWide, nextHigh = middle + span * along + halfWide;
						vec3 hullLow = min(boxLow, nextLow) - TIE, hullHigh = max(boxHigh, nextHigh) + TIE;
						boxLow = nextLow;
						boxHigh = nextHigh;
						if (farthestFrom(hullLow, hullHigh, c) <= inner)
							break;
						ivec3 first = ivec3(floor(hullLow)) - base, last = ivec3(floor(hullHigh)) - base;
						if (any(lessThan(first, ivec3(0))) || any(greaterThanEqual(last, ivec3(VOLUME_SIDE)))) {
							clear = false;
							break;
						}
						// (a block the box meets only within the sphere is passed by: no stretch goes in there)
						for (int z = first.z; z <= last.z && clear; z++)
							for (int y = first.y; y <= last.y && clear; y++)
								for (int x = first.x; x <= last.x && clear; x++) {
									vec3 blockLow = vec3(base + ivec3(x, y, z));
									clear = mayBeClear(uint((z * VOLUME_SIDE + y) * VOLUME_SIDE + x))
										|| farthestFrom(max(blockLow, hullLow), min(blockLow + 1.0, hullHigh), c) <= inner;
								}
					}
							// (The two bits, only for a block far enough from the lamp that a pixel in it has a stretch beyond the sphere:
					// 3, nothing in the way and nothing of the fitting, where the picture is believed this frame and the block's
					// texels are all open; 2, the fitting stops every ray toward the block, its texels all shut (whatever lies
					// beyond); 1, nothing in the way beyond the sphere; 0, none of those.)
					bool far = nearestTo(low, high, c) >= FULL_FROM;
					uint bits = clear && far ? 1u : 0u;
					if (fitting && far) {
						if (clear && fittingAll(low - FITTING_SPREAD, high + FITTING_SPREAD, c, 0))
							bits = 3u;
						else if (fittingAll(low - FITTING_SPREAD, high + FITTING_SPREAD, c, BIN_WORDS / 2))
							bits = 2u;
					}
					word |= bits << (k * 2u);
				}
				written.word[slot * uint(VOLUME_WORDS) + w] = word;
			}
		}
		""");

	/** The shaders' text with this class's numbers in it. */
	private static String numbered(String text) {
		return text.replace("%NEAR_SIZE%", Integer.toString(NEAR_SIZE)).replace("%NEAR_SAMPLES%", Integer.toString(NEAR_SAMPLES))
			.replace("%NEAR_TEXELS%", Integer.toString(NEAR_TEXELS)).replace("%NEAR_REACH%", Float.toString(NEAR_REACH))
			.replace("%NEAR_MEET%", Float.toString(NEAR_MEET))
			.replace("%WINDOW%", Integer.toString(WINDOW)).replace("%SECTION_WORDS%", Integer.toString(SECTION_WORDS)).replace("%WRAP%", Integer.toString(WRAP))
			.replace("%LAMPS%", Integer.toString(LAMPS)).replace("%MODE_NEAR%", Integer.toString(MODE_NEAR)).replace("%STATES%", Integer.toString(STATES))
			.replace("%JOB_CLEAR%", Integer.toString(JOB_CLEAR)).replace("%JOB_PACKED%", Integer.toString(JOB_PACKED))
			.replace("%JOB_CORNERS%", Integer.toString(JOB_CORNERS)).replace("%JOB_COMPARE%", Integer.toString(JOB_COMPARE))
			.replace("%EDGE%", Float.toString(EDGE)).replace("%PACKING%", Float.toString(PACKING)).replace("%TIE%", Float.toString(TIE))
			.replace("%JOB_TERRAIN%", Integer.toString(JOB_TERRAIN)).replace("%SHAPES_MADE%", Integer.toString(SHAPES_MADE))
			.replace("%TERRAIN_NOW%", Integer.toString(TERRAIN_NOW)).replace("%TERRAIN_MADE%", Integer.toString(TERRAIN_MADE)).replace("%TRUST%", Integer.toString(TRUST))
			.replace("%SEEN%", Integer.toString(SEEN)).replace("%TOLD_DISTRUST%", Integer.toString(TOLD_DISTRUST))
			.replace("%STALE_SHAPES%", Integer.toString(STALE_SHAPES)).replace("%STALE_TERRAIN%", Integer.toString(STALE_TERRAIN))
			.replace("%FLAG_WALK_ALL%", Integer.toString(FLAG_WALK_ALL)).replace("%FLAG_FROM_SPHERE%", Integer.toString(FLAG_FROM_SPHERE))
			.replace("%FLAG_WALK_UNKEPT%", Integer.toString(FLAG_WALK_UNKEPT)).replace("%FLAG_SHAPES_BY_BOX%", Integer.toString(FLAG_SHAPES_BY_BOX))
			.replace("%FLAG_NO_FITTING_BIT%", Integer.toString(FLAG_NO_FITTING_BIT)).replace("%VOLUME_HALF%", Integer.toString(VOLUME_HALF))
			.replace("%VOLUME_SIDE%", Integer.toString(VOLUME_SIDE)).replace("%VOLUME_WORDS%", Integer.toString(VOLUME_WORDS))
			.replace("%VOLUME_CELLS%", Integer.toString(VOLUME_CELLS)).replace("%VOLUME_BIT_WORDS%", Integer.toString(VOLUME_BIT_WORDS))
			.replace("%BINS%", Integer.toString(BINS)).replace("%BIN_WORDS%", Integer.toString(BIN_WORDS)).replace("%COUNTS%", Integer.toString(COUNTS))
			.replace("%COUNT_KINDS%", Integer.toString(COUNT_KINDS)).replace("%COUNT_SPREAD%", Integer.toString(COUNT_SPREAD))
			.replace("%END_MARGIN%", Float.toString(END_MARGIN)).replace("%VOLUME_SLACK%", Float.toString(VOLUME_SLACK)).replace("%VOLUME_BALL%", Float.toString(VOLUME_BALL))
			.replace("%SWEEP_STEP%", Float.toString(SWEEP_STEP)).replace("%VOLUME_PARTS%", Integer.toString(VOLUME_PARTS))
			.replace("%FULL_FROM%", Float.toString(FULL_FROM)).replace("%FITTING_SPREAD%", Float.toString(FITTING_SPREAD))
			.replace("%HOW_VOLUME%", Integer.toString(HOW_VOLUME)).replace("%HOW_PICTURE%", Integer.toString(HOW_PICTURE))
			.replace("%HOW_BEYOND%", Integer.toString(HOW_BEYOND)).replace("%HOW_WALK%", Integer.toString(HOW_WALK)).replace("%HOW_QUERY%", Integer.toString(HOW_QUERY))
			.replace("%HOW_WHOLE%", Integer.toString(HOW_WHOLE)).replace("%WHY_TERRAIN_AT_LAMP%", Integer.toString(WHY_TERRAIN_AT_LAMP))
			.replace("%WHY_SHAPES_AT_LAMP%", Integer.toString(WHY_SHAPES_AT_LAMP)).replace("%WHY_UNKNOWN%", Integer.toString(WHY_UNKNOWN))
			.replace("%WHY_STEPS%", Integer.toString(WHY_STEPS)).replace("%WHY_NO_VOLUME%", Integer.toString(WHY_NO_VOLUME))
			.replace("%WHY_VOLUME_EDGE%", Integer.toString(WHY_VOLUME_EDGE)).replace("%WHY_VOLUME_NOT_CLEAR%", Integer.toString(WHY_VOLUME_NOT_CLEAR))
			.replace("%SHAPE_BLOCKS%", Integer.toString(SHAPE_BLOCKS)).replace("%SHAPE_LARGEST%", Integer.toString(SHAPE_LARGEST))
			.replace("%SHAPE_QUADS%", Integer.toString(SHAPE_QUADS)).replace("%FLAG_WHY%", Integer.toString(FLAG_WHY))
			.replace("%FLAG_VOLUMES%", Integer.toString(FLAG_VOLUMES)).replace("%STALE_REACH%", Integer.toString(STALE_REACH))
			.replace("%TRUST_PICTURE%", Integer.toString(TRUST_PICTURE)).replace("%TRUST_VOLUME%", Integer.toString(TRUST_VOLUME))
			.replace("%REACH_NOW%", Integer.toString(REACH_NOW)).replace("%REACH_MADE%", Integer.toString(REACH_MADE))
			.replace("%MOVERS%", Integer.toString(MOVERS)).replace("%MOVER_BOX%", Integer.toString(MOVER_BOX)).replace("%TRUST_MOVERS%", Integer.toString(TRUST_MOVERS))
			.replace("%FLAG_MOVERS_IN%", Integer.toString(FLAG_MOVERS_IN)).replace("%ENTRY_READY%", Integer.toString(ENTRY_READY))
			.replace("%ENTRY_APART%", Integer.toString(ENTRY_APART)).replace("%MASK_SHAPES%", Integer.toString(MASK_SHAPES));
	}

	// ---- the arithmetic, as the shaders have it (for the tests, which play it against rays)

	/** Which face of a lamp's picture a way is on: twice the axis it is most along, and 1 more for the way down that axis. */
	static int faceOf(float x, float y, float z) {
		float ax = Math.abs(x), ay = Math.abs(y), az = Math.abs(z);
		int axis = ax >= ay && ax >= az ? 0 : ay >= az ? 1 : 2;
		float along = axis == 0 ? x : axis == 1 ? y : z;
		return axis * 2 + (along >= 0 ? 0 : 1);
	}

	/** Where on its face a way is: the two other axes' parts over the face's own, in their order after it, -1 to 1. */
	static float[] acrossOf(float x, float y, float z) {
		float[] way = {x, y, z};
		int axis = faceOf(x, y, z) / 2;
		float size = Math.abs(way[axis]);
		return new float[] {way[(axis + 1) % 3] / size, way[(axis + 2) % 3] / size};
	}

	/** The way a texel's middle looks (makeNear), made to length 1. */
	static float[] wayOf(int face, int texelX, int texelY) {
		int axis = face / 2;
		float s = (texelX + 0.5f) / NEAR_SIZE * 2 - 1, t = (texelY + 0.5f) / NEAR_SIZE * 2 - 1;
		float[] way = new float[3];
		way[axis] = (face & 1) == 0 ? 1 : -1;
		way[(axis + 1) % 3] = s;
		way[(axis + 2) % 3] = t;
		float length = (float) Math.sqrt(way[0] * way[0] + way[1] * way[1] + way[2] * way[2]);
		for (int k = 0; k < 3; k++)
			way[k] /= length;
		return way;
	}

	/** How far along a ray from {@code from} going {@code way} (length 1) it leaves the sphere round {@code centre} (nearEnd). */
	static float nearEnd(float[] from, float[] way, float[] centre) {
		float ox = from[0] - centre[0], oy = from[1] - centre[1], oz = from[2] - centre[2];
		float along = way[0] * ox + way[1] * oy + way[2] * oz;
		return -along + (float) Math.sqrt(Math.max(along * along - (ox * ox + oy * oy + oz * oz) + NEAR_REACH * NEAR_REACH, 0));
	}

	/** Places a quad marks, as markQuad does. */
	interface BlockMarks {
		void mark(int x, int y, int z);
	}

	/**
	 * Marks the blocks a quad touches as the keeping shader does (markQuad): its corners in blocks, the least and most block
	 * it may mark (inclusive).
	 */
	static void markQuad(float[][] corners, int[] least, int[] most, BlockMarks marks) {
		float[] low = new float[3], high = new float[3], middle = new float[3], thick = new float[3];
		for (int a = 0; a < 3; a++) {
			low[a] = Math.min(Math.min(corners[0][a], corners[1][a]), Math.min(corners[2][a], corners[3][a]));
			high[a] = Math.max(Math.max(corners[0][a], corners[1][a]), Math.max(corners[2][a], corners[3][a]));
			middle[a] = (low[a] + high[a]) * 0.5f;
			thick[a] = high[a] - low[a];
			low[a] = Math.min(low[a] + PACKING, middle[a]);
			high[a] = Math.max(high[a] - PACKING, middle[a]);
		}
		float[] e1 = new float[3], e2 = new float[3];
		for (int a = 0; a < 3; a++) {
			e1[a] = corners[1][a] - corners[0][a];
			e2[a] = corners[2][a] - corners[0][a];
		}
		float[] normal = {e1[1] * e2[2] - e1[2] * e2[1], e1[2] * e2[0] - e1[0] * e2[2], e1[0] * e2[1] - e1[1] * e2[0]};
		float size = (float) Math.sqrt(normal[0] * normal[0] + normal[1] * normal[1] + normal[2] * normal[2]);
		if (size > 1.0e-10f) {
			for (int a = 0; a < 3; a++) {
				float n = normal[a] / size;
				if (Math.abs(n) > 0.9999f && thick[a] < 0.001f) {
					float behind = middle[a] - Math.signum(n) * EDGE;
					low[a] = behind;
					high[a] = behind;
				}
			}
		}
		int fromX = Math.max((int) Math.floor(low[0]), least[0]), toX = Math.min((int) Math.floor(high[0]), most[0]);
		int fromY = Math.max((int) Math.floor(low[1]), least[1]), toY = Math.min((int) Math.floor(high[1]), most[1]);
		int fromZ = Math.max((int) Math.floor(low[2]), least[2]), toZ = Math.min((int) Math.floor(high[2]), most[2]);
		for (int z = fromZ; z <= toZ; z++)
			for (int y = fromY; y <= toY; y++)
				for (int x = fromX; x <= toX; x++)
					marks.mark(x, y, z);
	}

	/** What a stretch's walk asks of each block (clearUntil): whether it can be said to hold nothing. */
	interface EmptyBlocks {
		boolean empty(int x, int y, int z);
	}

	/**
	 * Whether a stretch from {@code begin} to {@code end} passes through no block that does not say it is empty, by the
	 * walk clearUntil makes; the window's edge is the caller's to say (as a block not empty).
	 */
	static boolean provenClear(float[] begin, float[] end, EmptyBlocks blocks) {
		return clearUntil(begin, end, blocks) >= 1;
	}

	/**
	 * How far along a stretch nothing can lie, as a share of it, by the walk the ray shader's clearUntil makes: 1 or more
	 * where the whole is clear, else where it comes into the first block that does not say it is empty.
	 */
	static float clearUntil(float[] begin, float[] end, EmptyBlocks blocks) {
		float[] span = new float[3], next = new float[3], delta = new float[3];
		int[] cell = new int[3], last = new int[3], step = new int[3];
		for (int k = 0; k < 3; k++) {
			span[k] = end[k] - begin[k];
			cell[k] = (int) Math.floor(begin[k]);
			last[k] = (int) Math.floor(end[k]);
		}
		float stretch = (float) Math.sqrt(span[0] * span[0] + span[1] * span[1] + span[2] * span[2]);
		for (int k = 0; k < 3; k++) {
			int[] across = new int[3];
			across[k] = 1;
			float b = begin[k] - cell[k], e = end[k] - last[k];
			if (b < TIE && !emptyBeside(blocks, cell, across, -1) || b > 1 - TIE && !emptyBeside(blocks, cell, across, 1))
				return 0;
			if (e < TIE && !emptyBeside(blocks, last, across, -1) || e > 1 - TIE && !emptyBeside(blocks, last, across, 1))
				return 0;
			step[k] = (int) Math.signum(span[k]);
			if (step[k] == 0) {
				next[k] = 2;
				delta[k] = 2;
			} else {
				next[k] = (cell[k] + (step[k] > 0 ? 1 : 0) - begin[k]) / span[k];
				delta[k] = Math.abs(1 / span[k]);
			}
		}
		if (!blocks.empty(cell[0], cell[1], cell[2]))
			return 0;
		for (int guard = 0; guard < 96; guard++) {
			if (cell[0] == last[0] && cell[1] == last[1] && cell[2] == last[2])
				return 2;
			int k = next[0] <= next[1] && next[0] <= next[2] ? 0 : next[1] <= next[2] ? 1 : 2;
			if (next[k] > 1)
				return 2;
			float crossing = next[k];
			int[] tied = new int[3];
			int ties = 0;
			for (int j = 0; j < 3; j++)
				if (j != k && step[j] != 0 && (next[j] - next[k]) * stretch < TIE) {
					tied[j] = step[j];
					ties++;
					int[] instead = cell.clone();
					instead[j] += step[j];
					if (!blocks.empty(instead[0], instead[1], instead[2]))
						return crossing;
				}
			if (ties == 2 && !blocks.empty(cell[0] + tied[0], cell[1] + tied[1], cell[2] + tied[2]))
				return crossing;
			cell[k] += step[k];
			next[k] += delta[k];
			if (!blocks.empty(cell[0], cell[1], cell[2]))
				return crossing;
		}
		return 0;
	}

	private static boolean emptyBeside(EmptyBlocks blocks, int[] cell, int[] across, int way) {
		return blocks.empty(cell[0] + across[0] * way, cell[1] + across[1] * way, cell[2] + across[2] * way);
	}

	/** The keeping shader's mixing of a hash's bits (mixed), on 32-bit whole numbers. */
	static int mixed(int x) {
		x ^= x >>> 16;
		x *= 0x7feb352d;
		x ^= x >>> 15;
		x *= 0x846ca68b;
		x ^= x >>> 16;
		return x;
	}

	/** Whether a box comes within {@code reach} of a point (the keeping shader's nearPoint). */
	static boolean nearPoint(float[] low, float[] high, float[] point, float reach) {
		float sum = 0;
		for (int a = 0; a < 3; a++) {
			float off = Math.max(Math.max(low[a] - point[a], point[a] - high[a]), 0);
			sum += off * off;
		}
		return sum < reach * reach;
	}

	/**
	 * A terrain quad's hash for what lies near a lamp (the keeping shader's terrainHash): {@code words} the quad's four
	 * vertices as they are kept, seven words each (mesh.TerrainVertex); {@code kind} 0 solid, 1 with holes, 2 stained glass.
	 */
	static int terrainHash(int[] words, int kind, int sectionX, int sectionY, int sectionZ) {
		int h = mixed(0x9e3779b9 ^ sectionX * 0x85ebca6b ^ sectionY * 0xc2b2ae35 ^ sectionZ * 0x27d4eb2f ^ kind);
		for (int k = 0; k < 4; k++) {
			int at = k * 7;
			h = mixed(h ^ words[at]);
			h = mixed(h ^ (words[at + 1] & (kind == 1 ? 0xFFFFFFFF : 0xFFFF)) * 0x85ebca6b);
			if (kind == 1)
				h = mixed(h ^ words[at + 2] * 0xc2b2ae35);
		}
		if (kind == 1)
			h = mixed(h ^ (words[4] >>> 24));
		return h;
	}

	/** A shape's quad's hash for a lamp (the keeping shader's quadHash): its corners measured from the lamp, to a 64th of a block. */
	static int quadHash(float[][] corners, float[] lamp) {
		int h = 0x9e3779b9;
		for (int k = 0; k < 4; k++) {
			int qx = (int) Math.floor((corners[k][0] - lamp[0]) * 64.0f + 0.5f), qy = (int) Math.floor((corners[k][1] - lamp[1]) * 64.0f + 0.5f),
				qz = (int) Math.floor((corners[k][2] - lamp[2]) * 64.0f + 0.5f);
			h = mixed(h ^ qx);
			h = mixed(h ^ qy * 0x85ebca6b);
			h = mixed(h ^ qz * 0xc2b2ae35);
		}
		return h;
	}

	/** Where a lamp is known to be, to a sixteenth of a block, from the window's first block: where its shapes are hashed from. */
	static float keyPlace(long sixteenths, int origin) {
		return (float) (sixteenths - origin * 16L) / 16;
	}

	// ---- the volumes, as the volumes shader works them out (for the tests, which play them against walks)

	/** A block's place in a volume: x fastest. */
	static int volumeIndex(int x, int y, int z) {
		return (z * VOLUME_SIDE + y) * VOLUME_SIDE + x;
	}

	private static double nearestTo(double[] low, double[] high, double[] p) {
		double sum = 0;
		for (int a = 0; a < 3; a++) {
			double off = Math.max(Math.max(low[a] - p[a], p[a] - high[a]), 0);
			sum += off * off;
		}
		return Math.sqrt(sum);
	}

	private static double farthestFrom(double[] low, double[] high, double[] p) {
		double sum = 0;
		for (int a = 0; a < 3; a++) {
			double off = Math.max(Math.abs(low[a] - p[a]), Math.abs(high[a] - p[a]));
			sum += off * off;
		}
		return Math.sqrt(sum);
	}

	private static boolean within(double[] low, double[] high, double[] c) {
		return farthestFrom(low, high, c) <= NEAR_REACH - VOLUME_SLACK - 0.01;
	}

	/**
	 * A lamp's volume's low bits, as the volumes shader makes them: for each block of the cube round {@code c}'s block
	 * (index volumeIndex(x, y, z), from the cube's first block) at least FULL_FROM from the lamp, whether nothing a ray could
	 * meet lies between any place in it and the lamp's sphere. {@code blocks} says which blocks are empty, as the walk asks them.
	 */
	static boolean[] volume(float[] c, EmptyBlocks blocks) {
		double[] centre = {c[0], c[1], c[2]};
		int[] base = {(int) Math.floor(c[0]) - VOLUME_HALF, (int) Math.floor(c[1]) - VOLUME_HALF, (int) Math.floor(c[2]) - VOLUME_HALF};
		double inner = NEAR_REACH - VOLUME_SLACK;
		boolean[] empty = new boolean[VOLUME_CELLS];
		for (int z = 0; z < VOLUME_SIDE; z++)
			for (int y = 0; y < VOLUME_SIDE; y++)
				for (int x = 0; x < VOLUME_SIDE; x++) {
					double[] low = {base[0] + x, base[1] + y, base[2] + z}, high = {low[0] + 1, low[1] + 1, low[2] + 1};
					empty[volumeIndex(x, y, z)] = within(low, high, centre) || blocks.empty(base[0] + x, base[1] + y, base[2] + z);
				}
		boolean[] said = new boolean[VOLUME_CELLS];
		for (int z = 0; z < VOLUME_SIDE; z++)
			for (int y = 0; y < VOLUME_SIDE; y++)
				for (int x = 0; x < VOLUME_SIDE; x++) {
					int n = volumeIndex(x, y, z);
					double[] low = {base[0] + x, base[1] + y, base[2] + z}, high = {low[0] + 1, low[1] + 1, low[2] + 1};
					if (!empty[n] || within(low, high, centre) || nearestTo(low, high, centre) >= VOLUME_HALF || nearestTo(low, high, centre) < FULL_FROM)
						continue;
					float[] middle = new float[3], span = new float[3];
					float longest = 0;
					for (int a = 0; a < 3; a++) {
						middle[a] = (float) low[a] + 0.5f;
						span[a] = c[a] - middle[a];
						longest = Math.max(longest, Math.abs(span[a]));
					}
					int steps = Math.max((int) Math.ceil(longest / SWEEP_STEP), 1);
					boolean clear = true;
					float[] boxLow = new float[3], boxHigh = new float[3];
					for (int a = 0; a < 3; a++) {
						boxLow[a] = middle[a] - 0.499f;
						boxHigh[a] = middle[a] + 0.499f;
					}
					for (int s = 1; s <= steps && clear; s++) {
						float along = (float) s / steps, half = 0.499f + (VOLUME_BALL - 0.499f) * along;
						double[] hullLow = new double[3], hullHigh = new double[3];
						for (int a = 0; a < 3; a++) {
							float nextLow = middle[a] + span[a] * along - half, nextHigh = middle[a] + span[a] * along + half;
							hullLow[a] = Math.min(boxLow[a], nextLow) - TIE;
							hullHigh[a] = Math.max(boxHigh[a], nextHigh) + TIE;
							boxLow[a] = nextLow;
							boxHigh[a] = nextHigh;
						}
						if (farthestFrom(hullLow, hullHigh, centre) <= inner)
							break;
						int[] first = new int[3], last = new int[3];
						for (int a = 0; a < 3; a++) {
							first[a] = (int) Math.floor(hullLow[a]) - base[a];
							last[a] = (int) Math.floor(hullHigh[a]) - base[a];
							if (first[a] < 0 || last[a] >= VOLUME_SIDE)
								clear = false;
						}
						for (int bz = first[2]; bz <= last[2] && clear; bz++)
							for (int by = first[1]; by <= last[1] && clear; by++)
								for (int bx = first[0]; bx <= last[0] && clear; bx++) {
									double[] meetLow = new double[3], meetHigh = new double[3];
									int[] at = {bx, by, bz};
									for (int a = 0; a < 3; a++) {
										meetLow[a] = Math.max(base[a] + at[a], hullLow[a]);
										meetHigh[a] = Math.min(base[a] + at[a] + 1, hullHigh[a]);
									}
									clear = empty[volumeIndex(bx, by, bz)] || farthestFrom(meetLow, meetHigh, centre) <= inner;
								}
					}
					said[n] = clear;
				}
		return said;
	}

	/**
	 * Whether nothing of a lamp's fitting stops a ray toward any place in a box, as the volumes shader has it (fittingOpen):
	 * {@code closed} says which bins (face × 256 + row × 16 + column) hold a texel that stops anything.
	 */
	static boolean fittingOpen(double[] low, double[] high, double[] c, java.util.function.IntPredicate closed) {
		int face = -1;
		double[] least = {1e9, 1e9}, most = {-1e9, -1e9};
		for (int k = 0; k < 8; k++) {
			double[] w = {((k & 1) != 0 ? high[0] : low[0]) - c[0], ((k & 2) != 0 ? high[1] : low[1]) - c[1], ((k & 4) != 0 ? high[2] : low[2]) - c[2]};
			double ax = Math.abs(w[0]), ay = Math.abs(w[1]), az = Math.abs(w[2]);
			int axis = ax >= ay && ax >= az ? 0 : ay >= az ? 1 : 2;
			double size = Math.abs(w[axis]);
			int f = axis * 2 + (w[axis] >= 0 ? 0 : 1);
			if (size <= 0 || face >= 0 && f != face)
				return false;
			face = f;
			for (int j = 0; j < 2; j++) {
				double at = (w[(axis + 1 + j) % 3] / size * 0.5 + 0.5) * NEAR_SIZE - 0.5;
				least[j] = Math.min(least[j], at);
				most[j] = Math.max(most[j], at);
			}
		}
		int[] binFirst = new int[2], binLast = new int[2];
		for (int j = 0; j < 2; j++) {
			int first = Math.max(0, Math.min(NEAR_SIZE - 1, (int) Math.floor(least[j]) - 1)), last = Math.max(0, Math.min(NEAR_SIZE - 1, (int) Math.floor(most[j]) + 2));
			binFirst[j] = first >> 3;
			binLast[j] = last >> 3;
		}
		for (int by = binFirst[1]; by <= binLast[1]; by++)
			for (int bx = binFirst[0]; bx <= binLast[0]; bx++)
				if (closed.test(face * 256 + by * 16 + bx))
					return false;
		return true;
	}

	/** A section's place in the window: each axis's number modulo WINDOW. */
	static int placeOf(int sectionX, int sectionY, int sectionZ) {
		return (Math.floorMod(sectionX, WINDOW) * WINDOW + Math.floorMod(sectionY, WINDOW)) * WINDOW + Math.floorMod(sectionZ, WINDOW);
	}

	/** A block's bit in its section's 128 numbers (by its place within the section). */
	static int bitOf(int localX, int localY, int localZ) {
		return (localY * 16 + localZ) * 16 + localX;
	}

	// ---- which sections' bits are known (the window)

	/**
	 * The window of sections round the camera's, and which of them have bits that can be believed. A section's bits are
	 * made again (cleared, and its own quads and its neighbours' marked) when it comes into the window, is built anew or is
	 * let go of; until that is done it and every section beside it are not known (a quad reaches up to two blocks out of its
	 * section: mesh.TerrainVertex's -2 to 18), and nor is a section on the window's edge, whose neighbours beyond it are
	 * not marked.
	 */
	static final class Window {
		static final long NONE = Long.MIN_VALUE;
		/** The section whose bits each place holds, NONE for none yet; and whether they are to be made again. */
		final long[] held = new long[PLACES];
		final boolean[] pending = new boolean[PLACES];
		int centreX, centreY, centreZ;
		boolean placed;

		Window() {
			java.util.Arrays.fill(held, NONE);
		}

		/** The window is round this section now: the places that now stand for other sections are to be made again. */
		void moveTo(int x, int y, int z) {
			if (placed && x == centreX && y == centreY && z == centreZ)
				return;
			placed = true;
			centreX = x;
			centreY = y;
			centreZ = z;
			for (int dx = -WINDOW_REACH; dx <= WINDOW_REACH; dx++)
				for (int dy = -WINDOW_REACH; dy <= WINDOW_REACH; dy++)
					for (int dz = -WINDOW_REACH; dz <= WINDOW_REACH; dz++) {
						long key = SectionKey.pack(x + dx, y + dy, z + dz);
						int place = placeOf(x + dx, y + dy, z + dz);
						if (held[place] != key) {
							held[place] = key;
							pending[place] = true;
						}
					}
		}

		/** Whether a section is in the window. */
		boolean holds(long key) {
			return placed && Math.abs(SectionKey.x(key) - centreX) <= WINDOW_REACH && Math.abs(SectionKey.y(key) - centreY) <= WINDOW_REACH
				&& Math.abs(SectionKey.z(key) - centreZ) <= WINDOW_REACH;
		}

		/** A section built anew or let go of: its bits are to be made again, if it is in the window. */
		void changed(long key) {
			if (holds(key))
				pending[placeOf(SectionKey.x(key), SectionKey.y(key), SectionKey.z(key))] = true;
		}

		/** The sections whose bits are to be made again, nearest the window's middle first, at most {@code most}. */
		long[] chosen(int most) {
			List<long[]> all = new ArrayList<>();
			for (int place = 0; place < PLACES; place++)
				if (pending[place] && held[place] != NONE) {
					long key = held[place];
					long dx = SectionKey.x(key) - centreX, dy = SectionKey.y(key) - centreY, dz = SectionKey.z(key) - centreZ;
					all.add(new long[] {dx * dx + dy * dy + dz * dz, key});
				}
			all.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
			long[] chosen = new long[Math.min(most, all.size())];
			for (int i = 0; i < chosen.length; i++)
				chosen[i] = all.get(i)[1];
			return chosen;
		}

		/** A section's bits have been made again in this frame's work. */
		void made(long key) {
			if (holds(key))
				pending[placeOf(SectionKey.x(key), SectionKey.y(key), SectionKey.z(key))] = false;
		}

		/**
		 * Which places' bits can be believed, one a place: in the window and not on its edge, made since its section came in
		 * or changed, and none beside it waiting to be made.
		 */
		boolean[] known() {
			boolean[] known = new boolean[PLACES];
			for (int place = 0; place < PLACES; place++) {
				long key = held[place];
				known[place] = key != NONE && !pending[place] && Math.abs(SectionKey.x(key) - centreX) < WINDOW_REACH
					&& Math.abs(SectionKey.y(key) - centreY) < WINDOW_REACH && Math.abs(SectionKey.z(key) - centreZ) < WINDOW_REACH;
			}
			for (int place = 0; place < PLACES; place++)
				if (pending[place] && held[place] != NONE) {
					long key = held[place];
					for (int dx = -1; dx <= 1; dx++)
						for (int dy = -1; dy <= 1; dy++)
							for (int dz = -1; dz <= 1; dz++)
								known[placeOf(SectionKey.x(key) + dx, SectionKey.y(key) + dy, SectionKey.z(key) + dz)] = false;
				}
			return known;
		}
	}

	// ---- which lamps have pictures (the slots)

	/** A lamp, known by where it is (to a sixteenth of a block) and how far its light reaches. */
	record LampKey(long x, long y, long z, int reach) {
		static LampKey of(double x, double y, double z, float reach) {
			return new LampKey(Math.round(x * 16), Math.round(y * 16), Math.round(z * 16), Float.floatToIntBits(reach));
		}
	}

	/** Why a picture was begun (counted for the report, and by the lamp most often begun again). */
	static final int CAUSE_NEW = 0, CAUSE_SHAPES = 1, CAUSE_TERRAIN = 2, CAUSE_SECTION = 3, CAUSES = 4;
	/**
	 * For how many frames since the rays last found a surface within its reach a lamp's picture is still worth making
	 * (the GPU tells it three frames late; a lamp turned from for a moment keeps its turn).
	 */
	static final int SEEN_FRAMES = 120;

	/**
	 * A lamp's picture: whose it is; how many of its faces are made (it is read only once all six are, and nothing it was
	 * made from has changed since it was begun); when it was begun and finished; whether it is out of date, and by what:
	 * the shapes near the lamp or the terrain near it not what they were when it was begun (the comparison on the GPU, told
	 * three frames late), or with the switch to compare, any section near it built again (told at once). And whether the
	 * terrain's hash near it is to be worked out again (a section near it built again, or a new lamp) and whether it waits
	 * for a section near it to be built; when the rays last found a surface within its reach, and in how many groups of
	 * the frame's pixels; and why it was begun.
	 */
	static final class Slot {
		LampKey lamp;
		double x, y, z;
		int faces;
		boolean made, staleByTerrain, staleByShapes, staleByContent, rehash, waiting;
		int begunAt = Integer.MIN_VALUE / 2, madeAt = Integer.MIN_VALUE / 2, usedAt = Integer.MIN_VALUE / 2, wait = 1;
		int seenAt = Integer.MIN_VALUE / 2, seenTiles, cause;
		/**
		 * The lamp's volume (where volumes are on): whether one is made for it and whether it is out of date (a section in its
		 * reach changed, its picture begun again, the shapes in its reach not those it was made with, the window moved); when
		 * it was made, and how long to wait before making it again (doubling while the shapes in its reach keep moving).
		 */
		boolean volumeMade, volumeStale;
		int volumeBuiltAt = Integer.MIN_VALUE / 2, volumeWait = 1;
		/**
		 * How many times running its shapes were found changed while its picture was made or soon after it was; and whether
		 * its shapes are put apart (MOVERS_IN_PICTURE): left out of its picture and asked of by a ray of their own.
		 */
		int strikes;
		boolean apart;
	}

	/**
	 * Which lamps have pictures, and which are to be made: a lamp seen in two frames running at the same place is given a
	 * slot (one that moves never is); the slot least lately used goes to a new lamp when none is free. A picture is to be
	 * made when its slot is new or when the GPU has said that what lies near its lamp is not what lay there when it was
	 * begun; then not again sooner than its wait, which doubles each time the shapes are found changed soon after it was
	 * made (a creature standing by a lamp, its quads moving every frame) and is 1 again once a picture lasts. A section
	 * built again near a lamp has the terrain's hash near it worked out again, and the picture is made again only if that
	 * has changed (open item RT28: in a still street sections were built again several times a frame, their blocks the
	 * same, and every lamp near one had its picture made again and its rays sent whole meanwhile).
	 */
	static final class Slots {
		final Slot[] slots = new Slot[SLOTS];
		final Map<LampKey, Integer> byLamp = new HashMap<>();
		/** The lamps seen last frame, and this frame's so far. */
		java.util.Set<LampKey> seenBefore = new java.util.HashSet<>(), seenNow = new java.util.HashSet<>();
		/** Pictures begun, by why, since the report last asked; and by lamp, for the lamp most often begun again. */
		final int[] begun = new int[CAUSES];
		final Map<LampKey, int[]> begunByLamp = new HashMap<>();
		/** Whether, by the switch to compare, a section built again near a lamp has its picture made again whatever it holds. */
		boolean remakeOnSectionChange;

		Slots() {
			for (int i = 0; i < SLOTS; i++)
				slots[i] = new Slot();
		}

		/** The slot for a lamp this frame, or NO_SLOT: one is given only to a lamp seen at the same place the frame before. */
		int slotFor(LampKey lamp, double x, double y, double z, int frame) {
			seenNow.add(lamp);
			Integer found = byLamp.get(lamp);
			if (found != null) {
				slots[found].usedAt = frame;
				return found;
			}
			if (!seenBefore.contains(lamp))
				return NO_SLOT;
			int chosen = NO_SLOT;
			for (int i = 0; i < SLOTS; i++) {
				Slot one = slots[i];
				if (one.usedAt == frame)
					continue;
				if (one.lamp == null) {
					chosen = i;
					break;
				}
				if (chosen == NO_SLOT || one.usedAt < slots[chosen].usedAt)
					chosen = i;
			}
			if (chosen == NO_SLOT)
				return NO_SLOT;
			Slot one = slots[chosen];
			if (one.lamp != null)
				byLamp.remove(one.lamp);
			one.lamp = lamp;
			one.x = x;
			one.y = y;
			one.z = z;
			one.made = false;
			one.faces = 0;
			one.staleByTerrain = false;
			one.staleByShapes = false;
			one.staleByContent = false;
			one.waiting = false;
			// (what lies near a new lamp is worked out before its picture is begun)
			one.rehash = true;
			one.wait = 1;
			one.begunAt = one.madeAt = Integer.MIN_VALUE / 2;
			one.seenAt = Integer.MIN_VALUE / 2;
			one.seenTiles = 0;
			one.volumeMade = false;
			one.volumeStale = false;
			one.volumeBuiltAt = Integer.MIN_VALUE / 2;
			one.volumeWait = 1;
			one.strikes = 0;
			one.apart = false;
			one.usedAt = frame;
			byLamp.put(lamp, chosen);
			return chosen;
		}

		/** The frame is over: its lamps are those seen before, for the next. */
		void endFrame() {
			java.util.Set<LampKey> swap = seenBefore;
			seenBefore = seenNow;
			seenNow = swap;
			seenNow.clear();
		}

		/** Whether a slot's lamp's sphere, and so its picture, may hold quads of a section (its box and two blocks round). */
		static boolean near(Slot one, long key) {
			double fromX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MIN, fromY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MIN,
				fromZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MIN;
			double toX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MAX, toY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MAX,
				toZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MAX;
			double r = NEAR_REACH + NEAR_MARGIN;
			return one.lamp != null && one.x + r >= fromX && one.x - r <= toX && one.y + r >= fromY && one.y - r <= toY && one.z + r >= fromZ && one.z - r <= toZ;
		}

		/** Whether a slot's lamp's volume (its cube of blocks) may hold quads of a section (its box and two blocks round). */
		static boolean nearVolume(Slot one, long key) {
			double r = VOLUME_HALF + 1.1;
			double fromX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MIN, fromY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MIN,
				fromZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MIN;
			double toX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MAX, toY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MAX,
				toZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MAX;
			return one.lamp != null && one.volumeMade && one.x + r >= fromX && one.x - r <= toX && one.y + r >= fromY && one.y - r <= toY && one.z + r >= fromZ
				&& one.z - r <= toZ;
		}

		/** Every volume out of date (the window has moved: what it found at the window's edge was not known). */
		void allVolumesStale() {
			for (Slot one : slots)
				one.volumeStale = true;
		}

		/**
		 * The GPU has said (of frame {@code told}) that the shapes in slot {@code slot}'s lamp's volume are not those it was
		 * made with: it is to be made again, not sooner than its wait, which doubles while they keep changing soon after it is
		 * made (a creature walking about in its reach) and is 1 again once one lasts.
		 */
		void reachChanged(int slot, int told) {
			Slot one = slots[slot];
			if (one.lamp == null || !one.volumeMade || told <= one.volumeBuiltAt)
				return;
			one.volumeStale = true;
			one.volumeWait = told - one.volumeBuiltAt < 32 ? Math.min(one.volumeWait * 2, 256) : 1;
		}

		/** Whether a slot's lamp's volume may be read this frame, as far as the CPU can tell (the shapes are compared on the GPU). */
		boolean volumeReadable(int slot) {
			Slot one = slots[slot];
			return one.lamp != null && one.volumeMade && !one.volumeStale;
		}

		/**
		 * The volumes to make this frame, {light, slot} each, VOLUMES_A_FRAME at most: of this frame's lights whose pictures may
		 * be read, those with none or one out of date, whose wait is over, lit on the screen lately, and with no section in
		 * their reach waiting to be made again ({@code pending}); those lighting most of the screen first. Each is taken as made
		 * now.
		 */
		List<int[]> chooseVolumes(int[] slotOf, int lights, int frame, java.util.function.IntPredicate pending) {
			List<int[]> wanted = new ArrayList<>();
			java.util.Set<Integer> taken = new java.util.HashSet<>();
			for (int i = 0; i < lights; i++) {
				int s = slotOf[i];
				if (s == NO_SLOT || !taken.add(s) || !ready(s))
					continue;
				Slot one = slots[s];
				if (one.volumeMade && !one.volumeStale || frame - one.volumeBuiltAt < one.volumeWait || !seenLately(s, frame) || pending.test(s))
					continue;
				wanted.add(new int[] {i, s, one.seenTiles});
			}
			wanted.sort((a, b) -> Integer.compare(b[2], a[2]));
			List<int[]> chosen = new ArrayList<>(wanted.subList(0, Math.min(VOLUMES_A_FRAME, wanted.size())));
			for (int[] one : chosen) {
				Slot slot = slots[one[1]];
				slot.volumeMade = true;
				slot.volumeStale = false;
				slot.volumeBuiltAt = frame;
			}
			return chosen;
		}

		/**
		 * The sections a slot's picture may hold quads of (near): those whose box and two blocks round it come within its
		 * lamp's sphere, at most two each way.
		 */
		long[] sectionsNear(int slot) {
			Slot one = slots[slot];
			double r = NEAR_REACH + NEAR_MARGIN;
			int[] low = new int[3], high = new int[3];
			double[] at = {one.x, one.y, one.z};
			for (int a = 0; a < 3; a++) {
				low[a] = (int) Math.ceil((at[a] - r - TerrainVertex.POSITION_MAX) / 16.0);
				high[a] = (int) Math.floor((at[a] + r - TerrainVertex.POSITION_MIN) / 16.0);
			}
			List<Long> found = new ArrayList<>();
			for (int sx = low[0]; sx <= high[0]; sx++)
				for (int sy = low[1]; sy <= high[1]; sy++)
					for (int sz = low[2]; sz <= high[2]; sz++)
						found.add(SectionKey.pack(sx, sy, sz));
			long[] keys = new long[found.size()];
			for (int i = 0; i < keys.length; i++)
				keys[i] = found.get(i);
			return keys;
		}

		/**
		 * A section has changed (built anew, stored again or let go of): every picture whose lamp's sphere its quads may
		 * reach into has the terrain's hash near it worked out again before it is next read, and is made again only if that
		 * has changed (the comparison, on the GPU); or, by the switch to compare, is not to be believed until made again.
		 */
		void sectionChanged(long key) {
			for (Slot one : slots)
				if (nearVolume(one, key))
					one.volumeStale = true;
			for (Slot one : slots)
				if (near(one, key)) {
					one.rehash = true;
					if (remakeOnSectionChange)
						one.staleByTerrain = true;
				}
		}

		/**
		 * The GPU has said (of frame {@code told}) that slot {@code slot}'s picture was begun with other shapes near the lamp
		 * than lie there now: it is to be made again, not sooner than its wait (which doubles if it was found out of date soon
		 * after it was finished: a creature standing by a lamp, its quads moving every frame; and is 1 again once one lasts).
		 */
		void shapesChanged(int slot, int told) {
			Slot one = slots[slot];
			// (a picture begun in that frame or after was begun with the shapes as they were then, or later: the comparison
			// that frame came before its first face; and one not yet begun has nothing to be out of date)
			if (one.lamp == null || told <= one.begunAt || !begun(one))
				return;
			one.staleByShapes = true;
			if (one.made)
				one.wait = told - one.madeAt < 32 ? Math.min(one.wait * 2, 256) : 1;
			// (found changed before it was finished, or soon after: its shapes keep moving, and after APART_AFTER times running
			// they are put apart, where the switch allows; a picture that lasted puts the count back)
			// (not counting what the GPU found of frames before the switch last turned: those were hashed the other way)
			if (told >= countApartFrom)
				one.strikes = !one.made || told - one.madeAt < 32 ? one.strikes + 1 : 0;
			if (one.strikes >= APART_AFTER)
				one.apart = true;
		}

		/** Whether a slot's lamp has its shapes apart this frame (and the switch does not put them back in its picture). */
		boolean apart(int slot, boolean switchedBack) {
			return slots[slot].lamp != null && slots[slot].apart && !switchedBack;
		}

		/** The first frame whose changes found count towards putting a lamp's shapes apart (the switch turned before it). */
		int countApartFrom = Integer.MIN_VALUE;

		/**
		 * Every lamp's shapes back in its picture, and the count of changes found soon after making put back: the switch
		 * turned in this frame.
		 */
		void forgetApart(int frame) {
			countApartFrom = frame;
			for (Slot one : slots) {
				one.apart = false;
				one.strikes = 0;
			}
		}

		/** How many lamps have their shapes apart. */
		int apartCount() {
			int count = 0;
			for (Slot one : slots)
				count += one.lamp != null && one.apart ? 1 : 0;
			return count;
		}

		/** Where the first few lamps with their shapes apart are, for the report. */
		String apartPlaces() {
			StringBuilder places = new StringBuilder();
			int listed = 0;
			for (Slot one : slots)
				if (one.lamp != null && one.apart && listed++ < 4)
					places.append(listed == 1 ? " (" : ", ").append(String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f", one.x, one.y, one.z));
			return listed == 0 ? "" : places.append(listed > 4 ? ", ...)" : ")").toString();
		}

		/**
		 * The GPU has said (of frame {@code told}) that slot {@code slot}'s picture was begun with other terrain near the lamp
		 * than lies there now (a block placed or broken by it): it is to be made again. (Not waiting longer each time, as for
		 * the shapes: terrain changes when someone changes it, not every frame.)
		 */
		void terrainChanged(int slot, int told) {
			Slot one = slots[slot];
			if (one.lamp == null || told <= one.begunAt || !begun(one))
				return;
			one.staleByContent = true;
		}

		/** Whether a slot's picture has been begun (made, or a face of it made). */
		private static boolean begun(Slot one) {
			return one.made || one.faces > 0;
		}

		/** The rays found a surface within this slot's lamp's reach in so many groups of the frame's pixels, in frame {@code told}. */
		void seen(int slot, int told, int tiles) {
			Slot one = slots[slot];
			if (one.lamp == null || tiles <= 0 || told < one.seenAt)
				return;
			one.seenAt = told;
			one.seenTiles = tiles;
		}

		/** Whether anything on the screen has been within a slot's lamp's reach lately (seen). */
		boolean seenLately(int slot, int frame) {
			return frame - slots[slot].seenAt <= SEEN_FRAMES;
		}

		/**
		 * The pictures of this frame's lights whose terrain near them is to be looked at again (a section near them changed,
		 * or the lamp is new): for each, unless a section near it is waiting to be built (the rays' world does not yet hold
		 * what it will, and the picture is not read meanwhile), {@code list} lists the jobs that hash the terrain near it and
		 * says whether there was room; those looked at are returned, the rest wait.
		 *
		 * @param slotOf  each light's picture this frame, NO_SLOT for none
		 * @param waiting whether a section's new mesh waits to be built
		 */
		List<Integer> lookAt(int[] slotOf, java.util.function.LongPredicate waiting, java.util.function.IntPredicate list) {
			List<Integer> looked = new ArrayList<>();
			java.util.Set<Integer> seen = new java.util.HashSet<>();
			for (int s : slotOf) {
				if (s == NO_SLOT || !seen.add(s))
					continue;
				Slot one = slots[s];
				one.waiting = false;
				if (!one.rehash)
					continue;
				for (long key : sectionsNear(s))
					one.waiting |= waiting.test(key);
				if (one.waiting || !list.test(s)) {
					one.waiting = true;
					continue;
				}
				lookedAt(s);
				looked.add(s);
			}
			return looked;
		}

		/**
		 * The faces of pictures to make this frame, {light, slot, face} each: FACES_A_FRAME at most, each picture finished
		 * before the next is begun. Those whose lamps light the most of the screen first, as the rays last told (groups of
		 * pixels with a surface within the lamp's reach), then the nearest; and a picture is begun only for a lamp something
		 * on the screen has lately been within the reach of: one that lights nothing to be seen has nothing for a picture to
		 * save (open item RT28: over a lake with the street out of sight its pictures were kept and made again). With
		 * {@code nearestFirst}, the switch to compare, every lamp's, nearest first, as before.
		 *
		 * @param lightPlaces each light's place relative to the camera and its reach, four numbers a light
		 */
		List<int[]> chooseFaces(int[] slotOf, float[] lightPlaces, int lights, int frame, boolean nearestFirst) {
			List<int[]> toMake = new ArrayList<>();
			for (int i = 0; i < lights; i++) {
				int s = slotOf[i];
				if (s == NO_SLOT || !wanted(s, frame))
					continue;
				Slot one = slots[s];
				boolean going = one.faces > 0 && one.faces < 6;
				if (!nearestFirst && !going && !seenLately(s, frame))
					continue;
				float lx = lightPlaces[i * 4], ly = lightPlaces[i * 4 + 1], lz = lightPlaces[i * 4 + 2];
				toMake.add(new int[] {i, s, (int) Math.min(lx * lx + ly * ly + lz * lz, Integer.MAX_VALUE), going ? Integer.MAX_VALUE : nearestFirst ? 0 : one.seenTiles});
			}
			toMake.sort((a, b) -> a[3] != b[3] ? Integer.compare(b[3], a[3]) : Integer.compare(a[2], b[2]));
			List<int[]> faces = new ArrayList<>();
			for (int[] one : toMake)
				while (faces.size() < FACES_A_FRAME && wanted(one[1], frame))
					faces.add(new int[] {one[0], one[1], nextFace(one[1], frame)});
			return faces;
		}

		/**
		 * What lies near a slot's lamp is being looked at again this frame (the terrain's hash near it, worked out before
		 * anything of the frame reads it): its picture may be read and made again as the comparison then says.
		 */
		void lookedAt(int slot) {
			slots[slot].rehash = false;
			slots[slot].waiting = false;
		}

		/** Whether a face of a slot's picture is to be made this frame: one begun and going on, or one to be begun. */
		boolean wanted(int slot, int frame) {
			Slot one = slots[slot];
			if (one.lamp == null || one.waiting || one.rehash)
				return false;
			boolean stale = one.staleByTerrain || one.staleByShapes || one.staleByContent;
			if (one.faces > 0 && one.faces < 6 && !stale)
				return true;
			return (!one.made || stale) && frame - one.madeAt >= one.wait;
		}

		/**
		 * The face of a slot's picture to make this frame (wanted must have said so): the next of one going on, or the first
		 * of one begun now (what was out of date is forgotten: it is made from what is there now).
		 */
		int nextFace(int slot, int frame) {
			Slot one = slots[slot];
			if (one.faces >= 6 || one.faces == 0 || one.staleByTerrain || one.staleByShapes || one.staleByContent) {
				int cause = one.staleByShapes ? CAUSE_SHAPES : one.staleByContent ? CAUSE_TERRAIN : one.staleByTerrain ? CAUSE_SECTION : CAUSE_NEW;
				one.cause = cause;
				begun[cause]++;
				begunByLamp.computeIfAbsent(one.lamp, lamp -> new int[CAUSES])[cause]++;
				one.faces = 0;
				one.made = false;
				one.staleByTerrain = false;
				one.staleByShapes = false;
				one.staleByContent = false;
				one.begunAt = frame;
				// (the volume's high bits are read from the picture's bins: made again once the picture is)
				one.volumeStale = true;
			}
			int face = one.faces++;
			if (one.faces == 6) {
				one.made = true;
				one.madeAt = frame;
			}
			return face;
		}

		/** Whether a slot's picture may be read this frame, as far as the CPU can tell (what lies near it is compared on the GPU). */
		boolean ready(int slot) {
			Slot one = slots[slot];
			return one.lamp != null && one.made && !one.staleByTerrain && !one.waiting && !one.rehash;
		}

		/** Why a slot's picture may not be read this frame (WHY_), as far as the CPU can tell; WHY_READY where it may. */
		int why(int slot) {
			if (slot == NO_SLOT)
				return WHY_NO_SLOT;
			Slot one = slots[slot];
			if (one.lamp == null)
				return WHY_NO_SLOT;
			if (one.waiting || one.rehash)
				return WHY_WAITING;
			return one.made && !one.staleByTerrain ? WHY_READY : WHY_MAKING;
		}

		/** The lamp most often begun again since last asked, said in a few words, and those counts forgotten; "none" for none. */
		String mostBegun() {
			LampKey worst = null;
			int most = 0;
			for (Map.Entry<LampKey, int[]> entry : begunByLamp.entrySet()) {
				int[] counts = entry.getValue();
				int again = counts[CAUSE_SHAPES] + counts[CAUSE_TERRAIN] + counts[CAUSE_SECTION];
				if (again > most) {
					most = again;
					worst = entry.getKey();
				}
			}
			String said = "none";
			if (worst != null) {
				int[] counts = begunByLamp.get(worst);
				said = String.format(java.util.Locale.ROOT, "the lamp at %.2f %.2f %.2f, %d times (shapes %d, terrain %d, a section built %d)", worst.x() / 16.0,
					worst.y() / 16.0, worst.z() / 16.0, most, counts[CAUSE_SHAPES], counts[CAUSE_TERRAIN], counts[CAUSE_SECTION]);
			}
			begunByLamp.clear();
			return said;
		}
	}

	// ---- the GPU's side

	/** A set of shapes as the tracer holds them: their corners' address and count, their anchor, whether they stop lamps' light. */
	record ShapeSet(long corners, int quads, double anchorX, double anchorY, double anchorZ, boolean stopsLamps, boolean moves) {}

	/** Makes a buffer with memory of its own, closed with the tracer (TracedSun.buffer). */
	interface BufferMaker {
		VulkanDevice.Buffer make(String label, long bytes, int usage, boolean hostVisible);
	}

	private static final int USAGE = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	private static final int FRAMES = 3;

	private final VulkanDevice.Buffer frames, maps, terrain, shapes, hashes, readback, jobs, volumes;
	private final long framesAt, readbackAt, jobsAt, jobsAddress, readbackAddress;
	private final VulkanDevice.ComputePipeline pipeline, volumePipeline;
	final Window window = new Window();
	final Slots slots = new Slots();
	/** The frame each slot of the readback was written in (0 for none), so that what it says is read once. */
	private final int[] toldIn = new int[FRAMES];
	/** For each frame in flight: each light's picture that frame, and how many lights the CPU said might be read. */
	private final int[][] toldSlots = new int[FRAMES][LAMPS];
	private final int[] toldLights = new int[FRAMES], toldReady = new int[FRAMES];
	/**
	 * What was done and found in the last frames, for the report: faces of pictures made, sections' bits made again; lights
	 * told of, and of them why their pictures were not read (WHY_, as the CPU said; and, of those it said might be read,
	 * how many the comparison did not believe, by the shapes and by the terrain); the terrain's hash worked out again near
	 * so many pictures, and found changed; frames counted, and frames whose readback was read.
	 */
	private int madeCount, sectionsCount, framesCounted, toldFrames;
	/** The switch MOVERS_IN_PICTURE as it was last frame. */
	private boolean moversWere;
	private long lightsCounted, readyCounted, distrustedShapes, distrustedTerrain, distrustedAny, rehashed, rehashChanged, lightsSeen, volumesBuilt, volumesHeld;
	/** How the lamps' questions at the pixels were answered (HOW_), as the rays counted them, since the report last asked. */
	private final long[] howCounted = new long[COUNT_KINDS];
	private final long[] whyCounted = new long[5];

	LampKeeping(VulkanDevice vulkan, BufferMaker buffers, BufferMaker near, VulkanDevice.DescriptorLayout layout) {
		frames = near.make("traced light: lamps kept, each frame", (long) FRAME_BYTES * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		framesAt = frames.mappedAddress();
		MemoryUtil.memSet(framesAt, 0, (long) FRAME_BYTES * FRAMES);
		maps = buffers.make("traced light: lamps' pictures", (long) SLOTS * NEAR_TEXELS * 4, USAGE, false);
		long gridBytes = (long) PLACES * SECTION_WORDS * 4;
		terrain = buffers.make("traced light: the terrain's grid for lamps", gridBytes, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		shapes = buffers.make("traced light: the shapes' grid for lamps", gridBytes, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		hashes = buffers.make("traced light: what lies near each lamp", (long) HASH_WORDS * 4, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
			false);
		readback = buffers.make("traced light: what the lamps' rays found", (long) TOLD_WORDS * 4 * FRAMES, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, true);
		readbackAt = readback.mappedAddress();
		readbackAddress = readback.deviceAddress();
		MemoryUtil.memSet(readbackAt, 0, (long) TOLD_WORDS * 4 * FRAMES);
		jobs = buffers.make("traced light: lamps' keeping jobs", (long) JOB_BYTES * MOST_JOBS * FRAMES, USAGE, true);
		volumes = buffers.make("traced light: the lamps' volumes", (long) LAMPS * VOLUME_WORDS * 4, USAGE, false);
		jobsAt = jobs.mappedAddress();
		jobsAddress = jobs.deviceAddress();
		// (all of them start as nothing: a grid's bits, the hashes and the pictures' made hashes)
		vulkan.runAndWait(commandBuffer -> {
			vkCmdFillBuffer(commandBuffer, terrain.handle(), 0, VK_WHOLE_SIZE, 0);
			vkCmdFillBuffer(commandBuffer, shapes.handle(), 0, VK_WHOLE_SIZE, 0);
			vkCmdFillBuffer(commandBuffer, hashes.handle(), 0, VK_WHOLE_SIZE, 0);
		});
		ByteBuffer spirv = VulkanShaderCompiler.compileCompute("traced light: lamps kept", KEEPING_SOURCE);
		try {
			pipeline = vulkan.computePipeline("traced light: lamps kept", spirv, layout, 16);
		} finally {
			MemoryUtil.memFree(spirv);
		}
		ByteBuffer volumeSpirv = VulkanShaderCompiler.compileCompute("traced light: lamps' volumes", VOLUME_SOURCE);
		try {
			volumePipeline = vulkan.computePipeline("traced light: lamps' volumes", volumeSpirv, layout, 16);
		} finally {
			MemoryUtil.memFree(volumeSpirv);
		}
	}

	/** The buffer the ray shader's binding 11 is (KeptFrames). */
	VulkanDevice.Buffer frames() {
		return frames;
	}

	/**
	 * A section has been built anew, stored again or let go of (the tracer's book of sections): its bits are out of date,
	 * and what lies near the lamps by it is to be looked at again.
	 */
	void sectionChanged(long key) {
		window.changed(key);
		slots.sectionChanged(key);
	}

	/** The faint lamps' share the setting gives (tracedFaintLamps, by way of TracedSun.setFaintLamps): 0 for every lamp asked. */
	float faintSetting;
	/** Whether this frame's rays count the groups of pixels each light reaches (record said where), to be copied out after them. */
	private boolean countedSeen;

	/**
	 * Recorded after the frame's rays: what they counted of each light (the groups of pixels its reach holds a surface of)
	 * copied from the card's own memory to this frame's region of what the CPU is told, read once the frame's fence has been
	 * waited for (takeTold). Nothing where this frame's rays counted nothing.
	 */
	void afterRays(VkCommandBuffer commandBuffer, MemoryStack stack, int frameSlot) {
		if (!countedSeen)
			return;
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT), null, null);
		org.lwjgl.vulkan.VkBufferCopy.Buffer regions = org.lwjgl.vulkan.VkBufferCopy.calloc(2, stack);
		regions.get(0).srcOffset((long) SEEN * 4).dstOffset(((long) frameSlot * TOLD_WORDS + TOLD_SEEN) * 4).size((long) LAMPS * 4);
		regions.get(1).srcOffset((long) COUNTS * 4).dstOffset(((long) frameSlot * TOLD_WORDS + TOLD_COUNTS) * 4).size((long) COUNT_KINDS * COUNT_SPREAD * 4);
		vkCmdCopyBuffer(commandBuffer, hashes.handle(), readback.handle(), regions);
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
	}

	/** Everything the frame's lamps need before its rays (see the class's notes), recorded after the top-level structure. */
	record Frame(int slot, int number, boolean on, int cameraBlockX, int cameraBlockY, int cameraBlockZ, double cameraX, double cameraY, double cameraZ,
		float[] lightPlaces, int lights) {}

	/** How many lamps' volumes are held and readable, as far as the CPU can tell. */
	private int countHeld() {
		int held = 0;
		for (int s = 0; s < SLOTS; s++)
			held += slots.volumeReadable(s) ? 1 : 0;
		return held;
	}

	/** Whether a section in a lamp's volume is waiting for its bits to be made again (the volume would find it not known). */
	private boolean sectionsPendingNear(Slot one) {
		int[] low = new int[3], high = new int[3];
		double[] at = {one.x, one.y, one.z};
		for (int a = 0; a < 3; a++) {
			low[a] = Math.floorDiv((int) Math.floor(at[a]) - VOLUME_HALF - 2, 16);
			high[a] = Math.floorDiv((int) Math.floor(at[a]) + VOLUME_HALF + 2, 16);
		}
		for (int x = low[0]; x <= high[0]; x++)
			for (int y = low[1]; y <= high[1]; y++)
				for (int z = low[2]; z <= high[2]; z++) {
					long key = SectionKey.pack(x, y, z);
					if (window.holds(key) && window.pending[placeOf(x, y, z)])
						return true;
				}
		return false;
	}

	/** Whether every pixel walks every lamp, as before the lamps were listed by groups of pixels (the switch to compare). */
	static boolean walkEveryLamp() {
		return Boolean.getBoolean(WALK_EVERY_LAMP);
	}

	/**
	 * Takes in what the GPU said of the frame that last used this frame slot (it has finished: the tracer waited for it):
	 * the pictures out of date and why, the lights whose pictures were not believed, and in how many groups of pixels each
	 * light had a surface within its reach. Then puts that region back to nothing for this frame's word.
	 */
	private void takeTold(int frameSlot) {
		long told = readbackAt + (long) frameSlot * TOLD_WORDS * 4;
		int when = toldIn[frameSlot];
		if (when > 0) {
			for (int s = 0; s < SLOTS; s++) {
				int stale = MemoryUtil.memGetInt(told + (TOLD_STALE + s) * 4L);
				if ((stale & STALE_SHAPES) != 0)
					slots.shapesChanged(s, when);
				if ((stale & STALE_REACH) != 0)
					slots.reachChanged(s, when);
				if ((stale & STALE_TERRAIN) != 0) {
					boolean was = slots.slots[s].staleByContent;
					slots.terrainChanged(s, when);
					if (!was && slots.slots[s].staleByContent)
						rehashChanged++;
				}
			}
			for (int i = 0; i < toldLights[frameSlot]; i++) {
				int distrust = MemoryUtil.memGetInt(told + (TOLD_DISTRUST + i) * 4L), seen = MemoryUtil.memGetInt(told + (TOLD_SEEN + i) * 4L);
				if ((distrust & STALE_SHAPES) != 0)
					distrustedShapes++;
				if ((distrust & STALE_TERRAIN) != 0)
					distrustedTerrain++;
				if (distrust != 0)
					distrustedAny++;
				if (seen > 0) {
					lightsSeen++;
					if (toldSlots[frameSlot][i] != NO_SLOT)
						slots.seen(toldSlots[frameSlot][i], when, seen);
				}
			}
			readyCounted += toldReady[frameSlot];
			for (int k = 0; k < COUNT_KINDS * COUNT_SPREAD; k++) {
				long value = MemoryUtil.memGetInt(told + (TOLD_COUNTS + k) * 4L) & 0xFFFFFFFFL;
				if (k == SHAPE_LARGEST)
					howCounted[k] = Math.max(howCounted[k], value);
				else
					howCounted[k % COUNT_KINDS] += value;
			}
			toldFrames++;
		}
		MemoryUtil.memSet(told, 0, TOLD_WORDS * 4L);
		toldIn[frameSlot] = 0;
	}

	/**
	 * Records this frame's keeping: what the GPU said three frames ago, the window and the lamps' slots, the sections' bits
	 * made again, the terrain's hash near the lamps where a section near them has changed, the shapes' grid and hashes, the
	 * comparison, and the pictures to make; and writes what the ray shader is told this frame. Returns whether anything was
	 * recorded that the rays must wait for (then the caller puts a barrier before them).
	 *
	 * @param rays     the ray shader's pipeline (it makes the pictures, MODE_NEAR), with the set bound to it
	 * @param push     the frame's push constants as the rays have them (changed here for each picture, and put back)
	 */
	boolean record(VkCommandBuffer commandBuffer, MemoryStack stack, Frame frame, VulkanDevice.DescriptorSet set, StructureBook<?, TracedSun.Held> sections,
		StructureBook<?, TracedSun.Held> moving, List<ShapeSet> shapeSets, VulkanDevice.ComputePipeline rays, ByteBuffer push) {
		long region = framesAt + (long) frame.slot() * FRAME_BYTES;
		takeTold(frame.slot());
		slots.remakeOnSectionChange = Boolean.getBoolean(REMAKE_ON_SECTION_CHANGE);
		// (where the rays tell what they found, which the groups of pixels' lists of lamps count into whether the lamps are
		// kept or not; and whether every pixel is to walk every lamp, the switch to compare)
		MemoryUtil.memPutLong(region + 64, 0);
		// (the lights' volumes and where the rays count how each lamp was answered: none until this frame's keeping says)
		MemoryUtil.memPutLong(region + 80, volumes.deviceAddress());
		MemoryUtil.memPutLong(region + 88, 0);
		MemoryUtil.memPutInt(region + 72, (walkEveryLamp() ? FLAG_WALK_ALL : 0) | (Boolean.getBoolean(QUERY_FROM_SPHERE) ? FLAG_FROM_SPHERE : 0)
			| (Boolean.getBoolean(WALK_UNKEPT) ? FLAG_WALK_UNKEPT : 0) | (Boolean.getBoolean(SHAPES_BY_BOX) ? FLAG_SHAPES_BY_BOX : 0)
			| (Boolean.getBoolean(NO_FITTING_BIT) ? FLAG_NO_FITTING_BIT : 0) | (countingOn() ? FLAG_WHY : 0) | (volumesOn() ? FLAG_VOLUMES : 0)
			| (Boolean.getBoolean(MOVERS_IN_PICTURE) ? FLAG_MOVERS_IN : 0));
		MemoryUtil.memPutFloat(region + 76, faintShare(faintSetting));
		toldLights[frame.slot()] = 0;
		toldReady[frame.slot()] = 0;
		countedSeen = false;
		if (!frame.on() || frame.lights() <= 0) {
			// (Nothing is kept this frame. What changes meanwhile is still told, sectionChanged: the sections waiting to be
			// made again and the terrain near the lamps to be looked at again are known when the keeping is back.)
			MemoryUtil.memPutInt(region + 44, 0);
			for (int i = 0; i < LAMPS; i++)
				MemoryUtil.memPutInt(region + LAMP_ENTRIES + i * 16L + 12, 0);
			slots.endFrame();
			return false;
		}
		int centreX = Math.floorDiv(frame.cameraBlockX(), 16), centreY = Math.floorDiv(frame.cameraBlockY(), 16), centreZ = Math.floorDiv(frame.cameraBlockZ(), 16);
		boolean moved = !window.placed || centreX != window.centreX || centreY != window.centreY || centreZ != window.centreZ;
		window.moveTo(centreX, centreY, centreZ);
		if (moved)
			slots.allVolumesStale();
		// the window's first block
		int originX = (centreX - WINDOW_REACH) * 16, originY = (centreY - WINDOW_REACH) * 16, originZ = (centreZ - WINDOW_REACH) * 16;

		// the lamps: their slots, and for each slot whether what lies near it is to be worked out again first
		int lights = Math.min(frame.lights(), LAMPS);
		int[] slotOf = new int[lights];
		LampKey[] keyOf = new LampKey[lights];
		for (int i = 0; i < lights; i++) {
			float lx = frame.lightPlaces()[i * 4], ly = frame.lightPlaces()[i * 4 + 1], lz = frame.lightPlaces()[i * 4 + 2], reach = frame.lightPlaces()[i * 4 + 3];
			slotOf[i] = NO_SLOT;
			// (a light terrain does not stop is given no reach, and sent no ray: TracedSun's shadowless lights)
			if (reach <= 0)
				continue;
			double x = frame.cameraX() + lx, y = frame.cameraY() + ly, z = frame.cameraZ() + lz;
			keyOf[i] = LampKey.of(x, y, z, reach);
			slotOf[i] = slots.slotFor(keyOf[i], x, y, z, frame.number());
		}
		long jobsRegion = jobsAt + (long) frame.slot() * MOST_JOBS * JOB_BYTES;
		int jobCount = 0;
		int[] least = {0, 0, 0}, most = {WINDOW * 16 - 1, WINDOW * 16 - 1, WINDOW * 16 - 1};

		// the sections whose bits are made again this frame, and their neighbours whose quads are marked again (see Window)
		long[] chosen = window.chosen(SECTIONS_A_FRAME);
		it.unimi.dsi.fastutil.longs.LongOpenHashSet marked = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
		int clears = 0;
		List<Long> done = new ArrayList<>();
		for (long key : chosen) {
			// (each is a clear and its own quads; its neighbours' after, once each: room for all of it, or it waits)
			int wanted = 1 + jobsFor(sections.builtFor(key));
			for (int dx = -1; dx <= 1; dx++)
				for (int dy = -1; dy <= 1; dy++)
					for (int dz = -1; dz <= 1; dz++)
						if (dx != 0 || dy != 0 || dz != 0)
							wanted += jobsFor(sections.builtFor(SectionKey.pack(SectionKey.x(key) + dx, SectionKey.y(key) + dy, SectionKey.z(key) + dz)));
			if (jobCount + wanted + 64 > MOST_JOBS / 2)
				break;
			putJob(jobsRegion + (long) jobCount++ * JOB_BYTES, JOB_CLEAR, 0, 0, false, 0, terrain.deviceAddress(), least, most,
				placeOf(SectionKey.x(key), SectionKey.y(key), SectionKey.z(key)), null);
			clears++;
			done.add(key);
		}
		boolean[] terrainFull = {false};
		for (long key : done)
			for (int dx = -1; dx <= 1; dx++)
				for (int dy = -1; dy <= 1; dy++)
					for (int dz = -1; dz <= 1; dz++) {
						long one = SectionKey.pack(SectionKey.x(key) + dx, SectionKey.y(key) + dy, SectionKey.z(key) + dz);
						if (window.holds(one) && marked.add(one))
							jobCount = sectionJobs(jobsRegion, jobCount, one, sections.builtFor(one), originX, originY, originZ, terrainFull);
					}
		// (made only if every quad they wanted was listed: the room asked for above is more than they can take, so this is
		// a guard, and they wait for the next frame if it is ever wanted)
		if (!terrainFull[0]) {
			for (long key : done)
				window.made(key);
			sectionsCount += done.size();
		}

		// The terrain near each picture of a light this frame whose sections have changed since it was last looked at (or a
		// new lamp's): its hash worked out again, into the picture's word, which is first put back to nothing. Not while a
		// section near it is waiting to be built: the rays' world does not hold what it will hold, and the picture is not
		// read (its rays sent whole) until it is. (open item RT28)
		int[] jobsSoFar = {jobCount};
		List<Integer> rehashing = slots.lookAt(slotOf, sections::waiting, s -> {
			long[] near = slots.sectionsNear(s);
			int wanted = 0;
			for (long key : near)
				wanted += jobsFor(sections.builtFor(key));
			if (jobsSoFar[0] + wanted + 64 >= MOST_JOBS)
				return false;
			Slot one = slots.slots[s];
			float[] lamp = {keyPlace(one.lamp.x(), originX), keyPlace(one.lamp.y(), originY), keyPlace(one.lamp.z(), originZ)};
			for (long key : near)
				jobsSoFar[0] = terrainJobs(jobsRegion, jobsSoFar[0], s, key, sections.builtFor(key), originX, originY, originZ, lamp);
			return true;
		});
		jobCount = jobsSoFar[0];
		rehashed += rehashing.size();
		int terrainMarks = jobCount - clears;

		// the shapes and the moving structures, into the shapes' grid made afresh, their quads hashed into the lamps near them
		int shapesFrom = jobCount;
		boolean[] full = {false};
		for (ShapeSet set1 : shapeSets) {
			if (!set1.stopsLamps() || set1.quads() <= 0)
				continue;
			float[] rows = {1, 0, 0, (float) (set1.anchorX() - originX), 0, 1, 0, (float) (set1.anchorY() - originY), 0, 0, 1, (float) (set1.anchorZ() - originZ)};
			for (int first = 0; first < set1.quads(); first += QUADS_A_JOB) {
				if (jobCount >= MOST_JOBS - 1) {
					full[0] = true;
					break;
				}
				putJob(jobsRegion + (long) jobCount * JOB_BYTES, JOB_CORNERS, first, Math.min(QUADS_A_JOB, set1.quads() - first), true, set1.corners(),
					shapes.deviceAddress(), least, most, 0, rows);
				// (the creatures' quads told apart: MOVERS)
				if (set1.moves())
					MemoryUtil.memPutInt(jobsRegion + (long) jobCount * JOB_BYTES + 12, 2);
				jobCount++;
			}
		}
		int[] count = {jobCount};
		moving.forEachShown((key, one, where) -> {
			if (where == null)
				return;
			float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
			float[] rotation = where.rotation(), rows = new float[12];
			double[] at = {where.x() - originX, where.y() - originY, where.z() - originZ};
			for (int row = 0; row < 3; row++) {
				for (int column = 0; column < 3; column++)
					rows[row * 4 + column] = rotation[row * 3 + column] * scale;
				rows[row * 4 + 3] = (float) (at[row] + TerrainVertex.POSITION_MIN * (rotation[row * 3] + rotation[row * 3 + 1] + rotation[row * 3 + 2]));
			}
			count[0] = quadJobs(jobsRegion, count[0], one.meshAddress, one.meshQuads, rows, true, full);
			count[0] = quadJobs(jobsRegion, count[0], one.tintAddress, one.tintedQuads, rows, true, full);
		});
		jobCount = count[0];
		if (full[0]) {
			// (a shape or a moving structure not marked would be passed through: nothing is believed beyond the spheres this
			// frame; and the hashes near the lamps are short of its quads, so no picture is believed either)
			for (int i = 0; i < STATES; i++)
				MemoryUtil.memPutInt(region + STATE_WORDS + i * 4L, 0);
		}
		int shapeMarks = jobCount - shapesFrom;
		putJob(jobsRegion + (long) jobCount++ * JOB_BYTES, JOB_COMPARE, 0, 0, false, readbackAddress + (long) frame.slot() * TOLD_WORDS * 4, 0, least, most, 0, null);
		toldIn[frame.slot()] = frame.number();

		// the pictures to make (chooseFaces: those of lamps lighting the most of the screen first, none for a lamp lighting
		// nothing to be seen)
		List<int[]> faces = slots.chooseFaces(slotOf, frame.lightPlaces(), lights, frame.number(), Boolean.getBoolean(PICTURES_NEAREST_FIRST));
		madeCount += faces.size();

		// what the shaders are told
		MemoryUtil.memPutLong(region, maps.deviceAddress());
		MemoryUtil.memPutLong(region + 8, terrain.deviceAddress());
		MemoryUtil.memPutLong(region + 16, shapes.deviceAddress());
		MemoryUtil.memPutLong(region + 24, hashes.deviceAddress());
		MemoryUtil.memPutInt(region + 32, centreX);
		MemoryUtil.memPutInt(region + 36, centreY);
		MemoryUtil.memPutInt(region + 40, centreZ);
		MemoryUtil.memPutInt(region + 44, 1);
		MemoryUtil.memPutInt(region + 48, frame.cameraBlockX() - originX);
		MemoryUtil.memPutInt(region + 52, frame.cameraBlockY() - originY);
		MemoryUtil.memPutInt(region + 56, frame.cameraBlockZ() - originZ);
		MemoryUtil.memPutInt(region + 60, lights);
		int ready = 0;
		boolean volumesWanted = volumesOn() && !full[0];
		// (the volumes to make this frame: kept, and made again only once something they were made from has changed)
		List<int[]> builds = volumesWanted ? slots.chooseVolumes(slotOf, lights, frame.number(), s -> sectionsPendingNear(slots.slots[s])) : List.of();
		volumesBuilt += builds.size();
		boolean movers = Boolean.getBoolean(MOVERS_IN_PICTURE);
		// (the switch turned: every lamp's hash changes and its picture is made again, which is no sign of shapes moving)
		if (movers != moversWere) {
			slots.forgetApart(frame.number());
			moversWere = movers;
		}
		for (int i = 0; i < LAMPS; i++) {
			long lamp = region + LAMP_ENTRIES + i * 16L, at = region + LAMP_PLACES + i * 16L;
			int slot = i < lights ? slotOf[i] : NO_SLOT;
			boolean readable = slot != NO_SLOT && slots.ready(slot) && !full[0];
			int why = slot == NO_SLOT ? WHY_NO_SLOT : full[0] ? WHY_FULL : slots.why(slot);
			MemoryUtil.memPutInt(lamp, slot);
			MemoryUtil.memPutInt(lamp + 4, (readable ? ENTRY_READY : 0) | (slot != NO_SLOT && slots.apart(slot, movers) ? ENTRY_APART : 0));
			MemoryUtil.memPutInt(lamp + 8, why);
			// (its volume, where one is held for it and not out of date as far as the CPU can tell: the shapes in its reach are
			// compared on the GPU, the comparison's TRUST_VOLUME)
			boolean volume = volumesWanted && readable && i < lights && keyOf[i] != null && slots.volumeReadable(slot);
			MemoryUtil.memPutInt(lamp + 12, volume ? 1 : 0);
			toldSlots[frame.slot()][i] = slot;
			if (i < lights && keyOf[i] != null) {
				lightsCounted++;
				whyCounted[readable ? WHY_READY : why]++;
				ready += readable ? 1 : 0;
				// (where the light's picture is known to be, to a sixteenth of a block: what the shapes near it are measured
				// from, so that they measure the same however the light's place was rounded on its way here)
				MemoryUtil.memPutFloat(at, keyPlace(keyOf[i].x(), originX));
				MemoryUtil.memPutFloat(at + 4, keyPlace(keyOf[i].y(), originY));
				MemoryUtil.memPutFloat(at + 8, keyPlace(keyOf[i].z(), originZ));
				MemoryUtil.memPutFloat(at + 12, HASH_REACH);
			} else {
				MemoryUtil.memPutFloat(at + 12, -1);
			}
		}
		toldLights[frame.slot()] = lights;
		toldReady[frame.slot()] = ready;
		volumesHeld += countHeld();
		if (!full[0]) {
			boolean[] known = window.known();
			for (int place = 0; place < STATES; place++)
				MemoryUtil.memPutInt(region + STATE_WORDS + place * 4L, place < PLACES && known[place] ? 1 : 0);
		}
		slots.endFrame();

		// the work: clears, then marks and the terrain's hashes, then the comparison, then the pictures
		LongPush work = new LongPush(stack);
		VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
		// (between one compute step and the next: a transfer access may not be named with only the compute stage, as the
		// validation layer said; the fills before them are made visible by the barrier after the clears)
		VkMemoryBarrier.Buffer betweenSteps = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
		vkCmdFillBuffer(commandBuffer, shapes.handle(), 0, VK_WHOLE_SIZE, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), 0, (long) LAMPS * 4, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) REACH_NOW * 4, (long) LAMPS * 4, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) MOVERS * 4, (long) LAMPS * 4, 0);
		// (the creatures' boxes: each light's least corner the most a float can be, its most corner nothing)
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) MOVER_BOX * 4, (long) LAMPS * 12, 0x7F7FFFFF);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) (MOVER_BOX + 3 * LAMPS) * 4, (long) LAMPS * 12, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) SEEN * 4, (long) LAMPS * 4, 0);
		// (where the rays count the groups of pixels each light's reach holds a surface of, copied out after them: afterRays)
		MemoryUtil.memPutLong(region + 64, hashes.deviceAddress() + (long) SEEN * 4);
		countedSeen = true;
		// (and how each lamp's question at each pixel is answered, counted by the rays: TracedSun's countGroup)
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) COUNTS * 4, (long) COUNT_KINDS * COUNT_SPREAD * 4, 0);
		MemoryUtil.memPutLong(region + 88, hashes.deviceAddress() + (long) COUNTS * 4);
		// (a picture begun this frame begins with no texel marked in its bins: makeNear marks them as it is made)
		for (int[] one : faces)
			if (one[2] == 0)
				vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) (BINS + one[1] * BIN_WORDS) * 4, (long) BIN_WORDS * 4, 0);
		for (int s : rehashing)
			vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) (TERRAIN_NOW + s) * 4, 4, 0);
		vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.handle());
		vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline.layout(), 0, stack.longs(set.handle()), null);
		long firstJob = jobsAddress + (long) frame.slot() * MOST_JOBS * JOB_BYTES;
		if (clears > 0) {
			vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, work.of(firstJob, 0, frame.slot()));
			vkCmdDispatch(commandBuffer, clears, 1, 1);
		}
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier,
			null, null);
		if (terrainMarks + shapeMarks > 0) {
			vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, work.of(firstJob, clears, frame.slot()));
			vkCmdDispatch(commandBuffer, terrainMarks + shapeMarks, 1, 1);
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, betweenSteps, null, null);
		}
		vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, work.of(firstJob, jobCount - 1, frame.slot()));
		vkCmdDispatch(commandBuffer, 1, 1, 1);
		// (what the comparison wrote, for the CPU to read once the frame's fence has been waited for)
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
		if (!faces.isEmpty()) {
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, betweenSteps, null, null);
			vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, rays.handle());
			vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, rays.layout(), 0, stack.longs(set.handle()), null);
			ByteBuffer making = stack.malloc(push.remaining());
			MemoryUtil.memCopy(MemoryUtil.memAddress(push), MemoryUtil.memAddress(making), push.remaining());
			for (int[] one : faces) {
				int i = one[0];
				making.putFloat(0, one[2]).putInt(20, one[1]).putInt(24, i).putInt(28, MODE_NEAR);
				making.putFloat(32, frame.lightPlaces()[i * 4]).putFloat(36, frame.lightPlaces()[i * 4 + 1]).putFloat(40, frame.lightPlaces()[i * 4 + 2]);
				vkCmdPushConstants(commandBuffer, rays.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, making);
				vkCmdDispatch(commandBuffer, NEAR_SIZE / 8, NEAR_SIZE / 8, 1);
			}
		}
		// The lights' volumes, from the grids made above, the comparison's word and the pictures' bins: VOLUME_PARTS groups a
		// light, those with none to make leaving at once. (The caller puts a barrier between this and the rays.)
		if (!builds.isEmpty()) {
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, betweenSteps, null, null);
			vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, volumePipeline.handle());
			vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, volumePipeline.layout(), 0, stack.longs(set.handle()), null);
			for (int[] one : builds) {
				vkCmdPushConstants(commandBuffer, volumePipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, work.of(0, one[0], frame.slot()));
				vkCmdDispatch(commandBuffer, 1, VOLUME_PARTS, 1);
			}
		}
		framesCounted++;
		return true;
	}

	/** The push constants of the keeping shader: the jobs' address, the first job, the frame's region. */
	private static final class LongPush {
		private final ByteBuffer bytes;

		LongPush(MemoryStack stack) {
			bytes = stack.malloc(16);
		}

		ByteBuffer of(long jobsAddress, int first, int frameAt) {
			bytes.putLong(0, jobsAddress).putInt(8, first).putInt(12, frameAt);
			return bytes;
		}
	}

	/** How many jobs a section's quads take (0 for none: not built, or nothing in it). */
	private static int jobsFor(TracedSun.Held one) {
		if (one == null)
			return 0;
		return (one.meshQuads + QUADS_A_JOB - 1) / QUADS_A_JOB + (one.tintedQuads + QUADS_A_JOB - 1) / QUADS_A_JOB;
	}

	/**
	 * Lists the jobs that mark a section's quads (its solid quads and those with holes, then its stained glass: every quad its
	 * structure is built from) into the terrain's grid, its packed places taken to blocks as TracedSun.placeSection takes
	 * them, from the window's first block in place of the camera.
	 */
	private int sectionJobs(long region, int count, long key, TracedSun.Held one, int originX, int originY, int originZ, boolean[] full) {
		if (one == null)
			return count;
		float[] rows = sectionRows(key, originX, originY, originZ);
		count = quadJobs(region, count, one.meshAddress, one.meshQuads, rows, false, full, terrain.deviceAddress());
		return quadJobs(region, count, one.tintAddress, one.tintedQuads, rows, false, full, terrain.deviceAddress());
	}

	/** A section's three rows: its packed place (0 to 1 over -2 to 18 blocks) to blocks from the window's first block. */
	static float[] sectionRows(long key, int originX, int originY, int originZ) {
		float scale = TerrainVertex.POSITION_MAX - TerrainVertex.POSITION_MIN;
		return new float[] {scale, 0, 0, SectionKey.x(key) * 16 - originX + TerrainVertex.POSITION_MIN, 0, scale, 0, SectionKey.y(key) * 16 - originY + TerrainVertex.POSITION_MIN,
			0, 0, scale, SectionKey.z(key) * 16 - originZ + TerrainVertex.POSITION_MIN};
	}

	private int quadJobs(long region, int count, long vertices, int quads, float[] rows, boolean hashed, boolean[] full) {
		return quadJobs(region, count, vertices, quads, rows, hashed, full, shapes.deviceAddress());
	}

	/** Lists the jobs that mark a run of packed quads into a grid, QUADS_A_JOB at a time; says in {@code full} if there was not room. */
	private static int quadJobs(long region, int count, long vertices, int quads, float[] rows, boolean hashed, boolean[] full, long grid) {
		if (vertices == 0 || quads <= 0)
			return count;
		int[] least = {0, 0, 0}, most = {WINDOW * 16 - 1, WINDOW * 16 - 1, WINDOW * 16 - 1};
		for (int first = 0; first < quads; first += QUADS_A_JOB) {
			if (count >= MOST_JOBS - 1) {
				full[0] = true;
				return count;
			}
			putJob(region + (long) count++ * JOB_BYTES, JOB_PACKED, first, Math.min(QUADS_A_JOB, quads - first), hashed, vertices, grid, least, most, 0, rows);
		}
		return count;
	}

	/**
	 * Lists the jobs that hash a section's quads near one picture's lamp into the picture's word of the terrain near it
	 * (JOB_TERRAIN): its solid quads and those with holes, then its stained glass, QUADS_A_JOB at a time.
	 */
	private static int terrainJobs(long region, int count, int slot, long key, TracedSun.Held one, int originX, int originY, int originZ, float[] lamp) {
		if (one == null)
			return count;
		float[] rows = sectionRows(key, originX, originY, originZ);
		int[] section = {SectionKey.x(key), SectionKey.y(key), SectionKey.z(key)};
		count = terrainRun(region, count, slot, one.meshAddress, one.meshQuads, one.holedFirst / 4, false, section, rows, lamp);
		return terrainRun(region, count, slot, one.tintAddress, one.tintedQuads, 0, true, section, rows, lamp);
	}

	private static int terrainRun(long region, int count, int slot, long vertices, int quads, int holedFrom, boolean tinted, int[] section, float[] rows, float[] lamp) {
		if (vertices == 0 || quads <= 0)
			return count;
		for (int first = 0; first < quads; first += QUADS_A_JOB)
			putTerrainJob(region + (long) count++ * JOB_BYTES, slot, first, Math.min(QUADS_A_JOB, quads - first), vertices, holedFrom, tinted, section, rows, lamp);
		return count;
	}

	/** Writes one job that hashes terrain near a picture's lamp (the keeping shader's Job, as JOB_TERRAIN reads it). */
	static void putTerrainJob(long at, int slot, int first, int quads, long vertices, int holedFrom, boolean tinted, int[] section, float[] rows, float[] lamp) {
		MemoryUtil.memPutInt(at, JOB_TERRAIN);
		MemoryUtil.memPutInt(at + 4, first);
		MemoryUtil.memPutInt(at + 8, quads);
		MemoryUtil.memPutInt(at + 12, slot);
		MemoryUtil.memPutLong(at + 16, vertices);
		MemoryUtil.memPutInt(at + 24, holedFrom);
		MemoryUtil.memPutInt(at + 28, tinted ? 1 : 0);
		for (int a = 0; a < 3; a++) {
			MemoryUtil.memPutInt(at + 32 + a * 4L, section[a]);
			MemoryUtil.memPutFloat(at + 48 + a * 4L, lamp[a]);
		}
		MemoryUtil.memPutInt(at + 44, 0);
		MemoryUtil.memPutFloat(at + 60, HASH_REACH);
		for (int i = 0; i < 12; i++)
			MemoryUtil.memPutFloat(at + 64 + i * 4L, rows[i]);
	}

	/** Writes one job (the keeping shader's Job). */
	static void putJob(long at, int kind, int first, int quads, boolean hashed, long vertices, long grid, int[] least, int[] most, int clearPlace, float[] rows) {
		MemoryUtil.memPutInt(at, kind);
		MemoryUtil.memPutInt(at + 4, first);
		MemoryUtil.memPutInt(at + 8, quads);
		MemoryUtil.memPutInt(at + 12, hashed ? 1 : 0);
		MemoryUtil.memPutLong(at + 16, vertices);
		MemoryUtil.memPutLong(at + 24, grid);
		MemoryUtil.memPutInt(at + 32, least[0]);
		MemoryUtil.memPutInt(at + 36, least[1]);
		MemoryUtil.memPutInt(at + 40, least[2]);
		MemoryUtil.memPutInt(at + 44, clearPlace);
		MemoryUtil.memPutInt(at + 48, most[0]);
		MemoryUtil.memPutInt(at + 52, most[1]);
		MemoryUtil.memPutInt(at + 56, most[2]);
		MemoryUtil.memPutInt(at + 60, 0);
		for (int i = 0; i < 12; i++)
			MemoryUtil.memPutFloat(at + 64 + i * 4L, rows == null ? 0 : rows[i]);
	}

	private double howAll() {
		double all = 0;
		for (int k = HOW_VOLUME; k <= HOW_WHOLE; k++)
			all += howCounted[k];
		return all;
	}

	/**
	 * Why the lamps' questions asked by queries could not be answered more cheaply, a frame, as the rays counted them
	 * (only with the switch WHY); and the shapes' grid as the keeping shader counted it. Empty without the switch.
	 */
	private String whyStats(double told) {
		if (!countingOn())
			return "; the lamps' questions not counted (aetheris.lampWhy true counts them, and costs)";
		double queried = Math.max(howCounted[HOW_QUERY], 1);
		String how = String.format(java.util.Locale.ROOT, "; of %,.0f lamps' questions at the pixels a frame, answered by the volume alone %.1f%%, the fitting's "
			+ "picture %.1f%%, the picture and the volume %.1f%%, a walk %.1f%%, a query %.1f%%, the whole ray %.1f%%", howAll() / told, howShare(HOW_VOLUME),
			howShare(HOW_PICTURE), howShare(HOW_BEYOND), howShare(HOW_WALK), howShare(HOW_QUERY), howShare(HOW_WHOLE));
		java.util.function.IntFunction<String> share = k -> String.format(java.util.Locale.ROOT, "%.1f%%", 100.0 * howCounted[k] / queried);
		return how + String.format(java.util.Locale.ROOT,
			"; why asked by a query (of those asked so): the walk stopped at the terrain at the lamp %s, between %s, at the pixel %s; at the shapes at the lamp %s, "
				+ "between %s, at the pixel %s; at a section not known %s; out of steps %s; the volume: none %s, the end outside or by a side %s, its block not clear "
				+ "%s; the shapes' grid a frame: %,.0f quads marking %,.0f blocks, the largest quad's box %d blocks across",
			share.apply(WHY_TERRAIN_AT_LAMP), share.apply(WHY_TERRAIN_BETWEEN), share.apply(WHY_TERRAIN_AT_PIXEL), share.apply(WHY_SHAPES_AT_LAMP),
			share.apply(WHY_SHAPES_BETWEEN), share.apply(WHY_SHAPES_AT_PIXEL), share.apply(WHY_UNKNOWN), share.apply(WHY_STEPS), share.apply(WHY_NO_VOLUME),
			share.apply(WHY_VOLUME_EDGE), share.apply(WHY_VOLUME_NOT_CLEAR), howCounted[SHAPE_QUADS] / told, howCounted[SHAPE_BLOCKS] / told, howCounted[SHAPE_LARGEST]);
	}

	/** One way of answering's share of the lamps' questions counted, in percent. */
	private double howShare(int how) {
		return 100.0 * howCounted[how] / Math.max(howAll(), 1);
	}

	/**
	 * For the report, since last asked: the pictures and what was made a frame (as it always began, which the dev remote's
	 * report and the card's notes read); then, a frame, of the lights told of, how many had their pictures believed, how
	 * many were being made, waiting for a section near them to be built, not believed by the comparison (the shapes near
	 * them changed, or the terrain), with no picture (a light that moves, or one new), or every one not believed for want of
	 * room for the shapes; the lights with anything on the screen within their reach; pictures begun, by why; the terrain
	 * near pictures looked at again and found changed; and the lamp most often begun again (open item RT28).
	 */
	String stats() {
		int kept = 0;
		for (Slot one : slots.slots)
			if (one.lamp != null && one.made)
				kept++;
		double frames = Math.max(framesCounted, 1), told = Math.max(toldFrames, 1);
		String said = String.format(java.util.Locale.ROOT, "lamps kept: %d pictures, %.2f faces of them made and %.1f sections' bits made a frame", kept,
			madeCount / frames, sectionsCount / frames);
		said += String.format(java.util.Locale.ROOT,
			"; of %.1f lights a frame: %.1f believed, %.1f being made, %.1f waiting for a section built near them, %.1f not believed by the shapes near them and "
				+ "%.1f by the terrain, %.1f with no picture (moving or new), %.1f all for want of room; %.1f with a surface on the screen in reach; pictures begun: "
				+ "%d new, %d shapes changed, %d terrain changed, %d a section built (the switch); terrain near pictures looked at again %.2f a frame, found "
				+ "changed %d times; most begun again: %s; %d lamps with their shapes apart%s; volumes %.1f held, %.2f made a frame (%,d blocks swept each)",
			lightsCounted / frames, (readyCounted - distrustedAny) / told, whyCounted[WHY_MAKING] / frames, whyCounted[WHY_WAITING] / frames, distrustedShapes / told,
			distrustedTerrain / told, whyCounted[WHY_NO_SLOT] / frames, whyCounted[WHY_FULL] / frames, lightsSeen / told, slots.begun[CAUSE_NEW],
			slots.begun[CAUSE_SHAPES], slots.begun[CAUSE_TERRAIN], slots.begun[CAUSE_SECTION], rehashed / frames, rehashChanged, slots.mostBegun(), slots.apartCount(), slots.apartPlaces(),
			volumesHeld / frames, volumesBuilt / frames, VOLUME_CELLS) + whyStats(told);
		madeCount = sectionsCount = framesCounted = toldFrames = 0;
		lightsCounted = readyCounted = distrustedShapes = distrustedTerrain = distrustedAny = rehashed = rehashChanged = lightsSeen = volumesBuilt = volumesHeld = 0;
		java.util.Arrays.fill(howCounted, 0);
		java.util.Arrays.fill(whyCounted, 0);
		java.util.Arrays.fill(slots.begun, 0);
		return said;
	}
}
