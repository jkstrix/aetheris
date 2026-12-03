package com.comedymonkey.aetheris.gfx.vk;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.comedymonkey.aetheris.memory.MemoryCategory;

/**
 * Keeps account of every object a {@link VulkanDevice} has handed out and not yet had back. Each object is let go of
 * exactly once, however many times it is closed. When the device is closed, whatever is still open is let go of in the
 * reverse of the order it was made in, which is the order Vulkan needs: a view before its image, a structure before the
 * buffer it lives in, a pipeline before its layout. And what a user of the device forgot to close is named, so that a
 * leak shows up in the log (and in a test) instead of only as memory that never comes back.
 * <p>
 * Nothing here calls Vulkan: what letting go of an object means is handed in with it. That is what lets this
 * bookkeeping be tested without a graphics card. Not thread-safe, like the device.
 */
public final class VulkanResources {
	/** Who is to let an object go. */
	enum Owner {
		/** Whoever asked for it, by closing it. One still open when the device closes is a leak, and is named. */
		CALLER,
		/**
		 * The device itself: objects it keeps to hand out again (shader modules, pipelines and their layouts), which are
		 * let go of when it closes and never by their users.
		 */
		DEVICE
	}

	/** One object, open until it is released. */
	public final class Entry {
		private final String kind, label;
		private final long bytes;
		private final MemoryCategory category;
		private final Owner owner;
		private Runnable release;

		private Entry(String kind, String label, long bytes, MemoryCategory category, Owner owner, Runnable release) {
			this.kind = kind;
			this.label = label;
			this.bytes = bytes;
			this.category = category;
			this.owner = owner;
			this.release = release;
		}

		public String label() {
			return label;
		}

		public boolean isOpen() {
			return release != null;
		}

		/**
		 * Lets the object go. The second and later calls do nothing. It counts as released even if letting go fails, so
		 * that a failure is reported once and not again at every later close.
		 */
		public void release() {
			if (release == null)
				return;
			Runnable letGo = release;
			release = null;
			open.remove(this);
			letGo.run();
		}

		/** What it is, for a log line: its kind, its name, and its size when it has memory of its own. */
		String describe() {
			StringBuilder said = new StringBuilder(kind).append(" \"").append(label).append('"');
			if (bytes > 0)
				said.append(String.format(Locale.ROOT, " (%,d bytes of %s)", bytes, category == null ? "memory" : category.name().toLowerCase(Locale.ROOT)));
			return said.toString();
		}
	}

	/** In the order made. Entries do not override equals, so this is a set of the objects themselves. */
	private final Set<Entry> open = new LinkedHashSet<>();
	private boolean closed;

	/**
	 * Takes an object into account.
	 *
	 * @param kind     what sort of object, for messages ("buffer", "image view")
	 * @param bytes    the memory it holds of its own, 0 for none (a view, or a structure inside a buffer already counted)
	 * @param category what the memory is for, or null when it has none
	 * @param release  what letting it go means; run once
	 * @throws IllegalStateException once {@link #closeAll} has run
	 */
	Entry add(String kind, String label, long bytes, MemoryCategory category, Owner owner, Runnable release) {
		if (closed)
			throw new IllegalStateException("the Vulkan device is closed: a " + kind + " \"" + label + "\" can't be made on it");
		Entry entry = new Entry(kind, label, bytes, category, owner, release);
		open.add(entry);
		return entry;
	}

	int openCount() {
		return open.size();
	}

	/** The memory that the objects still open hold of their own. */
	long openBytes() {
		long total = 0;
		for (Entry entry : open)
			total += entry.bytes;
		return total;
	}

	/** Each object still open, oldest first. */
	List<String> describeOpen() {
		List<String> said = new ArrayList<>(open.size());
		for (Entry entry : open)
			said.add(entry.describe());
		return said;
	}

	/**
	 * Lets go of everything still open, newest first, and takes no more objects after. Never throws: a device that is
	 * being closed must get as far as letting go of itself.
	 *
	 * @return what was wrong, a line each: objects their users should have closed and did not, and any that failed to
	 *         be let go of; empty when all was in order
	 */
	List<String> closeAll() {
		closed = true;
		List<Entry> left = new ArrayList<>(open);
		List<String> wrong = new ArrayList<>();
		for (int i = left.size() - 1; i >= 0; i--) {
			Entry entry = left.get(i);
			if (entry.owner == Owner.CALLER)
				wrong.add(entry.describe() + " was never closed");
			try {
				entry.release();
			} catch (RuntimeException e) {
				wrong.add(entry.describe() + " could not be let go of: " + e);
			}
		}
		return wrong;
	}
}
