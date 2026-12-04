package com.comedymonkey.aetheris.integration.menus;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuButton;
import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.datafixers.util.Pair;

import net.minecraft.CrashReport;
import net.minecraft.FileUtil;
import net.minecraft.SharedConstants;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.BackupConfirmScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ErrorScreen;
import net.minecraft.client.gui.screens.FaviconTexture;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.gui.screens.NoticeWithLinkScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.client.gui.screens.worldselection.OptimizeWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldSelectionList;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.nbt.NbtException;
import net.minecraft.nbt.ReportedNbtException;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.StringUtil;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageException;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;
import net.minecraft.world.level.validation.ContentValidationException;
import net.minecraft.world.level.validation.ForbiddenSymlinkInfo;

/**
 * The Play screen's Worlds: the worlds in the saves folder as cards, the last played first, with the chosen one's
 * details on the right and Play, Edit, Re-create and Delete under them. Edit opens its form in the same pane: the name,
 * then the game's tools for the world (reset its icon, open its folder, back it up, open the backups, optimise it).
 * <p>
 * Each step is the game's world list's own (WorldSelectionList, EditWorldScreen), so worlds are found, opened, renamed,
 * backed up, optimised and deleted exactly as before; the confirmations and the optimising screen are the game's.
 */
final class PlayWorlds implements AetherisPlayScreen.Part {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	/** The space between the details and the buttons, and the height of the buttons (Play, Edit and Re-create, Delete). */
	private static final int DETAILS_GAP = 8, BUTTONS_HEIGHT = 26 + 4 + 20 + 4 + 20;
	/** Whether the chosen world's details fit over its buttons (worked out in init). */
	private boolean detailsShown = true;
	static final int CARD = 40, STEP = 44;

	private final Minecraft minecraft;
	private final AetherisPlayScreen screen;
	private CompletableFuture<List<LevelSummary>> loading;
	/** The worlds, once read; null while they are being read. */
	private List<LevelSummary> all;
	private String chosen;
	private final Map<String, FaviconTexture> icons = new HashMap<>();
	private double scroll;
	private long lastClick;
	private String lastClicked;
	// the edit form: the world held open while it shows
	private LevelStorageSource.LevelStorageAccess editing;
	private String editingName;
	private boolean iconRemoved;
	private EditBox nameBox;

	PlayWorlds(Minecraft minecraft, AetherisPlayScreen screen) {
		this.minecraft = minecraft;
		this.screen = screen;
		reload();
	}

	/** Reads the saves folder again (as the game's list does after a world is opened, edited or deleted). */
	void reload() {
		LevelStorageSource.LevelCandidates candidates;
		try {
			candidates = minecraft.getLevelSource().findLevelCandidates();
		} catch (LevelStorageException e) {
			LOGGER.error("Couldn't load level list", e);
			minecraft.setScreen(new ErrorScreen(Component.translatable("selectWorld.unable_to_load"), e.getMessageComponent()));
			loading = CompletableFuture.completedFuture(List.of());
			return;
		}
		loading = candidates.isEmpty() ? CompletableFuture.completedFuture(List.of())
			: minecraft.getLevelSource().loadLevelSummaries(candidates).exceptionally(error -> {
				minecraft.delayCrash(CrashReport.forThrowable(error, "Couldn't load level list"));
				return List.of();
			});
		all = null;
	}

	private void poll() {
		if (all != null)
			return;
		List<LevelSummary> read;
		try {
			read = loading.getNow(null);
		} catch (CancellationException | CompletionException e) {
			read = List.of();
		}
		if (read == null)
			return;
		all = read;
		closeIcons();
		if (chosen == null || find(chosen) == null)
			chosen = all.isEmpty() ? null : all.get(0).getLevelId();
		clampScroll();
		screen.rebuild();
	}

	private LevelSummary find(String id) {
		if (all != null)
			for (LevelSummary summary : all)
				if (summary.getLevelId().equals(id))
					return summary;
		return null;
	}

