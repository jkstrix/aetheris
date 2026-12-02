// Reflections of what is on the screen. Needs lib/terrain_frame.glsl and lib/lighting.glsl first, the sampler uHistory
// (the last frame's picture, kept after its see-through things were drawn), and one name defined by the shader that
// includes it: SCENE_DEPTH, a sampler of the depth of the engine's solid terrain this frame, which is 1 (the far end of
// the view) where there is none: TerrainRenderer clears the layer to that before the terrain is drawn.
//
// The mirrored line of sight is followed out from the surface, a step at a time, and at each step it is asked whether
// the line has gone behind the terrain as the screen shows it. Where it has, that point of the terrain is what the
// surface mirrors, and its colour is taken from the last frame's picture (this frame's is still being made). What is
// off the screen, or hidden behind something on it, cannot be found this way; the caller falls back on a stand-in.

// The light a colour in the finished picture stood for: toScreen undone.
vec3 fromScreen(vec3 colour) {
	return -log(max(1.0 - pow(colour, vec3(2.2)), vec3(1.0e-3))) / EXPOSURE;
}

// Where a point is on the screen (xy, 0 to 1) and how far it is in front of the camera (z and w; below zero for a
// point behind the camera), from the point as the view makes it (uViewProjection times the point relative to the camera).
vec4 onScreen(vec4 clip) {
	return vec4(clip.xy / max(clip.w, 1.0e-4) * 0.5 + 0.5, clip.w, clip.w);
}

// How far in front of the camera the solid terrain is at a place on the screen, or a great distance where there is
// none. (Worked out from the stored depth with one row of the view undone, not the whole of it: this is asked at every
// step of every reflecting pixel, and undoing the view each time was the larger part of what reflections cost. For the
// same reason one texture is read here and not two: the depth says by itself where there is no terrain.)
float terrainDistance(vec2 place) {
	vec2 size = vec2(textureSize(SCENE_DEPTH, 0));
	ivec2 pixel = ivec2(place * size);
	float depth = texelFetch(SCENE_DEPTH, pixel, 0).r;
	if (depth >= 1.0)
		return 1.0e6;
	return distanceAhead((vec2(pixel) + 0.5) / size, depth);
}

// What a surface mirrors, as light, and in alpha how far that is to be trusted (0: not found, use the stand-in).
//   roughness  the surface's roughness as the pack gives it (1 minus LabPBR smoothness); rough surfaces get nothing
vec4 sceneReflection(vec3 position, vec3 normal, vec3 toCamera, float roughness) {
	// uReflection.w: 1 when there is a last frame to read and reflections are switched on
	// (nor is anything looked for from surfaces far away, where a reflection is a few pixels and the stand-in will do)
	float trust = uReflection.w * (1.0 - smoothstep(0.3, 0.6, roughness)) * (1.0 - smoothstep(64.0, 96.0, length(position)));
	if (trust <= 0.0)
		return vec4(0.0);
	vec3 way = reflect(-toCamera, normal);
	vec3 from = position + normal * 0.06;
	// A point so far along the line is the start plus so much of the way, and the view keeps that sum: the start and the
	// way are put through the view once, here, and not every point at every step.
	vec4 clipFrom = uViewProjection * vec4(from, 1.0), clipWay = uViewProjection * vec4(way, 0.0);
	// steps that lengthen as they go: fine near the surface, where a reflection is sharpest, and 50 blocks in all
	float reached = 0.0, stride = 0.15, before = 0.0;
	bool found = false;
	vec4 at = vec4(0.0);
	for (int i = 0; i < 18; i++) {
		before = reached;
		reached += stride;
		stride *= 1.27;
		at = onScreen(clipFrom + clipWay * reached);
		if (at.w <= 0.0 || at.x < 0.0 || at.x > 1.0 || at.y < 0.0 || at.y > 1.0)
			return vec4(0.0);
		float terrain = terrainDistance(at.xy);
		// behind the terrain, but not so far behind that the line has simply passed at the back of something
		if (at.z > terrain && at.z - terrain < 0.5 + stride * 1.5) {
			found = true;
			break;
		}
	}
	if (found) {
		// the meeting point is within the last step: halve down onto it
		float near = before, far = reached;
		for (int i = 0; i < 5; i++) {
			float middle = (near + far) * 0.5;
			vec4 probe = onScreen(clipFrom + clipWay * middle);
			if (probe.z > terrainDistance(probe.xy))
				far = middle;
			else
				near = middle;
		}
		reached = far;
		at = onScreen(clipFrom + clipWay * reached);
	} else if (terrainDistance(at.xy) < 1.0e5) {
		// the line ended in front of terrain without meeting it: nothing to show
		return vec4(0.0);
	}
	// (not found, and no terrain where the line ended: it ended on the sky, and the sky as drawn is what is mirrored)

	// where that point was on the screen last frame
	vec4 before4 = uPreviousViewProjection * vec4(from + way * reached + uReflection.xyz, 1.0);
	if (before4.w <= 0.0)
		return vec4(0.0);
	vec2 place = before4.xy / before4.w * 0.5 + 0.5;
	// fading out towards the screen's edges, where the line is about to leave what can be seen
	vec2 margin = smoothstep(vec2(0.0), vec2(0.08), place) * (1.0 - smoothstep(vec2(0.92), vec2(1.0), place));
	trust *= margin.x * margin.y;
	if (trust <= 0.0)
		return vec4(0.0);
	return vec4(fromScreen(textureLod(uHistory, place, 0.0).rgb), trust);
}

// How strongly a see-through surface mirrors, 0 to 1: the most it mirrors of any colour where the sky can be seen from
// it ({skySeen}), and its glints ({shine}). Near water and the rest (terrain/forward.frag) and far water
// (terrain/resolve.frag, farWater) alike.
float mirrorStrength(vec3 mirrored, float skySeen, vec3 shine) {
	return clamp(max(max(mirrored.r, mirrored.g), mirrored.b) * skySeen + dot(shine, vec3(0.3)), 0.0, 1.0);
}

// What is mirrored covers what is behind the surface, however clear the surface is: so the surface is made as opaque as
// its own colour ({solid}, how opaque it is of itself) and its mirroring ({strength}) together make it, the opacity
// given in {alpha}, and its colour, returned, is set so the mix comes out right.
vec3 overMirrored(vec3 scattered, float solid, vec3 reflected, float strength, out float alpha) {
	alpha = 1.0 - (1.0 - solid) * (1.0 - strength);
	return toScreen((scattered * solid + reflected) / max(alpha, 1.0e-3));
}
