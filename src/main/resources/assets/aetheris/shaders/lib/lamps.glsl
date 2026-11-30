// The light sources the lighting pass is given (uLightPlace, uLightColor in lib/terrain_frame.glsl), taken apart for the
// passes that use them beside lib/lighting.glsl's directBlockLight: the light lamps give the air (sky/volumetric.frag)
// and the steadying of the lamps' traced shadows over time (trace/lamps.frag). The marks are read here as
// directBlockLight reads them, and the light a lamp gives a surface directly is worked out as it works it out: the two
// must be changed together (TraceShaderTest holds them to the same rules). Needs lib/terrain_frame.glsl first.

// What kind of light it is: a light-giving block (the game's light levels know of it, and the light only gives them a
// direction), a light the player carries (last in the list), or a light from outside the engine that the game's light
// levels know nothing of (terrain.AddedLights: Veil's lights, glow squids).
const int LAMP_BLOCK = 0, LAMP_CARRIED = 1, LAMP_ADDED = 2;

struct Lamp {
	// where it is, relative to the camera, and how far its light goes, in blocks
	vec3 at;
	float reach;
	int kind;
	// a light-giving block: its colour relative to plain torchlight, its wavering already in it; an added light: its own
	// colour, as linear light; a carried light: its colour
	vec3 hue;
	// lava's flicker for this frame, 1 for a light that does not waver; and whether it is lava's (it wavers, and is no
	// portal's): one of the lights a lake of lava is counted as, one block in four
	float wavers;
	bool molten;
	// a light-giving block that throws its light one way (its lens on one side): that way; nothing for one all round
	vec3 aim;
	// an added light that shines one way: that way, and how far from it its light reaches, in radians (0: all round)
	vec3 way;
	float spread;
	// an added light whose maker asked that terrain not stop it
	bool shadowless;
	// a Nether portal's or an End portal's light (their looks are their own and are not lit further)
	bool portal;
	// which place of the shadow texture its pictures are in (lib/lighting.glsl, lightShadow), or -1 for none
	float pictures;
};

// Lamp i of the list, taken apart.
Lamp lampAt(int i) {
	Lamp lamp;
	lamp.at = uLightPlace[i].xyz;
	lamp.reach = uLightPlace[i].w;
	lamp.kind = LAMP_BLOCK;
	lamp.wavers = 1.0;
	lamp.molten = false;
	lamp.aim = vec3(0.0);
	lamp.way = vec3(0.0);
	lamp.spread = 0.0;
	lamp.shadowless = false;
	lamp.portal = false;
	lamp.pictures = uLightColor[i].w >= 1.5 ? uLightColor[i].w - 2.0 : -1.0;
	vec3 hue = uLightColor[i].rgb;
	if (uLightColor[i].w > 0.5 && uLightColor[i].w < 1.5) {
		// (a carried light's pictures, when it has them, are in the last place: 1.25 says so)
		lamp.kind = LAMP_CARRIED;
		lamp.hue = hue;
		lamp.pictures = uLightColor[i].w > 1.1 ? 7.0 : -1.0;
		return lamp;
	}
	float marks = floor(hue.b / 8.0);
	if (marks > 127.5) {
		// an added light: its marks are 128 and up, and for one that shines one way its way rides in red and green
		vec2 folded = floor(hue.rg / 8.0);
		hue.rg -= folded * 8.0;
		hue.b -= marks * 8.0;
		marks -= 128.0;
		lamp.kind = LAMP_ADDED;
		lamp.hue = hue;
		lamp.shadowless = mod(marks, 2.0) > 0.5;
		float cone = floor(marks / 4.0);
		if (cone > 0.5) {
			vec2 f = folded / 255.0 * 2.0 - 1.0;
			vec3 way = vec3(f, 1.0 - abs(f.x) - abs(f.y));
			float under = max(-way.z, 0.0);
			way.xy += vec2(way.x >= 0.0 ? -under : under, way.y >= 0.0 ? -under : under);
			lamp.way = normalize(way);
			lamp.spread = cone / 255.0 * 6.2831853;
		}
		return lamp;
	}
	// a light-giving block: the way it throws its light (1 to 6), 8 more for one that wavers, 16 more a Nether portal's,
	// 32 more a beacon's, 64 more an End portal's (integration.terrain.McTerrainSource)
	float aim = marks;
	hue.b -= aim * 8.0;
	if (aim > 63.5) {
		aim -= 64.0;
		lamp.portal = true;
	}
	if (aim > 31.5)
		aim -= 32.0;
	if (aim > 15.5) {
		aim -= 16.0;
		lamp.portal = true;
	}
	if (aim > 7.5) {
		aim -= 8.0;
		vec3 at = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + uLightPlace[i].xyz;
		float own = at.x * 1.7 + at.z * 2.3 + at.y * 0.9, turn = 6.2831853 * uTime.x / 180.0;
		lamp.wavers = 0.8 + 0.2 * (0.6 * sin(turn * 67.0 + own) + 0.4 * sin(turn * 151.0 + own * 1.9));
		hue *= lamp.wavers;
		lamp.molten = !lamp.portal;
	}
	if (aim > 0.5)
		lamp.aim = aim < 1.5 ? vec3(1.0, 0.0, 0.0) : aim < 2.5 ? vec3(-1.0, 0.0, 0.0) : aim < 3.5 ? vec3(0.0, 1.0, 0.0)
			: aim < 4.5 ? vec3(0.0, -1.0, 0.0) : aim < 5.5 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 0.0, -1.0);
	lamp.hue = hue;
	return lamp;
}

