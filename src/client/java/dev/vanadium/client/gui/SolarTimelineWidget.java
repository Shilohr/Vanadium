package dev.vanadium.client.gui;

import dev.vanadium.space.simulation.ImpactEvent;
import dev.vanadium.space.simulation.SimulationPreview;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;

/** Forecast availability, live cursor and independently clickable event markers. */
final class SolarTimelineWidget extends AbstractWidget {
	private final DoubleConsumer seek;
	private final Consumer<ImpactEvent> eventSelection;
	private double time, horizon, available;
	private List<ImpactEvent> events = List.of();
	private final TreeMap<Integer, Integer> firstEventAtPixel = new TreeMap<>();
	private RectangleBatch markerBatch;
	private int markerX, markerY, markerWidth;
	SolarTimelineWidget(DoubleConsumer seek, Consumer<ImpactEvent> eventSelection) {
		super(0, 0, 100, 27, SolarEditorState.text("timeline.help"));
		this.seek = seek; this.eventSelection = eventSelection;
	}
	void state(double time, double horizon, SimulationPreview.Prediction prediction) {
		if (events != prediction.events() || this.horizon != horizon) markerBatch = null;
		this.time = time; this.horizon = horizon;
		available = prediction.horizon(); events = prediction.events();
		setMessage(SolarEditorState.text("timeline.narration", SolarEditorState.number(time), SolarEditorState.number(horizon), events.size()));
	}
	private int x(double ticks) { return getX() + 5 + (int) Math.round((width - 10) * ticks / Math.max(1, horizon)); }
	@Override protected void extractWidgetRenderState(GuiGraphicsExtractor g) {
		int mx = g.mouseX();
		int my = g.mouseY();
		var font = Minecraft.getInstance().font; int y = getY() + 13;
		g.fill(getX() + 5, y, getRight() - 5, y + 4, 0xff26374a);
		g.fill(getX() + 5, y, x(available), y + 4, 0xff44657b);
		g.fill(getX() + 5, y, x(time), y + 4, 0xff7dbacb);
		for (int i = 0; i <= 4; i++) {
			int x = x(horizon * i / 4);
			String label = SolarEditorState.text("days", SolarEditorState.number(horizon * i / 96000)).getString();
			int textX = Math.clamp(x - font.width(label) / 2, getX(), getRight() - font.width(label));
			g.text(font, label, textX, getY(), 0xffa9bfd2, false);
			g.fill(x, y - 2, x + 1, y + 5, 0xff6d879c);
		}
		markers().submit(g);
		int cursor = x(time);
		g.fill(cursor - 1, y - 3, cursor + 2, y + 7, isFocused() ? 0xffffe292 : 0xffeffaff);
		var hovered = nearest(mx);
		setTooltip(Tooltip.create(hovered != null && my >= y + 5
			? SolarEditorState.text("event.marker", SolarEditorState.number(hovered.ticks()), SolarEditorState.text("outcome." + hovered.outcome().name().toLowerCase(Locale.ROOT)))
			: SolarEditorState.text("timeline.help")));
	}
	RectangleBatch markers() {
		if (markerBatch != null && markerX == getX() && markerY == getY() && markerWidth == width) return markerBatch;
		markerX = getX();
		markerY = getY();
		markerWidth = width;
		markerBatch = new RectangleBatch();
		firstEventAtPixel.clear();
		for (int i = 0; i < events.size(); i++) {
			int x = x(events.get(i).ticks());
			// Coincident opaque markers look identical; the original hit test selected the earliest list entry.
			if (firstEventAtPixel.putIfAbsent(x, i) == null) markerBatch.fill(x - 2, markerY + 20, x + 3, markerY + 24, 0xffffaf70);
		}
		return markerBatch;
	}
	private ImpactEvent nearest(double mouseX) {
		markers();
		var left = firstEventAtPixel.floorEntry((int) Math.floor(mouseX));
		var right = firstEventAtPixel.ceilingEntry((int) Math.ceil(mouseX));
		double before = left == null ? Double.POSITIVE_INFINITY : mouseX - left.getKey();
		double after = right == null ? Double.POSITIVE_INFINITY : right.getKey() - mouseX;
		if (Math.min(before, after) >= 6) return null;
		if (before == after) return events.get(Math.min(left.getValue(), right.getValue()));
		return events.get(before < after ? left.getValue() : right.getValue());
	}
	private void scrub(double mouseX) { seek.accept(Math.clamp((mouseX - getX() - 5) / (width - 10), 0, 1) * horizon); }
	@Override public void onClick(MouseButtonEvent event, boolean doubleClick) {
		var impact = nearest(event.x());
		if (impact != null && event.y() >= getY() + 18) eventSelection.accept(impact);
		else scrub(event.x());
	}
	@Override protected void onDrag(MouseButtonEvent event, double dx, double dy) { scrub(event.x()); }
	@Override public boolean keyPressed(KeyEvent event) {
		switch (event.key()) {
			case InputConstants.KEY_LEFT -> seek.accept(time - horizon / 100);
			case InputConstants.KEY_RIGHT -> seek.accept(time + horizon / 100);
			case InputConstants.KEY_HOME -> seek.accept(0);
			case InputConstants.KEY_END -> seek.accept(available);
			default -> { return super.keyPressed(event); }
		}
		return true;
	}
	@Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }
}
