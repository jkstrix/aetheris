package com.comedymonkey.aetheris.integration;

import java.util.AbstractMap;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexBuffer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;

/**
 * A section's vertex buffers, one for each of the game's terrain layers, made the first time each is asked for rather than
 * all of them as the section is made (mixin.RenderSectionMixin), while the engine draws the terrain. The game made a buffer
 * and a vertex array for every layer of every section in view whenever it built its sections again: at 32 chunks some
 * 65 × 65 × 24 sections, the render thread held 14 to 16 seconds on loading a world and on changing the render distance
 * (found by HangWatch, 2026-12-04). While the engine draws the terrain the game builds its sections without terrain
 * geometry (mixin.SectionCompilerMixin), so it asks for a buffer only where a layer is still built (Sable's plot
 * sections while Sable draws them, Aeronautics' levitite layers with the levitite look), and nearly none are made.
 * <p>
 * The game asks for a buffer on its compiling threads as well as the render thread; a buffer is a GL object, made only
 * on the render thread, so one asked for elsewhere is made there and waited for (rare: only those few sections). It is
 * never made inside the map's own lock, so the render thread never waits for a compiling thread here. The game closes
 * a section's buffers through {@link #values} as the section is let go (RenderSection.releaseBuffers); one asked for
 * after that is handed out closed, as the game's own would be, so that nothing is uploaded into it and none is left open.
 */
public final class SectionBuffersOnUse extends AbstractMap<RenderType, VertexBuffer> {
	private final ConcurrentHashMap<RenderType, VertexBuffer> made = new ConcurrentHashMap<>();
	private volatile boolean released;

	/** Whether sections made now have their buffers made on use: while the engine draws the terrain. */
	public static boolean wanted() {
		return AetherisClient.drawsTerrain();
	}

	@Override
	public VertexBuffer get(Object key) {
		if (!(key instanceof RenderType type))
			return null;
		VertexBuffer have = made.get(type);
		if (have != null)
			return have;
		boolean closed = released;
		VertexBuffer fresh = onRenderThread(() -> {
			VertexBuffer buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
			if (closed)
				buffer.close();
			return buffer;
		});
		VertexBuffer won = made.putIfAbsent(type, fresh);
		if (won == null)
			return fresh;
		// (another thread made it first: this one is not wanted)
		if (RenderSystem.isOnRenderThread())
			fresh.close();
		else
			RenderSystem.recordRenderCall(fresh::close);
		return won;
	}

	private static VertexBuffer onRenderThread(java.util.function.Supplier<VertexBuffer> make) {
		return RenderSystem.isOnRenderThread() ? make.get() : Minecraft.getInstance().submit(make).join();
	}

	@Override
	public boolean containsKey(Object key) {
		return key instanceof RenderType;
	}

	/** The buffers made so far; the game asks for them only to close them all, as the section is let go. */
	@Override
	public Collection<VertexBuffer> values() {
		released = true;
		return made.values();
	}

	@Override
	public Set<Entry<RenderType, VertexBuffer>> entrySet() {
		return made.entrySet();
	}
}
