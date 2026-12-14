// What every terrain draw of a frame shares. Written by TerrainRenderer; the two must be changed together.
layout(std140, binding = 0) uniform TerrainFrame {
	// from camera-relative world position to clip space
	mat4 uViewProjection;
	// and back
	mat4 uInverseViewProjection;
	vec4 uFogColor;
	// x: where fog starts, y: where it is complete, z: 0 for distance in all directions and 1 for the game's
	// cylinder shape, w: 1 in dimensions that light every face alike (the Nether)
	vec4 uFogParams;
	// x: which G-buffer layer to show in place of the finished picture (0 for the picture), y: 1 when solid terrain
	// is lit by the engine (sun, materials, parallax) and 0 when it is shaded exactly as the game shades it
	// z: how deep textures' relief is drawn (1 for the standard depth, 0 for none), w: 1 when relief shades itself
	vec4 uDebug;
	// the camera's position: the block it is in, and where it is within that block. Kept apart so that positions far
	// from the world's origin lose no precision. (uCameraBlock.w: 1 when the passes that write the picture add the
	// screen's grain, lib/screen_grain.glsl)
	ivec4 uCameraBlock;
	// (uCameraFraction.w: 1 when the engine's still patterns of grain move from frame to frame while a temporal filter is
	// on, lib/pixel_number.glsl)
	vec4 uCameraFraction;
	// the six planes of the view; a point is inside when dot(plane.xyz, point) + plane.w is not negative
	vec4 uFrustum[6];
	// x: section slots in use, y: mesh buffers allowed for, z: most commands one of the culling shader's lists holds,
	// w: which pass of culling is running (2 and 3 choose for the two shadow maps), or which mip level the depth pyramid is being
	// built from
	ivec4 uCull;
	// xy: size of the depth pyramid's largest level, z: how many levels it has, w: 1 while the player's hand is being
	// relit (foreign/copy.frag); the block and sky light where the player stands, 0 to 240, are then in the fourth
	// components of uSunDirection and uSunColor
	vec4 uPyramid;
	// xyz: the direction towards the sun, or towards the moon when the sun is down
	vec4 uSunDirection;
	// rgb: that light's colour times its strength; zero where there is no sky
	vec4 uSunColor;
	// from camera-relative world position to each shadow map, the world as the sun sees it: first the sharp map near the
	// camera, then the wide one
	mat4 uShadowViewProjection[2];
	// x: the shadow maps' size in texels, y: how far from the camera the wide one reaches, in blocks, z: 1 when this
	// frame has shadow maps, w: how far the near one reaches
	vec4 uShadow;
	// x: the game's own time in seconds, starting again every 180 (effects timed by it must repeat in 180 seconds),
	// y: how strongly water ripples (0 for still water), z: the exposure, w: the share of sky light kept as fill (see
	// lib/lighting.glsl)
	vec4 uTime;
	// rgb: the colour of the sky overhead, as the game has it (uFogColor is the colour at the horizon); w: which build of
	// the normal and specular atlases is bound, as quads' records name it (lib/terrain_vertex.glsl, terrainAtlasFill)
	vec4 uSkyColor;
	// x: how many light sources follow (TerrainRenderer.MAX_LIGHTS at most), y: how near a light's shadow pictures
	// begin, in blocks, zw: the size in texels of the texture those pictures are kept in
	vec4 uLightInfo;
	// xyz: where each light source is, relative to the camera, w: how far its light reaches, in blocks
	vec4 uLightPlace[64];
	// rgb: its colour relative to plain torchlight, w: 0 for a light-giving block, 1 for a light the game's light levels
	// know nothing of (one the player carries), 2 and up for a light-giving block with shadow pictures, in place w - 2;
	// marks ride in the whole part of blue in steps of 8 (integration.terrain.McTerrainSource), and a light from outside
	// the engine (terrain.AddedLights) has marks of 128 and up and its colour as linear light, with w as a block's
	vec4 uLightColor[64];
	// from camera-relative world position to the picture being drawn of one light's shadows (terrain/shadow.vert)
	mat4 uLightFace;
	// from last frame's camera-relative world position to last frame's clip space
	mat4 uPreviousViewProjection;
	// xyz: how far the camera has moved since last frame (added to a position relative to this frame's camera, it gives
	// the position relative to last frame's), w: 1 when reflections of the screen are on and there is a last frame
	vec4 uReflection;
	// The lamps (docs/phases/14): x: the game's block light where the eye is, 0 to 15, or -1 when it is not known, y: its
	// sky light there likewise (both for the light lamps give the air, sky/volumetric.frag), z: 1 when the lamps' traced
	// shadows steadied over time (trace/lamps.comp) are bound this frame for the lighting pass, 2 when those lamps light
	// no pixel of the screen and no pixel has a steadied share (nothing is bound, nothing is to be read), w: 1 when that
	// pass's picture of last frame is there for it to build on. (It and the three after it are the room the entity shadow map's
	// view had, which went with that map in docs/phases/13.)
	vec4 uLamps;
	// Where on the screen the picture may be bent this frame (terrain.Bending, terrain/resolve.frag): x0, y0, x1, y1 in the
	// G-buffer's pixels, inclusive, empty when x0 is past x1; the heat over lava's region, then the portals'. Outside its
	// region a pixel's taps can find nothing that bends it, and are not taken.
	vec4 uBendHeat;
	vec4 uBendPortal;
	// How many of the frame's rays were sent (gfx.vk.TracedSun's setRayShares, docs/phases/15-cost-of-the-frames-rays.md):
	// x: 2 when each pixel's rays asked about half the lamps this frame, 1 when they asked about all of them, y: which half,
	// a pixel in column c having asked about lamp i where c + i + y is even (0 or 1). (This was a member kept unused, so
	// that those after it keep their places.) z: how opaque the game's water texture is on average, 0 to 1, for far water
	// (terrain/resolve.frag), 0 for the constant it had.
	vec4 uRayShares;
	// x: 1 when far terrain was in this frame's rays (docs/phases/14-far-terrain-in-the-ray-scene.md), so that far terrain's
	// pixels too read the traced answer (it once said whether there was an entity shadow map), y: 1 when the sun's shadows
	// on solid terrain have been traced this frame (terrain/resolve.frag reads them), z: 1 when mirrored rays have been
	// traced this frame (uTracedMirror; 2 when each was sent along a line its surface's roughness spreads over, for DLSS Ray
	// Reconstruction to average: trace/mirror.comp as built for it), w: 1 when bounced light has been traced and gathered this frame (uTracedBounce)
	vec4 uEntityShadow;
	// for turning a depth as stored (0 to 1) into a distance in front of the camera: y / (depth * 2 - 1 + x), which is
	// the game's own projection undone (its third column's third and fourth numbers)
	// z: how strong the light in the air is (sky/volumetric.frag), 0 for none, w: 1 when the tracer's late rays have
	// answers this frame for what was drawn over the terrain and the nearest water and glass (lib/late_rays.glsl)
	vec4 uDepthScale;
	// xyz: where the corner of the grid the light sources are sorted into is, relative to the camera, w: 1 when there is
	// such a grid this frame (lib/lighting.glsl, directBlockLight)
	vec4 uLightGrid;
	// xyz: the direction towards the sun, wherever it is, above the horizon or below (uSunDirection is towards whichever
	// of sun and moon is up), w: how far the stars are out, as the game has it (0 by day to a half at night)
	vec4 uSky;
	// x: the moon's phase, 0 (full) to 7, y: 1 when the engine draws the sky (lib/sky.glsl), z: how strong the northern
	// lights are tonight, 0 for none, w: an eclipse: 0 for none, 1 to 2 for one of the sun (1 as the moon first touches it,
	// 1.5 with the sun covered, 2 as the moon leaves), 3 to 4 likewise for one of the moon
	vec4 uSkyMore;
	// x: how far above the camera the underside of the clouds is, in blocks (below zero when the camera is above it),
	// y: how far the clouds have drifted east, in blocks, z: 1 when the engine draws clouds (2 when their shadows' edges
	// are softened over a width in blocks: TerrainRenderer.SOFT_CLOUD_SHADOWS), w: how much of the sky is cloud, 0 to 1
	// (lib/clouds.glsl)
	vec4 uClouds;
	// the far shadow map (far/render/FarTerrainRenderer.updateShadow): x: 1 when there is one to read this frame, y: one
	// texel of it as a share of its width, z: how many blocks of ground one texel covers, w: how strong bloom is (0 for
	// none; bloom/composite.frag)
	vec4 uShadowFar;
	// far terrain (far/terrain.frag): x: nearer the camera than this many blocks, chunks the game's own terrain is drawn
	// for are left out, y: how far out far terrain reaches, in blocks (0 when there is none), z: where it begins to thin
	// out into the sky, w: the width of the band in which two levels of detail are both drawn, as a share of the
	// distance it begins at
	vec4 uFar;
	// from camera-relative world position to the far shadow map being read, and to the one being drawn
	mat4 uShadowFarMatrix;
	mat4 uShadowFarBuilding;
	// The sky's sums that are the same for every pixel of a frame, worked out once (terrain.SkyModel.frameTerms), for
	// lib/sky.glsl's skyScatter. For the sun: rgb: how much of its light is left when it reaches the air overhead, times
	// the twilight fade, w: that fade (0 when the sun gives the sky nothing)
	vec4 uSkySunIn;
	// rgb: its light scattered twice, likewise faded, w: how much more the haze scatters for the weather (1 in dry air)
	vec4 uSkySunAgain;
	// the same two for the moon
	vec4 uSkyMoonIn;
	vec4 uSkyMoonAgain;
	// rgb: the colour of the air straight overhead (skyAtmosphere of straight up)
	vec4 uSkyOverhead;
	// x: how much of the look there is (lib/look.glsl), 0 for the neutral picture to 1, y: 1 while the camera is under
	// water, z: how far below the water's surface the camera then is, in blocks, w: 1 when that surface has something
	// lying on it (ice)
	vec4 uLook;
	// xy: the sub-pixel shift this frame's projection carries (docs/architecture/13-upscaling-and-frame-generation.md,
	// stage U1), across and up, in clip space for each unit of w; uViewProjection includes it, and taking uJitter.xy * w
	// off a point's clip position takes it out again. z: which phase of the shift's sequence this frame is, w: how many
	// phases it has. All 0 while the world is not shifted.
	vec4 uJitter;
	// from last frame's camera-relative world position to last frame's clip space, without last frame's jitter: the main
	// view of the frame before, for motion vectors (stage U2; upscale/motion.frag)
	mat4 uMotionPrevious;
	// xyz: how far the camera has moved since that frame (added to a position relative to this frame's camera, it gives
	// the position relative to that frame's), w: 1 when there was such a frame, 0 when the chain was broken (the first
	// frame, or a frame in which the world was not drawn)
	vec4 uMotionFrame;
	// The far lamps (docs/phases/16-far-lamps.md, terrain.FarLamps): every light within the setting Lamp Distance that has
	// no place among the lights above, lit without rays (lib/lighting.glsl, farLampsLight). x: 0 when there are none this
	// frame (the setting at 48 blocks, Light Sources off, or the dev remote's prop aetheris.farLampsOff), 1 when there are,
	// 2 when their light is to be shown in a false colour (prop aetheris.farLampsShown); y: how far a light may be from
	// where the lights were chosen, less its reach, to be one of the lights above (TerrainRenderer.LIGHT_RANGE); z: where
	// more lights in view were in range than there are places, how far off the nearest of them left without a place was,
	// else a great distance; w: how far from the camera a far lamp is lit, its light fading over the last 16 blocks
	vec4 uFarLamps;
	// xyz: where the far lamps' grid's corner is, relative to the camera; w: where its cells begin, in texels of uFarGridMap
	vec4 uFarGrid;
	// xyz: how many bricks of 16 blocks the grid has each way, nought each way while it has none; w: where its lists begin
	vec4 uFarShape;
	// xyz: where the lights above were chosen, relative to the camera; w: how far from there every light that can reach a
	// place is one of the lights above, so that no far lamp lights it
	vec4 uFarGather;
	// For each light above that is from outside the engine (terrain.AddedLights), the light level of the light-giving block
	// it stands at (0 for none), four to a vector: the far rule takes what stops its light from the game's light level as
	// that block's (lib/lighting.glsl)
	vec4 uLightPair[16];
	// For each light above, how far it is still handed over for having only just been given its place (terrain.FarLamps):
	// 1 when it is new among them, falling to nought over half a second, four to a vector
	vec4 uLightFade[16];
	// Numbers that are the same for every pixel of a frame, worked out once on the CPU from the numbers above by the sums
	// the shaders did at every pixel (terrain.FrameTerms, terrain.SkyModel.throughAir; review SH6). Each is written beside
	// the sums it replaces. x: lib/look.glsl's lookDay, y: lookDark, z: lookTwilight, w: lookSky
	vec4 uLookTerms;
	// rgb: the sun's light as the air leaves it, as its disc is coloured (lib/sky.glsl, skyLight); and the moon's at half
	// the depth of air, as its face is
	vec4 uSunThroughAir;
	vec4 uMoonThroughAir;
	// rgb: the sun's and the moon's light together as they reach the clouds (sky/clouds.frag)
	vec4 uCloudLight;
	// xy: the cosine and sine of the clock's turn round the circle the haze drifts on (sky/volumetric.frag, hazeAt)
	vec4 uHazeDrift;
	// xy: the view's own scale across and up, the lengths of the first three numbers of uViewProjection's first two rows
	// (sky/volumetric.frag)
	vec4 uViewScale;
	// rgb: the hue of the light in the air, the sun's colour at its brightest part's strength of 1, for the screen
	// (sky/volumetric.frag)
	vec4 uShaftColour;
	// rgb: lib/lighting.glsl's stand-in for the surroundings: the horizon and the sky overhead as the game colours them, and
	// open ground, each at the sky's brightness
	vec4 uSurroundHorizon;
	vec4 uSurroundOverhead;
	vec4 uSurroundGround;
	// Each light above taken apart from its colour and marks once a frame on the CPU (terrain.LampRecords; review SH9 and
	// LMP14), by the rules lib/lamp_marks.glsl and lib/lamps.glsl's lampAt have, for lib/lighting.glsl's directBlockLight
	// and lampHandOver below. uLampHue: rgb: a light-giving block's colour with its marks taken out and this frame's
	// wavering in it; an added light's own colour, its marks taken out; a carried light's colour as it is. w: a block's
	// wavering (1 for one that does not waver), an added light's spread in radians (0 for one that shines all round).
	vec4 uLampHue[64];
	// xyz: the way a block with its lens on one side throws its light, or the way an added light shines (nought for one
	// all round); w: how far the light is handed over to the far rule (lampHandOver)
	vec4 uLampWay[64];
	// rgb: a block's colour made strong (lib/lamps.glsl's lampOwnColour); w: what it is, LAMP_RECORD_* added together
	vec4 uLampOwn[64];
	// The boxes of the creatures, boats and things lying about that the relighting of what others drew (foreign/light.frag)
	// is to treat apart, nearest the camera first (integration.EntityLightBoxes): x how many there are.
	vec4 uEntityBoxCount;
	// Two to a box, relative to the camera: [2i] xyz its lowest corner, w what it is (ENTITY_BOX_*, added together);
	// [2i+1] xyz its highest corner, w the game's light levels the thing is drawn in, block light times 16 and sky light
	// added (with ENTITY_BOX_OWN_LIGHT).
	vec4 uEntityBoxes[64];
#ifdef NETHER
	// The Nether's atmosphere (terrain.NetherAtmosphere, lib/nether.glsl), read only by the passes' Nether variants, which
	// are drawn only in the Nether while the setting Nether Atmosphere is on. x: 1 while its look is drawn; y: how much of
	// its darkness there is (1, less as Night Vision takes it back); z: 1 when the heat volume holds something to read; w: how
	// many of uNetherFalls there are
	vec4 uNether;
	// The heat volume's window (terrain.HeatVolume): xyz where its lowest corner is, in blocks from the camera's block; w: 1
	// to draw it over the terrain in false colour (-Daetheris.netherHeatShown)
	vec4 uNetherVolume;
	// The tall lava falls nearest the camera, as landmarks (integration.NetherFalls): xyz the middle of each one's foot, in
	// blocks from the camera's block; w its height. As many as uNether.w says.
	vec4 uNetherFalls[16];
#endif
#ifdef END_ATMOSPHERE
	// The End's atmosphere (terrain.EndAtmosphere, lib/end.glsl), read only by the passes' End variants, which are drawn only
	// in the End while the setting End Atmosphere is on. They are never built with the Nether's members, whose room they
	// declare here unread (END_AFTER_NETHER of them, given by EndAtmosphere.defines), so their own are where
	// terrain.FrameUniforms puts them, after the Nether's.
	vec4 uEndAfterNether[END_AFTER_NETHER];
	// x: 1 while its look is drawn; y: the storm's mood, 0 brooding (the dragon dead) to 1 at its wildest (the fight); z: how
	// far into the dragon fight it is, eased in and out over seconds; w: the game's Distortion Effects, 0 to 1
	vec4 uEnd;
	// xyz: the way from the camera to the storm's flash now, towards it; w: how strongly the flash lights the island and the
	// air, 0 between flashes, and always with the game's Hide Lightning Flashes on
	vec4 uEndFlash;
	// xyz: where the bolt of the flash is in the storm, in blocks from the camera's block; w: how brightly the bolt itself is
	// drawn in the storm, 0 to 1 (drawn with Hide Lightning Flashes on as well)
	vec4 uEndBolt;
	// x: how far the storm has turned about the island, in turns; y: the bolt's own number, 0 to 1, for its shape; z: 1 when
	// the flash's own light is given as the sun's, with its shadows, 0 when the End's sums add it without; w: unused
	vec4 uEndStorm;
#endif
};