	/** The worlds the search lets through (by name or folder, as the game's search), in their order. */
	List<LevelSummary> shown() {
		if (all == null)
			return List.of();
		String query = screen.query().toLowerCase(Locale.ROOT);
		List<LevelSummary> list = new ArrayList<>();
		for (LevelSummary summary : all)
			if (matches(query, summary.getLevelName(), summary.getLevelId()))
				list.add(summary);
		return list;
	}

	/** Whether a world is found by a search, by its name or its folder's name, as the game's own search finds it. */
	static boolean matches(String query, String name, String folder) {
		String lower = query.toLowerCase(Locale.ROOT);
		return name.toLowerCase(Locale.ROOT).contains(lower) || folder.toLowerCase(Locale.ROOT).contains(lower);
	}

	private LevelSummary selected() {
		return chosen == null ? null : find(chosen);
	}

	// ---- layout

	@Override
	public Component searchHint() {
		return Component.translatable("aetheris.play.search.worlds");
	}

	@Override
	public void init() {
		int x = screen.paneLeft, width = screen.paneRight - screen.paneLeft, bottom = screen.contentBottom;
		if (editing != null) {
			// the edit form: the name at the top, the world's tools under it, Save and Cancel at the foot
			int y = screen.contentTop + 26;
			nameBox = screen.add(new EditBox(minecraft.font, x, y, width, 18, Component.translatable("selectWorld.enterName")));
			nameBox.setMaxLength(128);
			nameBox.setValue(editingName);
			nameBox.setResponder(text -> editingName = text);
			y += 28;
			MenuButton reset = screen.add(new MenuButton(x, y, width, 20, Component.translatable("selectWorld.edit.resetIcon"), pressed -> resetIcon()));
			reset.active = !iconRemoved && editing.getIconFile().filter(Files::isRegularFile).isPresent();
			y += 24;
			screen.add(new MenuButton(x, y, width, 20, Component.translatable("selectWorld.edit.openFolder"),
				pressed -> Util.getPlatform().openPath(editing.getLevelPath(LevelResource.ROOT))));
			y += 24;
			screen.add(new MenuButton(x, y, width, 20, Component.translatable("selectWorld.edit.backup"), pressed -> EditWorldScreen.makeBackupAndShowToast(editing)));
			y += 24;
			screen.add(new MenuButton(x, y, width, 20, Component.translatable("selectWorld.edit.backupFolder"), pressed -> openBackups()));
			y += 24;
			screen.add(new MenuButton(x, y, width, 20, Component.translatable("selectWorld.edit.optimize"), pressed -> optimise()));
			int half = (width - 4) / 2;
			MenuButton save = screen.add(new MenuButton(x, bottom - 20, half, 20, Component.translatable("selectWorld.edit.save"), pressed -> save()));
			save.active = !StringUtil.isBlank(editingName);
			nameBox.setResponder(text -> {
				editingName = text;
				save.active = !StringUtil.isBlank(text);
			});
			screen.add(new MenuButton(x + width - half, bottom - 20, half, 20, CommonComponents.GUI_CANCEL, pressed -> stopEditing()));
			return;
		}
		if (all != null && all.isEmpty()) {
			// no worlds yet: an invitation to make one, in the middle
			int middle = (screen.listLeft + screen.listRight) / 2, buttonWidth = Math.min(160, screen.listRight - screen.listLeft);
			screen.add(new PrimaryButton(middle - buttonWidth / 2, screen.contentTop + 70, buttonWidth, 24, Component.translatable("aetheris.play.newWorld"),
				pressed -> CreateWorldScreen.openFresh(minecraft, screen)));
			return;
		}
		LevelSummary summary = selected();
		if (summary == null)
			return;
		// the chosen world's buttons, straight under its details (the owner, 2026-12-04): Play first, in the accent. Where the
		// pane is too short for both, the details are left out and the buttons are at its top.
		int detailsHeight = drawDetails(null, minecraft.font, summary);
		detailsShown = detailsHeight + DETAILS_GAP + BUTTONS_HEIGHT <= bottom - screen.contentTop;
		int y = detailsShown ? screen.contentTop + detailsHeight + DETAILS_GAP : screen.contentTop;
		PrimaryButton play = screen.add(new PrimaryButton(x, y, width, 26, summary.primaryActionMessage(), pressed -> join(summary)));
		play.active = summary.primaryActionActive();
		y += 30;
		int half = (width - 4) / 2;
		MenuButton edit = screen.add(new MenuButton(x, y, half, 20, Component.translatable("selectWorld.edit"), pressed -> startEditing(summary)));
		edit.active = summary.canEdit();
		MenuButton recreate = screen.add(new MenuButton(x + width - half, y, half, 20, Component.translatable("selectWorld.recreate"), pressed -> recreate(summary)));
		recreate.active = summary.canRecreate();
		y += 24;
		MenuButton delete = screen.add(new MenuButton(x, y, width, 20, Component.translatable("selectWorld.delete"), pressed -> delete(summary)));
		delete.active = summary.canDelete();
	}

