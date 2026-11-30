package com.comedymonkey.aetheris.mixin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Keeps a record of which of the mod's mixins were really applied.
 * <p>
 * The mixins are not marked as required (aetheris.mixins.json): if a later NeoForge build moves one of their
 * targets, or another mod overwrites a place one of them hooks, the game must still start, with vanilla rendering, and
 * not fail in its class loading whether the engine is switched on or not. What makes that safe is this record: the
 * engine refuses to switch on unless every mixin it depends on is in it ({@link #missing}), so it never runs with half
 * its hooks.
 */
public final class AetherisMixinPlugin implements IMixinConfigPlugin {
	/** Every mixin the engine depends on, and the class it changes. */
	private static final Map<String, String> TARGETS = new LinkedHashMap<>();
	static {
		TARGETS.put("EntityRenderDispatcherMixin", "net.minecraft.client.renderer.entity.EntityRenderDispatcher");
		TARGETS.put("GameRendererMixin", "net.minecraft.client.renderer.GameRenderer");
		TARGETS.put("GlStateManagerMixin", "com.mojang.blaze3d.platform.GlStateManager");
		TARGETS.put("LevelRendererMixin", "net.minecraft.client.renderer.LevelRenderer");
		TARGETS.put("LightTextureMixin", "net.minecraft.client.renderer.LightTexture");
		TARGETS.put("RenderTargetMixin", "com.mojang.blaze3d.pipeline.RenderTarget");
		TARGETS.put("SectionCompilerMixin", "net.minecraft.client.renderer.chunk.SectionCompiler");
		TARGETS.put("TextureAtlasAccessor", "net.minecraft.client.renderer.texture.TextureAtlas");
		TARGETS.put("ViewAreaMixin", "net.minecraft.client.renderer.ViewArea");
	}
	private static final Set<String> APPLIED = ConcurrentHashMap.newKeySet();

	/**
	 * The mixins that have not been applied, by name; empty when all is well. A mixin is applied when its target class
	 * is loaded, so each target is loaded first (not run: loading alone applies the mixin).
	 */
	public static List<String> missing() {
		List<String> missing = new ArrayList<>();
		for (Map.Entry<String, String> mixin : TARGETS.entrySet()) {
			try {
				Class.forName(mixin.getValue(), false, AetherisMixinPlugin.class.getClassLoader());
			} catch (ClassNotFoundException | LinkageError e) {
				// counted as missing below
			}
			if (!APPLIED.contains(mixin.getKey()))
				missing.add(mixin.getKey());
		}
		return missing;
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
		APPLIED.add(mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1));
	}

	@Override
	public void onLoad(String mixinPackage) {}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return true;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}
}
