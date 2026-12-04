#version 460 core
// The End's haze over distant islands (work list O6, E6; terrain.EndAtmosphere, END_FAR_HAZE): not ordinary fog. Past about
// a hundred blocks it takes detail away (a blurred copy of the picture mixed in), bends the picture gently (outlines go
// astray, and the sky's edge against an island goes with them) and makes depth edges shimmer (outlines move, surfaces do
// not), with its own colour, cyan to lavender; and it eases away smoothly as the eye comes closer, the blur, the bending and
// the shimmer all fading with distance, so detail comes out as you approach and nothing changes in a single frame. The
// bending and the shimmer follow the game's Distortion Effects (uEnd.w), and are gone at nought.
// Drawn once over the whole picture after the blended pass and before the light in the air, reading a copy of it (the
// picture behind the water, free by then) and the frame's depth, into the picture itself: the float scene where that is
// the picture (built with it, SCENE_FLOAT and, where it holds light, SCENE_LIGHT), or the frame. Each pixel is written.

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"

// the picture as it was, and the frame's depth
layout(binding = 0) uniform sampler2D uPicture;
layout(binding = 1) uniform sampler2D uDepth;
// the G-buffer's light levels, whose marks say where lava and the End portal and gateway are, which it leaves exactly as they
// are (the owner's rule for lava: lib/end.glsl's endKeptMark)
layout(binding = 2) uniform sampler2D uMarks;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

// From how far the haze begins to hold, and where it holds in full, in blocks ahead.
const float END_HAZE_FROM = 110.0, END_HAZE_FULL = 420.0;
// How wide its blur is, how far it bends the picture and how far edges shimmer, at the most, as shares of the picture's
// height; and how much of the picture its own colour takes where it holds in full.
const float END_HAZE_BLUR = 0.0045, END_HAZE_BEND = 0.0030, END_HAZE_SHIMMER = 0.0011, END_HAZE_TINT = 0.22;
#ifdef END_FIGHT
// How far the fight's turbulence bends the picture at the most, as a share of its height (E7).
const float END_FIGHT_TURBULENCE = 0.0007;
#endif
// Its colour as the screen shows it: cyan to lavender.
const vec3 END_HAZE_CYAN = vec3(0.36, 0.58, 0.68), END_HAZE_LAVENDER = vec3(0.44, 0.38, 0.62);
// The blur's taps: a disc, evenly.
const vec2 END_HAZE_TAPS[8] = vec2[8](vec2(0.94, 0.12), vec2(0.43, 0.81), vec2(-0.37, 0.73), vec2(-0.88, 0.25), vec2(-0.79, -0.48), vec2(-0.12, -0.91),
	vec2(0.52, -0.67), vec2(0.21, 0.06));

// How far ahead what was drawn at a place is; the sky, beyond everything.
float hazeAhead(vec2 place, float depth) {
	return depth >= 1.0 ? 1.0e6 : distanceAhead(place, depth);
}

// How much the haze holds at a distance ahead, 0 to 1: none near, all of it far.
float hazeHolds(float away) {
	return away >= 1.0e5 ? 0.0 : smoothstep(END_HAZE_FROM, END_HAZE_FULL, away);
}

