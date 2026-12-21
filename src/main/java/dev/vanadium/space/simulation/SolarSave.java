package dev.vanadium.space.simulation;

import com.google.gson.JsonObject;
import com.google.gson.stream.JsonWriter;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Server-thread writer for one world. Only immutable impact receipts survive between saves. */
public final class SolarSave {
	private record Receipt(ImpactEvent event, byte[] json) {
		Receipt(ImpactEvent event) {
			this(event, SimulationJson.event(event).toString().getBytes(StandardCharsets.UTF_8));
		}
	}

	private final ArrayList<Receipt> receipts = new ArrayList<>();

	public void write(Path staging, JsonObject metadata, SolarSimulation simulation) throws IOException {
		try (var bytes = new BufferedOutputStream(Files.newOutputStream(staging), 64 * 1024);
				var out = new JsonWriter(new OutputStreamWriter(bytes, StandardCharsets.UTF_8))) {
			fields(out.beginObject(), metadata);
			fields(out.name("simulation").beginObject(), SimulationJson.current(simulation));
			out.name("events").beginArray();
			// Write the entire array interior as pre-encoded UTF-8 between Gson's delimiters.
			out.flush();
			writeEvents(bytes, simulation.events());
			out.endArray().endObject().endObject();
		}
	}

	private void writeEvents(OutputStream out, List<ImpactEvent> events) throws IOException {
		if (events.size() < receipts.size()) receipts.subList(events.size(), receipts.size()).clear();
		for (int i = 0; i < events.size(); i++) {
			var event = events.get(i);
			// A restored checkpoint can replace receipts without changing their sequence numbers.
			if (i == receipts.size()) receipts.add(new Receipt(event));
			else if (receipts.get(i).event() != event) receipts.set(i, new Receipt(event));
			if (i > 0) out.write(',');
			out.write(receipts.get(i).json());
		}
	}

	private static void fields(JsonWriter out, JsonObject fields) throws IOException {
		for (var entry : fields.entrySet()) out.name(entry.getKey()).jsonValue(entry.getValue().toString());
	}
}
