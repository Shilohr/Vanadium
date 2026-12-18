package dev.vanadium.space.simulation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/** Disambiguate a 0.5.5 remnant before its pending impact is replayed. Never rename the configured body or its terrain. */
public final class PendingImpactIds {
	private PendingImpactIds() {}

	private record Rename(JsonObject birth, JsonObject live, String id) {}

	public static Set<String> repair(JsonObject simulation, long applied) {
		if (simulation.get("sequence").getAsLong() <= applied) return Set.of();
		var reserved = new HashMap<String, BodyDefinition>();
		for (var entry : simulation.getAsJsonObject("initial").getAsJsonArray("bodies")) {
			if (!entry.getAsJsonObject().get("id").getAsString().startsWith("impact_")) continue;
			var body = SimulationJson.body(entry.getAsJsonObject());
			reserved.put(body.id(), body);
		}
		if (reserved.isEmpty()) return Set.of();
		var renames = new ArrayList<Rename>();
		var laterSources = new HashSet<String>();
		var events = simulation.getAsJsonArray("events");
		for (int e = events.size() - 1; e >= 0; e--) {
			var event = events.get(e).getAsJsonObject();
			long sequence = event.get("sequence").getAsLong();
			if (sequence <= applied) break;
			var remnants = event.getAsJsonArray("remnants");
			var sources = event.getAsJsonArray("sources");
			for (int i = 0; i < remnants.size(); i++) {
				var birth = definition(remnants.get(i));
				String id = birth.get("id").getAsString();
				if (!reserved.containsKey(id) || !id.equals("impact_" + sequence + "_" + i)) continue;
				var born = SimulationJson.body(birth);
				// A bounce copies its source definition unchanged. It didn't allocate this ID.
				if (event.get("outcome").getAsString().equals("HIT_AND_RUN") && sources.asList().stream()
					.anyMatch(s -> SimulationJson.body(definition(s)).equals(born))) continue;
				// The old solver removed sources by ID. A later contact may already have consumed both bodies.
				if (laterSources.contains(id)) throw ambiguous(id);
				var live = matchingRemnant(simulation.getAsJsonArray("bodies"), born, reserved.get(id));
				renames.add(new Rename(birth, live, CollisionModel.remnantId(sequence, i, reserved.keySet())));
			}
			for (var source : sources) laterSources.add(definition(source).get("id").getAsString());
		}
		var shared = new HashSet<String>();
		for (var rename : renames) {
			shared.add(rename.birth.get("id").getAsString());
			rename.birth.addProperty("id", rename.id);
			rename.live.addProperty("id", rename.id);
		}
		return shared;
	}

	private static JsonObject matchingRemnant(JsonArray states, BodyDefinition birth, BodyDefinition original) {
		JsonObject match = null;
		for (var state : states) {
			var live = definition(state);
			if (!birth.id().equals(live.get("id").getAsString())) continue;
			var body = SimulationJson.body(live);
			if (body.equals(original)) continue;
			if (match != null || !body.equals(birth)) throw ambiguous(birth.id());
			match = live;
		}
		if (match == null) throw ambiguous(birth.id());
		return match;
	}

	private static JsonObject definition(JsonElement state) { return state.getAsJsonObject().getAsJsonObject("definition"); }

	private static IllegalArgumentException ambiguous(String id) {
		return new IllegalArgumentException("Cannot distinguish pending impact body " + id + " from its saved history");
	}
}
