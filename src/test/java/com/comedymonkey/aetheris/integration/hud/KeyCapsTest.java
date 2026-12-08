package com.comedymonkey.aetheris.integration.hud;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/** A tutorial's words cut into words and key caps, as the game's translations place their keys. */
class KeyCapsTest {
	private static List<KeyCaps.Segment> parse(String format, Object... arguments) {
		return KeyCaps.parse(format, arguments, argument -> argument instanceof String text && text.startsWith("KEY:"),
			argument -> argument.toString().replace("KEY:", ""));
	}

	@Test
	void aKeyInTheMiddleIsACap() {
		assertEquals(List.of(new KeyCaps.Segment("Hold ", false), new KeyCaps.Segment("Left Button", true)), parse("Hold %s", "KEY:Left Button"));
	}

	@Test
	void theMovementKeysAreFourCapsBetweenWords() {
		assertEquals(List.of(new KeyCaps.Segment("Move with ", false), new KeyCaps.Segment("W", true), new KeyCaps.Segment(", ", false), new KeyCaps.Segment("A", true),
			new KeyCaps.Segment(", ", false), new KeyCaps.Segment("S", true), new KeyCaps.Segment(" and ", false), new KeyCaps.Segment("D", true)),
			parse("Move with %s, %s, %s and %s", "KEY:W", "KEY:A", "KEY:S", "KEY:D"));
	}

	@Test
	void numberedPlacesTakeTheirOwnArgument() {
		assertEquals(List.of(new KeyCaps.Segment("E", true), new KeyCaps.Segment(" opens it, not ", false), new KeyCaps.Segment("Q", true)),
			parse("%2$s opens it, not %1$s", "KEY:Q", "KEY:E"));
	}

	@Test
	void anArgumentThatIsNoKeyIsWords() {
		assertEquals(List.of(new KeyCaps.Segment("Craft 4 planks", false)), parse("Craft %s planks", 4));
	}

	@Test
	void aPercentSignAndAMissingArgument() {
		assertEquals(List.of(new KeyCaps.Segment("50% done ", false)), parse("50%% done %s"));
	}
}
