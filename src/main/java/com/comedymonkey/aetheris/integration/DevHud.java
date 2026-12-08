package com.comedymonkey.aetheris.integration;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.core.EngineController;
import com.comedymonkey.aetheris.integration.hud.Hud;

import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.AdvancementToast;
import net.minecraft.client.gui.components.toasts.RecipeToast;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.Toast;
import net.minecraft.client.gui.components.toasts.ToastComponent;
import net.minecraft.client.gui.components.toasts.TutorialToast;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBossEventPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.BossEvent;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * A development aid, off unless the game is started with {@code -Daetheris.devHud=true}: once the terrain has settled
 * it shows the boss bars, toasts and advancement ribbons ({@link Hud}) and saves three pictures as they play: hud-1 with
 * a challenge's ribbon and every kind of card, hud-2 with a goal's, hud-3 with a task's. Everything is made on the client
 * alone (the boss bars through the overlay's own packets, the toasts and advancements added to the game's toasts), so
 * nothing is written to the world. Left out of the release jars (gradle/dev-only.txt).
 */
final class DevHud {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	static final boolean WANTED = Boolean.getBoolean("aetheris.devHud");
	/** The pictures, by milliseconds from the start. */
	private static final long HIT = 800, FIRST = 1200, SECOND = 4000, THIRD = 8700, END = 12000;
	private static final List<ServerBossEvent> BARS = new ArrayList<>();
	private static ServerBossEvent dragon;
	private static TutorialToast tutorial;
	private static long began;
	private static int stage;

	private DevHud() {}

	static void afterFrame(EngineController controller) {
		Minecraft mc = Minecraft.getInstance();
		long now = System.currentTimeMillis();
		switch (stage) {
		case 0 -> {
			if (mc.level == null || mc.player == null || mc.screen != null || controller.engine() == null || !controller.engine().terrainSettled())
				return;
			LOGGER.info("HUD pictures: boss bars {}, toasts {}, ribbons {}", Hud.on(Hud.Part.BOSS_BARS), Hud.on(Hud.Part.TOASTS), Hud.on(Hud.Part.RIBBONS));
			begin(mc);
			began = now;
			stage++;
		}
		case 1 -> {
			if (now - began < HIT)
				return;
			// a hit, for the trail of health lost
			dragon.setProgress(0.62f);
			mc.gui.getBossOverlay().update(ClientboundBossEventPacket.createUpdateProgressPacket(dragon));
			stage++;
		}
		case 2 -> picture(mc, now, FIRST, "hud-1");
		case 3 -> picture(mc, now, SECOND, "hud-2");
		case 4 -> picture(mc, now, THIRD, "hud-3");
		case 5 -> {
			if (now - began < END)
				return;
			for (ServerBossEvent bar : BARS)
				mc.gui.getBossOverlay().update(ClientboundBossEventPacket.createRemovePacket(bar.getId()));
			tutorial.hide();
			LOGGER.info("HUD pictures saved; boss bars {}, toasts {}, ribbons {} (false: failed to the game's own)", !Hud.failed(Hud.Part.BOSS_BARS),
				!Hud.failed(Hud.Part.TOASTS), !Hud.failed(Hud.Part.RIBBONS));
			stage++;
			if (Boolean.getBoolean("aetheris.devQuit")) {
				LOGGER.info("Development pictures done: quitting, as asked");
				mc.stop();
			}
		}
		default -> {}
		}
	}

	private static void picture(Minecraft mc, long now, long at, String name) {
		if (now - began < at)
			return;
		DevScreenshots.grab(mc, name);
		stage++;
	}

