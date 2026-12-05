package com.comedymonkey.aetheris.core;

import java.util.ArrayList;
import java.util.List;

import com.comedymonkey.aetheris.gfx.vk.ShippedSpirv;
import com.comedymonkey.aetheris.gfx.vk.ShippedSpirv.Shader;
import com.comedymonkey.aetheris.trace.LampKeeping;
import com.comedymonkey.aetheris.trace.TracedSun;

/**
 * Which of the engine's Vulkan shaders the mod ships compiled ({@link ShippedSpirv}): the build compiles these (the
 * compileSpirv task) and the tests hold them to the compiler. Here, with the engine, because they are the shaders of
 * several of its parts (the ray tracer's, and the start-up checks'), which the device's package is below (review TD16).
 */
public final class ShippedShaders {
	private ShippedShaders() {}

	/**
	 * Every shader the mod ships compiled. These are all the Vulkan shaders a game run without dev switches makes: the
	 * ray shader for each part of the frame's rays, with and without the lamps' walk (the walk is the switch
	 * aetheris.lampWalk's), each of those as it is with opacity micromaps and without, the shader that gives triangles
	 * their micromaps, the lamps' keeping shader, and the shaders of the start-up check of Vulkan and OpenGL working
	 * together (integration.CrossApiCheck). The measuring tool's (TraceSpike) and the mirror's debug picture are a dev
	 * run's only, and are compiled there.
	 */
	public static List<Shader> shipped() {
		List<Shader> all = new ArrayList<>();
		for (int part = 0; part < TracedSun.PARTS; part++)
			for (int variant = 0; variant < TracedSun.VARIANTS; variant++) {
				String name = "traced light, part " + part + ((variant & TracedSun.VARIANT_NO_WALK) != 0 ? ", without the walk" : ", with the walk");
				String source = TracedSun.shaderSource(part, variant, false);
				all.add(new Shader(name, source, false));
				// (and as it is where the card builds opacity micromaps, which is then the one used: TracedSun.withMicromaps)
				all.add(new Shader(name + ", with opacity micromaps", TracedSun.withMicromaps(source), false));
			}
		all.add(new Shader("traced light: micromap indices", TracedSun.micromapIndexSource(), false));
		all.add(new Shader("traced light: lamps kept", LampKeeping.KEEPING_SOURCE, false));
		all.add(new Shader("selfcheck/compute", SelfChecks.COMPUTE_SOURCE, false));
		all.add(new Shader("cross-API check: paint", SelfChecks.CROSS_API_PAINT_SOURCE, true));
		all.add(new Shader("cross-API check: turn", SelfChecks.CROSS_API_TURN_SOURCE, true));
		return all;
	}
}
