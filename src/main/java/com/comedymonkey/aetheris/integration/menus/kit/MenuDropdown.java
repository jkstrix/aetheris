package com.comedymonkey.aetheris.integration.menus.kit;

import static com.comedymonkey.aetheris.integration.menus.kit.MenuTheme.*;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The kit's dropdown: the choice made, with a chevron; a click (or Enter, or Space) opens the list of choices over
 * whatever is under it, and a click on one chooses it. Up and Down change the choice without opening the list, as the
 * game's own cycling buttons change theirs, and the narrator reads the name and the choice.
 * <p>
 * The list is drawn above everything else on the screen, so the screen draws it last and asks it first about clicks
 * and Escape: {@link #renderList}, {@link #listClicked}, {@link #close}.
 */
public class MenuDropdown<T> extends AbstractWidget {
	private static final int ITEM = 14;

	private final List<T> choices;
	private final Function<T, Component> name;
	private final Consumer<T> onChoose;
	private T value;
	private boolean open;

	public MenuDropdown(int x, int y, int width, int height, Component label, List<T> choices, Function<T, Component> name, T value, Consumer<T> onChoose) {
		super(x, y, width, height, label);
		this.choices = List.copyOf(choices);
		this.name = name;
		this.value = value;
		this.onChoose = onChoose;
	}

	public T value() {
		return value;
	}

	public boolean isOpen() {
		return open;
	}

	public void close() {
		open = false;
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		Font font = Minecraft.getInstance().font;
		MenuDraw.buttonFace(graphics, getX(), getY(), width, height, active, isHovered() || open, isFocused());
		Component shown = MenuDraw.ellipsis(font, name.apply(value), width - 22);
		graphics.drawString(font, shown, getX() + 6, getY() + (height - 8) / 2, active ? TEXT : DIM, false);
		MenuDraw.chevron(graphics, getX() + width - 13, getY() + (height - 4) / 2, active ? SUBTLE : DIM);
	}

	/** Where the list opens: under the dropdown, or over it when there is no room below. */
	private int listTop(int screenHeight) {
		int listHeight = choices.size() * ITEM + 4;
		return getY() + height + listHeight <= screenHeight ? getY() + height : getY() - listHeight;
	}

	/** The open list, drawn over the screen; nothing while it is closed. */
	public void renderList(GuiGraphics graphics, int mouseX, int mouseY, int screenHeight) {
		if (!open)
			return;
		Font font = Minecraft.getInstance().font;
		int top = listTop(screenHeight), listHeight = choices.size() * ITEM + 4;
		graphics.pose().pushPose();
		graphics.pose().translate(0, 0, 400);
		graphics.fill(getX() - 1, top - 1, getX() + width + 1, top + listHeight + 1, CONTROL_HOVER);
		graphics.fill(getX(), top, getX() + width, top + listHeight, POPUP);
		for (int i = 0; i < choices.size(); i++) {
			int y = top + 2 + i * ITEM;
			if (mouseX >= getX() && mouseX < getX() + width && mouseY >= y && mouseY < y + ITEM)
				graphics.fill(getX() + 1, y, getX() + width - 1, y + ITEM, POPUP_HOVER);
			T choice = choices.get(i);
			graphics.drawString(font, MenuDraw.ellipsis(font, name.apply(choice), width - 12), getX() + 6, y + 3, choice.equals(value) ? ACCENT : TEXT, false);
		}
		graphics.pose().popPose();
	}

	/**
	 * A click while the list is open: on a choice it chooses it; anywhere else it closes the list. Either way the click is
	 * the list's, so nothing under it is pressed. False while the list is closed.
	 */
	public boolean listClicked(double mouseX, double mouseY, int screenHeight) {
		if (!open)
			return false;
		open = false;
		int top = listTop(screenHeight);
		if (mouseX >= getX() && mouseX < getX() + width && mouseY >= top + 2) {
			int index = (int) ((mouseY - top - 2) / ITEM);
			if (index >= 0 && index < choices.size())
				choose(choices.get(index));
		}
		return true;
	}

	private void choose(T choice) {
		if (!choice.equals(value)) {
			value = choice;
			onChoose.accept(choice);
		}
	}

	@Override
	public void onClick(double mouseX, double mouseY) {
		open = !open;
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (!active || !visible)
			return false;
		if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE) {
			open = !open;
			return true;
		}
		if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
			int index = Math.floorMod(choices.indexOf(value) + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1), choices.size());
			choose(choices.get(index));
			return true;
		}
		if (key == GLFW.GLFW_KEY_ESCAPE && open) {
			open = false;
			return true;
		}
		return false;
	}

	@Override
	public void setFocused(boolean focused) {
		super.setFocused(focused);
		if (!focused)
			open = false;
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, CommonComponents.optionNameValue(getMessage(), name.apply(value)));
		if (active)
			output.add(NarratedElementType.USAGE, Component.translatable("aetheris.menus.dropdown.usage"));
	}
}