	private static void begin(Minecraft mc) {
		// the boss bars: the dragon (struck a moment later), the wither, and a raid in ten notches
		dragon = bar(mc, Component.translatable("entity.minecraft.ender_dragon"), BossEvent.BossBarColor.PINK, BossEvent.BossBarOverlay.PROGRESS, 0.8f);
		bar(mc, Component.translatable("entity.minecraft.wither"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS, 0.35f);
		bar(mc, Component.translatable("event.minecraft.raid").append(" - ").append(Component.translatable("event.minecraft.raid.raiders_remaining", 7)),
			BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10, 0.4f);
		ToastComponent toasts = mc.getToasts();
		// a tip with its key, part done
		tutorial = new TutorialToast(TutorialToast.Icons.TREE, Component.translatable("tutorial.punch_tree.title"),
			Component.translatable("tutorial.punch_tree.description", Component.keybind("key.attack")), true);
		tutorial.updateProgress(0.4f);
		toasts.addToast(tutorial);
		// recipes, five, so that the card says how many more
		for (String recipe : new String[] { "crafting_table", "furnace", "chest", "torch", "stone_pickaxe" })
			mc.level.getRecipeManager().byKey(ResourceLocation.withDefaultNamespace(recipe)).ifPresent(holder -> RecipeToast.addOrUpdate(toasts, holder));
		// a warning and a notice
		SystemToast.multiline(mc, SystemToast.SystemToastId.UNSECURE_SERVER_WARNING, Component.translatable("multiplayer.unsecureserver.toast.title"),
			Component.translatable("multiplayer.unsecureserver.toast"));
		SystemToast.add(toasts, SystemToast.SystemToastId.WORLD_BACKUP, Component.translatable("selectWorld.edit.backupCreated", "New World"),
			Component.translatable("selectWorld.edit.backupSize", 12));
		// another mod's toast, as one draws its own: the game's toast sprite behind, an item, dark words
		toasts.addToast(new Toast() {
			@Override
			public Visibility render(GuiGraphics graphics, ToastComponent component, long time) {
				graphics.blitSprite(ResourceLocation.withDefaultNamespace("toast/advancement"), 0, 0, width(), height());
				graphics.renderFakeItem(new ItemStack(Items.FILLED_MAP), 8, 8);
				graphics.drawString(component.getMinecraft().font, "Waypoint saved", 30, 7, 0xFF500050, false);
				graphics.drawString(component.getMinecraft().font, "Home, 120 64 -38", 30, 18, 0xFF000000, false);
				return time >= 5000 * component.getNotificationDisplayTimeMultiplier() ? Visibility.HIDE : Visibility.SHOW;
			}
		});
		// the advancements, loudest first: those the world knows (with their tab), or made up as they are
		toasts.addToast(new AdvancementToast(advancement(mc, "nether/return_to_sender", Items.FIRE_CHARGE, AdvancementType.CHALLENGE)));
		toasts.addToast(new AdvancementToast(advancement(mc, "end/dragon_egg", Items.DRAGON_EGG, AdvancementType.GOAL)));
		toasts.addToast(new AdvancementToast(advancement(mc, "story/mine_diamond", Items.DIAMOND, AdvancementType.TASK)));
	}

	private static ServerBossEvent bar(Minecraft mc, Component name, BossEvent.BossBarColor colour, BossEvent.BossBarOverlay overlay, float progress) {
		ServerBossEvent bar = new ServerBossEvent(name, colour, overlay);
		bar.setProgress(progress);
		mc.gui.getBossOverlay().update(ClientboundBossEventPacket.createAddPacket(bar));
		BARS.add(bar);
		return bar;
	}

	private static AdvancementHolder advancement(Minecraft mc, String path, net.minecraft.world.level.ItemLike icon, AdvancementType type) {
		ResourceLocation id = ResourceLocation.withDefaultNamespace(path);
		AdvancementHolder known = mc.player.connection.getAdvancements().get(id);
		if (known != null && known.value().display().isPresent())
			return known;
		String key = "advancements." + path.replace('/', '.');
		return Advancement.Builder.advancement().display(icon, Component.translatable(key + ".title"), Component.translatable(key + ".description"), null, type,
			true, false, false).build(id);
	}
}