// What a light is, as uLampOwn's fourth number says (terrain.LampRecords): one from outside the engine (and with it whether
// nothing is to stop its light, and whether something else draws it too), a Nether portal's, a block with its lens on one
// side.
const int LAMP_RECORD_ADDED = 1, LAMP_RECORD_SHADOWLESS = 2, LAMP_RECORD_ALSO_DRAWN = 4, LAMP_RECORD_PORTAL = 8, LAMP_RECORD_AIMED = 16;

// What a box of uEntityBoxes is (integration.EntityLightBoxes): a thing standing in the block of a light-giving block, which
// is not to be taken for the lamp; one whose own light levels are given, for the light where it is cannot be read from the
// terrain round about (a boat on deep water, over a dark lake bed).
const int ENTITY_BOX_IN_LAMP = 1, ENTITY_BOX_OWN_LIGHT = 2;

// How far light i of those above is handed over from the near rule (its rays, or its shadow pictures) to the far rule, 0 to
// 1 (lib/lighting.glsl, docs/phases/16-far-lamps.md). Nought well inside the lights chosen, and 1 a little before the edge
// past which a light, moving off, is no longer one of them, so that when it changes kind it is already lit as a far lamp
// is and nothing is seen to change. The edge is LIGHT_RANGE beyond its reach from where the lights were chosen, or, where
// there are more lights in reach than places, the distance of the nearest light that could take a place from one of them
// by the time they are chosen again, whichever is nearer; the camera goes up to two blocks (and a frame's step) before
// they are chosen again, which the last 3.5 blocks of the band allow for. The band is 10 blocks wide, or where the edge is
// near (a street of more lamps than places) four tenths of the edge's distance and no less than 6, so that as few of the
// lights near the camera as can be lose their rays to it. A light that has only just been given its place comes in lit as
// a far lamp and goes over to its rays over half a second (uLightFade).
// It is the same for every pixel, and is worked out once a frame on the CPU (terrain.LampRecords.handOver, with
// terrain.FarLamps' HAND_OVER_BAND, HAND_OVER_LEAST_BAND and HAND_OVER_SLACK: review SH9), as it was here:
//   nought while uFarLamps.x < 0.5, else with edge = min(uFarLamps.y + uLightPlace[i].w, uFarLamps.z) and
//   band = clamp(edge * 0.4, HAND_OVER_LEAST_BAND, HAND_OVER_BAND),
//   max(smoothstep(edge - band, edge - HAND_OVER_SLACK, length(uLightPlace[i].xyz)), uLightFade[i >> 2][i & 3])
float lampHandOver(int i) {
	return uLampWay[i].w;
}

