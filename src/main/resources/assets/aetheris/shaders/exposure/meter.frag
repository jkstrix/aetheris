#version 460 core
// The exposure meter where there is no compute (OpenGL 4.1, a Mac; exposure.ExposureMeter): in the place of the histogram
// exposure/histogram.comp adds up on the card, each sample's bin is written to a small picture, which the CPU reads some
// frames later and adds up itself, by the very weights the compute pass gives (1 at the middle of the picture, a quarter
// in its corners). The samples are the same ones: each the average of a block of two by two pixels, one blended read at
// the corner the four share, and each one's bin found by the same lines.
//
// Four samples to a pixel of the target, side by side in its red, green, blue and alpha: the bin, as a whole number of
// 255ths, or 255 for a sample beyond the picture's edge.

#if !defined(BINS) || !defined(LOG2_LOW) || !defined(LOG2_HIGH)
#error "the meter's numbers are given by exposure.ExposureMeter"
#endif

layout(std140, binding = 0) uniform Meter {
	// xy: the picture's size in pixels, zw: one over that
	vec4 uSize;
};

// the finished picture of the world, read blended between its pixels
layout(binding = 0) uniform sampler2D uPicture;

layout(location = 0) out vec4 oBins;

// what the engine takes brightness to be from red, green and blue (lib/look.glsl, LOOK_LUMA)
const vec3 LUMA = vec3(0.299, 0.587, 0.114);

float binOf(ivec2 which) {
	// the corner shared by this sample's four pixels
	vec2 corner = vec2(which) * 2.0 + 1.0;
	if (corner.x - 1.0 < uSize.x && corner.y - 1.0 < uSize.y) {
		vec2 place = corner * uSize.zw;
		vec3 shown = textureLod(uPicture, place, 0.0).rgb;
		// (the three lines that follow are exposure/histogram.comp's, to the character: ExposureMeterTest holds them so)
		vec3 light = -log(max(1.0 - pow(shown, vec3(2.2)), vec3(1.0e-3)));
		float brightness = dot(light, LUMA);
		int bin = brightness > 0.0 ? clamp(int(floor((log2(brightness) - LOG2_LOW) * (float(BINS) / (LOG2_HIGH - LOG2_LOW)))), 0, BINS - 1) : 0;
		return float(bin) / 255.0;
	}
	return 1.0;
}

void main() {
	ivec2 first = ivec2(int(gl_FragCoord.x) * 4, int(gl_FragCoord.y));
	oBins = vec4(binOf(first), binOf(first + ivec2(1, 0)), binOf(first + ivec2(2, 0)), binOf(first + ivec2(3, 0)));
}
