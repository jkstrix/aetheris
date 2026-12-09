package com.comedymonkey.aetheris.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * What the game's section walks keep from frame to frame (GameSectionWalk) is right only if every change to the game's
 * list of visible sections and to its sections' compiled states is heard of. This reads the game's bytecode, as it is on
 * the classpath, to hold it to that: the list is emptied only where VisibleSectionsMixin and LevelRendererMixin hook, it
 * is otherwise only added to at its end, and a section's compiled state is set only where CompiledSectionMixin wraps the
 * set, once in each. A new game version that changes any of it fails here, to be looked at again.
 */
class SectionWalkTargetsTest {
	private static final String RENDERER = "net/minecraft/client/renderer/LevelRenderer";
	private static final String GRAPH = "net/minecraft/client/renderer/SectionOcclusionGraph";
	private static final String SECTION = "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection";

	@Test
	void theGameEmptiesItsVisibleListOnlyWhereTheMixinsHook() throws IOException {
		ClassNode renderer = read(RENDERER);
		// for each method that reads the list, the first call after each read: emptied (setLevel, allChanged, and
		// applyFrustum before the graph fills it), added to by the graph's update, or only read
		Map<String, List<String>> uses = new TreeMap<>();
		for (MethodNode method : renderer.methods)
			for (AbstractInsnNode insn : method.instructions)
				if (insn instanceof FieldInsnNode field && field.name.equals("visibleSections")) {
					if (field.getOpcode() == Opcodes.PUTFIELD) {
						assertEquals("<init>", method.name, "the list is only ever the one made with the renderer");
						continue;
					}
					uses.computeIfAbsent(method.name, k -> new ArrayList<>()).add(nextCall(insn));
				}
		Map<String, List<String>> expected = new TreeMap<>(Map.of("setLevel", List.of("clear"), "allChanged", List.of("clear"),
			"countRenderedSections", List.of("iterator"), "setupRender", List.of("update"), "applyFrustum", List.of("clear", "addSectionsInFrustum"),
			"renderLevel", List.of("iterator"), "renderSectionLayer", List.of("iterator", "size", "size"), "renderDebug", List.of("iterator"),
			"compileSections", List.of("iterator"), "iterateVisibleBlockEntities", List.of("iterator")));
		assertEquals(expected, uses);
		// setLevel empties it only where there is no world after (with one, allChanged empties it, and is hooked)
		assertEquals(1, calls(method(renderer, "setLevel"), RENDERER, "allChanged", "()V"));
	}

	@Test
	void theGraphOnlyAddsToTheEndOfTheList() throws IOException {
		ClassNode graph = read(GRAPH);
		// update hands its list to runPartialUpdate alone, which hands it to one lambda, which only adds to it
		MethodNode update = method(graph, "update");
		assertEquals(1, loads(update, listSlot(update)));
		assertEquals(1, calls(update, GRAPH, "runPartialUpdate", null));
		MethodNode partial = method(graph, "runPartialUpdate");
		assertEquals(1, loads(partial, listSlot(partial)));
		AbstractInsnNode handed = nextReal(firstLoad(partial, listSlot(partial)));
		assertTrue(handed instanceof InvokeDynamicInsnNode, "the list goes straight into the lambda");
		MethodNode lambda = null;
		for (MethodNode method : graph.methods)
			if (method.name.startsWith("lambda$runPartialUpdate$"))
				lambda = method;
		assertNotNull(lambda);
		int slot = listSlot(lambda);
		assertEquals(1, loads(lambda, slot));
		assertEquals("add", nextCall(firstLoad(lambda, slot)));
		// addSectionsInFrustum, called only by applyFrustum on the list it has just emptied, adds and does nothing else
		MethodNode frustum = method(graph, "addSectionsInFrustum");
		assertEquals(1, loads(frustum, listSlot(frustum)));
		assertEquals("add", nextCall(firstLoad(frustum, listSlot(frustum))));
	}

