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
