package dev.vanadium.client.gui;

import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.ImpactEvent;
import dev.vanadium.space.simulation.SimulationPreview;
import dev.vanadium.space.simulation.SolarSimulation;
import dev.vanadium.space.simulation.SystemDefinition;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static dev.vanadium.client.gui.SolarEditorState.text;

/** Creation-time initial conditions and a separate, rewindable shared-physics forecast. */
public class SolarSystemScreen extends Screen {
	protected enum Panel { BODIES, EDIT, EVENTS, WORLD }
	protected static final int GAP = 6, TOP = 49, ROW = 35;
	private final Screen parent;
	private final Consumer<SystemDefinition> done;
	private final SimulationPreview preview = new SimulationPreview();
	protected final SolarEditorState editor;
	protected final SolarOverviewWidget overview;
	private final SolarBodyTree tree;
	private final SolarTimelineWidget timeline;
	private final Map<SolarEditorState.Field, EditBox> fields = new EnumMap<>(SolarEditorState.Field.class);
	private final Map<SolarEditorState.Field, FieldSlider> sliders = new EnumMap<>(SolarEditorState.Field.class);
	private final Map<SolarEditorState.Field, Component> fieldErrors = new EnumMap<>(SolarEditorState.Field.class);
	private SolarSimulation shown;
	private SolarSimulation terrainShown;
	private SystemDefinition terrainDefinition;
	private SimulationPreview.Prediction lastForecast;
	protected String selected = "home";
	protected int page, fieldOffset, fieldRows, panelX, panelWidth, mainBottom, fieldTop, fieldCount;
	protected boolean wide, treeOpen = true, panelOpen = true;
	private boolean playing, closed, childOpen;
	protected Panel panel = Panel.EDIT;
	private double time, horizon = 24000, speed = 100;
	private Button play, undo, redo, apply, reset, nextImpact, previousImpact;
	private ImpactEvent selectedEvent;
	private Component notice = Component.empty();
	private int noticeTicks;
	private int eventOffset;

	public SolarSystemScreen(Screen parent, SystemDefinition definition, Consumer<SystemDefinition> done) {
		this(parent, definition, done, text("title"));
	}

	protected SolarSystemScreen(Screen parent, SystemDefinition definition, Consumer<SystemDefinition> done, Component title) {
		super(title);
		this.parent = parent;
		this.done = done;
		editor = new SolarEditorState(definition);
		overview = new SolarOverviewWidget(this::select);
		tree = new SolarBodyTree(editor, this::select);
		timeline = new SolarTimelineWidget(this::seek, this::showEvent);
		shown = new SolarSimulation(definition);
		preview.predict(definition, horizon);
	}

	@Override protected void init() {
		fields.clear(); sliders.clear(); fieldErrors.clear();
		apply = reset = null;
		play = previousImpact = nextImpact = null;
		wide = width >= 800;
		mainBottom = height - (terrainView() ? 44 : 96);
		panelWidth = wide ? Math.clamp(width / 4, 224, 270) : Math.clamp(width / 2 - 12, 174, 224);
		panelX = width - panelWidth - GAP;
		int treeWidth = wide && treeOpen ? 150 : 0;
		int previewX = treeWidth == 0 ? GAP : treeWidth + GAP * 2;
		int previewRight = panelOpen ? panelX - GAP : width - GAP;
		int controls = overview.view() == SolarOverviewWidget.View.SYSTEM ? 44 : 24;
		overview.setRectangle(previewRight - previewX, Math.max(20, mainBottom - TOP - controls), previewX, TOP);
		if (!buildTerrainPreview(previewX, TOP, previewRight - previewX, mainBottom - TOP - controls)) addRenderableWidget(overview);
		undo = button(width - 116, 5, 53, text("undo"), () -> history(false), "undo.help");
		redo = button(width - 59, 5, 53, text("redo"), () -> history(true), "redo.help");
		buildNavigation(previewX, previewRight, treeWidth);
		buildViewControls(previewX, previewRight);
		if (wide && treeOpen) buildTree(GAP, treeWidth);
		if (panelOpen) {
			if (panel == Panel.BODIES && !wide) buildTree(panelX, panelWidth);
			else if (panel == Panel.EVENTS) buildEvents();
			else if (panel == Panel.WORLD) buildWorld();
			else buildProperties();
		}
		if (!terrainView()) buildPlayback();
		button(GAP, height - 24, 72, text("apply_all"), this::apply, "apply.help");
		if (hasWorld()) reset = button(82, height - 24, 80, text("reset_fields"), () -> {
			editor.reset(selected); inform(text("reset_done")); rebuild();
		}, "reset.help");
		button(width - 154, height - 24, 72, CommonComponents.GUI_CANCEL, this::onClose, "cancel.help");
		button(width - 78, height - 24, 72, CommonComponents.GUI_DONE, () -> {
			if (apply()) { complete(editor.definition()); onClose(); }
		}, "done.help");
		tree.select(selected);
		updateShown();
		updateButtons();
	}

