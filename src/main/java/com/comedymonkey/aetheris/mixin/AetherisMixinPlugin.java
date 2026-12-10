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
		TARGETS.put("CompositeRenderTypeAccessor", "net.minecraft.client.renderer.RenderType$CompositeRenderType");
		TARGETS.put("CompositeStateAccessor", "net.minecraft.client.renderer.RenderType$CompositeState");
		TARGETS.put("EntityRenderDispatcherMixin", "net.minecraft.client.renderer.entity.EntityRenderDispatcher");
		TARGETS.put("GameRendererMixin", "net.minecraft.client.renderer.GameRenderer");
		TARGETS.put("LevelRendererMixin", "net.minecraft.client.renderer.LevelRenderer");
		TARGETS.put("LightTextureAccessor", "net.minecraft.client.renderer.LightTexture");
		TARGETS.put("LightTextureMixin", "net.minecraft.client.renderer.LightTexture");
		TARGETS.put("RenderStateShardAccessor", "net.minecraft.client.renderer.RenderStateShard");
		TARGETS.put("RenderStateShardMixin", "net.minecraft.client.renderer.RenderStateShard");
		TARGETS.put("RenderSystemMixin", "com.mojang.blaze3d.systems.RenderSystem");
		TARGETS.put("RenderTargetMixin", "com.mojang.blaze3d.pipeline.RenderTarget");
		TARGETS.put("SectionCompilerMixin", "net.minecraft.client.renderer.chunk.SectionCompiler");
		TARGETS.put("SynchedEntityDataMixin", "net.minecraft.network.syncher.SynchedEntityData");
		TARGETS.put("TextureAtlasAccessor", "net.minecraft.client.renderer.texture.TextureAtlas");
		TARGETS.put("TextureStateShardAccessor", "net.minecraft.client.renderer.RenderStateShard$EmptyTextureStateShard");
		TARGETS.put("ViewAreaMixin", "net.minecraft.client.renderer.ViewArea");
		TARGETS.put("WindowMixin", "com.mojang.blaze3d.platform.Window");
	}
	/**
	 * Mixins into other mods, by name, and the mod each needs. They are applied only when that mod is installed (their
	 * targets do not exist otherwise), and the engine does not depend on them: it asks {@link #applied} and does without
	 * what such a mixin gives when it is not there. So they are not in {@link #TARGETS}.
	 */
	private static final Map<String, String> OPTIONAL = Map.of("VeilLightRendererMixin", "veil");
	/**
	 * Mixins into the game that the engine does not depend on, and the class each changes: always applied, but not in
	 * {@link #TARGETS}, so the engine switches on without them. What uses one asks {@link #applied} first and, without
	 * it, leaves the game to do as it does (integration.SignTexts: the signs' text is then drawn by the game). The portal
	 * crossing's two (docs/phases/16-the-portal-crossing.md) need not even ask: each only leaves out something of the
	 * game's, and without it the game's purple overlay or loading screen simply stays. So does the blit to the window's back
 * buffer left out while Vulkan presents (MinecraftMixin): without it the blit is made as before. So do the menus'
	 * accessors (integration.menus.Looks): a look whose accessor is missing is not used, and the game draws its own screen;
	 * and the Play and Create world screens are not swapped in without theirs (integration.menus.Menus).
	 * And the menus' restyling (integration.menus.Restyle): without one of its mixins, that widget is drawn as the game's.
	 * And the HUD's messages (integration.hud.Hud): a part whose mixins are not all applied is left to the game.
	 * And the hooks that let the game's section walks keep their lists from frame to frame (integration.GameSectionWalk):
	 * without them each list is found again once a frame, or the game walks its own.
	 */
	public static final Map<String, String> NOT_DEPENDED_ON = Map.ofEntries(Map.entry("BlockEntityPassMixin", "net.minecraft.client.renderer.LevelRenderer"),
		Map.entry("SignRendererMixin", "net.minecraft.client.renderer.blockentity.SignRenderer"),
		Map.entry("GuiMixin", "net.minecraft.client.gui.Gui"),
		Map.entry("ItemEntityRendererMixin", "net.minecraft.client.renderer.entity.ItemEntityRenderer"),
		Map.entry("ItemGlowMixin", "net.minecraft.client.renderer.entity.ItemRenderer"),
		Map.entry("ItemGlowHandMixin", "net.minecraft.client.renderer.ItemInHandRenderer"),
		Map.entry("ItemGlowPassMixin", "net.minecraft.client.renderer.LevelRenderer"),
		Map.entry("ArmourGlowMixin", "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer"),
		Map.entry("FontManagerMixin", "net.minecraft.client.gui.font.FontManager"),
		Map.entry("ReceivingLevelScreenMixin", "net.minecraft.client.gui.screens.ReceivingLevelScreen"),
		Map.entry("MinecraftMixin", "net.minecraft.client.Minecraft"),
		Map.entry("RenderSectionMixin", "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection"),
		Map.entry("AbstractWidgetAccessor", "net.minecraft.client.gui.components.AbstractWidget"),
		Map.entry("AlertScreenAccessor", "net.minecraft.client.gui.screens.AlertScreen"),
		Map.entry("AdvancementsScreenAccessor", "net.minecraft.client.gui.screens.advancements.AdvancementsScreen"),
		Map.entry("OptionsSubScreenAccessor", "net.minecraft.client.gui.screens.options.OptionsSubScreen"),
		Map.entry("OptionsScreenAccessor", "net.minecraft.client.gui.screens.options.OptionsScreen"),
		Map.entry("TelemetryInfoScreenAccessor", "net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen"),
		Map.entry("CreditsAndAttributionScreenAccessor", "net.minecraft.client.gui.screens.CreditsAndAttributionScreen"),
		Map.entry("StatsScreenAccessor", "net.minecraft.client.gui.screens.achievement.StatsScreen"),
		Map.entry("SocialInteractionsScreenAccessor", "net.minecraft.client.gui.screens.social.SocialInteractionsScreen"),
		Map.entry("ModListScreenAccessor", "net.neoforged.neoforge.client.gui.ModListScreen"),
		Map.entry("ConfirmLinkScreenAccessor", "net.minecraft.client.gui.screens.ConfirmLinkScreen"),
		Map.entry("ConfirmScreenAccessor", "net.minecraft.client.gui.screens.ConfirmScreen"),
		Map.entry("ErrorScreenAccessor", "net.minecraft.client.gui.screens.ErrorScreen"),
		Map.entry("GenericWaitingScreenAccessor", "net.minecraft.client.gui.screens.GenericWaitingScreen"),
		Map.entry("LevelLoadingScreenAccessor", "net.minecraft.client.gui.screens.LevelLoadingScreen"),
		Map.entry("NoticeWithLinkScreenAccessor", "net.minecraft.client.gui.screens.NoticeWithLinkScreen"),
		Map.entry("ProgressScreenAccessor", "net.minecraft.client.gui.screens.ProgressScreen"),
		Map.entry("ReceivingLevelScreenAccessor", "net.minecraft.client.gui.screens.ReceivingLevelScreen"),
		Map.entry("AbstractButtonMixin", "net.minecraft.client.gui.components.AbstractButton"),
		Map.entry("AbstractSelectionListMixin", "net.minecraft.client.gui.components.AbstractSelectionList"),
		Map.entry("AbstractSliderButtonMixin", "net.minecraft.client.gui.components.AbstractSliderButton"),
		Map.entry("CheckboxMixin", "net.minecraft.client.gui.components.Checkbox"),
		Map.entry("DeathScreenAccessor", "net.minecraft.client.gui.screens.DeathScreen"),
		Map.entry("SelectWorldScreenAccessor", "net.minecraft.client.gui.screens.worldselection.SelectWorldScreen"),
		Map.entry("JoinMultiplayerScreenAccessor", "net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen"),
		Map.entry("CreateWorldScreenAccessor", "net.minecraft.client.gui.screens.worldselection.CreateWorldScreen"),
		Map.entry("EditBoxMixin", "net.minecraft.client.gui.components.EditBox"),
		Map.entry("MenuBackgroundMixin", "net.minecraft.client.gui.screens.Screen"),
		Map.entry("OptionsMixin", "net.minecraft.client.Options"),
		Map.entry("ResourcePackDefaultsMixin", "net.minecraft.client.Options"),
		Map.entry("VertexConsumerFlameMixin", "com.mojang.blaze3d.vertex.VertexConsumer"),
		Map.entry("BossHealthOverlayMixin", "net.minecraft.client.gui.components.BossHealthOverlay"),
		Map.entry("ToastComponentMixin", "net.minecraft.client.gui.components.toasts.ToastComponent"),
		Map.entry("GuiGraphicsToastMixin", "net.minecraft.client.gui.GuiGraphics"),
		Map.entry("AdvancementToastAccessor", "net.minecraft.client.gui.components.toasts.AdvancementToast"),
		Map.entry("RecipeToastAccessor", "net.minecraft.client.gui.components.toasts.RecipeToast"),
		Map.entry("SystemToastAccessor", "net.minecraft.client.gui.components.toasts.SystemToast"),
		Map.entry("TutorialToastAccessor", "net.minecraft.client.gui.components.toasts.TutorialToast"),
		Map.entry("VisibleSectionsMixin", "net.minecraft.client.renderer.LevelRenderer"),
		Map.entry("CompiledSectionMixin", "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection"),
		Map.entry("TranslucentResortMixin", "net.minecraft.client.renderer.LevelRenderer"),
		Map.entry("BlockEntityWalkMixin", "net.minecraft.client.renderer.LevelRenderer"),
		Map.entry("SectionDirtyMixin", "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection"),
		Map.entry("CompileWalkMixin", "net.minecraft.client.renderer.LevelRenderer"));
	private static final Set<String> APPLIED = ConcurrentHashMap.newKeySet();

	/**
	 * Whether a mixin, by its class's simple name, has been applied. A mixin is applied when its target class is first
	 * loaded, so for a mixin into another mod this says nothing until that mod has loaded the class.
	 */
	public static boolean applied(String mixin) {
		return APPLIED.contains(mixin);
	}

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
		String mod = OPTIONAL.get(mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1));
		if (mod == null)
			return true;
		// The mods as the loader has found them, a list that exists before any mod is constructed (mixins are applied
		// before NeoForge's ModList is ready). Should it not be there for some reason, the mixin is left out: the engine
		// then does without it.
		try {
			net.neoforged.fml.loading.LoadingModList mods = net.neoforged.fml.loading.LoadingModList.get();
			return mods != null && mods.getModFileById(mod) != null;
		} catch (LinkageError | RuntimeException e) {
			return false;
		}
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
