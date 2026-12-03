#version 460 core
// The float scene holding light (review SH15, stage 2; TerrainRenderer.SCENE_LIGHT, lib/screen_fit.glsl), turned into
// what a pass that reads it needs, each pixel from its own. Built with SCENE_FLOAT and SCENE_LIGHT, and one of:
//   (nothing)            the copy water looks through (GbufferTargets.behindWater): the float scene fitted to the screen,
//                        so the water reads it as it always has;
//   SCENE_GLASS_FINISHED the same, and the float scene itself fitted in place beside it (glass blended in finished colour,
//                        TerrainRenderer.SCENE_LIGHT_GLASS off), which the blended pass then draws into as stage 1's does;
//   UNFIT                after that pass, the float scene turned back to light, in place;
//   HISTORY              the copy kept for next frame's reflections: the float scene fitted to the screen with the curve
//                        alone undone, which is what the reflections undid of the finished picture themselves before
//                        (lib/reflection.glsl, fromScreen), so what is reflected looks as it did; and the light above
//                        what the screen can show (lib/screen_fit.glsl, sceneLight) beside it, so that a lamp, lava
//                        and the sun are reflected as bright as they are.
// The alpha (the relight's marks of what glows) is passed on as it is.

#include "lib/terrain_frame.glsl"
#include "lib/screen_fit.glsl"

layout(binding = 0) uniform sampler2D uScene;

layout(location = 0) out vec4 fragColor;
#ifdef SCENE_GLASS_FINISHED
layout(location = 1) out vec4 sceneColor;
#endif

void main() {
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
#if defined(UNFIT)
	fragColor = vec4(screenUnfit(scene.rgb), scene.a);
#elif defined(HISTORY)
	fragColor = vec4(min(screenUncurveAsReflected(screenFit(scene.rgb)) + sceneAbove(scene.rgb), vec3(SCENE_LIGHT_MOST)), scene.a);
#else
	fragColor = vec4(screenFit(scene.rgb), scene.a);
#endif
#ifdef SCENE_GLASS_FINISHED
	sceneColor = fragColor;
#endif
}
