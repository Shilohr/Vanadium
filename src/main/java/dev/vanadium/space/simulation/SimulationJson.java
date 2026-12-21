package dev.vanadium.space.simulation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

import java.util.ArrayList;

/** Versioned bounded wire/save representation shared by editor presets, generator settings and live snapshots. */
public final class SimulationJson {
	public static final int MAX_BYTES = 4 * 1024 * 1024;
	private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
	private SimulationJson() {}

	public static String writeBody(BodyDefinition definition) { return GSON.toJson(body(definition)); }
	public static BodyDefinition readBody(String json) { return body(JsonParser.parseString(json).getAsJsonObject()); }

	public static String write(SystemDefinition system) {
		return GSON.toJson(json(system));
	}

	private static JsonObject json(SystemDefinition system) {
		var root = new JsonObject();
		root.addProperty("version", 1);
		var bodies = new JsonArray();
		system.bodies().forEach(body -> bodies.add(body(body)));
		root.add("bodies", bodies);
		return root;
	}

	public static SystemDefinition definition(String text) {
		if (text.length() > MAX_BYTES) throw new IllegalArgumentException("Solar system exceeds definition limit");
		var root = JsonParser.parseString(text).getAsJsonObject();
		checkVersion(root);
		var result = new ArrayList<BodyDefinition>();
		for (var json : root.getAsJsonArray("bodies")) result.add(body(json.getAsJsonObject()));
		return new SystemDefinition(result);
	}

	public static String write(SolarSimulation simulation) {
		return GSON.toJson(json(simulation));
	}

	public static JsonObject json(SolarSimulation simulation) {
		var root = current(simulation);
		var events = new JsonArray();
		for (var impact : simulation.events()) events.add(event(impact));
		root.add("events", events);
		return root;
	}

	static JsonObject current(SolarSimulation simulation) {
		var root = new JsonObject();
		root.addProperty("version", 1);
		root.addProperty("ticks", simulation.ticks());
		root.addProperty("sequence", simulation.sequence());
		root.add("initial", json(simulation.initial()));
		var bodies = new JsonArray();
		simulation.bodies().forEach(body -> bodies.add(state(body)));
		root.add("bodies", bodies);
		return root;
	}

	static JsonObject event(ImpactEvent event) {
		var e = new JsonObject();
		e.addProperty("sequence", event.sequence());
		e.addProperty("ticks", event.ticks());
		e.addProperty("outcome", event.outcome().name());
		e.addProperty("energy", event.dissipatedEnergy());
		var sources = new JsonArray();
		event.sources().forEach(b -> sources.add(state(b)));
		e.add("sources", sources);
		var remnants = new JsonArray();
		event.remnants().forEach(b -> remnants.add(state(b)));
		e.add("remnants", remnants);
		return e;
	}

	public static SolarSimulation simulation(String text) {
		return simulation(JsonParser.parseString(text).getAsJsonObject());
	}

	public static SolarSimulation simulation(JsonObject root) {
		checkVersion(root);
		var simulation = new SolarSimulation(definition(root.get("initial").toString()));
		var bodies = new ArrayList<OrbitalBody>();
		for (var json : root.getAsJsonArray("bodies")) bodies.add(state(json.getAsJsonObject()));
		var events = new ArrayList<ImpactEvent>();
		for (var json : root.getAsJsonArray("events")) {
			var e = json.getAsJsonObject();
			var sources = new ArrayList<OrbitalBody>();
			var remnants = new ArrayList<OrbitalBody>();
			e.getAsJsonArray("sources").forEach(b -> sources.add(state(b.getAsJsonObject())));
			e.getAsJsonArray("remnants").forEach(b -> remnants.add(state(b.getAsJsonObject())));
			events.add(new ImpactEvent(e.get("sequence").getAsLong(), number(e, "ticks"),
				ImpactEvent.Outcome.valueOf(e.get("outcome").getAsString()), sources, remnants, number(e, "energy")));
		}
		simulation.restore(number(root, "ticks"), root.get("sequence").getAsLong(), bodies, events);
		return simulation;
	}

	private static void checkVersion(JsonObject root) {
		if (root.get("version").getAsInt() != 1) throw new IllegalArgumentException("Unsupported solar system version");
	}

