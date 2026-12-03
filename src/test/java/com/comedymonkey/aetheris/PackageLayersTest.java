package com.comedymonkey.aetheris;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.testing.JavaSources;

/**
 * Holds the engine's own packages to depending on each other one way (review TD14, hole 2, and TD16). LayeringTest
 * holds what may touch the outside; this holds the inside, which nothing held before, and which had grown cycles
 * (terrain and core, diag and core, diag and terrain, terrain and far.render) that made the packages one tangle.
 * <p>
 * Each engine package has a layer, and may use only packages of lower layers. A use the layers do not allow is either
 * a mistake or one of the few listed below, each with its reason; a listed use that is no longer made must be struck off
 * the list, so that it cannot come back unseen. The integration layer (the root package, integration, mixin, compat) is
 * glue and may use anything; no engine package may use it. A package is used where the name of one of its classes
 * appears in code, comments left out (testing.JavaSources).
 */
class PackageLayersTest {
	/** The engine's packages, lowest first. */
	private static final List<List<String>> LAYERS = List.of(
		// the memory accounting every allocation reports to
		List.of("memory"),
		// what everything is made of: the graphics API, shader text, the world's data as the engine keeps it
		List.of("gfx.api", "shader", "scene", "mesh", "material", "far"),
		// measuring, which every part reports through
		List.of("diag"),
		// GPU buffers shared out among their users on the API alone: the geometry arena and the upload ring, which the
		// terrain, far terrain and the ray tracer all use
		List.of("gfx.buffers"),
		// the devices, and what is built on the API and the data alone
		List.of("gfx.gl46", "gfx.vk", "far.store", "graph"),
		// the features that stand on those alone
		List.of("far.render", "blur", "crossing", "exposure", "upscale"),
		// the terrain, which owns far terrain
		List.of("terrain"),
		// the engine, which owns the features and starts the devices
		List.of("core"));

	/** Uses the layers do not allow, kept knowingly: "from -> to", and why. */
	private static final Map<String, String> KNOWN = Map.of(
		"gfx.vk -> gfx.gl46", "the memory and frames shared between Vulkan and OpenGL (Gl46Sharing, Gl46FrameCopy, Gl46DeviceIdentity): the two devices meet there by design",
		"gfx.vk -> terrain", "the ray tracer (TracedSun, LampKeeping, PlacedRun) lives in the device package and implements terrain.SunTracer: it wants a package of its own (TD16)",
		"gfx.vk -> far.render", "the ray tracer takes far terrain's ray meshes (FarRayMesh, FarMesher), for the same reason",
		"gfx.vk -> core", "ShippedSpirv names the start-up check's shaders, which core.SelfChecks holds");

	private static boolean glue(String pack) {
		return pack.isEmpty() || pack.equals("integration") || pack.startsWith("integration.") || pack.equals("mixin") || pack.equals("compat")
			|| pack.startsWith("compat.");
	}

	private static int layer(String pack) {
		for (int i = 0; i < LAYERS.size(); i++)
			if (LAYERS.get(i).contains(pack))
				return i;
		return -1;
	}

	@Test
	void theEnginesPackagesUseOnlyThoseBelowThem() throws IOException {
		// every package's uses of the others, with a file that makes each
		Map<String, Map<String, String>> uses = new TreeMap<>();
		for (Map.Entry<String, String> file : JavaSources.code().entrySet()) {
			String from = JavaSources.packageOf(file.getKey());
			for (String to : JavaSources.packagesNamed(file.getValue()))
				if (!to.equals(from))
					uses.computeIfAbsent(from, k -> new TreeMap<>()).putIfAbsent(to, file.getKey());
		}
		assertTrue(uses.size() > 10, "found the engine's packages: " + uses.keySet());

		List<String> wrong = new ArrayList<>();
		Set<String> made = new TreeSet<>();
		Set<String> packages = new TreeSet<>(uses.keySet());
		uses.values().forEach(to -> packages.addAll(to.keySet()));
		for (String pack : packages)
			if (!glue(pack) && layer(pack) < 0)
				wrong.add("the package " + pack + " has no layer: give it one in PackageLayersTest.LAYERS");
		for (Map.Entry<String, Map<String, String>> from : uses.entrySet()) {
			if (glue(from.getKey()))
				continue;
			for (Map.Entry<String, String> to : from.getValue().entrySet()) {
				String use = from.getKey() + " -> " + to.getKey();
				if (glue(to.getKey()))
					wrong.add(use + " (" + to.getValue() + "): the engine does not use the integration layer");
				else if (KNOWN.containsKey(use))
					made.add(use);
				else if (layer(to.getKey()) >= layer(from.getKey()))
					wrong.add(use + " (" + to.getValue() + "): a package uses only those of lower layers");
			}
		}
		for (String known : KNOWN.keySet())
			if (!made.contains(known))
				wrong.add(known + " is no longer made: strike it off PackageLayersTest.KNOWN");
		assertTrue(wrong.isEmpty(), String.join("\n", wrong));
	}
}
