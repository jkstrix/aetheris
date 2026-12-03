// A grain of half a step of an eight-bit screen either way, for the last line of the passes that write the picture
// (review SH16): the lighting pass, water and glass, the light in the air and bloom. The picture is kept in eight bits,
// and smooth, dark, wide gradients show in it as bands: at night the whole picture lies in the bottom twenty steps (the
// look's night haze is 8, 9 and 18 of 255), under water one gradient covers the frame, and a lamp's glow and bloom's
// skirts fade over many pixels. The sky has had the same grain all along (sky/sky.frag), "or a sky this smooth shows as
// bands". It stands still, as the sky's does, and is too fine to be seen as grain. Nought where uCameraBlock.w says it is
// off (-Daetheris.screenGrain=false), as before. For fragment shaders that include lib/terrain_frame.glsl.
#ifdef SCENE_FLOAT
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT), a pass draws into a picture that is not cut to
// eight bits, and adds no grain of its own: the grain is added once, where the picture is fitted to the game's frame
// (util/fit.frag). The grain itself, whatever the switch says, for the fit (the sky has always had it, and needs it), and
// the grain as the passes that write the game's frame give it there, nought with the switch off.
float screenGrainAlways() {
	return (fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
}
float frameGrain() {
	return uCameraBlock.w != 1 ? 0.0 : screenGrainAlways();
}
// (and whether the pass asked for the grain at the pixel: a pass that writes the game's frame beside the float scene
// gives the frame the grain where it always did, terrain/resolve.frag)
bool screenGrained = false;
#define screenGrain() (screenGrained = true, 0.0)
#else
float screenGrain() {
	if (uCameraBlock.w != 1)
		return 0.0;
	return (fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
}
#endif
