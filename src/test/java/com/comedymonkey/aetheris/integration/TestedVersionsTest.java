package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.VersionRange;
import org.junit.jupiter.api.Test;

/**
 * The versions of other mods the engine was tested with, the test of an installed one against them, and the mod's
 * metadata, which must never refuse a version that was tested (review INT-1).
 */
class TestedVersionsTest {
	@Test
	void flywheelsBackendIsRegisteredOnlyWithTheVersionItWasTestedWith() {
		TestedVersions.Tested flywheel = TestedVersions.FLYWHEEL;
		assertTrue(flywheel.tested("1.0.6"));
		assertFalse(flywheel.tested("1.0.5"));
		assertFalse(flywheel.tested("1.0.7"));
		assertFalse(flywheel.tested("1.1.0"));
		assertFalse(flywheel.tested(null), "not installed");
		assertFalse(flywheel.tested(""));
		assertTrue(flywheel.tested(flywheel.compiledAgainst()), "what it was compiled against is among what was tested");
	}

	@Test
	void theLogSaysWhatIsInstalledAndWhatWasTested() {
		assertEquals("Flywheel 1.0.7 is installed, and Aetheris was written against Flywheel 1.0.6 and tested with 1.0.6", TestedVersions.FLYWHEEL.untested("1.0.7"));
		TestedVersions.Tested several = new TestedVersions.Tested("create", "Create", "6.0.10", "[6.0.10,6.0.12]");
		assertTrue(several.tested("6.0.11"));
		assertFalse(several.tested("6.0.13"));
		assertTrue(several.untested("6.1.0").endsWith("tested with the versions [6.0.10,6.0.12]"));
		assertThrows(IllegalArgumentException.class, () -> new TestedVersions.Tested("x", "X", "1", "[2,1]"));
	}

	@Test
	void theMetadataDeclaresFlywheelOptionalWithARangeThatHoldsWhatWasTested() throws Exception {
		String range = optionalRange(metadata(), TestedVersions.FLYWHEEL.modId());
		VersionRange declared = VersionRange.createFromVersionSpec(range);
		assertTrue(declared.containsVersion(new DefaultArtifactVersion(TestedVersions.FLYWHEEL.compiledAgainst())));
		// (a range wider than what was tested: an update is the run-time check's to stand down for, not a refusal to start)
		assertTrue(declared.containsVersion(new DefaultArtifactVersion("1.0.7")));
	}

	@Test
	void everyModWhoseInsidesAreReadIsDeclaredOptionalWithARangeHoldingWhatItWasCompiledAgainst() throws Exception {
		// (review TD19)
		String metadata = metadata();
		for (TestedVersions.Tested mod : TestedVersions.ALL) {
			VersionRange declared = VersionRange.createFromVersionSpec(optionalRange(metadata, mod.modId()));
			assertTrue(declared.containsVersion(new DefaultArtifactVersion(mod.compiledAgainst())), mod.name() + ": " + declared);
			assertTrue(mod.tested(mod.compiledAgainst()), mod.name() + " was tested with what it was compiled against");
		}
	}

	@Test
	void theVersionsCompiledAgainstAreTheBuildsOwn() throws Exception {
		// what build.gradle compiles against, and what TestedVersions says was read, held in step
		String build = Files.readString(Path.of(System.getProperty("aetheris.mainSources")).getParent().getParent().getParent().resolve("build.gradle"));
		assertTrue(build.contains("def createVersion = '" + TestedVersions.CREATE.compiledAgainst() + "+mc1.21.1'"), "Create");
		assertTrue(build.contains("def sableVersion = '" + TestedVersions.SABLE.compiledAgainst() + "+mc1.21.1'"), "Sable");
		// (Flywheel comes out of Create's jar, Veil out of Sable's)
		String compatJars = System.getProperty("aetheris.compatJars");
		assertNotNull(compatJars);
		assertTrue(Files.exists(Path.of(compatJars).resolve("flywheel-neoforge-1.21.1-" + TestedVersions.FLYWHEEL.compiledAgainst() + ".jar")), "Flywheel");
		Path veil = Path.of(compatJars).resolveSibling("veil").resolve("veil-neoforge-1.21.1-" + TestedVersions.VEIL.compiledAgainst() + ".jar");
		if (Files.isDirectory(veil.getParent()))
			assertTrue(Files.exists(veil), "Veil");
	}

	@Test
	void theLineAtStartNamesWhatIsInstalledAndWhatWasNotTested() {
		java.util.Map<TestedVersions.Tested, String> installed = new java.util.LinkedHashMap<>();
		assertEquals(null, TestedVersions.describeInstalled(installed));
		installed.put(TestedVersions.CREATE, "6.0.10");
		installed.put(TestedVersions.FLYWHEEL, "1.0.6");
		installed.put(TestedVersions.SABLE, "2.0.7");
		assertEquals("Mods whose insides Aetheris reads: Create 6.0.10, Flywheel 1.0.6, Sable 2.0.7 (not tested)", TestedVersions.describeInstalled(installed));
	}

	/** The mod metadata's template, beside the main sources. */
	static String metadata() throws IOException {
		String sources = System.getProperty("aetheris.mainSources");
		assertNotNull(sources, "the build gives the tests the main sources' folder");
		return Files.readString(Path.of(sources).resolveSibling("templates").resolve("META-INF/neoforge.mods.toml"));
	}

	/** The version range of a dependency the metadata declares optional; fails if it is not declared so. */
	static String optionalRange(String metadata, String modId) {
		for (String block : metadata.split("\\[\\[dependencies\\.")) {
			if (!Pattern.compile("modId\\s*=\\s*\"" + Pattern.quote(modId) + "\"").matcher(block).find())
				continue;
			assertTrue(Pattern.compile("type\\s*=\\s*\"optional\"").matcher(block).find(), modId + " is declared optional");
			Matcher range = Pattern.compile("versionRange\\s*=\\s*\"([^\"]+)\"").matcher(block);
			assertTrue(range.find(), modId + " has a version range");
			return range.group(1);
		}
		throw new AssertionError(modId + " is not declared in the metadata");
	}
}