	protected boolean hasWorld() { return false; }
	protected boolean terrainView() { return overview.view() == SolarOverviewWidget.View.TERRAIN; }
	protected boolean buildTerrainPreview(int x, int y, int width, int height) { return false; }
	protected void buildWorld() {}
	protected void drawWorld(GuiGraphicsExtractor graphics) {}
	protected Component terrainStatus() { return text("terrain.ready"); }
	protected boolean buildExtraProperties() { return false; }
	protected void drawExtraProperties(GuiGraphicsExtractor graphics) {}
	protected boolean scrollProperties() { return true; }
	protected void beforeAction() {}
	protected void configurationChanged() {}
	protected void complete(SystemDefinition definition) { done.accept(definition); }
	protected int[] pages() { return new int[] {0, 1, 2}; }
	protected void openChild(Screen screen) { beforeAction(); childOpen = true; minecraft.gui.setScreen(screen); }
	@Override public void added() { childOpen = false; }

	private void buildNavigation(int previewX, int previewRight, int treeWidth) {
		if (wide) {
			button(GAP, 27, treeOpen ? treeWidth : 64, text("bodies"), () -> { treeOpen = !treeOpen; rebuild(); }, "bodies.help");
			int x = panelOpen ? panelX : width - 130;
			int w = panelOpen ? panelWidth : 124;
			var panels = hasWorld() ? List.of(Panel.EDIT, Panel.EVENTS, Panel.WORLD) : List.of(Panel.EDIT, Panel.EVENTS);
			w /= panels.size();
			for (int i = 0; i < panels.size(); i++) {
				var target = panels.get(i);
				tab(x + i * w, 27, w - 2, text(target.name().toLowerCase(Locale.ROOT)), panelOpen && panel == target, () -> toggle(target));
			}
		} else {
			// The sidebar has full-width navigation even when hidden; preview controls move to its own toolbar.
			var panels = hasWorld() ? Panel.values() : new Panel[] {Panel.BODIES, Panel.EDIT, Panel.EVENTS};
			int x = panelX, w = panelWidth / panels.length;
			for (var value : panels) {
				tab(x + value.ordinal() * w, 27, w - 2, text(value.name().toLowerCase(Locale.ROOT)),
					panelOpen && panel == value, () -> toggle(value));
			}
		}
		int available = (wide && !panelOpen ? width - 136 : previewRight) - previewX;
		if (wide && !treeOpen) { previewX += 68; available -= 68; }
		if (!wide && !panelOpen) available = panelX - GAP - previewX;
		var views = hasWorld() ? SolarOverviewWidget.View.values()
			: new SolarOverviewWidget.View[] {SolarOverviewWidget.View.SYSTEM, SolarOverviewWidget.View.BODY, SolarOverviewWidget.View.SKY};
		if (available < views.length * 62) {
			button(previewX, 27, available - 2, text("view.select", text("view." + overview.view().name().toLowerCase(Locale.ROOT))), () -> {
				int index = java.util.Arrays.asList(views).indexOf(overview.view());
				setView(views[(index + 1) % views.length]);
			}, "view.help");
		} else for (int i = 0; i < views.length; i++) {
			var view = views[i]; int w = available / views.length;
			tab(previewX + i * w, 27, w - 2, text("view." + view.name().toLowerCase(Locale.ROOT)), overview.view() == view, () -> setView(view));
		}
	}
	protected void setView(SolarOverviewWidget.View view) {
		beforeAction(); overview.view(view); rebuild();
	}
	protected void toggle(Panel target) {
		beforeAction();
		if (panelOpen && panel == target) panelOpen = false;
		else { panel = target; panelOpen = true; }
		rebuild();
	}
	private void buildViewControls(int x, int right) {
		int w = (right - x - 4) / 2, y = mainBottom - 20;
		if (terrainView() && buildTerrainControls(x, y, right - x)) return;
		if (overview.view() == SolarOverviewWidget.View.SYSTEM) {
			button(x, y - 20, w, text("grid", text(overview.grid() ? "on" : "off")), () -> { overview.toggleGrid(); rebuild(); }, "grid.help");
			button(x + w + 4, y - 20, w, text("top_view"), overview::topView, "top_view.help");
		}
		if (overview.view() == SolarOverviewWidget.View.SKY) {
			button(x, y, w, text("face", text("face." + overview.face())), () -> { overview.nextFace(); rebuild(); }, "face.help");
			button(x + w + 4, y, w, text("site", text("site." + overview.site())), () -> { overview.nextSite(); rebuild(); }, "site.help");
		} else {
			button(x, y, w, text("focus"), overview::focusSelected, "focus.help");
			button(x + w + 4, y, w, text("fit"), overview::fitSystem, "fit.help");
		}
	}
	protected boolean buildTerrainControls(int x, int y, int width) { return false; }

