#version 460 core
// The motion vectors' debug view (TerrainRenderer.DebugLayer.MOTION): each pixel's motion as a colour, in place of the
// world. Grey is no motion; red goes up or down with motion across and green with motion up, by half its range for 16
// pixels of motion. Pixels the game or another mod drew, which have the camera's motion only, are darker. Pixels whose
// surface was not on the screen last frame are magenta.

#include "lib/terrain_frame.glsl"

layout(binding = 3) uniform sampler2D uMotion;

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec4 motion = texelFetch(uMotion, pixel, 0);
	if (motion.a < 0.5) {
		fragColor = vec4(1.0, 0.0, 1.0, 1.0);
		return;
	}
	vec2 pixels = motion.xy * vec2(textureSize(uMotion, 0));
	vec3 shown = vec3(0.5 + clamp(pixels / 32.0, -0.5, 0.5), 0.5);
	fragColor = vec4(motion.b > 0.5 ? shown : shown * 0.55, 1.0);
}
