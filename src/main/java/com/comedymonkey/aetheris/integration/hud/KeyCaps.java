package com.comedymonkey.aetheris.integration.hud;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.TranslatableContents;

/**
 * A tutorial message's words cut into plain words and keys, so each key can be drawn as a key cap: the game's tutorial
 * says "Hold %s" with the attack key as a key bind (Tutorial.key), and the card draws "Hold" and a cap with "Left Button"
 * on it. A message with no keys is one run of words.
 */
final class KeyCaps {
	/** A run of words, or one key's name. */
	record Segment(String text, boolean key) {}

	/** The game's own pattern for a translation's places (TranslatableContents): %s, %1$s, and %% for a percent sign. */
	private static final Pattern PLACE = Pattern.compile("%(?:(\\d+)\\$)?([A-Za-z%]|$)");

	private KeyCaps() {}

	/** A message's runs of words and keys. */
	static List<Segment> segments(Component message) {
		List<Segment> out = new ArrayList<>();
		add(message, out);
		return merge(out);
	}

	private static void add(Component component, List<Segment> out) {
		if (component.getContents() instanceof TranslatableContents words) {
			String format = Language.getInstance().getOrDefault(words.getKey(), words.getFallback() != null ? words.getFallback() : words.getKey());
			out.addAll(parse(format, words.getArgs(), KeyCaps::isKey, argument -> argument instanceof Component part ? part.getString() : String.valueOf(argument)));
		} else if (component.getContents() instanceof KeybindContents)
			out.add(new Segment(component.getString(), true));
		else {
			StringBuilder own = new StringBuilder();
			component.getContents().visit(text -> {
				own.append(text);
				return Optional.empty();
			});
			if (!own.isEmpty())
				out.add(new Segment(own.toString(), false));
		}
		if (!(component.getContents() instanceof KeybindContents))
			for (Component sibling : component.getSiblings())
				add(sibling, out);
	}

	private static boolean isKey(Object argument) {
		return argument instanceof Component part && part.getContents() instanceof KeybindContents;
	}

	/** A translation's words with its places filled: a place holding a key becomes a key, the rest words. */
	static List<Segment> parse(String format, Object[] arguments, Predicate<Object> isKey, Function<Object, String> text) {
		List<Segment> out = new ArrayList<>();
		Matcher place = PLACE.matcher(format);
		int at = 0, next = 0;
		while (place.find()) {
			if (place.start() > at)
				out.add(new Segment(format.substring(at, place.start()), false));
			at = place.end();
			String kind = place.group(2);
			if ("%".equals(kind)) {
				out.add(new Segment("%", false));
				continue;
			}
			if (!"s".equals(kind)) {
				// not a place the game fills: kept as written
				out.add(new Segment(place.group(), false));
				continue;
			}
			int index = place.group(1) != null ? Integer.parseInt(place.group(1)) - 1 : next++;
			if (index < 0 || index >= arguments.length)
				continue;
			Object argument = arguments[index];
			out.add(new Segment(text.apply(argument), isKey.test(argument)));
		}
		if (at < format.length())
			out.add(new Segment(format.substring(at), false));
		return merge(out);
	}

	/** Runs of words side by side as one; keys kept apart. */
	private static List<Segment> merge(List<Segment> segments) {
		List<Segment> out = new ArrayList<>();
		for (Segment segment : segments) {
			if (segment.text().isEmpty())
				continue;
			int last = out.size() - 1;
			if (!segment.key() && last >= 0 && !out.get(last).key())
				out.set(last, new Segment(out.get(last).text() + segment.text(), false));
			else
				out.add(segment);
		}
		return out;
	}
}
