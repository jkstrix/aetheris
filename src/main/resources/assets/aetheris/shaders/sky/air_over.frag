#version 460 core
// The light in the air (sky/volumetric.frag), drawn at half the frame's size, laid over the frame with regard to depth
// (review SH17). A plain stretch (util/blit.frag) blends each full-size pixel from the four half-size pixels round it
// whatever they stood for: along the outline of a near thing against a far one, "a little haze, near" and "much haze,
// far" were blended across the edge, and the far side's haze leaked a pixel or two onto the near thing (a pale fringe
// round trees and roofs against hazy hills, strongest with far terrain, where the haze reaches 0.7), the near side's lack
// of it onto the far. Here each of the four counts as the stretch would count it, but only as far as the depth it was
// worked out from is near this pixel's own: within a twentieth of the distance it counts in full, beyond three twentieths
// not at all. Where all four are of about this pixel's depth, as nearly everywhere, it is the plain stretch; where none
// is, the nearest in depth is taken.

#include "lib/terrain_frame.glsl"

// the light in the air at half size (colour, and how much of it), and the frame's depth at full size, the same the half-size
// pass read
layout(binding = 0) uniform sampler2D uAir;
layout(binding = 1) uniform sampler2D uDepth;
#ifdef NETHER_AIR
// In the Nether with its atmosphere (lib/nether_air.glsl): the G-buffer's light levels, whose mark says where lava is,
// over which nothing of the air is laid
layout(binding = 3) uniform sampler2D uLight;
#endif
#ifdef END_AIR
// In the End with its atmosphere (lib/end_air.glsl): the G-buffer's light levels, whose mark says where the End portal and
// gateway are, over which nothing of the air is laid near by
layout(binding = 3) uniform sampler2D uLight;
#endif

in vec2 vScreen;
#ifdef NETHER_LAYERED

// (as lib/nether_air.glsl has them: from how far the air comes over lava, where it is in full, and the most of it)
const float NETHER_LAVA_CLEAR = 16.0, NETHER_LAVA_UNDER = 48.0, NETHER_LAVA_AIR_MOST = 0.6;
#endif

layout(location = 0) out vec4 fragColor;

// How far in front of the camera what was drawn at a place is; the sky, beyond everything.
float ahead(vec2 place, float depth) {
	return depth >= 1.0 ? 1.0e6 : distanceAhead(place, depth);
}

#ifdef SCENE_LIGHT
// (built for the float scene holding light this is the pass's main, run by the one at the end of the file)
#define main airOverMain
#endif
void main() {
	ivec2 whole = textureSize(uDepth, 0), half_ = textureSize(uAir, 0);
	float here = ahead(vScreen, texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r);
	// the four half-size pixels round this pixel's middle, and how much the stretch counts each
	vec2 at = vScreen * vec2(half_) - 0.5;
	ivec2 corner = ivec2(floor(at));
	vec2 within = at - vec2(corner);
	vec4 sum = vec4(0.0), nearestAir = vec4(0.0);
	float total = 0.0, nearest = 1.0e9;
	for (int i = 0; i < 4; i++) {
		ivec2 offset = ivec2(i & 1, i >> 1);
		ivec2 one = clamp(corner + offset, ivec2(0), half_ - 1);
		// (the half-size pass found its depth by place on the screen: sky/volumetric.frag)
		vec2 itsPlace = (vec2(one) + 0.5) / vec2(half_);
		float there = ahead(itsPlace, texelFetch(uDepth, ivec2(itsPlace * vec2(whole)), 0).r);
		float apart = abs(there - here) / max(min(there, here), 1.0e-3);
		vec2 share = mix(1.0 - within, within, vec2(offset));
		float weight = share.x * share.y * (1.0 - smoothstep(0.05, 0.15, apart));
		vec4 air = texelFetch(uAir, one, 0);
		sum += air * weight;
		total += weight;
		if (apart < nearest) {
			nearest = apart;
			nearestAir = air;
		}
	}
	fragColor = total > 1.0e-4 ? sum / total : nearestAir;
#ifdef NETHER_AIR
	// (nothing of the Nether's air on lava's own pixels, not even what a neighbour of the half-size picture would bring: its
	// pattern reads exactly as it does without the atmosphere)
	if (texelFetch(uLight, ivec2(gl_FragCoord.xy), 0).z > 0.998 && texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r < 1.0)
#ifdef NETHER_LAYERED
		// (with the layered atmosphere: none near the eye, eased in with distance, never hiding all of it, whatever a
		// neighbour of the half-size picture brings: lib/nether_air.glsl)
		fragColor.a = min(fragColor.a * smoothstep(NETHER_LAVA_CLEAR, NETHER_LAVA_UNDER, here), NETHER_LAVA_AIR_MOST);
#else
		fragColor = vec4(0.0);
#endif
#endif
#ifdef END_AIR
	// (nothing of the End's air on the End portal's or gateway's own pixels near by, so they read exactly as without the
	// atmosphere; far off the haze comes back over them as over everything, so a far portal does not stand out of it)
	// (and nothing on lava's own pixels at any distance, not even what a neighbour of the half-size picture would bring: the
	// owner's rule for lava, as in the Nether)
	float endMark = texelFetch(uLight, ivec2(gl_FragCoord.xy), 0).z;
	if (texelFetch(uDepth, ivec2(gl_FragCoord.xy), 0).r < 1.0) {
		if (endLavaMark(endMark))
			fragColor = vec4(0.0);
		else if (endPortalMark(endMark))
			fragColor *= smoothstep(32.0, 96.0, here);
	}
#endif
}
#ifdef SCENE_LIGHT
#undef main
// Built for the float scene holding light (review SH15, stage 2; TerrainRenderer.SCENE_LIGHT), with SCENE_FLOAT: drawn
// into the float scene reading its own pixel (TerrainRenderer says so to the device first), the light in the air laid over
// the picture fitted to the screen, in finished colour as the frame's blending did, and the result kept as light
// (lib/screen_fit.glsl, sceneOver), so its look is as it was. Where there is none, the pixel is left as it is.
layout(binding = 2) uniform sampler2D uScene;
#include "lib/screen_fit.glsl"
void main() {
	airOverMain();
	fragColor = clamp(fragColor, 0.0, 1.0);
	if (fragColor.a <= 0.0)
		discard;
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
	fragColor = vec4(sceneOver(scene.rgb, fragColor), scene.a);
}
#endif
