package dev.vanadium.migration;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import net.minecraft.resources.Identifier;

/** Exact legacy registry names. Safe to initialize while Minecraft creates its registry keys. */
public final class LegacyIds {
	public static final String NAMESPACE = "vanadium_worlds";
	/** A world-generation salt, not a resource name: changing it would change existing terrain. */
	public static final Identifier CORE_PATCHES_SEED = Identifier.fromNamespaceAndPath("cubism", "core_patches");
	private static final Map<String, Set<String>> PATHS = load();

	private LegacyIds() {}

	private static Map<String, Set<String>> load() {
		Map<String, Set<String>> paths = new HashMap<>();
		try (var input = LegacyIds.class.getResourceAsStream("/vanadium-legacy-ids.txt")) {
			if (input == null) throw new IllegalStateException("Missing legacy registry inventory");
			try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
				for (String line; (line = reader.readLine()) != null;) {
					if (line.isBlank() || line.startsWith("#")) continue;
					String[] pair = line.split(" ", 2);
					if (pair.length != 2) throw new IllegalStateException("Invalid legacy registry inventory: " + line);
					paths.computeIfAbsent(pair[0], ignored -> new HashSet<>()).add(pair[1]);
				}
			}
		} catch (java.io.IOException e) {
			throw new ExceptionInInitializerError(e);
		}
		paths.replaceAll((key, values) -> Set.copyOf(values));
		return Map.copyOf(paths);
	}

	public static Identifier canonical(Identifier registry, Identifier id) {
		if (id == null || !id.getNamespace().equals("cubism") || !registry.getNamespace().equals("minecraft")) return id;
		return PATHS.getOrDefault(registry.getPath(), Set.of()).contains(id.getPath())
			? Identifier.fromNamespaceAndPath(NAMESPACE, id.getPath()) : id;
	}

	public static String canonical(String registry, String value) {
		Identifier id = Identifier.tryParse(value);
		if (id == null) return value;
		Identifier mapped = canonical(Identifier.withDefaultNamespace(registry), id);
		return mapped.equals(id) ? value : mapped.toString();
	}
}
