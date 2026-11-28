package com.comedymonkey.worldrender.core;

/** The engine could not start, for a reason worth showing the player. */
public final class EngineException extends RuntimeException {
	private static final long serialVersionUID = 1L;

	private final ActivationBlocker.Kind kind;

	public EngineException(ActivationBlocker.Kind kind, String message) {
		super(message);
		this.kind = kind;
	}

	public ActivationBlocker.Kind kind() {
		return kind;
	}
}
