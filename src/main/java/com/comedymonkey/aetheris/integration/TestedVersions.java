package com.comedymonkey.aetheris.integration;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

import net.neoforged.fml.ModList;

/**
 * The versions of other mods whose insides the engine reaches into that it was written against and tested with, and the
 * test of an installed version against them (review INT-1, TD19). The mod's metadata declares each as an optional
 * dependency with the widest range that cannot be known to break (the major version the game's version has), so that a
 * player is never kept from starting the game by an update; the narrower range here is what was tested, and what the
 * engine does outside it is each user's to say.
 * <p>
 * Every call into these mods is behind a class loaded only when the mod is there, and is caught where it fails to link,
 * giving the feature up with a line in the log. What a version change can do without failing (a vertex layout, a uniform,
 * an order of drawing changed under the same names) draws wrongly instead, and only the version says it may: so the
 * versions installed are said once at start ({@link #logInstalled}), with a warning for each that was not tested.
 */
final class TestedVersions {
	/**
	 * Flywheel: the engine's backend is built on its implementation classes, not its API (compat.flywheel), so an update
	 * that changes them breaks it, loudly or quietly. Outside this range the backend is not registered and Flywheel draws
	 * with its own.
	 */
	static final Tested FLYWHEEL = new Tested("flywheel", "Flywheel", "1.0.6", "[1.0.6]");
	/**
	 * Create: contraptions are read through its classes (compat.create, compat.flywheel's shader). Compiled against the
	 * version build.gradle names; outside it the engine goes on, and says so.
	 */
	static final Tested CREATE = new Tested("create", "Create", "6.0.10", "[6.0.10]");
	/** Sable: sub-levels and their block entities are read through its classes (compat.sable, far.capture.SablePlots). */
	static final Tested SABLE = new Tested("sable", "Sable", "2.0.6", "[2.0.6]");
	/**
	 * Veil (inside Sable): its lights are read (compat.veil), its own drawing of them held back
	 * (mixin.VeilLightRendererMixin), and its internal resize called (compat.veil.VeilSizes).
	 */
	static final Tested VEIL = new Tested("veil", "Veil", "4.3.2", "[4.3.2]");
	/** Every one, in the order the log names them. */
	static final java.util.List<Tested> ALL = java.util.List.of(CREATE, FLYWHEEL, SABLE, VEIL);

	private TestedVersions() {}

	/**
	 * One mod: its id, its name for the log, the version compiled against (build.gradle), and the versions tested, as a
	 * Maven range ("[1.0.6]" for that one alone, "[1.0.6,1.0.8]" for those).
	 */
	record Tested(String modId, String name, String compiledAgainst, String testedRange) {
		Tested {
			range(testedRange);
		}

		/** Whether this version is among those tested; false for none (not installed) or one that cannot be read. */
		boolean tested(String installed) {
			if (installed == null || installed.isBlank())
				return false;
			return range(testedRange).containsVersion(new DefaultArtifactVersion(installed.trim()));
		}

		/** What the log says of an installed version outside the tested range, before what is done about it. */
		String untested(String installed) {
			return name + " " + installed + " is installed, and Aetheris was written against " + name + " " + compiledAgainst + " and tested with " + describeRange();
		}

		private String describeRange() {
			String inside = testedRange.substring(1, testedRange.length() - 1);
			return inside.contains(",") ? "the versions " + testedRange : inside;
		}
	}

	private static VersionRange range(String spec) {
		try {
			return VersionRange.createFromVersionSpec(spec);
		} catch (InvalidVersionSpecificationException e) {
			throw new IllegalArgumentException("not a version range: " + spec, e);
		}
	}

	/**
	 * Says once, as the mod is constructed, which of these mods are installed and at what versions, with a warning for each
	 * that is not a version tested. The Flywheel backend's own consequence is FlywheelFeed's to say.
	 */
	static void logInstalled() {
		org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger("Aetheris");
		java.util.Map<Tested, String> installed = new java.util.LinkedHashMap<>();
		for (Tested mod : ALL) {
			String version = installed(mod.modId());
			if (version != null)
				installed.put(mod, version);
		}
		String line = describeInstalled(installed);
		if (line != null)
			logger.info(line);
		for (java.util.Map.Entry<Tested, String> each : installed.entrySet())
			if (each.getKey() != FLYWHEEL && !each.getKey().tested(each.getValue()))
				logger.warn("{}; the engine still reads it, catching what fails to link, but what has changed without failing may draw wrongly (its "
					+ "contraptions, sub-levels or lights)", each.getKey().untested(each.getValue()));
	}

	/** The line at start naming the mods installed, each with whether it is a version tested; null for none of them. */
	static String describeInstalled(java.util.Map<Tested, String> installed) {
		if (installed.isEmpty())
			return null;
		java.util.List<String> named = new java.util.ArrayList<>();
		for (java.util.Map.Entry<Tested, String> each : installed.entrySet())
			named.add(each.getKey().name() + " " + each.getValue() + (each.getKey().tested(each.getValue()) ? "" : " (not tested)"));
		return "Mods whose insides Aetheris reads: " + String.join(", ", named);
	}

	/** The version of a mod as installed, as its metadata gives it; null when it is not installed (or there is no mod list, in a test). */
	static String installed(String modId) {
		ModList mods = ModList.get();
		if (mods == null)
			return null;
		return mods.getModContainerById(modId).map(container -> container.getModInfo().getVersion().toString()).orElse(null);
	}
}
