package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * Review VK7: work made aside (a start of DLSS's) alone touches the shared Vulkan device and NGX while it runs. Every
 * other thread that asks the share anything waits for it; its own thread does not, or it would wait for itself.
 */
class VulkanDevicesAsideTest {
	@Test
	void otherThreadsWaitForTheWorkAsideAndItsOwnDoesNot() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		CompletableFuture<String> done = VulkanDevices.aside("test aside", () -> {
			// (its own thread does not wait for itself)
			VulkanDevices.settle();
			assertTrue(release.await(10, TimeUnit.SECONDS));
			return "made";
		});
		assertTrue(VulkanDevices.busyAside());
		assertEquals("DLSS, starting", VulkanDevices.users(), "the report does not wait");
		CompletableFuture<Boolean> waited = CompletableFuture.supplyAsync(() -> {
			VulkanDevices.settle();
			return !VulkanDevices.busyAside();
		});
		Thread.sleep(50);
		assertFalse(waited.isDone(), "another thread waits while the work runs");
		release.countDown();
		assertTrue(waited.get(10, TimeUnit.SECONDS), "and goes on once it is done");
		assertEquals("made", done.get(10, TimeUnit.SECONDS));
		assertFalse(VulkanDevices.busyAside());
		VulkanDevices.settle();
	}

	@Test
	void whatTheWorkThrowsIsForWhoeverStartedIt() {
		CompletableFuture<Object> done = VulkanDevices.aside("test aside", () -> {
			throw new IllegalStateException("refused");
		});
		VulkanDevices.settle();
		assertFalse(VulkanDevices.busyAside());
		java.util.concurrent.ExecutionException thrown = org.junit.jupiter.api.Assertions.assertThrows(java.util.concurrent.ExecutionException.class,
			() -> done.get(10, TimeUnit.SECONDS));
		assertEquals("refused", thrown.getCause().getMessage());
	}
}
