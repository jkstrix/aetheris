// The list of sections with solid geometry (SectionTable). Needs lib/terrain_frame.glsl first.
struct Section {
	// xyz: section coordinates, w: 1 if this slot holds a section
	ivec4 coord;
	// x: which mesh buffer, y: first vertex, z: index count, w: how many quads, from the first, no fragment of which the
	// G-buffer's shader may throw away (terrain.SectionTable)
	uvec4 mesh;
};
layout(std430, binding = 2) readonly buffer Sections {
	Section sections[];
};

// Where a section's corner is, relative to the camera.
vec3 sectionOrigin(Section section) {
	return vec3(section.coord.xyz * 16 - uCameraBlock.xyz) - uCameraFraction.xyz;
}
