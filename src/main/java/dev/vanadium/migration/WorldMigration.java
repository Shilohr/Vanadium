package dev.vanadium.migration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;

/** Runs under Minecraft's save lock, before pack selection and world-generation decoding. */
public final class WorldMigration {
	private WorldMigration() {}

	public static void prepare(Path root) throws IOException {
		try (MigrationFiles files = new MigrationFiles(root)) {
			dev.vanadium.space.RetirementWrites.recover(root);
			// Recover pending operations before inspecting the canonical world layout.
			// Validate critical metadata before moving any data. Never permit vanilla's random-seed fallback.
			Path settings = root.resolve("data/minecraft/world_gen_settings.dat");
			for (String name : List.of("level.dat", "level.dat_old")) {
				if (Files.isRegularFile(root.resolve(name))) {
					CompoundTag header = read(root.resolve(name));
					if (hasLegacyPack(header) && !Files.isRegularFile(settings)) {
						throw new IOException("Missing Cubism world-generation settings: " + settings);
					}
				}
			}
			if (Files.isRegularFile(settings)) worldGeneration(read(settings));
			files.move("dimensions/cubism/moon", "dimensions/vanadium_worlds/moon");
			files.move("data/cubism-orbital-v1.dat", "data/vanadium-orbital-v1.dat");
			moveSavedData(files, "");
			Path dimensions = root.resolve("dimensions");
			if (Files.isDirectory(dimensions)) {
				try (var namespaces = Files.list(dimensions)) {
					for (Path namespace : namespaces.filter(Files::isDirectory).toList()) {
						try (var levels = Files.list(namespace)) {
							for (Path level : levels.filter(Files::isDirectory).toList()) {
								moveSavedData(files, root.relativize(level).toString().replace('\\', '/') + "/");
							}
						}
					}
				}
			}
			rewrite(files, root, "data/minecraft/world_gen_settings.dat", WorldMigration::worldGeneration);
			for (String name : List.of("level.dat", "level.dat_old")) rewrite(files, root, name, WorldMigration::levelData);
		}
	}

	private static void moveSavedData(MigrationFiles files, String prefix) throws IOException {
		for (String name : List.of("weather", "celestial")) {
			files.move(prefix + "data/cubism/" + name + ".dat", prefix + "data/vanadium_worlds/" + name + ".dat");
		}
	}

	private static boolean hasLegacyPack(CompoundTag root) {
		for (var tag : root.getCompoundOrEmpty("Data").getCompoundOrEmpty("DataPacks").getListOrEmpty("Enabled")) {
			if (tag.asString().orElse("").equals("cubism")) return true;
		}
		return false;
	}

	static void levelData(CompoundTag root) {
		CompoundTag data = root.getCompoundOrEmpty("Data");
		CompoundTag packs = data.getCompoundOrEmpty("DataPacks");
		for (String key : List.of("Enabled", "Disabled")) {
			if (!packs.contains(key)) continue;
			ListTag result = new ListTag();
			for (var tag : packs.getListOrEmpty(key)) {
				var migrated = tag.asString().orElse("").equals("cubism") ? StringTag.valueOf(LegacyIds.NAMESPACE) : tag;
				if (!result.contains(migrated)) result.add(migrated);
			}
			packs.put(key, result);
		}
		renameId(data.getCompoundOrEmpty("spawn"), "dimension", "dimension");
	}

	static void worldGeneration(CompoundTag root) {
		CompoundTag dimensions = root.getCompoundOrEmpty("data").getCompoundOrEmpty("dimensions");
		for (String oldName : new ArrayList<>(dimensions.keySet())) {
			String name = LegacyIds.canonical("dimension", oldName);
			if (!name.equals(oldName)) renameField(dimensions, oldName, name);
			CompoundTag dimension = dimensions.getCompoundOrEmpty(name);
			renameId(dimension, "type", "dimension_type");
			CompoundTag generator = dimension.getCompoundOrEmpty("generator");
			renameId(generator, "type", "worldgen/chunk_generator");
			renameId(generator, "settings", "worldgen/noise_settings");
			renameField(generator, "cubism", LegacyIds.NAMESPACE);
		}
	}

	private static void renameId(CompoundTag tag, String field, String registry) {
		tag.getString(field).ifPresent(value -> {
			String migrated = LegacyIds.canonical(registry, value);
			if (!migrated.equals(value)) tag.putString(field, migrated);
		});
	}

	private static void renameField(CompoundTag tag, String oldName, String name) {
		if (!tag.contains(oldName)) return;
		if (tag.contains(name) && !tag.get(name).equals(tag.get(oldName))) {
			throw new IllegalStateException("Conflicting legacy and Vanadium fields: " + oldName + " and " + name);
		}
		tag.put(name, tag.get(oldName));
		tag.remove(oldName);
	}

	private static CompoundTag read(Path path) throws IOException {
		return NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap());
	}

	private static void rewrite(MigrationFiles files, Path root, String name, Consumer<CompoundTag> transform) throws IOException {
		Path path = root.resolve(name);
		if (!Files.isRegularFile(path)) return;
		CompoundTag original = read(path);
		CompoundTag migrated = original.copy();
		transform.accept(migrated);
		if (original.equals(migrated)) return;
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		NbtIo.writeCompressed(migrated, output);
		files.replace(name, output.toByteArray());
	}
}
