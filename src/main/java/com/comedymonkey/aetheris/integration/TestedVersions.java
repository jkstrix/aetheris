package com.comedymonkey.aetheris.integration;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;

import net.neoforged.fml.ModList;

/**
 * The versions of other mods whose insides the engine reaches into that it was written against and tested with, and the
 * test of an installed version against them (review INT-1). The mod's metadata declares each as an optional dependency
 * with the widest range that cannot be known to break (the major version the game's version has), so that a player is
 * never kept from starting the game by an update; the narrower range here is what was tested, and what the engine does
 * outside it is each user's to say.
 */
final class TestedVersions {
	/**
	 * Flywheel: the engine's backend is built on its implementation classes, not its API (compat.flywheel), so an update
	 * that changes them breaks it, loudly or quietly. Outside this range the backend is not registered and Flywheel draws
	 * with its own.
	 */
	static final Tested FLYWHEEL = new Tested("flywheel", "Flywheel", "1.0.6", "[1.0.6]");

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

	/** The version of a mod as installed, as its metadata gives it; null when it is not installed (or there is no mod list, in a test). */
	static String installed(String modId) {
		ModList mods = ModList.get();
		if (mods == null)
			return null;
		return mods.getModContainerById(modId).map(container -> container.getModInfo().getVersion().toString()).orElse(null);
	}
}
