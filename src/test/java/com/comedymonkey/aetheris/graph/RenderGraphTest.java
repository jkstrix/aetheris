package com.comedymonkey.aetheris.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.comedymonkey.aetheris.gfx.api.ComputeDevice;
import com.comedymonkey.aetheris.gfx.api.DeviceLink;
import com.comedymonkey.aetheris.gfx.api.GpuTexture;
import com.comedymonkey.aetheris.gfx.api.TextureDesc;
import com.comedymonkey.aetheris.gfx.api.TextureFormat;
import com.comedymonkey.aetheris.graph.RenderGraph.GraphException;
import com.comedymonkey.aetheris.graph.RenderGraph.Resource;
import com.comedymonkey.aetheris.graph.RenderGraph.Side;
import com.comedymonkey.aetheris.graph.RenderGraph.TextureSpec;
import com.comedymonkey.aetheris.memory.MemoryBudget;
import com.comedymonkey.aetheris.memory.MemoryCategory;
import com.comedymonkey.aetheris.testing.FakeDevice;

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

	/** Two fake devices tied together, noting every hand-over and every shared texture made and closed. */
	private static final class FakeLink implements DeviceLink {
		final FakeDevice drawing, second;
		final List<String> events;
		final List<SharedTexture> made = new ArrayList<>();
		int open;

		FakeLink(FakeDevice drawing, FakeDevice second, List<String> events) {
			this.drawing = drawing;
			this.second = second;
			this.events = events;
		}

		@Override
		public ComputeDevice second() {
			return second;
		}

		@Override
		public SharedTexture createSharedTexture(TextureDesc desc) {
			GpuTexture onDrawing = drawing.createTexture(desc), onSecond = second.createTexture(desc);
			open++;
			SharedTexture both = new SharedTexture() {
				@Override
				public GpuTexture onDrawing() {
					return onDrawing;
				}

				@Override
				public GpuTexture onSecond() {
					return onSecond;
				}

				@Override
				public void close() {
					onDrawing.close();
					onSecond.close();
					open--;
				}
			};
			made.add(both);
			return both;
		}

		@Override
		public void toSecond(Collection<SharedTexture> textures) {
			events.add("to second with " + textures.size());
		}

		@Override
		public void toDrawing(Collection<SharedTexture> textures) {
			events.add("to drawing with " + textures.size());
		}

		@Override
		public void close() {}
	}

	private static final CompiledGraph.PassListener SILENT = new CompiledGraph.PassListener() {
		@Override
		public void beginPass(String name) {}

		@Override
		public void endPass(String name) {}
	};

	@Test
	void aTextureTouchedFromBothDevicesIsSharedAndTheWorkIsHandedOver() {
		MemoryBudget drawingBudget = new MemoryBudget(1 << 30), secondBudget = new MemoryBudget(1 << 30);
		FakeDevice drawing = new FakeDevice(drawingBudget), second = new FakeDevice(secondBudget);
		List<String> events = new ArrayList<>();
		FakeLink link = new FakeLink(drawing, second, events);

		RenderGraph graph = new RenderGraph();
		Resource main = graph.external("main");
		Resource traced = graph.texture("traced", HDR), scratch = graph.texture("scratch", HDR), lit = graph.texture("lit", HDR);
		GpuTexture[] seen = new GpuTexture[4];
		graph.pass("trace").on(Side.SECOND).writes(scratch).executes(context -> {
			events.add("trace");
			assertSame(second, context.device());
			seen[0] = context.texture(scratch);
		});
		graph.pass("denoise").on(Side.SECOND).reads(scratch).writes(traced).executes(context -> {
			events.add("denoise");
			seen[1] = context.texture(traced);
		});
		graph.pass("light").reads(traced).writes(lit).executes(context -> {
			events.add("light");
			assertSame(drawing, context.device());
			seen[2] = context.texture(traced);
			seen[3] = context.texture(lit);
			assertThrows(IllegalStateException.class, () -> context.texture(scratch), "a texture that is on the other device alone");
		});
		graph.pass("present").reads(lit).writes(main);
		graph.output(main);
		CompiledGraph compiled = graph.compile();
		assertTrue(compiled.usesSecondDevice());
		assertEquals(1, compiled.sharedTextureCount(), "only the texture both devices touch is on shared memory");
		assertEquals(3, compiled.physicalTextureCount());

		assertThrows(IllegalStateException.class, () -> compiled.allocate(drawing), "a graph with passes on the second device needs one");
		try (CompiledGraph.Textures textures = compiled.allocate(drawing, link)) {
			compiled.execute(textures, Map.of(main, drawing.importTexture("main", 7)), SILENT);
			assertEquals(List.of("to second with 1", "trace", "denoise", "to drawing with 1", "light"), events);
			assertSame(link.made.get(0).onSecond(), seen[1], "the pass on the second device is given that device's view of the shared texture");
			assertSame(link.made.get(0).onDrawing(), seen[2], "and the pass on the drawing device the other view of the same one");
			assertNotEquals(seen[0], seen[1]);
			// the scratch texture is the second device's alone, the lit one the drawing device's, the traced one on both
			assertEquals(2L * 64 * 64 * 8, secondBudget.used(MemoryCategory.FRAME));
			assertEquals(2L * 64 * 64 * 8, drawingBudget.used(MemoryCategory.FRAME));
		}
		assertEquals(0, link.open, "closing the graph's textures closes the shared ones");
		assertTrue(drawingBudget.isEmpty() && secondBudget.isEmpty());
	}

	@Test
	void theWorkEndsBackWithTheDrawingDevice() {
		FakeDevice drawing = new FakeDevice(new MemoryBudget(1 << 30)), second = new FakeDevice(new MemoryBudget(1 << 30));
		List<String> events = new ArrayList<>();
		FakeLink link = new FakeLink(drawing, second, events);

		RenderGraph graph = new RenderGraph();
		Resource a = graph.texture("a", HDR);
		graph.pass("draw").writes(a).executes(context -> events.add("draw"));
		graph.pass("measure").on(Side.SECOND).reads(a).sideEffect().executes(context -> events.add("measure"));
		CompiledGraph compiled = graph.compile();
		try (CompiledGraph.Textures textures = compiled.allocate(drawing, link)) {
			compiled.execute(textures, Map.of(), SILENT);
		}
		assertEquals(List.of("draw", "to second with 1", "measure", "to drawing with 1"), events);

		// and when a pass on the second device fails, the work is still handed back before the failure is passed on
		events.clear();
		RenderGraph failing = new RenderGraph();
		Resource b = failing.texture("b", HDR);
		failing.pass("fail").on(Side.SECOND).writes(b).sideEffect().executes(context -> {
			throw new IllegalArgumentException("no");
		});
		CompiledGraph failed = failing.compile();
		try (CompiledGraph.Textures textures = failed.allocate(drawing, link)) {
			assertThrows(IllegalArgumentException.class, () -> failed.execute(textures, Map.of(), SILENT));
		}
		assertEquals(List.of("to second with 0", "to drawing with 0"), events);
	}

	@Test
	void texturesOnDifferentDevicesDoNotShareMemory() {
		RenderGraph graph = new RenderGraph();
		Resource a = graph.texture("a", HDR), b = graph.texture("b", HDR), c = graph.texture("c", HDR);
		graph.pass("1").writes(a).sideEffect();
		graph.pass("2").on(Side.SECOND).writes(b).sideEffect();
		graph.pass("3").writes(c).sideEffect();
		CompiledGraph compiled = graph.compile();
		assertNotEquals(compiled.physicalIndex(a), compiled.physicalIndex(b), "never alive together, but on different devices");
		assertEquals(compiled.physicalIndex(a), compiled.physicalIndex(c), "never alive together and both the drawing device's");
		assertEquals(0, compiled.sharedTextureCount());
	}

	@Test
	void aPassOnTheSecondDeviceCannotTouchATextureFromOutside() {
		RenderGraph graph = new RenderGraph();
		Resource main = graph.external("main");
		graph.pass("trace").on(Side.SECOND).writes(main);
		graph.output(main);
		GraphException e = assertThrows(GraphException.class, graph::compile);
		assertTrue(e.getMessage().contains("trace") && e.getMessage().contains("main"), e.getMessage());
	}

	@Test
	void whatTheFrameWantsAtTheEndIsForTheDrawingDevice() {
		RenderGraph graph = new RenderGraph();
		Resource traced = graph.texture("traced", HDR);
		graph.pass("trace").on(Side.SECOND).writes(traced);
		graph.output(traced);
		assertEquals(1, graph.compile().sharedTextureCount(), "written on the second device and wanted by the frame, so on memory both use");
	}
}