// A light-giving block's colour as directBlockLight lights with it: a hue at plain light's brightness, made strong.
vec3 lampOwnColour(vec3 hue) {
	vec3 own = hue / max(dot(hue, vec3(0.299, 0.587, 0.114)), 0.3);
	own = max(mix(vec3(dot(own, vec3(0.299, 0.587, 0.114))), own, 2.2), 0.0);
	return own;
}

// How much of a lamp's light goes out towards a place, for the way it is thrown: 1 all round; for a block with its lens
// on one side, none behind the lens; for an added light that shines one way, fading to nothing at its spread.
//   fromLamp  the way from the lamp to the place, of length 1
float lampThrown(Lamp lamp, vec3 fromLamp) {
	if (lamp.kind == LAMP_ADDED) {
		float spread = lamp.spread;
		if (spread <= 0.0)
			return 1.0;
		float off = acos(clamp(dot(fromLamp, lamp.way), -1.0, 1.0));
		return 1.0 - smoothstep(0.0, 1.0, min(off, spread) / spread);
	}
	if (dot(lamp.aim, lamp.aim) > 0.5)
		return smoothstep(-0.3, 0.15, dot(fromLamp, lamp.aim));
	return 1.0;
}

// How strong a lamp's light is at a distance, as directBlockLight has it, before the way it is thrown and the way a
// surface faces it: a light-giving block's falls quickly at first and then ever more slowly, to nothing at its reach;
// an added light's as Veil's does, as the cube of how far short of its reach the place is.
float lampFalloff(Lamp lamp, float away) {
	float reach = lamp.reach;
	float left = max(1.0 - away / reach, 0.0);
	if (lamp.kind == LAMP_ADDED)
		return left * left * left;
	return left * left * left / (1.0 + 0.08 * away * away) * (reach / 15.0) * lamp.wavers;
}

// The light a lamp gives a surface directly where rays say it reaches, with nothing in the way: what directBlockLight
// adds for it, without the game's light level's share, the lightmap's colour or the light from all round (for a
// light-giving block, its "direct" sum before it is taken into the picture; for an added light, what it adds). Nothing
// for a carried light, which rays are not asked about.
//   normal  the way the surface points
vec3 lampDirect(Lamp lamp, vec3 position, vec3 normal) {
	vec3 to = lamp.at - position;
	float away = length(to);
	if (away >= lamp.reach || lamp.kind == LAMP_CARRIED)
		return vec3(0.0);
	vec3 toLight = to / max(away, 1.0e-3);
	float thrown = lampThrown(lamp, -toLight);
	if (lamp.kind == LAMP_ADDED) {
		float faces = lamp.spread > 0.0 ? (dot(normal, toLight) * 0.5 + 0.5 + 0.4) / 1.4 : (max(dot(normal, toLight), 0.0) + 0.4) / 1.4;
		return lamp.hue * lampFalloff(lamp, away) * thrown * faces;
	}
	// (a surface very close to a light, the block a torch is fixed to, is lit as if the light stood a little off it)
	float towards = max(dot(normal, normalize(to + normal * 0.6)), 0.0);
	return lampFalloff(lamp, away) * thrown * towards * lampOwnColour(lamp.hue);
}