	@Test
	void aSectionsCompiledStateIsSetOnlyWhereTheMixinWraps() throws IOException {
		ClassNode section = read(SECTION);
		// every read of the field is followed by get, but in setCompiled and reset, each of which sets it once
		Map<String, List<String>> uses = new TreeMap<>();
		for (String owner : List.of(SECTION, SECTION + "$RebuildTask", SECTION + "$ResortTransparencyTask", SECTION + "$CompileTask",
			"net/minecraft/client/renderer/chunk/SectionRenderDispatcher", RENDERER))
			for (MethodNode method : read(owner).methods)
				for (AbstractInsnNode insn : method.instructions)
					if (insn instanceof FieldInsnNode field && field.owner.equals(SECTION) && field.name.equals("compiled")) {
						if (field.getOpcode() == Opcodes.PUTFIELD) {
							assertEquals("<init>", method.name, "the reference is only ever the one made with the section");
							continue;
						}
						String call = nextCall(insn);
						if (!call.equals("get"))
							uses.computeIfAbsent(method.name, k -> new ArrayList<>()).add(call);
					}
		assertEquals(Map.of("setCompiled", List.of("set"), "reset", List.of("set")), uses);
		assertEquals(1, calls(method(section, "setCompiled"), "java/util/concurrent/atomic/AtomicReference", "set", "(Ljava/lang/Object;)V"));
		assertEquals(1, calls(method(section, "reset"), "java/util/concurrent/atomic/AtomicReference", "set", "(Ljava/lang/Object;)V"));
	}

	@Test
	void aCompiledStatesLayersAndBlockEntitiesAreFilledOnlyAsItIsBuilt() throws IOException {
		// read in the getters (the list's getter reads it and calls nothing), and in resortTransparency; filled by the
		// build, on the compiled state it makes and then sets
		String compiled = "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$CompiledSection";
		Map<String, List<String>> uses = new TreeMap<>();
		for (String owner : List.of(SECTION, SECTION + "$RebuildTask", SECTION + "$ResortTransparencyTask", SECTION + "$CompileTask", compiled,
			"net/minecraft/client/renderer/chunk/SectionRenderDispatcher", RENDERER))
			for (MethodNode method : read(owner).methods)
				for (AbstractInsnNode insn : method.instructions)
					if (insn instanceof FieldInsnNode field && field.owner.equals(compiled)
						&& (field.name.equals("hasBlocks") || field.name.equals("renderableBlockEntities")) && !method.name.equals("<init>"))
						uses.computeIfAbsent(method.name + " " + field.name, k -> new ArrayList<>()).add(nextCall(insn));
		assertEquals(Map.of("hasNoRenderableLayers hasBlocks", List.of("isEmpty"), "isEmpty hasBlocks", List.of("contains"),
			"getRenderableBlockEntities renderableBlockEntities", List.of(""), "resortTransparency hasBlocks", List.of("contains"),
			"doTask renderableBlockEntities", List.of("addAll"), "lambda$doTask$0 hasBlocks", List.of("add")), uses);
	}

