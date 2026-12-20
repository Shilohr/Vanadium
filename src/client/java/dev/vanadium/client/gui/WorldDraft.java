package dev.vanadium.client.gui;

import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.space.simulation.BodyDefinition;
import net.minecraft.resources.Identifier;

import java.util.Set;

/** Creation-only settings and seed-search requirements, captured with the solar configuration's history. */
record WorldDraft(CubeSettings settings, long seed, String seedText, Set<Identifier> biomes, Set<Identifier> structures) {
	WorldDraft {
		biomes = Set.copyOf(biomes);
		structures = Set.copyOf(structures);
	}

	static WorldDraft planet(CubeSettings settings, BodyDefinition body) {
		return new WorldDraft(settings, body.seed(), Long.toString(body.seed()), Set.of(), Set.of()).sync(body);
	}

	/** Reconcile solar size edits and global reseeds without losing a typed seed name. */
	WorldDraft sync(BodyDefinition body) {
		var cube = settings.withDiameterChunks((int) (body.radius() / 8)).withEdgeRounding((int) body.rounding());
		return new WorldDraft(cube, body.seed(), seed == body.seed() ? seedText : Long.toString(body.seed()), biomes, structures);
	}

	String effectiveSeedText() { return seedText.isBlank() ? Long.toString(seed) : seedText; }
}
