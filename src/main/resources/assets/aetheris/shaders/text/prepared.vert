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
layout(std430, binding = 0) readonly buffer Glyphs {
	Glyph glyphs[];
};

// (terrain.PreparedText.INSTANCE_BYTES: the matrix the game would have drawn the piece with, its light as the game packs
// it, block and sky, and its flags)
struct Piece {
	mat4 matrix;
	uvec4 light;
};
layout(std430, binding = 1) readonly buffer Pieces {
	Piece pieces[];
};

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
	Glyph glyph = glyphs[gl_VertexID];
	Piece piece = pieces[gl_BaseInstance];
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
