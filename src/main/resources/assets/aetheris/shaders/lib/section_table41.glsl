// The list of sections with solid geometry (lib/section_table.glsl, SectionTable) as OpenGL 4.1 reads it. 4.1 (a Mac's)
// has no storage buffers: its device binds the same buffer as a buffer texture of whole numbers, four to a texel, at
// unit 48 plus the storage binding (gfx.gl41.Gl41Device). A section is six texels, of which the first is its
// coordinates. Needs lib/terrain_frame.glsl first.
layout(binding = 50) uniform isamplerBuffer sections41;

// Where the section in a slot of the table has its corner, relative to the camera: lib/section_table.glsl's
// sectionOrigin, of that slot.
vec3 sectionOrigin41(int slot) {
	return vec3(texelFetch(sections41, slot * 6).xyz * 16 - uCameraBlock.xyz) - uCameraFraction.xyz;
}
