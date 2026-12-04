package com.comedymonkey.aetheris.integration.menus.kit;

import java.util.function.Consumer;

import org.lwjgl.glfw.GLFW;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarratedElementType;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The kit's checkbox: the twelve-pixel box of the settings screen ({@link MenuDraw#checkbox}), a widget of its own so it
 * takes clicks, Enter and Space, and the keyboard's focus, and the narrator reads its name and whether it is on. Its name
 * is drawn by the row it sits in, not by the box.
 */
public class MenuCheckbox extends AbstractWidget {
	private final Consumer<Boolean> onChange;
	private boolean on;

	public MenuCheckbox(int x, int y, Component label, boolean on, Consumer<Boolean> onChange) {
		super(x, y, 12, 12, label);
		this.on = on;
		this.onChange = onChange;
	}

	public boolean on() {
		return on;
	}

	/** Shows a state without saying so to the row (the state was changed elsewhere). */
	public void show(boolean on) {
		this.on = on;
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		MenuDraw.checkbox(graphics, getX(), getY(), on, !active, isHovered() || isFocused());
	}

	@Override
	public void onClick(double mouseX, double mouseY) {
		toggle();
	}

	private void toggle() {
		on = !on;
		onChange.accept(on);
	}

	@Override
	public boolean keyPressed(int key, int scanCode, int modifiers) {
		if (!active || !visible)
			return false;
		if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER || key == GLFW.GLFW_KEY_SPACE) {
			playDownSound(net.minecraft.client.Minecraft.getInstance().getSoundManager());
			toggle();
			return true;
		}
		return false;
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		output.add(NarratedElementType.TITLE, CommonComponents.optionNameValue(getMessage(), CommonComponents.optionStatus(on)));
		if (active)
			output.add(NarratedElementType.USAGE, Component.translatable("narration.checkbox.usage.focused"));
	}
}
