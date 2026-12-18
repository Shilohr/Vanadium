package dev.vanadium.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Navigation stays distinct from actions. The underline also marks selection without relying on color. */
final class EditorTab extends Button {
	private final boolean selected;

	EditorTab(int x, int y, int width, Component label, boolean selected, Runnable select, Component help) {
		super(x, y, width, 18, label, button -> select.run(), DEFAULT_NARRATION);
		this.selected = selected;
		setTooltip(Tooltip.create(label.copy().append("\n").append(help)));
		setTooltipDelay(java.time.Duration.ofMillis(650));
	}

	@Override protected void extractContents(GuiGraphicsExtractor g, int mx, int my, float partial) {
		var font = Minecraft.getInstance().font;
		boolean hover = isHoveredOrFocused();
		g.fill(getX(), getY(), getRight(), getBottom(), selected ? 0xff25475b : hover ? 0xff24394e : 0xff18283b);
		if (selected) g.fill(getX(), getBottom() - 2, getRight(), getBottom(), 0xff75ddda);
		if (hover) g.outline(getX(), getY(), width, height, isFocused() ? 0xffffdf90 : 0xff87bbcd);
		String label = getMessage().getString();
		if (font.width(label) > width - 4) label = font.plainSubstrByWidth(label, width - 4 - font.width("…")) + "…";
		g.text(font, label, getX() + (width - font.width(label)) / 2, getY() + 5,
			selected ? 0xffc5fffa : hover ? 0xffffffff : 0xffc0d4e5, false);
	}

	@Override protected MutableComponent createNarrationMessage() {
		return selected ? Component.translatable("narrator.select", getMessage()) : super.createNarrationMessage();
	}
}
