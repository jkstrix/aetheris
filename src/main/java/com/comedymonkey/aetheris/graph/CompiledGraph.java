package com.comedymonkey.aetheris.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.comedymonkey.aetheris.gfx.api.ComputeDevice;
import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.GfxDevice;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.graph.RenderGraph.Placement;
import com.comedymonkey.aetheris.graph.RenderGraph.Resource;
import com.comedymonkey.aetheris.graph.RenderGraph.Side;
import com.comedymonkey.aetheris.graph.RenderGraph.TextureSpec;

/**
 * A {@link RenderGraph} worked out and ready to run: the passes that survived, in order, and which real texture each of
 * the graph's own textures will use, on which device.
 */
public final class CompiledGraph {
	/** Told when each pass starts and ends, to time it and to name it in graphics debuggers. */
	public interface PassListener {
		void beginPass(String name);

		void endPass(String name);
	}

	private final List<RenderGraph.Pass> passes;
	private final List<String> culled;
	private final List<RenderGraph.ResourceDecl> resources;
	private final int[] slotOf;
	private final List<TextureSpec> slotSpecs;
	private final List<Placement> slotPlacements;

	CompiledGraph(List<RenderGraph.Pass> passes, List<String> culled, List<RenderGraph.ResourceDecl> resources, int[] slotOf,
		List<TextureSpec> slotSpecs, List<Placement> slotPlacements) {
		this.passes = List.copyOf(passes);
		this.culled = culled;
		this.resources = resources;
		this.slotOf = slotOf;
		this.slotSpecs = slotSpecs;
		this.slotPlacements = slotPlacements;
	}

	/** The passes that will run, in order. */
	public List<String> passNames() {
		return passes.stream().map(pass -> pass.name).toList();
	}

	/** The passes dropped because nothing needed what they write. */
	public List<String> culledPassNames() {
		return culled;
	}

	/** How many real textures the graph's own textures need after sharing. */
	public int physicalTextureCount() {
		return slotSpecs.size();
	}

	/** Which real texture a graph texture uses, or -1 if it is external or was never used. */
	public int physicalIndex(Resource resource) {
		return slotOf[resource.index()];
	}

	/** Whether any pass that will run is on the second device, so that the graph needs one to run. */
	public boolean usesSecondDevice() {
		return passes.stream().anyMatch(pass -> pass.side == Side.SECOND);
	}

	/** How many of the real textures are on memory both devices use. */
	public int sharedTextureCount() {
		return (int) slotPlacements.stream().filter(placement -> placement == Placement.SHARED).count();
	}

	/**
	 * Creates the real textures of a graph whose passes are all on the drawing device. Close the result when the graph is
	 * rebuilt.
	 *
	 * @throws IllegalStateException when a pass is on the second device
	 */
	public Textures allocate(GfxDevice device) {
		return allocate(device, null);
	}

	/**
	 * Creates the real textures: each on the device whose passes touch it, and on memory both use where passes of both
	 * do. Close the result when the graph is rebuilt, before the link.
	 *
	 * @param link the second device and its tie to the first; null when there is none
	 * @throws IllegalStateException when a pass is on the second device and there is none
	 */
	public Textures allocate(GfxDevice device, DeviceLink link) {
		if (link == null && usesSecondDevice())
			throw new IllegalStateException("the graph has passes on the second device, and there is no second device");
		GpuTexture[] drawing = new GpuTexture[slotSpecs.size()], second = new GpuTexture[slotSpecs.size()];
		List<AutoCloseable> created = new ArrayList<>();
		List<DeviceLink.SharedTexture> shared = new ArrayList<>();
		try {
			for (int slot = 0; slot < slotSpecs.size(); slot++) {
				TextureSpec spec = slotSpecs.get(slot);
				TextureDesc desc = TextureDesc.of("graph/" + slot, spec.width(), spec.height(), spec.format(), spec.category());
				switch (slotPlacements.get(slot)) {
					case DRAWING -> created.add(drawing[slot] = device.createTexture(desc));
					case SECOND -> created.add(second[slot] = link.second().createTexture(desc));
					case SHARED -> {
						DeviceLink.SharedTexture both = link.createSharedTexture(desc);
						created.add(both);
						shared.add(both);
						drawing[slot] = both.onDrawing();
						second[slot] = both.onSecond();
					}
				}
			}
		} catch (RuntimeException e) {
			closeAll(created);
			throw e;
		}
		return new Textures(device, link, drawing, second, created, shared);
	}

	/**
	 * Runs every pass in order, each on its device. Where one pass is on a different device from the pass before it the
	 * work is handed over, and after the last pass it is back with the drawing device, where it began.
	 *
	 * @param textures  from {@link #allocate}
	 * @param externals the textures behind the graph's external resources, for this frame
	 */
	public void execute(Textures textures, Map<Resource, GpuTexture> externals, PassListener listener) {
		Side holder = Side.DRAWING;
		try {
			for (RenderGraph.Pass pass : passes) {
				if (pass.side != holder) {
					if (pass.side == Side.SECOND)
						textures.link.toSecond(textures.shared);
					else
						textures.link.toDrawing(textures.shared);
					holder = pass.side;
				}
				RenderGraph.PassContext context = new Context(pass.side, textures, externals);
				listener.beginPass(pass.name);
				try {
					pass.body.run(context);
				} finally {
					listener.endPass(pass.name);
				}
			}
		} finally {
			if (holder == Side.SECOND)
				textures.link.toDrawing(textures.shared);
		}
	}

	private final class Context implements RenderGraph.PassContext {
		private final Side side;
		private final Textures textures;
		private final Map<Resource, GpuTexture> externals;

		Context(Side side, Textures textures, Map<Resource, GpuTexture> externals) {
			this.side = side;
			this.textures = textures;
			this.externals = externals;
		}

		@Override
		public GpuTexture texture(Resource resource) {
			String name = resources.get(resource.index()).id.name();
			int slot = slotOf[resource.index()];
			if (slot >= 0) {
				GpuTexture texture = (side == Side.DRAWING ? textures.drawing : textures.second)[slot];
				if (texture == null)
					throw new IllegalStateException(name + " is not on the device this pass runs on: the pass did not declare that it reads or writes it");
				return texture;
			}
			GpuTexture external = externals.get(resource);
			if (external == null)
				throw new IllegalStateException(name + " was not supplied for this frame");
			return external;
		}

		@Override
		public ComputeDevice device() {
			return side == Side.DRAWING ? textures.device : textures.link.second();
		}
	}

	private static void closeAll(List<AutoCloseable> created) {
		for (int i = created.size() - 1; i >= 0; i--) {
			try {
				created.get(i).close();
			} catch (RuntimeException e) {
				throw e;
			} catch (Exception e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** The real textures of one compiled graph, and the devices they are on. */
	public static final class Textures implements AutoCloseable {
		private final GfxDevice device;
		private final DeviceLink link;
		/** By real texture: as each device sees it, null where that device does not. */
		private final GpuTexture[] drawing, second;
		private final List<AutoCloseable> created;
		private final List<DeviceLink.SharedTexture> shared;

		Textures(GfxDevice device, DeviceLink link, GpuTexture[] drawing, GpuTexture[] second, List<AutoCloseable> created, List<DeviceLink.SharedTexture> shared) {
			this.device = device;
			this.link = link;
			this.drawing = drawing;
			this.second = second;
			this.created = created;
			this.shared = List.copyOf(shared);
		}

		@Override
		public void close() {
			closeAll(created);
			created.clear();
		}
	}
}
