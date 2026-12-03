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
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The walk of the game's dirty sections (GameCompileWalk; review of the CPU at 32 chunks, change D) is exact only if it
 * hears of every change the game makes to its list of visible sections and to the sections' dirty marks. This reads the
 * game's bytecode, as it is on the classpath, to hold it to that: the places the game touches the list and sets the
 * mark are the ones the mixins hook, and each call they wrap is there once. A new game version that changes any of it
 * fails here, to be looked at again before the walk is trusted.
 */
class CompileWalkTargetsTest {
	private static final String LIST = "it/unimi/dsi/fastutil/objects/ObjectArrayList";
	private static final String GRAPH = "net/minecraft/client/renderer/SectionOcclusionGraph";

	@Test
	void theGameTouchesItsVisibleListOnlyWhereTheMixinsHook() throws IOException {
		ClassNode renderer = read("net/minecraft/client/renderer/LevelRenderer");
		// for each method that reads the list, the first call after each read: emptied (setLevel, allChanged, and
		// applyFrustum before the graph adds to it), added to (the graph's two calls, both wrapped), or only read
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

		// the three wrapped calls, each there once
		assertEquals(1, calls(method(renderer, "compileSections"), LIST, "iterator", "()Lit/unimi/dsi/fastutil/objects/ObjectListIterator;"));
		assertEquals(1, calls(method(renderer, "applyFrustum"), GRAPH, "addSectionsInFrustum", null));
		assertEquals(1, calls(method(renderer, "setupRender"), GRAPH, "update", null));
	}

	@Test
	void theGraphAddsToTheListOnlyWhereTheMixinsHook() throws IOException {
		ClassNode graph = read(GRAPH);
		// addSectionsInFrustum: one add, wrapped
		assertEquals(1, calls(method(graph, "addSectionsInFrustum"), "java/util/List", "add", "(Ljava/lang/Object;)Z"));
		// update hands its list to runPartialUpdate alone, which hands it to one lambda, which only adds to it: the update
		// adds to the end and does nothing else to it (CompileSectionsMixin stamps what it added)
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
	}

	@Test
	void theDirtyMarkIsSetOnlyWhereTheMixinHooks() throws IOException {
		ClassNode section = read("net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection");
		// setDirty and reset set it (both hooked), setNotDirty clears it, and the constructor's first value is set again
		// by its call to reset (through setOrigin)
		Map<String, List<Integer>> writes = new TreeMap<>();
		for (MethodNode method : section.methods)
			for (AbstractInsnNode insn : method.instructions)
				if (insn instanceof FieldInsnNode field && field.getOpcode() == Opcodes.PUTFIELD && field.name.equals("dirty"))
					writes.computeIfAbsent(method.name, k -> new ArrayList<>()).add(insn.getPrevious() instanceof InsnNode value ? value.getOpcode() : -1);
		assertEquals(Map.of("<init>", List.of(Opcodes.ICONST_1), "reset", List.of(Opcodes.ICONST_1), "setDirty", List.of(Opcodes.ICONST_1),
			"setNotDirty", List.of(Opcodes.ICONST_0)), writes);
		assertEquals(1, calls(method(section, "setOrigin"), "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection", "reset", "()V"));
		assertEquals(1, calls(method(section, "<init>"), "net/minecraft/client/renderer/chunk/SectionRenderDispatcher$RenderSection", "setOrigin", "(III)V"));
	}

	private static ClassNode read(String name) throws IOException {
		try (InputStream in = CompileWalkTargetsTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
			assertNotNull(in, name + " on the classpath");
			ClassNode node = new ClassNode();
			new ClassReader(in).accept(node, 0);
			return node;
		}
	}

	private static MethodNode method(ClassNode owner, String name) {
		MethodNode found = null;
		for (MethodNode method : owner.methods)
			if (method.name.equals(name)) {
				assertTrue(found == null, owner.name + "." + name + " is one method");
				found = method;
			}
		assertNotNull(found, owner.name + "." + name);
		return found;
	}

	private static int calls(MethodNode method, String owner, String name, String descriptor) {
		int n = 0;
		for (AbstractInsnNode insn : method.instructions)
			if (insn instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name) && (descriptor == null || call.desc.equals(descriptor)))
				n++;
		return n;
	}

	private static String nextCall(AbstractInsnNode from) {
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