	protected Button button(int x, int y, int width, Component label, Runnable action, String help) {
		var button = addRenderableWidget(Button.builder(label, b -> action.run()).bounds(x, y, Math.max(16, width), 18)
			.tooltip(Tooltip.create(text(help))).build());
		button.setTooltipDelay(java.time.Duration.ofMillis(650));
		return button;
	}
	protected void tab(int x, int y, int width, Component label, boolean selected, Runnable action) {
		var b = button(x, y, width, label, action, "tab.help");
		if (selected) b.setMessage(label.copy().withStyle(net.minecraft.ChatFormatting.YELLOW));
	}
	protected void rebuild() {
		var focus = getFocused();
		SolarEditorState.Field focusedField = fields.entrySet().stream().filter(e -> e.getValue() == focus).map(Map.Entry::getKey).findFirst().orElse(null);
		int cursor = focusedField == null ? 0 : fields.get(focusedField).getCursorPosition();
		clearWidgets(); init();
		if (focus == tree && tree.visible && children().contains(tree)) setFocused(tree);
		else if (focus == overview && children().contains(overview)) setFocused(overview);
		else if (focus == timeline && children().contains(timeline)) setFocused(timeline);
		else if (focusedField != null && fields.containsKey(focusedField)) {
			var box = fields.get(focusedField); setFocused(box); box.setCursorPosition(Math.min(cursor, box.getValue().length()));
		}
	}
	protected void select(String id) {
		// A forecast may contain remnants that have no editable initial conditions.
		if (editor.definition().bodies().stream().noneMatch(b -> b.id().equals(id))) {
			inform(text("remnant.help")); return;
		}
		beforeAction();
		selected = id; notice = Component.empty(); tree.select(id);
		if (java.util.Arrays.stream(pages()).noneMatch(p -> p == page)) { page = 0; fieldOffset = 0; }
		rebuild();
	}
	private void buildTree(int x, int width) {
		tree.setRectangle(width, Math.max(20, mainBottom - TOP - 44), x, TOP);
		addRenderableWidget(tree);
		boolean room = editor.definition().bodies().size() < SystemDefinition.MAX_INITIAL_BODIES;
		button(x, mainBottom - 40, width / 2 - 2, text("add_planet"), () -> add(false), "add_planet.help").active = room;
		button(x + width / 2 + 2, mainBottom - 40, width / 2 - 2, text("add_moon"), () -> add(true), "add_moon.help").active = room
			&& editor.definition().body(selected).kind() != BodyDefinition.Kind.STAR;
		button(x, mainBottom - 20, width, text("remove"), () -> {
			if (change(system -> system.remove(selected))) { selected = "home"; rebuild(); }
		}, "remove.help").active = !selected.equals("home") && editor.definition().body(selected).kind() != BodyDefinition.Kind.STAR;
	}
	private void add(boolean moon) {
		if (change(system -> system.add(moon ? selected : system.star().id(), moon))) {
			selected = editor.definition().bodies().getLast().id();
			panel = Panel.EDIT; panelOpen = true; fieldOffset = 0; page = 0;
			rebuild();
		}
	}

