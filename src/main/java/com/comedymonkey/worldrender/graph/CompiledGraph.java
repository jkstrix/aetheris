package com.comedymonkey.worldrender.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.comedymonkey.worldrender.gfx.api.GfxDevice;
import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.TextureDesc;
import com.comedymonkey.worldrender.graph.RenderGraph.Resource;
import com.comedymonkey.worldrender.graph.RenderGraph.TextureSpec;

/**
 * A {@link RenderGraph} worked out and ready to run: the passes that survived, in order, and which real texture each of
 * the graph's own textures will use.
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

	CompiledGraph(List<RenderGraph.Pass> passes, List<String> culled, List<RenderGraph.ResourceDecl> resources, int[] slotOf,
		List<TextureSpec> slotSpecs) {
		this.passes = List.copyOf(passes);
		this.culled = culled;
		this.resources = resources;
		this.slotOf = slotOf;
		this.slotSpecs = slotSpecs;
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

	/** Creates the real textures. Close the result when the graph is rebuilt. */
	public Textures allocate(GfxDevice device) {
		List<GpuTexture> created = new ArrayList<>();
		try {
			for (int slot = 0; slot < slotSpecs.size(); slot++) {
				TextureSpec spec = slotSpecs.get(slot);
				created.add(device.createTexture(TextureDesc.of("graph/" + slot, spec.width(), spec.height(), spec.format(), spec.category())));
			}
		} catch (RuntimeException e) {
			created.forEach(GpuTexture::close);
			throw e;
		}
		return new Textures(created);
	}

	/**
	 * Runs every pass in order.
	 *
	 * @param textures  from {@link #allocate}
	 * @param externals the textures behind the graph's external resources, for this frame
	 */
	public void execute(Textures textures, Map<Resource, GpuTexture> externals, PassListener listener) {
		RenderGraph.PassContext context = resource -> {
			int slot = slotOf[resource.index()];
			if (slot >= 0)
				return textures.textures.get(slot);
			GpuTexture external = externals.get(resource);
			if (external == null)
				throw new IllegalStateException(resources.get(resource.index()).id.name() + " was not supplied for this frame");
			return external;
		};
		for (RenderGraph.Pass pass : passes) {
			listener.beginPass(pass.name);
			try {
				pass.body.run(context);
			} finally {
				listener.endPass(pass.name);
			}
		}
	}

	/** The real textures of one compiled graph. */
	public static final class Textures implements AutoCloseable {
		private final List<GpuTexture> textures;

		Textures(List<GpuTexture> textures) {
			this.textures = textures;
		}

		@Override
		public void close() {
			textures.forEach(GpuTexture::close);
		}
	}
}
