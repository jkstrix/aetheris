package com.comedymonkey.worldrender.gfx.api;

import java.util.Map;

/**
 * The source of a shader program: one complete source text per stage, already preprocessed.
 *
 * @param label the program's logical name, used in error messages
 */
public record ProgramDesc(String label, Map<ShaderStage, String> sources) {
	public ProgramDesc {
		sources = Map.copyOf(sources);
		if (sources.isEmpty())
			throw new IllegalArgumentException("a program needs at least one stage");
		if (sources.containsKey(ShaderStage.COMPUTE) && sources.size() > 1)
			throw new IllegalArgumentException("a compute program has only a compute stage");
	}

	public static ProgramDesc compute(String label, String source) {
		return new ProgramDesc(label, Map.of(ShaderStage.COMPUTE, source));
	}

	public static ProgramDesc graphics(String label, String vertex, String fragment) {
		return new ProgramDesc(label, Map.of(ShaderStage.VERTEX, vertex, ShaderStage.FRAGMENT, fragment));
	}
}
