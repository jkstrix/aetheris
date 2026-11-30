#version 460 core
// Bloom, first step: what glows, at a quarter of the frame's size. A thing that gives off light is brighter than the
// screen can show; what the eye (and a camera) sees of that is a soft light spread round it. So the parts of the
// picture that give off light are gathered here, spread out by bloom/blur.frag, and laid back over the picture by
// bloom/composite.frag. What glows is known from the G-buffer (its light layer's third number), not guessed from how
// bright a pixel is: a white wall in the sun does not bloom, a lamp's bulb does.

layout(binding = 0) uniform sampler2D uFrame;
// the G-buffer's light and albedo (alpha: where there is terrain), the frame's depth and the terrain's
layout(binding = 1) uniform sampler2D uLight;
layout(binding = 2) uniform sampler2D uAlbedo;
layout(binding = 3) uniform sampler2D uFrameDepth;
layout(binding = 4) uniform sampler2D uTerrainDepth;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 size = textureSize(uFrame, 0), base = ivec2(vScreen * vec2(size)) & ~3;
	vec3 sum = vec3(0.0);
	for (int y = 0; y < 4; y++)
		for (int x = 0; x < 4; x++) {
			ivec2 pixel = min(base + ivec2(x, y), size - 1);
			vec4 frame = texelFetch(uFrame, pixel, 0);
			bool terrain = texelFetch(uAlbedo, pixel, 0).a > 0.0 && texelFetch(uFrameDepth, pixel, 0).r >= texelFetch(uTerrainDepth, pixel, 0).r - 3.0e-7;
			// terrain says in the G-buffer how much it glows; what the game or another mod drew in front of it (a lamp's
			// lens, lava in a tank) was marked in the frame's alpha when it was relit (foreign/light.frag)
			float glows = terrain ? texelFetch(uLight, pixel, 0).z : clamp((1.0 - frame.a) / 0.9, 0.0, 1.0);
			// (lava, which glows all over and is marked with the most there is: a lake of it spreading at full strength
			// went white)
			if (terrain && glows > 0.998)
				glows = 0.2;
			if (glows > 0.0)
				sum += frame.rgb * glows;
		}
	fragColor = vec4(sum / 16.0, 1.0);
}
