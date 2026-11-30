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
	/** One frame's region of what the shaders are told (the shaders' KeptFrame). */
	static final int FRAME_BYTES = 64 + LAMPS * 16 * 2 + STATES * 4;
	/** A job of the keeping shader (its Job): seven times sixteen bytes. */
	static final int JOB_BYTES = 112, MOST_JOBS = 4096, QUADS_A_JOB = 2048;
	static final int JOB_CLEAR = 1, JOB_PACKED = 2, JOB_CORNERS = 3, JOB_COMPARE = 4;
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

		layout(buffer_reference, std430, buffer_reference_align = 4) buffer KeptWords {
			uint word[];
		};

		// For each light of the frame: the picture kept for it (NO_SLOT, all bits set, for none), and 1 when that picture
		// stands for what is near the lamp now as far as the terrain goes (the shapes near it are compared on the GPU).
		struct KeptLamp {
			uint slot;
			uint ready;
			uint unused0;
			uint unused1;
		};
		struct KeptFrame {
			uvec4 maps;     // xy: the lamps' pictures, zw: the terrain's grid (addresses)
			uvec4 grids;    // xy: the shapes' grid, zw: the hashes (the shapes near each light this frame, then those each picture was made with)
			ivec4 window;   // xyz: the section the window is round; w: 1 while the lamps' rays are kept
			ivec4 offset;   // xyz: the camera's block less the window's first block; w: how many lights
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
		// lamp). Blended between the four texels round the way, within its face; and between the share from rays side by side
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
			ivec2 low = ivec2(floor(at));
			vec2 part = clamp(at - vec2(low), 0.0, 1.0);
			ivec2 high = clamp(low + 1, ivec2(0), ivec2(NEAR_SIZE - 1));
			low = clamp(low, ivec2(0), ivec2(NEAR_SIZE - 1));
			KeptWords maps = KeptWords(kept[keptFrameAt()].maps.xy);
			uint base = slot * uint(NEAR_TEXELS) + uint(face * NEAR_SIZE * NEAR_SIZE);
			uvec4 four = uvec4(maps.word[base + uint(low.y * NEAR_SIZE + low.x)], maps.word[base + uint(low.y * NEAR_SIZE + high.x)],
				maps.word[base + uint(high.y * NEAR_SIZE + low.x)], maps.word[base + uint(high.y * NEAR_SIZE + high.x)]);
			if (any(equal(four & 0xFFFFu, uvec4(NEAR_UNKNOWN))))
				return -1.0;
			float meet = clamp(NEAR_MEET / away, 0.0, 1.0);
			vec4 shares = mix(vec4(four & 0xFFFFu), vec4(four >> 16), meet);
			return mix(mix(shares.x, shares.y, part.x), mix(shares.z, shares.w, part.x), part.y) / NEAR_WHOLE;
		}

		// Whether a block (from the window's first block) can be said to hold nothing a ray could meet: in the window and not
		// on its edge, in a section whose bits are known, and its bit clear in the terrain's grid and the shapes'.
		bool blockEmpty(ivec3 cell, int at, ivec3 centre, KeptWords terrain, KeptWords shapes) {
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

		// Whether nothing a ray could meet lies along a stretch from `begin` to `end` (places from the window's first block):
		// every block it passes through is empty (blockEmpty). False where that cannot be said. The blocks are visited in the
		// order the stretch passes into them (Amanatides and Woo's walk); and where a float cannot be trusted to say which
		// side of a block's side the stretch is on (within TIE of it: where it begins or ends, or where it leaves a block near
		// two or three of its sides at once and the order it crosses them in is in doubt), the blocks it might be in instead
		// are asked too.
		bool provenClear(vec3 begin, vec3 end) {
			int at = keptFrameAt();
			ivec3 centre = kept[at].window.xyz;
			KeptWords terrain = KeptWords(kept[at].maps.zw), shapes = KeptWords(kept[at].grids.xy);
			vec3 span = end - begin;
			float stretch = length(span);
			ivec3 cell = ivec3(floor(begin)), last = ivec3(floor(end));
			ivec3 step = ivec3(sign(span));
			vec3 next, delta;
			for (int k = 0; k < 3; k++) {
				ivec3 across = ivec3(0);
				across[k] = 1;
				float b = begin[k] - float(cell[k]), e = end[k] - float(last[k]);
				if (b < TIE && !blockEmpty(cell - across, at, centre, terrain, shapes) || b > 1.0 - TIE && !blockEmpty(cell + across, at, centre, terrain, shapes)
					|| e < TIE && !blockEmpty(last - across, at, centre, terrain, shapes) || e > 1.0 - TIE && !blockEmpty(last + across, at, centre, terrain, shapes))
					return false;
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
				return false;
			for (int guard = 0; guard < 96; guard++) {
				if (all(equal(cell, last)))
					return true;
				int k = next.x <= next.y && next.x <= next.z ? 0 : next.y <= next.z ? 1 : 2;
				if (next[k] > 1.0)
					return true;
				ivec3 tied = ivec3(0);
				for (int j = 0; j < 3; j++)
					if (j != k && step[j] != 0 && (next[j] - next[k]) * stretch < TIE) {
						tied[j] = step[j];
						ivec3 instead = cell;
						instead[j] += step[j];
						if (!blockEmpty(instead, at, centre, terrain, shapes))
							return false;
					}
				if (tied != ivec3(0) && tied.x * tied.x + tied.y * tied.y + tied.z * tied.z == 2 && !blockEmpty(cell + tied, at, centre, terrain, shapes))
					return false;
				cell[k] += step[k];
				next[k] += delta[k];
				if (!blockEmpty(cell, at, centre, terrain, shapes))
					return false;
			}
			return false;
		}

		// A lamp's ray answered from what is kept: 1 stopped, 0 reaches, and -1 where it is to be sent whole as it always was
		// (no picture kept for the lamp, or not one to be believed: made before what is near the lamp changed, or glass near
		// it that way; or the surface within the lamp's sphere). The arguments are the lamps' loop's own: light i's middle, the
		// ray's place on the ball and way, how far it goes, and the pixel's place and the frame, for the grain. (The grain that
		// draws the answer within the sphere is a hash of its own, apart from the one that chose the ray's place on the ball.
		// Whether the ray counts as thrown down is not asked here: it matters only within the sphere, where the picture has it
		// folded in, as the lamps' loop draws it.)
		int keptAnswer(int i, vec3 centre, vec3 from, vec3 along, float reach, vec3 place, float turn) {
			int at = keptFrameAt();
			if (kept[at].window.w == 0 || i >= KEPT_LAMPS || kept[at].lamp[i].ready == 0u)
				return -1;
			uint slot = kept[at].lamp[i].slot;
			float near = nearEnd(from, along, centre);
			if (reach <= near + 0.05)
				return -1;
			// (what lay near the lamp when the picture was made: the shapes' hashes, this frame's against the picture's)
			KeptWords hashes = KeptWords(kept[at].grids.zw);
			if (hashes.word[uint(i)] != hashes.word[uint(KEPT_LAMPS) + slot])
				return -1;
			// (by the way from the lamp's middle to the pixel: the picture's rays from all over the ball, to a pixel that way)
			vec3 toPixel = place - centre;
			float away = length(toPixel);
			vec2 jitter = vec2(hash(place * 61.0 + float(i) + 2.0 + turn), hash(place * 47.0 + float(i) + 9.0 + turn)) * 2.0 - 1.0;
			float stops = nearStops(slot, toPixel / away, away, jitter);
			if (stops < 0.0)
				return -1;
			if (hash(place * 83.0 + float(i) + 5.0 + turn) < stops)
				return 1;
			vec3 shift = vec3(kept[at].offset.xyz) + farFrames[at].within.xyz;
			if (provenClear(from + along * near + shift, from + along * reach + shift))
				return 0;
			// (beyond the sphere every face counts, a quad with holes by what its texture says there, as for any lamp's ray
			// beyond the lamp's own block)
			queryFrom = near;
			bool stopped = blocked(from, along, reach, true, false, MASK_ALL);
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
						if (blocked(from, going, reach, true, false, MASK_ALL))
							stops += 1.0 - downChance;
						holesCountFrom = 0.0;
						glass = glass || glassMet;
					}
					if (downChance > 0.0) {
						glassMet = false;
						if (blockedThrownDown(from, going, reach, clear))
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
			// (and what lay near the lamp as its first face was made, which a pixel compares with what lies near it when it
			// reads it: shapes that move while it is made leave it out of date, and it is made again)
			if (face == 0 && texel.x == 0 && texel.y == 0) {
				KeptWords hashes = KeptWords(kept[at].grids.zw);
				hashes.word[uint(KEPT_LAMPS + frame.bases.y)] = hashes.word[uint(frame.bases.z)];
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
		const uint JOB_CLEAR = %JOB_CLEAR%u, JOB_PACKED = %JOB_PACKED%u, JOB_CORNERS = %JOB_CORNERS%u, JOB_COMPARE = %JOB_COMPARE%u;
		const float EDGE = %EDGE%, PACKING = %PACKING%;

		layout(buffer_reference, std430, buffer_reference_align = 4) buffer KeptWords {
			uint word[];
		};
		layout(buffer_reference, std430, buffer_reference_align = 4) readonly buffer KeptFloats {
			float value[];
		};
		// One job: head (what it is, its first quad, how many, whether its quads are hashed into the lights near them);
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
			uint unused0;
			uint unused1;
		};
		struct KeptFrame {
			uvec4 maps;
			uvec4 grids;
			ivec4 window;
			ivec4 offset;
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
			if (one.head.x == JOB_PACKED) {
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

		void markQuad(Job one, uint q, ivec3 centre, int lamps, uint at, KeptWords hashes) {
			vec3 c0 = cornerOf(one, q, 0u), c1 = cornerOf(one, q, 1u), c2 = cornerOf(one, q, 2u), c3 = cornerOf(one, q, 3u);
			// Every block its corners' box touches, the box a hair narrower each way than the corners (PACKING: a face meant to
			// end on a block's side, moved a hair over it by the terrain's packing, does not spill into the block beside it).
			// A face lying flat across one of the world's axes is marked in the block behind it alone, a hair off its plane the
			// way it does not face: a floor's top marks the floor's block, not the air over it, where rays to the floor end.
			// (The terrain's quads are wound outwards, as the game draws them: the cross of the first two edges points the way
			// the face faces.)
			vec3 low = min(min(c0, c1), min(c2, c3)), high = max(max(c0, c1), max(c2, c3)), middle = (low + high) * 0.5;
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
			KeptWords grid = KeptWords(one.where.zw);
			for (int z = from.z; z <= to.z; z++)
				for (int y = from.y; y <= to.y; y++)
					for (int x = from.x; x <= to.x; x++)
						markBlock(grid, ivec3(x, y, z), centre);
			if (one.head.w == 0u)
				return;
			// (the lights whose sphere it comes near: its hash for each added to that light's)
			for (int i = 0; i < lamps; i++) {
				vec4 lamp = kept[at].lampAt[i];
				if (lamp.w > 0.0 && all(lessThanEqual(low, lamp.xyz + lamp.w)) && all(greaterThanEqual(high, lamp.xyz - lamp.w)))
					atomicAdd(hashes.word[i], quadHash(c0, c1, c2, c3, lamp.xyz));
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
				// (a light whose picture was made with other shapes near it than lie there now: told to the CPU, to be made again)
				uint i = gl_LocalInvocationID.x;
				if (int(i) < lamps && kept[at].lamp[i].slot != 0xFFFFFFFFu && hashes.word[i] != hashes.word[uint(KEPT_LAMPS) + kept[at].lamp[i].slot])
					KeptWords(one.where.xy).word[kept[at].lamp[i].slot] = 1u;
				return;
			}
			ivec3 centre = kept[at].window.xyz;
			for (uint q = one.head.y + gl_LocalInvocationID.x; q < one.head.y + one.head.z; q += 64u)
				markQuad(one, q, centre, lamps, at, hashes);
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
			.replace("%EDGE%", Float.toString(EDGE)).replace("%PACKING%", Float.toString(PACKING)).replace("%TIE%", Float.toString(TIE));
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

	/** What a stretch's walk asks of each block (provenClear): whether it can be said to hold nothing. */
	interface EmptyBlocks {
		boolean empty(int x, int y, int z);
	}

	/**
	 * Whether a stretch from {@code begin} to {@code end} passes through no block that does not say it is empty, by the
	 * walk provenClear makes; the window's edge is the caller's to say (as a block not empty).
	 */
	static boolean provenClear(float[] begin, float[] end, EmptyBlocks blocks) {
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
			if (b < TIE && !emptyBeside(blocks, cell, across, -1) || b > 1 - TIE && !emptyBeside(blocks, cell, across, 1)
				|| e < TIE && !emptyBeside(blocks, last, across, -1) || e > 1 - TIE && !emptyBeside(blocks, last, across, 1))
				return false;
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
			return false;
		for (int guard = 0; guard < 96; guard++) {
			if (cell[0] == last[0] && cell[1] == last[1] && cell[2] == last[2])
				return true;
			int k = next[0] <= next[1] && next[0] <= next[2] ? 0 : next[1] <= next[2] ? 1 : 2;
			if (next[k] > 1)
				return true;
			int[] tied = new int[3];
			int ties = 0;
			for (int j = 0; j < 3; j++)
				if (j != k && step[j] != 0 && (next[j] - next[k]) * stretch < TIE) {
					tied[j] = step[j];
					ties++;
					int[] instead = cell.clone();
					instead[j] += step[j];
					if (!blocks.empty(instead[0], instead[1], instead[2]))
						return false;
				}
			if (ties == 2 && !blocks.empty(cell[0] + tied[0], cell[1] + tied[1], cell[2] + tied[2]))
				return false;
			cell[k] += step[k];
			next[k] += delta[k];
			if (!blocks.empty(cell[0], cell[1], cell[2]))
				return false;
		}
		return false;
	}

	private static boolean emptyBeside(EmptyBlocks blocks, int[] cell, int[] across, int way) {
		return blocks.empty(cell[0] + across[0] * way, cell[1] + across[1] * way, cell[2] + across[2] * way);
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

	/**
	 * A lamp's picture: whose it is; how many of its faces are made (it is read only once all six are, and nothing it was
	 * made from has changed since it was begun); when it was begun and finished; whether it is out of date, by the terrain
	 * near the lamp (told at once) or by the shapes (told by the GPU three frames late).
	 */
	static final class Slot {
		LampKey lamp;
		double x, y, z;
		int faces;
		boolean made, staleByTerrain, staleByShapes;
		int begunAt = Integer.MIN_VALUE / 2, madeAt = Integer.MIN_VALUE / 2, usedAt = Integer.MIN_VALUE / 2, wait = 1;
	}

	/**
	 * Which lamps have pictures, and which are to be made: a lamp seen in two frames running at the same place is given a
	 * slot (one that moves never is); the slot least lately used goes to a new lamp when none is free. A picture is to be
	 * made when its slot is new, when a section near its lamp has changed, or when the GPU has said the shapes near it are
	 * not those it was made with; then not again sooner than its wait, which doubles each time it is found out of date soon
	 * after being made (a creature standing by a lamp, its quads moving every frame) and is 1 again once a picture lasts.
	 */
	static final class Slots {
		final Slot[] slots = new Slot[SLOTS];
		final Map<LampKey, Integer> byLamp = new HashMap<>();
		/** The lamps seen last frame, and this frame's so far. */
		java.util.Set<LampKey> seenBefore = new java.util.HashSet<>(), seenNow = new java.util.HashSet<>();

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
			one.wait = 1;
			one.begunAt = one.madeAt = Integer.MIN_VALUE / 2;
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

		/**
		 * A section has changed (built anew, stored again or let go of): every picture whose lamp's sphere its quads may reach
		 * into (its box and two blocks round, mesh.TerrainVertex's -2 to 18) is not to be believed until made again.
		 */
		void sectionChanged(long key) {
			double fromX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MIN, fromY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MIN,
				fromZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MIN;
			double toX = SectionKey.x(key) * 16.0 + TerrainVertex.POSITION_MAX, toY = SectionKey.y(key) * 16.0 + TerrainVertex.POSITION_MAX,
				toZ = SectionKey.z(key) * 16.0 + TerrainVertex.POSITION_MAX;
			double r = NEAR_REACH + NEAR_MARGIN;
			for (Slot one : slots)
				if (one.lamp != null && one.x + r >= fromX && one.x - r <= toX && one.y + r >= fromY && one.y - r <= toY && one.z + r >= fromZ
					&& one.z - r <= toZ)
					one.staleByTerrain = true;
		}

		/**
		 * The GPU has said (of frame {@code told}) that slot {@code slot}'s picture was begun with other shapes near the lamp
		 * than lie there now: it is to be made again, not sooner than its wait (which doubles if it was found out of date soon
		 * after it was finished: a creature standing by a lamp, its quads moving every frame; and is 1 again once one lasts).
		 */
		void shapesChanged(int slot, int told) {
			Slot one = slots[slot];
			// (a picture begun in that frame or after was begun with the shapes as they were then, or later: the comparison
			// that frame came before its first face)
			if (one.lamp == null || told <= one.begunAt)
				return;
			one.staleByShapes = true;
			if (one.made)
				one.wait = told - one.madeAt < 32 ? Math.min(one.wait * 2, 256) : 1;
		}

		/** Whether a face of a slot's picture is to be made this frame: one begun and going on, or one to be begun. */
		boolean wanted(int slot, int frame) {
			Slot one = slots[slot];
			if (one.lamp == null)
				return false;
			boolean stale = one.staleByTerrain || one.staleByShapes;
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
			if (one.faces >= 6 || one.faces == 0 || one.staleByTerrain || one.staleByShapes) {
				one.faces = 0;
				one.made = false;
				one.staleByTerrain = false;
				one.staleByShapes = false;
				one.begunAt = frame;
			}
			int face = one.faces++;
			if (one.faces == 6) {
				one.made = true;
				one.madeAt = frame;
			}
			return face;
		}

		/** Whether a slot's picture may be read this frame, as far as the CPU can tell (the shapes are compared on the GPU). */
		boolean ready(int slot) {
			Slot one = slots[slot];
			return one.lamp != null && one.made && !one.staleByTerrain;
		}
	}

	// ---- the GPU's side

	/** A set of shapes as the tracer holds them: their corners' address and count, their anchor, whether they stop lamps' light. */
	record ShapeSet(long corners, int quads, double anchorX, double anchorY, double anchorZ, boolean stopsLamps) {}

	/** Makes a buffer with memory of its own, closed with the tracer (TracedSun.buffer). */
	interface BufferMaker {
		VulkanDevice.Buffer make(String label, long bytes, int usage, boolean hostVisible);
	}

	private static final int USAGE = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_SHADER_DEVICE_ADDRESS_BIT;
	private static final int FRAMES = 3;

	private final VulkanDevice.Buffer frames, maps, terrain, shapes, hashes, readback, jobs;
	private final long framesAt, readbackAt, jobsAt, jobsAddress, readbackAddress;
	private final VulkanDevice.ComputePipeline pipeline;
	final Window window = new Window();
	final Slots slots = new Slots();
	/** The frame each slot of the readback was written in (0 for none), so that what it says is read once. */
	private final int[] toldIn = new int[FRAMES];
	/** What was done in the last frames: pictures made, sections' bits made again; for the report. */
	private int madeCount, sectionsCount, framesCounted;

	LampKeeping(VulkanDevice vulkan, BufferMaker buffers, VulkanDevice.DescriptorLayout layout) {
		frames = buffers.make("traced light: lamps kept, each frame", (long) FRAME_BYTES * FRAMES, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, true);
		framesAt = frames.mappedAddress();
		MemoryUtil.memSet(framesAt, 0, (long) FRAME_BYTES * FRAMES);
		maps = buffers.make("traced light: lamps' pictures", (long) SLOTS * NEAR_TEXELS * 4, USAGE, false);
		long gridBytes = (long) PLACES * SECTION_WORDS * 4;
		terrain = buffers.make("traced light: the terrain's grid for lamps", gridBytes, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		shapes = buffers.make("traced light: the shapes' grid for lamps", gridBytes, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		hashes = buffers.make("traced light: what lies near each lamp", (long) (LAMPS + SLOTS) * 4, USAGE | VK_BUFFER_USAGE_TRANSFER_DST_BIT, false);
		readback = buffers.make("traced light: lamps' pictures out of date", (long) SLOTS * 4 * FRAMES, USAGE, true);
		readbackAt = readback.mappedAddress();
		readbackAddress = readback.deviceAddress();
		MemoryUtil.memSet(readbackAt, 0, (long) SLOTS * 4 * FRAMES);
		jobs = buffers.make("traced light: lamps' keeping jobs", (long) JOB_BYTES * MOST_JOBS * FRAMES, USAGE, true);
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
	}

	/** The buffer the ray shader's binding 11 is (KeptFrames). */
	VulkanDevice.Buffer frames() {
		return frames;
	}

	/**
	 * A section has been built anew, stored again or let go of (the tracer's book of sections): its bits, and the pictures
	 * of lamps near it, are out of date.
	 */
	void sectionChanged(long key) {
		window.changed(key);
		slots.sectionChanged(key);
	}

	/** Everything the frame's lamps need before its rays (see the class's notes), recorded after the top-level structure. */
	record Frame(int slot, int number, boolean on, int cameraBlockX, int cameraBlockY, int cameraBlockZ, double cameraX, double cameraY, double cameraZ,
		float[] lightPlaces, int lights) {}

	/**
	 * Records this frame's keeping: what the GPU said three frames ago, the window and the lamps' slots, the sections' bits
	 * made again, the shapes' grid and hashes, the comparison, and the pictures to make; and writes what the ray shader is
	 * told this frame. Returns whether anything was recorded that the rays must wait for (then the caller puts a barrier
	 * before them).
	 *
	 * @param rays     the ray shader's pipeline (it makes the pictures, MODE_NEAR), with the set bound to it
	 * @param push     the frame's push constants as the rays have them (changed here for each picture, and put back)
	 */
	boolean record(VkCommandBuffer commandBuffer, MemoryStack stack, Frame frame, VulkanDevice.DescriptorSet set, StructureBook<?, TracedSun.Held> sections,
		StructureBook<?, TracedSun.Held> moving, List<ShapeSet> shapeSets, VulkanDevice.ComputePipeline rays, ByteBuffer push) {
		long region = framesAt + (long) frame.slot() * FRAME_BYTES;
		// what the GPU said in the frame that last used this slot (it has finished: the tracer waited for it)
		long told = readbackAt + (long) frame.slot() * SLOTS * 4;
		if (toldIn[frame.slot()] > 0)
			for (int s = 0; s < SLOTS; s++)
				if (MemoryUtil.memGetInt(told + s * 4L) != 0)
					slots.shapesChanged(s, toldIn[frame.slot()]);
		MemoryUtil.memSet(told, 0, SLOTS * 4L);
		toldIn[frame.slot()] = 0;
		if (!frame.on() || frame.lights() <= 0) {
			// (Nothing is kept this frame. What changes meanwhile is still told, sectionChanged: the sections waiting to be
			// made again and the pictures out of date are known when the keeping is back.)
			MemoryUtil.memPutInt(region + 44, 0);
			slots.endFrame();
			return false;
		}
		int centreX = Math.floorDiv(frame.cameraBlockX(), 16), centreY = Math.floorDiv(frame.cameraBlockY(), 16), centreZ = Math.floorDiv(frame.cameraBlockZ(), 16);
		window.moveTo(centreX, centreY, centreZ);
		// the window's first block
		int originX = (centreX - WINDOW_REACH) * 16, originY = (centreY - WINDOW_REACH) * 16, originZ = (centreZ - WINDOW_REACH) * 16;

		// the lamps: their slots, and which pictures to make (nearest the camera first)
		int lights = Math.min(frame.lights(), LAMPS);
		int[] slotOf = new int[lights];
		List<int[]> toMake = new ArrayList<>();
		float r = NEAR_REACH + NEAR_MARGIN;
		for (int i = 0; i < lights; i++) {
			float lx = frame.lightPlaces()[i * 4], ly = frame.lightPlaces()[i * 4 + 1], lz = frame.lightPlaces()[i * 4 + 2], reach = frame.lightPlaces()[i * 4 + 3];
			slotOf[i] = NO_SLOT;
			// (a light terrain does not stop is given no reach, and sent no ray: TracedSun's shadowless lights)
			if (reach <= 0)
				continue;
			double x = frame.cameraX() + lx, y = frame.cameraY() + ly, z = frame.cameraZ() + lz;
			slotOf[i] = slots.slotFor(LampKey.of(x, y, z, reach), x, y, z, frame.number());
			if (slotOf[i] != NO_SLOT && slots.wanted(slotOf[i], frame.number()))
				toMake.add(new int[] {i, slotOf[i], (int) Math.min(lx * lx + ly * ly + lz * lz, Integer.MAX_VALUE)});
		}
		// (the nearest first, each finished before the next is begun: FACES_A_FRAME faces in all)
		toMake.sort((a, b) -> Integer.compare(a[2], b[2]));
		List<int[]> faces = new ArrayList<>();
		for (int[] one : toMake)
			while (faces.size() < FACES_A_FRAME && slots.wanted(one[1], frame.number()))
				faces.add(new int[] {one[0], one[1], slots.nextFace(one[1], frame.number())});
		madeCount += faces.size();

		// the sections whose bits are made again this frame, and their neighbours whose quads are marked again (see Window)
		long[] chosen = window.chosen(SECTIONS_A_FRAME);
		long jobsRegion = jobsAt + (long) frame.slot() * MOST_JOBS * JOB_BYTES;
		int jobCount = 0;
		it.unimi.dsi.fastutil.longs.LongOpenHashSet marked = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
		int[] least = {0, 0, 0}, most = {WINDOW * 16 - 1, WINDOW * 16 - 1, WINDOW * 16 - 1};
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
				putJob(jobsRegion + (long) jobCount++ * JOB_BYTES, JOB_CORNERS, first, Math.min(QUADS_A_JOB, set1.quads() - first), true, set1.corners(),
					shapes.deviceAddress(), least, most, 0, rows);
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
				MemoryUtil.memPutInt(region + 2112 + i * 4L, 0);
		}
		int shapeMarks = jobCount - shapesFrom;
		putJob(jobsRegion + (long) jobCount++ * JOB_BYTES, JOB_COMPARE, 0, 0, false, readbackAddress + (long) frame.slot() * SLOTS * 4, 0, least, most, 0, null);
		toldIn[frame.slot()] = frame.number();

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
		for (int i = 0; i < LAMPS; i++) {
			long lamp = region + 64 + i * 16L, at = region + 64 + LAMPS * 16L + i * 16L;
			int slot = i < lights ? slotOf[i] : NO_SLOT;
			MemoryUtil.memPutInt(lamp, slot);
			MemoryUtil.memPutInt(lamp + 4, slot != NO_SLOT && slots.ready(slot) && !full[0] ? 1 : 0);
			if (i < lights && frame.lightPlaces()[i * 4 + 3] > 0) {
				MemoryUtil.memPutFloat(at, (float) (frame.cameraX() + frame.lightPlaces()[i * 4] - originX));
				MemoryUtil.memPutFloat(at + 4, (float) (frame.cameraY() + frame.lightPlaces()[i * 4 + 1] - originY));
				MemoryUtil.memPutFloat(at + 8, (float) (frame.cameraZ() + frame.lightPlaces()[i * 4 + 2] - originZ));
				MemoryUtil.memPutFloat(at + 12, r);
			} else {
				MemoryUtil.memPutFloat(at + 12, -1);
			}
		}
		if (!full[0]) {
			boolean[] known = window.known();
			for (int place = 0; place < STATES; place++)
				MemoryUtil.memPutInt(region + 2112 + place * 4L, place < PLACES && known[place] ? 1 : 0);
		}
		slots.endFrame();

		// the work: clears, then marks, then the comparison, then the pictures
		LongPush work = new LongPush(stack);
		VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack).sType$Default()
			.srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
		vkCmdFillBuffer(commandBuffer, shapes.handle(), 0, VK_WHOLE_SIZE, 0);
		vkCmdFillBuffer(commandBuffer, hashes.handle(), 0, (long) LAMPS * 4, 0);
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
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier, null, null);
		}
		vkCmdPushConstants(commandBuffer, pipeline.layout(), VK_SHADER_STAGE_COMPUTE_BIT, 0, work.of(firstJob, jobCount - 1, frame.slot()));
		vkCmdDispatch(commandBuffer, 1, 1, 1);
		// (what the comparison wrote, for the CPU to read once the frame's fence has been waited for)
		vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT, 0,
			VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT), null, null);
		if (!faces.isEmpty()) {
			vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier, null, null);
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

	/** For the report: pictures made and sections' bits made again a frame, since last asked. */
	String stats() {
		int kept = 0;
		for (Slot one : slots.slots)
			if (one.lamp != null && one.made)
				kept++;
		String said = String.format(java.util.Locale.ROOT, "lamps kept: %d pictures, %.2f faces of them made and %.1f sections' bits made a frame", kept,
			madeCount / (double) Math.max(framesCounted, 1), sectionsCount / (double) Math.max(framesCounted, 1));
		madeCount = sectionsCount = framesCounted = 0;
		return said;
	}
}