	private static JsonObject body(BodyDefinition b) {
		var json = new JsonObject();
		json.addProperty("id", b.id());
		json.addProperty("name", b.name());
		json.addProperty("kind", b.kind().name());
		json.addProperty("parent", b.parent());
		json.addProperty("radius", b.radius());
		json.addProperty("rounding", b.rounding());
		json.addProperty("mass", b.mass());
		json.addProperty("seed", b.seed());
		json.addProperty("material", b.material().name());
		json.add("position", vector(b.position()));
		json.add("velocity", vector(b.velocity()));
		json.add("spin", vector(b.spin()));
		json.add("orientation", quaternion(b.orientation()));
		return json;
	}

	static BodyDefinition body(JsonObject b) {
		return new BodyDefinition(b.get("id").getAsString(), b.get("name").getAsString(),
			BodyDefinition.Kind.valueOf(b.get("kind").getAsString()), b.get("parent").getAsString(),
			number(b, "radius"), number(b, "rounding"), number(b, "mass"), b.get("seed").getAsLong(),
			BodyDefinition.Material.valueOf(b.get("material").getAsString()), vector(b, "position"), vector(b, "velocity"),
			vector(b, "spin"), quaternion(b, "orientation"));
	}

	private static JsonObject state(OrbitalBody b) {
		var json = new JsonObject();
		json.add("definition", body(b.definition));
		json.add("position", vector(b.position));
		json.add("velocity", vector(b.velocity));
		json.add("momentum", vector(b.angularMomentum));
		json.add("orientation", quaternion(b.orientation));
		json.addProperty("heat", b.heat);
		json.addProperty("bound_ticks", b.boundTicks);
		json.addProperty("slot", b.terrainSlot);
		var composition = new JsonObject();
		b.composition.forEach((material, mass) -> composition.addProperty(material.name(), mass));
		json.add("composition", composition);
		return json;
	}

	private static OrbitalBody state(JsonObject json) {
		var b = new OrbitalBody(body(json.getAsJsonObject("definition")));
		b.position = vector(json, "position");
		b.velocity = vector(json, "velocity");
		b.angularMomentum = vector(json, "momentum");
		b.orientation = quaternion(json, "orientation");
		b.heat = number(json, "heat");
		b.boundTicks = json.has("bound_ticks") ? number(json, "bound_ticks") : 0;
		b.terrainSlot = json.get("slot").getAsInt();
		if (json.has("composition")) {
			b.composition.clear();
			for (var entry : json.getAsJsonObject("composition").entrySet()) {
				double mass = entry.getValue().getAsDouble();
				if (!Double.isFinite(mass) || mass < 0) throw new IllegalArgumentException("Invalid composition");
				b.composition.put(BodyDefinition.Material.valueOf(entry.getKey()), mass);
			}
			if (Math.abs(b.composition.values().stream().mapToDouble(Double::doubleValue).sum() - b.mass()) > b.mass() * 1e-10)
				throw new IllegalArgumentException("Composition mass mismatch");
		}
		if (b.heat < 0 || b.terrainSlot < -1 || b.terrainSlot >= SystemDefinition.TERRAIN_SLOTS)
			throw new IllegalArgumentException("Invalid body state");
		return b;
	}

	private static JsonArray vector(Vec3 v) {
		var a = new JsonArray(); a.add(v.x); a.add(v.y); a.add(v.z); return a;
	}
	private static Vec3 vector(JsonObject json, String key) {
		var a = json.getAsJsonArray(key);
		if (a.size() != 3) throw new IllegalArgumentException("Invalid vector");
		var v = new Vec3(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble());
		if (!BodyDefinition.finite(v)) throw new IllegalArgumentException("Non-finite vector");
		return v;
	}
	private static JsonArray quaternion(Quaterniond q) {
		var a = new JsonArray(); a.add(q.x); a.add(q.y); a.add(q.z); a.add(q.w); return a;
	}
	private static Quaterniond quaternion(JsonObject json, String key) {
		var a = json.getAsJsonArray(key);
		if (a.size() != 4) throw new IllegalArgumentException("Invalid rotation");
		var q = new Quaterniond(a.get(0).getAsDouble(), a.get(1).getAsDouble(), a.get(2).getAsDouble(), a.get(3).getAsDouble());
		if (!BodyDefinition.finite(q.x, q.y, q.z, q.w) || q.lengthSquared() < 1e-20)
			throw new IllegalArgumentException("Invalid rotation");
		// Preserve already-unit saved rotations bit-for-bit; repeated normalization changes deterministic replay.
		if (Math.abs(q.lengthSquared() - 1) > 1e-12) q.normalize();
		return q;
	}
	private static double number(JsonObject json, String key) {
		double value = json.get(key).getAsDouble();
		if (!Double.isFinite(value)) throw new IllegalArgumentException("Non-finite " + key);
		return value;
	}
}
