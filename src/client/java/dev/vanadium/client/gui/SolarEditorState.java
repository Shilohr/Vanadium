package dev.vanadium.client.gui;

import dev.vanadium.space.CelestialSystem;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.space.simulation.SystemDefinition;
import dev.vanadium.worldgen.CubeSettings;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/** Unapplied text belongs to a body and field, never to a widget or a prediction. */
final class SolarEditorState {
	enum Field {
		NAME(0), SIZE(0), ROUNDING(0), GRAVITY(0),
		DISTANCE(1), X(1), Y(1), Z(1), VX(1), VY(1), VZ(1),
		PERIOD(2), TILT(2), LONGITUDE(2), PHASE(2);
		final int page;
		Field(int page) { this.page = page; }
		String key() { return name().toLowerCase(java.util.Locale.ROOT); }
		Component label(boolean cube) { return text("field." + (this == SIZE && cube ? "diameter" : key())); }
	}
	record Problem(String body, Field field, Component message) {}
	/** An ID can be reused after removal. Only Undo/Redo brings back the same editor session. */
	static final class WorldKey {}
	private record Slot(WorldKey key, WorldDraft draft) {
		Slot(WorldDraft draft) { this(new WorldKey(), draft); }
		Slot sync(BodyDefinition body) { return new Slot(key, draft.sync(body)); }
	}
	private record Snapshot(SystemDefinition definition, Map<String, Map<Field, String>> pending, Map<String, Slot> worlds) {}
	private record Redo(Snapshot snapshot, boolean discardedText) {}
	private static final int HISTORY_LIMIT = 100;
	private SystemDefinition definition;
	private final Map<String, Slot> worlds = new LinkedHashMap<>();
	private final Map<String, Map<Field, String>> pending = new LinkedHashMap<>();
	private final ArrayDeque<Snapshot> undo = new ArrayDeque<>();
	private final ArrayDeque<Redo> redo = new ArrayDeque<>();
	private final List<Problem> problems = new ArrayList<>();

	SolarEditorState(SystemDefinition definition) { this.definition = definition; }
	SystemDefinition definition() { return definition; }
	boolean hasWorld(String id) { return worlds.containsKey(id); }
	boolean cubeSize(String id) { return id.equals("home") || hasWorld(id); }
	WorldKey worldKey(String id) { return worlds.get(id).key(); }
	WorldDraft world(String id) { return worlds.get(id).draft(); }
	void initializeWorlds(WorldDraft home, Map<String, CubeSettings> planets) {
		worlds.put("home", new Slot(home));
		for (var body : definition.bodies()) {
			var settings = planets.get(body.id());
			if (settings != null && body.kind() == BodyDefinition.Kind.PLANET && !body.id().equals("home"))
				worlds.put(body.id(), new Slot(WorldDraft.planet(settings, body)));
		}
	}
	Map<String, CubeSettings> planetSettings() {
		var planets = new LinkedHashMap<String, CubeSettings>();
		worlds.forEach((id, slot) -> { if (!id.equals("home")) planets.put(id, slot.draft().settings()); });
		return Map.copyOf(planets);
	}
	void world(String id, WorldDraft next) {
		var slot = worlds.get(id);
		if (next.equals(slot.draft())) return;
		push(undo, snapshot()); redo.clear();
		if (next.seed() != slot.draft().seed()) {
			if (id.equals("home")) {
				definition = definition.withSeed(next.seed());
				worlds.replaceAll((key, other) -> other.sync(definition.body(key)));
			} else definition = definition.replace(definition.body(id).withSeed(next.seed()));
		}
		worlds.put(id, new Slot(slot.key(), next));
	}
	private void reconcileWorlds(SystemDefinition next) {
		if (worlds.isEmpty()) return;
		worlds.keySet().removeIf(id -> next.bodies().stream().noneMatch(b -> b.id().equals(id)));
		for (var body : next.bodies()) {
			if (body.kind() != BodyDefinition.Kind.PLANET) continue;
			var world = worlds.get(body.id());
			if (world != null) worlds.put(body.id(), world.sync(body));
			// Reopening a legacy system must not silently convert existing procedural bodies.
			else if (definition.bodies().stream().noneMatch(b -> b.id().equals(body.id())))
				worlds.put(body.id(), new Slot(WorldDraft.planet(CubeSettings.DEFAULT, body)));
		}
	}
	List<Problem> problems() { return List.copyOf(problems); }
	boolean dirty() { return !pending.isEmpty(); }
	boolean dirty(String id) { return pending.containsKey(id); }
	boolean canUndo() { return dirty() || !undo.isEmpty(); }
	boolean canRedo() { return !redo.isEmpty(); }
	int pendingCount() { return pending.values().stream().mapToInt(Map::size).sum(); }
	static Component text(String key, Object... args) { return Component.translatable("vanadium_worlds.solar." + key, args); }
	static String number(double value) {
		return value == Math.rint(value) && Math.abs(value) < 1e15 ? Long.toString((long) value) : Double.toString(value);
	}

