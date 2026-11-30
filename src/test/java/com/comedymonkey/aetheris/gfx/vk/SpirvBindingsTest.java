package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.TextureFormat;

/**
 * Reading a shader's bindings out of its SPIR-V, on modules put together here word by word: only the instructions that
 * declare types, variables and decorations, which are all that is read. (The real compiler's output is read on the
 * graphics card each time the engine switches on, by integration.CrossApiCheck.)
 */
class SpirvBindingsTest {
	private static final int OP_CONSTANT = 43, OP_TYPE_INT = 21, OP_TYPE_FLOAT = 22, OP_TYPE_IMAGE = 25, OP_TYPE_SAMPLED_IMAGE = 27, OP_TYPE_ARRAY = 28,
		OP_TYPE_RUNTIME_ARRAY = 29, OP_TYPE_STRUCT = 30, OP_TYPE_POINTER = 32, OP_VARIABLE = 59, OP_DECORATE = 71, OP_TYPE_ACCELERATION_STRUCTURE = 5341;
	private static final int BLOCK = 2, BUFFER_BLOCK = 3, BINDING = 33, SET = 34;
	private static final int UNIFORM_CONSTANT = 0, UNIFORM = 2, STORAGE_BUFFER = 12;

	/** A module being put together: the header, then whatever instructions are added. */
	private static final class Module {
		private final List<Integer> words = new ArrayList<>(List.of(0x07230203, 0x00010500, 0, 100, 0));

		Module add(int op, int... operands) {
			words.add(operands.length + 1 << 16 | op);
			for (int operand : operands)
				words.add(operand);
			return this;
		}

		ByteBuffer bytes() {
			ByteBuffer bytes = ByteBuffer.allocate(words.size() * 4).order(ByteOrder.LITTLE_ENDIAN);
			words.forEach(bytes::putInt);
			return bytes.flip();
		}
	}

	/** Ids: 1 float, 2 a sampled image type, 3 the texture with its sampler, 4 a storage image type, 5 and 6 block structs. */
	private static Module withTypes() {
		return new Module()
			.add(OP_TYPE_FLOAT, 1, 32)
			// (result, sampled type, dimension 2D, depth, arrayed, multisampled, sampled = 1, format unknown)
			.add(OP_TYPE_IMAGE, 2, 1, 1, 0, 0, 0, 1, 0)
			.add(OP_TYPE_SAMPLED_IMAGE, 3, 2)
			// (sampled = 2: read and written as an image; format rgba8)
			.add(OP_TYPE_IMAGE, 4, 1, 1, 0, 0, 0, 2, 4)
			.add(OP_TYPE_STRUCT, 5, 1)
			.add(OP_TYPE_STRUCT, 6, 1)
			.add(OP_DECORATE, 5, BLOCK)
			.add(OP_DECORATE, 6, BLOCK);
	}

	/** Declares a variable of a type in a storage class at a binding of set 0, using two ids from {@code id}. */
	private static void variable(Module module, int id, int type, int storageClass, int binding) {
		module.add(OP_TYPE_POINTER, id, storageClass, type).add(OP_VARIABLE, id, id + 1, storageClass).add(OP_DECORATE, id + 1, BINDING, binding).add(OP_DECORATE, id + 1, SET, 0);
	}