// How far in front of the camera what was drawn at a place on the screen is (0 to 1 across and up), from its depth as
// stored. Exact for whatever the game has put into its projection: with view bobbing on, the game tilts and shifts the
// projection as the player walks, so the distance is not a matter of the depth alone but of where on the screen it is
// too. (It was first worked out from the depth with two numbers, uDepthScale's, which is right only for a plain
// projection: with bobbing it was out by a little that came and went with each step, and where water is thinnest, at
// its edges, the depth of water worked out from it flickered.) One row of the view undone, so it costs a dot product.
float distanceAhead(vec2 place, float depth) {
	vec4 at = vec4(vec3(place, depth) * 2.0 - 1.0, 1.0);
	return 1.0 / dot(vec4(uInverseViewProjection[0][3], uInverseViewProjection[1][3], uInverseViewProjection[2][3], uInverseViewProjection[3][3]), at);
}

#ifdef LINEAR_DISTANCE
// Where, relative to the camera, what was drawn at a place on the screen (0 to 1 across and up) is, from its distance ahead
// (1/gl_FragCoord.w, as the G-buffer's shaders write it beside the depth: review SH3), exact at any range where the depth
// is a block coarse at 1000 blocks. The line of sight through the place is found from two points on it near the eye, at
// the near plane and half way into the depth's range, where undoing the view has nothing to cancel; along it the distance
// ahead grows evenly (it is one row of the view), so the place is found by going along it to the distance. Exact for
// whatever the game has put into its projection, view bobbing's shift of the eye among it.
vec3 placeAtDistance(vec2 place, float distance) {
	vec4 nearer = uInverseViewProjection * vec4(place * 2.0 - 1.0, -1.0, 1.0), farther = uInverseViewProjection * vec4(place * 2.0 - 1.0, 0.0, 1.0);
	vec3 from = nearer.xyz / nearer.w, to = farther.xyz / farther.w;
	float fromAhead = 1.0 / nearer.w, toAhead = 1.0 / farther.w;
	return from + (to - from) * ((distance - fromAhead) / (toAhead - fromAhead));
}

