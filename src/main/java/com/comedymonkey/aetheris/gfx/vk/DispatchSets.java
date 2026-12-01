package com.comedymonkey.aetheris.gfx.vk;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * VulkanDevice's descriptor sets kept for dispatches, by what each dispatch bound, with an index from every object bound
 * to the sets that name it.
 * <p>
 * Why the index: a set naming an object is of no more use once that object is closed, and would name a thing that is
 * gone, so closing any object of the device lets go of the sets that name it. Without the index every close of any
 * object (a texture of the tracer's, a shared image at a resize) walked every set kept; with it a close is one look-up,
 * and nothing at all for the many objects no dispatch ever bound.
 * <p>
 * Pure bookkeeping: the keys, the sets and the objects named are anything; objects are told apart by identity.
 *
 * @param <K> what a dispatch bound
 * @param <S> the set written for it
 */
final class DispatchSets<K, S> {
	private final Function<K, Collection<?>> named;
	private final Map<K, S> sets = new HashMap<>();
	private final Map<Object, List<K>> byObject = new IdentityHashMap<>();

	/** @param named the objects a key names */
	DispatchSets(Function<K, Collection<?>> named) {
		this.named = named;
	}

	S get(K key) {
		return sets.get(key);
	}

	void put(K key, S set) {
		if (sets.put(key, set) != null)
			throw new IllegalStateException("a set is already kept for " + key);
		for (Object each : named.apply(key))
			byObject.computeIfAbsent(each, unused -> new ArrayList<>(2)).add(key);
	}

	int size() {
		return sets.size();
	}

	/** Whether any set kept names the object. */
	boolean names(Object object) {
		return byObject.containsKey(object);
	}

	/**
	 * Forgets every set that names an object being closed, and the object itself.
	 *
	 * @return the sets forgotten, for the caller to let go of; empty for an object no set names
	 */
	List<S> forget(Object object) {
		List<K> stale = byObject.remove(object);
		if (stale == null)
			return List.of();
		List<S> forgotten = new ArrayList<>(stale.size());
		for (K key : stale) {
			S set = sets.remove(key);
			if (set == null)
				continue;
			forgotten.add(set);
			// (the other objects the set named no longer lead to it)
			for (Object other : named.apply(key)) {
				if (other == object)
					continue;
				List<K> keys = byObject.get(other);
				if (keys != null) {
					keys.remove(key);
					if (keys.isEmpty())
						byObject.remove(other);
				}
			}
		}
		return forgotten;
	}
}