	// ---- drawing

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		poll();
		Font font = minecraft.font;
		int left = screen.listLeft, right = screen.listRight, top = screen.contentTop, bottom = screen.contentBottom;
		if (all == null) {
			Component reading = Component.translatable("selectWorld.loading_list");
			graphics.drawString(font, reading, left, top + 8, TEXT_SOFT, false);
			graphics.drawString(font, LoadingDotsText.get(Util.getMillis()), left, top + 20, SUBTLE, false);
			return;
		}
		if (all.isEmpty()) {
			int middle = (left + right) / 2;
			Component first = Component.translatable("aetheris.play.worlds.none");
			graphics.drawString(font, first, middle - font.width(first) / 2, top + 30, TEXT, false);
			List<FormattedCharSequence> lines = font.split(Component.translatable("aetheris.play.worlds.none.desc"), right - left - 20);
			for (int i = 0; i < lines.size(); i++)
				graphics.drawString(font, lines.get(i), middle - font.width(lines.get(i)) / 2, top + 44 + i * 10, SUBTLE, false);
			return;
		}
		List<LevelSummary> shown = shown();
		graphics.enableScissor(left, top, right, bottom);
		for (int i = 0; i < shown.size(); i++) {
			int y = top + i * STEP - (int) scroll;
			if (y + CARD < top || y > bottom)
				continue;
			drawCard(graphics, font, shown.get(i), left, y, right, mouseX, mouseY);
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, right + 4, top, bottom, shown.size() * STEP - 4, scroll);
		if (shown.isEmpty())
			graphics.drawString(font, Component.translatable("aetheris.play.search.none"), left, top + 6, SUBTLE, false);
		if (editing != null)
			drawEditing(graphics, font);
		else {
			LevelSummary summary = selected();
			if (summary != null)
				if (detailsShown)
					drawDetails(graphics, font, summary);
		}
	}

	private void drawCard(GuiGraphics graphics, Font font, LevelSummary summary, int left, int y, int right, int mouseX, int mouseY) {
		boolean isChosen = summary.getLevelId().equals(chosen);
		boolean hovered = mouseX >= left && mouseX < right && mouseY >= y && mouseY < y + CARD && mouseY >= screen.contentTop && mouseY < screen.contentBottom;
		PlayDraw.card(graphics, left, y, right, y + CARD, isChosen, hovered);
		drawIcon(graphics, summary, left + 4, y + 4, 32);
		int textLeft = left + 42, textWidth = right - textLeft - 18;
		graphics.drawString(font, MenuDraw.ellipsis(font, Component.literal(name(summary)), textWidth), textLeft, y + 5, TEXT, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, lastPlayed(summary), textWidth), textLeft, y + 16, SUBTLE, false);
		graphics.drawString(font, MenuDraw.ellipsis(font, summary.getInfo(), textWidth), textLeft, y + 27, SUBTLE, false);
		if (!warnings(summary).isEmpty())
			PlayDraw.warning(graphics, right - 14, y + 5, REASON);
	}

	/** Draws the chosen world's details at the top of the pane (or, with no graphics, only measures them); returns their height. */
	private int drawDetails(GuiGraphics graphics, Font font, LevelSummary summary) {
		int x = screen.paneLeft, width = screen.paneRight - screen.paneLeft, top = screen.contentTop + 2, y = top;
		if (graphics != null)
			drawIcon(graphics, summary, x, y, 48);
		y += 54;
		for (FormattedCharSequence line : font.split(Component.literal(name(summary)), width)) {
			if (graphics != null)
				graphics.drawString(font, line, x, y, TEXT, false);
			y += 10;
		}
		y += 2;
		y = PlayDraw.lines(graphics, font, Component.translatable("aetheris.play.world.folder", summary.getLevelId()), x, y, width, SUBTLE, 2);
		y = PlayDraw.lines(graphics, font, lastPlayed(summary), x, y, width, SUBTLE, 2);
		y = PlayDraw.lines(graphics, font, summary.getInfo(), x, y, width, SUBTLE, 3);
		for (Component warning : warnings(summary)) {
			y += 4;
			if (graphics != null)
				PlayDraw.warning(graphics, x, y, REASON);
			y = PlayDraw.lines(graphics, font, warning, x + 12, y, width - 12, REASON, 4) - 2;
		}
		return y - top + 2;
	}

	private void drawEditing(GuiGraphics graphics, Font font) {
		graphics.drawString(font, Component.translatable("aetheris.play.world.editing"), screen.paneLeft, screen.contentTop + 2, ACCENT, false);
		graphics.drawString(font, Component.translatable("selectWorld.enterName"), screen.paneLeft, screen.contentTop + 16, SUBTLE, false);
	}

	private void drawIcon(GuiGraphics graphics, LevelSummary summary, int x, int y, int size) {
		FaviconTexture icon = icon(summary);
		RenderSystem.enableBlend();
		graphics.blit(icon.textureLocation(), x, y, 0.0F, 0.0F, size, size, size, size);
		RenderSystem.disableBlend();
	}

	/** The world's name, or as the game names a world without one. */
	private static String name(LevelSummary summary) {
		String name = summary.getLevelName();
		return StringUtil.isBlank(name) ? Component.translatable("selectWorld.world").getString() : name;
	}

	private static Component lastPlayed(LevelSummary summary) {
		long played = summary.getLastPlayed();
		return played == -1L ? Component.translatable("aetheris.play.world.neverPlayed")
			: Component.translatable("aetheris.play.world.lastPlayed", WorldSelectionList.DATE_FORMAT.format(Instant.ofEpochMilli(played)));
	}

	/** What the game's list warns of for a world (its red and gold tooltips), in words for the pane. */
	static List<Component> warnings(LevelSummary summary) {
		List<Component> list = new ArrayList<>();
		if (summary instanceof LevelSummary.SymlinkLevelSummary || summary instanceof LevelSummary.CorruptedLevelSummary)
			return list; // (the world's info line already says)
		if (summary.isLocked())
			list.add(Component.translatable("selectWorld.locked"));
		else if (summary.requiresManualConversion())
			list.add(Component.translatable("selectWorld.conversion.tooltip"));
		else if (!summary.isCompatible())
			list.add(Component.translatable("selectWorld.incompatible.tooltip"));
		else if (summary.shouldBackup()) {
			if (summary.isDowngrade())
				list.add(Component.translatable("selectWorld.tooltip.fromNewerVersion1").append(" ").append(Component.translatable("selectWorld.tooltip.fromNewerVersion2")));
			else if (!SharedConstants.getCurrentVersion().isStable())
				list.add(Component.translatable("selectWorld.tooltip.snapshot1").append(" ").append(Component.translatable("selectWorld.tooltip.snapshot2")));
		}
		if (summary.isExperimental())
			list.add(Component.translatable("selectWorld.experimental"));
		return list;
	}

	// ---- icons, as the game's list loads them

	private FaviconTexture icon(LevelSummary summary) {
		return icons.computeIfAbsent(summary.getLevelId(), id -> {
			FaviconTexture icon = FaviconTexture.forWorld(minecraft.getTextureManager(), id);
			Path file = validIconFile(summary.getIcon());
			if (file != null)
				try (InputStream stream = Files.newInputStream(file)) {
					icon.upload(NativeImage.read(stream));
				} catch (Throwable e) {
					LOGGER.error("Invalid icon for world {}", id, e);
					icon.clear();
				}
			else
				icon.clear();
			return icon;
		});
	}

	/** The world's icon file if it may be read (as WorldSelectionList checks it: no forbidden links, a regular file). */
	private Path validIconFile(Path file) {
		if (file == null)
			return null;
		try {
			BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
			if (attributes.isSymbolicLink()) {
				List<ForbiddenSymlinkInfo> forbidden = minecraft.directoryValidator().validateSymlink(file);
				if (!forbidden.isEmpty()) {
					LOGGER.warn("{}", ContentValidationException.getMessage(file, forbidden));
					return null;
				}
				attributes = Files.readAttributes(file, BasicFileAttributes.class);
			}
			return attributes.isRegularFile() ? file : null;
		} catch (NoSuchFileException e) {
			return null;
		} catch (IOException e) {
			LOGGER.error("could not validate symlink", e);
			return null;
		}
	}

	private void closeIcons() {
		icons.values().forEach(FaviconTexture::close);
		icons.clear();
	}

	// ---- the game's steps

	private void join(LevelSummary summary) {
		if (!summary.primaryActionActive())
			return;
		if (summary instanceof LevelSummary.SymlinkLevelSummary)
			minecraft.setScreen(NoticeWithLinkScreen.createWorldSymlinkWarningScreen(() -> minecraft.setScreen(screen)));
		else
			minecraft.createWorldOpenFlows().openWorld(summary.getLevelId(), () -> {
				reload();
				minecraft.setScreen(screen);
			});
	}

	private void delete(LevelSummary summary) {
		minecraft.setScreen(new ConfirmScreen(yes -> {
			if (yes) {
				minecraft.setScreen(new ProgressScreen(true));
				String id = summary.getLevelId();
				try (LevelStorageSource.LevelStorageAccess access = minecraft.getLevelSource().createAccess(id)) {
					access.deleteLevel();
				} catch (IOException e) {
					SystemToast.onWorldDeleteFailure(minecraft, id);
					LOGGER.error("Failed to delete world {}", id, e);
				}
				chosen = null;
				reload();
			}
			minecraft.setScreen(screen);
		}, Component.translatable("selectWorld.deleteQuestion"), Component.translatable("selectWorld.deleteWarning", summary.getLevelName()),
			Component.translatable("selectWorld.deleteButton"), CommonComponents.GUI_CANCEL));
	}

	private void startEditing(LevelSummary summary) {
		String id = summary.getLevelId();
		LevelStorageSource.LevelStorageAccess access;
		try {
			access = minecraft.getLevelSource().validateAndCreateAccess(id);
		} catch (IOException e) {
			SystemToast.onWorldAccessFailure(minecraft, id);
			LOGGER.error("Failed to access level {}", id, e);
			reload();
			return;
		} catch (ContentValidationException e) {
			LOGGER.warn("{}", e.getMessage());
			minecraft.setScreen(NoticeWithLinkScreen.createWorldSymlinkWarningScreen(() -> minecraft.setScreen(screen)));
			return;
		}
		try {
			editingName = access.getSummary(access.getDataTag()).getLevelName();
		} catch (NbtException | ReportedNbtException | IOException e) {
			access.safeClose();
			SystemToast.onWorldAccessFailure(minecraft, id);
			LOGGER.error("Failed to load world data {}", id, e);
			reload();
			return;
		}
		editing = access;
		iconRemoved = false;
		screen.rebuild();
		screen.setFocused(nameBox);
	}

	private void save() {
		try {
			editing.renameLevel(editingName);
		} catch (NbtException | ReportedNbtException | IOException e) {
			LOGGER.error("Failed to access world '{}'", editing.getLevelId(), e);
			SystemToast.onWorldAccessFailure(minecraft, editing.getLevelId());
		}
		stopEditing();
		reload();
	}

	private void resetIcon() {
		editing.getIconFile().ifPresent(file -> org.apache.commons.io.FileUtils.deleteQuietly(file.toFile()));
		iconRemoved = true;
		closeIcons();
		reload();
		screen.rebuild();
	}

	private void openBackups() {
		Path path = minecraft.getLevelSource().getBackupPath();
		try {
			FileUtil.createDirectoriesSafe(path);
		} catch (IOException e) {
			LOGGER.warn("Could not make the backups folder {}", path, e);
			return;
		}
		Util.getPlatform().openPath(path);
	}

	private void optimise() {
		LevelStorageSource.LevelStorageAccess access = editing;
		minecraft.setScreen(new BackupConfirmScreen(() -> minecraft.setScreen(screen), (backUp, eraseCache) -> {
			if (backUp)
				EditWorldScreen.makeBackupAndShowToast(access);
			// (the game's optimising screen; when it is done the world is let go and the list read again, as after the game's edit screen)
			editing = null;
			minecraft.setScreen(OptimizeWorldScreen.create(minecraft, changed -> {
				access.safeClose();
				reload();
				minecraft.setScreen(screen);
			}, minecraft.getFixerUpper(), access, eraseCache));
		}, Component.translatable("optimizeWorld.confirm.title"), Component.translatable("optimizeWorld.confirm.description"), true));
	}

	private void stopEditing() {
		if (editing != null) {
			editing.safeClose();
			editing = null;
		}
		screen.rebuild();
	}

	private void recreate(LevelSummary summary) {
		try (LevelStorageSource.LevelStorageAccess access = minecraft.getLevelSource().validateAndCreateAccess(summary.getLevelId())) {
			Pair<LevelSettings, WorldCreationContext> pair = minecraft.createWorldOpenFlows().recreateWorldData(access);
			LevelSettings settings = pair.getFirst();
			WorldCreationContext context = pair.getSecond();
			Path packs = CreateWorldScreen.createTempDataPackDirFromExistingWorld(access.getLevelPath(LevelResource.DATAPACK_DIR), minecraft);
			context.validate();
			if (context.options().isOldCustomizedWorld())
				minecraft.setScreen(new ConfirmScreen(yes -> minecraft.setScreen(yes ? CreateWorldScreen.createFromExisting(minecraft, screen, settings, context, packs) : screen),
					Component.translatable("selectWorld.recreate.customized.title"), Component.translatable("selectWorld.recreate.customized.text"),
					CommonComponents.GUI_PROCEED, CommonComponents.GUI_CANCEL));
			else
				minecraft.setScreen(CreateWorldScreen.createFromExisting(minecraft, screen, settings, context, packs));
		} catch (ContentValidationException e) {
			LOGGER.warn("{}", e.getMessage());
			minecraft.setScreen(NoticeWithLinkScreen.createWorldSymlinkWarningScreen(() -> minecraft.setScreen(screen)));
		} catch (Exception e) {
			LOGGER.error("Unable to recreate world", e);
			minecraft.setScreen(new AlertScreen(() -> minecraft.setScreen(screen), Component.translatable("selectWorld.recreate.error.title"),
				Component.translatable("selectWorld.recreate.error.text")));
		}
	}

	// ---- input

	@Override
	public boolean mouseClicked(double mouseX, double mouseY, int button) {
		if (button != 0 || mouseX < screen.listLeft || mouseX >= screen.listRight || mouseY < screen.contentTop || mouseY >= screen.contentBottom)
			return false;
		List<LevelSummary> shown = shown();
		int index = (int) ((mouseY - screen.contentTop + scroll) / STEP);
		if (index < 0 || index >= shown.size() || (mouseY - screen.contentTop + scroll) - index * STEP >= CARD)
			return false;
		LevelSummary summary = shown.get(index);
		String id = summary.getLevelId();
		boolean twice = id.equals(lastClicked) && Util.getMillis() - lastClick < 250L;
		lastClick = Util.getMillis();
		lastClicked = id;
		if (twice && editing == null) {
			if (summary.primaryActionActive()) {
				minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
				join(summary);
			}
			return true;
		}
		choose(id);
		return true;
	}

	private void choose(String id) {
		if (id.equals(chosen))
			return;
		if (editing != null) {
			editing.safeClose();
			editing = null;
		}
		chosen = id;
		LevelSummary summary = selected();
		if (summary != null)
			minecraft.getNarrator().sayNow(Component.translatable("narrator.select", name(summary)));
		screen.rebuild();
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double amount) {
		if (mouseX < screen.listLeft || mouseX >= screen.listRight + 8 || mouseY < screen.contentTop || mouseY >= screen.contentBottom)
			return false;
		scroll -= amount * 20;
		clampScroll();
		return true;
	}

	private void clampScroll() {
		int total = shown().size() * STEP - 4, visible = screen.contentBottom - screen.contentTop;
		scroll = Math.max(0, Math.min(scroll, Math.max(0, total - visible)));
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (editing != null)
			return false;
		List<LevelSummary> shown = shown();
		if (shown.isEmpty())
			return false;
		int index = -1;
		for (int i = 0; i < shown.size(); i++)
			if (shown.get(i).getLevelId().equals(chosen))
				index = i;
		if (key == GLFW.GLFW_KEY_DOWN || key == GLFW.GLFW_KEY_UP) {
			int next = Math.max(0, Math.min(shown.size() - 1, index + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1)));
			choose(shown.get(next).getLevelId());
			ensureVisible(next);
			return true;
		}
		if ((key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) && index >= 0 && screen.getFocused() == null) {
			LevelSummary summary = shown.get(index);
			if (summary.primaryActionActive()) {
				minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
				join(summary);
			}
			return true;
		}
		return false;
	}

	private void ensureVisible(int index) {
		int y = index * STEP, visible = screen.contentBottom - screen.contentTop;
		if (y < scroll)
			scroll = y;
		else if (y + CARD > scroll + visible)
			scroll = y + CARD - visible;
		clampScroll();
	}

	@Override
	public void tick() {}

	@Override
	public void removed() {
		// (the icons are let go while another screen shows, as the game's list does, and loaded again on return)
		closeIcons();
	}

	@Override
	public void closing() {
		if (editing != null) {
			editing.safeClose();
			editing = null;
		}
		closeIcons();
	}

	@Override
	public boolean back() {
		if (editing != null) {
			stopEditing();
			return true;
		}
		return false;
	}

	/** The button the eye goes to first (Play, New world): the accent's edge and tint, as Continue on the title screen. */
	static final class PrimaryButton extends MenuButton {
		PrimaryButton(int x, int y, int width, int height, Component label, OnPress onPress) {
			super(x, y, width, height, label, onPress);
		}

		@Override
		protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
			Font font = Minecraft.getInstance().font;
			MenuDraw.primaryFace(graphics, getX(), getY(), getWidth(), getHeight(), active, isHovered(), isFocused());
			Component shown = MenuDraw.ellipsis(font, getMessage(), getWidth() - 8);
			graphics.drawString(font, shown, getX() + (getWidth() - font.width(shown)) / 2, getY() + (getHeight() - 8) / 2, active ? TEXT : DIM, false);
		}
	}
}
