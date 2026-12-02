// The test of a box against the depth pyramid (cull/pyramid.comp: the farthest depth in each region of the screen, at
// every scale, of what the terrain's first pass drew), which the terrain's sections (cull/sections.comp) and another
// renderer's parts (cull/parts.comp) are both put to, each with its own matrix; terrain.PartCulling.hidden is the same
// again on the CPU, for the tests. Needs the sampler uPyramidDepth declared first, and two names defined by the shader
// that includes it: PYRAMID_VIEW_PROJECTION, the matrix that puts a box on the screen, and PYRAMID_SIZE, a vec4 whose xy
// is the size of the pyramid's largest level and z how many levels it has. (Names, as SCENE_DEPTH is lib/reflection.glsl's,
// and not arguments: so each shader reads its own block where it read it before.)

// How near the camera, as clip space's w, a box's corner may come for the box to be tested: one at or behind it may fill
// the screen (terrain.PartCulling.NEAREST_W).
const float NEAREST_W = 0.05;

// Whether everything already drawn where the box appears on screen is nearer than the nearest point of the box.
bool hiddenByPyramid(vec3 low, vec3 high) {
	vec2 from = vec2(1.0), to = vec2(0.0);
	float nearest = 1.0;
	for (int i = 0; i < 8; i++) {
		vec3 corner = mix(low, high, vec3(i & 1, (i >> 1) & 1, (i >> 2) & 1));
		vec4 clip = PYRAMID_VIEW_PROJECTION * vec4(corner, 1.0);
		// a corner at or behind the camera: the box may fill the screen, so it is not hidden
		if (clip.w <= NEAREST_W)
			return false;
		vec3 position = clip.xyz / clip.w * 0.5 + 0.5;
		from = min(from, position.xy);
		to = max(to, position.xy);
		nearest = min(nearest, position.z);
	}
	from = clamp(from, 0.0, 1.0);
	to = clamp(to, 0.0, 1.0);

	// the pyramid level at which the box's rectangle is at most one texel wide, so four fetches cover it
	vec2 texels = (to - from) * PYRAMID_SIZE.xy;
	int level = clamp(int(ceil(log2(max(max(texels.x, texels.y), 1.0)))), 0, int(PYRAMID_SIZE.z) - 1);
	ivec2 size = textureSize(uPyramidDepth, level);
	ivec2 a = clamp(ivec2(from * vec2(size)), ivec2(0), size - 1);
	ivec2 b = clamp(ivec2(to * vec2(size)), ivec2(0), size - 1);
	float farthest = max(max(texelFetch(uPyramidDepth, a, level).r, texelFetch(uPyramidDepth, ivec2(b.x, a.y), level).r),
		max(texelFetch(uPyramidDepth, ivec2(a.x, b.y), level).r, texelFetch(uPyramidDepth, b, level).r));
	return nearest > farthest;
}
