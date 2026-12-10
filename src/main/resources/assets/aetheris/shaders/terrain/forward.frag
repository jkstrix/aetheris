#version 460 core
// See forward.vert. Lit by the engine (sun, shadows, materials, and a reflection of the sky that strengthens as the
// surface is seen more edge-on), or, when the engine's lighting is switched off, shaded exactly as the game shades it.

#include "lib/terrain_frame.glsl"
#include "lib/screen_grain.glsl"

layout(binding = 0) uniform sampler2D uAtlas;
layout(binding = 1) uniform sampler2D uLightmap;
layout(binding = 2) uniform sampler2D uNormalAtlas;
layout(binding = 3) uniform sampler2D uSpecularAtlas;
layout(binding = 6) uniform sampler2DShadow uShadowNear;
layout(binding = 7) uniform sampler2DShadow uShadowWide;
// the light sources' shadow pictures; bound only when some light has them
layout(binding = 8) uniform sampler2DShadow uLightShadows;
// which light sources matter in each cell of the space round the camera; bound only when uLightGrid.w says so
layout(binding = 11) uniform sampler2D uLightCells;
// the solid terrain behind and around: its depth this frame (1 where there is none); and the last frame's picture, kept
// after its see-through things and the light in the air were drawn
layout(binding = 4) uniform sampler2D uSceneDepth;
layout(binding = 9) uniform sampler2D uHistory;
// the picture as it stood just before the blended terrain was drawn: what is behind the water
layout(binding = 12) uniform sampler2D uBehind;
// what mirrored rays brought back; bound only when uEntityShadow.z says there is such a picture this frame
layout(binding = 5) uniform sampler2D uTracedMirror;
// the tracer's late rays (lib/late_rays.glsl), and the depth of the nearest see-through surface they were sent from
// (trace/seethrough.frag); both bound only when uDepthScale.w says there are such answers this frame
layout(binding = 13) uniform sampler2D uLateRays;
layout(binding = 14) uniform sampler2D uSeeThrough;

#include "lib/lighting.glsl"
#include "lib/late_rays.glsl"
// the solid terrain's normals, for the screen's search to tell what it met faces it (lib/reflection.glsl, searchMet)
layout(binding = 10) uniform sampler2D uSceneNormals;
#define SCENE_DEPTH uSceneDepth
#define SCENE_NORMALS uSceneNormals
#include "lib/reflection.glsl"
#include "lib/water.glsl"
#include "lib/water_bed.glsl"
#ifdef LIVING_WATER
// the ripples on the water round the camera (terrain.WaterRipples, water/ripples.comp): always bound to this pass
layout(binding = 27) uniform sampler2D uRippleSurface;
#define LIVING_RIPPLES
#include "lib/living_water.glsl"
#endif
#ifdef WATERFALL_FOAM
// the foam where waterfalls land (terrain.WaterFoam, water/foam.comp): always bound to this pass
layout(binding = 28) uniform sampler2D uFoamField;
#include "lib/waterfall_foam.glsl"
#endif
#include "lib/rift.glsl"
#include "lib/glass.glsl"
#include "lib/within_texture.glsl"

in vec2 vUv;
in vec4 vColor;
in vec3 vVanillaShade;
in float vOcclusion;
in vec2 vLight;
in vec3 vPosition;
flat in vec3 vNormal;
flat in vec3 vTangent;
flat in float vHandedness;
flat in uint vFlags;
flat in uint vMaterial;
// the part of the atlas the quad shows (lib/terrain_vertex.glsl, terrainUvBounds)
flat in vec4 vUvBounds;
// whether that part is only the normal atlas's fill (bit 0) and the specular atlas's (bit 1) (lib/terrain_vertex.glsl)
flat in uint vAtlasFill;
in float vStill;
in float vOpen;
#ifdef LIVING_WATER
in vec2 vFlow;
in float vEnergy;
flat in uint vLiving;
in float vImpact;
in float vFoam;
#endif

layout(location = 0) out vec4 fragColor;
// How much of what is drawn is light of its own, for bloom: blended terrain is not in the G-buffer, where solid
// terrain says so (bloom/bright.frag reads this beside it). Red: how much; alpha: how solid, as the colour's.
layout(location = 1) out vec4 oGlow;

// The haze of the air between the eye and a thing is not laid on here: the light in the air (sky/volumetric.frag) is
// drawn after the water and glass and falls on them as on everything else. (Water first gave itself a haze of its own,
// because that pass was drawn before it and never reached it; but the pass's shafts of sunlight never reached it either,
// and far water, which is part of the solid world, had both: the owner's lake changed shade along the line where the
// game's chunks end.)

