package com.comedymonkey.worldrender.graph;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.memory.MemoryCategory;

/**
 * A frame described as passes and the textures that flow between them
 * (docs/architecture/01-pipeline.md, section 2). Passes are declared in the order they run. {@link #compile} then
 * drops the passes nothing depends on, works out how long each texture is needed, and lets textures that are never
 * needed at the same time share memory.
 */
public final class RenderGraph {
	/** A texture in the graph, by declaration. */
	public record Resource(int index, String name) {}

	/**
	 * A texture the graph creates for itself.
	 *
	 * @param width  in pixels
	 * @param height in pixels
	 */
	public record TextureSpec(int width, int height, TextureFormat format, MemoryCategory category) {}

	/** What a pass does when it runs. */
	@FunctionalInterface
	public interface PassBody {
		void run(PassContext context);
	}

	/** What a running pass can ask for. */
	public interface PassContext {
		/** The real texture behind a resource this pass declared that it reads or writes. */
		GpuTexture texture(Resource resource);
	}

	/** The graph was declared wrongly: a name used twice, or a texture read that nothing wrote. */
	public static final class GraphException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		GraphException(String message) {
			super(message);
		}
	}

	static final class ResourceDecl {
		final Resource id;
		/** Null for a texture supplied from outside the graph. */
		final TextureSpec spec;

		ResourceDecl(Resource id, TextureSpec spec) {
			this.id = id;
			this.spec = spec;
		}
	}

	/** One pass as declared. */
	public final class Pass {
		final String name;
		final List<Resource> reads = new ArrayList<>();
		final List<Resource> writes = new ArrayList<>();
		boolean sideEffect;
		PassBody body = context -> {};

		Pass(String name) {
			this.name = name;
		}

		public Pass reads(Resource... resources) {
			reads.addAll(List.of(resources));
			return this;
		}

		public Pass writes(Resource... resources) {
			writes.addAll(List.of(resources));
			return this;
		}

		/** The pass does something outside the graph's textures (draws to the screen, fills a buffer), so it always runs. */
		public Pass sideEffect() {
			sideEffect = true;
			return this;
		}

		public Pass executes(PassBody body) {
			this.body = body;
			return this;
		}
	}

	private final Map<String, ResourceDecl> resources = new LinkedHashMap<>();
	private final List<ResourceDecl> resourceList = new ArrayList<>();
	private final Map<String, Pass> passes = new LinkedHashMap<>();
	private final BitSet outputs = new BitSet();

	/** A texture the graph creates and frees itself. */
	public Resource texture(String name, TextureSpec spec) {
		return declare(name, spec);
	}

	/** A texture that exists outside the graph (the game's own targets); supplied when the graph runs. */
	public Resource external(String name) {
		return declare(name, null);
	}

	private Resource declare(String name, TextureSpec spec) {
		if (resources.containsKey(name))
			throw new GraphException("two textures are named " + name);
		Resource id = new Resource(resourceList.size(), name);
		ResourceDecl decl = new ResourceDecl(id, spec);
		resources.put(name, decl);
		resourceList.add(decl);
		return id;
	}

	/** Declares the next pass to run. */
	public Pass pass(String name) {
		if (passes.containsKey(name))
			throw new GraphException("two passes are named " + name);
		Pass pass = new Pass(name);
		passes.put(name, pass);
		return pass;
	}

	/** Marks a texture as something the frame wants: whatever writes it, and all that depends on, is kept. */
	public void output(Resource resource) {
		outputs.set(resource.index());
	}

	public CompiledGraph compile() {
		List<Pass> declared = new ArrayList<>(passes.values());

		// a pass is kept if it has a side effect or writes something a later kept pass (or the frame) needs
		BitSet needed = (BitSet) outputs.clone();
		boolean[] live = new boolean[declared.size()];
		for (int i = declared.size() - 1; i >= 0; i--) {
			Pass pass = declared.get(i);
			boolean wanted = pass.sideEffect;
			for (Resource write : pass.writes)
				wanted |= needed.get(write.index());
			if (!wanted)
				continue;
			live[i] = true;
			for (Resource read : pass.reads)
				needed.set(read.index());
		}

		List<Pass> kept = new ArrayList<>();
		List<String> culled = new ArrayList<>();
		for (int i = 0; i < declared.size(); i++) {
			if (live[i])
				kept.add(declared.get(i));
			else
				culled.add(declared.get(i).name);
		}

		// when each texture is first and last touched, among the kept passes
		int[] first = new int[resourceList.size()], last = new int[resourceList.size()];
		java.util.Arrays.fill(first, -1);
		java.util.Arrays.fill(last, -1);
		BitSet written = new BitSet();
		for (int i = 0; i < kept.size(); i++) {
			Pass pass = kept.get(i);
			for (Resource read : pass.reads) {
				ResourceDecl decl = resourceList.get(read.index());
				if (decl.spec != null && !written.get(read.index()))
					throw new GraphException("pass " + pass.name + " reads " + read.name() + " before any pass has written it");
				touch(first, last, read.index(), i);
			}
			for (Resource write : pass.writes) {
				written.set(write.index());
				touch(first, last, write.index(), i);
			}
		}

		// textures of the same kind that are never alive together share one real texture
		int[] slotOf = new int[resourceList.size()];
		java.util.Arrays.fill(slotOf, -1);
		List<TextureSpec> slotSpecs = new ArrayList<>();
		List<Integer> slotFreeAfter = new ArrayList<>();
		Integer[] order = new Integer[resourceList.size()];
		for (int i = 0; i < order.length; i++)
			order[i] = i;
		java.util.Arrays.sort(order, (a, b) -> Integer.compare(first[a], first[b]));
		for (int index : order) {
			ResourceDecl decl = resourceList.get(index);
			if (decl.spec == null || first[index] < 0)
				continue;
			int slot = -1;
			for (int s = 0; s < slotSpecs.size(); s++)
				if (slotSpecs.get(s).equals(decl.spec) && slotFreeAfter.get(s) < first[index]) {
					slot = s;
					break;
				}
			if (slot < 0) {
				slot = slotSpecs.size();
				slotSpecs.add(decl.spec);
				slotFreeAfter.add(last[index]);
			} else {
				slotFreeAfter.set(slot, last[index]);
			}
			slotOf[index] = slot;
		}

		return new CompiledGraph(kept, List.copyOf(culled), List.copyOf(resourceList), slotOf, List.copyOf(slotSpecs));
	}

	private static void touch(int[] first, int[] last, int resource, int pass) {
		if (first[resource] < 0)
			first[resource] = pass;
		last[resource] = pass;
	}
}
