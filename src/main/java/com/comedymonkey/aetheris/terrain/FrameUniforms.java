package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.comedymonkey.aetheris.gfx.api.BufferDesc;
import com.comedymonkey.aetheris.gfx.api.BufferUsage;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuBuffer;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * The frame's numbers every terrain pass reads: lib/terrain_frame.glsl's uniform block TerrainFrame, as the renderer
 * fills it and sends it. Where each member lies in the block is written down here and nowhere else, one constant for
 * each member named as the shader names it (uFogColor is FOG_COLOR), and FrameUniformsTest holds every one of them to
 * the shader's own layout (review TR13: the offsets were literals in the renderer, read back out again by the same
 * literals, and only the block's whole size was checked).
 * <p>
 * The renderer fills {@link #bytes} and sends it whole ({@link #send}), and between two whole sendings sends the culling
 * pass's number ({@link #sendPass}) or one member ({@link #sendMember}) by itself; what it sends by itself it puts in the
 * bytes too, so the bytes always hold what the block holds.
 */
final class FrameUniforms {
	// Every member is a mat4 or a four-part vector (or an array of them) in std140, so each lies where the one before ends.
	static final int VIEW_PROJECTION = 0, INVERSE_VIEW_PROJECTION = 64, FOG_COLOR = 128, FOG_PARAMS = 144, DEBUG = 160, CAMERA_BLOCK = 176,
		CAMERA_FRACTION = 192, FRUSTUM = 208, CULL = 304, PYRAMID = 320, SUN_DIRECTION = 336, SUN_COLOR = 352, SHADOW_VIEW_PROJECTION = 368, SHADOW = 496,
		TIME = 512, SKY_COLOR = 528, LIGHT_INFO = 544, LIGHT_PLACE = 560, LIGHT_COLOR = 1584, LIGHT_FACE = 2608, PREVIOUS_VIEW_PROJECTION = 2672,
		REFLECTION = 2736, LAMPS = 2752, BEND_HEAT = 2768, BEND_PORTAL = 2784, RAY_SHARES = 2800, ENTITY_SHADOW = 2816, DEPTH_SCALE = 2832,
		LIGHT_GRID = 2848, SKY = 2864, SKY_MORE = 2880, CLOUDS = 2896, SHADOW_FAR = 2912, FAR = 2928, SHADOW_FAR_MATRIX = 2944, SHADOW_FAR_BUILDING = 3008,
		SKY_SUN_IN = 3072, SKY_SUN_AGAIN = 3088, SKY_MOON_IN = 3104, SKY_MOON_AGAIN = 3120, SKY_OVERHEAD = 3136, LOOK = 3152, JITTER = 3168,
		MOTION_PREVIOUS = 3184, MOTION_FRAME = 3248;
	/** The far lamps' members (terrain.FarLamps writes them, from FAR_LAMPS on: FarLamps.putUniforms). */
	static final int FAR_LAMPS = 3264, FAR_GRID = 3280, FAR_SHAPE = 3296, FAR_GATHER = 3312, LIGHT_PAIR = 3328, LIGHT_FADE = 3584;
	/** The numbers every pixel of a frame shares, worked out once (FrameTerms writes them, from LOOK_TERMS on: review SH6). */
	static final int LOOK_TERMS = FAR_LAMPS + FarLamps.UNIFORM_BYTES, SUN_THROUGH_AIR = LOOK_TERMS + 16, MOON_THROUGH_AIR = LOOK_TERMS + 32,
		CLOUD_LIGHT = LOOK_TERMS + 48, HAZE_DRIFT = LOOK_TERMS + 64, VIEW_SCALE = LOOK_TERMS + 80, SHAFT_COLOUR = LOOK_TERMS + 96,
		SURROUND_HORIZON = LOOK_TERMS + 112, SURROUND_OVERHEAD = LOOK_TERMS + 128, SURROUND_GROUND = LOOK_TERMS + 144;
	/** Each light taken apart once (LampRecords writes them, from LAMP_HUE on: review SH9, LMP14). */
	static final int LAMP_HUE = LOOK_TERMS + FrameTerms.BYTES, LAMP_WAY = LAMP_HUE + LampRecords.LIGHTS * 16, LAMP_OWN = LAMP_WAY + LampRecords.LIGHTS * 16;
	/**
	 * The boxes of the things the relighting of what others drew treats apart (integration.EntityLightBoxes): how many, and
	 * two four-part vectors each, room for TerrainRenderer.MOST_ENTITY_BOXES (TerrainRenderer.putEntityBoxes writes them).
	 */
	static final int ENTITY_BOX_COUNT = LAMP_HUE + LampRecords.BYTES, ENTITY_BOXES = ENTITY_BOX_COUNT + 16;
	/**
	 * The Nether's atmosphere's members (terrain.NetherAtmosphere writes them: NetherAtmosphere.putUniforms), which only the
	 * passes' Nether variants declare; the block is sent with them whatever is drawn, and every other pass reads nothing
	 * there.
	 */
	static final int NETHER = ENTITY_BOXES + TerrainRenderer.MOST_ENTITY_BOXES * 32, NETHER_VOLUME = NETHER + 16, NETHER_FALLS = NETHER_VOLUME + 16;
	/**
	 * The End's atmosphere's members (terrain.EndAtmosphere writes them: EndAtmosphere.putUniforms), after the Nether's, which
	 * only the passes' End variants declare (with as many members as the Nether's before them, unread: EndAtmosphere.defines);
	 * the block is sent with them whatever is drawn, and every other pass reads nothing there.
	 */
	static final int END = NETHER_FALLS + 16 * NetherAtmosphere.FALLS, END_FLASH = END + 16, END_BOLT = END_FLASH + 16, END_STORM = END_BOLT + 16;
	/** The block's whole size in bytes. */
	static final int BYTES = END_STORM + 16;
	/** Where the culling pass's number is (uCull.w), which is sent by itself. */
	private static final int PASS = CULL + 12;

	private final GfxDevice device;
	/** The block on the GPU, bound to every pass that reads it. */
	final GpuBuffer buffer;
	/**
	 * The block as it is filled. It is only ever written to by position, so it stands at its start with all of itself
	 * remaining, ready to be sent whole.
	 */
	final ByteBuffer bytes = direct(BYTES);
	/** The culling pass's number, and one member's four numbers, as they are sent by themselves. */
	private final ByteBuffer passBytes = direct(Integer.BYTES), memberBytes = direct(4 * Float.BYTES);
	private int passSent;

	FrameUniforms(GfxDevice device) {
		this.device = device;
		this.buffer = device.createBuffer(new BufferDesc("terrain/frame uniforms", BYTES, BufferUsage.DYNAMIC, MemoryCategory.FRAME));
	}

	/** Sends the whole block, as filled; {@code pass} is the culling pass's number it holds. */
	void send(int pass) {
		device.writeBuffer(buffer, 0, bytes);
		passSent = pass;
	}

	/**
	 * Sends the culling pass's number alone (uCull.w): which culling pass is about to run, or which level the depth
	 * pyramid is about to be built from. Everything else in the block stays as last sent.
	 */
	void sendPass(int pass) {
		if (pass == passSent)
			return;
		passSent = pass;
		bytes.putInt(PASS, pass);
		passBytes.putInt(0, pass);
		device.writeBuffer(buffer, PASS, passBytes);
	}

	/** Sends one four-part member alone, as it stands in the bytes; everything else in the block stays as last sent. */
	void sendMember(int at) {
		for (int i = 0; i < 4; i++)
			memberBytes.putInt(i * 4, bytes.getInt(at + i * 4));
		device.writeBuffer(buffer, at, memberBytes);
	}

	void close() {
		buffer.close();
	}

	private static ByteBuffer direct(int bytes) {
		return ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
	}
}
