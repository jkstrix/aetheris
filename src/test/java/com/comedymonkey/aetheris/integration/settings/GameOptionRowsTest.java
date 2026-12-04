package com.comedymonkey.aetheris.integration.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The game's own options folded into the settings screen (modern menus, batch 3): each is on the screen, read and written
 * through the game's Options, in its section, greyed for its reasons; the key binds' warning in words; and the search.
 */
class GameOptionRowsTest {
	private final SettingsModel model = new SettingsModel();

	private static List<Integer> values(SettingsModel model, SettingStore store) {
		List<Integer> values = new ArrayList<>();
		for (Setting row : model.all())
			values.add(row.kind == Setting.Kind.QUALITY || row.kind == Setting.Kind.FEATURES ? 0 : row.value(store));
		return values;
	}

	@Test
	void everyGameOptionIsOnTheScreen() {
		List<Integer> defaults = values(model, new TableStore());
		List<GameOption> missing = new ArrayList<>();
		for (GameOption option : GameOption.values()) {
			TableStore store = new TableStore();
			store.set(option, option.defaultValue == 0 ? 1 : 0);
			if (values(model, store).equals(defaults))
				missing.add(option);
		}
		assertTrue(missing.isEmpty(), "no row reads " + missing);
	}

	@Test
	void everyGameOptionIsReadAndWrittenThroughTheGamesOptions() {
		for (GameOption option : GameOption.values())
			assertTrue(ConfigStore.covers(option), option + " is not read or written by ConfigStore");
	}

	@Test
	void musicStartsOff() {
		// (as mixin.OptionsMixin makes the game's own default, so Reset section agrees with a new install)
		assertEquals(0, GameOption.VOLUME_MUSIC.defaultValue);
		assertEquals(100, GameOption.VOLUME_MASTER.defaultValue);
	}

	@Test
	void eachOfTheGamesScreensHasItsSection() {
		Set<Section> withRows = EnumSet.noneOf(Section.class);
		for (Setting row : model.all())
			withRows.add(row.section);
		for (Section section : Section.values())
			assertTrue(withRows.contains(section), section + " has no rows");
		assertEquals(Section.SOUND, model.byId("volume.master").section);
		assertEquals(Section.MOUSE, model.byId("sensitivity").section);
		assertEquals(Section.CAMERA, model.byId("fov").section, "the field of view, from the game's Options screen itself");
		assertEquals(Section.MENUS, model.byId("menus").section, "the Menus switch, in Interface as the plan has it");
	}

	@Test
	void accessibilityGathersRowsFromTheOtherSections() {
		List<String> there = model.in(Section.ACCESSIBILITY).stream().map(row -> row.id).toList();
		for (String id : List.of("narrator", "highContrast", "subtitles", "autoJump", "toggleCrouch", "toggleSprint", "menuBlur", "chatOpacity",
			"textBackgroundOpacity", "chatLineSpacing", "chatDelay", "viewBobbing", "distortion", "fovEffects", "glintSpeed", "glintStrength",
			"lightningFlashes", "darknessPulsing", "damageTilt", "panoramaSpeed"))
			assertTrue(there.contains(id), id + " is not in Accessibility, as on the game's Accessibility screen");
		assertEquals(Section.CHAT, model.byId("chatOpacity").section, "its own section stays Chat");
		assertTrue(model.in(Section.CHAT).contains(model.byId("chatOpacity")));
	}

	@Test
	void theGamesRowsAreGreyedForTheirReasons() {
		TableStore store = new TableStore();
		store.set(GameOption.CHAT_LINKS, 0);
		assertEquals(Text.of("aetheris.settings.gate.chatLinks"), model.byId("chatLinksPrompt").gate(store));
		store.narrator = false;
		assertEquals(Text.of("aetheris.settings.gate.narrator"), model.byId("narrator").gate(store));
		store.highContrast = false;
		assertEquals(Text.of("aetheris.settings.gate.highContrast"), model.byId("highContrast").gate(store));
		store.extraTelemetry = false;
		assertEquals(Text.of("aetheris.settings.gate.telemetryExtra"), model.byId("telemetryExtra").gate(store));
		store.telemetry = false;
		assertEquals(Text.of("aetheris.settings.gate.telemetryOff"), model.byId("telemetryExtra").gate(store), "no data at all comes first");
	}

	@Test
	void actionRowsOpenTheirPlaces() {
		TableStore store = new TableStore();
		for (String id : List.of("credits", "attribution", "licenses", "privacyStatement", "giveFeedback", "telemetryData", "accessibilityGuide"))
			model.byId(id).act(store);
		assertEquals(List.of(SettingStore.Place.CREDITS, SettingStore.Place.ATTRIBUTION, SettingStore.Place.LICENSES, SettingStore.Place.PRIVACY_STATEMENT,
			SettingStore.Place.FEEDBACK, SettingStore.Place.TELEMETRY_DATA, SettingStore.Place.ACCESSIBILITY_GUIDE), store.opened);
	}

	@Test
	void theSoundDeviceAndTextBackgroundReadBack() {
		TableStore store = new TableStore();
		Setting device = model.byId("soundDevice");
		assertEquals(3, device.choices(store).size());
		device.choose(store, 2);
		assertEquals(2, device.value(store));
		device.reset(store);
		assertEquals(0, store.soundDevice, "Reset section puts back the system's default device");
		Setting background = model.byId("textBackground");
		assertEquals(0, background.value(store), "chat only, the game's default, is the first choice");
		background.choose(store, 1);
		assertEquals(0, store.get(GameOption.TEXT_BACKGROUND_CHAT_ONLY), "everywhere");
	}

	@Test
	void aSharedKeyIsSaidInWords() {
		assertNull(KeyClash.words(List.of()));
		assertEquals(Text.of("aetheris.settings.keys.clash.one", Text.of("key.sprint")), KeyClash.words(List.of(Text.of("key.sprint"))));
		assertEquals(Text.of("aetheris.settings.keys.clash.many", Text.of("key.sprint"), 2),
			KeyClash.words(List.of(Text.of("key.sprint"), Text.of("key.zoom"), Text.of("key.drop"))));
	}

	@Test
	void searchFindsEveryWordWhateverTheCase() {
		assertTrue(SettingsSearch.matches("chat", "Chat text opacity", "How solid chat's words are."));
		assertTrue(SettingsSearch.matches("  OPACITY   chat ", "Chat text opacity", ""));
		assertTrue(SettingsSearch.matches("solid", "Chat text opacity", "How solid chat's words are."), "the description counts");
		assertFalse(SettingsSearch.matches("chat volume", "Chat text opacity", "How solid chat's words are."), "every word must be there");
		assertTrue(SettingsSearch.matches("", "anything"));
	}

	@Test
	void theGamesOwnMenusKeepOnlyTheVideoSettingsAndTheSwitch() {
		for (Section section : Section.values())
			assertEquals(section.group == SectionGroup.VIDEO || section == Section.MENUS, section.shownWithTheGamesMenus(), section.name());
		assertNotNull(model.byId("menus"));
	}
}
