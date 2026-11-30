package com.comedymonkey.aetheris.gfx.vk;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One binding of a compute shader's descriptor set: the number the shader gives it ({@code layout(binding = N)}), what
 * kind of thing is bound there, and how many. Every binding the device makes is seen by the compute stage only.
 *
 * @param type  a Vulkan descriptor type (VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, say)
 * @param count how many of them, for an array; 1 for one
 */
public record DescriptorBinding(int binding, int type, int count) {
	public DescriptorBinding {
		if (binding < 0)
			throw new IllegalArgumentException("a binding's number can't be negative: " + binding);
		if (count < 1)
			throw new IllegalArgumentException("binding " + binding + " must hold at least one thing: " + count);
	}

	/** One thing of a kind at a binding. */
	public DescriptorBinding(int binding, int type) {
		this(binding, type, 1);
	}

	/**
	 * A whole set's bindings as the device keeps them: in order of binding number, so that two lists of the same
	 * bindings given in different orders are one layout, and one layout is made only once.
	 *
	 * @throws IllegalArgumentException when a number is used twice
	 */
	static List<DescriptorBinding> layout(DescriptorBinding... bindings) {
		List<DescriptorBinding> sorted = new ArrayList<>(Arrays.asList(bindings));
		sorted.sort(Comparator.comparingInt(DescriptorBinding::binding));
		for (int i = 1; i < sorted.size(); i++)
			if (sorted.get(i).binding == sorted.get(i - 1).binding)
				throw new IllegalArgumentException("binding " + sorted.get(i).binding + " is given twice");
		return List.copyOf(sorted);
	}

	/** How many descriptors of each type a pool needs to hold one set of this layout: type to count. */
	static Map<Integer, Integer> poolSizes(List<DescriptorBinding> layout) {
		Map<Integer, Integer> sizes = new TreeMap<>();
		for (DescriptorBinding binding : layout)
			sizes.merge(binding.type, binding.count, Integer::sum);
		return sizes;
	}

	/**
	 * The binding with this number in a layout.
	 *
	 * @throws IllegalArgumentException when the layout has none
	 */
	static DescriptorBinding find(List<DescriptorBinding> layout, int binding) {
		for (DescriptorBinding each : layout)
			if (each.binding == binding)
				return each;
		throw new IllegalArgumentException("the layout has no binding " + binding);
	}
}
