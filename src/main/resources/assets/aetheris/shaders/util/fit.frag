#version 460 core
// The float scene fitted to the game's frame (review SH15; TerrainRenderer.SCENE_FLOAT), once, at the end of the
// engine's blended stage: the finished picture its passes drew in sixteen-bit floats is cut to the frame's eight bits
// here, with the screen's grain of half a step (lib/screen_grain.glsl), so that it is cut once and its gradients do not
// band. The grain is added whatever -Daetheris.screenGrain says: the sky has always had it, and the sky is in the float
// scene with the rest. The alpha (how much what the game and other mods drew glows, for bloom) is passed on as it is.
// Built with SCENE_FLOAT. Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2) it is fitted to the screen
// here first (lib/screen_fit.glsl).

#include "lib/terrain_frame.glsl"
#include "lib/screen_grain.glsl"
#ifdef SCENE_LIGHT
#include "lib/screen_fit.glsl"
#endif

layout(binding = 0) uniform sampler2D uScene;
#ifdef END_GRADE
// In the End with its atmosphere (terrain.EndAtmosphere, E1), built so only where the float scene holds light: the End's
// grade is laid on here, at the last, so nothing has to undo it; the G-buffer's light levels, whose mark says where the End
// portal and gateway are, which the grade leaves as they are (lib/end.glsl).
layout(binding = 1) uniform sampler2D uEndMarks;
#endif

#ifdef FINISH_LIGHT
// Built with FINISH_LIGHT as well (TerrainRenderer.finishLight): with DLSS Ray Reconstruction the float scene is given to it
// as light, unfitted and without bloom's glow (RR plan step 3, docs/analysis/2026-12-03-dlss-ray-reconstruction.md), and
// what it makes at the window's size is finished here, in place: bloom's glow, kept aside at a quarter of the render size
// (bloom/glow_aside.frag), is added to the light as bloom/composite.frag adds it, and the light is
// fitted to the screen, with the Nether's or the End's grade where it is laid on, as the float scene's finishing fits it
// (foreign/take_back.frag, SCENE_FINISH): no grain, which upscale.Upscaler.quantise adds once. The picture is read at its own
// pixel, whatever its size; the glow and the G-buffer's marks, at the render size, by the place on the screen. Also at the
// render size, in the float scene, in a frame that kept its light for ray reconstruction and was not brought up by it.
layout(binding = 3) uniform sampler2D uGlow;
// where the hand is, at the render size (foreign/hand_shown.frag): the world's glow is not laid over it, as it is not
// where it is added before the hand is drawn
layout(binding = 4) uniform sampler2D uHand;
in vec2 vScreen;

// the pixel of a picture of this size at the place on the screen
ivec2 atPlace(ivec2 size) {
	return min(ivec2(vScreen * vec2(size)), size - 1);
}

#endif
layout(location = 0) out vec4 fragColor;

void main() {
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
#ifdef FINISH_LIGHT
	scene.rgb = min(scene.rgb + textureLod(uGlow, vScreen, 0.0).rgb * (1.0 - textureLod(uHand, vScreen, 0.0).r), vec3(SCENE_LIGHT_MOST));
#endif
#ifdef NETHER_GRADE
	// (in the Nether with its atmosphere, its grade is laid on here, but not on lava: lib/nether.glsl)
#ifdef FINISH_LIGHT
	netherUngraded = netherLavaAt(atPlace(textureSize(uNetherLight, 0)));
#else
	netherUngraded = netherLavaAt(ivec2(gl_FragCoord.xy));
#endif
#endif
#ifdef SCENE_LIGHT
	scene.rgb = screenFit(scene.rgb);
#endif
#ifdef END_GRADE
#ifdef FINISH_LIGHT
	endGradeShare = endGradeKept(texelFetch(uEndMarks, atPlace(textureSize(uEndMarks, 0)), 0).z);
#else
	endGradeShare = endGradeKept(texelFetch(uEndMarks, ivec2(gl_FragCoord.xy), 0).z);
#endif
	scene.rgb = endGrade(scene.rgb);
#endif
#ifdef FINISH_LIGHT
	fragColor = vec4(scene.rgb, scene.a);
#else
	fragColor = clamp(vec4(scene.rgb + screenGrainAlways(), scene.a), 0.0, 1.0);
#endif
}
