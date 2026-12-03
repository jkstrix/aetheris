#version 460 core
// Draws a picture over the whole target, stretched to fit and smoothed between its pixels: for laying a picture made
// at a smaller size over the frame.

layout(binding = 0) uniform sampler2D uSource;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

#ifdef SCENE_LIGHT
// Built for the float scene holding light (review SH15, stage 2; TerrainRenderer.SCENE_LIGHT), with SCENE_FLOAT, for the
// light in the air stretched over it: drawn into the float scene reading its own pixel (TerrainRenderer says so to the
// device first), the picture laid over the float scene fitted to the screen, in finished colour as the frame's blending
// did, and the result kept as light (lib/screen_fit.glsl, sceneOver). Where nothing is laid over, the pixel is left as it is.
#include "lib/terrain_frame.glsl"
#include "lib/screen_fit.glsl"
layout(binding = 2) uniform sampler2D uScene;

void main() {
	vec4 over = clamp(textureLod(uSource, vScreen, 0.0), 0.0, 1.0);
	if (over.a <= 0.0)
		discard;
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
	fragColor = vec4(sceneOver(scene.rgb, over), scene.a);
}
#else
void main() {
	fragColor = textureLod(uSource, vScreen, 0.0);
}
#endif