	String value(String id, Field field) {
		return pending.getOrDefault(id, Map.of()).getOrDefault(field, original(definition, id, field));
	}
	String bodyLabel(String id) {
		String name = value(id, Field.NAME);
		if (!id.equals("home")) return name;
		String overworld = text("starting_world").getString();
		if (name.isBlank()) return overworld;
		return name.strip().equalsIgnoreCase(overworld) ? name : name + " · " + overworld;
	}
	void edit(String id, Field field, String value) {
		if (value.equals(value(id, field))) return;
		redo.clear();
		if (value.equals(original(definition, id, field))) {
			var edits = pending.get(id);
			if (edits != null) {
				edits.remove(field);
				if (edits.isEmpty()) pending.remove(id);
			}
		} else pending.computeIfAbsent(id, key -> new EnumMap<>(Field.class)).put(field, value);
		problems.removeIf(problem -> problem.body.equals(id) && problem.field == field);
	}

	private String original(SystemDefinition system, String id, Field field) {
		var b = system.body(id);
		Vec3 origin = b.parent().isEmpty() ? Vec3.ZERO : system.body(b.parent()).position();
		Vec3 velocity = b.parent().isEmpty() ? Vec3.ZERO : system.body(b.parent()).velocity();
		Vec3 p = b.position().subtract(origin), v = b.velocity().subtract(velocity);
		Vec3 spin = b.spin();
		double angular = Math.hypot(Math.hypot(spin.x, spin.y), spin.z);
		Vec3 pole = orbitAxis(system, b), u = tangent(pole);
		Vec3 axis = angular == 0 ? pole : CelestialSystem.rotate(b.orientation(), CelestialSystem.unit(spin));
		if (field == Field.NAME) return b.name();
		double value = switch (field) {
			case SIZE -> cubeSize(id) ? b.radius() / 8 : b.radius();
			case ROUNDING -> b.rounding();
			case GRAVITY -> b.surfaceGravity();
			case DISTANCE -> p.length();
			case X -> p.x; case Y -> p.y; case Z -> p.z;
			case VX -> v.x; case VY -> v.y; case VZ -> v.z;
			case PERIOD -> angular == 0 ? 0 : 2 * Math.PI / angular;
			case TILT -> Math.toDegrees(Math.acos(Math.clamp(axis.dot(pole), -1, 1)));
			case LONGITUDE -> Math.toDegrees(Math.atan2(axis.dot(pole.cross(u)), axis.dot(u)));
			case PHASE -> Math.toDegrees(phase(b.orientation(), axis));
			default -> throw new IllegalStateException();
		};
		// Recover whole ticks and degrees lost to spin-vector roundoff (e.g. 47999.99999999999).
		if (field.page == 2 && Math.abs(value - Math.rint(value)) <= Math.min(1e-9, 8 * Math.ulp(value))) {
			value = Math.rint(value);
			if (field == Field.PHASE && value == 360) value = 0;
		}
		return number(value);
	}

