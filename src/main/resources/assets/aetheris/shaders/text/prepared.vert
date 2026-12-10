#version 460 core
// Text laid out once and drawn from the engine's buffers (terrain.PreparedText): the game's rendertype_text.vsh, with
// the vertex read from the glyphs' buffer by its number and placed by its piece's matrix, which the game would have
// multiplied into it on the CPU.

#include "text/prepared.glsl"

// (terrain.PreparedText.VERTEX_BYTES: place, colour with red in the low byte, place on the page, flags, a word unused)
struct Glyph {
	float x, y, z;
	uint colour;
	float u, v;
	uint flags;
	uint unused;
};
#ifdef GL41
// (OpenGL 4.1 has no storage buffers: the glyphs are read as a buffer texture of whole numbers, two texels a glyph)
layout(binding = 48) uniform usamplerBuffer glyphs41;
#else
layout(std430, binding = 0) readonly buffer Glyphs {
	Glyph glyphs[];
};
#endif

// (terrain.PreparedText.INSTANCE_BYTES: the matrix the game would have drawn the piece with, its light as the game packs
// it, block and sky, and its flags)
struct Piece {
	mat4 matrix;
	uvec4 light;
};
#ifdef GL41
// (and the pieces likewise, five texels a piece)
layout(binding = 49) uniform usamplerBuffer pieces41;
#else
layout(std430, binding = 1) readonly buffer Pieces {
	Piece pieces[];
};
#endif

// the game's light texture (Sampler2)
layout(binding = 1) uniform sampler2D uLightmap;

out float vDistance;
out vec4 vColour;
out vec2 vPlace;
flat out uint vOver;

// terrain.PreparedText.INSTANCE_GLOWS
const uint GLOWS = 1u;

void main() {
	// (gl_VertexID counts from the command's base vertex: the piece's first vertex in the glyphs' buffer)
#ifdef GL41
	uvec4 glyphLow = texelFetch(glyphs41, gl_VertexID * 2), glyphHigh = texelFetch(glyphs41, gl_VertexID * 2 + 1);
	Glyph glyph = Glyph(uintBitsToFloat(glyphLow.x), uintBitsToFloat(glyphLow.y), uintBitsToFloat(glyphLow.z), glyphLow.w, uintBitsToFloat(glyphHigh.x),
		uintBitsToFloat(glyphHigh.y), glyphHigh.z, glyphHigh.w);
	int pieceAt = gl_BaseInstance * 5;
	Piece piece = Piece(mat4(uintBitsToFloat(texelFetch(pieces41, pieceAt)), uintBitsToFloat(texelFetch(pieces41, pieceAt + 1)),
		uintBitsToFloat(texelFetch(pieces41, pieceAt + 2)), uintBitsToFloat(texelFetch(pieces41, pieceAt + 3))), texelFetch(pieces41, pieceAt + 4));
#else
	Glyph glyph = glyphs[gl_VertexID];
	Piece piece = pieces[gl_BaseInstance];
#endif
	vec3 position = (piece.matrix * vec4(glyph.x, glyph.y, glyph.z, 1.0)).xyz;
	gl_Position = uProjection * uModelView * vec4(position, 1.0);
	vDistance = fog_distance(position, int(uFog.z));
	vec4 light = texelFetch(uLightmap, ivec2(piece.light.xy) / 16, 0);
	// Glowing text is drawn as the game's own light texture would light it, whole: the engine's mark of full brightness
	// in that texel's alpha (mixin.LightTextureMixin) is for what the engine relights, which glowing text is not.
	if ((piece.light.z & GLOWS) != 0u)
		light.a = 1.0;
	vColour = unpackUnorm4x8(glyph.colour) * light;
	vPlace = vec2(glyph.u, glyph.v);
	vOver = glyph.flags & 1u;
}
