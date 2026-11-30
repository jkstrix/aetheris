#version 460 core
// Light in the air: the sun's or moon's light scattered towards the eye by the haze it passes through, so that where
// the light is blocked (by terrain, by clouds) the air is dark and where it gets through the air glows. (Not by
// entities, which are in no map asked here.)
// Shafts through trees and under clouds, and a glow of the air towards the sun, are what that looks like.
//
// For each pixel the line of sight is walked from the eye to whatever it meets, and at each step it is asked whether
// the light reaches that point of the air: the same shadow maps and cloud shadows that light the ground (with rays, the
// sun's maps traced by rays, which the renderer binds in the drawn maps' place: TerrainRenderer.sunMap). Drawn over the
// solid world, the clouds, and the water and glass. Haze and shafts are soft things, so they are drawn at half the
// frame's size and stretched over it, for a quarter of the work.

#include "lib/terrain_frame.glsl"
#include "lib/sky.glsl"
#include "lib/clouds.glsl"

// the depth of everything drawn so far (the game's own depth buffer)
layout(binding = 0) uniform sampler2D uDepth;
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;

in vec2 vScreen;

layout(location = 0) out vec4 fragColor;

// How far the walk goes, in blocks, and in how many steps. Past the shadow maps' reach only the clouds' shadows are
// known, which is what makes the long rays under a broken sky.
const float REACH = 224.0;
const int STEPS = 18;

// How much haze there is at a point of the air, 1 for the ordinary amount. The air is not evenly filled: there is more
// low down (half as much every 40 blocks above the sea, and it pools a little below it), it lies in drifts of mist
// tens of blocks across that move slowly, and there is more of all of it when the weather is wet.
float hazeAt(vec3 point, float eye) {
	float height = eye + point.y;
	float low = exp2(-max(height - 63.0, 0.0) / 40.0) * (1.0 + 0.5 * smoothstep(66.0, 58.0, height));
	// where the point is in the world, wrapped to stay precise; the drifts move a block every two seconds, round a wide
	// circle, so that they are back where they began when the clock starts again after 180 seconds (noise does not
	// repeat, and a drift in a straight line made the mist jump at that moment)
	vec3 world = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + point;
	float turn = uTime.x * (6.2831853 / 180.0);
	float drifts = skyNoise3(vec3(world.x + 14.3 * cos(turn), world.y * 2.2, world.z + 14.3 * sin(turn)) / 37.0);
	return low * (0.45 + 1.1 * drifts * drifts * 2.0);
}

// Whether the light reaches a point of the air, 0 or 1 (softened by the shadow maps' own blending), past terrain and
// clouds. One reading of a shadow map, not sixteen: the walk's steps, each begun at a different place, average out what one
// reading lacks.
float reaches(vec3 point) {
	vec4 near = uShadowViewProjection[0] * vec4(point, 1.0);
	float lit = 1.0;
	if (max(max(abs(near.x), abs(near.y)), abs(near.z)) < 0.98) {
		lit = texture(uShadowNear, near.xyz * 0.5 + 0.5);
	} else {
		vec4 wide = uShadowViewProjection[1] * vec4(point, 1.0);
		if (max(max(abs(wide.x), abs(wide.y)), abs(wide.z)) < 0.98)
			lit = texture(uShadowWide, wide.xyz * 0.5 + 0.5);
	}
	return lit * cloudShadow(point);
}