#endif
// Flags of a terrain vertex (TerrainVertex.FLAG_*).
const uint FLAG_CUTOUT = 1u;
const uint FLAG_NO_MIPS = 2u;
const uint FLAG_MIRRORED = 4u;
const uint FLAG_FLUID = 8u;
const uint FLAG_UNSHADED = 16u;
const uint FLAG_EMITS = 32u;
const uint FLAG_EMITS_WHOLE = 64u;
const uint FLAG_RIFT = 128u;
#ifdef LAVA_FALL

// A lava fall's side faces (integration.terrain.LavaFalls; built with LAVA_FALL only while -Daetheris.lavaFall=true, and
// with it off every pass is as it was: terrain.SceneFloatTest): the height of the fall's top, counted in sixty-fours,
// rides in the G-buffer normal's spare number as LAVA_FALL_STEPS more steps of its 1023 (terrain/gbuffer.frag writes it,
// lib/lava.glsl reads it). The two numbers must agree with LavaFalls.REPEAT and the test that holds them.
const int LAVA_FALL_STEPS = 320, LAVA_FALL_REPEAT = 64;
// The top of lava that flows: the way it flows, in LAVA_FLOW_TURNS steps of a turn, as LAVA_FLOW_STEPS more steps.
const int LAVA_FLOW_STEPS = 384, LAVA_FLOW_TURNS = 64;
#endif

