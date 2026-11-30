package com.comedymonkey.aetheris.gfx.vk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.lwjgl.vulkan.KHRAccelerationStructure.VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * What the Vulkan device keeps its layouts, shader modules and pipelines by, so that asking again for the same one finds
 * it instead of building another (the reason the device has a cache at all: one pipeline used to be built per call).
 */
class PipelineKeysTest {
	/** The traced light's bindings, as gfx.vk.TracedSun asks for them. */
	private static final DescriptorBinding[] TRACED = {
		new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR),
		new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE),
		new DescriptorBinding(2, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER),
		new DescriptorBinding(3, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(4, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER),
		new DescriptorBinding(5, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)};

	private static ByteBuffer bytes(boolean direct, int lead, int... values) {
		ByteBuffer buffer = direct ? ByteBuffer.allocateDirect(lead + values.length) : ByteBuffer.allocate(lead + values.length);
		for (int i = 0; i < lead; i++)
			buffer.put((byte) 0x55);
		for (int value : values)
			buffer.put((byte) value);
		buffer.flip();
		buffer.position(lead);
		return buffer;
	}

	@Test
	void theSameBytesAreTheSameShaderWhateverBufferTheyComeIn() {
		ByteBuffer heap = bytes(false, 0, 3, 2, 35, 7, 0, 0, 1, 0), direct = bytes(true, 5, 3, 2, 35, 7, 0, 0, 1, 0);
		ShaderKey a = ShaderKey.of(heap), b = ShaderKey.of(direct);
		assertEquals(a, b);
		assertEquals(a.hashCode(), b.hashCode());
		assertEquals(8, a.bytes());
		assertEquals(5, direct.position(), "making the key does not move the buffer on");
		assertEquals(8, direct.remaining());
	}

	@Test
	void differentBytesAreDifferentShaders() {
		assertNotEquals(ShaderKey.of(bytes(false, 0, 1, 2, 3, 4)), ShaderKey.of(bytes(false, 0, 1, 2, 3, 5)));
		assertNotEquals(ShaderKey.of(bytes(false, 0, 1, 2, 3, 4)), ShaderKey.of(bytes(false, 0, 1, 2, 3, 4, 0, 0, 0, 0)));
	}

	@Test
	void bindingsGivenInAnyOrderAreOneLayout() {
		DescriptorBinding image = new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE), buffer = new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
		assertEquals(DescriptorBinding.layout(buffer, image), DescriptorBinding.layout(image, buffer));
		assertEquals(List.of(buffer, image), DescriptorBinding.layout(image, buffer));
		assertNotEquals(DescriptorBinding.layout(buffer, image), DescriptorBinding.layout(buffer, new DescriptorBinding(1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)),
			"a binding of another kind is another layout");
	}

	@Test
	void aBindingNumberCanBeGivenOnlyOnce() {
		assertThrows(IllegalArgumentException.class,
			() -> DescriptorBinding.layout(new DescriptorBinding(2, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER), new DescriptorBinding(2, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE)));
		assertThrows(IllegalArgumentException.class, () -> new DescriptorBinding(-1, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER));
		assertThrows(IllegalArgumentException.class, () -> new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 0));
	}

	@Test
	void aPoolHoldsExactlyOneSetOfTheLayout() {
		Map<Integer, Integer> sizes = DescriptorBinding.poolSizes(DescriptorBinding.layout(TRACED));
		// what TracedSun's own pool was sized as before the device made pools
		assertEquals(Map.of(VK_DESCRIPTOR_TYPE_ACCELERATION_STRUCTURE_KHR, 1, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, 2, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
			VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 2), sizes);
		assertEquals(Map.of(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 3), DescriptorBinding.poolSizes(List.of(new DescriptorBinding(0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 3))));
	}

	@Test
	void aWriteFindsTheKindOfItsBinding() {
		List<DescriptorBinding> layout = DescriptorBinding.layout(TRACED);
		assertEquals(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, DescriptorBinding.find(layout, 2).type());
		assertThrows(IllegalArgumentException.class, () -> DescriptorBinding.find(layout, 6));
	}

	@Test
	void aPipelineIsItsShaderAndItsLayoutAndNothingElse() {
		ShaderKey shader = ShaderKey.of(bytes(false, 0, 9, 9, 9, 9)), other = ShaderKey.of(bytes(false, 0, 8, 8, 8, 8));
		List<DescriptorBinding> traced = DescriptorBinding.layout(TRACED);
		ShaderKey.Pipeline pipeline = new ShaderKey.Pipeline(shader, new ShaderKey.Layout(traced, 80));
		// the same shader and layout asked for again, built from new objects: the same pipeline, found again
		assertEquals(pipeline, new ShaderKey.Pipeline(ShaderKey.of(bytes(true, 3, 9, 9, 9, 9)), new ShaderKey.Layout(DescriptorBinding.layout(TRACED), 80)));
		assertNotEquals(pipeline, new ShaderKey.Pipeline(other, new ShaderKey.Layout(traced, 80)), "another shader");
		assertNotEquals(pipeline, new ShaderKey.Pipeline(shader, new ShaderKey.Layout(traced, 64)), "other push constants");
		assertNotEquals(pipeline, new ShaderKey.Pipeline(shader, new ShaderKey.Layout(traced.subList(0, 5), 80)), "another layout");
	}

	@Test
	void pushConstantsAreWholeWords() {
		assertThrows(IllegalArgumentException.class, () -> new ShaderKey.Layout(List.of(), 6));
		assertThrows(IllegalArgumentException.class, () -> new ShaderKey.Layout(List.of(), -4));
		assertEquals(0, new ShaderKey.Layout(List.of(), 0).pushBytes());
	}
}
