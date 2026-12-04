package com.comedymonkey.aetheris.integration.settings;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.comedymonkey.aetheris.integration.menus.kit.MenuDraw;
import com.google.common.hash.Hashing;
import com.mojang.blaze3d.platform.NativeImage;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.packs.PackSelectionModel;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.IoSupplier;

/**
 * The Resource packs section: the packs as two lists side by side, available on the left and selected on the right, the
 * top of the selected list drawn over the rest. Click a pack to move it across; the arrows on a selected pack move it up
 * and down. Through the game's own model of the two lists (PackSelectionModel), so packs that must stay where they are,
 * or cannot be taken off, behave as on the game's own screen; the choice is put into effect as the settings close.
 * <p>
 * The Create world screen's Data packs section shows the world's data packs the same way
 * (integration.menus.AetherisCreateWorldScreen), over the game's list of them for the new world.
 */
public final class PackLists {
	private static final Logger LOGGER = LoggerFactory.getLogger("Aetheris");
	private static final ResourceLocation UNKNOWN_ICON = ResourceLocation.withDefaultNamespace("textures/misc/unknown_pack.png");
	static final int ENTRY = 36, HEAD = 16;

	private final Minecraft minecraft;
	private final Screen screen;
	private final PackRepository repository;
	private final Consumer<PackRepository> output;
	private final Path folder;
	private PackSelectionModel model;
	private final Map<String, ResourceLocation> icons = new HashMap<>();
	private double scrollAvailable, scrollSelected;
	// where the two lists were last drawn
	private int left, top, right, bottom, middle;

	/** The resource packs. */
	PackLists(Minecraft minecraft, Screen screen) {
		this(minecraft, screen, minecraft.getResourcePackRepository(), minecraft.options::updateResourcePacks, minecraft.getResourcePackDirectory());
	}

	/** Other packs: those of a repository, handed to {@code output} when chosen, with their files in {@code folder}. */
	public PackLists(Minecraft minecraft, Screen screen, PackRepository repository, Consumer<PackRepository> output, Path folder) {
		this.minecraft = minecraft;
		this.screen = screen;
		this.repository = repository;
		this.output = output;
		this.folder = folder;
	}

	/** Looks again for packs in the folder, as the section is shown. */
	public void refresh() {
		if (model == null)
			model = new PackSelectionModel(() -> {}, this::icon, repository, output);
		else
			model.findNewPacks();
		icons.clear();
	}

	/** Puts the packs chosen into effect (the game loads its resources again only if they changed); true if they did. */
	public boolean commit() {
		if (model == null)
			return false;
		List<String> before = List.copyOf(repository.getSelectedIds());
		model.commit();
		return !before.equals(List.copyOf(repository.getSelectedIds()));
	}

	/** Whether the packs chosen differ from those in effect (in order too). */
	public boolean changed() {
		return model != null && !model.getSelected().map(PackSelectionModel.Entry::getId).toList().equals(List.copyOf(repository.getSelectedIds()));
	}

	private List<PackSelectionModel.Entry> available() {
		return model.getUnselected().toList();
	}

	private List<PackSelectionModel.Entry> selected() {
		return model.getSelected().toList();
	}

	public void draw(GuiGraphics graphics, Font font, int left, int top, int right, int bottom, int mouseX, int mouseY) {
		if (model == null)
			refresh();
		this.left = left;
		this.top = top;
		this.right = right;
		this.bottom = bottom;
		this.middle = (left + right) / 2;
		drawList(graphics, font, Component.translatable("pack.available.title"), available(), left, middle - 6, scrollAvailable, false, mouseX, mouseY);
		drawList(graphics, font, Component.translatable("pack.selected.title"), selected(), middle + 6, right, scrollSelected, true, mouseX, mouseY);
	}

