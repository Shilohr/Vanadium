package dev.vanadium.client.gui;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.OrbitalBody;
import dev.vanadium.space.simulation.SimulationPreview;
import dev.vanadium.space.simulation.SolarSimulation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;
import com.mojang.blaze3d.platform.InputConstants;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Double-precision perspective overview, body focus and a physically oriented surface sky. */
final class SolarOverviewWidget extends AbstractWidget {
	enum View { SYSTEM, TERRAIN, BODY, SKY }
	private record Camera(double yaw, double pitch, double zoom, double extent, Vec3 pan, boolean followSelected) {}
	private record Point(double x, double y, double z) {}
	private record Marker(Point projected, Point display, double radius, BodyDefinition.Kind kind, boolean symbol) {
		boolean offset() { return !projected.equals(display); }
		double distance(double x, double y) { return Math.hypot(display.x - x, display.y - y); }
	}
	private record Projection(Vec3 center, double yaw, double pitch, double extent, double scale, int x, int y, int width, int height) {}
	private record Quad(float[] xy, int color, double depth) {}
	private record Label(int x, int y, int width, int height) {
		boolean overlaps(Label other) {
			return x < other.x + other.width && x + width > other.x && y < other.y + other.height && y + height > other.y;
		}
	}
	private final Consumer<String> selection;
	private final Map<String, Marker> markers = new LinkedHashMap<>();
	private final Map<String, Label> labelHits = new LinkedHashMap<>();
	private Set<String> cubeWorlds = Set.of();
	private SolarSimulation simulation;
	private SimulationPreview.Prediction prediction;
	private Projection trajectoryProjection;
	private final List<Quad> trajectoryQuads = new ArrayList<>();
	private String selected = "home";
	private View view = View.SYSTEM;
	private final Map<View, Camera> cameras = new java.util.EnumMap<>(View.class);
	private double yaw = 0.5, pitch = 0.65, zoom = 1, scale, extent;
	private Vec3 center = Vec3.ZERO;
	private Vec3 pan = Vec3.ZERO;
	private boolean followSelected;
	private boolean grid = true;
	private double gridSpacing;
	private int face, site;
	private Quaterniond camera = new Quaterniond();
	private double clickX, clickY;

	SolarOverviewWidget(Consumer<String> selection) {
		super(0, 0, 100, 100, SolarEditorState.text("overview.help"));
		this.selection = selection;
	}

	void cubeWorlds(Set<String> ids) {
		if (!cubeWorlds.equals(ids)) surfaceBody = null;
		cubeWorlds = ids;
	}

	void state(SolarSimulation simulation, SimulationPreview.Prediction prediction, String selected) {
		// Forecast frames share the same initial definition. Refit only when the draft
		// changes, and leave an explicitly panned, zoomed or focused camera alone.
		if (this.simulation != null && this.simulation.initial() != simulation.initial()) {
			if (view == View.SYSTEM && !followSelected && zoom == 1 && pan.equals(Vec3.ZERO)) extent = 0;
			cameras.computeIfPresent(View.SYSTEM, (key, saved) ->
				!saved.followSelected && saved.zoom == 1 && saved.pan.equals(Vec3.ZERO)
					? new Camera(saved.yaw, saved.pitch, 1, 0, Vec3.ZERO, false) : saved);
		}
		this.simulation = simulation;
		if (this.prediction != prediction) {
			trajectoryProjection = null;
			trajectoryQuads.clear();
		}
		this.prediction = prediction;
		if (!this.selected.equals(selected)) {
			if (followSelected) { extent = 0; pan = Vec3.ZERO; }
			cameras.replaceAll((view, saved) -> saved.followSelected ? new Camera(saved.yaw, saved.pitch, saved.zoom, 0, Vec3.ZERO, true) : saved);
		}
		this.selected = selected;
	}
	void view(View view) {
		if (this.view == view) return;
		cameras.put(this.view, new Camera(yaw, pitch, zoom, extent, pan, followSelected));
		this.view = view;
		var saved = cameras.getOrDefault(view, new Camera(0.5, 0.65, 1, 0, Vec3.ZERO, view != View.SYSTEM));
		yaw = saved.yaw; pitch = saved.pitch; zoom = saved.zoom; extent = saved.extent; pan = saved.pan; followSelected = saved.followSelected;
	}
	View view() { return view; }
	int face() { return face; }
	int site() { return site; }
	void nextFace() { face = (face + 1) % 6; }
	void nextSite() { site = (site + 1) % 5; }
	void focusSelected() { followSelected = true; extent = 0; zoom = 1; pan = Vec3.ZERO; }
	void fitSystem() { followSelected = false; extent = 0; zoom = 1; pan = Vec3.ZERO; }
	boolean grid() { return grid; }
	void toggleGrid() { grid = !grid; }
	void topView() { yaw = 0; pitch = 0; }

