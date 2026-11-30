// Glass that joins up. A pane of the game's glass has a frame drawn round every block of it, so a window is a grid of
// squares. Where a block of glass has the same glass beside it, the frame along that side is not drawn: the texture is
// read there from a pixel further in, where the glass is clear.
//
// The mesher says which sides are joined (integration.terrain.McTerrainSource.joined): the quad's material number is
// 16 with a bit for each side of the face that has the same glass beyond it, 1 and 2 for the low and high side along
// the face's first axis, 4 and 8 along its second. The axes: on a face that points up or down, x and z; on one that
// points east or west, z and y; on one that points north or south, x and y.

// uv: where the texture would be read; position: relative to the camera; faceNormal: the way the face points.
vec2 joinedGlass(vec2 uv, vec3 position, vec3 faceNormal, uint material) {
	if ((material & 16u) == 0u || (material & 15u) == 0u)
		return uv;
	vec3 world = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + position;
	vec2 across = abs(faceNormal.y) > 0.5 ? world.xz : abs(faceNormal.x) > 0.5 ? world.zy : world.xy;
	vec2 within = fract(across), inner = within;
	const float FRAME = 1.5 / 16.0;
	if ((material & 1u) != 0u)
		inner.x = max(inner.x, FRAME);
	if ((material & 2u) != 0u)
		inner.x = min(inner.x, 1.0 - FRAME);
	if ((material & 4u) != 0u)
		inner.y = max(inner.y, FRAME);
	if ((material & 8u) != 0u)
		inner.y = min(inner.y, 1.0 - FRAME);
	// And the little streaks the texture has in every block, which in a window are a grid of dashes as plain as the
	// frames were: joined glass keeps them in one block in five, and elsewhere is read from its clear middle. (Not the
	// frame along a side that is not joined, which stays.)
	bool frame = inner.x < 1.0 / 16.0 || inner.x > 15.0 / 16.0 || inner.y < 1.0 / 16.0 || inner.y > 15.0 / 16.0;
	vec3 block = floor(world - faceNormal * 0.5);
	if (!frame && fract(sin(dot(block, vec3(12.9898, 78.233, 37.719))) * 43758.5453) < 0.8)
		inner = vec2(7.5 / 16.0);
	if (inner == within)
		return uv;
	// how the texture's coordinates change with the place on the face, from how both change across the screen
	mat2 placeAcross = mat2(dFdx(across), dFdy(across));
	float size = determinant(placeAcross);
	if (abs(size) < 1.0e-12)
		return uv;
	mat2 uvAcross = mat2(dFdx(uv), dFdy(uv));
	return uv + uvAcross * inverse(placeAcross) * (inner - within);
}
