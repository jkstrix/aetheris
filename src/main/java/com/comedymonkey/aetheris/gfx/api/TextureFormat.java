package com.comedymonkey.aetheris.gfx.api;

/** The pixel layouts the engine uses, named without reference to any graphics API. */
public enum TextureFormat {
	RGBA8(4, Kind.COLOR),
	RGBA8_SRGB(4, Kind.COLOR),
	RGB10_A2(4, Kind.COLOR),
	R11G11B10F(4, Kind.COLOR),
	RGBA16F(8, Kind.COLOR),
	RGBA32F(16, Kind.COLOR),
	R32F(4, Kind.COLOR),
	/** Two 32-bit floats: the G-buffer's depth with the distance ahead beside it (review SH3; terrain.TerrainRenderer.LINEAR_DISTANCE). */
	RG32F(8, Kind.COLOR),
	/** Two 16-bit floats: motion vectors, which DLSS takes in this format (or two 32-bit floats). */
	RG16F(4, Kind.COLOR),
	R8UI(1, Kind.COLOR),
	/** Two 32-bit whole numbers: bits packed by a shader, such as the lamps' answers for the air. */
	RG32UI(8, Kind.COLOR),
	DEPTH24(4, Kind.DEPTH),
	DEPTH32F(4, Kind.DEPTH),
	DEPTH24_STENCIL8(4, Kind.DEPTH_STENCIL),
	DEPTH32F_STENCIL8(8, Kind.DEPTH_STENCIL);

	/** Whether a format holds colour, depth, or depth with stencil: decides where it attaches to a framebuffer. */
	public enum Kind { COLOR, DEPTH, DEPTH_STENCIL }

	private final int bytesPerPixel;
	private final Kind kind;

	TextureFormat(int bytesPerPixel, Kind kind) {
		this.bytesPerPixel = bytesPerPixel;
		this.kind = kind;
	}

	public int bytesPerPixel() {
		return bytesPerPixel;
	}

	public Kind kind() {
		return kind;
	}
}
