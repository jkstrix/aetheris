package com.comedymonkey.worldrender.gfx.api;

/** A shader failed to compile or a program failed to link. The message carries the driver's log. */
public final class ShaderCompileException extends RuntimeException {
	private static final long serialVersionUID = 1L;

	public ShaderCompileException(String program, String what, String driverLog) {
		super(program + ": " + what + "\n" + driverLog);
	}
}