	private List<SolarEditorState.Field> pageFields() {
		return java.util.Arrays.stream(SolarEditorState.Field.values()).filter(f -> f.page == page).toList();
	}
	private void buildProperties() {
		if (hasWorld()) {
			button(panelX, TOP, 20, Component.literal("‹"), () -> stepPage(-1), "section.previous");
			button(panelX + 22, TOP, panelWidth - 44, text("page." + page), () -> stepPage(1), "section.help");
			button(panelX + panelWidth - 20, TOP, 20, Component.literal("›"), () -> stepPage(1), "section.next");
		} else {
			int w = panelWidth / 3;
			for (int i = 0; i < 3; i++) {
				int tab = i;
				tab(panelX + i * w, TOP, w - 2, text("page." + i), page == i, () -> { page = tab; fieldOffset = 0; rebuild(); });
			}
		}
		fieldTop = TOP + 34;
		fieldRows = Math.max(1, (mainBottom - 22 - fieldTop) / ROW);
		if (page < 3) fieldCount = pageFields().size() + 1; // The final scroll row contains the page's tools.
		fieldOffset = Math.clamp(fieldOffset, 0, Math.max(0, fieldCount - fieldRows));
		if (scrollProperties()) {
			button(panelX + panelWidth - 36, TOP + 19, 16, Component.literal("↑"), () -> scrollFields(-1), "fields.up").setHeight(12);
			button(panelX + panelWidth - 18, TOP + 19, 16, Component.literal("↓"), () -> scrollFields(1), "fields.down").setHeight(12);
		}
		if (buildExtraProperties()) return;
		var pageFields = pageFields();
		for (int index = fieldOffset; index < Math.min(fieldCount, fieldOffset + fieldRows); index++) {
			int y = fieldTop + (index - fieldOffset) * ROW;
			if (index == pageFields.size()) { propertyTools(y + 10); continue; }
			var field = pageFields.get(index);
			int sliderWidth = switch (field) { case TILT, LONGITUDE, PHASE, ROUNDING -> panelWidth >= 210 ? 60 : 44; default -> 0; };
			var box = addRenderableWidget(new EditBox(font, panelX + 4, y + 11, panelWidth - 8 - (sliderWidth == 0 ? 0 : sliderWidth + 4), 18,
				field.label(selected.equals("home"))));
			box.setMaxLength(field == SolarEditorState.Field.NAME ? 80 : 64);
			box.setValue(editor.value(selected, field));
			box.moveCursorToStart(false);
			box.setTooltipDelay(java.time.Duration.ofMillis(650));
			box.setTooltip(Tooltip.create(fieldHelp(field)));
			box.setResponder(value -> {
				editor.edit(selected, field, value); fieldErrors.remove(field); box.setTextColor(0xffe0e0e0);
				box.setTooltip(Tooltip.create(fieldHelp(field)));
				if (sliders.containsKey(field)) sliders.get(field).sync(value);
				if (field == SolarEditorState.Field.SIZE && sliders.containsKey(SolarEditorState.Field.ROUNDING)) {
					sliders.get(SolarEditorState.Field.ROUNDING).sync(editor.value(selected, SolarEditorState.Field.ROUNDING));
					if (!fieldErrors.containsKey(SolarEditorState.Field.ROUNDING))
						fields.get(SolarEditorState.Field.ROUNDING).setTooltip(Tooltip.create(fieldHelp(SolarEditorState.Field.ROUNDING)));
				}
				notice = Component.empty(); updateButtons();
			});
			fields.put(field, box);
			if (sliderWidth > 0) {
				double min = field == SolarEditorState.Field.LONGITUDE ? -180 : field == SolarEditorState.Field.ROUNDING && selected.equals("home") ? 2 : 0;
				double max = switch (field) {
					case TILT, LONGITUDE -> 180; case PHASE -> 360;
					default -> editor.roundingMaximum(selected);
				};
				var slider = addRenderableWidget(new FieldSlider(panelX + panelWidth - sliderWidth - 4, y + 11, sliderWidth, field, min, max, box));
				sliders.put(field, slider);
			}
		}
		if (!hasWorld()) {
			apply = button(panelX, mainBottom - 20, panelWidth / 2 - 2, text("apply_all"), this::apply, "apply.help");
			reset = button(panelX + panelWidth / 2 + 2, mainBottom - 20, panelWidth / 2 - 2, text("reset_fields"), () -> {
				editor.reset(selected); inform(text("reset_done")); rebuild();
			}, "reset.help");
		}
		showErrors();
	}
	protected void stepPage(int direction) {
		beforeAction();
		int[] pages = pages(); int index = 0;
		for (int i = 0; i < pages.length; i++) if (pages[i] == page) index = i;
		page = pages[Math.floorMod(index + direction, pages.length)]; fieldOffset = 0; rebuild();
	}
	private Component fieldHelp(SolarEditorState.Field field) {
		if (field == SolarEditorState.Field.SIZE) return text(selected.equals("home") ? "field.diameter.help"
			: editor.definition().body(selected).kind() == BodyDefinition.Kind.STAR ? "field.star_size.help" : "field.size.help");
		if (field == SolarEditorState.Field.ROUNDING && selected.equals("home"))
			return text("field.home_rounding.help", SolarEditorState.number(editor.roundingMaximum(selected)));
		return text("field." + field.key() + ".help");
	}
	private void propertyTools(int y) {
		var b = editor.definition().body(selected);
		if (page == 0) {
			var material = button(panelX + 4, y, panelWidth - 8, text("material", text("material." + b.material().name().toLowerCase(Locale.ROOT))), () -> {
				if (change(system -> {
					var body = system.body(selected);
					var values = BodyDefinition.Material.values();
					var next = values[(body.material().ordinal() + 1) % (values.length - 1)];
					return system.replace(body.withProperties(body.name(), body.radius(), body.rounding(), body.surfaceGravity(), next));
				})) rebuild();
			}, "material.help");
			material.active = b.kind() != BodyDefinition.Kind.STAR;
		} else if (page == 1) {
			var circular = button(panelX + 4, y, panelWidth - 8, text("circular"), () -> {
				if (change(system -> SolarEditorState.circular(system, selected))) rebuild();
			}, "circular.help");
			circular.active = !b.parent().isEmpty();
		} else {
			button(panelX + 4, y, panelWidth / 2 - 6, text("reverse"), () -> {
				if (change(system -> {
					var body = system.body(selected);
					return system.replace(body.withMotion(body.position(), body.velocity(), body.spin().reverse(), body.orientation()));
				})) rebuild();
			}, "reverse.help");
			var lock = button(panelX + panelWidth / 2 + 2, y, panelWidth / 2 - 6, text("tidal_lock"), () -> {
				if (change(system -> SolarEditorState.tidalLock(system, selected))) rebuild();
			}, "tidal_lock.help");
			lock.active = !b.parent().isEmpty();
		}
	}
	private void scrollFields(int delta) {
		int next = Math.clamp(fieldOffset + delta, 0, Math.max(0, fieldCount - fieldRows));
		if (next != fieldOffset) { fieldOffset = next; rebuild(); }
	}
	private final class FieldSlider extends AbstractSliderButton {
		private final double min;
		private double max;
		private final EditBox box;
		private final SolarEditorState.Field field;
		FieldSlider(int x, int y, int width, SolarEditorState.Field field, double min, double max, EditBox box) {
			super(x, y, width, 18, Component.empty(), 0);
			this.field = field; this.min = min; this.max = max; this.box = box;
			setTooltip(Tooltip.create(text("slider.help", field.label(selected.equals("home")))));
			sync(box.getValue());
		}
		void sync(String text) {
			if (field == SolarEditorState.Field.ROUNDING) max = editor.roundingMaximum(selected);
			try {
				double number = Double.parseDouble(text);
				if (Double.isFinite(number)) value = Math.clamp((number - min) / (max - min), 0, 1);
			}
			catch (NumberFormatException ignored) {}
			updateMessage();
		}
		@Override protected void updateMessage() { setMessage(Component.literal("↔")); }
		@Override protected net.minecraft.network.chat.MutableComponent createNarrationMessage() { return text("slider.help", field.label(selected.equals("home"))).copy(); }
		@Override protected void applyValue() {
			double precision = field == SolarEditorState.Field.ROUNDING && selected.equals("home") ? 1 : 10;
			box.setValue(SolarEditorState.number(Math.round((min + value * (max - min)) * precision) / precision));
		}
	}

