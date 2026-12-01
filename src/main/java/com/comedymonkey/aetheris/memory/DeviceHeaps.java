package com.comedymonkey.aetheris.memory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * What the driver says of the video memory heaps, for the report beside the engine's own counts (MemoryBudget, which
 * counts only what the engine asked for): for each open Vulkan device whose card offers VK_EXT_memory_budget, each heap's
 * budget (how much this process may use of it before the driver starts moving things out) and its usage by this process,
 * both the driver's estimates. The devices register here as they open and leave as they close; nothing here names Vulkan,
 * so the report can ask with or without it.
 */
public final class DeviceHeaps {
	/** One heap, as the driver last said: its budget and this process's usage, in bytes, and whether it is the card's own memory. */
	public record Heap(long budgetBytes, long usageBytes, boolean onCard) {}

	private record Device(String name, Supplier<List<Heap>> heaps) {}

	private static final List<Device> DEVICES = new CopyOnWriteArrayList<>();

	private DeviceHeaps() {}

	/**
	 * Adds an open device's heaps to the report, asked each time the report is made, until the returned handle is closed.
	 *
	 * @param name  what the device is called in the report (its card's name)
	 * @param heaps the heaps as the driver says now; asked on the thread that makes the report
	 */
	public static AutoCloseable register(String name, Supplier<List<Heap>> heaps) {
		Device device = new Device(name, heaps);
		DEVICES.add(device);
		return () -> DEVICES.remove(device);
	}

	/** One line for each open device that reports its heaps, none when there is none. */
	public static List<String> lines() {
		List<String> lines = new ArrayList<>();
		for (Device device : DEVICES) {
			List<Heap> heaps;
			try {
				heaps = device.heaps().get();
			} catch (RuntimeException e) {
				continue;
			}
			if (!heaps.isEmpty())
				lines.add(line(device.name(), heaps));
		}
		return lines;
	}

	/** A device's heaps in words: each heap's usage of its budget in MB, the card's own marked, those with none left out. */
	static String line(String name, List<Heap> heaps) {
		StringBuilder line = new StringBuilder("driver's heaps (Vulkan, ").append(name).append("):");
		boolean first = true;
		for (int i = 0; i < heaps.size(); i++) {
			Heap heap = heaps.get(i);
			if (heap.budgetBytes() <= 0 && heap.usageBytes() <= 0)
				continue;
			line.append(first ? " " : "; ").append(String.format(Locale.ROOT, "heap %d%s %,d of %,d MB", i, heap.onCard() ? " (card)" : "", heap.usageBytes() >> 20,
				heap.budgetBytes() >> 20));
			first = false;
		}
		return line.toString();
	}
}
