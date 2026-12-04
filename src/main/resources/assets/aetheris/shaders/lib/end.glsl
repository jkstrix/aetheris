// The End's atmosphere (work list O6; docs/analysis/2026-12-03-end-atmosphere-plan.md; terrain.EndAtmosphere): what its
// steps share. Included at the end of lib/terrain_frame.glsl when a pass is built with END_ATMOSPHERE, which only the
// passes' End variants are; they are drawn only in the End, and only while the setting End Atmosphere is on. Every other
// build of every pass is without it, and is the text it was before (terrain.EndAtmosphereTest). Each step is asked for by
// a name of its own (END_LIGHT and so on), given only while its switch is on.
//
// The End portal and gateway are the things not to touch (O5, approved 2026-11-30: lib/endvoid.glsl): nothing here
// recolours their surfaces. Each step knows them by the G-buffer's mark (light given off between 0.988 and 0.996, as
// lib/lighting.glsl's surfaceLight knows them) and leaves them as they are.

const vec3 END_LUMA = vec3(0.299, 0.587, 0.114);
// The engine's clock goes round every 180 seconds (uTime.x): everything that moves here goes round a whole number of times
// in it, so nothing jumps when it starts again.
const float END_CLOCK = 180.0;

// A colour as the screen shows it, taken back to light by the curve undone (as lib/lighting.glsl's toScreen fits it, the
// exposure and then the gamma): the air and the sky give their colours as the screen is to show them, and keep that look at
// any exposure.
vec3 endLightOf(vec3 screen) {
	vec3 c = pow(clamp(screen, 0.0, 0.98), vec3(2.2));
	return -log(1.0 - c) / max(uTime.z, 1.0e-3);
}

// Whether a G-buffer light level's glow (its third number) is the mark of the End portal's or gateway's surface.
bool endPortalMark(float glow) {
	return glow > 0.988 && glow < 0.996;
}

// Whether it is lava's mark (light given off above 0.998, as the Nether's atmosphere knows lava). The owner's rule for
// lava, the Nether's (2026-12-04), holds here too: nothing of the End's atmosphere darkens, covers, bends or recolours a
// lava pixel; its top and its falls keep their own colours and brightness at every distance.
bool endLavaMark(float glow) {
	return glow > 0.998;
}

// Whether a G-buffer mark is one of the surfaces the End's atmosphere leaves exactly as they are: the End portal and
// gateway, and lava.
bool endKeptMark(float glow) {
	return endPortalMark(glow) || endLavaMark(glow);
}

// The colour of the light from nowhere, at a brightness of one (by END_LUMA): it drifts between grey-violet and grey-teal,
// once round in the clock's 180 seconds, with a slower swell of the second turn over it so it never swings evenly. Shared
// by the light on the ground (END_LIGHT) and the air's own light (END_AIR), so the two always agree.
vec3 endAmbientHue() {
	float turn = uTime.x * (6.2831853 / END_CLOCK);
	float drift = 0.5 + 0.38 * sin(turn) + 0.12 * sin(2.0 * turn + 1.7);
	vec3 hue = mix(vec3(0.98, 0.90, 1.16), vec3(0.84, 1.02, 1.06), drift);
	return hue / dot(hue, END_LUMA);
}

#ifdef END_LIGHT
// ---- E1. Light from nowhere
//
// In the End the game's lightmap has a flat, bright floor with a green cast (its forced bright light), and with no sun and
// every face shaded by its direction that is what makes the End read as a lit cave. The floor is taken down to a weak light
// from all round in the drifting colour above, the same on every face (lib/lighting.glsl leaves out its shading by
// direction), so form comes from occlusion, the materials' own, and what nothing reaches is near black. Block light (a
// torch, an end rod) is kept as the game gives it, over the new floor.
// How much of the game's floor is kept, by brightness, as the light from all round.
const float END_FLOOR_KEPT = 0.42;

// The game's block light at a place (as light, from its lightmap), with the floor replaced: {none} is the lightmap with no
// light at all.
vec3 endLightBlocks(vec3 fromBlocks, vec3 none) {
	vec3 above = max(fromBlocks - none, vec3(0.0));
	return above + endAmbientHue() * dot(none, END_LUMA) * END_FLOOR_KEPT;
}
#endif

#ifdef END_FLASHES
// ---- E5. Flashes
//
// A bolt of the storm lights the island for a moment from its place (uEndFlash: the way to it, and how strongly). With its
// shadows wanted (uEndStorm.z) its light comes to the passes as the sun's, so the sun's maps or rays shadow it, and here only
// the light the flash throws round about is added: the bright haze and cloud lighting what faces away. Without them, the
// direct light is added here as well, unshadowed.
// The flash's colour and strength, as light, at its brightest (integration.EndLook gives the sun's the same: 0.80, 0.86,
// 1.0 at 1.6 times the noon sun's 0.95), and how much of it comes round about.
const vec3 END_FLASH_LIGHT = vec3(0.80, 0.86, 1.0) * 1.52;
const float END_FLASH_AROUND = 0.10;

// The flash's light on a surface facing {normal} that is not the sun's, as light: what comes round about, and without its
// shadows wanted the direct light too.
vec3 endFlashSurface(vec3 normal) {
	float strength = uEndFlash.w;
	if (strength <= 0.0)
		return vec3(0.0);
	float direct = uEndStorm.z > 0.5 ? 0.0 : max(dot(normal, uEndFlash.xyz), 0.0);
	return END_FLASH_LIGHT * strength * (direct + END_FLASH_AROUND * (0.6 + 0.4 * max(dot(normal, uEndFlash.xyz) * 0.5 + 0.5, 0.0)));
}
#endif

#ifdef END_GRADE
// ---- E1. The End's grade
//
// Laid on a finished colour where the float scene is fitted to the frame (util/fit.frag), and by the taking back that
// finishes it (foreign/take_back.frag with SCENE_FINISH), after every other pass has drawn: nothing after it undoes it,
// so it needs no inverse. Near colours, which are dark and of every hue, are pulled towards dark grey with a faint violet;
// the blacks are deepened (a toe: the darkest third pressed down); bright cool colours, which are the far haze and the
// storm's light, are left cool and lifted a little. The End portal and gateway are left as they are (endGradeShare).
// How much of the grade a pixel takes, 0 to 1: set by the pass from the G-buffer's mark before it fits the colour.
float endGradeShare = 1.0;

// How much of the grade a pixel takes, from the G-buffer's light level's glow there: none on the End portal or gateway, or
// on lava.
float endGradeKept(float glow) {
	return endKeptMark(glow) ? 0.0 : 1.0;
}

vec3 endGrade(vec3 s) {
	if (endGradeShare <= 0.0)
		return s;
	vec3 c = clamp(s, 0.0, 1.0);
	float bright = dot(c, END_LUMA);
	// the toe: deep blacks, the middle a little down, white kept where it is
	vec3 g = c * mix(vec3(0.55), vec3(1.0), smoothstep(0.0, 0.42, c));
	// near colours, dark and middling, towards a grey with a faint violet in it
	float grey = dot(g, END_LUMA);
	g = mix(g, grey * vec3(1.02, 0.96, 1.12), 0.30 * (1.0 - smoothstep(0.30, 0.75, bright)));
	// bright cool colours a little lifted, and kept cool
	float cool = smoothstep(0.0, 0.12, c.b - c.r) * smoothstep(0.30, 0.85, bright);
	g += (1.0 - g) * vec3(0.03, 0.045, 0.06) * cool;
	return mix(s, clamp(g, 0.0, 1.0), endGradeShare);
}
#endif
