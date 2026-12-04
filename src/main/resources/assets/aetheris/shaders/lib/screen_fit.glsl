// The float scene holding light (review SH15, stage 2; TerrainRenderer.SCENE_LIGHT): what the engine's passes keep in
// the float scene is the light a pixel stands for, not its finished colour, and the picture is fitted to the screen from
// it where it is read. The fit is lib/lighting.glsl's toScreen to the letter: the curve that eases bright values up to
// white (1 - exp(-light x exposure), then the gamma), and the look's grade over it (lib/look.glsl, lookGrade). Undone, the
// grade first and then the curve, a finished colour gives the light it stood for, and fitted again that light gives the
// same colour back (within half a step of the eight bits wherever the grade can be undone: the test
// terrain.ScreenFitTest holds these sums, written again in Java, to that). Every pass that writes the float scene still
// works out its finished colour as it always did, with its maths unchanged, and keeps that colour undone; every pass that
// reads it fits first. Needs lib/terrain_frame.glsl first; built only with SCENE_LIGHT, after a shader's own includes.

#include "lib/sky.glsl"

// The curve alone, and undone: the light a colour on the curve stood for. Below nought both go on as the mirror image of
// what they are above it: by day the grade tints black a little blue-violet, so a black the grade did not make (a block's
// cracks, a shadow the game draws) is a colour a little below nought before it, and a light a little below nought in the
// float scene. Undone with a floor under what is left of the light's range a tenth of lib/reflection.glsl's fromScreen's,
// so that white comes back within a hundredth of a step (with fromScreen's, a ninth); the brightest light it gives is
// about 9.2 over the exposure.
vec3 screenCurve(vec3 light) {
	return sign(light) * pow(1.0 - exp(-abs(light) * uTime.z), vec3(1.0 / 2.2));
}

vec3 screenUncurve(vec3 curved) {
	return sign(curved) * -log(max(1.0 - pow(min(abs(curved), vec3(1.0)), vec3(2.2)), vec3(1.0e-4))) / uTime.z;
}

// A finished colour with the curve alone undone, exactly as lib/reflection.glsl's fromScreen undoes it (the same floor):
// the picture kept for reflections, which they used to undo so themselves (util/scene_convert.frag, HISTORY).
vec3 screenUncurveAsReflected(vec3 finished) {
	return -log(max(1.0 - pow(clamp(finished, 0.0, 1.0), vec3(2.2)), vec3(1.0e-3))) / uTime.z;
}

// The look's grade undone. The grade is near the identity (a little contrast, a little colour, a tint that goes with the
// brightness), so a colour that grades to this one is found by a few steps of taking off what the grade put on, each
// leaving a tenth or so of the last one's error: three as if the grade were never held to the screen's range
// (lib/look.glsl, lookGradeOpen), which would crawl where it is held, and one more by the grade as it is, by its slope
// there (where it is held, only the share the look's amount leaves of the colour as it was moves it). Looked for between
// a quarter below nought (see screenCurve) and white. By day the grade cannot make every colour: it takes some of the
// blue out of the brightest whites (white itself grades to 1, 1, 0.93 or so at the look's full amount at noon), so a
// white it did not make (the sun's glare, the tops of clouds, snow the game draws) comes back with a little less blue,
// the nearest the grade can make.
// (The last step, by the grade as it is, from {s}, the colour the first ones found.)
vec3 lookUngradeLast(vec3 graded, vec3 s, float amount, float day) {
	vec3 g = lookGradeOpen(s, day);
	vec3 slope = (1.0 - amount) + amount * vec3(greaterThan(g, vec3(0.0))) * vec3(lessThan(g, vec3(1.0)));
	return clamp(s + (graded - mix(s, clamp(g, 0.0, 1.0), amount)) / max(slope, vec3(0.15)), -0.25, 1.0);
}

vec3 lookUngrade(vec3 graded) {
	float amount = uLook.x * lookSky();
	if (amount <= 0.0)
		return graded;
	float day = lookDay();
	vec3 s = graded;
	for (int i = 0; i < 3; i++)
		s = clamp(s + graded - mix(s, lookGradeOpen(s, day), amount), -0.25, 1.0);
	return lookUngradeLast(graded, s, amount, day);
}

