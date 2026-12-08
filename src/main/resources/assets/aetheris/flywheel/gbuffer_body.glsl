// Aetheris's Flywheel backend (compat.flywheel.GbufferPrograms): the body of its vertex shader, included by the two main
// files the backend chooses between (gbuffer.vert, and gbuffer_sable.vert where Sable's light-storage replacement is
// installed), which differ only in what they set for an embedding (_aetheris_embedding, below). It is Flywheel's own
// instancing vertex main (flywheel:internal/instancing/main.vert, Flywheel 1.0.6), and two things more. Every instance
// type's and material's vertex GLSL runs in _flw_main exactly as it does for Flywheel's built-in backend; around it:
//   which instances a draw draws: for an instancer the CPU has listed (terrain.PartCulling), the draw's instances are its
//   entries, those to be written down for the ray tracer first, then those only in view; an entry is the instance's index,
//   with its top bit set when it is to be drawn (in view, and not hidden behind the terrain: shaders/cull/parts.comp). An
//   instance neither drawn nor written down does nothing more; one written down and not drawn is written down and put
//   outside the picture. An instancer not listed is drawn whole, as Flywheel draws it.
//   where the vertex has ended up (relative to Flywheel's render origin), for a draw that is to be written down, and how
//   it looks, so that the ray tracer can be given what Flywheel moves on the GPU (terrain.ShapeCapture) and see it in
//   mirrors.
// Written with Flywheel's #include, which Flywheel's own source loader reads; this file is not the engine's GLSL and is
// not put through the engine's (FlywheelShaderTest puts it together as Flywheel does, to compile it).

#include "flywheel:internal/common.vert"
#include "flywheel:internal/packed_material.glsl"
#include "flywheel:internal/instancing/light.glsl"

uniform uvec2 _flw_packedMaterial;
uniform int _flw_baseInstance = 0;

#ifdef FLW_EMBEDDED
uniform mat4 _flw_modelMatrixUniform;
uniform mat3 _flw_normalMatrixUniform;
#endif

uniform uint _flw_baseVertex;

#ifdef FLW_EMBEDDED
// What the main file sets for an embedding (a contraption, a sub-level) beside Flywheel's own model and normal matrices:
// nothing for Flywheel's own files; Sable's lighting scene where Sable's files replace Flywheel's (gbuffer_sable.vert).
void _aetheris_embedding();
#endif

// This frame's entries (terrain.PartOcclusion), for every listed instancer one after another.
layout(std430, binding = 6) readonly buffer _AetherisEntries {
    uint _aetheris_entries[];
};
// Where this draw's instancer's entries begin, plus one; 0 for an instancer not listed (and before it is set at all).
uniform uint _aetheris_list;
// How many of them, the first, are written down for the tracer.
uniform uint _aetheris_listCaptured;
const uint _AETHERIS_IN_VIEW = 0x80000000u;

// Where the vertices end up: for this draw, the first place in the buffer, how many vertices one instance's mesh has (0
// for a draw not written down), and how many places the buffer has. Each vertex is four words (terrain.CapturedShapes):
// x, y and z, a float's bits each, and how it looks: its texture's colour there times its own colour, red, green and
// blue a byte each, and its light in the top byte (block light in the low four bits, sky light in the high four).
layout(std430, binding = 7) writeonly buffer _AetherisCapture {
    uvec4 _aetheris_captured[];
};
// the material's texture, which Flywheel binds for the fragment shader (flywheel:internal/api_impl.frag declares it);
// read here at a small level, where a texel is the mean of a whole sprite or near it
uniform sampler2D flw_diffuseTex;
uniform uint _aetheris_captureBase;
uniform uint _aetheris_captureVertices;
uniform uint _aetheris_captureLimit;

void main() {
    uint drawn = uint(gl_InstanceID);
    int instanceIndex = _flw_baseInstance + gl_InstanceID;
    bool shown = true;
    bool captured = _aetheris_captureVertices != 0u;
    if (_aetheris_list != 0u) {
        uint entry = _aetheris_entries[_aetheris_list - 1u + drawn];
        instanceIndex = _flw_baseInstance + int(entry & ~_AETHERIS_IN_VIEW);
        shown = (entry & _AETHERIS_IN_VIEW) != 0u;
        captured = captured && drawn < _aetheris_listCaptured;
        if (!shown && !captured) {
            // (outside the picture on every side, so each of its triangles is thrown away whole)
            gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
            return;
        }
    }

    _flw_unpackMaterialProperties(_flw_packedMaterial.y, flw_material);

    FlwInstance instance = _flw_unpackInstance(instanceIndex);

    #ifdef FLW_EMBEDDED
    _flw_modelMatrix = _flw_modelMatrixUniform;
    _flw_normalMatrix = _flw_normalMatrixUniform;
    _aetheris_embedding();
    #endif

    _flw_main(instance, uint(instanceIndex), _flw_baseVertex);

    if (captured) {
        // (written down in the order drawn: the listed instancer's first entries, or all its instances one by one)
        uint at = _aetheris_captureBase + drawn * _aetheris_captureVertices + flw_vertexId;
        if (at < _aetheris_captureLimit) {
            vec3 colour = clamp(textureLod(flw_diffuseTex, flw_vertexTexCoord, 4.0).rgb * flw_vertexColor.rgb, 0.0, 1.0);
            // (light as Flywheel has it, its 0 to 240 over 256: in sixteenths of that, 0 to 15)
            uvec2 light = uvec2(clamp(flw_vertexLight * 16.0 + 0.5, 0.0, 15.0));
            uint look = packUnorm4x8(vec4(colour, 0.0)) | (light.x | light.y << 4u) << 24u;
            _aetheris_captured[at] = uvec4(floatBitsToUint(flw_vertexPos.xyz), look);
        }
    }

    if (!shown)
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
}
