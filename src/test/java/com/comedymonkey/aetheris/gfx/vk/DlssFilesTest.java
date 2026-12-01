package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Where DLSS's libraries live, the refusal of a file that is not NVIDIA's pinned one, and unpacking the mod's own. */
class DlssFilesTest {
	@TempDir
	Path game;

	@Test
	void everythingIsInTheModsOwnFolderInTheGameFolder() {
		DlssFiles files = new DlssFiles(game);
		assertEquals(game.resolve("aetheris/native"), files.nativeFolder());
		assertEquals(game.resolve("aetheris/nvidia/nvngx_dlss.dll"), files.nvidiaFile());
		assertEquals(game.resolve("aetheris/ngx"), files.ngxDataFolder());
	}

	@Test
	void noFileIsMissingAndSaysWhereItShouldBe() {
		DlssFiles files = new DlssFiles(game);
		assertEquals(DlssFiles.NvidiaState.MISSING, files.nvidiaState());
		String problem = files.nvidiaProblem(DlssFiles.NvidiaState.MISSING);
		assertTrue(problem.contains("nvngx_dlss.dll") && problem.contains(files.nvidiaFolder().toString()), problem);
		assertNull(files.nvidiaProblem(DlssFiles.NvidiaState.READY));
	}

	@Test
	void aFileThatIsNotThePinnedOneIsRefusedWithTheReason() throws IOException {
		DlssFiles files = new DlssFiles(game);
		Files.createDirectories(files.nvidiaFolder());
		// right name, right size even, wrong contents: a hand-placed file of another version, say
		Files.write(files.nvidiaFile(), new byte[1000]);
		assertEquals(DlssFiles.NvidiaState.WRONG, files.nvidiaState());
		String problem = files.nvidiaProblem(DlssFiles.NvidiaState.WRONG);
		assertTrue(problem.contains(DlssFiles.NVIDIA_VERSION) && problem.contains("delete it"), problem);
	}

	@Test
	void aFolderWhereTheFileShouldBeIsNotTakenForIt() throws IOException {
		DlssFiles files = new DlssFiles(game);
		Files.createDirectories(files.nvidiaFile());
		assertEquals(DlssFiles.NvidiaState.MISSING, files.nvidiaState());
	}

	@Test
	void theSettingsScreensCheckReadsAFileOnlyWhenItsSizeOrTimeHasChanged() throws IOException {
		Path file = game.resolve("library.dll");
		Files.write(file, "first".getBytes(StandardCharsets.US_ASCII));
		FileTime written = FileTime.fromMillis(1_700_000_000_000L);
		Files.setLastModifiedTime(file, written);
		String first = DlssFiles.sha256(file);
		assertEquals(first, DlssFiles.knownSha256(file));
		// the same size and the same time of last change: taken as unchanged, so not read again
		Files.write(file, "other".getBytes(StandardCharsets.US_ASCII));
		Files.setLastModifiedTime(file, written);
		assertEquals(first, DlssFiles.knownSha256(file), "not read again");
		// changed since: read again
		Files.setLastModifiedTime(file, FileTime.fromMillis(written.toMillis() + 2000));
		String other = DlssFiles.knownSha256(file);
		assertEquals(DlssFiles.sha256(file), other);
		assertFalse(first.equals(other));
		Files.write(file, "longer contents".getBytes(StandardCharsets.US_ASCII));
		Files.setLastModifiedTime(file, FileTime.fromMillis(written.toMillis() + 2000));
		assertEquals(DlssFiles.sha256(file), DlssFiles.knownSha256(file), "another size is read again whatever its time");
	}

	@Test
	void theCheckBeforeLoadingAlwaysReadsTheFile() throws IOException {
		DlssFiles files = new DlssFiles(game);
		Files.createDirectories(files.nvidiaFolder());
		Files.write(files.nvidiaFile(), new byte[1000]);
		FileTime written = FileTime.fromMillis(1_700_000_000_000L);
		Files.setLastModifiedTime(files.nvidiaFile(), written);
		assertEquals(DlssFiles.NvidiaState.WRONG, files.knownState(DlssFiles.Nvidia.SUPER_RESOLUTION));
		byte[] changed = new byte[1000];
		changed[0] = 1;
		Files.write(files.nvidiaFile(), changed);
		Files.setLastModifiedTime(files.nvidiaFile(), written);
		String expected = DlssFiles.sha256(files.nvidiaFile());
		assertEquals(DlssFiles.NvidiaState.WRONG, files.state(DlssFiles.Nvidia.SUPER_RESOLUTION));
		assertEquals(expected, DlssFiles.knownSha256(files.nvidiaFile()), "what the strict check read is what the screen's check then knows");
		assertEquals(DlssFiles.NvidiaState.MISSING, new DlssFiles(game.resolve("elsewhere")).knownState(DlssFiles.Nvidia.FRAME_GENERATION));
	}

	@Test
	void sha256IsTheStandardOne() throws IOException {
		// the published value for "abc"
		String abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
		assertEquals(abc, DlssFiles.sha256("abc".getBytes(StandardCharsets.US_ASCII)));
		Path file = game.resolve("abc");
		Files.writeString(file, "abc", StandardCharsets.US_ASCII);
		assertEquals(abc, DlssFiles.sha256(file));
	}

	@Test
	void theModsLibraryIsUnpackedOnceAndReplacedWhenItsBytesDiffer() throws IOException {
		DlssFiles files = new DlssFiles(game);
		byte[] first = "first build of the bridge".getBytes(StandardCharsets.US_ASCII);
		Path unpacked = files.unpackNative(first);
		assertEquals(files.nativeFolder().resolve(DlssFiles.NATIVE_NAME), unpacked);
		assertArrayEquals(first, Files.readAllBytes(unpacked));

		// the same bytes again are left where they are, not written afresh
		FileTime old = FileTime.fromMillis(1_000_000_000_000L);
		Files.setLastModifiedTime(unpacked, old);
		files.unpackNative(first);
		assertEquals(old, Files.getLastModifiedTime(unpacked));

		// another version of the mod's bridge, or anything else in its place, is replaced
		byte[] second = "second build of the bridge, a little longer".getBytes(StandardCharsets.US_ASCII);
		files.unpackNative(second);
		assertArrayEquals(second, Files.readAllBytes(unpacked));
		Files.write(unpacked, new byte[] {1, 2, 3});
		files.unpackNative(second);
		assertArrayEquals(second, Files.readAllBytes(unpacked));

		try (Stream<Path> listed = Files.list(files.nativeFolder())) {
			assertEquals(List.of(unpacked), listed.toList(), "nothing half-written is left beside it");
		}
	}

	@Test
	void nothingIsUnpackedOrMadeUntilAsked() {
		new DlssFiles(game).nvidiaState();
		assertFalse(Files.exists(game.resolve("aetheris")), "looking for NVIDIA's file makes no folder");
	}
}
