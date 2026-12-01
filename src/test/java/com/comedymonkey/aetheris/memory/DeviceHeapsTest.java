package com.comedymonkey.aetheris.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/** The driver's heaps in the report (VK_EXT_memory_budget), beside the engine's own counts. */
class DeviceHeapsTest {
	private static final long MB = 1L << 20;

	@Test
	void eachHeapIsItsUsageOfItsBudgetTheCardsMarked() {
		String line = DeviceHeaps.line("RTX", List.of(new DeviceHeaps.Heap(30_000 * MB, 1_234 * MB, true), new DeviceHeaps.Heap(0, 0, false),
			new DeviceHeaps.Heap(16_000 * MB, 300 * MB, false)));
		assertEquals("driver's heaps (Vulkan, RTX): heap 0 (card) 1,234 of 30,000 MB; heap 2 300 of 16,000 MB", line, "a heap with nothing in it is left out");
	}

	@Test
	void aDeviceIsReportedWhileItIsOpenAndOneThatCannotSayIsLeftOut() throws Exception {
		int before = DeviceHeaps.lines().size();
		AutoCloseable open = DeviceHeaps.register("one", () -> List.of(new DeviceHeaps.Heap(8 * MB, 2 * MB, true)));
		AutoCloseable failing = DeviceHeaps.register("two", () -> {
			throw new IllegalStateException("closed under the report");
		});
		List<String> lines = DeviceHeaps.lines();
		assertEquals(before + 1, lines.size());
		assertTrue(lines.contains("driver's heaps (Vulkan, one): heap 0 (card) 2 of 8 MB"), lines.toString());
		open.close();
		failing.close();
		assertEquals(before, DeviceHeaps.lines().size(), "gone once closed");
	}
}
