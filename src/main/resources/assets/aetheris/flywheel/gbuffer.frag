// Aetheris's Flywheel backend (compat.flywheel.GbufferPrograms): in place of Flywheel's instancing fragment main
// (flywheel:internal/instancing/main.frag and internal/common.frag, Flywheel 1.0.6), which light the surface and write
// one colour, this writes the engine's G-buffer layers, exactly as the engine's terrain/gbuffer.frag lays them out, and
// leaves the lighting to the engine. The material's own GLSL (flw_materialFragment), Flywheel's smooth light
// (flw_shaderLight), the cut-out test and the overlay run as they do for Flywheel's built-in backend. Written with
// Flywheel's #include, which Flywheel's own source loader reads; not the engine's GLSL.

#include "flywheel:internal/packed_material.glsl"
#include "flywheel:internal/instancing/light.glsl"

uniform uvec2 _flw_packedMaterial;

// the block atlas's normal and specular maps, in the atlas's own layout (the engine's PbrAtlases)
uniform sampler2D _aetheris_normalAtlas;
uniform sampler2D _aetheris_specularAtlas;
// xyz: the direction towards the sun, or the moon when the sun is down; w: 1 when the engine lights the G-buffer, 0 when
// it shades it exactly as the game shades
uniform vec4 _aetheris_sun;
// 1 when this draw's texture is the block atlas, so that the two maps above are its own
uniform uint _aetheris_blockAtlas;

// The layers, as terrain/gbuffer.frag writes them (the two must be changed together): base colour, alpha 1 for "drawn";
// the normal, octahedral, in 0 to 1, alpha 1 for a surface the game does not shade by direction; roughness, reflectance,
// ambient occlusion, porosity; block light and sky light (0 to 240 over 255), light given off, how much of the sun's light
// reaches past the surface's own face; and the depth drawn at.
layout(location = 0) out vec4 _aetheris_albedo;
layout(location = 1) out vec4 _aetheris_normal;
layout(location = 2) out vec4 _aetheris_material;
layout(location = 3) out vec4 _aetheris_light;
// the depth and the distance ahead, as the engine's terrain/gbuffer.frag writes them (review SH3)
layout(location = 4) out vec2 _aetheris_depth;

// The engine's packNormal (lib/terrain_frame.glsl), which terrain/resolve.frag undoes.
vec2 _aetheris_packNormal(vec3 n) {
    n /= abs(n.x) + abs(n.y) + abs(n.z);
    if (n.z < 0.0)
        n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
    return n.xy;
}

void main() {
    _flw_unpackUint2x16(_flw_packedMaterial.x, _flw_uberFogIndex, _flw_uberCutoutIndex);
    _flw_unpackMaterialProperties(_flw_packedMaterial.y, flw_material);

    flw_sampleColor = texture(flw_diffuseTex, flw_vertexTexCoord);
    flw_fragColor = flw_vertexColor * flw_sampleColor;
    flw_fragOverlay = flw_vertexOverlay;
    flw_fragLight = flw_vertexLight;

    flw_materialFragment();
    flw_shaderLight();

    vec4 color = flw_fragColor;
    #ifdef _FLW_USE_DISCARD
    if (flw_discardPredicate(color))
        discard;
    #endif
    // the red of a creature being hurt, as Flywheel puts it on
    if (flw_material.useOverlay) {
        vec4 overlay = texelFetch(flw_overlayTex, flw_fragOverlay, 0);
        color.rgb = mix(overlay.rgb, color.rgb, overlay.a);
    }

    bool engineLit = _aetheris_sun.w > 0.5;
    // what the game does not shade by direction (a material with no cardinal lighting) is lit as the terrain lights such
    // surfaces: as if it faced up, and taking the sun whichever way it faces
    bool unshaded = flw_material.cardinalLightingMode == FLW_MAT_CARDINAL_LIGHTING_MODE_OFF;
    vec3 face = normalize(flw_vertexNormal);
    vec3 surface = face;
    // a texture with no maps of its own reads as the engine's atlases read for such a texture: flat, rough, a few per
    // cent reflectance, no occlusion of its own, giving off nothing
    vec4 normalMap = vec4(0.5, 0.5, 1.0, 1.0);
    vec4 specularMap = vec4(0.0, 10.0 / 255.0, 0.0, 1.0);
    if (_aetheris_blockAtlas != 0u) {
        normalMap = texture(_aetheris_normalAtlas, flw_vertexTexCoord);
        specularMap = texture(_aetheris_specularAtlas, flw_vertexTexCoord);
        if (engineLit && !unshaded) {
            // Flywheel's vertices carry no tangent: the surface's frame is worked out from how its place and its texture
            // change from pixel to pixel (across: the way the texture's u grows; down: the way its v grows)
            vec3 position = flw_vertexPos.xyz - flw_cameraPos;
            vec3 placeAcross = dFdx(position), placeDown = dFdy(position);
            vec2 uvAcross = dFdx(flw_vertexTexCoord), uvDown = dFdy(flw_vertexTexCoord);
            vec3 downPerp = cross(placeDown, face), acrossPerp = cross(face, placeAcross);
            vec3 along = downPerp * uvAcross.x + acrossPerp * uvDown.x;
            vec3 down = downPerp * uvAcross.y + acrossPerp * uvDown.y;
            float scale = inversesqrt(max(max(dot(along, along), dot(down, down)), 1.0e-20));
            // as the terrain's: the map's tilt, centred on 128 of 255, drawn stronger than it is given
            vec2 tilt = clamp((normalMap.xy * 255.0 - 128.0) / 127.0, -1.0, 1.0);
            vec2 stronger = tilt * 1.6;
            float lean = length(stronger), most = max(length(tilt), 0.8);
            tilt = lean > most ? stronger * (most / lean) : stronger;
            float outward = sqrt(max(0.0, 1.0 - dot(tilt, tilt)));
            surface = normalize(along * scale * tilt.x + down * scale * tilt.y + face * outward);
        }
    }
    if (engineLit && unshaded)
        surface = vec3(0.0, 1.0, 0.0);

    _aetheris_albedo = vec4(color.rgb, 1.0);
    _aetheris_normal = vec4(_aetheris_packNormal(surface) * 0.5 + 0.5, 0.0, unshaded ? 1.0 : 0.0);
    _aetheris_material = vec4(1.0 - specularMap.r, specularMap.g, engineLit ? normalMap.b : 1.0, specularMap.b);
    float glows = specularMap.a > 0.999 ? 0.0 : specularMap.a;
    // Flywheel's light is the game's light coordinate over 256; the G-buffer's is the same over 255. A material drawn
    // without light is at full brightness.
    vec2 light = flw_material.useLight ? clamp(flw_fragLight * (256.0 / 255.0), 0.0, 240.0 / 255.0) : vec2(240.0 / 255.0);
    float sunReaches = unshaded ? 1.0 : smoothstep(0.0, 0.08, dot(_aetheris_sun.xyz, face));
    _aetheris_light = vec4(light, glows, sunReaches);
    _aetheris_depth = vec2(gl_FragCoord.z, 1.0 / gl_FragCoord.w);
}
