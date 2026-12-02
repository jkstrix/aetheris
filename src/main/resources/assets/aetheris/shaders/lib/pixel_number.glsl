// A number between 0 and 1 for each pixel, for the engine's still patterns of grain (review SH18): far terrain's dissolve
// between levels of detail and at its end (far/terrain.frag), where the relief's walk begins (terrain/gbuffer.frag), where
// the light in the air's steps begin (sky/volumetric.frag), and how the relight turns its spread of places
// (foreign/light.frag). Interleaved gradient noise (Jimenez, 2014), as each had it: the same for a pixel every frame. With
// no temporal filter after it that is right, a pattern that stands still on the screen instead of crawling. But a temporal
// filter (DLSS, or the engine's own temporal upscaler) averages what changes from frame to frame, and a still pattern
// passes through it as a pattern. So while one is on (the world is shifted by the jitter, uJitter.w) and the switch says
// so (uCameraFraction.w), the pixel is taken as moved on by 5.588238 pixels for each phase of the jitter's sequence, as
// Jimenez moves it from frame to frame: over the sequence each pixel takes numbers spread from 0 to 1, and the filter
// makes of each pattern its average, the dissolves cross-fades, the shafts and the relief without their grain. For fragment
// shaders that include lib/terrain_frame.glsl.
float pixelNumberNow() {
	vec2 pixel = gl_FragCoord.xy;
	if (uCameraFraction.w > 0.5 && uJitter.w > 0.0)
		pixel += 5.588238 * uJitter.z;
	return fract(52.9829189 * fract(dot(pixel, vec2(0.06711056, 0.00583715))));
}