	protected boolean apply() {
		var previous = editor.definition();
		boolean failed = preview.failure() != null;
		boolean changed = change(UnaryOperator.identity());
		if (changed) { inform(text(!previous.equals(editor.definition()) || failed ? "applied" : "validated")); rebuild(); }
		return changed;
	}
	protected boolean change(UnaryOperator<SystemDefinition> action) {
		beforeAction();
		var before = editor.definition();
		if (!editor.change(action)) {
			var problem = editor.problems().getFirst();
			notice = problem.message(); noticeTicks = 0;
			if (!problem.body().isEmpty()) {
				selected = problem.body(); panel = Panel.EDIT; panelOpen = true;
				if (problem.field() != null) {
					page = problem.field().page;
					fieldOffset = pageFields().indexOf(problem.field());
				}
			}
			rebuild();
			if (problem.field() != null && fields.containsKey(problem.field())) setFocused(fields.get(problem.field()));
			return false;
		}
		if (!before.equals(editor.definition()) || preview.failure() != null) resetPrediction();
		configurationChanged();
		// Selection can be removed by an action or by Undo.
		if (editor.definition().bodies().stream().noneMatch(b -> b.id().equals(selected))) selected = "home";
		return true;
	}
	private void showErrors() {
		fieldErrors.clear();
		for (var problem : editor.problems()) {
			if (!problem.body().equals(selected) || problem.field() == null) continue;
			fieldErrors.put(problem.field(), problem.message());
			var box = fields.get(problem.field());
			if (box != null) {
				box.setTextColor(0xffff958a);
				box.setTooltip(Tooltip.create(problem.field().label(selected.equals("home")).copy().append(": ").append(problem.message())));
			}
		}
	}
	private void history(boolean forward) {
		beforeAction();
		var before = editor.definition();
		if (forward) editor.redo(); else editor.undo();
		if (!before.equals(editor.definition())) resetPrediction();
		configurationChanged();
		if (editor.definition().bodies().stream().noneMatch(b -> b.id().equals(selected))) selected = "home";
		inform(text(forward ? "redone" : "undone")); rebuild();
	}
	protected void inform(Component message) { notice = message; noticeTicks = 80; }
	protected void resetPrediction() {
		time = 0; playing = false; selectedEvent = null;
		preview.predict(editor.definition(), horizon);
	}