// The normal stored as two numbers (octahedral mapping; TerrainVertex.unpackNormal).
vec3 unpackNormal(vec2 encoded) {
	vec3 n = vec3(encoded, 1.0 - abs(encoded.x) - abs(encoded.y));
	if (n.z < 0.0)
		n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
	return normalize(n);
}

// A unit normal as two numbers from -1 to 1 (the inverse of unpackNormal).
vec2 packNormal(vec3 n) {
	n /= abs(n.x) + abs(n.y) + abs(n.z);
	if (n.z < 0.0)
		n.xy = (1.0 - abs(n.yx)) * vec2(n.x >= 0.0 ? 1.0 : -1.0, n.y >= 0.0 ? 1.0 : -1.0);
	return n.xy;
}

// How much the game darkens a face for the way it points (NeoForge's QuadLighter.calculateShade).
float faceShade(vec3 n, bool unshaded) {
	bool sameEverywhere = uFogParams.w > 0.5;
	if (unshaded)
		return sameEverywhere ? 0.9 : 1.0;
	float up = sameEverywhere ? 0.9 : (3.0 + n.y) / 4.0;
	return min(n.x * n.x * 0.6 + n.y * n.y * up + n.z * n.z * 0.8, 1.0);
}

// The game's lightmap lookup (light.glsl, minecraft_sample_lightmap), for block and sky light of 0 to 240.
vec4 lightmapColor(sampler2D lightmap, vec2 light) {
	return texture(lightmap, clamp(light / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0)));
}

