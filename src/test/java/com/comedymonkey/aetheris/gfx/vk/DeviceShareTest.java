package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class DeviceShareTest {
	private static final VulkanDevice.Extensions NGX = new VulkanDevice.Extensions(List.of("VK_KHR_get_physical_device_properties2"),
		List.of("VK_NVX_binary_import", "VK_NVX_image_view_handle"));
	private static final VulkanDevice.Extensions MORE = new VulkanDevice.Extensions(List.of(), List.of("VK_NV_optical_flow"));

	/** A device that is only what it was made with, and whether it is closed. */
	private static final class Fake {
		final VulkanDevice.Extensions with;
		boolean closed;

		Fake(VulkanDevice.Extensions with) {
			this.with = with;
		}
	}

	private final List<String> events = new ArrayList<>();
	private final List<Fake> made = new ArrayList<>();
	private final DeviceShare<Fake> share = new DeviceShare<>(wanted -> {
		Fake device = new Fake(wanted);
		made.add(device);
		events.add("made " + wanted.device().size());
		return device;
	}, device -> {
		device.closed = true;
		events.add("closed");
	});

	private DeviceShare.Holder holder(String name) {
		return () -> events.add(name + " lets go");
	}

	@Test
	void oneUserGetsADeviceWithWhatItAskedForAndTheLastToGoClosesIt() {
		Fake device = share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertTrue(device.with.covers(VulkanDevice.Extensions.PRESENTATION));
		assertEquals(List.of("presenting"), share.users());
		share.release("presenting");
		assertTrue(device.closed);
		assertNull(share.device());
		assertEquals(VulkanDevice.Extensions.NONE, share.made());
	}

	@Test
	void aSecondUserAskingForWhatTheDeviceHasSharesItWithoutAnyoneLettingGo() {
		Fake first = share.take("DLSS", NGX.with(VulkanDevice.Extensions.PRESENTATION), holder("DLSS"));
		Fake second = share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertSame(first, second);
		assertEquals(List.of("made 3"), events);
		share.release("DLSS");
		assertTrue(!first.closed, "presenting still holds it");
		share.release("presenting");
		assertTrue(first.closed);
	}

	@Test
	void askingForMoreMakesTheDeviceAgainWithEverythingAndTellsTheOthersToLetGoFirst() {
		Fake first = share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		Fake second = share.take("DLSS", NGX, holder("DLSS"));
		// the others let go, then the old device closes, then the new one is made with both lists
		assertEquals(List.of("made 1", "presenting lets go", "closed", "made 3"), events);
		assertTrue(first.closed);
		assertTrue(second.with.covers(VulkanDevice.Extensions.PRESENTATION));
		assertTrue(second.with.covers(NGX));
		// presenting, taking the device up again, finds the new one and nobody lets go
		events.clear();
		assertSame(second, share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting")));
		assertEquals(List.of(), events);
	}

	@Test
	void theSameUserAskingForMoreAgainKeepsOnlyItsNewerAskingAndIsNotToldToLetGo() {
		share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		share.take("DLSS", NGX, holder("DLSS"));
		events.clear();
		Fake third = share.take("presenting", VulkanDevice.Extensions.PRESENTATION.with(MORE), holder("presenting"));
		assertEquals(List.of("DLSS lets go", "closed", "made 4"), events);
		assertTrue(third.with.covers(MORE) && third.with.covers(NGX));
	}

	@Test
	void aDeviceThatCannotBeMadeDropsTheAskingUserAndLeavesTheOthersToHaveOneMadeWithoutIt() {
		RuntimeException refused = new IllegalStateException("the card does not offer VK_NV_optical_flow");
		DeviceShare<Fake> strict = new DeviceShare<>(wanted -> {
			if (wanted.device().contains("VK_NV_optical_flow"))
				throw refused;
			return new Fake(wanted);
		}, device -> device.closed = true);
		Fake before = strict.take("presenting", VulkanDevice.Extensions.PRESENTATION, () -> {});
		assertSame(refused, assertThrows(IllegalStateException.class, () -> strict.take("frame generation", MORE, () -> {})));
		assertTrue(before.closed, "the old device went before the new one was tried for");
		assertNull(strict.device());
		assertEquals(List.of("presenting"), strict.users());
		Fake after = strict.take("presenting", VulkanDevice.Extensions.PRESENTATION, () -> {});
		assertTrue(!after.with.covers(MORE));
	}

	@Test
	void whatUsersShareIsMadeOnceForEachDeviceAndClosedBeforeIt() throws Exception {
		share.take("DLSS", NGX, holder("DLSS"));
		AutoCloseable ngx = () -> events.add("NGX shut down");
		int[] makings = {0};
		DeviceShare.Maker<Fake, AutoCloseable, RuntimeException> maker = device -> {
			makings[0]++;
			return ngx;
		};
		assertSame(ngx, share.shared("NGX", AutoCloseable.class, maker));
		assertSame(ngx, share.shared("NGX", AutoCloseable.class, maker));
		assertEquals(1, makings[0]);
		events.clear();
		// made again for presenting's sake: NGX goes before the old device closes, and is made afresh on the new one
		share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertEquals(List.of("DLSS lets go", "NGX shut down", "closed", "made 3"), events);
		share.shared("NGX", AutoCloseable.class, maker);
		assertEquals(2, makings[0]);
		events.clear();
		share.release("DLSS");
		share.release("presenting");
		assertEquals(List.of("NGX shut down", "closed"), events);
	}

	@Test
	void makingTheDeviceAnewTellsEveryUserToLetGoClosesWhatIsSharedAndLeavesTheirPlaces() {
		// nothing to make anew before there is a device
		share.makeAnew();
		assertEquals(List.of(), events);
		Fake first = share.take("DLSS", NGX.with(VulkanDevice.Extensions.PRESENTATION), holder("DLSS"));
		share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		AutoCloseable ngx = () -> events.add("NGX shut down");
		assertNull(share.kept("NGX", AutoCloseable.class));
		share.shared("NGX", AutoCloseable.class, device -> ngx);
		assertSame(ngx, share.kept("NGX", AutoCloseable.class));
		events.clear();
		share.makeAnew();
		assertEquals(List.of("DLSS lets go", "presenting lets go", "NGX shut down", "closed"), events);
		assertTrue(first.closed);
		assertNull(share.device());
		assertNull(share.kept("NGX", AutoCloseable.class));
		assertEquals(List.of("DLSS", "presenting"), share.users());
		// the next to take it has one made with everything both ask for, and neither is told to let go again
		events.clear();
		Fake second = share.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertTrue(second.with.covers(NGX.with(VulkanDevice.Extensions.PRESENTATION)));
		assertEquals(1, events.size());
		assertSame(second, share.take("DLSS", NGX.with(VulkanDevice.Extensions.PRESENTATION), holder("DLSS")));
	}

	@Test
	void sharingNeedsADeviceAndAUserTakingWhileLettingGoIsRefusedWithoutStoppingTheMaking() {
		assertThrows(IllegalStateException.class, () -> share.shared("NGX", AutoCloseable.class, device -> () -> {}));
		// (a user must take the device up again later, not from inside its letting go: that taking is refused, and the
		// refusal is logged, not thrown at the user whose taking made the device be made again)
		share.take("presenting", VulkanDevice.Extensions.PRESENTATION, () -> share.take("presenting", VulkanDevice.Extensions.PRESENTATION, () -> {}));
		Fake device = share.take("DLSS", NGX, () -> {});
		assertTrue(device.with.covers(NGX) && device.with.covers(VulkanDevice.Extensions.PRESENTATION));
		assertEquals(2, share.devicesMade());
	}

	/** A share whose devices are made with frame generation's extensions and the presenting ones asked ahead. */
	private DeviceShare<Fake> sharedAhead(VulkanDevice.Extensions refused, List<VulkanDevice.Extensions> ahead) {
		return new DeviceShare<>(wanted -> {
			if (!refused.equals(VulkanDevice.Extensions.NONE) && wanted.covers(refused)) {
				events.add("refused " + wanted.device().size());
				throw new IllegalStateException("the card does not offer " + refused.device());
			}
			Fake device = new Fake(wanted);
			made.add(device);
			events.add("made " + wanted.device().size());
			return device;
		}, device -> {
			device.closed = true;
			events.add("closed");
		}, () -> ahead.get(0));
	}

	@Test
	void whatIsAskedAheadMakesALaterUserFindTheDeviceReady() {
		VulkanDevice.Extensions generation = NGX.with(MORE).with(VulkanDevice.Extensions.PRESENTATION);
		DeviceShare<Fake> ahead = sharedAhead(VulkanDevice.Extensions.NONE, List.of(generation));
		// DLSS first, then frame generation switched on: presenting asks for NGX's extensions, the presenting ones and more
		Fake first = ahead.take("DLSS", NGX, holder("DLSS"));
		assertTrue(first.with.covers(generation), "made with what is asked ahead as well");
		assertEquals(generation, ahead.made());
		Fake second = ahead.take("presenting", generation, holder("presenting"));
		assertSame(first, second);
		assertEquals(List.of("made 4"), events, "nobody let go, and no device was made again");
		assertEquals(1, ahead.devicesMade());
	}

	@Test
	void withEveryLibraryAskedAheadTheDeviceIsMadeOnceInWhateverOrderItsUsersCome() {
		VulkanDevice.Extensions generation = NGX.with(MORE).with(VulkanDevice.Extensions.PRESENTATION);
		DeviceShare<Fake> ahead = sharedAhead(VulkanDevice.Extensions.NONE, List.of(generation));
		// presenting alone first, then DLSS switched on, then frame generation
		Fake first = ahead.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertSame(first, ahead.take("DLSS", NGX.with(VulkanDevice.Extensions.PRESENTATION), holder("DLSS")));
		assertSame(first, ahead.take("presenting", generation, holder("presenting")));
		assertEquals(List.of("made 4"), events, "nobody let go, and no device was made again");
	}

	@Test
	void aDeviceThatCannotHaveWhatIsAskedAheadIsMadeWithWhatItsUsersAskFor() {
		DeviceShare<Fake> ahead = sharedAhead(MORE, List.of(NGX.with(MORE)));
		Fake device = ahead.take("DLSS", NGX, holder("DLSS"));
		assertTrue(device.with.covers(NGX) && !device.with.covers(MORE));
		assertEquals(List.of("refused 3", "made 2"), events);
		assertEquals(NGX, ahead.made());
	}

	@Test
	void whatIsAskedAheadIsAskedAgainEachTimeADeviceIsMadeAndAFailureToSayIsNothing() {
		List<VulkanDevice.Extensions> said = new ArrayList<>(List.of(VulkanDevice.Extensions.NONE));
		DeviceShare<Fake> ahead = sharedAhead(VulkanDevice.Extensions.NONE, said);
		Fake first = ahead.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertEquals(VulkanDevice.Extensions.PRESENTATION, first.with);
		// a library of NVIDIA's arrives: the next device made, for whatever reason, has its extensions too
		said.set(0, MORE);
		ahead.makeAnew();
		Fake second = ahead.take("presenting", VulkanDevice.Extensions.PRESENTATION, holder("presenting"));
		assertTrue(second.with.covers(MORE));
		DeviceShare<Fake> failing = new DeviceShare<>(Fake::new, device -> {}, () -> {
			throw new IllegalStateException("no game folder");
		});
		assertEquals(NGX, failing.take("DLSS", NGX, holder("DLSS")).with);
	}

	@Test
	void extensionsTogetherNameEachOnceAndCoverBoth() {
		VulkanDevice.Extensions both = NGX.with(NGX).with(VulkanDevice.Extensions.PRESENTATION);
		assertEquals(List.of("VK_KHR_get_physical_device_properties2", "VK_KHR_surface", "VK_KHR_win32_surface"), both.instance());
		assertEquals(3, both.device().size());
		assertTrue(both.covers(NGX) && both.covers(VulkanDevice.Extensions.PRESENTATION) && both.presentation());
		assertTrue(!NGX.covers(both));
		assertTrue(VulkanDevice.Extensions.NONE.with(NGX).covers(NGX));
	}
}
