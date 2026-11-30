// The list of sections with solid geometry (SectionTable). Needs lib/terrain_frame.glsl first.
struct Section {
	// xyz: section coordinates, w: 1 if this slot holds a section
	ivec4 coord;
	// x: which mesh buffer, y: first vertex, z: index count
	uvec4 mesh;
};
layout(std430, binding = 2) readonly buffer Sections {
	Section sections[];
};

// Where the corner of the section at these section coordinates is, relative to the camera.
vec3 sectionCorner(ivec3 coord) {
	return vec3(coord * 16 - uCameraBlock.xyz) - uCameraFraction.xyz;
}

// Where a section's corner is, relative to the camera.
vec3 sectionOrigin(Section section) {
	return sectionCorner(section.coord.xyz);
}
