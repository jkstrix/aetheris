// ---- resampled lamps (LMP8; gfx.vk.ResampledLamps, -Daetheris.resampledLamps)
//
// Put into the ray shader by ResampledLamps.into only with the switch, before pixelLamps, which then calls
// resampledLamps in place of its walk; with the switch off the ray shader is as it was, to the character, and is the one
// shipped. ResampledLamps says why and what it changes; its Java is this, step for step, and its tests hold it.
//
// A warp's lamps' loop takes a step for every lamp any of its pixels asks, however few of them ask it: so each pixel first
// chooses the few lamps it will ask (the strongest RESAMPLED_EXACT by the lighting's falloff, up to LAMPS_LISTED that glass
// has lately coloured here, and RESAMPLED_RAYS drawn from all the rest by their weight), then asks those alone, its own,
// in a loop as long as the most any pixel of the warp chose. A lamp it did not ask takes the answer of the lamp drawn for
// it, so the passes after read a bit a lamp as before, and the light the bits let through is the light that arrives, in
// expectation over the draws.
const int RESAMPLED_EXACT = %RESAMPLED_EXACT%, RESAMPLED_RAYS = %RESAMPLED_RAYS%;
// (where a kept lamp's slot marks the frame its rays last met glass that coloured them, in the words of what lies near each
// lamp, LampKeeping.GLASS_SEEN; how many slots; how many frames a mark holds)
const uint RESAMPLED_GLASS = %RESAMPLED_GLASS%u, RESAMPLED_SLOTS = %RESAMPLED_SLOTS%u, RESAMPLED_GLASS_FRAMES = %RESAMPLED_GLASS_FRAMES%u;
// (the least weight a lamp in reach is drawn by: one faced nearly edge on weighs nothing by the falloff, yet is asked today)
const float RESAMPLED_LEAST = %RESAMPLED_LEAST%;

// One step of the draws' hash (PCG's), and a hash's 24 high bits as a share of one.
uint resampledStep(uint value) {
	uint state = value * 747796405u + 2891336453u;
	uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;
	return (word >> 22u) ^ word;
}

float resampledUnit(uint bits) {
	return float(bits >> 8u) * (1.0 / 16777216.0);
}

// This frame's mark, 1 to 256 (the frame's number, which counts to 255 and over again; 0 is no mark).
uint resampledStamp() {
	return uint(frame.towardsSun.w + 0.5) + 1u;
}

// Where light i's mark of glass is kept: its picture's slot, which stays with the lamp from frame to frame where its number
// in the frame's list may not; none where the lamps are not kept or it has no slot.
int resampledGlassWord(int i) {
	if (keptOn == 0 || i >= KEPT_LAMPS)
		return -1;
	uint slot = kept[keptFrameAt()].lamp[i].slot;
	return slot < RESAMPLED_SLOTS ? int(RESAMPLED_GLASS + slot) : -1;
}

// Whether light i's rays met glass that coloured them in the last RESAMPLED_GLASS_FRAMES frames (marked by askLamp, below:
// every pixel that found it so writes the same number).
bool resampledGlassy(int i) {
	int at = resampledGlassWord(i);
	if (at < 0)
		return false;
	uint seen = KeptWords(keptHashes).word[at];
	return seen != 0u && ((resampledStamp() - seen) & 255u) < RESAMPLED_GLASS_FRAMES;
}

void resampledGlassSeen(int i) {
	int at = resampledGlassWord(i);
	if (at >= 0)
		KeptWords(keptHashes).word[at] = resampledStamp();
}

