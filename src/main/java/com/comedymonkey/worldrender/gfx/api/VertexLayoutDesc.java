package com.comedymonkey.worldrender.gfx.api;

import java.util.List;

/**
 * How the bytes of a vertex buffer are read as the inputs of a vertex shader.
 *
 * @param stride bytes from one vertex to the next
 */
public record VertexLayoutDesc(String label, int stride, List<Attribute> attributes) {
	public VertexLayoutDesc {
		attributes = List.copyOf(attributes);
	}

	/** What each component of an attribute is stored as. */
	public enum ComponentType { U8, I8, U16 }

	/** How stored integers reach the shader. */
	public enum Conversion {
		/** As integers, for an integer input. */
		INTEGER,
		/** Scaled to 0 to 1 (unsigned) or -1 to 1 (signed), for a floating-point input. */
		NORMALIZED
	}

	/**
	 * One input of the vertex shader.
	 *
	 * @param location   the input's location in the shader
	 * @param components how many values (1 to 4)
	 * @param offset     bytes from the start of the vertex
	 */
	public record Attribute(int location, int components, ComponentType type, Conversion conversion, int offset) {}
}
