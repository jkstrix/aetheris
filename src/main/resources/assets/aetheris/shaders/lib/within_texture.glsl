// An atlas coordinate held at least half a texel inside the part of the atlas its quad shows ({bounds}: the least u and v,
// then the greatest, as lib/terrain_vertex.glsl's terrainUvBounds gives them; {atlas}: the atlas's size in texels).
//
// The terrain's atlas coordinates are stored in 16 bits across the whole atlas (TerrainVertex), and rounding moves a
// face's edge by up to half of one of those steps. On the game's own atlas (2048 texels across) that is a sixty-fourth of a
// texel and was never seen; on a large modpack's (8192 across) it is a sixteenth, and the pixels along a face's edge read
// the texture beside it in the atlas: thin lines of its colours along the blocks' edges, on grass and water, at cobblestone's
// edges, and down the sides of plants' cards, where their own texture is clear (the owner: "Grid pattern on grass and water
// surface", "Yellow lines surrounding some crop"). The atlas is read texel by texel (nearest), so a coordinate in the
// outer half of a texel reads that same texel: held there, every texel of the quad's own reads as before, at every mip
// level, and none of its neighbour's.
vec2 withinTexture(vec2 uv, vec4 bounds, vec2 atlas) {
	vec2 inset = min(0.5 / atlas, (bounds.zw - bounds.xy) * 0.5);
	return clamp(uv, bounds.xy + inset, bounds.zw - inset);
}