	private void buildPlayback() {
		int y = mainBottom + 4, available = width - GAP * 2;
		int[] weights = {18, 13, 13, 9, 9, 20, 18};
		int x = GAP;
		for (int i = 0; i < weights.length; i++) {
			int w = (available - 24) * weights[i] / 100;
			switch (i) {
				case 0 -> play = button(x, y, w, text(playing ? "pause" : "play"), () -> {
					if (time >= horizon) seek(0);
					playing = !playing; updateButtons();
				}, "play.help");
				case 1 -> button(x, y, w, Component.literal("×" + (int) speed), () -> {
					speed = speed == 1 ? 20 : speed == 20 ? 100 : speed == 100 ? 1000 : 1; rebuild();
				}, "speed.help");
				case 2 -> button(x, y, w, text("start"), () -> seek(0), "start.help");
				case 3 -> previousImpact = button(x, y, w, Component.literal("‹!"), () -> stepEvent(-1), "event.previous");
				case 4 -> nextImpact = button(x, y, w, Component.literal("!›"), () -> stepEvent(1), "event.next");
				case 5 -> button(x, y, w, text("days", (int) (horizon / 24000)), () -> {
					horizon = horizon == 24000 ? 240000 : horizon == 240000 ? 2400000 : 24000;
					resetPrediction(); rebuild();
				}, "horizon.help");
				case 6 -> button(x, y, w, text("events"), () -> { panel = Panel.EVENTS; panelOpen = true; rebuild(); }, "events.help");
				default -> {}
			}
			x += w + 4;
		}
		timeline.setRectangle(width - GAP * 2, 27, GAP, mainBottom + 26);
		addRenderableWidget(timeline);
	}
	private void seek(double value) {
		selectedEvent = null;
		setTime(value);
	}
	private void setTime(double value) {
		playing = false; time = Math.clamp(value, 0, Math.min(horizon, preview.prediction().horizon()));
		updateShown(); updateButtons();
	}
	private void showEvent(ImpactEvent event) {
		if (terrainView()) overview.view(SolarOverviewWidget.View.SYSTEM);
		selectedEvent = event;
		panel = Panel.EVENTS; panelOpen = true; rebuild();
		// Terrain has no playback controls. Build the destination layout before seek refreshes them.
		setTime(event.ticks());
	}
	private int adjacentEvent(int direction) {
		var forecast = preview.prediction();
		if (selectedEvent != null && selectedEvent.ticks() == time)
			return Math.toIntExact(selectedEvent.sequence() - 1) + direction;
		if (direction < 0) return forecast.eventCount(time, false) - 1;
		return forecast.eventCount(time, time != 0);
	}
	private void stepEvent(int direction) {
		int index = adjacentEvent(direction);
		var events = preview.prediction().events();
		if (index >= 0 && index < events.size()) showEvent(events.get(index));
	}
	private Component eventTitle(ImpactEvent event) {
		String ticks = event.ticks() == Math.rint(event.ticks()) ? SolarEditorState.number(event.ticks()) : String.format(Locale.ROOT, "%.2f", event.ticks());
		return text("event.marker", ticks, text("outcome." + event.outcome().name().toLowerCase(Locale.ROOT)));
	}
	private Component eventDetails(ImpactEvent event) {
		String sources = String.join(", ", event.sources().stream().map(b -> b.definition.name()).toList());
		return eventTitle(event).copy().append("\n").append(text("event.time", SolarEditorState.number(event.ticks()))).append("\n").append(text("event.sources", sources)).append("\n")
			.append(text("event.remnants", event.remnants().size())).append("\n")
			.append(text("event.energy", String.format(Locale.ROOT, "%.5g", event.dissipatedEnergy())));
	}
	private void buildEvents() {
		var events = preview.prediction().events();
		int top = TOP + 48, count = Math.max(1, (mainBottom - 22 - top) / 20);
		eventOffset = Math.clamp(eventOffset, 0, Math.max(0, events.size() - count));
		for (int i = eventOffset; i < Math.min(events.size(), eventOffset + count); i++) {
			var event = events.get(i);
			var b = button(panelX + 4, top + (i - eventOffset) * 20, panelWidth - 8, eventTitle(event), () -> showEvent(event), "events.help");
			b.setTooltip(Tooltip.create(eventDetails(event)));
		}
		button(panelX, mainBottom - 20, panelWidth / 2 - 2, text("event.earlier"), () -> {
			eventOffset = Math.max(0, eventOffset - count); rebuild();
		}, "event.previous").active = eventOffset > 0;
		button(panelX + panelWidth / 2 + 2, mainBottom - 20, panelWidth / 2 - 2, text("event.later"), () -> {
			eventOffset += count; rebuild();
		}, "event.next").active = eventOffset + count < events.size();
	}
	private void updateShown() {
		var forecast = preview.prediction();
		double actual = Math.min(time, forecast.horizon());
		if (selectedEvent != null && selectedEvent.ticks() == actual) preview.seek(selectedEvent);
		else preview.seek(actual);
		shown = preview.replay().state();
		if (forecast != lastForecast) {
			boolean eventsChanged = lastForecast != null && forecast.events().size() != lastForecast.events().size();
			lastForecast = forecast;
			if (eventsChanged && panelOpen && panel == Panel.EVENTS) rebuild();
		}
		if (terrainView() && terrainDefinition != editor.definition()) {
			terrainDefinition = editor.definition(); terrainShown = new SolarSimulation(terrainDefinition);
		}
		overview.state(terrainView() ? terrainShown : shown, terrainView() ? null : forecast, selected);
		timeline.state(shown.ticks(), horizon, forecast);
	}
	private void updateButtons() {
		if (undo == null) return;
		undo.active = editor.canUndo(); redo.active = editor.canRedo();
		if (apply != null) apply.active = editor.dirty() || preview.failure() != null;
		if (reset != null) reset.active = editor.dirty(selected);
		if (terrainView() || play == null || previousImpact == null || nextImpact == null) return;
		play.setMessage(text(playing ? "pause" : "play"));
		previousImpact.active = adjacentEvent(-1) >= 0;
		nextImpact.active = adjacentEvent(1) < preview.prediction().events().size();
	}
	@Override public void tick() {
		if (noticeTicks > 0 && --noticeTicks == 0) notice = Component.empty();
		if (playing && !terrainView() && !preview.seeking()) {
			time = Math.min(Math.min(horizon, preview.prediction().horizon()), time + speed);
			if (time >= horizon || preview.failure() != null) playing = false;
		}
		updateShown(); updateButtons();
	}
	@Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		if (panelOpen && panel == Panel.EDIT && scrollProperties() && x >= panelX && y >= fieldTop && y < mainBottom - 22) {
			scrollFields(-(int) Math.signum(vertical)); return true;
		}
		if (panelOpen && panel == Panel.EVENTS && x >= panelX && y >= TOP && y < mainBottom) {
			eventOffset = Math.max(0, eventOffset - (int) Math.signum(vertical)); rebuild(); return true;
		}
		return super.mouseScrolled(x, y, horizontal, vertical);
	}
	@Override public boolean keyPressed(KeyEvent event) {
		boolean control = event.hasControlDown();
		if (control && (event.key() == InputConstants.KEY_Z || event.key() == InputConstants.KEY_Y)) {
			history(event.key() == InputConstants.KEY_Y || event.hasShiftDown()); return true;
		}
		if (control && event.key() == InputConstants.KEY_RETURN) { apply(); return true; }
		if (!(getFocused() instanceof EditBox)) {
			if (!terrainView() && event.key() == InputConstants.KEY_SPACE && (getFocused() == overview || getFocused() == timeline)) {
				playing = !playing; updateButtons(); return true;
			}
			if (event.key() == InputConstants.KEY_F) { overview.focusSelected(); return true; }
			if (event.key() == InputConstants.KEY_HOME && getFocused() == overview) { overview.fitSystem(); return true; }
			if (panelOpen && panel == Panel.EDIT && scrollProperties() && getFocused() instanceof net.minecraft.client.gui.components.AbstractWidget focused
				&& focused.getX() >= panelX && (event.key() == InputConstants.KEY_PAGEUP || event.key() == InputConstants.KEY_PAGEDOWN)) {
				scrollFields(event.key() == InputConstants.KEY_PAGEUP ? -fieldRows : fieldRows); return true;
			}
		}
		return super.keyPressed(event);
	}

	@Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
		g.fill(0, 0, width, height, 0xff0c1320);
		if (panelOpen) g.fill(panelX - 2, TOP - 2, width - 4, mainBottom + 1, 0xff152131);
		super.extractRenderState(g, mx, my, partial);
		g.text(font, title, GAP + 2, 10, 0xffe4f1fb, false);
		if (width >= 550) g.text(font, text("initial_conditions"), GAP + 18 + font.width(title), 10, 0xff8fafc6, false);
		if (panelOpen && panel == Panel.EDIT) {
			g.text(font, clipped(editor.value(selected, SolarEditorState.Field.NAME) + (selected.equals("home") ? " · " + text("starting_world").getString() : "")
				+ (editor.dirty(selected) ? " *" : ""), panelWidth - 42),
				panelX + 4, TOP + 21, 0xffb7cde0, false);
			drawExtraProperties(g);
			for (var entry : fields.entrySet()) {
				var field = entry.getKey(); var box = entry.getValue();
				Component label = field.label(selected.equals("home"));
				boolean invalid = fieldErrors.containsKey(field);
				if (invalid) label = label.copy().append(": ").append(fieldErrors.get(field));
				g.text(font, clipped(label.getString(), panelWidth - 8), panelX + 4, box.getY() - 11, invalid ? 0xffff958a : 0xffaac4d8, false);
				if (invalid) g.fill(box.getX() - 1, box.getBottom(), box.getRight() + 1, box.getBottom() + 1, 0xffff958a);
			}
		} else if (panelOpen && panel == Panel.EVENTS) {
			var event = selectedEvent;
			Component first = event == null ? text("event.count", preview.prediction().events().size()) : eventTitle(event);
			g.text(font, clipped(first.getString(), panelWidth - 8), panelX + 4, TOP + 4, 0xffffbf8b, false);
			if (event != null) {
				g.text(font, clipped(text("event.sources", String.join(", ", event.sources().stream().map(b -> b.definition.name()).toList())).getString(), panelWidth - 8),
					panelX + 4, TOP + 17, 0xffc6d7e6, false);
				g.text(font, text("event.remnants", event.remnants().size()), panelX + 4, TOP + 30, 0xffa2bbcf, false);
			} else {
				g.text(font, clipped(text("event.empty").getString(), panelWidth - 8), panelX + 4, TOP + 19, 0xffa2bbcf, false);
			}
		} else if (panelOpen && panel == Panel.WORLD) drawWorld(g);
		Component status;
		if (!notice.getString().isEmpty()) status = notice;
		else if (editor.dirty()) status = text("pending", editor.pendingCount());
		else if (terrainView()) status = terrainStatus();
		else if (preview.failure() != null) status = text("prediction.failed");
		else if (preview.seeking()) status = text("seeking", SolarEditorState.number(shown.ticks()), SolarEditorState.number(time));
		else if (preview.working()) status = text("predicting", SolarEditorState.number(preview.prediction().horizon()), SolarEditorState.number(horizon));
		else status = text("ready", SolarEditorState.number(shown.ticks()));
		g.text(font, clipped(status.getString(), width - 12), GAP, height - 38, editor.problems().isEmpty() ? 0xffa0bfd2 : 0xffff958a, false);
	}
	protected String clipped(String value, int width) {
		return font.width(value) <= width ? value : font.plainSubstrByWidth(value, Math.max(0, width - font.width("…"))) + "…";
	}
	@Override public Component getNarrationMessage() { return title.copy().append(". ").append(text("screen.help")); }
	@Override public void onClose() { closed = true; preview.close(); minecraft.gui.setScreen(parent); }
	@Override public void removed() { if (!closed && !childOpen && minecraft.gui.screen() != this) { closed = true; preview.close(); } }
}
