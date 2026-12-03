package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a compiled shader binds, read from its SPIR-V: every buffer, texture, image and acceleration structure it
 * declares, with the binding number and the kind of each. A descriptor set layout is made from this, so nobody has to
 * write a shader's bindings out a second time in Java and keep the two alike.
 * <p>
 * Only the instructions that declare types, variables and their decorations are read; nothing is executed or checked
 * beyond what is needed to find the bindings.
 */
public final class SpirvBindings {
	private static final int MAGIC = 0x07230203;
	private static final int OP_CONSTANT = 43, OP_TYPE_IMAGE = 25, OP_TYPE_SAMPLER = 26, OP_TYPE_SAMPLED_IMAGE = 27, OP_TYPE_ARRAY = 28, OP_TYPE_RUNTIME_ARRAY = 29,
		OP_TYPE_STRUCT = 30, OP_TYPE_POINTER = 32, OP_VARIABLE = 59, OP_DECORATE = 71, OP_TYPE_ACCELERATION_STRUCTURE = 5341;
	private static final int DECORATION_BLOCK = 2, DECORATION_BUFFER_BLOCK = 3, DECORATION_BINDING = 33, DECORATION_SET = 34;
	private static final int CLASS_UNIFORM_CONSTANT = 0, CLASS_UNIFORM = 2, CLASS_STORAGE_BUFFER = 12;

	private SpirvBindings() {}

	/**
	 * @param spirv a whole SPIR-V module; its position is not moved
	 * @return the shader's bindings, in the order it declares them
	 * @throws IllegalArgumentException when the bytes are not SPIR-V, when a binding is in a descriptor set other than 0
	 *                                  (the device gives a shader one set), or when a binding is an array without a
	 *                                  fixed length
	 */
	public static List<DescriptorBinding> read(ByteBuffer spirv) {
		IntBuffer words = spirv.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
		if (words.remaining() < 5 || words.get(0) != MAGIC)
			throw new IllegalArgumentException("not a SPIR-V module");

		Map<Integer, Integer> bindingOf = new HashMap<>(), setOf = new HashMap<>(), constants = new HashMap<>();
		Set<Integer> blocks = new HashSet<>(), bufferBlocks = new HashSet<>();
		// a type by its id: what instruction made it, and the one number about it that matters here
		Map<Integer, int[]> types = new HashMap<>();
		// variables in the order declared: id, pointer type, storage class
		List<int[]> variables = new ArrayList<>();

		for (int at = 5; at < words.limit();) {
			int first = words.get(at), length = first >>> 16, op = first & 0xFFFF;
			if (length == 0 || at + length > words.limit())
				throw new IllegalArgumentException("a SPIR-V instruction runs past the end of the module");
			switch (op) {
				case OP_DECORATE -> {
					int target = words.get(at + 1), decoration = words.get(at + 2);
					if (decoration == DECORATION_BINDING)
						bindingOf.put(target, words.get(at + 3));
					else if (decoration == DECORATION_SET)
						setOf.put(target, words.get(at + 3));
					else if (decoration == DECORATION_BLOCK)
						blocks.add(target);
					else if (decoration == DECORATION_BUFFER_BLOCK)
						bufferBlocks.add(target);
				}
				// (a 32-bit constant: what an array's length is given as)
				case OP_CONSTANT -> constants.put(words.get(at + 2), words.get(at + 3));
				// (whether it is sampled, 1, or read and written as an image, 2)
				case OP_TYPE_IMAGE -> types.put(words.get(at + 1), new int[] {op, words.get(at + 7)});
				case OP_TYPE_SAMPLER, OP_TYPE_STRUCT, OP_TYPE_ACCELERATION_STRUCTURE -> types.put(words.get(at + 1), new int[] {op, 0});
				case OP_TYPE_SAMPLED_IMAGE, OP_TYPE_RUNTIME_ARRAY -> types.put(words.get(at + 1), new int[] {op, words.get(at + 2)});
				// (element type, and the id of the constant that is its length)
				case OP_TYPE_ARRAY -> types.put(words.get(at + 1), new int[] {op, words.get(at + 2), words.get(at + 3)});
				// (what it points to)
				case OP_TYPE_POINTER -> types.put(words.get(at + 1), new int[] {op, words.get(at + 3)});
				case OP_VARIABLE -> variables.add(new int[] {words.get(at + 2), words.get(at + 1), words.get(at + 3)});
				default -> {
					// nothing that declares a binding
				}
			}
			at += length;
		}

		List<DescriptorBinding> bindings = new ArrayList<>();
		for (int[] variable : variables) {
			int id = variable[0], storageClass = variable[2];
			Integer binding = bindingOf.get(id);
			if (binding == null)
				continue;
			if (setOf.getOrDefault(id, 0) != 0)
				throw new IllegalArgumentException("binding " + binding + " is in descriptor set " + setOf.get(id) + "; a shader here has set 0 only");
			int[] pointer = types.get(variable[1]);
			if (pointer == null || pointer[0] != OP_TYPE_POINTER)
				throw new IllegalArgumentException("binding " + binding + " is a variable of no pointer type");
			int typeId = pointer[1], count = 1;
			int[] type = types.get(typeId);
			// an array of textures or images: so many descriptors at the one binding
			if (type != null && type[0] == OP_TYPE_ARRAY) {
				Integer length = constants.get(type[2]);
				if (length == null || length < 1)
					throw new IllegalArgumentException("binding " + binding + " is an array whose length could not be read");
				count = length;
				typeId = type[1];
				type = types.get(typeId);
			} else if (type != null && type[0] == OP_TYPE_RUNTIME_ARRAY) {
				throw new IllegalArgumentException("binding " + binding + " is an array without a fixed length");
			}
			if (type == null)
				throw new IllegalArgumentException("binding " + binding + " is of a type that binds nothing");
			int kind = switch (type[0]) {
				case OP_TYPE_SAMPLED_IMAGE -> VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
				case OP_TYPE_IMAGE -> type[1] == 2 ? VK_DESCRIPTOR_TYPE_STORAGE_IMAGE : VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
				case OP_TYPE_SAMPLER -> VK_DESCRIPTOR_TYPE_SAMPLER;
				case OP_TYPE_ACCELERATION_STRUCTURE -> VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
				case OP_TYPE_STRUCT -> {
					// (a storage block is a struct in the storage buffer class, or in older SPIR-V one marked as a buffer block)
					if (storageClass == CLASS_STORAGE_BUFFER || storageClass == CLASS_UNIFORM && bufferBlocks.contains(typeId))
						yield VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
					if (storageClass == CLASS_UNIFORM && blocks.contains(typeId))
						yield VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
					throw new IllegalArgumentException("binding " + binding + " is a struct that is neither a uniform block nor a storage block");
				}
				default -> throw new IllegalArgumentException("binding " + binding + " is of a type that binds nothing");
			};
			if (type[0] != OP_TYPE_STRUCT && storageClass != CLASS_UNIFORM_CONSTANT)
				throw new IllegalArgumentException("binding " + binding + " is a texture, image or structure outside the storage class for those");
			bindings.add(new DescriptorBinding(binding, kind, count));
		}
		return List.copyOf(bindings);
	}
}
