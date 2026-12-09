package com.comedymonkey.aetheris.integration.settings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.ObjIntConsumer;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * One row of the settings screen: a dropdown, a checkbox or a slider, what it shows, how its choice is read from the
 * store and written back, and when it is greyed and why. A row's name is aetheris.settings.<id> in the language file, its
 * one line of description aetheris.settings.<id>.desc.
 * <p>
 * Most dropdowns stand for one or more of the config's values together: each choice pins some of them ({@link Pin}),
 * the choice shown is the first whose pinned values the config holds, and none (values set by hand in the config file)
 * shows as Custom. Choosing writes the pinned values and leaves the rest as they were.
 */
public final class Setting {
	public enum Kind {
		CHOICE, TOGGLE, SLIDER,
		/** The quality slider, drawn by the screen from QualityPresets. */
		QUALITY,
		/** The quality slider's checklist of features, drawn by the screen from QualityPresets. */
		FEATURES,
		/** A button on the row's right that does something (opens a link, the credits, a folder). */
		ACTION,
		/** The key binds, a row for each of the game's and the mods' keys, drawn by the screen (KeyBindRows). */
		KEYS,
		/** The languages, a row for each, drawn by the screen. */
		LANGUAGES,
		/** The resource packs as two lists, available and selected, drawn by the screen (PackLists). */
		PACKS,
		/** The buttons other mods add to the game's Options screen, placed by the screen. */
		MOD_BUTTONS
	}

	/** A dropdown's choice that stands for these config values. */
	public record Pin(Text label, Map<ModConfigSpec.ConfigValue<?>, Object> values) {
		public static Pin of(Text label, Object... valuesAndSettings) {
			Map<ModConfigSpec.ConfigValue<?>, Object> values = new LinkedHashMap<>();
			for (int i = 0; i < valuesAndSettings.length; i += 2)
				values.put((ModConfigSpec.ConfigValue<?>) valuesAndSettings[i], valuesAndSettings[i + 1]);
			return new Pin(label, values);
		}

		boolean holds(SettingStore store) {
			for (Map.Entry<ModConfigSpec.ConfigValue<?>, Object> value : values.entrySet())
				if (!Objects.equals(store.get(value.getKey()), value.getValue()))
					return false;
			return true;
		}

		@SuppressWarnings("unchecked")
		void write(SettingStore store) {
			for (Map.Entry<ModConfigSpec.ConfigValue<?>, Object> value : values.entrySet())
				store.set((ModConfigSpec.ConfigValue<Object>) value.getKey(), value.getValue());
		}
	}

	/** What Custom reads as: a dropdown whose config values match none of its choices. */
	public static final int CUSTOM = -1;

	public final String id;
	public final Section section;
	public final Kind kind;
	/** The heading this row sits under in its section (aetheris.settings.group.<group>), or null. */
	private String group;
	private final Function<SettingStore, List<Text>> choices;
	private final ToIntFunction<SettingStore> read;
	private final ObjIntConsumer<SettingStore> write;
	private Function<SettingStore, Text> gate = store -> null;
	private BiFunction<SettingStore, Integer, Text> choiceGate = (store, choice) -> null;
	private Predicate<SettingStore> shown = store -> true;
	private Consumer<SettingStore> reset;
	private final int min, max, step;
	private final IntFunction<Text> valueText;
	private boolean applyOnRelease;
	/** What Custom shows: the value itself where there is one to show, such as "Custom (97 chunks)". */
	private Function<SettingStore, Text> custom = store -> Text.of("aetheris.settings.custom");
	/** The config values this row writes, for Reset section and the tests. */
	private final Set<ModConfigSpec.ConfigValue<?>> writes = new LinkedHashSet<>();
	/** Other sections the row is shown in as well (the Accessibility section gathers rows from the rest, as the game's screen does). */
	private final Set<Section> alsoIn = new LinkedHashSet<>();
	/** What an action row's button does. */
	private Consumer<SettingStore> act = store -> {};

	private Setting(String id, Section section, Kind kind, Function<SettingStore, List<Text>> choices, ToIntFunction<SettingStore> read,
		ObjIntConsumer<SettingStore> write, int min, int max, int step, IntFunction<Text> valueText) {
		this.id = id;
		this.section = section;
		this.kind = kind;
		this.choices = choices;
		this.read = read;
		this.write = write;
		this.min = min;
		this.max = max;
		this.step = step;
		this.valueText = valueText;
	}

