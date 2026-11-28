package com.comedymonkey.worldrender.gfx.api;

import java.util.OptionalLong;

/**
 * What the graphics device can do, as far as the engine cares.
 *
 * @param api                    the graphics API and version, such as "OpenGL 4.6"
 * @param vendor                 who made the driver
 * @param renderer               the graphics card's name as the driver reports it
 * @param driverVersion          the driver's full version text
 * @param directStateAccess      objects can be changed without binding them
 * @param computeShaders         compute shaders and shader storage buffers
 * @param multiDrawIndirectCount indirect draws whose count is read from a buffer on the GPU
 * @param persistentMapping      buffers that stay mapped while the GPU uses them
 * @param drawParameters         the draw's index and base instance are visible to the vertex shader
 * @param clipControl            the depth range and origin of clip space can be chosen
 * @param timerQueries           GPU time can be measured
 * @param textureViews           one texture's storage can be seen as another texture
 * @param parallelShaderCompile  the driver compiles shaders on its own threads (optional)
 * @param sparseBuffers          buffers whose memory is committed on demand (optional)
 * @param crossApiSharing        memory and semaphores made by another graphics API can be imported (optional; what the
 *                               Vulkan side of the engine needs from this one)
 * @param maxTextureSize         the largest 2D texture edge
 * @param totalVideoMemoryBytes  the card's dedicated memory, when the driver says
 */
public record Capabilities(
	String api,
	String vendor,
	String renderer,
	String driverVersion,
	boolean directStateAccess,
	boolean computeShaders,
	boolean multiDrawIndirectCount,
	boolean persistentMapping,
	boolean drawParameters,
	boolean clipControl,
	boolean timerQueries,
	boolean textureViews,
	boolean parallelShaderCompile,
	boolean sparseBuffers,
	boolean crossApiSharing,
	int maxTextureSize,
	OptionalLong totalVideoMemoryBytes) {
}
