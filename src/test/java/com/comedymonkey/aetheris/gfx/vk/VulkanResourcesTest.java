package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.vk.VulkanResources.Owner;
import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * The Vulkan device's bookkeeping, without a graphics card: what "letting go" means is a note in a list here, where on
 * the device it is the Vulkan call that destroys the object.
 */
class VulkanResourcesTest {
	private final List<String> letGo = new ArrayList<>();
	private final VulkanResources resources = new VulkanResources();

	private VulkanResources.Entry add(String label, Owner owner) {
		return resources.add("buffer", label, 0, null, owner, () -> letGo.add(label));
	}

	@Test
	void closingTwiceLetsGoOnce() {
		VulkanResources.Entry entry = add("staging", Owner.CALLER);
		assertTrue(entry.isOpen());
		entry.release();
		entry.release();
		assertEquals(List.of("staging"), letGo);
		assertFalse(entry.isOpen());
		assertEquals(0, resources.openCount());
		assertTrue(resources.closeAll().isEmpty(), "a closed object is not reported again when the device closes");
		assertEquals(List.of("staging"), letGo, "nor let go of twice");
	}

	@Test
	void closingTheDeviceLetsGoOfWhatIsLeftNewestFirstAndNamesWhatItsUsersForgot() {
		add("image", Owner.CALLER);
		add("pipeline layout", Owner.DEVICE);
		VulkanResources.Entry closed = add("staging", Owner.CALLER);
		add("pipeline", Owner.DEVICE);
		add("view of the image", Owner.CALLER);
		closed.release();

		List<String> wrong = resources.closeAll();

		assertEquals(List.of("staging", "view of the image", "pipeline", "pipeline layout", "image"), letGo,
			"a view goes before its image and a pipeline before its layout: the reverse of the order made");
		assertEquals(List.of("buffer \"view of the image\" was never closed", "buffer \"image\" was never closed"), wrong,
			"what the device keeps for itself is its own to let go of, and is not a leak");
		assertEquals(0, resources.openCount());
	}

	@Test
	void aDeviceWhoseUsersClosedEverythingReportsNothing() {
		VulkanResources.Entry a = add("a", Owner.CALLER), b = add("b", Owner.CALLER);
		add("kept", Owner.DEVICE);
		b.release();
		a.release();
		assertTrue(resources.closeAll().isEmpty());
		assertEquals(List.of("b", "a", "kept"), letGo);
	}

	@Test
	void anObjectThatFailsToGoIsReportedAndTheRestStillGo() {
		add("first", Owner.DEVICE);
		resources.add("fence", "broken", 0, null, Owner.DEVICE, () -> {
			throw new IllegalStateException("device lost");
		});
		add("last", Owner.DEVICE);

		List<String> wrong = resources.closeAll();

		assertEquals(List.of("last", "first"), letGo);
		assertEquals(1, wrong.size());
		assertTrue(wrong.get(0).startsWith("fence \"broken\" could not be let go of"), wrong.get(0));
		assertTrue(wrong.get(0).contains("device lost"), wrong.get(0));
	}

	@Test
	void nothingCanBeMadeOnAClosedDevice() {
		resources.closeAll();
		assertThrows(IllegalStateException.class, () -> add("too late", Owner.CALLER));
	}

	@Test
	void memoryIsCountedWhileOpenAndNamedWithItsPurpose() {
		VulkanResources.Entry slab = resources.add("buffer", "slab", 128L << 20, MemoryCategory.MESH, Owner.CALLER, () -> {});
		resources.add("image view", "rays", 0, null, Owner.CALLER, () -> {});
		assertEquals(128L << 20, resources.openBytes());
		assertEquals(List.of("buffer \"slab\" (134,217,728 bytes of mesh)", "image view \"rays\""), resources.describeOpen());
		slab.release();
		assertEquals(0, resources.openBytes());
		assertEquals(1, resources.openCount());
	}
}
