// Aetheris's Flywheel backend (compat.flywheel.GbufferPrograms): Flywheel's own instancing vertex main
// (flywheel:internal/instancing/main.vert, Flywheel 1.0.6), and one thing more. Every instance type's and material's
// vertex GLSL runs in _flw_main exactly as it does for Flywheel's built-in backend; afterwards, for a draw that is to be
// written down, where the vertex has ended up (relative to Flywheel's render origin) is stored, so that the ray tracer
// can be given what Flywheel moves on the GPU (compat.flywheel.PartCapture). Written with Flywheel's #include, which
// Flywheel's own source loader reads; this file is not the engine's GLSL and is not put through the engine's.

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

// Where the vertices end up: for this draw, the first place in the buffer, how many vertices one instance's mesh has (0
// for a draw not written down), and how many places the buffer has.
layout(std430, binding = 7) writeonly buffer _AetherisCapture {
    vec4 _aetheris_captured[];
};
uniform uint _aetheris_captureBase;
uniform uint _aetheris_captureVertices;
uniform uint _aetheris_captureLimit;

void main() {
    _flw_unpackMaterialProperties(_flw_packedMaterial.y, flw_material);

    FlwInstance instance = _flw_unpackInstance(_flw_baseInstance + gl_InstanceID);

    #ifdef FLW_EMBEDDED
    _flw_modelMatrix = _flw_modelMatrixUniform;
    _flw_normalMatrix = _flw_normalMatrixUniform;
    #endif

    _flw_main(instance, uint(gl_InstanceID), _flw_baseVertex);

    if (_aetheris_captureVertices != 0u) {
        uint at = _aetheris_captureBase + uint(gl_InstanceID) * _aetheris_captureVertices + flw_vertexId;
        if (at < _aetheris_captureLimit)
            _aetheris_captured[at] = vec4(flw_vertexPos.xyz, 1.0);
    }
}