// The game's fog distance (fog.glsl, fog_distance), for a position relative to the camera.
float fogDistance(vec3 position) {
	if (uFogParams.z < 0.5)
		return length(position);
	return max(length(position.xz), abs(position.y));
}

#ifdef NETHER_AIR
// In the Nether with its atmosphere the game's fog has the Nether's far colour, dark maroon to purple-black
// (integration.GameFog). Lava gives light: it is not faded into that, nor darkened by it, at any distance it is drawn, but
// glows through the fog at its own brightness, as bright far off as on the move close by, taking at most a slight warmth
// with the fog's amount (the owner, 2026-12-04, of a fall gone dark in the fog: "Falling lava should never be in
// silhouette", "it should be bright"). A pass that fogs lava sets this for it (terrain/resolve.frag, by the G-buffer's
// mark); lava's own colours, its pattern on top and on the move, are as lib/lava.glsl makes them.
bool netherLavaGlows = false;
// What the fog leaves of lava's red, green and blue where it is complete: a little of the green and blue, no more.
const vec3 NETHER_LAVA_IN_FOG = vec3(1.0, 0.9, 0.8);
#ifdef NETHER_LAYERED
// With the layered atmosphere, the most of lava the fog takes: the rest glows through it.
const float NETHER_LAVA_FOG_MOST = 0.6;
#endif

