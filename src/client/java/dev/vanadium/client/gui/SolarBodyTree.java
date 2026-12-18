package dev.vanadium.client.gui;

import dev.vanadium.space.simulation.BodyDefinition;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** A single keyboard-focusable, wheel-scrollable hierarchy. */
final class SolarBodyTree extends AbstractWidget {
	private record Row(BodyDefinition body, int depth, boolean children) {}
	private final SolarEditorState editor;
	private final Consumer<String> selection;
	private final Set<String> collapsed = new HashSet<>();
	private String selected = "home";
	private int offset;
	private static final int ROW = 20;

	SolarBodyTree(SolarEditorState editor, Consumer<String> selection) {
		super(0, 0, 100, 100, SolarEditorState.text("tree.help"));
		this.editor = editor;
		this.selection = selection;
	}
	void select(String id) {
		selected = id;
		var b = editor.definition().body(id);
		while (!b.parent().isEmpty()) { collapsed.remove(b.parent()); b = editor.definition().body(b.parent()); }
		var rows = rows();
		for (int i = 0; i < rows.size(); i++) if (rows.get(i).body.id().equals(id)) {
			offset = Math.clamp(offset, Math.max(0, i - visibleRows() + 1), i); break;
		}
	}
	private int visibleRows() { return Math.max(1, height / ROW); }
	private List<Row> rows() {
		var rows = new ArrayList<Row>();
		for (var root : editor.definition().roots()) append(rows, root, 0);
		return rows;
	}
	private void append(List<Row> rows, BodyDefinition body, int depth) {
		var children = editor.definition().bodies().stream().filter(b -> b.parent().equals(body.id())).toList();
		rows.add(new Row(body, depth, !children.isEmpty()));
		if (!collapsed.contains(body.id())) for (var child : children) append(rows, child, depth + 1);
	}
	@Override protected void extractWidgetRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
		var rows = rows(); var font = Minecraft.getInstance().font;
		offset = Math.clamp(offset, 0, Math.max(0, rows.size() - visibleRows()));
		g.fill(getX(), getY(), getRight(), getBottom(), 0xff101927);
		g.enableScissor(getX(), getY(), getRight(), getBottom());
		Row hovered = null;
		for (int i = offset; i < Math.min(rows.size(), offset + visibleRows()); i++) {
			var row = rows.get(i); int y = getY() + (i - offset) * ROW;
			boolean active = row.body.id().equals(selected), hover = mx >= getX() && mx < getRight() && my >= y && my < y + ROW;
			if (active || hover) g.fill(getX(), y, getRight() - 4, y + ROW - 1, active ? 0xff294359 : 0xff1c2d40);
			if (active) g.fill(getX(), y, getX() + 2, y + ROW - 1, isFocused() ? 0xffffdf90 : 0xff87c9d6);
			int x = getX() + 5 + Math.min(row.depth, 6) * 8;
			if (row.children) g.text(font, collapsed.contains(row.body.id()) ? "›" : "−", x, y + 6, 0xff9fb8cc, false);
			String name = editor.value(row.body.id(), SolarEditorState.Field.NAME) + (editor.dirty(row.body.id()) ? " *" : "");
			int space = Math.max(8, getRight() - x - 19);
			if (font.width(name) > space) name = font.plainSubstrByWidth(name, Math.max(0, space - font.width("…"))) + "…";
			g.text(font, name, x + 10, y + 6, active ? 0xffffe6a2 : 0xffd5e2ef, false);
			if (hover) hovered = row;
		}
		if (rows.size() > visibleRows()) {
			int size = Math.max(8, height * visibleRows() / rows.size()), y = getY() + (height - size) * offset / (rows.size() - visibleRows());
			g.fill(getRight() - 3, y, getRight() - 1, y + size, 0xff63899f);
		}
		g.disableScissor();
		setTooltip(hovered == null ? null : Tooltip.create(SolarEditorState.text("tree.entry",
			editor.value(hovered.body.id(), SolarEditorState.Field.NAME), hovered.body.id()).copy()
			.append(hovered.body.id().equals("home") ? "\n" + SolarEditorState.text("starting_world").getString() : "")));
		setMessage(SolarEditorState.text("tree.narration", editor.value(selected, SolarEditorState.Field.NAME)));
	}
	@Override public void onClick(MouseButtonEvent event, boolean doubleClick) {
		var rows = rows(); int index = offset + (int) (event.y() - getY()) / ROW;
		if (index < 0 || index >= rows.size()) return;
		var row = rows.get(index);
		if (row.children && event.x() < getX() + 15 + Math.min(row.depth, 6) * 8) toggle(row.body.id());
		else { selected = row.body.id(); selection.accept(selected); }
	}
	private void toggle(String id) {
		if (!collapsed.remove(id)) {
			collapsed.add(id);
			// A collapsed branch owns the keyboard selection of its now-hidden descendants.
			var body = editor.definition().body(selected);
			while (!body.parent().isEmpty()) {
				if (body.parent().equals(id)) {
					selected = id;
					selection.accept(id);
					break;
				}
				body = editor.definition().body(body.parent());
			}
		}
		offset = Math.clamp(offset, 0, Math.max(0, rows().size() - visibleRows()));
	}
	@Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		offset = Math.clamp(offset - (int) Math.signum(vertical) * 2, 0, Math.max(0, rows().size() - visibleRows()));
		return true;
	}
	@Override public boolean keyPressed(KeyEvent event) {
		var rows = rows(); int index = 0;
		for (int i = 0; i < rows.size(); i++) if (rows.get(i).body.id().equals(selected)) index = i;
		switch (event.key()) {
			case InputConstants.KEY_UP, InputConstants.KEY_DOWN, InputConstants.KEY_HOME, InputConstants.KEY_END -> {
				index = switch (event.key()) {
					case InputConstants.KEY_HOME -> 0;
					case InputConstants.KEY_END -> rows.size() - 1;
					default -> Math.clamp(index + (event.key() == InputConstants.KEY_UP ? -1 : 1), 0, rows.size() - 1);
				};
				select(rows.get(index).body.id()); selection.accept(selected); return true;
			}
			case InputConstants.KEY_LEFT -> {
				if (rows.get(index).children && !collapsed.contains(selected)) toggle(selected);
				else if (!rows.get(index).body.parent().isEmpty()) { select(rows.get(index).body.parent()); selection.accept(selected); }
				return true;
			}
			case InputConstants.KEY_RIGHT -> {
				if (collapsed.remove(selected)) return true;
				if (rows.get(index).children && index + 1 < rows.size()) { select(rows.get(index + 1).body.id()); selection.accept(selected); }
				return true;
			}
			default -> { return super.keyPressed(event); }
		}
	}
	@Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
}
