package com.comedymonkey.worldrender.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.comedymonkey.worldrender.gfx.api.GpuTexture;
import com.comedymonkey.worldrender.gfx.api.TextureFormat;
import com.comedymonkey.worldrender.graph.RenderGraph.GraphException;
import com.comedymonkey.worldrender.graph.RenderGraph.Resource;
import com.comedymonkey.worldrender.graph.RenderGraph.TextureSpec;
import com.comedymonkey.worldrender.memory.MemoryBudget;
import com.comedymonkey.worldrender.memory.MemoryCategory;
import com.comedymonkey.worldrender.testing.FakeDevice;

class RenderGraphTest {
	private static final TextureSpec HDR = new TextureSpec(64, 64, TextureFormat.RGBA16F, MemoryCategory.FRAME);
	private static final TextureSpec HALF = new TextureSpec(32, 32, TextureFormat.RGBA16F, MemoryCategory.FRAME);

	@Test
	void passesNothingDependsOnAreDropped() {
		RenderGraph graph = new RenderGraph();
		Resource main = graph.external("main");
		Resource gbuffer = graph.texture("gbuffer", HDR), lit = graph.texture("lit", HDR), unused = graph.texture("unused", HDR);
		graph.pass("gbuffer").writes(gbuffer);
		graph.pass("debug view").reads(gbuffer).writes(unused);
		graph.pass("lighting").reads(gbuffer).writes(lit);
		graph.pass("present").reads(lit).writes(main);
		graph.output(main);

		CompiledGraph compiled = graph.compile();
		assertEquals(List.of("gbuffer", "lighting", "present"), compiled.passNames());
		assertEquals(List.of("debug view"), compiled.culledPassNames());
		assertEquals(-1, compiled.physicalIndex(unused), "a texture no kept pass touches gets no memory");
		assertEquals(-1, compiled.physicalIndex(main), "an external texture is not the graph's to create");
	}

	@Test
	void aPassWithASideEffectAlwaysRunsAndKeepsWhatItReads() {
		RenderGraph graph = new RenderGraph();
		Resource depth = graph.texture("depth", HDR);
		graph.pass("depth").writes(depth);
		graph.pass("cull").reads(depth).sideEffect();
		assertEquals(List.of("depth", "cull"), graph.compile().passNames());
	}

	@Test
	void texturesThatAreNeverNeededTogetherShareMemory() {
		RenderGraph graph = new RenderGraph();
		Resource main = graph.external("main");
		Resource a = graph.texture("a", HDR), b = graph.texture("b", HDR), c = graph.texture("c", HDR), small = graph.texture("small", HALF);
		graph.pass("1").writes(a);
		graph.pass("2").reads(a).writes(b);
		graph.pass("3").reads(b).writes(c, small);
		graph.pass("4").reads(c, small).writes(main);
		graph.output(main);

		CompiledGraph compiled = graph.compile();
		assertNotEquals(compiled.physicalIndex(a), compiled.physicalIndex(b), "b is written while a is read");
		assertEquals(compiled.physicalIndex(a), compiled.physicalIndex(c), "a is finished before c starts");
		assertNotEquals(compiled.physicalIndex(c), compiled.physicalIndex(small), "a different size never shares");
		assertEquals(3, compiled.physicalTextureCount());
	}

	@Test
	void runsPassesInOrderWithTheirRealTextures() {
		MemoryBudget budget = new MemoryBudget(1 << 30);
		FakeDevice device = new FakeDevice(budget);
		RenderGraph graph = new RenderGraph();
		Resource main = graph.external("main");
		Resource lit = graph.texture("lit", HDR);
		List<String> ran = new ArrayList<>();
		GpuTexture[] seen = new GpuTexture[2];
		graph.pass("lighting").writes(lit).executes(context -> {
			ran.add("lighting");
			seen[0] = context.texture(lit);
		});
		graph.pass("present").reads(lit).writes(main).executes(context -> {
			ran.add("present");
			seen[1] = context.texture(main);
			assertSame(seen[0], context.texture(lit));
		});
		graph.output(main);
		CompiledGraph compiled = graph.compile();

		GpuTexture mainTexture = device.importTexture("main", 7);
		List<String> timed = new ArrayList<>();
		CompiledGraph.PassListener listener = new CompiledGraph.PassListener() {
			@Override
			public void beginPass(String name) {
				timed.add("+" + name);
			}

			@Override
			public void endPass(String name) {
				timed.add("-" + name);
			}
		};
		try (CompiledGraph.Textures textures = compiled.allocate(device)) {
			assertEquals(64L * 64 * 8, budget.used(MemoryCategory.FRAME));
			compiled.execute(textures, Map.of(main, mainTexture), listener);
			assertEquals(List.of("lighting", "present"), ran);
			assertEquals(List.of("+lighting", "-lighting", "+present", "-present"), timed);
			assertSame(mainTexture, seen[1]);
			assertThrows(IllegalStateException.class, () -> compiled.execute(textures, Map.of(), listener),
				"an external texture that wasn't supplied");
		}
		assertTrue(budget.isEmpty(), "closing the graph's textures frees them");
	}

	@Test
	void mistakesInTheDeclarationAreReported() {
		RenderGraph twice = new RenderGraph();
		twice.texture("x", HDR);
		assertThrows(GraphException.class, () -> twice.texture("x", HDR));
		twice.pass("p");
		assertThrows(GraphException.class, () -> twice.pass("p"));

		RenderGraph unwritten = new RenderGraph();
		Resource x = unwritten.texture("x", HDR), out = unwritten.external("out");
		unwritten.pass("reads x").reads(x).writes(out);
		unwritten.output(out);
		GraphException e = assertThrows(GraphException.class, unwritten::compile);
		assertTrue(e.getMessage().contains("reads x") && e.getMessage().contains("before any pass has written it"), e.getMessage());
	}
}