	// ---- making rows

	/** A checkbox for one of the config's switches. */
	public static Setting toggle(Section section, String id, ModConfigSpec.BooleanValue value) {
		Setting made = new Setting(id, section, Kind.TOGGLE, null, store -> store.get(value) ? 1 : 0, (store, on) -> store.set(value, on != 0), 0, 1, 1, null);
		made.writes.add(value);
		return made;
	}

	/** A checkbox for one of the game's options. */
	public static Setting toggle(Section section, String id, GameOption option) {
		Setting made = new Setting(id, section, Kind.TOGGLE, null, store -> store.get(option) != 0 ? 1 : 0, (store, on) -> store.set(option, on), 0, 1, 1, null);
		made.reset = store -> store.set(option, option.defaultValue);
		return made;
	}

	/** A checkbox read and written by hand. */
	public static Setting toggle(Section section, String id, Predicate<SettingStore> read, ObjIntConsumer<SettingStore> write) {
		return new Setting(id, section, Kind.TOGGLE, null, store -> read.test(store) ? 1 : 0, write, 0, 1, 1, null);
	}

	/** A dropdown whose choices each pin some of the config's values. */
	public static Setting pinned(Section section, String id, Pin... pins) {
		List<Pin> list = List.of(pins);
		List<Text> labels = list.stream().map(Pin::label).toList();
		Setting made = new Setting(id, section, Kind.CHOICE, store -> labels, store -> {
			for (int i = 0; i < list.size(); i++)
				if (list.get(i).holds(store))
					return i;
			return CUSTOM;
		}, (store, choice) -> list.get(choice).write(store), 0, list.size() - 1, 1, null);
		for (Pin pin : list)
			made.writes.addAll(pin.values().keySet());
		return made;
	}

	/** A dropdown over one of the config's numbers, each choice one value of it. */
	public static Setting steps(Section section, String id, ModConfigSpec.IntValue value, int[] steps, IntFunction<Text> label) {
		Pin[] pins = new Pin[steps.length];
		for (int i = 0; i < steps.length; i++)
			pins[i] = Pin.of(label.apply(steps[i]), value, steps[i]);
		Setting made = pinned(section, id, pins);
		made.custom = store -> Text.of("aetheris.settings.customValue", label.apply(store.get(value)));
		return made;
	}

	/** A dropdown over one of the game's options, each choice one value of it. */
	public static Setting steps(Section section, String id, GameOption option, int[] steps, IntFunction<Text> label) {
		List<Text> labels = new ArrayList<>();
		for (int step : steps)
			labels.add(label.apply(step));
		Setting made = new Setting(id, section, Kind.CHOICE, store -> labels, store -> {
			int now = store.get(option);
			for (int i = 0; i < steps.length; i++)
				if (steps[i] == now)
					return i;
			return CUSTOM;
		}, (store, choice) -> store.set(option, steps[choice]), 0, steps.length - 1, 1, null);
		made.reset = store -> store.set(option, option.defaultValue);
		made.custom = store -> Text.of("aetheris.settings.customValue", label.apply(store.get(option)));
		return made;
	}

	/** A dropdown read and written by hand. */
	public static Setting choice(Section section, String id, Function<SettingStore, List<Text>> choices, ToIntFunction<SettingStore> read,
		ObjIntConsumer<SettingStore> write) {
		return new Setting(id, section, Kind.CHOICE, choices, read, write, 0, 0, 1, null);
	}

	/** A row with a button on its right, which does this. */
	public static Setting action(Section section, String id, Consumer<SettingStore> act) {
		Setting made = new Setting(id, section, Kind.ACTION, null, store -> 0, (store, value) -> {}, 0, 0, 1, null);
		made.act = act;
		made.reset = store -> {};
		return made;
	}

	/** A row the screen draws itself (the quality slider and its checklist). */
	public static Setting special(Section section, String id, Kind kind) {
		return new Setting(id, section, kind, null, store -> 0, (store, value) -> {}, 0, 0, 1, null);
	}

	/** A slider over one of the game's options. */
	public static Setting slider(Section section, String id, GameOption option, int min, int max, int step, IntFunction<Text> valueText) {
		Setting made = new Setting(id, section, Kind.SLIDER, null, store -> store.get(option), (store, to) -> store.set(option, to), min, max, step, valueText);
		made.reset = store -> store.set(option, option.defaultValue);
		return made;
	}

