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
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;
import org.jspecify.annotations.Nullable;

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
	protected static final int GAP = 6, NAV = 27, TOP = 49, ROW = 35;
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
	private String solarSelection = "home";
	private SolarOverviewWidget.View solarView = SolarOverviewWidget.View.SYSTEM;
	private Component rowHeading;
	private int headingTools;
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
		rowHeading = null;
		headingTools = 0;
		wide = width >= 700;
		if (wide && panel == Panel.BODIES) { panel = Panel.EDIT; treeOpen = true; }
		mainBottom = height - (terrainView() ? 44 : 96);
		panelWidth = Math.clamp(width / 3, 180, 280);
		panelX = width - panelWidth - GAP;
		int treeWidth = wide && treeOpen && panel != Panel.WORLD ? 150 : 0;
		int previewX = treeWidth == 0 ? GAP : treeWidth + GAP * 2;
		int previewRight = panelOpen ? panelX - GAP : width - GAP;
		buildHeader();
		if (panel == Panel.WORLD) {
			buildWorld();
		} else {
			int controls = overview.view() == SolarOverviewWidget.View.SYSTEM && previewRight - previewX < 264 ? 44 : 24;
			overview.setRectangle(previewRight - previewX, mainBottom - TOP - controls, previewX, TOP);
			if (!buildTerrainPreview(previewX, TOP, overview.getWidth(), overview.getHeight())) addRenderableWidget(overview);
			buildNavigation(previewX, treeWidth);
			buildViewControls(previewX, previewRight);
			if (treeWidth > 0) buildTree(GAP, treeWidth);
			if (panelOpen) {
				if (panel == Panel.BODIES) buildTree(panelX, panelWidth);
				else if (panel == Panel.EVENTS) buildEvents();
				else buildProperties();
			}
			if (!terrainView()) buildPlayback();
		}
		buildFooter();
		tree.select(selected);
		updateShown();
		updateButtons();
	}

	private void buildHeader() {
		if (hasWorld()) {
			int x = width >= 450 ? 124 : GAP;
			int w = Math.min(102, (width - 122 - x) / 2);
			var world = editor.hasWorld(selected) && !selected.equals("home") ? text("planet_world") : text("starting_world");
			tab(x, 5, w - 2, world, panel == Panel.WORLD, this::openWorld, "world.help");
			tab(x + w, 5, w, text("title"), panel != Panel.WORLD, this::openSolar, "system.help");
		}
		undo = button(width - 116, 5, 53, text("undo"), () -> history(false), "undo.help");
		redo = button(width - 59, 5, 53, text("redo"), () -> history(true), "redo.help");
	}

	private void buildFooter() {
		int w = Math.min(92, (width - 32) / 4);
		apply = button(GAP, height - 24, w, text("apply_all"), this::apply, "apply.help");
		reset = button(GAP + w + 4, height - 24, w, text("reset_fields"), () -> {
			editor.reset(selected); inform(text("reset_done")); rebuild();
		}, "reset.help");
		button(width - GAP - 2 * w - 4, height - 24, w, CommonComponents.GUI_CANCEL, this::onClose, "cancel.help");
		button(width - GAP - w, height - 24, w, CommonComponents.GUI_DONE, () -> {
			if (apply()) { complete(editor.definition()); onClose(); }
		}, "done.help");
	}

	protected boolean hasWorld() { return false; }
	protected boolean terrainView() { return overview.view() == SolarOverviewWidget.View.TERRAIN; }
	protected boolean buildTerrainPreview(int x, int y, int width, int height) { return false; }
	protected void buildWorld() {}
	protected void drawWorld(GuiGraphicsExtractor graphics) {}
	protected Component terrainStatus() { return text("terrain.ready"); }
	protected Component headerSummary(int available) { return text("initial_conditions"); }
	protected boolean pendingSeed() { return false; }
	protected void beforeAction() {}
	protected void configurationChanged() {}
	protected void complete(SystemDefinition definition) { done.accept(definition); }
	protected void openChild(Screen screen) { beforeAction(); childOpen = true; minecraft.gui.setScreen(screen); }
	@Override public void added() { childOpen = false; }

	protected void enterWorld() {
		beforeAction();
		if (panel != Panel.WORLD) {
			solarSelection = selected;
			solarView = overview.view();
			if (!editor.hasWorld(selected)) selected = "home";
			panel = Panel.WORLD;
			overview.view(SolarOverviewWidget.View.TERRAIN);
			fieldOffset = 0;
		}
		panelOpen = true;
	}
	private void openWorld() {
		enterWorld();
		rebuild();
	}
	private void openSolar() {
		if (panel != Panel.WORLD) return;
		beforeAction();
		selected = editor.definition().bodies().stream().anyMatch(b -> b.id().equals(solarSelection)) ? solarSelection : "home";
		overview.view(solarView);
		panel = Panel.EDIT; panelOpen = true; fieldOffset = 0;
		rebuild();
	}

	private void buildNavigation(int previewX, int treeWidth) {
		int bodiesWidth = treeWidth > 0 ? treeWidth : width < 400 ? 46 : 62;
		tab(GAP, NAV, bodiesWidth, text("bodies"), wide ? treeOpen : panelOpen && panel == Panel.BODIES, () -> {
			if (wide) { treeOpen = !treeOpen; rebuild(); }
			else toggle(Panel.BODIES);
		}, "bodies.help");
		if (treeWidth == 0) previewX += bodiesWidth + 3;
		int available = panelX - GAP - previewX;
		var views = hasWorld() ? SolarOverviewWidget.View.values()
			: new SolarOverviewWidget.View[] {SolarOverviewWidget.View.SYSTEM, SolarOverviewWidget.View.BODY, SolarOverviewWidget.View.SKY};
		if (available < views.length * 53) {
			var viewLabel = text("view." + overview.view().name().toLowerCase(Locale.ROOT));
			tab(previewX, NAV, available, text(available < 92 ? "view.compact" : "view.select", viewLabel), true, () -> {
				int index = java.util.Arrays.asList(views).indexOf(overview.view());
				setView(views[(index + 1) % views.length]);
			}, "view.help");
		} else for (int i = 0; i < views.length; i++) {
			var view = views[i]; int w = available / views.length;
			tab(previewX + i * w, NAV, w - 2, text("view." + view.name().toLowerCase(Locale.ROOT)), overview.view() == view, () -> setView(view), "view.help");
		}
		int w = (panelWidth - 10) / 4;
		for (int i = 0; i < 3; i++) {
			int section = i;
			tab(panelX + i * w, NAV, w - 2 + (i == 2 ? 10 : 0), text("page." + i),
				panelOpen && panel == Panel.EDIT && page == i, () -> {
					if (panel == Panel.EDIT && page == section) toggle(Panel.EDIT);
					else { page = section; fieldOffset = 0; panel = Panel.EDIT; panelOpen = true; rebuild(); }
				}, "tab.help");
		}
		tab(panelX + 3 * w + 10, NAV, panelWidth - 3 * w - 10, text("events"), panelOpen && panel == Panel.EVENTS,
			() -> toggle(Panel.EVENTS), "events.help");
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
			boolean single = right - x >= 264;
			if (single) w = (right - x - 12) / 4;
			int gridY = single ? y : y - 20;
			button(x, gridY, w, text("grid", text(overview.grid() ? "on" : "off")), () -> { overview.toggleGrid(); rebuild(); }, "grid.help");
			button(x + w + 4, gridY, w, text("top_view"), overview::topView, "top_view.help");
			if (single) x += (w + 4) * 2;
		}
		if (overview.view() == SolarOverviewWidget.View.SKY) {
			var face = text("face." + overview.face());
			var site = text("site." + overview.site());
			button(x, y, w, w < 82 ? face : text("face", face), () -> { overview.nextFace(); rebuild(); }, "face.help");
			button(x + w + 4, y, w, w < 82 ? site : text("site", site), () -> { overview.nextSite(); rebuild(); }, "site.help");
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
	protected void tab(int x, int y, int width, Component label, boolean selected, Runnable action, String help) {
		addRenderableWidget(new EditorTab(x, y, width, label, selected, action, text(help)));
	}
	@Override public void setFocused(@Nullable GuiEventListener target) {
		// Click handling focuses the pressed button after its action. A rebuild may already
		// have removed that button and focused the first invalid field instead.
		if (target == null || children().contains(target)) super.setFocused(target);
		else if (target instanceof EditorTab old) {
			// Keep keyboard navigation on the same tab, including the compact cycling view.
			for (var child : children()) {
				if (child instanceof EditorTab tab && tab.getX() == old.getX() && tab.getY() == old.getY()) {
					super.setFocused(tab);
					return;
				}
			}
		}
	}
	protected void rebuild() {
		var focus = getFocused();
		SolarEditorState.Field focusedField = fields.entrySet().stream().filter(e -> e.getValue() == focus).map(Map.Entry::getKey).findFirst().orElse(null);
		int cursor = focusedField == null ? 0 : fields.get(focusedField).getCursorPosition();
		clearWidgets(); init();
		if (focusedField != null && fields.containsKey(focusedField)) {
			var box = fields.get(focusedField); setFocused(box); box.setCursorPosition(Math.min(cursor, box.getValue().length()));
		} else if (focus != null && !children().contains(focus)) {
			setFocused(null);
			if (focus instanceof EditorTab) setFocused(focus);
		}
	}
	protected void select(String id) {
		// A forecast may contain remnants that have no editable initial conditions.
		if (editor.definition().bodies().stream().noneMatch(b -> b.id().equals(id))) {
			inform(text("remnant.help")); return;
		}
		beforeAction();
		selected = id; notice = Component.empty(); tree.select(id);
		if (panel == Panel.WORLD) solarSelection = id;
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
		var values = pageFields();
		beginRows(TOP, values.size() + 1, Component.empty());
		if (page == 0 && editor.hasWorld(selected)) {
			int w = font.width(text("edit_world")) + 10;
			headingTools = w + 4;
			button(panelX + panelWidth - w - (fieldCount > fieldRows ? 44 : 4), TOP, w, text("edit_world"),
				this::openWorld, "world.help").setHeight(14);
		}
		buildFields(values);
	}
	protected void beginRows(int top, int count, Component heading) {
		rowHeading = heading;
		fieldTop = top + 17;
		fieldRows = Math.max(1, (mainBottom - fieldTop) / ROW);
		fieldCount = count;
		fieldOffset = Math.clamp(fieldOffset, 0, Math.max(0, fieldCount - fieldRows));
		if (fieldCount > fieldRows) {
			var up = button(panelX + panelWidth - 40, top, 18, Component.literal("↑"), () -> scrollFields(-1), "fields.up");
			var down = button(panelX + panelWidth - 20, top, 18, Component.literal("↓"), () -> scrollFields(1), "fields.down");
			up.setHeight(14); down.setHeight(14);
			up.active = fieldOffset > 0;
			down.active = fieldOffset + fieldRows < fieldCount;
		}
	}
	protected void buildFields(List<SolarEditorState.Field> pageFields) {
		for (int index = fieldOffset; index < Math.min(fieldCount, fieldOffset + fieldRows); index++) {
			int y = fieldTop + (index - fieldOffset) * ROW;
			if (index == pageFields.size()) { propertyTools(y + 10); continue; }
			var field = pageFields.get(index);
			int sliderWidth = switch (field) { case TILT, LONGITUDE, PHASE, ROUNDING -> panelWidth >= 210 ? 60 : 44; default -> 0; };
			var box = addRenderableWidget(new EditBox(font, panelX + 4, y + 11, panelWidth - 8 - (sliderWidth == 0 ? 0 : sliderWidth + 4), 18,
				field.label(editor.cubeSize(selected))));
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
				double min = field == SolarEditorState.Field.LONGITUDE ? -180 : field == SolarEditorState.Field.ROUNDING && editor.cubeSize(selected) ? 2 : 0;
				double max = switch (field) {
					case TILT, LONGITUDE -> 180; case PHASE -> 360;
					default -> editor.roundingMaximum(selected);
				};
				var slider = addRenderableWidget(new FieldSlider(panelX + panelWidth - sliderWidth - 4, y + 11, sliderWidth, field, min, max, box));
				sliders.put(field, slider);
			}
		}
		showErrors();
	}
	private Component fieldHelp(SolarEditorState.Field field) {
		if (field == SolarEditorState.Field.SIZE) return text(editor.cubeSize(selected) ? "field.diameter.help"
			: editor.definition().body(selected).kind() == BodyDefinition.Kind.STAR ? "field.star_size.help" : "field.size.help");
		if (field == SolarEditorState.Field.ROUNDING && editor.cubeSize(selected))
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
			setTooltip(Tooltip.create(text("slider.help", field.label(editor.cubeSize(selected)))));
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
		@Override protected net.minecraft.network.chat.MutableComponent createNarrationMessage() { return text("slider.help", field.label(editor.cubeSize(selected))).copy(); }
		@Override protected void applyValue() {
			double precision = field == SolarEditorState.Field.ROUNDING && editor.cubeSize(selected) ? 1 : 10;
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
			boolean visible = selected.equals(problem.body()) && fields.containsKey(problem.field());
			if (!problem.body().isEmpty() && !visible) {
				if (panel == Panel.WORLD) overview.view(solarView);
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
		// Selection can be removed by an action or by Undo.
		if (editor.definition().bodies().stream().noneMatch(b -> b.id().equals(selected))) selected = "home";
		configurationChanged();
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
				box.setTooltip(Tooltip.create(problem.field().label(editor.cubeSize(selected)).copy().append(": ").append(problem.message())));
			}
		}
	}
	private void history(boolean forward) {
		beforeAction();
		var before = editor.definition();
		if (forward) editor.redo(); else editor.undo();
		if (!before.equals(editor.definition())) resetPrediction();
		if (editor.definition().bodies().stream().noneMatch(b -> b.id().equals(selected))) selected = "home";
		configurationChanged();
		inform(text(forward ? "redone" : "undone")); rebuild();
	}
	protected void inform(Component message) { notice = message; noticeTicks = 80; }
	protected void clearNotice() {
		if (noticeTicks > 0) { notice = Component.empty(); noticeTicks = 0; }
	}
	protected void resetPrediction() {
		time = 0; playing = false; selectedEvent = null;
		preview.predict(editor.definition(), horizon);
	}

	private void buildPlayback() {
		int y = mainBottom + 4, available = width - GAP * 2;
		int[] weights = {16, 14, 15, 20, 20, 15};
		int x = GAP;
		for (int i = 0; i < weights.length; i++) {
			int w = i == weights.length - 1 ? width - GAP - x : (available - 20) * weights[i] / 100;
			switch (i) {
				case 0 -> play = button(x, y, w, text(playing ? "pause" : "play"), () -> {
					if (time >= horizon) seek(0);
					playing = !playing; updateButtons();
				}, "play.help");
				case 1 -> button(x, y, w, Component.literal("×" + (int) speed), () -> {
					speed = speed == 1 ? 20 : speed == 20 ? 100 : speed == 100 ? 1000 : 1; rebuild();
				}, "speed.help");
				case 2 -> button(x, y, w, text("start"), () -> seek(0), "start.help");
				case 3 -> previousImpact = button(x, y, w, text(w >= 90 ? "event.previous_label" : "event.previous_short"), () -> stepEvent(-1), "event.previous");
				case 4 -> nextImpact = button(x, y, w, text(w >= 90 ? "event.next_label" : "event.next_short"), () -> stepEvent(1), "event.next");
				case 5 -> button(x, y, w, text("days", (int) (horizon / 24000)), () -> {
					horizon = horizon == 24000 ? 240000 : horizon == 240000 ? 2400000 : 24000;
					resetPrediction(); rebuild();
				}, "horizon.help");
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
		// The world editor uses its own cube widget. Don't retarget a saved solar camera to it.
		if (panel == Panel.WORLD) return;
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
	protected void updateButtons() {
		if (undo == null) return;
		undo.active = pendingSeed() || editor.canUndo();
		redo.active = !pendingSeed() && editor.canRedo();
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
		if (rowHeading != null && x >= panelX && y >= fieldTop && y < mainBottom) {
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
			if (event.key() == InputConstants.KEY_F && children().contains(overview)) { overview.focusSelected(); return true; }
			if (event.key() == InputConstants.KEY_HOME && getFocused() == overview) { overview.fitSystem(); return true; }
			if (rowHeading != null && getFocused() instanceof net.minecraft.client.gui.components.AbstractWidget focused
				&& focused.getX() >= panelX && (event.key() == InputConstants.KEY_PAGEUP || event.key() == InputConstants.KEY_PAGEDOWN)) {
				scrollFields(event.key() == InputConstants.KEY_PAGEUP ? -fieldRows : fieldRows); return true;
			}
		}
		return super.keyPressed(event);
	}

	@Override public void extractRenderState(GuiGraphicsExtractor g, int mx, int my, float partial) {
		g.fill(0, 0, width, height, 0xff0c1320);
		g.fill(0, 0, width, NAV - 1, 0xff101b2b);
		g.fill(0, height - 42, width, height, 0xff101b2b);
		g.fill(GAP, height - 43, width - GAP, height - 42, 0xff294257);
		if (panelOpen) g.fill(panelX - 2, NAV - 1, width - 4, mainBottom + 1, 0xff152131);
		super.extractRenderState(g, mx, my, partial);
		if (!hasWorld() || width >= 450) g.text(font, clipped(title.getString(), 110), GAP + 2, 10, 0xffe4f1fb, false);
		int summaryX = hasWorld() ? 338 : 126;
		int available = width - summaryX - 122;
		if (available >= 93) g.text(font, clipped(headerSummary(available).getString(), available), summaryX, 10, 0xffa5c6d9, false);
		if (panel == Panel.WORLD) drawWorld(g);
		if (rowHeading != null) {
			String name = panel == Panel.EDIT ? editor.bodyLabel(selected) + (editor.dirty(selected) ? " *" : "") : rowHeading.getString();
			g.text(font, clipped(name, panelWidth - headingTools - (fieldCount > fieldRows ? 46 : 8)), panelX + 4, fieldTop - 14, 0xff8ddad9, false);
			for (var entry : fields.entrySet()) {
				var field = entry.getKey(); var box = entry.getValue();
				Component label = field.label(editor.cubeSize(selected));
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
		}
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