	/** Screen X/Y follow the default orbital plane's U/V basis; screen Z is its normal. */
	private static Quaterniond orbitalCamera() {
		Vec3 u = CelestialSystem.U, v = CelestialSystem.V, n = CelestialSystem.AXIS;
		return new Quaterniond().setFromNormalized(new Matrix3d(u.x, v.x, n.x, u.y, v.y, n.y, u.z, v.z, n.z));
	}

	@Override protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mx, int my, float partial) {
		graphics.fill(getX(), getY(), getRight(), getBottom(), 0xff080e1b);
		if (simulation == null) return;
		OrbitalBody focus = simulation.body(selected);
		if (focus == null) focus = simulation.bodies().getFirst();
		center = (followSelected ? focus.position : simulation.star().position).add(pan);
		if (extent == 0) extent = followSelected ? focus.radius() * 5
			: simulation.bodies().stream().mapToDouble(b -> b.position.distanceTo(center) + b.radius() * 2).max().orElse(1);
		extent = Math.max(1, extent);
		scale = Math.min(width, height) * 0.42 * zoom / extent;
		camera = new Quaterniond().rotationX(pitch).rotateY(yaw).mul(orbitalCamera());
		markers.clear();
		labelHits.clear();
		var quads = new ArrayList<Quad>();
		graphics.enableScissor(getX(), getY(), getRight(), getBottom());
		if (view == View.SKY) {
			sky(graphics, focus, quads);
		} else {
			if (view == View.SYSTEM && grid) grid(quads);
			if (prediction != null) addTrajectories(quads);
			for (var body : simulation.bodies()) {
				Point point = project(body.position);
				if (point.z <= 0) continue;
				var kind = body.definition.kind();
				int minimum = switch (kind) { case STAR -> 6; case PLANET -> 5; case MOON -> 3; default -> 2; };
				double radius = body.radius() * scale * 4 * extent / Math.max(extent * 0.05, point.z);
				boolean symbol = view == View.SYSTEM && radius < minimum;
				markers.put(body.id(), new Marker(point, point, symbol ? minimum : radius, kind, symbol));
				if (symbol) continue;
				if ((view == View.TERRAIN || view == View.BODY) && body == focus && body != simulation.star())
					surface(quads, body);
				else cube(quads, body);
			}
		}
		quads.sort(Comparator.comparingDouble(Quad::depth).reversed());
		boolean schematic = view == View.SYSTEM && systemMarkers(quads);
		float[] vertices = new float[quads.size() * 8];
		int[] colors = new int[quads.size()];
		for (int i = 0; i < quads.size(); i++) {
			System.arraycopy(quads.get(i).xy, 0, vertices, i * 8, 8);
			colors[i] = quads.get(i).color;
		}
		var bounds = new ScreenRectangle(getX(), getY(), width, height);
		graphics.guiRenderState.addGuiElement(new Geometry(new Matrix3x2f(graphics.pose()), vertices, colors, bounds, bounds));
		var occupied = labels(graphics);
		if (view == View.SYSTEM && grid) gridLabels(graphics, occupied);
		graphics.disableScissor();
		var font = Minecraft.getInstance().font;
		String hint = view == View.SKY ? "sky.hint" : schematic ? "overview.offset" : "overview.hint";
		if (height > 110) overlay(graphics, occupied, SolarEditorState.text(hint), getBottom() - 12, 0xff90a8be);
		if (simulation.body(selected) == null) graphics.text(font,
			font.plainSubstrByWidth(SolarEditorState.text("overview.retired").getString(), width - 10), getX() + 5, getY() + 17, 0xffffbf8b, false);
		else if (view == View.SYSTEM && grid && height > 70)
			overlay(graphics, occupied, SolarEditorState.text("grid.spacing", SolarEditorState.number(gridSpacing)), getY() + 17, 0xff83a2b4);
		if (view == View.TERRAIN && height > 70) {
			var material = SolarEditorState.text("material." + focus.definition.material().name().toLowerCase(java.util.Locale.ROOT));
			var surface = SolarEditorState.text("terrain.material", material);
			graphics.text(font, font.width(surface) > width - 10 ? SolarEditorState.text("material", material) : surface,
				getX() + 5, getY() + 17, 0xffb7cdad, false);
		}
		if (view == View.BODY && simulation.body(selected) != null && height > 110) {
			double period = solarDay(simulation, focus);
			Component day = Double.isInfinite(period) ? SolarEditorState.text("solar_day.stationary")
				: SolarEditorState.text("solar_day", String.format(java.util.Locale.ROOT, "%.0f", period));
			graphics.text(font, font.plainSubstrByWidth(day.getString(), width - 10), getX() + 5, getY() + 17, 0xffb7cdad, false);
		}
		if (isFocused()) {
			graphics.fill(getX(), getY(), getRight(), getY() + 1, 0xff91c9d6);
			graphics.fill(getX(), getBottom() - 1, getRight(), getBottom(), 0xff91c9d6);
		}
	}

	/** Lay out parents first, including moons with satellites. Only the drawing and
	 * picking coordinates move; projection, grid and forecast use the real positions. */
	private boolean systemMarkers(List<Quad> quads) {
		var placed = new java.util.HashSet<String>();
		for (String id : markers.keySet()) placeMoon(id, placed);
		boolean schematic = false;
		for (var marker : markers.values()) if (marker.offset()) {
			line(quads, marker.projected, marker.display, 0xff94a9c1, 1);
			schematic = true;
		}
		for (var entry : markers.entrySet()) {
			if (!entry.getKey().equals(selected)) symbol(quads, entry.getKey(), entry.getValue());
		}
		var focus = markers.get(selected);
		if (focus != null) {
			// Inner orbits can project inside the star symbol when fitting a large system.
			symbol(quads, selected, focus);
			var p = focus.display;
			double r = Math.min(Math.min(width, height) * 0.45, focus.radius * (focus.symbol ? 1 : 1.5) + 4);
			for (int dx : new int[] {-1, 1}) for (int dy : new int[] {-1, 1}) {
				var corner = new Point(p.x + dx * r, p.y + dy * r, p.z);
				line(quads, corner, new Point(corner.x - dx * 4, corner.y, p.z), 0xffffe479, 2);
				line(quads, corner, new Point(corner.x, corner.y - dy * 4, p.z), 0xffffe479, 2);
			}
		}
		return schematic;
	}

	private void symbol(List<Quad> quads, String id, Marker marker) {
		if (!marker.symbol) return;
		var p = marker.display;
		int color = 0xff000000 | simulation.body(id).definition.material().color;
		switch (marker.kind) {
			case STAR -> {
				box(quads, p, 1, 8, 0xffffba53);
				box(quads, p, 8, 1, 0xffffba53);
				box(quads, p, 5, 5, 0xffffa630);
				box(quads, p, 4, 4, 0xffffed9a);
			}
			case PLANET -> {
				box(quads, p, 5, 5, 0xff92e7ff);
				box(quads, p, 4, 4, 0xff122334);
				box(quads, p, 3, 3, color);
			}
			case MOON -> {
				diamond(quads, p, 4, 0xffe5eaff);
				diamond(quads, p, 2.5, color);
			}
			default -> diamond(quads, p, 2, color);
		}
	}

	private void placeMoon(String id, Set<String> placed) {
		var marker = markers.get(id);
		if (marker == null || !placed.add(id) || !marker.symbol || marker.kind != BodyDefinition.Kind.MOON) return;
		String parentId = simulation.body(id).definition.parent();
		placeMoon(parentId, placed);
		var parent = markers.get(parentId);
		if (parent == null) return;
		var p = parent.display;
		double spacing = Math.max(18, parent.radius * 1.5 + marker.radius + 7);
		if (marker.distance(p.x, p.y) >= spacing || spacing > Math.min(width, height) * 0.5) return;
		double direction = Math.atan2(marker.projected.y - parent.projected.y, marker.projected.x - parent.projected.x);
		// Try the projected direction, then adjacent slots and wider rings for siblings.
		for (int ring = 0; ring < 4; ring++) for (int slot = 0; slot < 16; slot++) {
			double angle = direction + (slot % 2 == 0 ? slot / 2 : -(slot + 1) / 2) * Math.PI / 8;
			double x = p.x + Math.cos(angle) * (spacing + 13 * ring), y = p.y + Math.sin(angle) * (spacing + 13 * ring);
			if (x < getX() + 8 || x > getRight() - 8 || y < getY() + (height > 80 ? 32 : 8)
				|| y > getBottom() - (height > 110 ? 20 : 8)) continue;
			if (markers.values().stream().anyMatch(m -> m != marker && m.distance(x, y) < m.radius + 9)) continue;
			markers.put(id, new Marker(marker.projected, new Point(x, y, marker.projected.z), marker.radius, marker.kind, true));
			return;
		}
	}

	private static void box(List<Quad> quads, Point p, double w, double h, int color) {
		float x = (float) p.x, y = (float) p.y, a = (float) w, b = (float) h;
		quads.add(new Quad(new float[] {x-a,y-b, x+a,y-b, x+a,y+b, x-a,y+b}, color, 0));
	}

	private static void diamond(List<Quad> quads, Point p, double size, int color) {
		float x = (float) p.x, y = (float) p.y, r = (float) size;
		quads.add(new Quad(new float[] {x,y-r, x+r,y, x,y+r, x-r,y}, color, 0));
	}

	private void addTrajectories(List<Quad> quads) {
		var projection = new Projection(center, yaw, pitch, extent, scale, getX(), getY(), width, height);
		if (!projection.equals(trajectoryProjection)) {
			trajectoryQuads.clear();
			var previous = new HashMap<String, Point>();
			for (var checkpoint : prediction.checkpoints().values()) {
				for (var body : checkpoint.bodies()) {
					Point point = project(body.position);
					Point last = previous.put(body.id(), point);
					if (last != null) line(trajectoryQuads, last, point, 0x70000000 | body.definition.material().color, 1);
				}
			}
			trajectoryProjection = projection;
		}
		// Keep the same depth sort with bodies and grid lines, including when only those changed.
		quads.addAll(trajectoryQuads);
	}

	/** A bounded, zoom-adaptive lattice. Its origin follows the Sun, never the camera or the selected body. */
	private void grid(List<Quad> quads) {
		double desired = 24 / Math.max(scale, 1e-20), decade = Math.pow(10, Math.floor(Math.log10(desired)));
		double fraction = desired / decade;
		gridSpacing = decade * (fraction <= 1 ? 1 : fraction <= 2 ? 2 : fraction <= 5 ? 5 : 10);
		Vec3 origin = simulation.star().position;
		Vec3 delta = center.subtract(origin);
		long cu = Math.round(delta.dot(CelestialSystem.U) / gridSpacing), cv = Math.round(delta.dot(CelestialSystem.V) / gridSpacing);
		int half = 24;
		for (int axis = 0; axis < 2; axis++) for (int i = -half; i <= half; i++) {
			long fixed = (axis == 0 ? cu : cv) + i;
			boolean major = Math.floorMod(fixed, 5) == 0;
			for (int j = -half; j < half; j += 3) {
				double fade = Math.max(0, 1 - Math.hypot(i, j + 1.5) / (half + 1));
				int alpha = (int) ((fixed == 0 ? 150 : major ? 100 : 48) * fade);
				if (alpha < 3) continue;
				double a = ((axis == 0 ? cv : cu) + j) * gridSpacing, b = a + gridSpacing * 3;
				Vec3 along = axis == 0 ? CelestialSystem.V : CelestialSystem.U;
				Vec3 base = origin.add((axis == 0 ? CelestialSystem.U : CelestialSystem.V).scale(fixed * gridSpacing));
				int color = fixed == 0 ? (axis == 0 ? 0x608dbb : 0xb59365) : 0x678398;
				line(quads, project(base.add(along.scale(a))), project(base.add(along.scale(b))),
					alpha << 24 | color, fixed == 0 ? 1.3 : 0.7);
			}
		}
	}

	private void gridLabels(GuiGraphicsExtractor g, List<Label> occupied) {
		var font = Minecraft.getInstance().font;
		for (int axis = 0; axis < 2; axis++) for (int i = -10; i <= 10; i += 5) {
			if (i == 0 && axis == 1) continue;
			Vec3 direction = axis == 0 ? CelestialSystem.U : CelestialSystem.V;
			Point p = project(simulation.star().position.add(direction.scale(i * gridSpacing)));
			String label = i == 0 ? "0" : (axis == 0 ? "U " : "V ") + SolarEditorState.number(i * gridSpacing);
			int x = (int) p.x + 3, y = (int) p.y + 5;
			if (p.z <= 0 || x < getX() + 3 || x + font.width(label) > getRight() - 3 || y < getY() + 31 || y > getBottom() - 25) continue;
			var bounds = new Label(x, y, font.width(label), font.lineHeight);
			if (occupied.stream().anyMatch(bounds::overlaps)) continue;
			occupied.add(bounds);
			g.text(font, label, x, y, 0xff748d9e, false);
		}
	}

	private boolean overlay(GuiGraphicsExtractor graphics, List<Label> occupied, Component text, int y, int color) {
		var font = Minecraft.getInstance().font;
		String line = font.plainSubstrByWidth(text.getString(), width - 10);
		var bounds = new Label(getX() + 4, y - 1, font.width(line) + 2, font.lineHeight + 2);
		if (view == View.SYSTEM && occupied.stream().anyMatch(bounds::overlaps)) return false;
		occupied.add(bounds);
		graphics.text(font, line, getX() + 5, y, color, false);
		return true;
	}

	private List<Label> labels(GuiGraphicsExtractor graphics) {
		var font = Minecraft.getInstance().font;
		var occupied = new ArrayList<Label>();
		int top = view == View.SYSTEM && (!grid || height <= 70) && simulation.body(selected) != null ? 3 : 30;
		var entries = new ArrayList<>(markers.entrySet());
		entries.sort(Comparator.<Map.Entry<String, Marker>, Boolean>comparing(e -> !e.getKey().equals(selected)).thenComparing(Map.Entry::getKey));
		if (view == View.SYSTEM) for (var entry : entries) {
			var marker = entry.getValue();
			int r = Math.clamp((int) Math.ceil(marker.radius), 4, 12) + (entry.getKey().equals(selected) ? 5 : 2);
			occupied.add(new Label((int) marker.display.x - r, (int) marker.display.y - r, r * 2, r * 2));
		}
		// On short charts a selection bracket can reach the caption. Reserve only the text that fits.
		String ticks = SolarEditorState.number(simulation.ticks());
		var caption = SolarEditorState.text(simulation.ticks() == 0 && simulation.sequence() == 0 ? "overview.initial" : "overview.predicted", ticks);
		if (!overlay(graphics, occupied, caption, getY() + 5, 0xffb5cbdc))
			overlay(graphics, occupied, SolarEditorState.text("overview.ticks", ticks), getY() + 5, 0xffb5cbdc);
		for (var entry : entries) {
			var body = simulation.body(entry.getKey()); Point point = entry.getValue().display;
			if (body == null) continue;
			String name = font.plainSubstrByWidth(body.definition.name(), Math.max(10, width - 20));
			boolean focused = entry.getKey().equals(selected);
			int gap = view == View.SYSTEM ? Math.clamp((int) entry.getValue().radius + 6, 10, 18) : 7;
			// At minimum GUI width the only free slot may be beyond a cluster of markers.
			int reach = focused && view == View.SYSTEM ? 32 : 0;
			var label = placeLabel(point, font.width(name) + 4, gap, reach, top, occupied);
			if (label == null && reach > 0 && font.width(name) > width / 4) {
				name = font.plainSubstrByWidth(name, width / 4 - font.width("…")) + "…";
				label = placeLabel(point, font.width(name) + 4, gap, reach, top, occupied);
			}
			if (label == null) continue;
			occupied.add(label);
			labelHits.put(entry.getKey(), label);
			graphics.fill(label.x, label.y, label.x + label.width, label.y + 11, 0xc008101c);
			graphics.text(font, name, label.x + 2, label.y + 2, focused ? 0xffffe292 : 0xffb8c9db, false);
		}
		return occupied;
	}

	private @Nullable Label placeLabel(Point point, int w, int gap, int reach, int top, List<Label> occupied) {
		for (int d = gap; d <= gap + reach; d += 4) {
			int[][] candidates = {{d, -5}, {-w - d, -5}, {-w / 2, -d - 12}, {-w / 2, d},
				{d, d}, {-w - d, d}, {d, -d - 12}, {-w - d, -d - 12}};
			for (var offset : candidates) {
				var label = new Label((int) point.x + offset[0], (int) point.y + offset[1], w, 12);
				if (label.x >= getX() + 3 && label.x + w <= getRight() - 3 && label.y >= getY() + top
					&& label.y + 12 <= getBottom() - (height > 110 ? 15 : 3) && occupied.stream().noneMatch(label::overlaps)) return label;
			}
		}
		return null;
	}

	private void sky(GuiGraphicsExtractor graphics, OrbitalBody focus, List<Quad> quads) {
		Vec3 up = switch (face) {
			case 1 -> new Vec3(0, -1, 0); case 2 -> new Vec3(0, 0, -1); case 3 -> new Vec3(0, 0, 1);
			case 4 -> new Vec3(-1, 0, 0); case 5 -> new Vec3(1, 0, 0); default -> new Vec3(0, 1, 0);
		};
		Vec3 north = Math.abs(up.y) > 0.9 ? new Vec3(0, 0, 1) : new Vec3(0, 1, 0), east = up.cross(north);
		double u = (site == 1 ? 0.6 : site == 2 ? -0.6 : 0) * focus.radius();
		double v = (site == 3 ? 0.6 : site == 4 ? -0.6 : 0) * focus.radius();
		double rounding = focus.definition.rounding(), core = focus.radius() - rounding;
		double du = Math.copySign(Math.max(0, Math.abs(u) - core), u), dv = Math.copySign(Math.max(0, Math.abs(v) - core), v);
		double surface = Math.sqrt(Math.max(0, rounding * rounding - du * du - dv * dv));
		Vec3 position = up.scale(core + surface).add(east.scale(u)).add(north.scale(v));
		if (rounding > 0) up = up.scale(surface).add(east.scale(du)).add(north.scale(dv)).normalize();
		east = up.cross(north).normalize(); north = east.cross(up).normalize();
		Vec3 eye = focus.space(position.add(up.scale(2)));
		Quaterniond inverse = new Quaterniond(focus.orientation).conjugate();
		Vec3 sun = CelestialSystem.rotate(inverse, simulation.star().position.subtract(eye)).normalize();
		double elevation = sun.dot(up), day = Math.clamp((elevation + 0.12) * 3, 0, 1);
		if (focus.definition.atmosphere()) graphics.fillGradient(getX(), getY(), getRight(), getBottom(),
			rgb(8 + 30 * day, 14 + 76 * day, 27 + 145 * day), rgb(20 + 102 * day, 26 + 138 * day, 40 + 163 * day));
		var look = new Quaterniond().rotationX(pitch - 0.65).rotateY(yaw);
		Vec3 viewUp = CelestialSystem.rotate(look, new Vec3(0, 1, 0));
		double fov = Math.PI * 1.4 / Math.clamp(zoom, 0.7, 8);
		for (int sx = 0; sx < width; sx += 2) {
			double horizontal = (sx / (double) width - 0.5) * fov;
			double horizonAngle = Math.atan2(-(viewUp.x * Math.sin(horizontal) + viewUp.z * Math.cos(horizontal)), viewUp.y);
			int y = (int) (getY() + height * (2.0 / 3 - horizonAngle / Math.PI));
			graphics.fill(getX() + sx, Math.clamp(y, getY(), getBottom()), Math.min(getRight(), getX() + sx + 2), getBottom(),
				rgb(18 + 26 * day, 21 + 26 * day, 25 + 24 * day));
		}
		for (var body : simulation.bodies()) {
			if (body == focus) continue;
			Vec3 delta = CelestialSystem.rotate(inverse, body.position.subtract(eye));
			double distance = delta.length();
			if (delta.dot(up) < -body.definition.outerRadius()) continue;
			Vec3 direction = CelestialSystem.rotate(look, new Vec3(delta.dot(east), delta.dot(up), delta.dot(north)).normalize());
			double horizontal = Math.atan2(direction.x, direction.z), angle = Math.asin(Math.clamp(direction.y, -1, 1));
			if (Math.abs(horizontal) > fov * 0.5) continue;
			double x = getX() + width * (0.5 + horizontal / fov);
			double y = getY() + height * (2.0 / 3 - angle / Math.PI);
			double r = Math.asin(Math.min(1, body.definition.outerRadius() / distance)) * width / fov;
			quads.add(new Quad(new float[] {(float) (x-r), (float) (y-r), (float) (x-r), (float) (y+r),
				(float) (x+r), (float) (y+r), (float) (x+r), (float) (y-r)}, 0xff000000 | body.definition.material().color, distance));
			var point = new Point(x, y, distance);
			markers.put(body.id(), new Marker(point, point, r, body.definition.kind(), false));
		}
		var font = Minecraft.getInstance().font;
		graphics.text(font, font.plainSubstrByWidth(SolarEditorState.text("sky.elevation",
			String.format(java.util.Locale.ROOT, "%.1f", Math.toDegrees(Math.asin(Math.clamp(elevation, -1, 1))))).getString(), width - 12),
			getX() + 6, getY() + 17, 0xffffffff, false);
	}
	private static int rgb(double r, double g, double b) { return 0xff000000 | (int) r << 16 | (int) g << 8 | (int) b; }

	static double solarDay(SolarSimulation simulation, OrbitalBody body) {
		Vec3 radial = simulation.star().position.subtract(body.position);
		Vec3 orbit = radial.cross(simulation.star().velocity.subtract(body.velocity)).scale(1 / Math.max(1e-12, radial.lengthSqr()));
		Vec3 spin = body.spin(); // OrbitalBody.spin is already in the inertial frame.
		double rate = spin.length(), relative = rate < 1e-20 ? orbit.length() : Math.abs(rate - orbit.dot(spin.scale(1 / rate)));
		return relative < 1e-20 ? Double.POSITIVE_INFINITY : 2 * Math.PI / relative;
	}

	private boolean procedural(BodyDefinition body) { return !body.id().equals("home") && !cubeWorlds.contains(body.id()); }

	/** Rounded-cube projection; only procedural bodies use the material generator's height. */
	private Vec3 surfacePoint(BodyDefinition body, Vec3 cube) {
		double core = body.radius() - body.rounding();
		Vec3 nearest = new Vec3(Math.clamp(cube.x, -core, core), Math.clamp(cube.y, -core, core), Math.clamp(cube.z, -core, core));
		Vec3 normal = cube.subtract(nearest).normalize();
		Vec3 point = body.rounding() == 0 ? cube : nearest.add(normal.scale(body.rounding()));
		if (procedural(body)) {
			if (normal.lengthSqr() < 1e-20) {
				double maximum = Math.max(Math.abs(cube.x), Math.max(Math.abs(cube.y), Math.abs(cube.z)));
				normal = new Vec3(Math.abs(cube.x) == maximum ? Math.signum(cube.x) : 0,
					Math.abs(cube.y) == maximum ? Math.signum(cube.y) : 0,
					Math.abs(cube.z) == maximum ? Math.signum(cube.z) : 0).normalize();
			}
			// Generation samples height at the final point, rather than at the unperturbed cube.
			double low = -Math.min(body.radius() * 0.06, 5) * 3, high = -low;
			for (int i = 0; i < 24; i++) {
				double offset = (low + high) * 0.5;
				Vec3 p = point.add(normal.scale(offset));
				double distance = dev.vanadium.cube.CubePlanetMath.roundedCubeDistance(p.x, p.y, p.z, body.radius(), body.rounding());
				double height = dev.vanadium.space.BodyChunkGenerator.height(body, p);
				if (distance > (body.atmosphere() ? Math.max(-1, height) : height)) high = offset;
				else low = offset;
			}
			point = point.add(normal.scale((low + high) * 0.5));
		}
		return point;
	}

	private dev.vanadium.space.simulation.BodyDefinition surfaceBody;
	private Vec3[][] surfaceMesh;

	private void surface(List<Quad> quads, OrbitalBody body) {
		int cells = 12;
		double radius = body.radius();
		Vec3 light = simulation.star().position.subtract(body.position).normalize();
		if (!body.definition.equals(surfaceBody)) {
			surfaceBody = body.definition;
			surfaceMesh = new Vec3[6 * cells * cells][4];
			for (int face = 0; face < 6; face++) for (int u = 0; u < cells; u++) for (int v = 0; v < cells; v++) {
				Vec3[] points = surfaceMesh[(face * cells + u) * cells + v];
				int[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
				for (int i = 0; i < 4; i++) {
					double a = radius * (2 * (u + corners[i][0]) / (double) cells - 1);
					double b = radius * (2 * (v + corners[i][1]) / (double) cells - 1);
					double n = (face % 2 == 0 ? -1 : 1) * radius;
					Vec3 cube = switch (face / 2) { case 0 -> new Vec3(n, a, b); case 1 -> new Vec3(a, n, b); default -> new Vec3(a, b, n); };
					points[i] = surfacePoint(body.definition, cube);
				}
			}
		}
		for (Vec3[] points : surfaceMesh) {
			Vec3 normal = points[1].subtract(points[0]).cross(points[3].subtract(points[0])).normalize();
			if (normal.dot(points[0]) < 0) normal = normal.reverse();
			double shade = 0.18 + 0.82 * Math.max(0, CelestialSystem.rotate(body.orientation, normal).dot(light));
			int color = body.definition.material().color;
			if (procedural(body.definition) && body.definition.atmosphere()
				&& dev.vanadium.space.BodyChunkGenerator.height(body.definition, points[0]) < -1) color = 0x4477aa;
			color = 0xff000000 | (int) (((color >> 16) & 255) * shade) << 16
				| (int) (((color >> 8) & 255) * shade) << 8 | (int) ((color & 255) * shade);
			float[] xy = new float[8]; double depth = 0; boolean visible = true;
			for (int i = 0; i < 4; i++) {
				Point p = project(body.space(points[i]));
				xy[2 * i] = (float) p.x; xy[2 * i + 1] = (float) p.y; depth += p.z;
				visible &= p.z > 0;
			}
			if (visible) quads.add(new Quad(xy, color, depth / 4));
		}
	}

	private Point project(Vec3 point) {
		Vec3 p = CelestialSystem.rotate(camera, point.subtract(center));
		double z = 4 * extent - p.z, perspective = 4 * extent / Math.max(extent * 0.05, z);
		return new Point(getX() + width * 0.5 + p.x * scale * perspective,
			getY() + height * 0.5 - p.y * scale * perspective, z);
	}

	private void cube(List<Quad> quads, OrbitalBody body) {
		double radius = body.radius();
		Vec3[] points = new Vec3[8];
		for (int i = 0; i < 8; i++) points[i] = body.space(new Vec3((i & 1) == 0 ? -radius : radius,
			(i & 2) == 0 ? -radius : radius, (i & 4) == 0 ? -radius : radius));
		int[][] faces = {{0, 4, 6, 2}, {1, 3, 7, 5}, {0, 1, 5, 4}, {2, 6, 7, 3}, {0, 2, 3, 1}, {4, 5, 7, 6}};
		Vec3[] normals = {new Vec3(-1, 0, 0), new Vec3(1, 0, 0), new Vec3(0, -1, 0), new Vec3(0, 1, 0), new Vec3(0, 0, -1), new Vec3(0, 0, 1)};
		Vec3 light = simulation.star().position.subtract(body.position).normalize();
		for (int f = 0; f < faces.length; f++) {
			float[] xy = new float[8];
			double depth = 0;
			for (int i = 0; i < 4; i++) {
				Point p = project(points[faces[f][i]]);
				xy[i * 2] = (float) p.x; xy[i * 2 + 1] = (float) p.y; depth += p.z;
			}
			int color = body.definition.material().color;
			double shade = body == simulation.star() ? 1 : 0.18 + 0.82 * Math.max(0, CelestialSystem.rotate(body.orientation, normals[f]).dot(light));
			color = 0xff000000 | (int) (((color >> 16) & 255) * shade) << 16
				| (int) (((color >> 8) & 255) * shade) << 8 | (int) ((color & 255) * shade);
			quads.add(new Quad(xy, color, depth / 4));
		}
	}

	private static void line(List<Quad> quads, Point a, Point b, int color, double width) {
		double length = Math.hypot(b.x - a.x, b.y - a.y);
		if (length < 0.1 || a.z <= 0 || b.z <= 0) return;
		double nx = (b.y - a.y) / length * width * 0.5, ny = (a.x - b.x) / length * width * 0.5;
		quads.add(new Quad(new float[] {(float) (a.x+nx), (float) (a.y+ny), (float) (b.x+nx), (float) (b.y+ny),
			(float) (b.x-nx), (float) (b.y-ny), (float) (a.x-nx), (float) (a.y-ny)}, color, Math.max(a.z, b.z)));
	}

	@Override public void onClick(MouseButtonEvent event, boolean doubleClick) { clickX = event.x(); clickY = event.y(); }
	@Override protected void onDrag(MouseButtonEvent event, double dx, double dy) {
		if (view != View.SKY && event.hasShiftDown()) {
			pan = pan.add(CelestialSystem.rotate(new Quaterniond(camera).conjugate(), new Vec3(-dx / Math.max(scale, 1e-20), dy / Math.max(scale, 1e-20), 0)));
		} else {
			yaw += dx * 0.01;
			pitch = Math.clamp(pitch + dy * 0.01, view == View.SKY ? -0.8 : -1.5, view == View.SKY ? 2.1 : 1.5);
		}
	}
	@Override public void onRelease(MouseButtonEvent event) {
		if (Math.hypot(event.x() - clickX, event.y() - clickY) > 4) return;
		for (var entry : labelHits.entrySet()) {
			var box = entry.getValue();
			if (event.x() >= box.x && event.x() < box.x + box.width && event.y() >= box.y && event.y() < box.y + box.height) {
				selection.accept(entry.getKey());
				return;
			}
		}
		markers.entrySet().stream().min(Comparator.comparingDouble(e -> e.getValue().distance(event.x(), event.y())))
			.filter(e -> e.getValue().distance(event.x(), event.y()) <= Math.max(9, e.getValue().radius))
			.ifPresent(e -> selection.accept(e.getKey()));
	}
	@Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
		zoom = Math.clamp(zoom * Math.pow(1.2, vertical), view == View.SKY ? 0.7 : 0.01, view == View.SKY ? 8 : 100000);
		return true;
	}
	@Override public boolean keyPressed(KeyEvent event) {
		double dx = 0, dy = 0;
		switch (event.key()) {
			case InputConstants.KEY_LEFT -> dx = -8; case InputConstants.KEY_RIGHT -> dx = 8;
			case InputConstants.KEY_UP -> dy = -8; case InputConstants.KEY_DOWN -> dy = 8;
			case InputConstants.KEY_EQUALS, InputConstants.KEY_ADD -> { mouseScrolled(0, 0, 0, 1); return true; }
			case InputConstants.KEY_MINUS -> { mouseScrolled(0, 0, 0, -1); return true; }
			default -> { return super.keyPressed(event); }
		}
		if (view != View.SKY && event.hasShiftDown())
			pan = pan.add(CelestialSystem.rotate(new Quaterniond(camera).conjugate(), new Vec3(-dx / Math.max(scale, 1e-20), dy / Math.max(scale, 1e-20), 0)));
		else { yaw += dx * 0.01; pitch = Math.clamp(pitch + dy * 0.01, view == View.SKY ? -0.8 : -1.5, view == View.SKY ? 2.1 : 1.5); }
		return true;
	}
	@Override protected void updateWidgetNarration(NarrationElementOutput output) { defaultButtonNarrationText(output); }

	private record Geometry(Matrix3x2fc pose, float[] points, int[] colors, @Nullable ScreenRectangle scissorArea,
			@Nullable ScreenRectangle bounds) implements GuiElementRenderState {
		@Override public RenderPipeline pipeline() { return RenderPipelines.GUI; }
		@Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
		@Override public void buildVertices(VertexConsumer vertices) {
			for (int q = 0; q < colors.length; q++) {
				double area = 0;
				for (int i = 0; i < 4; i++) { int n = (i + 1) % 4; area += points[q * 8 + i * 2] * points[q * 8 + n * 2 + 1] - points[q * 8 + n * 2] * points[q * 8 + i * 2 + 1]; }
				for (int k = 0; k < 4; k++) {
					int i = area < 0 ? k : 3 - k;
					vertices.addVertexWith2DPose(pose, points[q * 8 + i * 2], points[q * 8 + i * 2 + 1]).setColor(colors[q]);
				}
			}
		}
	}
}
