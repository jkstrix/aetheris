package com.comedymonkey.aetheris.gfx.vk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One Vulkan device for several users of it, made with every extension they ask for between them (docs/phases/12-frame-
 * generation.md, step 1). DLSS asks for NGX's extensions, presenting for a surface and a swapchain, frame generation for
 * NGX's and the presenting ones together; each takes the device from here and lets it go when done, and the device is
 * closed when the last has let go.
 * <p>
 * When a user asks for an extension the device was not made with, the device is made again with everything every user
 * asks for: first every other user is told to let go ({@link Holder#letGo}), which means closing, at once, everything
 * it made on the device; then the old device is closed, and the new one made. The users told to let go keep their place,
 * and take the device up again when they next need it, finding the new one. A user that takes the device holds nothing
 * made on it at that moment: it is taking it up.
 * <p>
 * To keep that from happening at all, whenever a device is made it is made, if it can be, with what is asked ahead
 * ({@link #DeviceShare(Factory, Closer, Supplier)}) as well: the extensions every user could come to ask for that are
 * known already (presenting's, and NGX's for each library of NVIDIA's already in its folder). A user that comes later
 * then finds them there, and nothing is made again nor NGX started again (review VK7). Extensions enabled and not used
 * cost nothing. A device that cannot be made with them is made with what the users ask for alone, as before.
 * <p>
 * Objects that several users share on one device (NGX's instance, which NVIDIA's library allows once per device) are
 * kept here too ({@link #shared}): made on the first asking, and closed before the device, newest first.
 * <p>
 * The device itself is of any type, so that all of this is tested without a graphics card. Not thread-safe: one thread.
 *
 * @param <D> the device
 */
public final class DeviceShare<D> {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");

	/** Makes a device with these extensions beyond those every device has. */
	public interface Factory<D> {
		D make(VulkanDevice.Extensions wanted);
	}

	/** Closes a device, everything still made on it with it. */
	public interface Closer<D> {
		void close(D device);
	}

	/** What a user does when the device it holds is about to be closed: let go of everything it made on it, now. */
	public interface Holder {
		void letGo();
	}

	/** Makes an object on a device for every user of it to share. */
	public interface Maker<D, T extends AutoCloseable, X extends Exception> {
		T make(D device) throws X;
	}

	private record Claim(VulkanDevice.Extensions wanted, Holder holder) {}

	private final Factory<D> factory;
	private final Closer<D> closer;
	private final Supplier<VulkanDevice.Extensions> ahead;
	private final Map<String, Claim> claims = new LinkedHashMap<>();
	private final Map<String, AutoCloseable> shared = new LinkedHashMap<>();
	private D device;
	private VulkanDevice.Extensions made = VulkanDevice.Extensions.NONE;
	private boolean remaking;
	private int devicesMade;

	public DeviceShare(Factory<D> factory, Closer<D> closer) {
		this(factory, closer, () -> VulkanDevice.Extensions.NONE);
	}

	/**
	 * @param ahead what to make each device with besides what its users ask for, if it can be: asked each time a device
	 *              is to be made, so that it may say more as libraries arrive; a throw from it is taken as nothing
	 */
	public DeviceShare(Factory<D> factory, Closer<D> closer, Supplier<VulkanDevice.Extensions> ahead) {
		this.factory = factory;
		this.closer = closer;
		this.ahead = ahead;
	}

	/**
	 * The device, made with at least these extensions, for {@code user} to make things on. Called again by the same user
	 * (after it was told to let go, or with other extensions) it replaces what that user asked for before.
	 *
	 * @param user   a name for the user, the same each time it takes the device
	 * @param holder told to let go whenever the device is to be made again for another user's sake
	 * @throws RuntimeException from the factory when the device cannot be made; this user's claim is then dropped, and
	 *                          every other user finds no device and has one made for it when it next takes one
	 * @throws LinkageError     likewise, when the Vulkan binding or the system's Vulkan is missing
	 */
	public D take(String user, VulkanDevice.Extensions wanted, Holder holder) {
		if (remaking)
			throw new IllegalStateException(user + " took the Vulkan device while it was being made again");
		claims.put(user, new Claim(wanted, holder));
		VulkanDevice.Extensions all = everything();
		if (device != null && made.covers(all))
			return device;
		remaking = true;
		try {
			if (device != null) {
				for (Map.Entry<String, Claim> other : new ArrayList<>(claims.entrySet()))
					if (!other.getKey().equals(user))
						letGo(other.getKey(), other.getValue().holder());
				closeDevice();
			}
			VulkanDevice.Extensions withAhead = all.with(askAhead());
			D madeNow = null;
			if (!all.covers(withAhead)) {
				try {
					madeNow = factory.make(withAhead);
					made = withAhead;
				} catch (RuntimeException e) {
					// (what is asked ahead must not keep away what the users ask for: made without it, and asked again next time)
					LOGGER.info("The Vulkan device could not be made with the extensions asked ahead ({}); made with what its users ask for alone", e.getMessage());
				}
			}
			if (madeNow == null) {
				try {
					madeNow = factory.make(all);
				} catch (RuntimeException | Error e) {
					claims.remove(user);
					throw e;
				}
				made = all;
			}
			device = madeNow;
			devicesMade++;
		} finally {
			remaking = false;
		}
		return device;
	}

	/** {@code user} has let go of everything it made on the device and wants it no longer. The last to go closes it. */
	public void release(String user) {
		claims.remove(user);
		if (claims.isEmpty() && device != null && !remaking)
			closeDevice();
	}

	/**
	 * The object shared under {@code key} on the device as it is now, made on the first asking. It is closed before the
	 * device whenever the device is closed or made again. Ask only while holding the device.
	 *
	 * @throws X from the maker; nothing is kept
	 */
	public <T extends AutoCloseable, X extends Exception> T shared(String key, Class<T> type, Maker<D, T, X> maker) throws X {
		if (device == null)
			throw new IllegalStateException(key + " was asked for with no Vulkan device made");
		AutoCloseable kept = shared.get(key);
		if (kept != null)
			return type.cast(kept);
		T madeNow = maker.make(device);
		shared.put(key, madeNow);
		return madeNow;
	}

	/** The object shared under {@code key} on the device as it is now, or null when none has been made on it. */
	public <T extends AutoCloseable> T kept(String key, Class<T> type) {
		return type.cast(shared.get(key));
	}

	/**
	 * Closes the device and what is shared on it, every user told to let go first and keeping its place: the next to take
	 * the device has one made anew, and what is shared is made anew on it at the next asking. For when a shared object
	 * must be started again (NGX, started before a library of NVIDIA's that it now needs was in its folder). Nothing
	 * happens when no device is made.
	 */
	public void makeAnew() {
		if (remaking)
			throw new IllegalStateException("the Vulkan device was to be made anew while it was being made again");
		if (device == null)
			return;
		remaking = true;
		try {
			for (Map.Entry<String, Claim> each : new ArrayList<>(claims.entrySet()))
				letGo(each.getKey(), each.getValue().holder());
			closeDevice();
		} finally {
			remaking = false;
		}
	}

	/** The device as it is now, or null when none is made. */
	public D device() {
		return device;
	}

	/** What the device was made with beyond what every device has; nothing when there is none. */
	public VulkanDevice.Extensions made() {
		return device == null ? VulkanDevice.Extensions.NONE : made;
	}

	/** Who holds the device or keeps a place for it, in the order they first took it. */
	public List<String> users() {
		return List.copyOf(claims.keySet());
	}

	/** How many devices have been made over the life of this share: one for each making again too. */
	public int devicesMade() {
		return devicesMade;
	}

	/** What to make a device with ahead of anyone asking for it; nothing when that cannot be found. */
	private VulkanDevice.Extensions askAhead() {
		try {
			VulkanDevice.Extensions asked = ahead.get();
			return asked == null ? VulkanDevice.Extensions.NONE : asked;
		} catch (RuntimeException | LinkageError e) {
			LOGGER.info("What to make the Vulkan device with ahead could not be found ({}); it is made with what its users ask for", e.toString());
			return VulkanDevice.Extensions.NONE;
		}
	}

	/** Every extension every user asks for, each once. */
	private VulkanDevice.Extensions everything() {
		VulkanDevice.Extensions all = VulkanDevice.Extensions.NONE;
		for (Claim claim : claims.values())
			all = all.with(claim.wanted());
		return all;
	}

	private static void letGo(String user, Holder holder) {
		try {
			holder.letGo();
		} catch (RuntimeException e) {
			// (the device is closed after this whatever the user left on it; the device names what was left in its report)
			LOGGER.warn("{} did not let go of the Vulkan device cleanly: {}", user, e.toString());
		}
	}

	/** Closes what users share on the device, newest first, then the device. */
	private void closeDevice() {
		List<Map.Entry<String, AutoCloseable>> closing = new ArrayList<>(shared.entrySet());
		shared.clear();
		for (int i = closing.size() - 1; i >= 0; i--) {
			try {
				closing.get(i).getValue().close();
			} catch (Exception e) {
				LOGGER.warn("{} on the shared Vulkan device did not close cleanly: {}", closing.get(i).getKey(), e.toString());
			}
		}
		D closingDevice = device;
		device = null;
		made = VulkanDevice.Extensions.NONE;
		closer.close(closingDevice);
	}
}
