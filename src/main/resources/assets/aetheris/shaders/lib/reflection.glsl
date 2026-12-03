// Reflections of what is on the screen. Needs lib/terrain_frame.glsl and lib/lighting.glsl first, the sampler uHistory
// (the last frame's picture, kept after its see-through things were drawn), and one name defined by the shader that
// includes it: SCENE_DEPTH, a sampler of the depth of the engine's solid terrain this frame, which is 1 (the far end of
// the view) where there is none: TerrainRenderer clears the layer to that before the terrain is drawn.
//
// The mirrored line of sight is followed out from the surface, a step at a time, and at each step it is asked whether
// the line has gone behind the terrain as the screen shows it. Where it has, that point of the terrain is what the
// surface mirrors, and its colour is taken from the last frame's picture (this frame's is still being made). What is
// off the screen, or hidden behind something on it, cannot be found this way; the caller falls back on a stand-in.
//
// Where the shader also names SCENE_NORMALS, a sampler of the solid terrain's normals as the G-buffer has them (the
// blended pass, terrain/forward.frag), and the renderer has not asked for the search as it was (SEARCH_AS_BEFORE: the
// switch -Daetheris.tightReflections=false), the line is taken to meet the terrain only within a thin slab behind it and
// where the terrain faces the line (searchMet). The lighting pass (smooth solid blocks, far water) searches as before.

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

#if defined(SCENE_NORMALS) && !defined(SEARCH_AS_BEFORE)
// Whether the mirrored line (its way), at a point behind the terrain as the screen shows it (point: as onScreen gives
// it), meets the terrain there: the line is no more than a thin slab behind it (half a block, and a two-hundredth of the
// distance more, where a pixel covers more and the depth is coarser), and the terrain there faces the way the line came
// from (a surface met from behind is not what is mirrored; a little is allowed for a pack's normal maps).
bool searchMet(vec4 point, vec3 way) {
	vec2 size = vec2(textureSize(SCENE_DEPTH, 0));
	ivec2 pixel = ivec2(point.xy * size);
	float depth = texelFetch(SCENE_DEPTH, pixel, 0).r;
	if (depth >= 1.0)
		return false;
	float behindBy = point.z - distanceAhead((vec2(pixel) + 0.5) / size, depth);
	vec3 facing = unpackNormal(texelFetch(SCENE_NORMALS, pixel, 0).xy * 2.0 - 1.0);
	return behindBy >= 0.0 && behindBy < 0.5 + 0.005 * point.z && dot(facing, way) < 0.1;
}
#endif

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
#if defined(SCENE_NORMALS) && !defined(SEARCH_AS_BEFORE)
	// The line is taken to meet the terrain only where it is no more than a thin slab behind the terrain as the screen
	// shows it, and the terrain there faces the way the line came from (searchMet). Where it went behind within a step (it
	// was in front at the step before) the meeting point is halved down onto first; where that is not such a place, the
	// line has passed behind the outline of something nearer, and it goes on (from the step's end, which may itself lie
	// just behind a surface beyond the outline). (The slab grew with the step, and far out a step is eight blocks: with
	// some thirteen blocks of slab the line was taken to meet whatever nearer thing stood in front of it, and smooth glass
	// showed rectangles of the wrong parts of the world.)
	bool inFront = true;
	for (int i = 0; i < 18; i++) {
		before = reached;
		reached += stride;
		stride *= 1.27;
		at = onScreen(clipFrom + clipWay * reached);
		if (at.w <= 0.0 || at.x < 0.0 || at.x > 1.0 || at.y < 0.0 || at.y > 1.0)
			return vec4(0.0);
		bool behind = at.z > terrainDistance(at.xy);
		if (behind) {
			float metAt = reached;
			if (inFront) {
				float near = before, far = reached;
				for (int j = 0; j < 5; j++) {
					float middle = (near + far) * 0.5;
					vec4 probe = onScreen(clipFrom + clipWay * middle);
					if (probe.z > terrainDistance(probe.xy))
						far = middle;
					else
						near = middle;
				}
				metAt = far;
			}
			vec4 met = onScreen(clipFrom + clipWay * metAt);
			bool meets = searchMet(met, way);
			if (!meets && metAt != reached) {
				metAt = reached;
				met = at;
				meets = searchMet(met, way);
			}
			if (meets) {
				found = true;
				reached = metAt;
				at = met;
				break;
			}
		}
		inFront = !behind;
	}
	// (not found, and the line ended in front of the terrain or behind something: nothing to show)
	if (!found && terrainDistance(at.xy) < 1.0e5)
		return vec4(0.0);
	// what was met far along the line is trusted less, and nothing is by the search's end, some forty blocks out
	if (found)
		trust *= 1.0 - smoothstep(20.0, 40.0, reached);
#else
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
#endif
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
#ifdef SCENE_LIGHT
	// (kept from the float scene holding light with the curve alone undone, review SH15: read as it is)
	return vec4(textureLod(uHistory, place, 0.0).rgb, trust);
#else
	return vec4(fromScreen(textureLod(uHistory, place, 0.0).rgb), trust);
#endif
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
#ifdef SCENE_LIGHT
	sceneCore = (scattered * solid + reflected) / max(alpha, 1.0e-3);
#endif
	return toScreen((scattered * solid + reflected) / max(alpha, 1.0e-3));
}
