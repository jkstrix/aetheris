#version 460 core
// The float scene takes back from the game's frame what was drawn into the frame alone since the two were last the same
// (review SH15; TerrainRenderer.SCENE_FLOAT; lib/scene_take_back.glsl), where nothing is relit: after the engine's glowing
// text, and in place of the relight while that is switched off. Drawn into the float scene, which each pixel reads at
// itself (TerrainRenderer says so to the device first); every other pixel is left as it is. Built with SCENE_FLOAT.
// Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2), what is taken back is the light the frame's colour
// stands for (lib/screen_fit.glsl, screenUnfit). And built with SCENE_FINISH as well, once the world is drawn
// (TerrainRenderer.finishedScene): every pixel is written, what is taken back as the frame has it and the rest fitted to
// the screen, so that the float scene is the finished picture for what brings it up to the window's size.

#include "lib/terrain_frame.glsl"
#include "lib/screen_grain.glsl"
#ifdef SCENE_LIGHT
#include "lib/screen_fit.glsl"
#endif
#include "lib/scene_take_back.glsl"

// the game's frame, and the float scene being drawn into
layout(binding = 0) uniform sampler2D uFrame;
layout(binding = 1) uniform sampler2D uScene;
#ifdef END_GRADE
// In the End with its atmosphere, built so for the finishing alone (terrain.EndAtmosphere, E1): the frame was fitted with
// the End's grade (util/fit.frag), and the rest is fitted with it here too; the G-buffer's light levels, whose mark says
// where the End portal and gateway are, which the grade leaves as they are (lib/end.glsl).
layout(binding = 3) uniform sampler2D uEndMarks;
#endif

layout(location = 0) out vec4 fragColor;

void main() {
	ivec2 pixel = ivec2(gl_FragCoord.xy);
	vec4 frame = texelFetch(uFrame, pixel, 0);
#ifdef NETHER_GRADE
	// (in the Nether with its atmosphere, the finishing fits with its grade, as util/fit.frag fitted the frame: not on lava)
	netherUngraded = netherLavaAt(pixel);
#endif
#ifdef SCENE_FINISH
	vec4 scene = texelFetch(uScene, pixel, 0);
#ifdef END_GRADE
	endGradeShare = endGradeKept(texelFetch(uEndMarks, pixel, 0).z);
	fragColor = takenBack(frame, scene) ? frame : vec4(endGrade(screenFit(scene.rgb)), scene.a);
#else
	fragColor = takenBack(frame, scene) ? frame : vec4(screenFit(scene.rgb), scene.a);
#endif
#else
	if (!takenBack(frame, texelFetch(uScene, pixel, 0)))
		discard;
#ifdef SCENE_LIGHT
	fragColor = vec4(screenUnfit(frame.rgb), frame.a);
#else
	fragColor = frame;
#endif
#endif
}
