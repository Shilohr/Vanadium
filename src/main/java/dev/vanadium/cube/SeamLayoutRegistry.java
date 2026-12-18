package dev.vanadium.cube;

import dev.vanadium.VanadiumMod;
import dev.vanadium.space.BodyChunkGenerator;
import dev.vanadium.space.CelestialWorld;
import dev.vanadium.space.LunarChunkGenerator;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.worldgen.CubeSettings;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.jspecify.annotations.Nullable;

/** Layouts belonging to the running server, connected client, or current generator invocation. */
final class SeamLayoutRegistry {
	private final Map<ResourceKey<Level>, SeamLayout> serverLevels = new ConcurrentHashMap<>();
	private final Map<ResourceKey<Level>, SeamLayout> clientBodies = new ConcurrentHashMap<>();
	private volatile @Nullable SeamLayout clientOverworld, clientNether, clientMoon;
	private final ThreadLocal<SeamLayout> generating = new ThreadLocal<>();

	@Nullable SeamLayout active() { return generating.get(); }

	<T> T withActive(@Nullable SeamLayout layout, Supplier<T> action) {
		var before = generating.get();
		generating.set(layout);
		try {
			return action.get();
		} finally {
			if (before == null) generating.remove();
			else generating.set(before);
		}
	}

	static boolean isNether(NoiseBasedChunkGenerator generator) {
		return generator.generatorSettings().is(VanadiumMod.NETHER_SEAM_SETTINGS);
	}

	static boolean isSeam(NoiseBasedChunkGenerator generator) {
		return generator.generatorSettings().is(VanadiumMod.SEAM_SETTINGS) || isNether(generator);
	}

	@Nullable SeamLayout resolve(ChunkGenerator generator) {
		if (generator instanceof BodyChunkGenerator body) return body.isPageBank() ? null : body.layout();
		if (generator instanceof LunarChunkGenerator moon) return moon.layout();
		if (!(generator instanceof NoiseBasedChunkGenerator noise) || !isSeam(noise)) return null;
		var own = ((CubeSettings.Holder) (Object) noise).vanadium$layout();
		return own != null ? own : active();
	}

	@Nullable SeamLayout resolve(ServerLevel level) {
		return resolve(level.getChunkSource().getGenerator());
	}

	@Nullable SeamLayout resolve(Level level) {
		if (level instanceof ServerLevel server) return resolve(server);
		return level.isClientSide() ? client(level.dimension()) : null;
	}

	void registerServer(ServerLevel level) {
		var layout = resolve(level);
		if (layout != null) serverLevels.put(level.dimension(), layout);
	}
	@Nullable SeamLayout server(ResourceKey<Level> dimension) { return serverLevels.get(dimension); }
	void clearServer() { serverLevels.clear(); }

	void setClient(@Nullable SeamLayout overworld, @Nullable SeamLayout nether) {
		clientOverworld = overworld;
		clientNether = nether;
		if (overworld == null) {
			clientMoon = null;
			clientBodies.clear();
		}
	}

	void setClientMoon(@Nullable SeamLayout moon) { clientMoon = moon; }
	@Nullable SeamLayout clientPlanet() { return clientOverworld; }

	void addClientBody(ResourceKey<Level> dimension, SeamLayout layout) { clientBodies.putIfAbsent(dimension, layout); }
	void ensureClientBody(ResourceKey<Level> dimension, BodyDefinition definition) {
		clientBodies.computeIfAbsent(dimension, ignored -> SeamLayout.body(definition));
	}

	@Nullable SeamLayout client(ResourceKey<Level> dimension) {
		var body = clientBodies.get(dimension);
		if (body != null) return body;
		return dimension == Level.OVERWORLD ? clientOverworld : dimension == Level.NETHER ? clientNether
			: dimension == CelestialWorld.MOON ? clientMoon : null;
	}
}
