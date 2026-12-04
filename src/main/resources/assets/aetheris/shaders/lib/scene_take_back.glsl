// Whether the float scene is to take a pixel back from the game's frame (review SH15; TerrainRenderer.SCENE_FLOAT). The
// sky and the lighting pass write the frame and the float scene together, the frame as the float scene cut to eight bits
// with the screen's grain; what is drawn into the frame after them and is not relit is in the frame alone: a creature's
// round shadow, the cracks of a block being broken, a sky the game or another mod draws, glowing text. Where the frame is
// no longer the float scene so cut (by more than half a step of the eight bits, and a little for the float scene's own
// rounding in sixteen bits), the frame is what the picture is, and the float scene takes it. The frame may have the grain
// or not: the sky has always had it, the passes that write the picture only as -Daetheris.screenGrain says.
// Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2), it is fitted to the screen before it is compared
// (lib/screen_fit.glsl, which a shader built so includes first).
// For fragment shaders built with SCENE_FLOAT that include lib/terrain_frame.glsl and lib/screen_grain.glsl.

const float TAKE_BACK_STEP = 0.6 / 255.0;

bool takenBack(vec4 frame, vec4 scene) {
#ifdef SCENE_LIGHT
	scene.rgb = screenFit(scene.rgb);
#endif
#ifdef END_GRADE
	// (in the End with its atmosphere, once the frame has been fitted with the End's grade: lib/end.glsl)
	scene.rgb = endGrade(scene.rgb);
#endif
	vec4 grained = clamp(vec4(scene.rgb + screenGrainAlways(), scene.a), 0.0, 1.0);
	vec4 plain = clamp(vec4(scene.rgb + frameGrain(), scene.a), 0.0, 1.0);
	vec4 offGrained = abs(frame - grained), offPlain = abs(frame - plain);
	return min(max(max(offGrained.r, offGrained.g), max(offGrained.b, offGrained.a)), max(max(offPlain.r, offPlain.g), max(offPlain.b, offPlain.a))) > TAKE_BACK_STEP;
}
