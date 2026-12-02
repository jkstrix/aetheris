// Where a point is in a light source's shadow pictures: the one rule for lib/lighting.glsl's lightShadow, which reads them
// for a surface, and sky/volumetric.frag's lampPicture, which reads them for the air. A light has six, one looking each
// way along the world's axes, each a square view a right angle wide, kept side by side in one texture with the lights
// one above another (TerrainRenderer.drawLightShadows; the two must agree on which way each picture looks and which way
// is up in it). Needs lib/terrain_frame.glsl first.

// From where the point is relative to the light ({from}) and how far the light's light goes ({reach}): which of its
// pictures it is in ({face}), where in that picture, -1 to 1 across and up ({across}), and the depth the picture is
// compared with there ({depth}).
void lightPicturePlace(vec3 from, float reach, out float face, out vec2 across, out float depth) {
	vec3 size = abs(from);
	vec3 way;
	if (size.x >= size.y && size.x >= size.z) {
		way = vec3(sign(from.x), 0.0, 0.0);
		face = from.x > 0.0 ? 0.0 : 1.0;
	} else if (size.y >= size.z) {
		way = vec3(0.0, sign(from.y), 0.0);
		face = from.y > 0.0 ? 2.0 : 3.0;
	} else {
		way = vec3(0.0, 0.0, sign(from.z));
		face = from.z > 0.0 ? 4.0 : 5.0;
	}
	vec3 up = way.y != 0.0 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
	vec3 right = cross(up, -way);
	// (a point exactly where the light is has no direction from it)
	float along = max(dot(from, way), 1.0e-4);
	across = vec2(dot(from, right), dot(from, up)) / along;
	// compared a little nearer the light than it is, and more so farther off, where the pictures are coarser
	float compared = max(along - 0.04 - 0.025 * along, uLightInfo.y);
	float near = uLightInfo.y, far = reach + 1.0;
	depth = ((far + near) / (far - near) - 2.0 * far * near / ((far - near) * compared)) * 0.5 + 0.5;
}

// The size of one picture's square in the texture, in texels.
vec2 lightPictureSquare() {
	return uLightInfo.zw / vec2(6.0, 8.0);
}
