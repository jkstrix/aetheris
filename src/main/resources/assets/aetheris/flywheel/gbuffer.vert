// Aetheris's Flywheel backend (compat.flywheel.GbufferPrograms): its vertex shader where Flywheel's own shader files are
// in use. The body is gbuffer_body.glsl; an embedding needs nothing beside Flywheel's model and normal matrices, as in
// Flywheel's own instancing main (flywheel:internal/instancing/main.vert, Flywheel 1.0.6).

#include "aetheris:gbuffer_body.glsl"

#ifdef FLW_EMBEDDED
void _aetheris_embedding() {}
#endif