	/** A slider over one of the config's numbers. */
	public static Setting slider(Section section, String id, ModConfigSpec.IntValue value, int min, int max, int step, IntFunction<Text> valueText) {
		Setting made = new Setting(id, section, Kind.SLIDER, null, store -> store.get(value), (store, to) -> store.set(value, to), min, max, step, valueText);
		made.writes.add(value);
		return made;
	}

	// ---- what a row is besides

	/** Greyed while this gives a reason, which the row shows. */
	public Setting gate(Function<SettingStore, Text> reason) {
		Function<SettingStore, Text> before = gate;
		gate = store -> {
			Text first = before.apply(store);
			return first != null ? first : reason.apply(store);
		};
		return this;
	}

	/** A choice of the dropdown greyed while this gives a reason for it. */
	public Setting choiceGate(BiFunction<SettingStore, Integer, Text> reason) {
		choiceGate = reason;
		return this;
	}

	/** Shown only while this holds, and everything asked before it (rows for other mods' things, shown only with those mods; rows of what Vulkan does, shown only in Aetheris - Vulkan). */
	public Setting shownWhen(Predicate<SettingStore> when) {
		Predicate<SettingStore> before = shown;
		shown = store -> before.test(store) && when.test(store);
		return this;
	}

	/** Also shown in these sections. */
	public Setting alsoIn(Section... sections) {
		alsoIn.addAll(List.of(sections));
		return this;
	}

	public Setting group(String key) {
		group = key;
		return this;
	}

	/** What Reset section does, for a row read and written by hand. */
	public Setting resetBy(Consumer<SettingStore> how) {
		reset = how;
		return this;
	}

	/** Also writes these config values (for a row read and written by hand), which Reset section puts back. */
	public Setting writes(ModConfigSpec.ConfigValue<?>... values) {
		writes.addAll(List.of(values));
		return this;
	}

	/** A slider that changes nothing until it is let go, because each change is costly or moves the screen. */
	public Setting applyOnRelease() {
		applyOnRelease = true;
		return this;
	}

	// ---- reading

	public String nameKey() {
		return "aetheris.settings." + id;
	}

	public String descriptionKey() {
		return "aetheris.settings." + id + ".desc";
	}

	public String group() {
		return group;
	}

	public List<Text> choices(SettingStore store) {
		return choices == null ? List.of() : choices.apply(store);
	}

	/** The dropdown's choice ({@link #CUSTOM} for none), the checkbox's 1 or 0, the slider's value. */
	public int value(SettingStore store) {
		return read.applyAsInt(store);
	}

	public void choose(SettingStore store, int value) {
		if (kind == Kind.SLIDER)
			value = Math.max(min, Math.min(max, value));
		write.accept(store, value);
	}

	/** Why the row is greyed, or null when it is not. */
	public Text gate(SettingStore store) {
		return gate.apply(store);
	}

	/** Why the dropdown's choice is greyed, or null when it is not. */
	public Text choiceGate(SettingStore store, int choice) {
		return choiceGate.apply(store, choice);
	}

	/** Whether the row is in the section, as its own or shown there as well. */
	public boolean in(Section shownIn) {
		return section == shownIn || alsoIn.contains(shownIn);
	}

	/** Presses an action row's button. */
	public void act(SettingStore store) {
		act.accept(store);
	}

	public boolean shown(SettingStore store) {
		return shown.test(store);
	}

	public int min() {
		return min;
	}

	public int max() {
		return max;
	}

	public int step() {
		return step;
	}

	public boolean appliesOnRelease() {
		return applyOnRelease;
	}

	/** What the dropdown shows when its value matches none of its choices. */
	public Text customText(SettingStore store) {
		return custom.apply(store);
	}

	/** The slider's value as shown. */
	public Text valueText(int value) {
		return valueText.apply(value);
	}

	public Set<ModConfigSpec.ConfigValue<?>> writes() {
		return writes;
	}

	/** Puts the row back to its default: its config values, or the game's option, or as the row says. */
	@SuppressWarnings("unchecked")
	public void reset(SettingStore store) {
		if (reset != null) {
			reset.accept(store);
			return;
		}
		for (ModConfigSpec.ConfigValue<?> value : writes)
			store.set((ModConfigSpec.ConfigValue<Object>) value, value.getDefault());
	}
}