// The look's grade undone by a table (review SH15's cost; terrain.LookTable). The grade depends on nothing but the colour,
// the look's amount and how far it is day, the same for the whole frame, so the four turns of the grade above need not
// be taken at every pixel of every pass: the first three are taken once a frame for 32 x 32 x 32 colours evenly over the
// screen's range (util/look_table.frag, which builds this file with LOOK_TABLE_FILL), and a pass reads the colour they
// find between the eight nearest, and takes the last step itself: one turn of the grade in place of four. The table is
// two-dimensional, 32 wide and 32 x 32 high: blue picks a band of 32 rows, green the row within it and red the column,
// read between texels by the card's own blending across red and green, in two bands at a time, and between the two
// bands here. Not the whole of lookUngrade: where the grade holds a colour to the screen's range its undoing has a
// corner, and read between texels across that corner a colour came back from the round trip up to three and a half
// steps of the eight bits off; the first three steps have no such corner, and the last one, taken here, puts the corner
// back where it is. Nor are those three held to a quarter below nought and white as each is above, which would put
// corners of their own at the edges of that range: only to a range wide enough never to hold them (one below nought to
// two), and what is read is held to the range afterwards. Every colour the grade can make then comes back from the round
// trip as near as with lookUngrade (terrain.ScreenFitTest, which writes the table again in Java and measures both).
const int LOOK_TABLE_SIZE = 32;

// The first three steps of lookUngrade, held only to the wide range (see above): what the table holds.
vec3 lookUngradeOpen(vec3 graded, float amount, float day) {
	vec3 s = graded;
	for (int i = 0; i < 3; i++)
		s = clamp(s + graded - mix(s, lookGradeOpen(s, day), amount), -1.0, 2.0);
	return s;
}

#if !defined(LOOK_UNGRADE_EXACT) && !defined(LOOK_TABLE_FILL)
// (terrain.LookTable.UNIT: a unit no pass that includes this file uses for anything else, bound by every draw of such a pass)
layout(binding = 20) uniform sampler2D uLookTable;

vec3 lookUngradeTable(vec3 graded) {
	float amount = uLook.x * lookSky();
	if (amount <= 0.0)
		return graded;
	vec3 at = clamp(graded, 0.0, 1.0) * float(LOOK_TABLE_SIZE - 1);
	float band = min(floor(at.b), float(LOOK_TABLE_SIZE - 2));
	// (texel centres: a colour exactly on the table's grid is read from its own texel alone)
	vec2 size = vec2(LOOK_TABLE_SIZE, LOOK_TABLE_SIZE * LOOK_TABLE_SIZE);
	vec2 low = vec2(at.r + 0.5, band * float(LOOK_TABLE_SIZE) + at.g + 0.5);
	vec3 below = textureLod(uLookTable, low / size, 0.0).rgb;
	vec3 above = textureLod(uLookTable, (low + vec2(0.0, LOOK_TABLE_SIZE)) / size, 0.0).rgb;
	vec3 s = clamp(mix(below, above, at.b - band), -0.25, 1.0);
	return lookUngradeLast(graded, s, amount, lookDay());
}
#endif

// A light fitted to the screen: lib/lighting.glsl's toScreen.
vec3 screenFit(vec3 light) {
#ifdef NETHER_GRADE
	// (and in the Nether with its atmosphere, the Nether's grade over it, where the float scene is made the finished
	// picture: util/fit.frag, foreign/take_back.frag's finishing; lib/nether.glsl)
	return netherGrade(lookGrade(screenCurve(light)));
#else
	return lookGrade(screenCurve(light));
#endif
}

// The light a finished colour stood for: the fit undone. By the table (lookUngradeTable), or with
// -Daetheris.lookTable=false (LOOK_UNGRADE_EXACT) by the sums at every pixel as before.
vec3 screenUnfit(vec3 finished) {
#if defined(LOOK_UNGRADE_EXACT) || defined(LOOK_TABLE_FILL)
	return screenUncurve(lookUngrade(clamp(finished, 0.0, 1.0)));
#else
	return screenUncurve(lookUngradeTable(clamp(finished, 0.0, 1.0)));
#endif
}

