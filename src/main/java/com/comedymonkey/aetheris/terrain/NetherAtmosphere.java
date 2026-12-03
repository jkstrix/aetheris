package com.comedymonkey.aetheris.terrain;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import com.comedymonkey.aetheris.gfx.api.GpuProgram;

/**
 * The Nether's atmosphere (work list O4; docs/analysis/2026-12-03-nether-atmosphere-plan.md): hot, oppressive and
 * unwelcoming, made of light, the air, haze, smoke, heat, particles and grading alone. Everything here is drawn only in
 * the Nether, and only while the setting Nether Atmosphere is on (RendererSettings.netherAtmosphere, off by default until
 * the owner has seen it); its parts each have a switch of their own as well, so that each can be judged alone, all of
 * them on unless switched off ({@code -PdevProps=aetheris.netherDark=false} and the like). Read once.
 * <p>
 * How it leaves everything else as it was: what a part does differently is written in the shader files between
 * {@code #ifdef NETHER_...} and its {@code #else} or {@code #endif}, and a pass is built a second time with those names
 * defined (its Nether variant, {@link #register}), only when the setting is first seen on. In the Nether, with the
 * setting on, the renderer draws with the variant in the pass's place ({@link #swap}); anywhere else, and always with the
 * setting off, with the pass as it was, whose text is held to what it was before this work by
 * NetherAtmosphereTest and SceneFloatTest.
 */
public final class NetherAtmosphere implements AutoCloseable {
	/**
	 * N1, darkness and lava light ({@code -Daetheris.netherDark}): the engine's share of the lightmap's floor is taken
	 * down, so what no light reaches is dark rather than grey, keeping a faint warm glow of netherrack's own (the owner,
	 * 2026-12-03: "not too dark as you can't see, netherrack does faintly glow after all"); block light falls away faster
	 * than the game's levels; lava's light falls off faster and turns from gold to orange to red as it travels; automatic
	 * exposure does not open up past the night's exposure (integration.AutoExposure). Lava's own pixels, which light
	 * themselves, are not touched. Night Vision takes the darkness back. lib/nether.glsl, lib/lighting.glsl.
	 */
	public static final boolean DARK = part("aetheris.netherDark");

	/** The defines of every Nether variant: the frame block's Nether members, and lib/nether.glsl. */
	static final String NETHER = "NETHER";

	private static boolean part(String name) {
		return Boolean.parseBoolean(System.getProperty(name, "true"));
	}

	/** A pass's Nether variant: how to build it, and the program once built. */
	private static final class Variant {
		final Supplier<GpuProgram> make;
		GpuProgram made;

		Variant(Supplier<GpuProgram> make) {
			this.make = make;
		}
	}

	private final Map<GpuProgram, Variant> variants = new IdentityHashMap<>();
	/** Whether the variants have been built: the first time the setting was seen on. */
	private boolean built;
	/** Whether the Nether's look is drawn this frame: the setting on, in the Nether, with the engine's lighting. */
	private boolean on;
	/** How much of the darkness there is (uNether.y): 1, less as Night Vision takes it back. */
	private float dark;

	/**
	 * The defines of a pass's Nether variant: its own, with NETHER and each of {@code parts} (the NETHER_... names) added.
	 */
	public static Map<String, String> defines(Map<String, String> usual, String... parts) {
		Map<String, String> more = new HashMap<>(usual);
		more.put(NETHER, "");
		for (String part : parts)
			more.put(part, "");
		return Map.copyOf(more);
	}

	/** The parts the relight of what others drew over the terrain (foreign/light.frag) is built with in the Nether. */
	static String[] lightingParts() {
		List<String> parts = new ArrayList<>();
		if (DARK)
			parts.add("NETHER_DARK");
		return parts.toArray(String[]::new);
	}

	/** The parts the lighting pass (terrain/resolve.frag) is built with in the Nether. */
	static String[] resolveParts() {
		List<String> parts = new ArrayList<>(List.of(lightingParts()));
		return parts.toArray(String[]::new);
	}

	/**
	 * Says how to build {@code usual}'s Nether variant, which is built the first time the setting is seen on, and drawn
	 * with in its place in the Nether while the setting is on. Nothing is built here. A pass with no part to change (every
	 * part that would switched off) is given none.
	 */
	void register(GpuProgram usual, String[] parts, Supplier<GpuProgram> nether) {
		if (usual != null && parts.length > 0)
			variants.put(usual, new Variant(nether));
	}

	/** The program to draw with in {@code usual}'s place this frame: its Nether variant where there is one and the look is on, else itself. */
	GpuProgram swap(GpuProgram usual) {
		if (!on || usual == null)
			return usual;
		Variant variant = variants.get(usual);
		return variant == null || variant.made == null ? usual : variant.made;
	}

	/**
	 * Takes the frame's settings (TerrainRenderer.apply): builds the variants the first time the setting is on (so that going
	 * through a portal does not wait for them), and says whether the look is drawn.
	 */
	void apply(RendererSettings settings) {
		if (settings.netherAtmosphere() && !built) {
			built = true;
			for (Variant variant : variants.values())
				variant.made = variant.make.get();
		}
		on = built && settings.netherAtmosphere() && settings.nether() && settings.engineLighting();
		dark = DARK ? 1 - settings.nightVision() : 0;
	}

	/** Whether the Nether's look is drawn this frame. */
	public boolean on() {
		return on;
	}

	/** Whether any variant has been built (for the tests: none is while the setting has never been on). */
	boolean built() {
		return built;
	}

	/** Puts the Nether's members of the frame's block (lib/terrain_frame.glsl, read only by the Nether variants). */
	void putUniforms(ByteBuffer u) {
		u.putFloat(FrameUniforms.NETHER, on ? 1 : 0).putFloat(FrameUniforms.NETHER + 4, on ? dark : 0).putFloat(FrameUniforms.NETHER + 8, 0)
			.putFloat(FrameUniforms.NETHER + 12, 0);
	}

	@Override
	public void close() {
		for (Variant variant : variants.values())
			if (variant.made != null) {
				variant.made.close();
				variant.made = null;
			}
		variants.clear();
		built = false;
	}
}
