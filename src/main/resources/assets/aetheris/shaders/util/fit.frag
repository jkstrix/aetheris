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

layout(location = 0) out vec4 fragColor;

void main() {
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
#ifdef NETHER_GRADE
	// (in the Nether with its atmosphere, its grade is laid on here, but not on lava: lib/nether.glsl)
	netherUngraded = netherLavaAt(ivec2(gl_FragCoord.xy));
#endif
#ifdef SCENE_LIGHT
	scene.rgb = screenFit(scene.rgb);
#endif
#ifdef END_GRADE
	endGradeShare = endGradeKept(texelFetch(uEndMarks, ivec2(gl_FragCoord.xy), 0).z);
	scene.rgb = endGrade(scene.rgb);
#endif
	fragColor = clamp(vec4(scene.rgb + screenGrainAlways(), scene.a), 0.0, 1.0);
}