// The lamps on the group's list, chosen and asked (pixelLamps, with lamps resampled).
void resampledLamps(ivec2 pixel, uvec2 groupList) {
	vec3 place = pixelPlace, normal = pixelNormal;
	// (as pixelLamps: the lights with their own moving parts near them, LMP19, and the frame's words every lamp's ray reads)
	pixelOwnMovers = ownMoversNear();
	keptForPixel();
	int lampTurn = int(frame.overhead.w + 0.5);
	uint seed = resampledStep(floatBitsToUint(place.x) ^ resampledStep(floatBitsToUint(place.y) ^ resampledStep(floatBitsToUint(place.z) ^ resampledStamp())));
	uint state = seed;
	// The choice: the strongest so far and their weights; each reservoir's whole weight, the lamp it holds and its lamps; the
	// lamps to ask, and how many of them glass coloured.
	int strongest[3] = int[3](-1, -1, -1);
	float strongestWeight[3] = float[3](0.0, 0.0, 0.0);
	int strong = 0, glass = 0;
	float total[2] = float[2](0.0, 0.0);
	int drawn[2] = int[2](-1, -1);
	uvec2 members[2] = uvec2[2](uvec2(0u), uvec2(0u));
	uvec2 toAsk = uvec2(0u);
	uvec2 left = groupList;
	while ((left.x | left.y) != 0u) {
		int i = left.x != 0u ? findLSB(left.x) : 32 + findLSB(left.y);
		if (i < 32)
			left.x &= left.x - 1u;
		else
			left.y &= left.y - 1u;
		// (the half of the lamps this pixel asks where each asks half, as pixelLamps)
		if (lampTurn != 0 && ((pixel.x + i + lampTurn - 1) & 1) != 0)
			continue;
		vec4 one = light[frame.bases.y + i];
		vec3 to = place - one.xyz;
		float away = length(to);
		// (in its reach and facing it, by the loop's own test)
		if (away >= one.w || dot(normal, to - normal * 0.6) > 0.2 * away)
			continue;
		if (glass < int(LAMPS_LISTED) && resampledGlassy(i)) {
			toAsk[i >> 5] |= 1u << uint(i & 31);
			glass++;
			continue;
		}
		float weight = max(lampWeight(one, place, normal), RESAMPLED_LEAST);
		// (among the strongest, the weakest of them displaced into its reservoir; or into its own)
		int fed = i;
		float fedWeight = weight;
		if (RESAMPLED_EXACT > 0) {
			if (strong < RESAMPLED_EXACT) {
				strongest[strong] = i;
				strongestWeight[strong] = weight;
				strong++;
				fed = -1;
			} else {
				int weakest = 0;
				for (int k = 1; k < RESAMPLED_EXACT; k++)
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
			int s = RESAMPLED_RAYS > 1 ? int((uint(fed) * 0x9E3779B1u + seed) >> 31u) : 0;
			members[s][fed >> 5] |= 1u << uint(fed & 31);
			total[s] += fedWeight;
			state = resampledStep(state);
			if (resampledUnit(state) * total[s] < fedWeight)
				drawn[s] = fed;
		}
	}
	for (int k = 0; k < strong; k++)
		toAsk[strongest[k] >> 5] |= 1u << uint(strongest[k] & 31);
	for (int s = 0; s < RESAMPLED_RAYS; s++)
		if (drawn[s] >= 0)
			toAsk[drawn[s] >> 5] |= 1u << uint(drawn[s] & 31);

	// The lamps chosen, each pixel its own: each asked as the walk asks it, and the colour glass gave a drawn one's light kept.
	vec3 drawnTint[2] = vec3[2](vec3(1.0), vec3(1.0));
	uvec2 asking = toAsk;
	while ((asking.x | asking.y) != 0u) {
		int i = asking.x != 0u ? findLSB(asking.x) : 32 + findLSB(asking.y);
		if (i < 32)
			asking.x &= asking.x - 1u;
		else
			asking.y &= asking.y - 1u;
		vec4 one = light[frame.bases.y + i];
		askLamp(i, one, length(place - one.xyz));
		for (int s = 0; s < RESAMPLED_RAYS; s++)
			if (i == drawn[s])
				drawnTint[s] = tintSeen;
	}

	// Every other lamp of a reservoir takes the answer of the lamp it drew: reaching where that one reached, with the colour
	// glass gave that one's light, in the mean colour of the lamps not listed (askLamp lists only the lamps it asked).
	for (int s = 0; s < RESAMPLED_RAYS; s++) {
		int c = drawn[s];
		if (c < 0 || (pixelReached[c >> 5] >> uint(c & 31) & 1u) == 0u)
			continue;
		uvec2 copied = members[s];
		copied[c >> 5] &= ~(1u << uint(c & 31));
		uvec3 steps = uvec3(clamp((1.0 - drawnTint[s]) * float(LAMP_STEPS) + 0.5, 0.0, float(LAMP_STEPS)));
		float count = float(bitCount(copied.x) + bitCount(copied.y));
		pixelLampTint += (1.0 - vec3(steps) / float(LAMP_STEPS)) * count;
		pixelLampsCounted += count;
		while ((copied.x | copied.y) != 0u) {
			int i = copied.x != 0u ? findLSB(copied.x) : 32 + findLSB(copied.y);
			if (i < 32)
				copied.x &= copied.x - 1u;
			else
				copied.y &= copied.y - 1u;
			pixelReaches[i / 21] |= 1u << uint(i % 21);
		}
	}
}