	/** Phase of a body-fixed meridian around the inertial spin axis, in [0, 2π). */
	static double phase(Quaterniond orientation, Vec3 axis) {
		Vec3 localAxis = CelestialSystem.rotate(new Quaterniond(orientation).conjugate(), axis);
		Vec3 meridian = CelestialSystem.rotate(orientation, Math.abs(localAxis.x) < 0.95 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0));
		Vec3 u = tangent(axis);
		double angle = Math.atan2(meridian.dot(axis.cross(u)), meridian.dot(u));
		return (angle + Math.PI * 2) % (Math.PI * 2);
	}

	static double homeRoundingMaximum(double radius) { return Math.min(96, radius - 1); }
	double roundingMaximum(String id) {
		double radius = definition.body(id).radius();
		try {
			double size = Double.parseDouble(value(id, Field.SIZE).strip());
			if (Double.isFinite(size) && size >= (cubeSize(id) ? 7 : 3))
				radius = cubeSize(id) ? size * 8 : size;
		} catch (NumberFormatException ignored) {}
		return cubeSize(id) ? homeRoundingMaximum(radius) : radius;
	}

	/** Validate every pending body, in parent order; commit once or leave everything intact. */
	boolean apply() { return change(UnaryOperator.identity()); }
	boolean change(UnaryOperator<SystemDefinition> action) {
		problems.clear();
		SystemDefinition next = definition;
		for (var body : ordered(definition)) {
			if (!pending.containsKey(body.id())) continue;
			try { next = applyBody(next, body.id()); }
			catch (Invalid ignored) { /* Keep collecting field errors without changing the configured draft. */ }
			catch (IllegalArgumentException error) { problems.add(new Problem(body.id(), Field.SIZE, text("error.values"))); }
		}
		if (!problems.isEmpty()) return false;
		try { next = action.apply(next.fitMoonsAfterResize(definition)); }
		catch (IllegalArgumentException error) {
			problems.add(new Problem("", null, text("error.action")));
			return false;
		}
		if (!next.equals(definition)) {
			push(undo, new Snapshot(definition, Map.of(), Map.copyOf(worlds)));
			redo.clear();
			reconcileWorlds(next);
			definition = next;
		}
		pending.clear();
		return true;
	}

	private BodyDefinition validateProperties(SystemDefinition system, String id) {
		var b = system.body(id);
		String name = value(id, Field.NAME);
		if (name.isBlank()) fail(id, Field.NAME, "error.name");
		double size = numeric(id, Field.SIZE);
		boolean cube = cubeSize(id);
		double min = cube ? 7 : 3, max = b.kind() == BodyDefinition.Kind.STAR ? 1e12 : cube ? 62500 : 500000;
		if (size < min || size > max || cube && size != Math.rint(size))
			fail(id, Field.SIZE, cube ? "error.diameter" : "error.range", number(min), number(max));
		double radius = cube ? size * 8 : size;
		double rounding = numeric(id, Field.ROUNDING);
		if (cube && (rounding < 2 || rounding > homeRoundingMaximum(radius) || rounding != Math.rint(rounding)))
			fail(id, Field.ROUNDING, "error.home_rounding", number(homeRoundingMaximum(radius)));
		if (rounding < 0 || rounding > radius) fail(id, Field.ROUNDING, "error.range", "0", number(radius));
		double gravity = numeric(id, Field.GRAVITY);
		if (gravity <= 0 || gravity * radius * radius > 1e30) fail(id, Field.GRAVITY, "error.gravity");
		var edits = pending.get(id);
		double mass = edits.containsKey(Field.SIZE) || edits.containsKey(Field.GRAVITY) ? gravity * radius * radius : b.mass();
		return new BodyDefinition(id, name, b.kind(), b.parent(), radius, rounding, mass, b.seed(), b.material(),
			b.position(), b.velocity(), b.spin(), b.orientation());
	}

	private SystemDefinition applyBody(SystemDefinition system, String id) {
		var edits = pending.get(id);
		var b = system.body(id);
		if (edits.keySet().stream().anyMatch(field -> field.page == 0)) {
			b = validateProperties(system, id);
			system = system.replace(b);
		}
		if (edits.keySet().stream().anyMatch(field -> field.page == 1)) {
			Vec3 origin = b.parent().isEmpty() ? Vec3.ZERO : system.body(b.parent()).position();
			Vec3 pv = b.parent().isEmpty() ? Vec3.ZERO : system.body(b.parent()).velocity();
			Vec3 p = new Vec3(numeric(id, Field.X), numeric(id, Field.Y), numeric(id, Field.Z));
			double distance = numeric(id, Field.DISTANCE);
			if (distance < 0) fail(id, Field.DISTANCE, "error.distance");
			// Distance is a radial constraint only when explicitly edited; Cartesian-only edits stay Cartesian.
			if (edits.containsKey(Field.DISTANCE)) p = (p.lengthSqr() < 1e-20 ? new Vec3(1, 0, 0) : p.normalize()).scale(distance);
			b = b.withMotion(origin.add(p), pv.add(numeric(id, Field.VX), numeric(id, Field.VY), numeric(id, Field.VZ)), b.spin(), b.orientation());
			system = system.relocate(b);
		}
		if (edits.keySet().stream().anyMatch(field -> field.page == 2)) {
			double period = numeric(id, Field.PERIOD), tilt = numeric(id, Field.TILT);
			if (period < 0 || period > 0 && period < 1) fail(id, Field.PERIOD, "error.period");
			if (tilt < 0 || tilt > 180) fail(id, Field.TILT, "error.range", "0", "180");
			double longitude = Math.toRadians(numeric(id, Field.LONGITUDE));
			tilt = Math.toRadians(tilt);
			Vec3 pole = orbitAxis(system, b), u = tangent(pole), v = pole.cross(u);
			Vec3 axis = pole.scale(Math.cos(tilt)).add(u.scale(Math.sin(tilt) * Math.cos(longitude))).add(v.scale(Math.sin(tilt) * Math.sin(longitude)));
			var q = b.orientation();
			if (edits.containsKey(Field.PHASE)) {
				double angle = Math.toRadians(numeric(id, Field.PHASE) % 360);
				Vec3 reference = period == 0 ? pole : axis;
				q.premul(new Quaterniond().rotationAxis(angle - phase(q, reference), reference.x, reference.y, reference.z));
			}
			b = b.withMotion(b.position(), b.velocity(), CelestialSystem.rotate(new Quaterniond(q).conjugate(),
				axis.scale(period == 0 ? 0 : 2 * Math.PI / period)), q);
			system = system.replace(b);
		}
		return system;
	}

	private double numeric(String id, Field field) {
		try {
			double result = Double.parseDouble(value(id, field).strip());
			if (Double.isFinite(result)) {
				// Avoid overflow in vector lengths and normalization before the simulation can validate a body.
				if (field.page == 1 && Math.abs(result) > 1e15) fail(id, field, "error.range", "-1e15", "1e15");
				return result;
			}
		} catch (NumberFormatException ignored) {}
		fail(id, field, "error.number");
		throw new AssertionError();
	}
	private void fail(String body, Field field, String key, Object... args) {
		problems.add(new Problem(body, field, text(key, args)));
		throw new Invalid();
	}
	private static final class Invalid extends RuntimeException {}

	void reset(String id) {
		if (!dirty(id)) return;
		push(undo, snapshot());
		pending.remove(id); problems.clear(); redo.clear();
	}
	void undo() {
		if (dirty()) {
			push(redo, new Redo(snapshot(), true)); pending.clear(); problems.clear();
		} else if (!undo.isEmpty()) {
			push(redo, new Redo(snapshot(), false)); restore(undo.removeLast());
		}
	}
	void redo() {
		if (redo.isEmpty()) return;
		var next = redo.removeLast();
		if (!next.discardedText()) push(undo, snapshot());
		restore(next.snapshot());
	}
	private Snapshot snapshot() {
		var copy = new LinkedHashMap<String, Map<Field, String>>();
		pending.forEach((id, edits) -> copy.put(id, Map.copyOf(edits)));
		return new Snapshot(definition, copy, Map.copyOf(worlds));
	}
	private void restore(Snapshot snapshot) {
		definition = snapshot.definition;
		worlds.clear();
		worlds.putAll(snapshot.worlds);
		pending.clear();
		snapshot.pending.forEach((id, edits) -> {
			var copy = new EnumMap<Field, String>(Field.class); copy.putAll(edits); pending.put(id, copy);
		});
		problems.clear();
	}
	private static <T> void push(ArrayDeque<T> stack, T snapshot) {
		if (stack.size() == HISTORY_LIMIT) stack.removeFirst();
		stack.addLast(snapshot);
	}

	static List<BodyDefinition> ordered(SystemDefinition system) {
		var result = new ArrayList<BodyDefinition>();
		for (var root : system.roots()) append(system, root, result);
		return result;
	}
	private static void append(SystemDefinition system, BodyDefinition body, List<BodyDefinition> result) {
		result.add(body);
		for (var child : system.bodies()) if (child.parent().equals(body.id())) append(system, child, result);
	}
	static Vec3 orbitAxis(SystemDefinition system, BodyDefinition body) {
		if (body.parent().isEmpty()) return CelestialSystem.AXIS;
		var parent = system.body(body.parent());
		Vec3 axis = body.position().subtract(parent.position()).cross(body.velocity().subtract(parent.velocity()));
		return axis.lengthSqr() == 0 ? CelestialSystem.AXIS : CelestialSystem.unit(axis);
	}
	private static Vec3 tangent(Vec3 axis) {
		return axis.cross(Math.abs(axis.y) < 0.9 ? new Vec3(0, 1, 0) : new Vec3(1, 0, 0)).normalize();
	}
	static SystemDefinition circular(SystemDefinition system, String id) {
		var b = system.body(id); var parent = system.body(b.parent());
		Vec3 radial = b.position().subtract(parent.position());
		if (radial.lengthSqr() < 1e-12) throw new IllegalArgumentException();
		Vec3 axis = CelestialSystem.AXIS;
		if (Math.abs(radial.normalize().dot(axis)) > 0.99) axis = new Vec3(0, 0, 1);
		Vec3 tangent = axis.cross(radial).normalize().scale(-Math.sqrt((b.mass() + parent.mass()) / radial.length()));
		return system.relocate(b.withMotion(b.position(), parent.velocity().add(tangent), b.spin(), b.orientation()));
	}
	static SystemDefinition tidalLock(SystemDefinition system, String id) {
		var b = system.body(id); var parent = system.body(b.parent());
		Vec3 radial = b.position().subtract(parent.position()), omega = radial.cross(b.velocity().subtract(parent.velocity())).scale(1 / Math.max(1e-12, radial.lengthSqr()));
		Vec3 north = CelestialSystem.unit(omega);
		if (north.equals(Vec3.ZERO)) throw new IllegalArgumentException();
		Vec3 up = CelestialSystem.unit(radial).reverse(), side = up.cross(north).normalize();
		var q = new Quaterniond().setFromNormalized(new Matrix3d(side.x, side.y, side.z, up.x, up.y, up.z, north.x, north.y, north.z));
		return system.replace(b.withMotion(b.position(), b.velocity(), CelestialSystem.rotate(new Quaterniond(q).conjugate(), omega), q));
	}
}
