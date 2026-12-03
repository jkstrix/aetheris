package com.comedymonkey.aetheris.trace;

import static com.comedymonkey.aetheris.trace.LampArithmetic.keyPlace;
import static com.comedymonkey.aetheris.trace.LampArithmetic.placeOf;
import static org.lwjgl.vulkan.VK10.*;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import com.comedymonkey.aetheris.gfx.vk.Buffer;
import com.comedymonkey.aetheris.gfx.vk.ComputePipeline;
import com.comedymonkey.aetheris.gfx.vk.DescriptorLayout;
import com.comedymonkey.aetheris.gfx.vk.DescriptorSet;
import com.comedymonkey.aetheris.gfx.vk.ShippedSpirv;
import com.comedymonkey.aetheris.gfx.vk.VulkanDevice;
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
 * through them is sent. The shapes' grid is made afresh each frame. (Since the fourth round the walk is made only by the
 * switch {@link #WALK}; in a frame where it will not read the grids they are not fed at all, gridsRead.) A lamp's picture
 * is not believed while a section
 * whose quads may reach into its sphere has changed since the picture was made (then it is made again), nor while the
 * shapes within its sphere are not those it was made with (a sum of their quads' hashes, their corners measured from the
 * lamp to a 64th of a block, compared on the GPU every frame:
 * a creature walking past a lamp has its ray sent whole that frame). A lamp that moves (another mod's light carried about)
 * is never kept. With the switch {@code aetheris.lampRaysEveryPixel} (the dev remote's {@code prop
 * aetheris.lampRaysEveryPixel true}, read every frame) nothing here runs and every ray is sent whole, as before, to compare.
 */
public final class LampKeeping {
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
	 * And for each light, whether a creature (a thing that moves: the entities' set, the player among them) comes within its
	 * sphere this frame (MOVERS, put back to nothing each frame): its picture is made without them, and they are asked of
	 * by a ray of their own (the comparison's TRUST_MOVERS). (The LAMPS and SLOTS words before it held the shapes' hashes
	 * within the lamps' volumes, which are gone, open item RT30: they are left unused, so that what the ray shader reads
	 * after them is where it was.)
	 */
	static final int MOVERS = SEEN + 2 * LAMPS + SLOTS;
	/**
	 * And the box round those creatures' quads near each light (MOVER_BOX: three numbers a light for the least corner, then
	 * three a light for the most, from 3 x LAMPS on, in blocks from the window's first block, as a float's bits; put back
	 * each frame, the least corners to the most a float can be and the most to nothing): a ray that does not come near the box is not asked of them. On the card the player
	 * standing within two lamps' spheres cost every pixel those lamps lit a query of its own, 1.0 ms.
	 */
	static final int MOVER_BOX = MOVERS + LAMPS;
	/**
	 * And (LMP19) which lights have Flywheel's parts within OWN_MOVERS_NEAR of them this frame: two words, a bit a light
	 * (light i's bit i % 32 of word i / 32), put back to nothing each frame and set by the keeping shader as it goes through
	 * the parts' quads, which it does for the hashes anyway. See OWN_MOVERS_REACH for what the rays do with it.
	 */
	static final int OWN_MOVERS = MOVER_BOX + 6 * LAMPS;
	/**
	 * And (LMP8), with lamps resampled (ResampledLamps.ON), a word for each picture's slot: the frame, 1 to 256 (0 none), its
	 * lamp's rays last met glass that coloured them, written by the ray shader and read by it in the frames after, so that
	 * such a lamp keeps exact rays (RT18). By the slot, which stays with a lamp where its number in the frame's list may not;
	 * never put back (a mark holds ResampledLamps.GLASS_FRAMES frames by its own number, and starts as nothing with the
	 * buffer). The words are there only with the switch, so that without it the buffer is as it was.
	 */
	static final int GLASS_SEEN = OWN_MOVERS + 2;
	static final int HASH_WORDS = GLASS_SEEN + (ResampledLamps.ON ? SLOTS : 0);
	/**
	 * What the GPU tells the CPU of each frame, a region a frame in flight: for each picture, why it is out of date (1 the
	 * shapes near its lamp, 2 the terrain); for each light, why its picture was not believed though the CPU said it could be
	 * (the same bits); and for each light, how many groups of the frame's pixels have a surface within its reach.
	 */
	static final int TOLD_STALE = 0, TOLD_DISTRUST = SLOTS, TOLD_SEEN = SLOTS + LAMPS, TOLD_WORDS = SLOTS + 2 * LAMPS;
	static final int STALE_SHAPES = 1, STALE_TERRAIN = 2;
	/** The comparison's word a light (TRUST): its picture is to be believed (1). */
	static final int TRUST_PICTURE = 1;
	/**
	 * And (open item RT28, fourth round) a creature within the light's sphere this frame, to be asked of by a ray of its own.
	 * (2 was the lamp's volume's, gone.)
	 */
	static final int TRUST_MOVERS = 4;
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
	/**
	 * How far along a lamp's ray, in blocks from where it starts on the lamp's little ball, Flywheel's parts do not stop it,
	 * for a lamp with any of them near it (LMP19, the owner's decision, option 1). A Create machine with lights of its own (a
	 * lamp on its side, fire glowing in a window) has its spinning parts right beside them: each frame the lamp's rays met
	 * the fan's blades somewhere else, and the shadow they threw swept over the floor and the walls faster than the lamps'
	 * steadying (trace/lamps.comp) could follow, so the light flickered. So a machine's own lights shine past its own moving
	 * parts. Everything else still casts as it did: creatures, block entities, the terrain, and Flywheel's parts farther along
	 * the ray than this (a contraption going past a street lamp still throws its moving shadow). The switch
	 * {@link #OWN_MOVERS_CAST} puts back what was done before.
	 */
	static final float OWN_MOVERS_REACH = 2.0f;
	/**
	 * How near a light a part's quad must come for the light to be marked as having its own moving parts (OWN_MOVERS):
	 * OWN_MOVERS_REACH, and a margin for the ray's start being anywhere on the little ball (0.035 each way from the middle,
	 * so at most 0.061 from it) and, as HASH_REACH has over the sphere, for the light's place being taken to a sixteenth of a
	 * block and for the floats. So any part a ray of an unmarked light could meet within OWN_MOVERS_REACH of its start is near
	 * enough to have marked the light: for a light not marked, nothing is left out of its rays. And it is more than
	 * HASH_REACH, so a part near enough to be in a lamp's picture always marks the lamp (the keeping shader's markQuad).
	 */
	static final float OWN_MOVERS_NEAR = OWN_MOVERS_REACH + 0.07f + (HASH_REACH - NEAR_REACH);
	/** The bit of the rays' mask Flywheel's parts are in (RayScene's MASK_PARTS; the ray shader's comment on the masks). */
	static final int MASK_PARTS = 0x08;
	/**
	 * The switch that puts back what was done before LMP19, a light's own moving parts casting its shadow as anything else
	 * does: {@code -Daetheris.ownMoversCast=true}, or the dev remote's {@code prop aetheris.ownMoversCast true}, read every
	 * frame. With it no light is marked (OWN_MOVERS stays nothing) and the parts' quads are hashed into the lamps near them as
	 * before, so every ray and every picture is what it was.
	 */
	static final String OWN_MOVERS_CAST = "aetheris.ownMoversCast";
	/** A shapes' job's last word of its high row (the keeping shader's one.high.w), for Flywheel's parts left out near a light. */
	static final int OWN_MOVER_JOB = 1;

	/** Whether a light's own moving parts cast its shadow, as before LMP19 (the switch OWN_MOVERS_CAST), read every frame. */
	static boolean ownMoversCast() {
		return Boolean.getBoolean(OWN_MOVERS_CAST);
	}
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
	 * The fourth round's (on the card): a creature near a lamp (the player walking past, a cat sitting under it) is left out
	 * of the lamp's picture and of what the picture is held to, and each ray within its sphere asks the creatures alone, by a
	 * short query of their own: with them in the picture, in the street, the player standing between two lamps had them made
	 * again some ten times a second, each time three frames of whole rays and a picture's 11 million short rays (frame rays
	 * 10.0 to 11.2 ms, against 8.2 with no player). And a lamp whose shapes keep changing while its picture is made, or soon
	 * after (its own fitting turns: the street's warning beacon, made again fifteen times in four seconds, never finished, its
	 * rays whole all the while), has every shape near it so left out and asked apart (a slot's {@code apart}, after
	 * APART_AFTER such changes running).
	 */
	static final int APART_AFTER = 3;
	/** A light's entry's second word (KeptLamp.ready): its picture may be read (1), and its shapes are apart (2). */
	static final int ENTRY_READY = 1, ENTRY_APART = 2;
	/** What may stop a lamp's ray that its picture is made without, for a lamp apart: every shape (entities, block entities, Flywheel's parts). */
	static final int MASK_SHAPES = 0x0E;

	/**
	 * The walk through the grids of blocks, before a kept lamp's ray the picture did not stop is asked by a query: gone by
	 * default since the fourth round, on the card; this switch puts it back (TracedSun's variant with LAMP_WALK). Without it
	 * the ray is asked from the sphere's edge at once, with the same answer. On the card the walk cost far more than the
	 * queries it saved: frame rays in the street 8.04 ms with it, 6.34 without (it proved 2% of the questions clear there);
	 * and on open ground with sixteen torches set out, where it was meant to pay, 5.65 with it and 2.26 without. The card's
	 * own ray queries, which find nothing near quickly, beat a walk block by block. (It was kept for a faint lamp, by the
	 * setting tracedFaintLamps, which took a faint lamp's ray as stopped where the walk could not prove it clear; that cost
	 * more than the rays it spared, RT30, and a faint lamp is now asked in turn instead: review LMP6.)
	 */
	static final String WALK = "aetheris.lampWalk";

	/** Whether the walk is made for every kept lamp's ray (the switch WALK). */
	static boolean walkOn() {
		return Boolean.getBoolean(WALK);
	}
	/**
	 * The faint lamps' share given by the setting at "Faint in Turn" (tracedFaintLamps): a lamp giving a rough pixel less
	 * than this of the light its lamps would give it if nothing stood in the way is asked at one pixel of each two by two a
	 * frame, in turn, and the other three take its answer from that one (review LMP6; the ray shader's lampsInTurn). RT27's
	 * count: 8.9 of a pixel's 13.1 lamps in the model street give less than this.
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

	/**
	 * Whether anything reads the grids of blocks this frame (the terrain's, the shapes', the window's states): the walk for
	 * every kept lamp's ray (walkOn), the one reader left since a faint lamp is asked in turn and not walked (review LMP6).
	 * Otherwise they are not fed (review LMP5): no section's bits are made again, the shapes' grid is not filled, and the
	 * states are not worked out; the shapes' quads are still hashed into the lamps near them.
	 */
	static boolean gridsRead() {
		return walkOn();
	}

	/** Whether the lamps' rays are kept: not when the switch to compare with every ray sent whole is thrown. */
	static boolean on() {
		return !Boolean.getBoolean(SWITCH);
	}

	// ---- the shaders' text

	/**
	 * What the ray shader is given beside its own (TracedSun.SHADER, in the place its file marks for it): what it is told
	 * each frame of the lamps kept, how it reads a lamp's picture, makes one, and proves a ray's stretch clear. The text is
	 * the file shaders/vk/traced_light_lamps.glsl; the numbers are this class's, put in by name (numbered), so that the
	 * shaders and the Java that fills their buffers cannot disagree on them.
	 */
	static final String RAY_SOURCE = numbered(VulkanShaderFiles.read("traced_light_lamps.glsl"));

	/**
	 * The keeping shader: the grids' bits and the shapes' hashes, by jobs the CPU lists ({@link #putJob}), one group of 64
	 * a job. A job clears a section's bits; marks the blocks a run of quads touches (the terrain's packed vertices, or the
	 * shapes' bare corners), each quad's corners taken to blocks from the window's first block by the job's three rows, and
	 * adds each quad's hash to every light whose sphere it comes near; or, last, finds each light whose picture was made
	 * with other shapes near it than lie there now, for the CPU to make it again. The text is the file
	 * shaders/vk/lamps_kept.comp, with this class's numbers put in.
	 */
	public static final String KEEPING_SOURCE = numbered(VulkanShaderFiles.read("lamps_kept.comp"));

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
			.replace("%TRUST_PICTURE%", Integer.toString(TRUST_PICTURE)).replace("%MOVERS%", Integer.toString(MOVERS)).replace("%MOVER_BOX%", Integer.toString(MOVER_BOX))
			.replace("%TRUST_MOVERS%", Integer.toString(TRUST_MOVERS)).replace("%ENTRY_READY%", Integer.toString(ENTRY_READY))
			.replace("%ENTRY_APART%", Integer.toString(ENTRY_APART)).replace("%MASK_SHAPES%", Integer.toString(MASK_SHAPES))
			.replace("%OWN_MOVERS%", Integer.toString(OWN_MOVERS)).replace("%OWN_MOVERS_REACH%", Float.toString(OWN_MOVERS_REACH))
			.replace("%OWN_MOVERS_NEAR%", Float.toString(OWN_MOVERS_NEAR)).replace("%MASK_PARTS%", Integer.toString(MASK_PARTS))
			.replace("%OWN_MOVER_JOB%", Integer.toString(OWN_MOVER_JOB));
	}

	// ---- the GPU's side (the shaders' arithmetic restated for the tests is LampArithmetic's; what is kept account of on the
	// CPU, the window and the slots, LampBook's)

	/**
	 * A set of shapes as the tracer holds them: their corners' address and count, their anchor, whether they stop lamps' light,
	 * whether they are the creatures (told apart: MOVERS), and whether they are Flywheel's parts (which do not cast a light's
	 * shadow near it: OWN_MOVERS, LMP19).
	 */
	record ShapeSet(long corners, int quads, double anchorX, double anchorY, double anchorZ, boolean stopsLamps, boolean moves, boolean parts) {}

	/** Makes a buffer with memory of its own, closed with the tracer (TracedSun.buffer). */
	interface BufferMaker {
		Buffer make(String label, long bytes, int usage, boolean hostVisible);
	}

	private static final int USAGE = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	private static final int FRAMES = 3;

	private final Buffer frames, maps, terrain, shapes, hashes, readback, jobs;
	private final long framesAt, readbackAt, jobsAt, jobsAddress, readbackAddress;
	private final ComputePipeline pipeline;
	final LampBook.Window window = new LampBook.Window();
	final LampBook.Slots slots = new LampBook.Slots();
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
	/** Whether the grids of blocks were fed last frame (gridsRead): when they are fed again, every section's bits are made afresh. */
	private boolean gridsFed;
	private long lightsCounted, readyCounted, distrustedShapes, distrustedTerrain, distrustedAny, rehashed, rehashChanged, lightsSeen;
	private final long[] whyCounted = new long[5];

	LampKeeping(VulkanDevice vulkan, BufferMaker buffers, BufferMaker near, DescriptorLayout layout) {
		frames = near.make("traced light: lamps kept, each frame", (long) FRAME_BYTES * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		framesAt = frames.mappedAddress();
		MemoryUtil.memSet(framesAt, 0, (long) FRAME_BYTES * FRAMES);
		maps = buffers.make("traced light: lamps' pictures", (long) SLOTS * NEAR_TEXELS * TEXEL_BYTES, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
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
		jobsAt = jobs.mappedAddress();
		jobsAddress = jobs.deviceAddress();
		// (all of them start as nothing: a grid's bits, the hashes and the pictures' made hashes)
		vulkan.runAndWait(commandBuffer -> {
			vkCmdFillBuffer(commandBuffer, terrain.handle(), 0, VK_WHOLE_SIZE, 0);
			vkCmdFillBuffer(commandBuffer, shapes.handle(), 0, VK_WHOLE_SIZE, 0);
			vkCmdFillBuffer(commandBuffer, hashes.handle(), 0, VK_WHOLE_SIZE, 0);
		});
		// (built with the mod: ShippedSpirv)
		ByteBuffer spirv = ShippedSpirv.compute("traced light: lamps kept", KEEPING_SOURCE);
		try {
			pipeline = vulkan.computePipeline("traced light: lamps kept", spirv, layout, 16);
		} finally {
			MemoryUtil.memFree(spirv);
		}
	}

	/** The buffer the ray shader's binding 11 is (KeptFrames). */
	Buffer frames() {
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

	/**
	 * Tells the ray shader where this frame's lists of the light grid's cells are (TracedSun's LightCells region, review
	 * LMP4), 0 for none: then no lamp is asked in turn for not being listed. The words at 72 (whether there are lists) and
	 * 80 (where), which were unused since open item RT30; written before record, which leaves them alone.
	 */
	void tellCells(int frameSlot, long address) {
		long region = framesAt + (long) frameSlot * FRAME_BYTES;
		MemoryUtil.memPutInt(region + 72, address != 0 ? 1 : 0);
		MemoryUtil.memPutLong(region + 80, address);
	}

	/**
	 * Whether a kept lamp's picture is asked before its ray is formed, at a pixel certainly beyond its sphere (review LMP12;
	 * the ray shader's keptPicture): the same answers, bit for bit, with no ray's place on the ball, way or end worked out
	 * where the picture stops it. {@code -Daetheris.lampPictureFirst=false} forms every ray first, as before. Read once;
	 * told to the ray shader in the frame's word at 88 (its cells.z), unused since open item RT30.
	 */
	static final boolean PICTURE_FIRST = Boolean.parseBoolean(System.getProperty("aetheris.lampPictureFirst", "true"));

	/**
	 * Whether a lamp's picture keeps each share in sixteen bits, as before review LMP9, or in eight (the default): a share is
	 * made from NEAR_SAMPLES places on the ball and used only as a chance, so 254 steps are off it by at most a fifth of a
	 * percent, and the 64 pictures take 12.6 MB in place of 25.2, a texel's read half the bytes. {@code
	 * -Daetheris.lampPictures16=true} keeps sixteen bits. Read once; told to the ray shader in the frame's word at 92 (its
	 * cells.w), unused since open item RT30.
	 */
	static final boolean WIDE_PICTURES = Boolean.parseBoolean(System.getProperty("aetheris.lampPictures16", "false"));
	/** The bytes a texel of a picture takes. */
	static final int TEXEL_BYTES = WIDE_PICTURES ? 4 : 2;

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
		org.lwjgl.vulkan.VkBufferCopy.Buffer regions = org.lwjgl.vulkan.VkBufferCopy.calloc(1, stack);
		regions.get(0).srcOffset((long) SEEN * 4).dstOffset(((long) frameSlot * TOLD_WORDS + TOLD_SEEN) * 4).size((long) LAMPS * 4);
		vkCmdCopyBuffer(commandBuffer, hashes.handle(), readback.handle(), regions);
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
	}

	/** Everything the frame's lamps need before its rays (see the class's notes), recorded after the top-level structure. */
	record Frame(int slot, int number, boolean on, int cameraBlockX, int cameraBlockY, int cameraBlockZ, double cameraX, double cameraY, double cameraZ,
		float[] lightPlaces, int lights) {}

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
			toldFrames++;
		}
		MemoryUtil.memSet(told, 0, TOLD_WORDS * 4L);
		toldIn[frameSlot] = 0;
	}

	/**
	 * Records this frame's keeping: what the GPU said three frames ago, the window and the lamps' slots, the sections' bits
	 * made again and the shapes' grid (only where anything reads the grids this frame: gridsRead), the terrain's hash near
	 * the lamps where a section near them has changed, the shapes' hashes, the comparison, and the pictures to make; and writes what the ray shader is told this frame. Returns whether anything was
	 * recorded that the rays must wait for (then the caller puts a barrier before them).
	 *
	 * @param rays     the ray shader's pipeline (it makes the pictures, MODE_NEAR), with the set bound to it
	 * @param push     the frame's push constants as the rays have them (changed here for each picture, and put back)
	 */
	boolean record(VkCommandBuffer commandBuffer, MemoryStack stack, Frame frame, DescriptorSet set, StructureBook<?, RayScene.Held> sections,
		StructureBook<?, RayScene.Held> moving, List<ShapeSet> shapeSets, ComputePipeline rays, ByteBuffer push) {
		long region = framesAt + (long) frame.slot() * FRAME_BYTES;
		takeTold(frame.slot());
		// (where the rays tell what they found, which the groups of pixels' lists of lamps count into whether the lamps are
		// kept or not: nowhere until this frame's keeping says; the words at 72 and 80 are the light grid's lists', tellCells,
		// that at 88 whether a lamp's picture is asked first, PICTURE_FIRST, and that at 92 how wide a picture's share is,
		// WIDE_PICTURES)
		MemoryUtil.memPutLong(region + 64, 0);
		float faint = faintShare(faintSetting);
		MemoryUtil.memPutFloat(region + 76, faint);
		MemoryUtil.memPutInt(region + 88, PICTURE_FIRST ? 1 : 0);
		MemoryUtil.memPutInt(region + 92, WIDE_PICTURES ? 1 : 0);
		toldLights[frame.slot()] = 0;
		toldReady[frame.slot()] = 0;
		countedSeen = false;
		if (!frame.on() || frame.lights() <= 0) {
			// (Nothing is kept this frame. What changes meanwhile is still told, sectionChanged: the sections waiting to be
			// made again and the terrain near the lamps to be looked at again are known when the keeping is back.)
			MemoryUtil.memPutInt(region + 44, 0);
			slots.endFrame();
			return false;
		}
		int centreX = Math.floorDiv(frame.cameraBlockX(), 16), centreY = Math.floorDiv(frame.cameraBlockY(), 16), centreZ = Math.floorDiv(frame.cameraBlockZ(), 16);
		window.moveTo(centreX, centreY, centreZ);
		// (whether anything reads the grids this frame: if not, they are not fed; and when they are fed again, every section's
		// bits are made afresh, nothing believed of what was there before)
		boolean feeding = gridsRead();
		if (feeding && !gridsFed)
			window.redoAll();
		gridsFed = feeding;
		// the window's first block
		int originX = (centreX - WINDOW_REACH) * 16, originY = (centreY - WINDOW_REACH) * 16, originZ = (centreZ - WINDOW_REACH) * 16;

		// the lamps: their slots, and for each slot whether what lies near it is to be worked out again first
		int lights = Math.min(frame.lights(), LAMPS);
		int[] slotOf = new int[lights];
		LampBook.LampKey[] keyOf = new LampBook.LampKey[lights];
		for (int i = 0; i < lights; i++) {
			float lx = frame.lightPlaces()[i * 4], ly = frame.lightPlaces()[i * 4 + 1], lz = frame.lightPlaces()[i * 4 + 2], reach = frame.lightPlaces()[i * 4 + 3];
			slotOf[i] = NO_SLOT;
			// (a light terrain does not stop is given no reach, and sent no ray: TracedSun's shadowless lights)
			if (reach <= 0)
				continue;
			double x = frame.cameraX() + lx, y = frame.cameraY() + ly, z = frame.cameraZ() + lz;
			keyOf[i] = LampBook.LampKey.of(x, y, z, reach);
			slotOf[i] = slots.slotFor(keyOf[i], x, y, z, frame.number());
		}
		long jobsRegion = jobsAt + (long) frame.slot() * MOST_JOBS * JOB_BYTES;
		int jobCount = 0;
		int[] least = {0, 0, 0}, most = {WINDOW * 16 - 1, WINDOW * 16 - 1, WINDOW * 16 - 1};
		// (the blocks a shapes' job may mark: none where the grids are not fed, its least beyond its most; its quads still
		// hashed into the lamps near them)
		int[] shapesLeast = feeding ? least : new int[] {0, 0, 0}, shapesMost = feeding ? most : new int[] {-1, -1, -1};

		// the sections whose bits are made again this frame, and their neighbours whose quads are marked again (see Window)
		long[] chosen = feeding ? window.chosen(SECTIONS_A_FRAME) : new long[0];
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
			LampBook.Slot one = slots.slots[s];
			float[] lamp = {keyPlace(one.lamp.x(), originX), keyPlace(one.lamp.y(), originY), keyPlace(one.lamp.z(), originZ)};
			for (long key : near)
				jobsSoFar[0] = terrainJobs(jobsRegion, jobsSoFar[0], s, key, sections.builtFor(key), originX, originY, originZ, lamp);
			return true;
		});
		jobCount = jobsSoFar[0];
		rehashed += rehashing.size();
		int terrainMarks = jobCount - clears;

		// the shapes and the moving structures, into the shapes' grid made afresh (where the grids are fed), their quads hashed
		// into the lamps near them
		int shapesFrom = jobCount;
		boolean[] full = {false};
		// (Flywheel's parts' jobs told apart, LMP19, unless the switch puts back their casting a light's shadow near it: each
		// light they come near is marked in OWN_MOVERS, and they are not hashed into it, its rays and picture leaving them out)
		boolean ownMoversLeftOut = !ownMoversCast();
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
					shapes.deviceAddress(), shapesLeast, shapesMost, 0, rows);
				// (the creatures' quads told apart: MOVERS)
				if (set1.moves())
					MemoryUtil.memPutInt(jobsRegion + (long) jobCount * JOB_BYTES + 12, 2);
				if (set1.parts() && ownMoversLeftOut)
					MemoryUtil.memPutInt(jobsRegion + (long) jobCount * JOB_BYTES + 60, OWN_MOVER_JOB);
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
			count[0] = quadJobs(jobsRegion, count[0], one.meshAddress, one.meshQuads, rows, true, full, shapes.deviceAddress(), shapesLeast, shapesMost);
			count[0] = quadJobs(jobsRegion, count[0], one.tintAddress, one.tintedQuads, rows, true, full, shapes.deviceAddress(), shapesLeast, shapesMost);
		});
		jobCount = count[0];
		if (full[0] && feeding) {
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
		List<int[]> faces = slots.chooseFaces(slotOf, frame.lightPlaces(), lights, frame.number());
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
		for (int i = 0; i < LAMPS; i++) {
			long lamp = region + LAMP_ENTRIES + i * 16L, at = region + LAMP_PLACES + i * 16L;
			int slot = i < lights ? slotOf[i] : NO_SLOT;
			boolean readable = slot != NO_SLOT && slots.ready(slot) && !full[0];
			int why = slot == NO_SLOT ? WHY_NO_SLOT : full[0] ? WHY_FULL : slots.why(slot);
			MemoryUtil.memPutInt(lamp, slot);
			MemoryUtil.memPutInt(lamp + 4, (readable ? ENTRY_READY : 0) | (slot != NO_SLOT && slots.apart(slot) ? ENTRY_APART : 0));
			MemoryUtil.memPutInt(lamp + 8, why);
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
		// (the window's states, which only the walk reads: not worked out where the grids are not fed)
		if (feeding && !full[0]) {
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
		if (feeding)
			vkCmdFillBuffer(commandBuffer, shapes.handle(), 0, VK_WHOLE_SIZE, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), 0, (long) LAMPS * 4, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) MOVERS * 4, (long) LAMPS * 4, 0);
		// (the creatures' boxes: each light's least corner the most a float can be, its most corner nothing)
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) MOVER_BOX * 4, (long) LAMPS * 12, 0x7F7FFFFF);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) (MOVER_BOX + 3 * LAMPS) * 4, (long) LAMPS * 12, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) SEEN * 4, (long) LAMPS * 4, 0);
		// (no light with its own moving parts near it until the parts' quads say so: LMP19)
		vkCmdFillBuffer(commandBuffer, hashes.handle(), (long) OWN_MOVERS * 4, 8, 0);
		// (where the rays count the groups of pixels each light's reach holds a surface of, copied out after them: afterRays)
		MemoryUtil.memPutLong(region + 64, hashes.deviceAddress() + (long) SEEN * 4);
		countedSeen = true;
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
			// (eight bits a share, two texels to a word: each face's words put back to nothing first, for its texels to be added
			// into, WIDE_PICTURES; review LMP9)
			if (!WIDE_PICTURES) {
				long faceBytes = (long) NEAR_SIZE * NEAR_SIZE * TEXEL_BYTES;
				for (int[] one : faces)
					vkCmdFillBuffer(commandBuffer, maps.handle(), ((long) one[1] * NEAR_TEXELS) * TEXEL_BYTES + one[2] * faceBytes, faceBytes, 0);
				vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
					VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT),
					null, null);
			}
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
	private static int jobsFor(RayScene.Held one) {
		if (one == null)
			return 0;
		return (one.meshQuads + QUADS_A_JOB - 1) / QUADS_A_JOB + (one.tintedQuads + QUADS_A_JOB - 1) / QUADS_A_JOB;
	}

	/**
	 * Lists the jobs that mark a section's quads (its solid quads and those with holes, then its stained glass: every quad its
	 * structure is built from) into the terrain's grid, its packed places taken to blocks as RayScene.placeSection takes
	 * them, from the window's first block in place of the camera.
	 */
	private int sectionJobs(long region, int count, long key, RayScene.Held one, int originX, int originY, int originZ, boolean[] full) {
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

	/** Lists the jobs that mark a run of packed quads into a grid, QUADS_A_JOB at a time, anywhere in the window; says in {@code full} if there was not room. */
	private static int quadJobs(long region, int count, long vertices, int quads, float[] rows, boolean hashed, boolean[] full, long grid) {
		return quadJobs(region, count, vertices, quads, rows, hashed, full, grid, new int[] {0, 0, 0}, new int[] {WINDOW * 16 - 1, WINDOW * 16 - 1, WINDOW * 16 - 1});
	}

	/** The same, marking only the blocks from {@code least} to {@code most} (none where least is beyond most). */
	private static int quadJobs(long region, int count, long vertices, int quads, float[] rows, boolean hashed, boolean[] full, long grid, int[] least, int[] most) {
		if (vertices == 0 || quads <= 0)
			return count;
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
	private static int terrainJobs(long region, int count, int slot, long key, RayScene.Held one, int originX, int originY, int originZ, float[] lamp) {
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
		for (LampBook.Slot one : slots.slots)
			if (one.lamp != null && one.made)
				kept++;
		double frames = Math.max(framesCounted, 1), told = Math.max(toldFrames, 1);
		String said = String.format(java.util.Locale.ROOT, "lamps kept: %d pictures, %.2f faces of them made and %.1f sections' bits made a frame", kept,
			madeCount / frames, sectionsCount / frames);
		said += String.format(java.util.Locale.ROOT,
			"; of %.1f lights a frame: %.1f believed, %.1f being made, %.1f waiting for a section built near them, %.1f not believed by the shapes near them and "
				+ "%.1f by the terrain, %.1f with no picture (moving or new), %.1f all for want of room; %.1f with a surface on the screen in reach; pictures begun: "
				+ "%d new, %d shapes changed, %d terrain changed; terrain near pictures looked at again %.2f a frame, found changed %d times; most begun again: %s; "
				+ "%d lamps with their shapes apart%s",
			lightsCounted / frames, (readyCounted - distrustedAny) / told, whyCounted[WHY_MAKING] / frames, whyCounted[WHY_WAITING] / frames, distrustedShapes / told,
			distrustedTerrain / told, whyCounted[WHY_NO_SLOT] / frames, whyCounted[WHY_FULL] / frames, lightsSeen / told, slots.begun[LampBook.CAUSE_NEW],
			slots.begun[LampBook.CAUSE_SHAPES], slots.begun[LampBook.CAUSE_TERRAIN], rehashed / frames, rehashChanged, slots.mostBegun(), slots.apartCount(), slots.apartPlaces());
		madeCount = sectionsCount = framesCounted = toldFrames = 0;
		lightsCounted = readyCounted = distrustedShapes = distrustedTerrain = distrustedAny = rehashed = rehashChanged = lightsSeen = 0;
		java.util.Arrays.fill(whyCounted, 0);
		java.util.Arrays.fill(slots.begun, 0);
		return said;
	}
}