	private void drawList(GuiGraphics graphics, Font font, Component title, List<PackSelectionModel.Entry> entries, int x0, int x1, double scroll,
		boolean selected, int mouseX, int mouseY) {
		MenuDraw.heading(graphics, font, title, x0, top, x1);
		int listTop = top + HEAD, total = entries.size() * ENTRY;
		graphics.fill(x0, listTop, x1, bottom, CONTROL);
		graphics.enableScissor(x0, listTop, x1, bottom);
		for (int i = 0; i < entries.size(); i++) {
			int y = listTop + i * ENTRY - (int) scroll;
			if (y + ENTRY < listTop || y > bottom)
				continue;
			PackSelectionModel.Entry entry = entries.get(i);
			boolean hovered = mouseX >= x0 && mouseX < x1 && mouseY >= y && mouseY < y + ENTRY && mouseY >= listTop && mouseY < bottom;
			boolean fixed = selected ? !entry.canUnselect() : !entry.canSelect();
			if (hovered && !fixed)
				graphics.fill(x0, y, x1, y + ENTRY, HOVER);
			graphics.blit(entry.getIconTexture(), x0 + 2, y + 2, 0, 0, 32, 32, 32, 32);
			boolean compatible = entry.getCompatibility().isCompatible();
			int textLeft = x0 + 38, textWidth = x1 - textLeft - (selected ? 22 : 4);
			graphics.drawString(font, MenuDraw.ellipsis(font, entry.getTitle(), textWidth), textLeft, y + 4, compatible ? TEXT : REASON, false);
			Component line = compatible ? entry.getDescription() : entry.getCompatibility().getDescription();
			List<net.minecraft.util.FormattedCharSequence> lines = font.split(line, textWidth);
			for (int row = 0; row < Math.min(2, lines.size()); row++)
				graphics.drawString(font, lines.get(row), textLeft, y + 15 + row * 10, SUBTLE, false);
			if (selected) {
				if (entry.canMoveUp())
					arrow(graphics, x1 - 12, y + 6, true, hovered && mouseX >= x1 - 14 && mouseY < y + ENTRY / 2);
				if (entry.canMoveDown())
					arrow(graphics, x1 - 12, y + ENTRY - 12, false, hovered && mouseX >= x1 - 14 && mouseY >= y + ENTRY / 2);
			}
			if (hovered && mouseX < x1 - 14)
				screen.setTooltipForNextRenderPass(font.split(fixed ? Component.translatable("aetheris.settings.packs.fixed")
					: Component.translatable(selected ? "aetheris.settings.packs.remove" : "aetheris.settings.packs.add"), 220));
		}
		graphics.disableScissor();
		MenuDraw.scrollBar(graphics, x1 - 3, listTop, bottom, total, scroll);
		if (entries.isEmpty())
			graphics.drawString(font, Component.translatable("aetheris.settings.packs.none"), x0 + 6, listTop + 6, DIM, false);
	}

	private static void arrow(GuiGraphics graphics, int x, int y, boolean up, boolean hovered) {
		int colour = hovered ? ACCENT : TEXT_SIDE;
		for (int row = 0; row < 4; row++) {
			int width = up ? row : 3 - row;
			graphics.fill(x + 3 - width, y + row, x + 4 + width, y + row + 1, colour);
		}
	}

	public boolean click(double mouseX, double mouseY) {
		if (model == null || mouseY < top + HEAD || mouseY >= bottom || mouseX < left || mouseX >= right)
			return false;
		boolean selectedSide = mouseX >= middle;
		List<PackSelectionModel.Entry> entries = selectedSide ? selected() : available();
		int index = (int) ((mouseY - top - HEAD + (selectedSide ? scrollSelected : scrollAvailable)) / ENTRY);
		if (index < 0 || index >= entries.size())
			return true;
		PackSelectionModel.Entry entry = entries.get(index);
		if (selectedSide) {
			int x1 = right;
			double within = (mouseY - top - HEAD + scrollSelected) - index * ENTRY;
			if (mouseX >= x1 - 14) {
				if (within < ENTRY / 2.0 && entry.canMoveUp())
					entry.moveUp();
				else if (within >= ENTRY / 2.0 && entry.canMoveDown())
					entry.moveDown();
			} else if (entry.canUnselect())
				entry.unselect();
		} else if (entry.canSelect()) {
			if (entry.getCompatibility().isCompatible())
				entry.select();
			else
				// (as the game's screen: a pack made for another version is added only once the player says so)
				minecraft.setScreen(new ConfirmScreen(yes -> {
					minecraft.setScreen(screen);
					if (yes)
						entry.select();
				}, Component.translatable("pack.incompatible.confirm.title"), entry.getCompatibility().getConfirmation()));
		}
		clampScroll();
		return true;
	}

	public boolean scroll(double mouseX, double mouseY, double amount) {
		if (model == null || mouseX < left || mouseX >= right || mouseY < top || mouseY >= bottom)
			return false;
		if (mouseX >= middle)
			scrollSelected -= amount * 16;
		else
			scrollAvailable -= amount * 16;
		clampScroll();
		return true;
	}

	private void clampScroll() {
		int shown = bottom - top - HEAD;
		scrollAvailable = Math.max(0, Math.min(scrollAvailable, Math.max(0, available().size() * ENTRY - shown)));
		scrollSelected = Math.max(0, Math.min(scrollSelected, Math.max(0, selected().size() * ENTRY - shown)));
	}

	public void openFolder() {
		Util.getPlatform().openPath(folder);
	}

	/** A pack's icon, as the game's screen loads it (PackSelectionScreen.loadPackIcon), kept for the screen's life. */
	@SuppressWarnings("deprecation") // (the game names the icon's texture by its SHA-1 too)
	private ResourceLocation icon(Pack pack) {
		return icons.computeIfAbsent(pack.getId(), id -> {
			try (PackResources resources = pack.open()) {
				IoSupplier<InputStream> png = resources.getRootResource("pack.png");
				if (png == null)
					return UNKNOWN_ICON;
				ResourceLocation location = ResourceLocation.withDefaultNamespace(
					"pack/" + Util.sanitizeName(id, ResourceLocation::validPathChar) + "/" + Hashing.sha1().hashUnencodedChars(id) + "/icon");
				try (InputStream stream = png.get()) {
					minecraft.getTextureManager().register(location, new DynamicTexture(NativeImage.read(stream)));
				}
				return location;
			} catch (Exception e) {
				LOGGER.warn("Could not load the icon of pack {}", id, e);
				return UNKNOWN_ICON;
			}
		});
	}
}