#ifdef SCENE_FLOAT
// (built for the float scene this is the pass's main, run by the one at the end of the file)
#define main forwardMain
#endif
void main() {
	// the game's "cutout" layer reads the full-size texture only; its other layers use mip levels
	bool noMips = (vFlags & FLAG_NO_MIPS) != 0u;
	// (a Nether portal's quads carry where they are on the portal in place of a colour: see below)
	bool rift = (vFlags & FLAG_RIFT) != 0u;
	// (glass with the same glass beside it has no frame along that side: lib/glass.glsl)
	// (never from the texture beside the quad's in the atlas: lib/within_texture.glsl)
	vec2 atlasSize = vec2(textureSize(uAtlas, 0)), uv = withinTexture(vUv, vUvBounds, atlasSize);
	vec2 uvAcross = dFdx(vUv), uvDown = dFdy(vUv);
	vec2 colourUv = (vFlags & FLAG_FLUID) == 0u ? withinTexture(joinedGlass(vUv, vPosition, vNormal, vMaterial), vUvBounds, atlasSize) : uv;
	vec4 color = (noMips ? textureLod(uAtlas, colourUv, 0.0) : textureGrad(uAtlas, colourUv, uvAcross, uvDown)) * (rift ? vec4(1.0) : vColor);
	oGlow = vec4(0.0);
	// A Nether portal, with the look on, is not its texture at all (lib/rift.glsl). Where the pixel is on the portal:
	// its block's place, which its quads carry, and where in the block it is.
	if (rift && uLook.x > 0.0 && uDebug.y >= 0.5) {
		vec3 world = vec3(uCameraBlock.xyz & 1023) + uCameraFraction.xyz + vPosition - vNormal * 0.001;
		float alongIt = abs(vNormal.x) > 0.5 ? world.z : world.x;
		vec3 carried = vColor.rgb * 255.0;
		vec2 fromCentre = (carried.rg - 120.0) / 10.0 + vec2(fract(alongIt), fract(world.y)) - 0.5;
		vec2 reach = vec2(floor(carried.b / 16.0 + 0.01), mod(floor(carried.b + 0.5), 16.0)) * 0.5;
		float glows;
		vec4 torn = riftSurface(vPosition, vNormal, fromCentre, reach, glows);
		// (outright, not by the look's amount: mixed with the game's violet sheet it was a violet sheet with marks on it)
		fragColor = vec4(lookFog(toScreen(torn.rgb), vPosition, fogDistance(vPosition)), torn.a);
		oGlow = vec4(glows, 0.0, 0.0, fragColor.a);
		return;
	}

	// (nothing is thrown away here: the quads drawn with this shader, the terrain's and the moving structures', are the
	// game's translucent and tripwire layers, which are never given FLAG_CUTOUT (integration.terrain.McTerrainSource,
	// sinkFor). Built without discard, the depth test can be made before this shader runs.)

	float fromCamera = fogDistance(vPosition);
	if (uDebug.y < 0.5) {
		fragColor = vec4(applyFog(color.rgb * vVanillaShade, fromCamera), color.a);
		return;
	}

	// what the surface is: water is smooth and reflects 2% straight on, whatever the pack says; the rest is read from
	// the pack's maps as solid terrain's is
	bool fluid = (vFlags & FLAG_FLUID) != 0u;
#ifdef WATER_TEXELS
	// Water's moving patterns (its swell's lean, its ripples, the flow, the rings, what is seen through it and the light
	// gathered on its bed) are worked out once for each texel of the world, a sixteenth of a block, at the texel's middle,
	// and not for each pixel of the screen: so they move in squares the size of the game's own texture's, as the rest of
	// the world is drawn. (The owner, 2026-12-07: "The current moving textures and waves on water don't read as voxels,
	// they are too smooth", "They need to read as minecraft texture resolution".) waterAt is the middle of this pixel's
	// texel, on the face; waterTexelStep how far off that is in pixels across and down, by which what is carried from
	// the corners is taken there too. Where a texel is smaller than a pixel of the screen there are no squares to draw,
	// and it goes over into the pixel's own place (waterTexelShown).
	vec3 waterAcross = dFdx(vPosition), waterDown = dFdy(vPosition);
	vec3 waterAt = vPosition;
	vec2 waterTexelStep = vec2(0.0);
	float waterTexelShown = 0.0;
	if (fluid && uTime.y > 0.0) {
		waterTexelShown = 1.0 - smoothstep(0.5, 1.0, 16.0 * max(length(waterAcross), length(waterDown)));
		vec3 within = uCameraFraction.xyz + vPosition;
		// (along the face: a top's height is left as it is, and a side's depth)
		vec3 along = abs(vNormal.y) > 0.5 ? vec3(1.0, 0.0, 1.0) : vec3(1.0) - step(0.5, abs(vNormal));
		vec3 off = ((floor(within * 16.0) + 0.5) / 16.0 - within) * along * waterTexelShown;
		waterAt = vPosition + off;
		float xx = dot(waterAcross, waterAcross), xy = dot(waterAcross, waterDown), yy = dot(waterDown, waterDown);
		float det = xx * yy - xy * xy;
		if (det > 1.0e-12)
			waterTexelStep = vec2(dot(waterAcross, off) * yy - dot(waterDown, off) * xy, dot(waterDown, off) * xx - dot(waterAcross, off) * xy) / det;
	}
#endif
#ifdef LIVING_WATER
	// (how the place and a landing's closeness change from pixel to pixel, taken here outside any branch, as they must
	// be: lib/living_water.glsl, livingImpactGradient)
	vec2 livingPlaceAcross = dFdx(vPosition.xz), livingPlaceDown = dFdy(vPosition.xz);
	float livingImpactAcross = dFdx(vImpact), livingImpactDown = dFdy(vImpact);
	// (how much of the surface foam covers, laid over it at the end)
	float livingFoamCover = 0.0;
	// (where its patterns are worked out, and what is carried from the corners as it is there: at the pixel, or with
	// WATER_TEXELS at the middle of its texel)
	vec3 livingAt = vPosition;
	vec2 livingFlow = vFlow;
	float livingEnergy = vEnergy, livingImpact = vImpact, livingFoamHere = vFoam;
#ifdef WATER_TEXELS
	livingAt = waterAt;
	livingFlow += waterTexelStep.x * dFdx(vFlow) + waterTexelStep.y * dFdy(vFlow);
	livingEnergy = clamp(livingEnergy + waterTexelStep.x * dFdx(vEnergy) + waterTexelStep.y * dFdy(vEnergy), 0.0, 1.0);
	livingImpact = clamp(livingImpact + waterTexelStep.x * livingImpactAcross + waterTexelStep.y * livingImpactDown, 0.0, 1.0);
	livingFoamHere = clamp(livingFoamHere + waterTexelStep.x * dFdx(vFoam) + waterTexelStep.y * dFdy(vFoam), 0.0, 1.0);
#endif
#endif
	vec3 normal = vNormal;
	vec4 material = vec4(0.12, 0.02, vOcclusion, 0.0);
	float glow = 0.0;
	if (!fluid) {
		// (where the quad shows only an atlas's fill, the numbers a reading there gives, without the reading: terrain/gbuffer.frag)
		vec4 normalMap = vec4(128.0 / 255.0, 128.0 / 255.0, 1.0, 1.0), specularMap = vec4(0.0, 10.0 / 255.0, 0.0, 0.0);
		if ((vAtlasFill & 1u) == 0u)
			normalMap = noMips ? textureLod(uNormalAtlas, uv, 0.0) : textureGrad(uNormalAtlas, uv, uvAcross, uvDown);
		if ((vAtlasFill & 2u) == 0u)
			specularMap = noMips ? textureLod(uSpecularAtlas, uv, 0.0) : textureGrad(uSpecularAtlas, uv, uvAcross, uvDown);
		vec2 tilt = clamp((normalMap.xy * 255.0 - 128.0) / 127.0, -1.0, 1.0);
		vec3 down = cross(vNormal, vTangent) * vHandedness;
		normal = normalize(vTangent * tilt.x + down * tilt.y + vNormal * sqrt(max(0.0, 1.0 - dot(tilt, tilt))));
		material = vec4(1.0 - specularMap.r, specularMap.g, vOcclusion * normalMap.b, specularMap.b);
		glow = specularMap.a > 0.999 ? 0.0 : specularMap.a;
		// (and as solid terrain has it: the bright parts of a block that is a light, all of a face its model says is one)
		if ((vFlags & FLAG_EMITS) != 0u)
			glow = max(glow, 0.55 * smoothstep(0.55, 0.9, max(color.r, max(color.g, color.b))));
		if ((vFlags & FLAG_EMITS_WHOLE) != 0u)
			glow = max(glow, 0.55);
	}
	// Still water's top points the way the swell and the ripples tilt it (flowing water keeps its own flat faces). The ripples flatten with distance, where they would
	// be finer than the picture's pixels; the swell, being long, is kept much farther.
	if (fluid && vNormal.y > 0.9 && vStill > 0.999 && uTime.y > 0.0) {
		vec2 place = waterPlace(vPosition);
#ifdef WATER_TEXELS
		place = waterPlace(waterAt);
#endif
		float away = length(vPosition);
		vec2 slope;
		waterSwell(place, uTime.x, slope);
		// The swell's lean fades with distance sooner than the swell itself: far off, with the ripples gone, a few long
		// trains of waves leaning the surface this way and that showed as stripes across the water.
		slope = slope * waterSwellSize(vOpen) * (1.0 - smoothstep(36.0, 120.0, away)) + waterRipples(place, uTime.x) * waterWind(place, uTime.x) * (1.0 - smoothstep(24.0, 96.0, away));
		slope *= uTime.y;
		normal = normalize(vec3(-slope.x, 1.0, -slope.y));
		// How rough the water is, as a mirror: smooth in the slicks and rough in the wind's lanes, and rougher with
		// distance, where the ripples can no longer be seen one by one and what they did to the surface's lean becomes
		// what they do to its sheen. So near water has ripples, middling water has structure, and far water has lanes.
		material.x = waterRoughness(place, uTime.x, away);
	}
	// Flowing and falling water is broken and full of air: it is rough, and shows its own texture, where a still pool is
	// a mirror. (Treated as a mirror too, a waterfall's steep faces showed nothing but pale sky.)
	if (fluid && !(vNormal.y > 0.9 && vStill > 0.999))
		material.x = 0.62;
#ifdef LIVING_WATER
	// Living water (lib/living_water.glsl), each part only where its switch is on: the flow's motion laid over the surface
	// as it was (and over flowing water, which had none), its shine broken where it runs fast, and a waterfall's faces
	// sheeting down. (The normal as it was is kept, for what is seen through the water while Flow in Refraction is off.)
	vec3 livingBefore = normal;
	// (on a fall's side, how much water feeds it, 0 to 1, for how thick its sheet is; -1 elsewhere)
	float livingFeed = -1.0;
	if (fluid && (vLiving & LIVING_FLOW) != 0u && vNormal.y > 0.9 && uTime.y > 0.0) {
		vec2 place = waterPlace(livingAt);
		bool still = vStill > 0.999;
		float energy = (vLiving & LIVING_TURBULENCE) != 0u ? livingEnergy : 0.0;
		vec2 slope = -normal.xz / max(normal.y, 0.2);
		vec2 flow = livingFlow;
		// (the way foam is carried, and how much it boils in place as well: some wherever the water barely moves)
		vec2 foamFlow = livingFlow;
		float foamChurn = 0.5 * (1.0 - smoothstep(0.05, 0.3, length(livingFlow)));
		// Where a fall lands: rings spreading from it, the water there churned, and pushed outwards from it
		if ((vLiving & LIVING_IMPACTS) != 0u && livingImpact > 0.01) {
			vec2 toward = livingImpactGradient(livingPlaceAcross, livingPlaceDown, livingImpactAcross, livingImpactDown);
			slope += livingRings(livingImpact, toward, uTime.x, length(vPosition)) * uTime.y;
			// churned close in, and its eddies stirred
			slope += livingChurn(place, uTime.x, length(vPosition)) * (livingImpact * livingImpact * uTime.y);
			energy = max(energy, min(1.0, 1.25 * livingImpact));
			// pushed outwards, mostly close in (more, further out, drew the ripples out into a smear)
			float steep = length(toward);
			if (steep > 1.0e-4) {
				flow -= toward / steep * (0.3 * livingImpact * livingImpact);
				// foam is thrown out from the landing harder, all the way out, as the water spreads from it
				foamFlow -= toward / steep * (0.6 * livingImpact);
			}
			flow /= max(length(flow), 1.0);
			foamFlow /= max(length(foamFlow), 1.0);
			foamChurn = max(foamChurn, livingImpact);
		}
		slope += livingLean(place, flow, energy, uTime.x, length(vPosition), still, still ? waterWind(place, uTime.x) : 1.0) * uTime.y;
		normal = normalize(vec3(-slope.x, 1.0, -slope.y));
		if ((vLiving & LIVING_HIGHLIGHTS) != 0u)
			material.x = clamp(material.x * livingSheen(place, flow, energy, uTime.x), 0.03, 0.9);
		if ((vLiving & LIVING_FOAM) != 0u)
			livingFoamCover = livingFoam(place, foamFlow, livingFoamHere, foamChurn, uTime.x, length(vPosition));
	}
	if (fluid && (vLiving & (LIVING_FALLS | LIVING_FALLING)) == (LIVING_FALLS | LIVING_FALLING) && abs(vNormal.y) < 0.5 && uTime.y > 0.0) {
		float streak;
		normal = livingFall(vNormal, livingAt, uTime.x, streak);
		// rough where there is air in the water and smoother between, so its highlights run down it in streaks; and a
		// little paler where there is most air, so a fall is not clear blue glass
		material.x = mix(0.36, 0.78, streak);
		// (a fall's side carries its feed where a level surface carries how stirred it is: ShoreDistance)
		livingFeed = livingEnergy;
		// a heavy fall has more air in it, and is paler for it, in broader streaks, than a trickle (which is as it was)
		color.rgb = mix(color.rgb, vec3(dot(color.rgb, vec3(0.30, 0.59, 0.11))) * 1.25 + 0.08, livingAired(livingFeed) * smoothstep(mix(0.55, 0.25, livingFeed), 0.9, streak));
	}
	// Ripples spreading from where things have touched the water (Ripple Simulation), laid over the surface as it now is,
	// and the foam splashes leave (Entity Splashes); nothing where the field says there is no water at this height, as
	// everywhere while the setting is off
	if (fluid && vNormal.y > 0.9 && uTime.y > 0.0) {
		vec3 ripple = livingRipple(livingAt);
		if (ripple != vec3(0.0)) {
			normal = normalize(vec3(normal.x / max(normal.y, 0.2) - ripple.x, 1.0, normal.z / max(normal.y, 0.2) - ripple.y));
			if (ripple.z > 0.02)
				livingFoamCover = max(livingFoamCover, livingFoam(waterPlace(livingAt), vec2(0.0), ripple.z, 1.0, uTime.x, length(vPosition)));
		}
	}
#endif
#ifdef WATERFALL_FOAM
	// Waterfall Foam (lib/waterfall_foam.glsl), on a level water surface: which texels of it are foam (x), and which of
	// those the heart of a piece (y); nothing where its field says there is none, as everywhere while the setting is off.
	// Where its field has foam it is the only foam: living water's soft foam is not drawn under it (the owner's choice,
	// 2026-12-07; the pass is built with living water whenever it is built with this, TerrainRenderer.withLivingWater).
	// (On any top of water, however it slopes: flowing water beside where a fall lands on the ground runs down from the
	// fall's full height to its own within a block, steeper than living water's parts take for level. The owner,
	// 2026-12-07: "It doesn't work when water falls onto land".)
	vec2 fallFoam = vec2(0.0);
	// (not for the water's surface seen from below by a viewer under water, which is drawn as its skin alone: skinOnly)
	if (fluid && vNormal.y > 0.5 && uTime.y > 0.0 && !(lookSubmerged() && !(dot(vNormal, normalize(-vPosition)) > 0.0))) {
		vec3 foamField = fallFoamField(vPosition);
		if (foamField.x > 0.0) {
			fallFoam = fallFoamPieces(vPosition, foamField.x, foamField.yz, uTime.x);
			livingFoamCover *= 1.0 - smoothstep(0.0, 0.03, foamField.x);
		}
	}
#endif
	// seen from behind (the underside of a water surface from below), the surface faces the viewer
	vec3 toCamera = normalize(-vPosition);
	vec3 faceNormal = dot(vNormal, toCamera) < 0.0 ? -vNormal : vNormal;
	if (dot(normal, toCamera) < 0.0)
		normal = reflect(normal, toCamera) * -1.0;
	// The water's surface seen from below by a viewer under water is its skin alone, made from the way the surface leans
	// and the line of sight and nothing else. It is drawn here, as soon as those are known: the light on the surface, what
	// it mirrors and its foam were all worked out for it before, further down, and then left unused.
	bool skinOnly = fluid && lookSubmerged() && !(dot(vNormal, toCamera) > 0.0);
	if (skinOnly) {
		// The water's surface from below. Light from the air comes in only within a cone about the straight-up: outside
		// it the surface is a mirror of the water under it (the light cannot get out, so none gets in). So overhead
		// there is a round window on the sky, its edge wandering with the waves, and beyond it the surface is the
		// colour of the deeper water, darker. Through the window is whatever has been drawn above the water (the sky,
		// ice lying on the water, the land), a little green from the water's skin. (It was drawn as a surface in air
		// is, mirroring the sky at full strength edge-on: the owner's picture of it was a white disc with a white
		// ring round it.)
		vec3 sight = -toCamera;
		float bent = 1.0 - 1.33 * 1.33 * (1.0 - dot(sight, -normal) * dot(sight, -normal));
		float window = smoothstep(0.0, 0.16, bent);
		vec3 below = lookWaterBody(uLook.z + 9.0) * 1.15;
		// By day the window is veiled by the water's own light and reads as its skin. By night there is next to none of
		// that light, and the window was the sky itself, every star sharp, in a black surround: the owner, looking
		// straight up from under water at night, saw "a hole in the surface", and asked for it to be "real dark", with
		// "no hole, just a faint glimmer of the moon". So as the light goes the window closes, and in the dark the
		// surface is the dark water's colour all over, but for the moon: where the line of sight, bent as it leaves the
		// water, points at the moon, a soft light on the skin, broken up by the waves, and the fuller the moon the more.
		float dark = 1.0 - smoothstep(LOOK_WATER_NIGHT, 0.30, lookWaterLight());
		vec3 skin = mix(below, vec3(0.50, 0.80, 0.80) * lookWaterLight(), window);
		if (dark > 0.0) {
			vec3 out_ = refract(sight, normal, 1.33);
			float towards = max(dot(out_, uSunDirection.xyz), 0.0), full = 0.25 + 0.75 * abs(1.0 - uSkyMore.x / 4.0);
			skin += vec3(0.55, 0.64, 0.80) * (0.050 * pow(towards, 400.0) + 0.012 * pow(towards, 40.0)) * full * dark * window;
		}
		fragColor = vec4(lookWater(skin, vPosition) + screenGrain(), 1.0 - mix(0.86, 0.0, dark) * window);
		return;
	}
#ifdef LIVING_WATER
	if ((vLiving & LIVING_REFRACTION) != 0u)
		livingBefore = normal;
	else if (dot(livingBefore, toCamera) < 0.0)
		livingBefore = reflect(livingBefore, toCamera) * -1.0;
#endif

	vec4 lightData = vec4(vLight, glow, smoothstep(0.0, 0.08, dot(faceNormal, uSunDirection.xyz)));
	// With rays, the nearest see-through surface at each pixel was given a ray of its own towards the sun (the late
	// rays), read here in place of the shadow maps, with the colour any stained glass on its way gave the light. A
	// surface behind that one (water seen through glass) reads the maps, which with rays are the sun's maps traced by
	// rays (the renderer binds them in the drawn maps' place).
	bool nearestSeeThrough = false;
#ifdef GL41
	// (no rays on OpenGL 4.1, and so no late rays to read: lib/lighting.glsl, tracedSun)
#else
	if (uDepthScale.w > 0.5) {
		ivec2 pixel = ivec2(gl_FragCoord.xy);
		vec2 place = gl_FragCoord.xy / vec2(textureSize(uSeeThrough, 0));
		float ahead = distanceAhead(place, gl_FragCoord.z);
		nearestSeeThrough = abs(distanceAhead(place, texelFetch(uSeeThrough, pixel, 0).r) - ahead) < 0.002 + 0.0005 * ahead;
		if (nearestSeeThrough) {
			vec3 tint;
			float arrives = lateSun(uLateRays, pixel, 2.0, tint);
			if (arrives >= 0.0) {
				tracedSun = arrives;
				tracedSunTint = tint;
			}
		}
	}
#endif
	vec3 shine;
	reflectSurroundings = false;
	// (water's colour is turned by its depth further down; everything else by the look, as solid terrain is)
	if (!fluid)
		color.rgb = lookSurface(color.rgb);
	vec3 scattered = surfaceLight(toLinear(color.rgb), normal, faceNormal, material, lightData, vPosition, shine);

	// The sky, mirrored: little of it straight on, nearly all of it edge-on, less from a rough surface, and none where
	// the sky cannot be seen from. What is mirrored is a stand-in for the surroundings (lib/lighting.glsl, surroundings).
	bool metal;
	vec3 f0 = reflectance(material.y, toLinear(color.rgb), metal);
	float smoothness = 1.0 - material.x;
	vec3 mirrored = f0 + (1.0 - f0) * pow(1.0 - max(dot(normal, toCamera), 0.0), 5.0);
	mirrored *= smoothness * smoothness;
	float skySeen = smoothstep(0.3, 1.0, vLight.y * 255.0 / 240.0);
	// what the screen shows of the world where the mirrored line of sight meets it, and the stand-in where it shows nothing
	// (not looked for where the surface mirrors too little for it to show: water seen from above, mostly)
	// Still water mirrors what a ray found, where rays were sent (trace/mirror.comp sends one from every pixel of its
	// surface, as if the water lay flat): the ripples move the picture about, more the nearer the water. Asked first, so
	// the screen is searched only where the ray has no answer (review SH4: the search was made and then thrown away).
	vec4 seen = vec4(0.0);
	bool rayFound = false;
#ifdef GL41
	// (nor mirrored rays)
#else
	if (uEntityShadow.z > 0.5 && fluid && vNormal.y > 0.9) {
		ivec2 size = textureSize(uSceneDepth, 0);
		vec2 moved = gl_FragCoord.xy + normal.xz * (float(size.y) * 0.35 / max(length(vPosition), 2.0));
		vec4 traced = texelFetch(uTracedMirror, clamp(ivec2(moved), ivec2(0), size - 1), 0);
		if (traced.a > 0.5 && traced.a < 1.5) {
			seen = vec4(traced.rgb, 1.0);
			rayFound = true;
		}
	} else if (!fluid && nearestSeeThrough) {
		// A smooth see-through surface other than water (stained glass, ice) mirrors what its own ray found, where it was
		// given one: the nearest such surface at each pixel, with the late rays (trace/seethrough.frag, lib/late_rays.glsl),
		// read at its own pixel. A surface behind it (glass seen through glass) was given none, and searches the screen.
		vec3 traced;
		if (lateMirror(uLateRays, ivec2(gl_FragCoord.xy), traced)) {
			seen = vec4(traced, 1.0);
			rayFound = true;
		}
	}
#endif
	if (!rayFound && max(max(mirrored.r, mirrored.g), mirrored.b) > 0.05)
		seen = sceneReflection(vPosition, normal, toCamera, material.x);
	if (fluid)
		shine *= lookMoonGlint();
	// (the stand-in only where what was seen does not cover it wholly: with seen.a 1 it is multiplied by nought)
	vec3 around = seen.a < 1.0 ? surroundings(reflect(-toCamera, normal), material.x, skySeen) : vec3(0.0);
	vec3 reflected = shine + mix(around, seen.rgb, seen.a) * mirrored;

	// What is mirrored covers what is behind the surface, however clear the surface is: so the surface is made as
	// opaque as its own colour and its mirroring together make it, and its colour is set so the mix comes out right
	// (lib/reflection.glsl, overMirrored).
	float strength = mirrorStrength(mirrored, skySeen, shine), alpha;
	vec3 picture = overMirrored(scattered, color.a, reflected, strength, alpha);
	// Water is looked through, and bends what is seen through it. The line of sight is bent on entering the water by the
	// way the surface leans at that very point (Snell's law, water being a third denser to light than air), and goes on
	// through the water to whatever is below. So each wave is a lens: what lies under it is seen a little out of place,
	// more the deeper the water under it and the more the wave leans, and a great deal more at a glancing angle than
	// straight down. Nothing is moved that the surface's own shape does not move.
	if (fluid && dot(vNormal, toCamera) > 0.0) {
		vec2 screen = gl_FragCoord.xy / vec2(textureSize(uBehind, 0));
		float surfaceAhead = (uViewProjection * vec4(vPosition, 1.0)).w;
		// how much water the line of sight goes through before it meets the bottom
		float water = clamp(terrainDistance(screen) - surfaceAhead, 0.0, 10.0);
		vec3 sight = -toCamera;
		// where a flat surface would send the line, and where this wave sends it: the difference is what the wave does
#ifdef LIVING_WATER
		// (bent by the flow's lean only with Flow in Refraction on, and then a little more where the water runs fast)
		float livingBend = (vLiving & LIVING_REFRACTION) != 0u ? (1.0 + 0.8 * length(vFlow)) * (1.0 + 1.5 * vImpact) : 1.0;
		vec3 bent = refract(sight, livingBefore, 0.75), flat_ = refract(sight, faceNormal, 0.75);
		vec4 moved = uViewProjection * vec4(vPosition + sight * water + (bent - flat_) * water * livingBend, 1.0);
#else
		vec3 bent = refract(sight, normal, 0.75), flat_ = refract(sight, faceNormal, 0.75);
		vec4 moved = uViewProjection * vec4(vPosition + sight * water + (bent - flat_) * water, 1.0);
#endif
		vec2 seenAt = moved.xy / max(moved.w, 1.0e-4) * 0.5 + 0.5;
		// what is found there must be under the water: a wave must not pull something in front of the water into it
		if (seenAt.x < 0.0 || seenAt.x > 1.0 || seenAt.y < 0.0 || seenAt.y > 1.0 || terrainDistance(seenAt) < surfaceAhead)
			seenAt = screen;
		vec3 through = textureLod(uBehind, seenAt, 0.0).rgb;
		// how much water lies between the surface and what is seen through it
		float column = clamp(terrainDistance(seenAt) - surfaceAhead, 0.0, 40.0);
#ifdef LIVING_WATER
		// a fall's sheet is as thick as the water feeding it makes it, not as deep as the way to whatever is behind it
		if (livingFeed >= 0.0)
			column = livingSheet(livingFeed);
#endif

		// Sunlight comes down through the same waves, and each wave gathers it or spreads it: bright wandering lines on
		// the bottom of shallow water, where the surface's lean changes over. Fainter with depth, and only where the sun
		// reaches the water.
		// (Not worked out where they could not show: under more than a few blocks of water they are a hundredth of what
		// little the water lets through, and their fourteen trains of ripples were paid for by every pixel of a deep lake.)
		float showing = exp(-column * 0.35) * smoothstep(0.0, 0.3, column);
		if (showing > 0.02) {
			vec2 bottom = waterPlace(vPosition + sight * column) + uSunDirection.xz * column * 0.4;
#ifdef WATER_TEXELS
			// (the light gathered on the bed, in the bed's texels)
			bottom = mix(bottom, (floor(bottom * 16.0) + 0.5) / 16.0, waterTexelShown);
#endif
#ifdef LIVING_WATER
			// (carried with the flow, where the flow's motion is on)
			float gathered;
			if ((vLiving & LIVING_FLOW) != 0u)
				gathered = livingGathered(bottom, vFlow, uTime.x);
			else {
				vec2 lean = waterRipples(bottom * 1.7, uTime.x) + waterRipples(bottom.yx * 1.1 + 40.0, uTime.x);
				gathered = 1.0 - smoothstep(0.0, 0.022, abs(lean.x - lean.y));
			}
#else
			vec2 lean = waterRipples(bottom * 1.7, uTime.x) + waterRipples(bottom.yx * 1.1 + 40.0, uTime.x);
			float gathered = 1.0 - smoothstep(0.0, 0.022, abs(lean.x - lean.y));
#endif
			float sunOnWater = clamp(max(uSunColor.r, max(uSunColor.g, uSunColor.b)), 0.0, 1.0) * skySeen * cloudShadow(vPosition);
			through *= 1.0 + 0.45 * gathered * sunOnWater * showing;
		}

		// Water takes light out of what is seen through it, red first, then green, and blue last: so the bottom keeps
		// its colours in a hand's depth of water, turns blue-green in a few blocks, and is gone in a dozen. That is what
		// lets depth be judged by eye.
		through *= exp(-column * WATER_ABSORPTION);
		// Towards where the game's chunks end and far terrain's water takes over, near water goes over into what far
		// water is (terrain/resolve.frag, farWater): water that is not looked through, with a bed of a usual colour and
		// a depth known only roughly. So the two are the same water where they meet, and what differs between them
		// comes in gradually over the last stretch of near water, not at a line along the chunks' edges. (The owner, of
		// the join once its colour matched: "almost, I think a bit of blending on the join and you're there".)
		float handover = uFar.y > 0.0 ? smoothstep(0.45 * uFar.x, 0.8 * uFar.x, length(vPosition)) : 0.0;
		if (handover > 0.0) {
			float rough = mix(column, clamp(column, 1.0, 8.0), handover);
			// (the usual bed is lit by what light there is and graded by night, exactly as terrain/resolve.frag has it)
			float lit = dot(scattered, LOOK_LUMA) / max(dot(toLinear(color.rgb), LOOK_LUMA), 1.0e-3);
			through = mix(through, waterUsualBed(rough, lit, length(vPosition)), handover);
			column = rough;
		}
		// and it scatters a little light of its own back, which is the colour of deep water
		float deep = 1.0 - (1.0 - alpha) * exp(-column * WATER_DEEPENING);
		// The water's own colour goes with its depth: over the shallows it is pale and green-blue, over deep water dark
		// and heavy. (Its mirroring is left as it is: that is the sky's colour, not the water's.)
		float heavy = mix(smoothstep(1.5, 22.0, column), 1.0, handover);
#ifdef LIVING_WATER
		// (a fall's sheet, however thick, is water full of air and light: the shallows' colour, never deep water's)
		if (livingFeed >= 0.0)
			heavy = 0.0;
#endif
		picture = lookNight(lookNightWater(picture), length(vPosition));
		vec3 body = picture * mix(lookWaterShallow(), lookWaterDeep(), heavy);
		vec3 seen = mix(through, lookFog(mix(body, picture, strength), vPosition, fromCamera), deep);
#ifdef LIVING_WATER
		// Foam lies on the water, lit as the surface is (its light, taken out of the water's own colour) and seen over
		// whatever is under it.
		if (livingFoamCover > 0.0) {
			float lit = dot(scattered, LOOK_LUMA) / max(dot(toLinear(color.rgb), LOOK_LUMA), 1.0e-3);
			vec3 foamLit = toLinear(LIVING_FOAM_COLOUR) * lit;
			seen = mix(seen, lookFog(lookNight(foamLit, length(vPosition)), vPosition, fromCamera), livingFoamCover);
		}
#endif
#ifdef WATERFALL_FOAM
		// and waterfalls' foam over that, lit the same way: each texel wholly foam or not at all
		if (fallFoam.x > 0.0) {
			float lit = dot(scattered, LOOK_LUMA) / max(dot(toLinear(color.rgb), LOOK_LUMA), 1.0e-3);
			vec3 foamLit = toLinear(mix(FALL_FOAM_EDGE, FALL_FOAM_WHITE, fallFoam.y)) * lit;
			seen = mix(seen, lookFog(lookNight(foamLit, length(vPosition)), vPosition, fromCamera), mix(FALL_FOAM_HIDES.x, FALL_FOAM_HIDES.y, fallFoam.y));
		}
#endif
		// (with the screen's grain: lib/screen_grain.glsl)
		fragColor = vec4(seen + screenGrain(), 1.0);
		return;
	}
	if (lookSubmerged()) {
		// (the water's own surface from below never comes this far: it was drawn as its skin above, skinOnly)
		// Ice and the like seen from below, lying on the water: thick, and the light that comes through it blue-white.
		if (vNormal.y < -0.5) {
			picture = mix(picture, vec3(0.56, 0.78, 0.93) * lookWaterLight(), 0.4);
			alpha = max(alpha, 0.82);
		}
	}
	fragColor = vec4(lookFog(lookNight(picture, length(vPosition)), vPosition, fromCamera) + screenGrain(), alpha);
	oGlow = vec4(glow, 0.0, 0.0, alpha);
}
#ifdef SCENE_FLOAT
#undef main
// Built for the float scene (review SH15; TerrainRenderer.SCENE_FLOAT): the colour is held to the range the game's
// eight-bit frame held it to, so that it is laid over the picture as it was (the glow beside it is in eight bits still).
// Where the float scene holds light (SCENE_LIGHT; stage 2), what is drawn into it is the light the colour stands for
// (lib/screen_fit.glsl): water, drawn whole, is then as it was, and glass and ice are blended over the picture in light.
// With SCENE_GLASS_FINISHED as well (TerrainRenderer.SCENE_LIGHT_GLASS off) the pass draws into the float scene fitted to
// the screen, in finished colour, as stage 1's does.
#ifdef SCENE_LIGHT
#include "lib/screen_fit.glsl"
#endif
void main() {
	forwardMain();
	fragColor = clamp(fragColor, 0.0, 1.0);
#ifdef SCENE_LIGHT
#ifndef SCENE_GLASS_FINISHED
	// (with the light above what the screen can show of the light the surface and its mirroring stood for: lib/screen_fit.glsl)
	fragColor.rgb = sceneLight(fragColor.rgb, sceneCore);
#endif
#endif
}
#endif
