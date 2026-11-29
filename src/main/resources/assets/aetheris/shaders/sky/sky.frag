#version 460 core
// The engine's sky, drawn over the whole frame where the game would draw its own: before the terrain, and before
// anything another mod draws at a distance, all of which is then drawn over it (docs/architecture/11-sky-and-atmosphere.md).

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

void main() {
	// which way this pixel looks
	vec4 far = uInverseViewProjection * vec4(vec3(vScreen, 1.0) * 2.0 - 1.0, 1.0);
	vec3 direction = normalize(far.xyz / far.w);
	// fitted to the screen as the terrain is (lib/lighting.glsl, toScreen), so the two meet at the horizon
	vec3 colour = lookNightSky(lookTwilightSky(lookSkyColour(pow(1.0 - exp(-skyLight(direction) * uTime.z), vec3(1.0 / 2.2)), direction), direction), direction);
	// a grain finer than one step of the screen's range: without it a sky this smooth shows as bands
	float grain = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453);
	fragColor = vec4(colour + (grain - 0.5) / 255.0, 1.0);
}
