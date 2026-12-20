package dev.vanadium.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;

import java.util.function.Consumer;

/** An icon over the cube preview that switches one of its views on and off. A switched off icon is gray. */
final class IconToggle extends AbstractButton {
	private static final int SIZE = 20;
	private Identifier icon;
	private final Consumer<Boolean> onChange;
	private boolean on;

	IconToggle(Identifier icon, String key, boolean on, Consumer<Boolean> onChange) {
		super(0, 0, SIZE, SIZE, Component.translatable(key));
		this.icon = icon;
		this.on = on;
		this.onChange = onChange;
		this.setTooltip(Tooltip.create(Component.translatable(key)));
	}

	void setIcon(Identifier icon) {
		this.icon = icon;
	}

	boolean on() {
		return this.on;
	}

	void showLabel(boolean show) {
		setWidth(show ? SIZE + Minecraft.getInstance().font.width(getMessage()) + 7 : SIZE);
	}

	@Override
	public void onPress(InputWithModifiers event) {
		this.on = !this.on;
		this.onChange.accept(this.on);
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
		int x = this.getX();
		int y = this.getY();
		boolean hover = isHoveredOrFocused();
		graphics.fill(x, y, getRight(), getBottom(), hover ? 0xff274058 : 0xff18283b);
		if (on) graphics.fill(x, getBottom() - 1, getRight(), getBottom(), 0xff75ddda);
		if (hover) graphics.outline(x, y, width, height, 0xffbbe5f4);
		int tint = this.on ? 0xFFFFFFFF : hover ? 0xFFDDDDDD : 0xFFAAAAAA;
		graphics.blit(RenderPipelines.GUI_TEXTURED, this.icon, x + 2, y + 2, 0.0F, 0.0F, 16, 16, 16, 16, tint);
		if (width > SIZE) graphics.text(Minecraft.getInstance().font, getMessage(), x + SIZE + 2, y + 6,
			on ? 0xffc5fffa : 0xffc0d4e5, false);
	}

	@Override
	protected MutableComponent createNarrationMessage() {
		return super.createNarrationMessage().append(": ").append(CommonComponents.optionStatus(on));
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {
		this.defaultButtonNarrationText(output);
	}
}