#endif
// The game's fog (fog.glsl, linear_fog).
vec3 applyFog(vec3 color, float fromCamera) {
	if (fromCamera <= uFogParams.x)
		return color;
	float amount = fromCamera < uFogParams.y ? smoothstep(uFogParams.x, uFogParams.y, fromCamera) : 1.0;
#ifdef NETHER_AIR
#ifdef NETHER_LAYERED
	// (with the layered atmosphere lava darkens into the fog with distance as all else does, but never all the way: it keeps
	// a faint glow, fainter the farther; lib/nether_air.glsl)
	if (netherLavaGlows)
		return mix(color, uFogColor.rgb, amount * uFogColor.a * NETHER_LAVA_FOG_MOST);
#else
	if (netherLavaGlows)
		return color * mix(vec3(1.0), NETHER_LAVA_IN_FOG, amount * uFogColor.a);
#endif
#endif
	return mix(color, uFogColor.rgb, amount * uFogColor.a);
}

// World position relative to the camera (no 1024-block wrap on the camera; lattice noise wraps its own cells).
vec3 cameraWorld(vec3 position) {
	return vec3(uCameraBlock.xyz) + uCameraFraction.xyz + position;
}

vec2 cameraWorldXZ(vec3 position) {
	return vec2(uCameraBlock.x, uCameraBlock.z) + uCameraFraction.xz + position.xz;
}
#ifdef NETHER

// (the Nether's atmosphere's shared sums, for the passes' Nether variants alone: terrain.NetherAtmosphere)
#include "lib/nether.glsl"
#endif
#ifdef END_ATMOSPHERE

// (the End's atmosphere's shared sums, for the passes' End variants alone: terrain.EndAtmosphere)
#include "lib/end.glsl"
#endif
