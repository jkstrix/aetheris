// ---- parts spinning fast (LMP20 of docs/engineering-work-list.md; terrain.SpinningParts, gfx.vk.RayScene's fastParts)
// Put into the ray shader by gfx.vk.TracedSun.withSpinners, only with -Daetheris.blurredSpinners: with it off the shader
// is as it was, to the character.
//
// A part found spinning fast is in no structure the sun's or a lamp's rays go through (it is seen in mirrors alone). In
// its place stands the cylinder it sweeps, and a ray that goes into that ahead of where it starts and before its reach is
// stopped by it with the chance that the part covers it (its area seen along its axis over the disc's), drawn from a grain
// of its own for each ray, part and frame. The rays' steadying (the sun's, the lamps' in trace/lamps.comp) averages those
// chances into the soft, part shadow the eye sees of a fan turning fast, where the blade's own shadow swept round faster
// than the steadying could follow and flickered. A ray that starts inside a cylinder (from the part's own faces, or a lamp
// within what it sweeps) is not stopped by it. Three vec4 a part, in this frame's region (RayScene.placeSpinners): the
// axis and the radius; the pivot, relative to the camera, and the coverage; how far the part reaches along the axis from
// the pivot each way, its turn a frame, and nothing.
layout(buffer_reference, std430, buffer_reference_align = 16) readonly buffer Spinners {
	vec4 spinner[];
};

// How far along a ray it is within a cylinder: x where it goes in, y where it comes out; x more than y where it never is
// (SpinningParts.span, line for line, which the tests hold).
vec2 spinnerSpan(vec3 from, vec3 along, vec3 axis, vec3 pivot, float radius, float low, float high) {
	vec3 off = from - pivot;
	float startHeight = dot(off, axis), wayHeight = dot(along, axis);
	vec3 offAcross = off - axis * startHeight, wayAcross = along - axis * wayHeight;
	float a = dot(wayAcross, wayAcross), b = dot(offAcross, wayAcross), c = dot(offAcross, offAcross) - radius * radius;
	vec2 span;
	if (a < 1.0e-8) {
		// (going along the axis: in the cylinder all the way, or never)
		if (c > 0.0)
			return vec2(1.0, 0.0);
		span = vec2(-1.0e30, 1.0e30);
	} else {
		float d = b * b - a * c;
		if (d < 0.0)
			return vec2(1.0, 0.0);
		float root = sqrt(d);
		span = vec2(-b - root, -b + root) / a;
	}
	if (abs(wayHeight) < 1.0e-8) {
		// (going across the axis: within its reach along it all the way, or never)
		if (startHeight < low || startHeight > high)
			return vec2(1.0, 0.0);
	} else {
		float one = (low - startHeight) / wayHeight, other = (high - startHeight) / wayHeight;
		span = vec2(max(span.x, min(one, other)), min(span.y, max(one, other)));
	}
	return span;
}

// Whether a part spinning fast stops a ray from `from` the unit way `along` within `reach`, this frame, by its chance.
// seed: the ray's own, so that a pixel's rays, and the lamps', draw their chances apart.
bool spinnerStops(vec3 from, vec3 along, float reach, float seed) {
	int count = int(frame.spinners.z);
	if (count <= 0)
		return false;
	Spinners parts = Spinners(frame.spinners.xy);
	for (int k = 0; k < count; k++) {
		vec4 axisRadius = parts.spinner[k * 3], pivotCoverage = parts.spinner[k * 3 + 1], reaches = parts.spinner[k * 3 + 2];
		// (nothing more worked out for a part farther from the ray than its cylinder reaches round its pivot)
		vec3 off = pivotCoverage.xyz - from;
		vec3 nearest = off - along * clamp(dot(off, along), 0.0, reach);
		float wide = axisRadius.w + max(abs(reaches.x), abs(reaches.y));
		if (dot(nearest, nearest) > wide * wide)
			continue;
		vec2 span = spinnerSpan(from, along, axisRadius.xyz, pivotCoverage.xyz, axisRadius.w, reaches.x, reaches.y);
		if (span.x <= span.y && span.x > 0.0 && span.x < reach
			&& hash(from * 43.0 + vec3(seed, float(k) * 1.618, frame.towardsSun.w * 0.371)) < pivotCoverage.w)
			return true;
	}
	return false;
}

