package dev.vanadium.migration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ConfigMigration {
	private ConfigMigration() {}

	public static void prepare(Path config) {
		file(config, "client.properties");
		file(config, "presets.json");
	}

	public static Path file(Path config, String suffix) {
		Path target = config.resolve("vanadium-" + suffix);
		if (!Files.exists(config.resolve("cubism-" + suffix)) && !Files.exists(config.resolve(".vanadium-migration/v1"))) return target;
		try (MigrationFiles files = new MigrationFiles(config)) {
			files.move("cubism-" + suffix, "vanadium-" + suffix);
			return target;
		} catch (IOException e) {
			throw new UncheckedIOException("Could not migrate Vanadium configuration " + suffix, e);
		}
	}
}
