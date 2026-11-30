package com.comedymonkey.aetheris.gfx.api;

import java.util.Collection;

/**
 * Two devices on one graphics card that work on the same frame: the device that draws it, and a second one beside it
 * for what the first cannot do. The link makes textures both can use, on one piece of memory with no copying, and
 * passes the frame's work from one device to the other so that neither waits for the GPU.
 * <p>
 * At any moment the shared textures are in the hands of one device. They start with the drawing device.
 * {@link #toSecond} gives them to the second, whose work from then on is held on the GPU until the drawing device's
 * work up to that point is done; {@link #toDrawing} gives them back the same way. The two calls alternate.
 */
public interface DeviceLink extends AutoCloseable {
	/** The second device. It is not the link's to close. */
	ComputeDevice second();

	/**
	 * A texture on memory both devices use. One mip level.
	 *
	 * @throws IllegalArgumentException for a texture with a mip chain
	 */
	SharedTexture createSharedTexture(TextureDesc desc);

	/**
	 * Hands the frame's work to the second device: what the drawing device was asked to do to these textures before now
	 * is done before anything the second device is asked to do from now.
	 *
	 * @param textures every shared texture either device has touched or will touch this frame
	 */
	void toSecond(Collection<SharedTexture> textures);

	/** Hands the frame's work back: what the second device was asked to do since {@link #toSecond} is done first. */
	void toDrawing(Collection<SharedTexture> textures);

	/** Lets go of what the link itself made. The shared textures made through it must be closed first. */
	@Override
	void close();

	/** One texture as each of the two devices sees it. Closing it closes both. */
	interface SharedTexture extends AutoCloseable {
		/** For binding on the drawing device. */
		GpuTexture onDrawing();

		/** For binding on the second device. */
		GpuTexture onSecond();

		@Override
		void close();
	}
}
