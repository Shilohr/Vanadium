package dev.vanadium.client.gui;

import dev.vanadium.worldgen.CubeSettings;
import net.minecraft.resources.Identifier;

import java.util.Set;

/** Creation-only settings and seed-search requirements, captured with the solar configuration's history. */
record WorldDraft(CubeSettings settings, long seed, String seedText, Set<Identifier> biomes, Set<Identifier> structures) {
	WorldDraft {
		biomes = Set.copyOf(biomes);
		structures = Set.copyOf(structures);
	}

	WorldDraft withSettings(CubeSettings settings) {
		return new WorldDraft(settings, seed, seedText, biomes, structures);
	}
}
