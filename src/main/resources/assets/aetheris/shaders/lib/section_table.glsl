// The list of sections with solid geometry (SectionTable). Needs lib/terrain_frame.glsl first.
struct Section {
	// xyz: section coordinates, w: 1 if this slot holds a section
	ivec4 coord;
	// x: which mesh buffer, y: first vertex, z: index count, w: how many quads, from the first, no fragment of which the
	// G-buffer's shader may throw away (terrain.SectionTable)
	uvec4 mesh;
	// Where the groups of the section's quads by the way they face end, in quads from its first (mesh.QuadGroups.ends):
	// 0 to 5, the first six groups of the quads drawn without discard (the seventh ends at mesh.w); 6, where the rest
	// begin to be grouped (before it, the End portal's surface, drawn always); 7 to 12, the first six groups of the rest
	// (the seventh ends at the mesh's end); 13 to 15 unused
	uint ends[16];
};
layout(std430, binding = 2) readonly buffer Sections {
	Section sections[];
};

// Where a section's corner is, relative to the camera.
vec3 sectionOrigin(Section section) {
	return vec3(section.coord.xyz * 16 - uCameraBlock.xyz) - uCameraFraction.xyz;
}