	@Test
	void theDirtyMarkIsSetOnlyWhereTheMixinHooks() throws IOException {
		ClassNode section = read(SECTION);
		// setDirty and reset set it (both hooked), setNotDirty clears it, and the constructor's first value is set again
		// by its call to reset (through setOrigin)
		Map<String, List<Integer>> writes = new TreeMap<>();
		for (MethodNode method : section.methods)
			for (AbstractInsnNode insn : method.instructions)
				if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD && field.name.equals("dirty"))
					writes.computeIfAbsent(method.name, k -> new ArrayList<>()).add(insn.getPrevious() instanceof InsnNode value ? value.getOpcode() : -1);
		assertEquals(Map.of("<init>", List.of(Opcodes.ICONST_1), "reset", List.of(Opcodes.ICONST_1), "setDirty", List.of(Opcodes.ICONST_1),
			"setNotDirty", List.of(Opcodes.ICONST_0)), writes);
		assertEquals(1, calls(method(section, "setOrigin"), SECTION, "reset", "()V"));
		assertEquals(1, calls(method(section, "<init>"), SECTION, "setOrigin", "(III)V"));
	}

	@Test
	void theCompileWalkAsksNothingOfASectionButWhetherItIsDirty() throws IOException {
		// the one iterator of the list in compileSections; for each section the game reads its place and its mark, and only
		// a dirty one is asked more
		MethodNode compile = method(read(RENDERER), "compileSections");
		String list = "it/unimi/dsi/fastutil/objects/ObjectArrayList";
		assertEquals(1, calls(compile, list, "iterator", "()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"));
		AbstractInsnNode walk = null;
		for (AbstractInsnNode insn : compile.instructions)
			if (insn instanceof MethodInsnNode call && call.owner.equals(list) && call.name.equals("iterator"))
				walk = insn;
		List<String> after = new ArrayList<>();
		AbstractInsnNode insn = walk.getNext();
		for (; insn != null && after.size() < 5; insn = insn.getNext())
			if (insn instanceof MethodInsnNode call)
				after.add(call.name);
		assertEquals(List.of("hasNext", "next", "getOrigin", "of", "isDirty"), after);
		// (and a section not dirty goes straight back to the loop's next question)
		while (!(insn instanceof JumpInsnNode))
			insn = insn.getNext();
		assertEquals(Opcodes.IFEQ, insn.getOpcode());
		AbstractInsnNode target = ((JumpInsnNode) insn).label;
		while (target != null && !(target instanceof MethodInsnNode) && !(target instanceof JumpInsnNode))
			target = target.getNext();
		assertTrue(target instanceof JumpInsnNode && target.getOpcode() == Opcodes.GOTO, "the loop's next question");
	}

	@Test
	void theCallsTheWalksWrapAreThereOnce() throws IOException {
		ClassNode renderer = read(RENDERER);
		String list = "it/unimi/dsi/fastutil/objects/ObjectArrayList";
		assertEquals(1, calls(method(renderer, "renderSectionLayer"), list, "listIterator", "(I)Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"));
		assertEquals(1, calls(method(renderer, "applyFrustum"), GRAPH, "addSectionsInFrustum", null));
		// the translucent sort's walk, the one iterator of the list in that method, asks resortTransparency
		MethodNode layer = method(renderer, "renderSectionLayer");
		assertEquals(1, calls(layer, list, "iterator", "()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"));
		assertEquals(1, calls(layer, SECTION, "resortTransparency", null));
		assertEquals(0, calls(layer, list, "get", null));
		// the block entities' walk, the one iterator of the list in renderLevel, draws nothing for a section whose list is
		// empty: the first calls after it ask each section for its list and whether it is empty
		MethodNode level = method(renderer, "renderLevel");
		assertEquals(1, calls(level, list, "iterator", "()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"));
		AbstractInsnNode walk = null;
		for (AbstractInsnNode insn : level.instructions)
			if (insn instanceof MethodInsnNode call && call.owner.equals(list) && call.name.equals("iterator"))
				walk = insn;
		List<String> after = new ArrayList<>();
		for (AbstractInsnNode insn = walk.getNext(); insn != null && after.size() < 5; insn = insn.getNext())
			if (insn instanceof MethodInsnNode call)
				after.add(call.name);
		assertEquals(List.of("hasNext", "next", "getCompiled", "getRenderableBlockEntities", "isEmpty"), after);
		// resortTransparency does nothing but cancel the section's last sort unless its compiled state has the layer
		MethodNode resort = method(read(SECTION), "resortTransparency");
		assertEquals(1, calls(resort, "java/util/Set", "contains", "(Ljava/lang/Object;)Z"));
	}

	static ClassNode read(String name) throws IOException {
		try (InputStream in = SectionWalkTargetsTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
			assertNotNull(in, name + " on the classpath");
			ClassNode node = new ClassNode();
			new ClassReader(in).accept(node, 0);
			return node;
		}
	}

	static MethodNode method(ClassNode owner, String name) {
		MethodNode found = null;
		for (MethodNode method : owner.methods)
			if (method.name.equals(name)) {
				assertTrue(found == null, owner.name + "." + name + " is one method");
				found = method;
			}
		assertNotNull(found, owner.name + "." + name);
		return found;
	}

	static int calls(MethodNode method, String owner, String name, String descriptor) {
		int n = 0;
		for (AbstractInsnNode insn : method.instructions)
			if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && (descriptor == null || call.desc.equals(descriptor)))
				n++;
		return n;
	}

	static String nextCall(AbstractInsnNode from) {
		for (AbstractInsnNode insn = from.getNext(); insn != null; insn = insn.getNext())
			if (insn instanceof MethodInsnNode call)
				return call.name;
		return "";
	}

	private static AbstractInsnNode nextReal(AbstractInsnNode from) {
		AbstractInsnNode insn = from.getNext();
		while (insn != null && insn.getOpcode() < 0)
			insn = insn.getNext();
		return insn;
	}

	/** The local slot of a method's first List parameter. */
	private static int listSlot(MethodNode method) {
		int slot = (method.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
		for (Type argument : Type.getArgumentTypes(method.desc)) {
			if (argument.getInternalName().equals("java/util/List"))
				return slot;
			slot += argument.getSize();
		}
		throw new AssertionError(method.name + " takes a list");
	}

	private static int loads(MethodNode method, int slot) {
		int n = 0;
		for (AbstractInsnNode insn : method.instructions)
			if (insn instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == slot)
				n++;
		return n;
	}

	private static AbstractInsnNode firstLoad(MethodNode method, int slot) {
		for (AbstractInsnNode insn : method.instructions)
			if (insn instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == slot)
				return insn;
		throw new AssertionError();
	}
}
