// A grain of half a step of an eight-bit screen either way, for the last line of the passes that write the picture
// (review SH16): the lighting pass, water and glass, the light in the air and bloom. The picture is kept in eight bits,
// and smooth, dark, wide gradients show in it as bands: at night the whole picture lies in the bottom twenty steps (the
// look's night haze is 8, 9 and 18 of 255), under water one gradient covers the frame, and a lamp's glow and bloom's
// skirts fade over many pixels. The sky has had the same grain all along (sky/sky.frag), "or a sky this smooth shows as
// bands". It stands still, as the sky's does, and is too fine to be seen as grain. Nought where uCameraBlock.w says it is
// off (-Daetheris.screenGrain=false), as before. For fragment shaders that include lib/terrain_frame.glsl.
float screenGrain() {
	if (uCameraBlock.w != 1)
		return 0.0;
	return (fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453) - 0.5) / 255.0;
}
