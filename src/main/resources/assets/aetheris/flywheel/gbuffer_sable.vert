// Aetheris's Flywheel backend (compat.flywheel.GbufferPrograms): its vertex shader where Sable's light-storage
// replacement is installed. Sable gives each of its sub-levels lighting of its own, and its files in place of Flywheel's
// (Sable 2.0.6: flywheel:internal/common.vert, light_lut.glsl, light/*.glsl and instancing/main.vert) look an embedding's
// light up in a lighting scene: which scene, where the embedding is in it, and how much of its sky light counts, which
// Sable's instancing main sets from these uniforms (Sable's EmbeddedEnvironment mixin sets them on each draw's program).
// Left unset they are nothing: an embedding's light looked up at the render origin, and its sky light times nothing, so a
// contraption was drawn dark in the backend (the owner, 2026-12-08: "Sails are way too dark"). The body is
// gbuffer_body.glsl.

#include "aetheris:gbuffer_body.glsl"

#ifdef FLW_EMBEDDED
uniform uint _flw_lightingSceneUniform;
uniform float _flw_lightingSkyLightScaleUniform;
uniform mat4 _flw_lightingSceneMatrixUniform;

void _aetheris_embedding() {
    // (as Sable's flywheel:internal/instancing/main.vert sets them)
    _flw_lightingSceneMatrix = _flw_lightingSceneMatrixUniform;
    _flw_lightingSceneId = _flw_lightingSceneUniform;
    _flw_skyLightScale = _flw_lightingSkyLightScaleUniform;
}
#endif