void main() {
	vec2 size = vec2(textureSize(uPicture, 0));
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec4 own = texelFetch(uPicture, pixel, 0);
	float depth = texelFetch(uDepth, pixel, 0).r;
	float away = hazeAhead(vScreen, depth);
	bool sky = depth >= 1.0;
	// (lava, and the End portal and gateway: left exactly as they are, never blurred, bent, shimmering or tinted)
	if (!sky && endKeptMark(texelFetch(uMarks, pixel, 0).z)) {
		fragColor = own;
		return;
	}
	// where it is in the world, for noise that stays with what it bends (the sky's, a long way out along the line of sight)
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, sky ? 0.9999 : depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	if (sky)
		position = normalize(position) * 600.0;
	vec3 world = cameraWorld(position);
	float turn = uTime.x * (6.2831853 / 180.0);
	// how far the haze holds here: the sky takes the bending of what is beyond the line it meets, so an island's outline
	// against it bends both ways
	float holds = sky ? 1.0 : hazeHolds(away);
	float distort = clamp(uEnd.w, 0.0, 1.0);
	// the bending: slow noise that drifts round a circle, back where it began as the clock starts again
	vec3 drift = vec3(cos(turn), 0.0, sin(turn)) * 6.0;
	vec2 bend = vec2(skyNoise3(world / 37.0 + drift / 37.0), skyNoise3(world / 37.0 + 19.3 - drift / 37.0)) - 0.5;
	vec2 offset = bend * 2.0 * END_HAZE_BEND * holds * distort;
	// the shimmer, on edges in depth alone: a faster wavering where the distance changes sharply round about
	if (!sky && distort > 0.0) {
		float left = hazeAhead(vScreen - vec2(2.0 / size.x, 0.0), texelFetch(uDepth, pixel - ivec2(2, 0), 0).r);
		float right = hazeAhead(vScreen + vec2(2.0 / size.x, 0.0), texelFetch(uDepth, pixel + ivec2(2, 0), 0).r);
		float below = hazeAhead(vScreen - vec2(0.0, 2.0 / size.y), texelFetch(uDepth, pixel - ivec2(0, 2), 0).r);
		float above = hazeAhead(vScreen + vec2(0.0, 2.0 / size.y), texelFetch(uDepth, pixel + ivec2(0, 2), 0).r);
		float edge = clamp(abs(log(left / right)) + abs(log(below / above)), 0.0, 1.0);
		vec3 quick = vec3(cos(turn * 15.0), sin(turn * 15.0), 0.0) * 1.5;
		vec2 waver = vec2(skyNoise3(world / 5.0 + quick), skyNoise3(world / 5.0 + 7.7 - quick)) - 0.5;
		offset += waver * 2.0 * END_HAZE_SHIMMER * holds * edge * distort;
	}
#ifdef END_FIGHT
	// During the dragon fight (E7), a little turbulence in the air at every distance past the eye's own reach: a faint, slow
	// bending, far less than the far haze's, eased in and out with the fight and following Distortion Effects as well.
	float turbulence = uEnd.z * distort * (sky ? 0.0 : smoothstep(6.0, 24.0, away));
	if (turbulence > 0.0) {
		vec3 slow = vec3(cos(turn * 4.0), sin(turn * 4.0), 0.0) * 1.2;
		vec2 stir = vec2(skyNoise3(world / 11.0 + slow), skyNoise3(world / 11.0 + 4.1 - slow)) - 0.5;
		offset += stir * 2.0 * END_FIGHT_TURBULENCE * turbulence;
	}
#endif
	// (the offsets are shares of the picture's height: the same look at every size)
	vec2 bent = vScreen + offset * vec2(size.y / size.x, 1.0);
	vec4 picture = textureLod(uPicture, bent, 0.0);
	if (sky) {
		// the sky only bends, and only where what the bent line meets is far terrain held by the haze (an island's outline)
		float there = hazeHolds(hazeAhead(bent, textureLod(uDepth, bent, 0.0).r));
		fragColor = vec4(there > 0.0 ? picture.rgb : own.rgb, own.a);
		return;
	}
	if (holds <= 0.0) {
		// (near: only what the fight's turbulence bends, if anything; else the pixel as it was)
		fragColor = vec4(picture.rgb, own.a);
		return;
	}
	// the blur: taps round the bent place, each counting as far as the haze holds where it lands (near things are not
	// spread into far ones), the place itself in full
	vec3 sum = picture.rgb;
	float total = 1.0;
	float radius = END_HAZE_BLUR * holds;
	for (int i = 0; i < 8; i++) {
		vec2 at = bent + END_HAZE_TAPS[i] * radius * vec2(size.y / size.x, 1.0);
		float weight = max(hazeHolds(hazeAhead(at, textureLod(uDepth, at, 0.0).r)), 0.0);
		sum += textureLod(uPicture, at, 0.0).rgb * weight;
		total += weight;
	}
	vec3 blurred = mix(picture.rgb, sum / total, 0.9 * holds);
	// and its own colour, cyan to lavender by turns round the sky
	vec3 tint = mix(END_HAZE_CYAN, END_HAZE_LAVENDER, 0.5 + 0.5 * sin(atan(position.z, position.x) * 2.0 + turn));
#ifdef SCENE_LIGHT
	// (the float scene holds light: the colour as light, by the curve undone)
	tint = endLightOf(tint);
#endif
	fragColor = vec4(mix(blurred, tint, END_HAZE_TINT * holds * holds), own.a);
}
