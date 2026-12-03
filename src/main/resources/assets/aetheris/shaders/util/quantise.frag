#version 460 core
// The float scene's way out (review SH15; terrain.TerrainRenderer.SCENE_FLOAT, upscale.Upscaler.quantise): the world's
// finished picture in sixteen-bit floats, brought up to the window's size by the temporal upscaler, DLSS or a stretch and
// worked on by motion blur in floats, is cut to the window's eight bits here, once, with the screen's grain of half a step
// (the same grain as lib/screen_grain.glsl's, which needs the frame's numbers this pass is not given), so that its
// gradients do not band. The alpha is passed on as it is.

layout(binding = 0) uniform sampler2D uPicture;

layout(location = 0) out vec4 fragColor;

void main() {
	vec4 picture = texelFetch(uPicture, ivec2(gl_FragCoord.xy), 0);
	float grain = (fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
	fragColor = clamp(vec4(picture.rgb + grain, picture.a), 0.0, 1.0);
}
