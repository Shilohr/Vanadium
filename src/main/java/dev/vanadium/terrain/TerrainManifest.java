package dev.vanadium.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/** Saved addressing facts for one lattice. Neither page residency nor body simulation state belongs here. */
public record TerrainManifest(String terrain, TerrainResolver.@Nullable Legacy legacy, TerrainPages grid,
		int margin, List<TerrainResolver.Page> pages, @Nullable TerrainEnvelope generation) {
	public TerrainManifest(String terrain, TerrainResolver.@Nullable Legacy legacy, TerrainPages grid, int margin, List<TerrainResolver.Page> pages) {
		this(terrain, legacy, grid, margin, pages, null);
	}

	public TerrainManifest {
		pages = List.copyOf(pages);
		if (grid == null || legacy == null && pages.isEmpty()) throw new IllegalArgumentException("No terrain layout");
	}

	TerrainResolver resolver() {
		return new TerrainResolver(terrain, legacy, grid, pages, margin, generation);
	}

	boolean extendsLayout(TerrainManifest previous) {
		return terrain.equals(previous.terrain) && java.util.Objects.equals(legacy, previous.legacy)
			&& java.util.Objects.equals(generation, previous.generation) && grid.equals(previous.grid)
			&& margin == previous.margin && java.util.Set.copyOf(pages).containsAll(previous.pages);
	}

	CompoundTag save() {
		var tag = new CompoundTag();
		tag.putInt("version", 2);
		var support = new CompoundTag();
		support.putString("type", generation == null ? "placements" : "rounded_body_v1");
		if (generation != null) {
			support.putDouble("radius", generation.radius());
			support.putDouble("rounding", generation.rounding());
		}
		tag.put("generation", support);
		tag.putString("terrain", terrain);
		tag.putInt("width", grid.width());
		tag.putInt("height", grid.height());
		tag.putInt("margin", margin);
		if (legacy != null) {
			var old = containerTag(legacy.container());
			old.putInt("center_y", legacy.layout().centerY());
			old.putInt("spacing", legacy.layout().spacing());
			old.putBoolean("space", legacy.layout().space());
			tag.put("legacy", old);
		}
		var bindings = new ListTag();
		for (var page : pages) {
			var binding = containerTag(page.container());
			var placement = page.placement();
			var key = placement.page();
			binding.putString("face", key.face().name());
			binding.putLong("u", key.u());
			binding.putLong("band", key.band());
			binding.putLong("v", key.v());
			binding.store("origin", BlockPos.CODEC, placement.origin());
			bindings.add(binding);
		}
		tag.put("pages", bindings);
		return tag;
	}

	static TerrainManifest load(CompoundTag tag) {
		int version = tag.getIntOr("version", -1);
		if (version != 1 && version != 2) throw new IllegalArgumentException("Unknown terrain layout version " + version);
		TerrainEnvelope generation = null;
		if (version == 2) {
			var support = tag.getCompound("generation").orElseThrow();
			generation = switch (support.getString("type").orElseThrow()) {
				case "placements" -> null;
				case "rounded_body_v1" -> new TerrainEnvelope(support.getDouble("radius").orElseThrow(), support.getDouble("rounding").orElseThrow());
				default -> throw new IllegalArgumentException("Unknown terrain generation extent: " + support);
			};
		}
		String terrain = tag.getString("terrain").orElseThrow();
		var grid = new TerrainPages(tag.getInt("width").orElseThrow(), tag.getInt("height").orElseThrow());
		TerrainResolver.Legacy legacy = null;
		if (tag.contains("legacy")) {
			var old = tag.getCompound("legacy").orElseThrow();
			legacy = new TerrainResolver.Legacy(container(old), new LegacyTerrainLayout(terrain,
				old.getInt("center_y").orElseThrow(), old.getInt("spacing").orElseThrow(), old.getBoolean("space").orElseThrow()));
		}
		var pages = new ArrayList<TerrainResolver.Page>();
		for (var entry : tag.getList("pages").orElseThrow()) {
			var binding = entry.asCompound().orElseThrow();
			var face = TerrainFace.valueOf(binding.getString("face").orElseThrow());
			var key = new TerrainPages.Key(face, binding.getLong("u").orElseThrow(),
				binding.getLong("band").orElseThrow(), binding.getLong("v").orElseThrow());
			var origin = binding.read("origin", BlockPos.CODEC).orElseThrow();
			pages.add(new TerrainResolver.Page(container(binding), new TerrainPagePlacement(grid, key, origin)));
		}
		return new TerrainManifest(terrain, legacy, grid, tag.getInt("margin").orElseThrow(), pages, generation);
	}

	private static CompoundTag containerTag(TerrainResolver.Container container) {
		var tag = new CompoundTag();
		tag.store("dimension", Level.RESOURCE_KEY_CODEC, container.dimension());
		tag.putInt("min_y", container.minY());
		tag.putInt("max_y", container.maxY());
		return tag;
	}

	private static TerrainResolver.Container container(CompoundTag tag) {
		return new TerrainResolver.Container(tag.read("dimension", Level.RESOURCE_KEY_CODEC).orElseThrow(),
			tag.getInt("min_y").orElseThrow(), tag.getInt("max_y").orElseThrow());
	}
}
