package com.comedymonkey.aetheris.gfx.vk;

import static org.lwjgl.vulkan.VK10.*;

import com.comedymonkey.aetheris.gfx.api.TextureFormat;

/** The engine's texture formats as Vulkan's: each the same bits in memory as the OpenGL device's format of that name. */
public final class VulkanFormats {
	private VulkanFormats() {}

	static int of(TextureFormat format) {
		return switch (format) {
			case RGBA8 -> VK_FORMAT_R8G8B8A8_UNORM;
			case RGBA8_SRGB -> VK_FORMAT_R8G8B8A8_SRGB;
			case RGB10_A2 -> VK_FORMAT_A2B10G10R10_UNORM_PACK32;
			case R11G11B10F -> VK_FORMAT_B10G11R11_UFLOAT_PACK32;
			case RGBA16F -> VK_FORMAT_R16G16B16A16_SFLOAT;
			case RGBA32F -> VK_FORMAT_R32G32B32A32_SFLOAT;
			case R32F -> VK_FORMAT_R32_SFLOAT;
			case RG32F -> VK_FORMAT_R32G32_SFLOAT;
			case RG16F -> VK_FORMAT_R16G16_SFLOAT;
			case R8UI -> VK_FORMAT_R8_UINT;
			case RG32UI -> VK_FORMAT_R32G32_UINT;
			case DEPTH24 -> VK_FORMAT_X8_D24_UNORM_PACK32;
			case DEPTH32F -> VK_FORMAT_D32_SFLOAT;
			case DEPTH24_STENCIL8 -> VK_FORMAT_D24_UNORM_S8_UINT;
			case DEPTH32F_STENCIL8 -> VK_FORMAT_D32_SFLOAT_S8_UINT;
		};
	}

	/** Whether a Vulkan format holds stencil beside its depth. */
	public static boolean hasStencil(int format) {
		return format == VK_FORMAT_D24_UNORM_S8_UINT || format == VK_FORMAT_D32_SFLOAT_S8_UINT || format == VK_FORMAT_D16_UNORM_S8_UINT;
	}
}