// The light above what the screen can show (review SH15, stage 2, part 3). A finished colour stands for no more light
// than the curve reaches before it is white (about 9.2 over the exposure, screenUncurve), so a lamp's bulb, lava and the
// sun, which are many times brighter, kept only as their finished colour undone, would be reflected and spread by bloom
// no brighter than a white wall. A pass that knows the light it fitted to the screen as a surface's colour ({core}: the
// lighting pass's lib/lighting.glsl lit, the mirroring of lib/reflection.glsl's overMirrored, the relight's light, the
// sky's) keeps beside the finished colour undone what of that light was above what the curve kept, as much of it as is
// left of the surface in the finished colour after the fog, the dark of distance by night, the water's body and the like
// (measured in light: what the finished colour stands for over what the surface's own colour stood for, at most all of
// it), and only as far as it changes nothing when the picture is fitted again: where the finished colour is at the top
// of the curve, white already, it does not; anywhere lower it would brighten the picture, and it is let go of (fully where
// it would take the fitted colour a third of a step further from the finished colour than the light without it, from a
// tenth on). So a lamp is kept as bright as it is, and a lamp
// far off in the fog is no brighter than it shows. At most 255 times the curve's whitest light above it, and 30000 in all
// (a sixteen-bit float holds up to 65504, and what is laid over it adds).
const float SCENE_LIGHT_MOST = 30000.0;

// The light above, added to the light a finished colour stands for, as far as it leaves the fitted colour as it was (see
// above).
vec3 sceneWithAbove(vec3 light, vec3 above, vec3 finished) {
	vec3 total = min(light + min(above, vec3(255.0 * 9.21 / uTime.z)), vec3(SCENE_LIGHT_MOST));
	vec3 off = abs(screenFit(total) - finished), was = abs(screenFit(light) - finished);
	float kept = 1.0 - smoothstep(0.1 / 255.0, 0.33 / 255.0, max(off.r, max(off.g, off.b)) - max(was.r, max(was.g, was.b)));
	total = light + (total - light) * kept;
	return any(isnan(total)) || any(isinf(total)) ? light : total;
}

vec3 sceneLight(vec3 finished, vec3 core) {
	vec3 light = screenUnfit(finished);
	// No light above the curve's white below where the curve is white (about 9.21 over the exposure: screenUncurve's
	// floor): at nearly every pixel. Asked of the round trip through the curve instead, its rounding left a few
	// ten-thousandths of the light as "above" at about half of them, and each took the dear path for nothing
	// (sceneWithAbove, which kept none of it); most of what keeping light cost the sky at 4K (SH15's cost).
	if (max(core.r, max(core.g, core.b)) * uTime.z <= 9.0)
		return light;
	vec3 capped = screenUncurve(screenCurve(core));
	vec3 above = max(core - capped, vec3(0.0));
	if (max(above.r, max(above.g, above.b)) <= 0.0)
		return light;
	float survived = clamp(dot(max(light, vec3(0.0)), LOOK_LUMA) / max(dot(capped, LOOK_LUMA), 1.0e-4), 0.0, 1.0);
	return sceneWithAbove(light, above * survived, clamp(finished, 0.0, 1.0));
}

// The light above what the screen can show that a light in the float scene holds (sceneLight): what of it its own
// finished colour undone does not.
vec3 sceneAbove(vec3 light) {
	return max(light - screenUnfit(screenFit(light)), vec3(0.0));
}

// A pass that lays a colour over the picture as the frame's blending did (src x alpha + picture x (1 - alpha)), drawing
// into the float scene and reading its own pixel there: the picture fitted, the colour laid over it in finished colour as
// it always was, and the result undone. Its look is then the look it had. The light above what the screen can show is
// kept as far as the colour laid over leaves the picture showing, and as far as it changes nothing fitted (sceneLight).
vec3 sceneOver(vec3 light, vec4 over) {
	vec3 fitted = screenFit(light);
	vec3 above = max(light - screenUnfit(fitted), vec3(0.0));
	vec3 finished = clamp(mix(fitted, over.rgb, over.a), 0.0, 1.0);
	vec3 laid = screenUnfit(finished);
	return max(above.r, max(above.g, above.b)) > 0.0 ? sceneWithAbove(laid, above * (1.0 - over.a), finished) : laid;
}
