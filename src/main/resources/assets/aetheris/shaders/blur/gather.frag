#version 460 core
// Motion blur, the gather (docs/phases/13-motion-blur.md): every pixel of the shown picture collects what passed over it
// while the shutter was open. Run at the window's size once the world is drawn and brought up to it, before frame
// generation is given the frame and before the interface; into the window's colour, from a copy of it.
//
// A reconstruction filter after McGuire, Hennessy, Bukowski and Osman (2012), with the later refinements of Guertin,
// McGuire and Nowrouzezahrai (2014) and Jimenez (2014): samples are taken along the longest streak that can cross the
// pixel's tile (blur/neighbours.frag), half of them along the pixel's own streak where it has one, each placed with a
// little noise so that few samples make an even streak rather than copies. A sample counts for what it can truly have
// put over this pixel while the shutter was open:
//   - a surface in front of this one counts where its own streak reaches this pixel (it passed in front of it);
//   - a surface behind this one counts where this pixel's streak reaches it (this pixel's surface moved off it and
//     showed it);
//   - each by how long it stayed over the pixel, the inverse of its streak's length.
// So a still surface in front of a moving one stays sharp and the moving one does not bleed over it, and a moving
// surface in front of a still one smears over it. Surfaces are told apart by distance, softly (a tenth either way).
// The hand (marked by blur/hand.frag) is neither blurred nor smeared over anything. Pixels whose tile has no streak of
// half a pixel or more are left as they are and not written at all.
#ifdef EVERY_PIXEL
// (Built with EVERY_PIXEL, it draws into another picture than the one it reads, not over a copy of it, and those pixels
// are written as they are read. uColour is then that picture itself, which this pass does not draw into.)
#endif

#include "lib/motion_blur.glsl"

// the window's colour as it was before this pass (a copy), read at the nearest pixel, as the velocity picture is: read
// smoothly, a sample beside the hand or the edge of a nearer thing would take in some of that pixel's colour with the
// weight the other pixel was given
layout(binding = 0) uniform sampler2D uColour;
// the blur's velocity picture at the render size (blur/velocity.frag, the hand marked), read at the nearest pixel
layout(binding = 1) uniform sampler2D uVelocity;
// the longest streak that can cross each tile (blur/neighbours.frag)
layout(binding = 2) uniform sampler2D uNeighbours;

layout(location = 0) out vec4 fragColor;

// The fewest and the most samples a pixel takes, and about how many pixels of streak one sample is spread over between
// them.
const int LEAST_SAMPLES = 4, MOST_SAMPLES = 20;
const float PIXELS_PER_SAMPLE = 3.0;
// How sharply two surfaces are told apart by distance: wholly in front or behind at a tenth of the nearer's distance.
const float SOFT_DEPTH = 5.0;

// Interleaved gradient noise (Jimenez, 2014): a different number between 0 and 1 for each pixel, the same every frame,
// so a streak's grain stands still on the screen instead of crawling.
float noise(vec2 pixel) {
	return fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
}

// How long a surface whose half-streak is this long stayed over any one pixel along its streak, as a share of the time
// the shutter was open.
float stay(float halfStreak) {
	return 1.0 / (2.0 * max(halfStreak, 0.5));
}

void main() {
	vec2 pixel = gl_FragCoord.xy;
	vec2 shown = uSizes.zw;
	float tile = uBlur.z;
	float jitter = noise(pixel), tileJitter = noise(pixel.yx + vec2(23.0, 61.0));
	// The tile is read at a place moved by up to a quarter of a tile each way, so that the tiles' edges do not show as
	// seams. (The neighbouring tile's longest streak takes in this tile's too, so it is never shorter than this pixel's.)
	vec2 at = pixel + (vec2(jitter, tileJitter) - 0.5) * tile * 0.5;
	ivec2 cell = clamp(ivec2(at / tile), ivec2(0), ivec2(uJitter.zw) - 1);
	vec2 longest = texelFetch(uNeighbours, cell, 0).xy;
	float reach = length(longest);
	if (reach < 0.5)
#ifdef EVERY_PIXEL
		{ fragColor = texelFetch(uColour, ivec2(pixel), 0); return; }
#else
		discard;
#endif
	vec4 centre = texture(uVelocity, pixel / shown);
	if (centre.z <= HAND_DISTANCE)
#ifdef EVERY_PIXEL
		{ fragColor = texelFetch(uColour, ivec2(pixel), 0); return; }
#else
		discard;
#endif
	float own = length(centre.xy);
	vec4 colour = texelFetch(uColour, ivec2(pixel), 0);
	float weight = stay(own);
	vec4 sum = colour * weight;
	float total = weight;
	// half the samples go along the pixel's own streak, at the tile's length, where it has one of its own
	vec2 along = own > 1.5 ? centre.xy * (reach / own) : longest;
	int count = clamp(2 * int(ceil(reach / PIXELS_PER_SAMPLE)), LEAST_SAMPLES, MOST_SAMPLES);
	// how many pixels of streak each sample stands for
	float each = 2.0 * reach / float(count);
	for (int i = 0; i < count; i++) {
		float t = mix(-1.0, 1.0, (float(i) + jitter) / float(count));
		vec2 offset = ((i & 1) == 0 ? longest : along) * t;
		float away = length(offset);
		vec2 place = (pixel + offset) / shown;
		vec4 there = texture(uVelocity, place);
		if (there.z <= HAND_DISTANCE)
			continue;
		float theirs = length(there.xy);
		// 1 when the sample's surface is in front of this pixel's, 0 when behind, between for about the same distance
		float nearer = clamp(0.5 + SOFT_DEPTH * (centre.z - there.z) / max(min(centre.z, there.z), 1.0e-3), 0.0, 1.0);
		float covered = nearer * clamp(theirs - away + 1.0, 0.0, 1.0) * stay(theirs)
			+ (1.0 - nearer) * clamp(own - away + 1.0, 0.0, 1.0) * stay(own);
		float w = covered * each;
		sum += texture(uColour, place) * w;
		total += w;
	}
	fragColor = sum / total;
}