	@Test
	void everyKindOfBindingAnEngineShaderHasIsFoundWithItsNumber() {
		Module module = withTypes();
		variable(module, 10, 5, STORAGE_BUFFER, VulkanShaderCompiler.STORAGE_BASE + 1);
		variable(module, 12, 3, UNIFORM_CONSTANT, VulkanShaderCompiler.TEXTURE_BASE);
		variable(module, 14, 4, UNIFORM_CONSTANT, VulkanShaderCompiler.IMAGE_BASE + 2);
		variable(module, 16, 6, UNIFORM, VulkanShaderCompiler.UNIFORM_BASE);
		assertEquals(List.of(
			new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
			new DescriptorBinding(32, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
			new DescriptorBinding(66, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
			new DescriptorBinding(96, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)), SpirvBindings.read(module.bytes()));
	}

	@Test
	void theKindsAreMovedFarEnoughApartNeverToMeet() {
		Set<Integer> used = new HashSet<>();
		int[] bases = {VulkanShaderCompiler.STORAGE_BASE, VulkanShaderCompiler.TEXTURE_BASE, VulkanShaderCompiler.IMAGE_BASE, VulkanShaderCompiler.UNIFORM_BASE};
		// (OpenGL promises at least 16 texture units to a compute shader and 8 of each of the rest; the engine uses fewer)
		for (int base : bases)
			for (int number = 0; number < 32; number++)
				assertTrue(used.add(base + number), "binding " + (base + number) + " would be two kinds' at once");
	}

	@Test
	void anOlderStorageBlockAndAnAccelerationStructureAndAnArrayAreUnderstood() {
		Module module = withTypes()
			.add(OP_TYPE_STRUCT, 7, 1)
			.add(OP_DECORATE, 7, BUFFER_BLOCK)
			.add(OP_TYPE_ACCELERATION_STRUCTURE, 8)
			.add(OP_TYPE_INT, 9, 32, 0)
			.add(OP_CONSTANT, 9, 20, 4)
			.add(OP_TYPE_ARRAY, 21, 3, 20);
		variable(module, 30, 7, UNIFORM, 3);
		variable(module, 32, 8, UNIFORM_CONSTANT, 0);
		variable(module, 34, 21, UNIFORM_CONSTANT, 5);
		assertEquals(List.of(
			new DescriptorBinding(3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
			new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
			new DescriptorBinding(5, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 4)), SpirvBindings.read(module.bytes()));
	}

	@Test
	void aVariableWithNoBindingIsNotOne() {
		Module module = withTypes().add(OP_TYPE_POINTER, 10, 7, 1).add(OP_VARIABLE, 10, 11, 7);
		assertEquals(List.of(), SpirvBindings.read(module.bytes()));
	}

	@Test
	void whatCannotBeBoundIsRefusedWithItsNumber() {
		Module otherSet = withTypes();
		variable(otherSet, 10, 3, UNIFORM_CONSTANT, 4);
		otherSet.add(OP_DECORATE, 11, SET, 1);
		assertTrue(assertThrows(IllegalArgumentException.class, () -> SpirvBindings.read(otherSet.bytes())).getMessage().contains("binding 4 is in descriptor set 1"));

		Module unsized = withTypes().add(OP_TYPE_RUNTIME_ARRAY, 20, 3);
		variable(unsized, 10, 20, UNIFORM_CONSTANT, 6);
		assertTrue(assertThrows(IllegalArgumentException.class, () -> SpirvBindings.read(unsized.bytes())).getMessage().contains("binding 6"));

		Module plainStruct = withTypes().add(OP_TYPE_STRUCT, 7, 1);
		variable(plainStruct, 10, 7, UNIFORM, 2);
		assertTrue(assertThrows(IllegalArgumentException.class, () -> SpirvBindings.read(plainStruct.bytes())).getMessage().contains("binding 2"));
	}

	@Test
	void bytesThatAreNotAModuleAreRefused() {
		assertThrows(IllegalArgumentException.class, () -> SpirvBindings.read(ByteBuffer.allocate(64)));
		assertThrows(IllegalArgumentException.class, () -> SpirvBindings.read(ByteBuffer.allocate(8)));
		// an instruction that claims more words than the module has
		ByteBuffer cut = new Module().add(OP_TYPE_FLOAT, 1, 32).bytes();
		cut.putInt(20, 9 << 16 | OP_TYPE_FLOAT);
		assertThrows(IllegalArgumentException.class, () -> SpirvBindings.read(cut));
	}

	@Test
	void theBytesArePositionedAsTheyWereAfterReading() {
		ByteBuffer bytes = withTypes().bytes();
		SpirvBindings.read(bytes);
		assertEquals(0, bytes.position());
	}

	@Test
	void everyEngineFormatHasAVulkanFormatAndDepthIsToldFromStencil() {
		Set<Integer> formats = new HashSet<>();
		for (TextureFormat format : TextureFormat.values())
			assertTrue(formats.add(VulkanFormats.of(format)), format + " has the same Vulkan format as another");
		assertEquals(VK_FORMAT_R8G8B8A8_UNORM, VulkanFormats.of(TextureFormat.RGBA8));
		assertEquals(VK_FORMAT_D32_SFLOAT, VulkanFormats.of(TextureFormat.DEPTH32F));
		assertTrue(VulkanFormats.hasStencil(VK_FORMAT_D24_UNORM_S8_UINT));
		assertTrue(!VulkanFormats.hasStencil(VK_FORMAT_D32_SFLOAT));
	}
}
