// The foam where waterfalls land (Waterfall Foam; terrain.WaterFoam, water/foam.comp), drawn on the water's own surface.
// Built only with WATERFALL_FOAM; needs lib/terrain_frame.glsl and lib/water.glsl first, and uFoamField declared. The
// owner's brief, 2026-12-07: "Chunky and pixel-art, like Minecraft"; "a small, crisp pixel shape at the texel size of the
// world around it (about 1/16 of a block). No soft photographic blobs ... no gradients"; "White and pale aqua only".
//
// So the foam is in square texels that lie on the world's own grid of texels, a sixteenth of a block, each wholly foam or
// wholly water, in two flat colours. What moves is the pattern the texels are cut from, so a piece of foam travels by its
// edge texels going over one at a time, as the game's own moving textures do.

// Foam's two colours: white at the heart of a piece, pale aqua at its edge; and how much each hides of the water under it.
const vec3 FALL_FOAM_WHITE = vec3(0.957, 0.980, 0.988), FALL_FOAM_EDGE = vec3(0.769, 0.886, 0.925);
const vec2 FALL_FOAM_HIDES = vec2(0.82, 0.96);
// How far from the camera foam is drawn, in blocks, thinning out over the last ten: the field reaches 64 from where its
// window was last centred, which the camera may have moved 8 from (integration.terrain.WaterfallSpray).
const float FALL_FOAM_REACH = 54.0;
// The pattern is two copies, each carried along for one cycle and then put back, half a cycle apart, the one being put
// back unseen, as living water's patterns are (lib/living_water.glsl): seconds a cycle (180 divides by it).
const float FALL_FOAM_CYCLE = 2.0;

// The field at a point of a level water surface (relative to the camera): x how much foam lies there, 0 to 1; yz which way
// it is carried, in blocks a second. Nothing where the field has no water at this height, or beyond its reach. Read
// between the field's cells, which are kept round and round (a cell at its place in the world modulo 256), so by hand.
vec3 fallFoamField(vec3 position) {
	float away = length(position.xz);
	if (away > FALL_FOAM_REACH)
		return vec3(0.0);
	vec2 within = uCameraFraction.xz + position.xz;
	ivec2 cell = uCameraBlock.xz * 2 + ivec2(floor(within * 2.0));
	// (wrapped by what is bound: the field, 256 cells a side, or while the foam is off one cell with no water)
	cell &= textureSize(uFoamField, 0) - 1;
	float height = texelFetch(uFoamField, cell, 0).a;
	if (height < 0.0)
		return vec3(0.0);
	// (the water there: its block's height, which a surface lifted by the swell may be a little above)
	int block = int(floor(uCameraFraction.y + position.y - 0.01)) + uCameraBlock.y;
	int stored = int(height + 0.5);
	if ((block & 1023) != stored && ((block - 1) & 1023) != stored)
		return vec3(0.0);
	vec2 point = within * 2.0 - 0.5;
	ivec2 corner = uCameraBlock.xz * 2 + ivec2(floor(point));
	vec2 share = fract(point);
	vec4 a = texelFetch(uFoamField, corner & 255, 0), b = texelFetch(uFoamField, (corner + ivec2(1, 0)) & 255, 0);
	vec4 c = texelFetch(uFoamField, (corner + ivec2(0, 1)) & 255, 0), d = texelFetch(uFoamField, (corner + ivec2(1, 1)) & 255, 0);
	// (a corner with no water at this height, at the shore, adds nothing)
	a.xyz *= float(abs(a.a - height) < 0.5);
	b.xyz *= float(abs(b.a - height) < 0.5);
	c.xyz *= float(abs(c.a - height) < 0.5);
	d.xyz *= float(abs(d.a - height) < 0.5);
	vec3 field = mix(mix(a.xyz, b.xyz, share.x), mix(c.xyz, d.xyz, share.x), share.y);
	return field;
}

// The foam at a point of the water's surface, as texels: x 1 where the point's texel is foam and 0 where it is water
// (never between); y 1 at the heart of a piece, 0 at its edge.
//   foam: how much lies there, 0 to 1 (fallFoamField); carried: which way it goes, in blocks a second
// The more foam, the more of the texels are foam and the larger the pieces: close to a hard landing nearly all of them, a
// churn; further out pieces with gaps between; at the last scattered flecks of a texel or two.
vec2 fallFoamPieces(vec3 position, float foam, vec2 carried, float time) {
	float away = length(position);
	// (thinning out over the last of its reach by fewer texels, not by fainter ones)
	foam *= 1.0 - smoothstep(FALL_FOAM_REACH - 10.0, FALL_FOAM_REACH, length(position.xz));
	if (foam < 0.03)
		return vec2(0.0);
	// (the place on the world's grid, kept small so that a texel is exact however far from the world's middle)
	vec2 place = vec2(uCameraBlock.xz & 1023) + uCameraFraction.xz + position.xz;
	// The texel: a sixteenth of a block near by; twice that further off, and twice again, where sixteenths would be finer
	// than the picture's pixels and turn to noise ("thin it out there rather than shrinking it"). Each block goes over at
	// its own distance, so there is no line across the water where they change.
	float far = away + (waterHash(floor(place)) - 0.5) * 6.0;
	float texels = far < 24.0 ? 16.0 : far < 48.0 ? 8.0 : 4.0;
	vec2 texel = floor(place * texels);
	vec2 middle = (texel + 0.5) / texels;

	float turn = time / FALL_FOAM_CYCLE;
	float first = fract(turn) * FALL_FOAM_CYCLE, second = fract(turn + 0.5) * FALL_FOAM_CYCLE;
	float blend = abs(1.0 - 2.0 * fract(turn));
	// (where nothing carries it, it wanders a little on its own, each copy its own way, so it never stands still)
	float adrift = 1.0 - smoothstep(0.05, 0.3, length(carried));
	// which of the two copies this texel shows: each texel goes over from one to the other at its own moment of the
	// cycle, at once, so the pattern is never two laid over each other
	bool later = waterHash(texel + 71.0) < blend;
	vec2 at = later ? middle - carried * second + second * vec2(-0.11, 0.13) * adrift + vec2(13.0, 29.0)
		: middle - carried * first + first * vec2(0.14, -0.09) * adrift;
	// the pattern: large pieces where there is much foam, small where there is little; and each texel a little its own,
	// so the pieces' edges are ragged and they have holes
	float fine = waterNoise(at * 5.0 + 7.0);
	float large = 0.65 * waterNoise(at * 2.0) + 0.35 * fine;
	// (the small ones still gathered where the large pattern is high, so that what is left far out is a few flecks
	// together here and there, not single texels scattered evenly like salt)
	float small = 0.45 * waterNoise(at * 2.0) + 0.3 * fine + 0.25 * waterNoise(at * 11.0 + 3.0);
	float pattern = mix(small, large, smoothstep(0.05, 0.2, foam)) + (waterHash(texel + 19.0) - 0.5) * 0.05;
	// (the more foam, the lower the bar the pattern has to clear. The pattern is mostly near its middle: so a little foam
	// is the odd fleck and no more, pieces come quickly once there is some, and under half of the most there can be
	// already hides nearly all the water)
	float bar = mix(0.80, 0.20, smoothstep(0.02, 0.45, foam));
	if (pattern < bar)
		return vec2(0.0);
	return vec2(1.0, step(bar + 0.07, pattern));
}