void main() {
	// uDepthScale.z: how strong the effect is, 0 for off
	float strength = uDepthScale.z;
	if (strength <= 0.0 || uShadow.z < 0.5)
	{
		fragColor = vec4(0.0);
		return;
	}
	// (this is drawn at half the frame's size and laid over it, so the depth is found by place on the screen, not by pixel)
	float depth = texelFetch(uDepth, ivec2(vScreen * vec2(textureSize(uDepth, 0))), 0).r;
	vec4 clip = uInverseViewProjection * vec4(vec3(vScreen, depth) * 2.0 - 1.0, 1.0);
	vec3 position = clip.xyz / clip.w;
	float away = length(position);
	float far = min(away, REACH);
	vec3 direction = position / max(away, 1.0e-4);
	bool sky = depth >= 1.0;
	float eye = float(uCameraBlock.y) + uCameraFraction.y;

	// There are two things in the air. The first is a faint haze everywhere, lit from all round: it takes a little of the
	// colour of the horizon and lays it over what is far off, more the farther, so that distance can be seen and the
	// picture has depth. It is there in shade as in sun. (Not against the sky, which is already all air.)
	//
	vec3 toLight = uSunDirection.xyz;
	float low = 1.0 - smoothstep(0.1, 0.6, toLight.y);
	// It leads into the world's fog: it is the fog's own colour, and it thickens with distance all the way out to where
	// the fog begins, so that the far terrain passes from haze into fog with no line between them. (It first stopped
	// thickening 150 blocks out and was the horizon's colour, which is nearly but not quite the fog's.) Under ground the
	// game darkens its fog, and the haze with it.
	float thickHere = exp2(-max(eye + position.y * 0.5 - 63.0, 0.0) / 96.0);
	float toFog = clamp(away / max(uFogParams.x, 48.0), 0.0, 1.0);
	// With far terrain the fog stands a mile off, and haze that went on thickening evenly all the way to it left the far
	// hills washed out. There it gathers quickly at first and then ever more slowly: enough to set each ridge apart from
	// the one behind it, never enough to take the colour out of the farthest.
	if (uFar.y > 0.0)
		toFog = 0.72 * (1.0 - exp(-away / (0.45 * uFar.y)));
	float veil = sky ? 0.0 : strength * (0.44 + 0.12 * low) * pow(toFog, 0.9) * thickHere;
	vec3 veilColour = uFogColor.rgb;
	// (under water there is no haze of the air: the water's own is in lib/look.glsl, lookWater)
	bool submerged = lookSubmerged();
	if (submerged)
		veil = 0.0;
	if (!sky && !submerged) {
		// the look's haze: coloured by distance, and mist lying in far low ground (lib/look.glsl)
		float brightness = dot(veilColour, LOOK_LUMA);
		float towardsSun = lookTowardsSun(direction);
		lookHaze(away, towardsSun, veilColour, veil);
		float mist = lookMist(away, eye, eye + position.y, vec2(uCameraBlock.xz & 4095) + uCameraFraction.xz + position.xz) * min(strength, 1.0);
		if (mist > 0.0) {
			float both = 1.0 - (1.0 - veil) * (1.0 - mist);
			veilColour = (veilColour * veil + mix(LOOK_MIST, vec3(1.0, 0.80, 0.60), uLook.x * lookTwilight() * (0.35 + 0.65 * towardsSun * towardsSun)) * (brightness / 0.86) * mist * (1.0 - veil)) / both;
			veil = both;
		}
		// At night haze and mist are dark: there is no light for them to catch, and what they do is take far ground out
		// of sight, into shapes against the sky. (In the horizon's colour, as by day, the farthest mountains at midnight
		// were paler than the sky behind them; the owner: "far away night mist should be dark, there's no light to
		// catch it".)
		// With the look they are indigo, a shade lighter the farther off: each ridge a little paler than the one before
		// it and all of them darker than the sky.
		veilColour = mix(veilColour, mix(veilColour * 0.22, mix(vec3(0.030, 0.034, 0.072), vec3(0.046, 0.044, 0.090), smoothstep(300.0, 1500.0, away)), uLook.x), lookDark());
	}

	// The second is the sun's or moon's own light caught in that haze on its way down: the air glows where the light
	// reaches it and is dark where something stands in the way, and the difference is the shafts. Haze scatters most
	// forwards, so the glow is strongest looking towards the light, but there is some of it at every angle.
	float towards = dot(direction, toLight);
	// (Henyey and Greenstein's rule for haze, which sends about three quarters of what it scatters forwards: some twenty
	// times as much towards the light as back from it, and a little at every angle between.)
	const float G = 0.76;
	float forwards = 0.09 + 0.36 * (1.0 - G * G) / pow(1.0 + G * G - 2.0 * G * towards, 1.5);
	// more haze when the sun is low, as there is at dawn and dusk
	// and more in wet weather (uClouds.w is how much of the sky is cloud, which is how the weather is known here)
	float wet = smoothstep(0.52, 0.85, uClouds.w);
	float haze = strength * (0.10 + 0.24 * low) * (1.0 + 1.6 * wet);

	// Each pixel starts its walk a different fraction of a step along, so the steps do not show as bands. The steps are
	// short near the eye and lengthen with distance, and the air near the eye counts for most: shafts are seen in the
	// few blocks of air under a tree or beside a wall, where light and shade lie close together. (Walked in even steps of
	// fourteen blocks, with all the air out to 112 blocks counting alike, as it first was, the gaps between leaves were
	// stepped over and the open air beyond the tree drowned what little was caught: no shafts at all.)
	// (a grain that is even over every small patch of pixels, so it reads as smoothness and not as speckle)
	float grain = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
	const float NEAR = 44.0;
	float lit = 0.0, before = 0.0;
	// As many steps as the line's length needs: the steps fall where they would on the longest line, and a line that
	// ends at a floor two blocks off stops there, where it used to crowd all its steps into those two blocks.
	int steps = clamp(int(ceil(float(STEPS) * pow(far / REACH, 1.0 / 3.0))), 4, STEPS);
	for (int i = 0; i < steps; i++) {
		float share = (float(i) + grain) / float(steps), next = (float(i) + 1.0) / float(steps);
		// (cubed: a third of the steps fall within the first eight blocks, where the gaps between leaves are)
		float along = far * share * share * share, until = far * next * next * next;
		vec3 point = direction * along;
		// under water what is lit is the water, in the columns the waves gather the sun into
		lit += reaches(point) * (submerged ? 4.0 * lookWaterRays(point) : hazeAt(point, eye)) * exp(-along / NEAR) * (until - before);
		before = until;
	}
	// how much lit haze the walk passed through, as a share of what a clear view has
	float glowing = lit / NEAR;
	// (Strongly: at half this the project owner had to "squint and move around to get a glimpse".)
	// Against the open sky a little less, or the sky towards a low sun goes white from edge to edge.
	float shafts = (1.0 - exp(-glowing * forwards * haze * 7.5)) * (sky ? 0.6 : 1.0);
	// Lit air is as bright as the light that lights it. The glow is laid on at full brightness (below), which is right
	// for the sun; for the moon, a thirtieth as strong, it was a white blaze over a third of the picture as the moon
	// rose (the owner, of the side away from a setting sun: "the lighting is weird"). So there is as much less of it
	// as the light is weaker than the full sun: under the moon a faint glow and no more.
	// (under water the shafts are never more than a part of the picture: light travels through the water, it does not
	// white it out. At full strength, looking up towards the sun was a white glare with the surface lost in it.)
	if (submerged)
		shafts = min(shafts, 0.42);
	shafts *= pow(clamp(max(uSunColor.r, max(uSunColor.g, uSunColor.b)) / 0.9, 0.0, 1.0), 0.6);

	float amount = 1.0 - (1.0 - veil) * (1.0 - shafts);
	if (amount <= 0.003)
	{
		fragColor = vec4(0.0);
		return;
	}
	// the shafts in the light's own colour, fitted to the screen as everything else is
	// Lit air is bright: it is laid over the picture at the light's own hue and at full brightness, so that it lightens
	// whatever is behind it, the sky included. (At the brightness of a sunlit surface, as it first was, it was no brighter
	// than the sky it was drawn against, and a shaft seen against the sky was not seen at all.)
	vec3 shaftColour = pow(uSunColor.rgb / max(max(uSunColor.r, uSunColor.g), max(uSunColor.b, 1.0e-4)), vec3(1.0 / 2.2));
	if (submerged)
		shaftColour *= vec3(0.62, 0.92, 1.0);
	fragColor = vec4((shaftColour * shafts + veilColour * veil * (1.0 - shafts)) / amount, amount);
}
