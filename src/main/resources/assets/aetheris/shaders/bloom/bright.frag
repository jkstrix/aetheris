#version 460 core
// Bloom, first step: what glows, at a quarter of the frame's size. A thing that gives off light is brighter than the
// screen can show; what the eye (and a camera) sees of that is a soft light spread round it. So the parts of the
// picture that give off light are gathered here, spread out by bloom/blur.frag, and laid back over the picture by
// bloom/composite.frag. What glows is known from the G-buffer (its light layer's third number), not guessed from how
// bright a pixel is: a white wall in the sun does not bloom, a lamp's bulb does.

#include "lib/terrain_frame.glsl"

layout(binding = 0) uniform sampler2D uFrame;
// the G-buffer's light and albedo, the frame's depth and the terrain's (1 where there is no terrain)
layout(binding = 1) uniform sampler2D uLight;
layout(binding = 2) uniform sampler2D uAlbedo;
layout(binding = 3) uniform sampler2D uFrameDepth;
layout(binding = 4) uniform sampler2D uTerrainDepth;
// the picture as it stood just before the hand was drawn
layout(binding = 5) uniform sampler2D uBeforeHand;
// how much blended terrain glows (terrain/forward.frag's second output), which the G-buffer does not know
layout(binding = 6) uniform sampler2D uBlendedGlow;
#ifdef SCENE_LIGHT
// Where uFrame is the float scene holding light (review SH15, stage 2): what glows is gathered as light, as bright as it
// is (a lamp's bulb, lava and the like keep their light above the screen's white there: lib/screen_fit.glsl, sceneLight),
// and spread and laid back over the float scene as light (bloom/composite.frag). Each pixel at most this many times the
// light the curve makes white (about 9.2 over the exposure), so that one pixel of the sun's glint does not spread a sheet.
const float BLOOM_LIGHT_MOST = 32.0 * 9.21;
#endif

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 size = textureSize(uFrame, 0), base = ivec2(vScreen * vec2(size)) & ~3;
	vec3 sum = vec3(0.0);
	for (int y = 0; y < 4; y++)
		for (int x = 0; x < 4; x++) {
			ivec2 pixel = min(base + ivec2(x, y), size - 1);
			vec4 frame = texelFetch(uFrame, pixel, 0);
#ifdef SCENE_LIGHT
			frame.rgb = clamp(frame.rgb, 0.0, BLOOM_LIGHT_MOST / uTime.z);
#endif
			// (where there is terrain its depth is under 1; the albedo's alpha was read only to ask that: review SH7)
			float terrainDepth = texelFetch(uTerrainDepth, pixel, 0).r;
			bool terrain = terrainDepth < 1.0 && texelFetch(uFrameDepth, pixel, 0).r >= terrainDepth - 3.0e-7;
			float glows;
			if (uPyramid.w > 0.5) {
				// (for the hand, which is drawn after the world and has a bloom of its own: the hand is what is not as the
				// picture stood before it was drawn, and the glow of the world has been spread already; the light layer and
				// the blended glow, which this takes the place of, are not read)
				glows = distance(frame.rgb, texelFetch(uBeforeHand, pixel, 0).rgb) > 1.5 / 255.0 ? clamp((1.0 - frame.a) / 0.9, 0.0, 1.0) : 0.0;
			} else {
				// terrain says in the G-buffer how much it glows; what the game or another mod drew in front of it (a lamp's
				// lens, lava in a tank) was marked in the frame's alpha when it was relit (foreign/light.frag)
				glows = terrain ? texelFetch(uLight, pixel, 0).z : clamp((1.0 - frame.a) / 0.9, 0.0, 1.0);
				glows = max(glows, texelFetch(uBlendedGlow, pixel, 0).r);
			}
			// (lava, which glows all over and is marked with the most there is: a lake of it spreading at full strength
			// went white)
			// (and the End portal's, marked a little under that: luminous, not bright)
			if (terrain && glows > 0.988 && glows < 0.996)
				glows = 0.3;
			if (terrain && glows > 0.998)
				glows = 0.2;
#ifdef TEXTURE_GLOW_BLOOM
			// (and half of what glows only because a resource pack's map says so, glowing ores and the like, which the
			// G-buffer marks in its albedo's alpha: terrain/gbuffer.frag. The owner, 2026-12-08: "I would lower the bloom on
			// emissive textures". A lamp's bulb, a flame, lava and portals are spread as they were.)
			if (terrain && uPyramid.w <= 0.5 && glows > 0.0 && glows < 0.988) {
				float mark = texelFetch(uAlbedo, pixel, 0).a;
				if (mark > 0.5 && mark < 0.9)
					glows *= 0.5;
			}
#endif
			if (glows > 0.0)
				sum += frame.rgb * glows;
		}
	// (the hand's glow is gathered more strongly than a lamp's across the street: what is held, the flame of a torch
	// above all, is drawn in the eight-bit range, where a lamp in the world is drawn in its light, and its glow was faint
	// beside theirs; the owner, 2026-12-06: "There should be bloom when they are in your hand")
	fragColor = vec4(sum / 16.0 * (uPyramid.w > 0.5 ? 1.4 : 1.0), 1.0);
}
