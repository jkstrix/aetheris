#version 460 core
// Bloom, last step: the spread glow laid over the picture, and the bulb itself made brighter where it glows.

#include "lib/terrain_frame.glsl"
#include "lib/screen_grain.glsl"

// the glow spread tightly, and widely
layout(binding = 0) uniform sampler2D uNear;
layout(binding = 1) uniform sampler2D uWide;

in vec2 vScreen;

float flameHash(vec2 p) {
	vec3 q = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
	q += dot(q, q.yzx + 33.33);
	return fract((q.x + q.y) * q.z);
}

float flameNoise(vec2 p) {
	vec2 cell = floor(p), within = fract(p);
	within = within * within * (3.0 - 2.0 * within);
	return mix(mix(flameHash(cell), flameHash(cell + vec2(1.0, 0.0)), within.x),
		mix(flameHash(cell + vec2(0.0, 1.0)), flameHash(cell + vec2(1.0, 1.0)), within.x), within.y);
}

// The flame of a torch carried in the hand. The hand's glow, gathered and spread (uNear), is where the torch's head is
// on the screen; the flame is that glow drawn upward from there in a tongue that narrows, sways and breaks up as it
// rises, white-hot at its root and through yellow and orange to red at its tip.
vec4 heldFlame() {
	float code = floor((floor(uPyramid.w) - 1.0) * 0.5 + 0.5);
	float burning = floor(code / 4.0);
	bool right = vScreen.x > 0.5;
	if (burning < 0.5 || !(burning > 2.5 || (right ? burning < 1.5 : burning > 1.5)))
		return vec4(0.0);
	vec2 texel = 1.0 / vec2(textureSize(uNear, 0));
	float unit = float(textureSize(uNear, 0).y) / 270.0, time = uTime.x;
	float heat = 0.0;
	for (int step = 1; step <= 12; step++) {
		float rise = float(step) / 12.0;
		// what is this far below: the tongue leans as it rises, this way and that
		float lean = (flameNoise(vec2(vScreen.y * 9.0 - time * 2.6, time * 1.3)) - 0.5) * 14.0 * rise
			+ (flameNoise(vec2(vScreen.x * 30.0, vScreen.y * 22.0 - time * 5.0)) - 0.5) * 5.0 * rise;
		vec2 below = vScreen - vec2(lean, float(step) * 2.6) * unit * texel;
		vec3 glow = textureLod(uNear, below, 0.0).rgb;
		heat += max(glow.r, max(glow.g, glow.b)) * (1.0 - rise) * (1.0 - rise);
	}
	// broken into licks that climb
	float licks = flameNoise(vec2(vScreen.x * 46.0 / unit * unit, vScreen.y * 30.0 - time * 6.5));
	heat *= 0.55 + 0.9 * licks;
	// never quite still
	heat *= 0.85 + 0.15 * sin(time * 17.0) * sin(time * 7.3);
	// (the flame stands over the torch's head, not on it: where the glow is already strong, there is the head itself)
	vec3 here = textureLod(uNear, vScreen, 0.0).rgb;
	heat *= 1.0 - smoothstep(0.10, 0.35, max(here.r, max(here.g, here.b)));
	float flame = smoothstep(0.06, 0.6, heat * 3.2);
	vec3 colour = mix(vec3(0.9, 0.16, 0.02), vec3(1.0, 0.55, 0.08), smoothstep(0.1, 0.45, flame));
	colour = mix(colour, vec3(1.0, 0.9, 0.5), smoothstep(0.45, 0.8, flame));
	colour = mix(colour, vec3(1.0, 1.0, 0.92), smoothstep(0.8, 1.0, flame));
	return vec4(colour, flame);
}

layout(location = 0) out vec4 fragColor;

#ifdef SCENE_FLOAT
// (built for the float scene this is the pass's main, run by the one at the end of the file)
#define main bloomMain
#endif
void main() {
	vec3 glow = (textureLod(uNear, vScreen, 0.0).rgb * 1.6 + textureLod(uWide, vScreen, 0.0).rgb * 2.4) * uShadowFar.w;
	// laid over as light is: the picture keeps what the glow does not cover
	float most = clamp(max(glow.r, max(glow.g, glow.b)), 0.0, 0.92);
	fragColor = most > 0.002 ? vec4(glow / most, most) : vec4(0.0);
	// (over the hand's own glow, the flame of a torch it holds)
	if (uPyramid.w > 0.5) {
		vec4 flame = heldFlame();
		if (flame.a > fragColor.a * 0.6)
			fragColor = vec4(mix(fragColor.rgb, flame.rgb, flame.a / max(flame.a + fragColor.a, 0.001)), max(fragColor.a, flame.a * 0.95));
	}
	// (with the screen's grain, lib/screen_grain.glsl, where anything is laid over the picture: a glow's skirt fades over
	// many pixels by a step at a time)
	if (fragColor.a > 0.0)
		fragColor += screenGrain();
}
#ifdef SCENE_FLOAT
#undef main
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT): what the pass writes is held to the range the
// game's eight-bit frame held it to, so that it is laid over the picture as it was.
// Where the float scene holds light (SCENE_LIGHT; review SH15, stage 2), bloom is laid over it in light: the pass draws
// into it reading its own pixel (TerrainRenderer says so to the device first); what was gathered is light
// (bloom/bright.frag), and the spread glow is added to the light of the float scene as light is, with nothing held back
// for what the glow covers, before the picture is fitted to the screen. Where there is no glow the pixel is left as it is.
// So a glow is fitted with the light it lies on, eases into white as light does, and is as bright as what gives it off.
// Its strength is the setting's (uShadowFar.w) times BLOOM_IN_LIGHT, chosen so that the spread glow of a lamp whose bulb
// is just short of white (95 of 100 of the screen's range) lies over a middling daylit picture (six tenths) about as
// brightly as it did laid over the finished colour (the light a step of the screen stands for there, 1.76 over the
// exposure, against the bulb's 2.24: 0.95 x 1.76 / 2.24); where it lies over darker ground, as at night, its faint skirts
// are fainter than they were and its heart brighter, as light's are. A first choice, for the owner to tune by eye.
#ifdef SCENE_LIGHT
layout(binding = 2) uniform sampler2D uScene;
#include "lib/screen_fit.glsl"
const float BLOOM_IN_LIGHT = 0.75;
#endif
void main() {
#ifdef SCENE_LIGHT
	vec3 glow = (textureLod(uNear, vScreen, 0.0).rgb * 1.6 + textureLod(uWide, vScreen, 0.0).rgb * 2.4) * uShadowFar.w * BLOOM_IN_LIGHT;
	if (max(glow.r, max(glow.g, glow.b)) <= 0.0)
		discard;
	vec4 scene = texelFetch(uScene, ivec2(gl_FragCoord.xy), 0);
	fragColor = vec4(min(scene.rgb + glow, vec3(SCENE_LIGHT_MOST)), scene.a);
#else
	bloomMain();
	fragColor = clamp(fragColor, 0.0, 1.0);
#endif
}
#endif
