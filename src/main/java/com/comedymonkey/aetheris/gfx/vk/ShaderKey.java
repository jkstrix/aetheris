package com.comedymonkey.aetheris.gfx.vk;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * A compiled shader, known by what is in it: two pieces of SPIR-V with the same bytes are one shader, whichever buffer
 * they came in and wherever it stood. The device keeps one shader module, and one pipeline, for each.
 *
 * @param sha256 the SHA-256 digest of the bytes, in hexadecimal
 * @param bytes  how many bytes
 */
record ShaderKey(String sha256, int bytes) {
	/** The key of a buffer's remaining bytes. The buffer's position is not moved. */
	static ShaderKey of(ByteBuffer spirv) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update(spirv.duplicate());
			return new ShaderKey(HexFormat.of().formatHex(digest.digest()), spirv.remaining());
		} catch (NoSuchAlgorithmException e) {
			// every Java runtime is required to have SHA-256
			throw new IllegalStateException(e);
		}
	}

	/** A pipeline layout: a descriptor set's bindings and the size of the push constants. One is made for each. */
	record Layout(List<DescriptorBinding> bindings, int pushBytes) {
		Layout {
			bindings = List.copyOf(bindings);
			if (pushBytes < 0 || pushBytes % 4 != 0)
				throw new IllegalArgumentException("push constants are a whole number of four-byte words: " + pushBytes);
		}
	}

	/** A compute pipeline: its shader and its layout. One is built for each, and found again after. */
	record Pipeline(ShaderKey shader, Layout layout) {}
}
