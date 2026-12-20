package dev.vanadium.mixin.worldgen;

import dev.vanadium.worldgen.CubePregen;
import dev.vanadium.worldgen.CubeSettings;
import dev.vanadium.worldgen.CubeSaveState;
import dev.vanadium.worldgen.PlanetMap;
import dev.vanadium.cube.SeamLayout;
import dev.vanadium.terrain.TerrainStorage;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.progress.LevelLoadListener;
import net.minecraft.util.Util;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.concurrent.CompletableFuture;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin implements CubeSaveState.Holder, TerrainStorage.Holder {
	@Unique
	private static final Logger vanadium$LOGGER = LoggerFactory.getLogger("vanadium");

	@Shadow
	@Final
	private static long PREPARE_LEVELS_DEFAULT_DELAY_NANOS;

	@Shadow
	private long nextTickTimeNanos;

	@Shadow
	@Final
	private LevelLoadListener levelLoadListener;

	@Unique
	private boolean vanadium$newWorld;

	@Unique
	private final CubeSaveState vanadium$saveState = new CubeSaveState();

	@Unique
	private TerrainStorage vanadium$terrainStorage;

	@Override
	public TerrainStorage vanadium$terrainStorage() { return this.vanadium$terrainStorage; }

	@Override
	public CubeSaveState vanadium$saveState() {
		return this.vanadium$saveState;
	}

	@Inject(method = "reportChunkSaveFailure", at = @At("HEAD"))
	private void vanadium$rememberSaveFailure(Throwable cause, RegionStorageInfo storage, ChunkPos pos, CallbackInfo ci) {
		this.vanadium$saveState.recordFailure(cause, storage, pos);
	}

	@Shadow
	public abstract ServerLevel overworld();

	@Shadow
	protected abstract void waitUntilNextTick();

	@Shadow
	public abstract boolean isRunning();

	@Shadow
	protected abstract GlobalPos selectLevelLoadFocusPos();

	@Inject(method = "loadLevel", at = @At("HEAD"))
	private void vanadium$openTerrainStorage(CallbackInfo ci) {
		var server = (MinecraftServer) (Object) this;
		try {
			vanadium$terrainStorage = new TerrainStorage(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT));
		} catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
	}

	/** Spawn is chosen only when the world is new. Pre-generation runs only then. */
	@Inject(method = "createLevels", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;setInitialSpawn(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/storage/ServerLevelData;ZZLnet/minecraft/server/level/progress/LevelLoadListener;)V"))
	private void vanadium$markNewWorld(CallbackInfo ci) {
		this.vanadium$newWorld = true;
		// The loading screen shows the cube already while the spawn search generates its first chunks.
		SeamLayout layout = SeamLayout.of(this.overworld());
		CubeSettings settings = CubeSettings.of(this.overworld().getChunkSource().getGenerator());
		if (layout != null && CubePregen.supports(settings)) {
			CubePregen.track(this.overworld(), layout, settings).pregenTotal = CubePregen.count(settings);
		}
	}

	@Inject(method = "createLevels", at = @At("TAIL"))
	private void vanadium$initializeLevels(CallbackInfo ci) {
		dev.vanadium.space.SolarWorld.mountPlanets((MinecraftServer) (Object) this);
		for (ServerLevel level : ((MinecraftServer) (Object) this).getAllLevels()) {
			dev.vanadium.space.CelestialWorld.initialize(level);
			SeamLayout.registerServerLevel(level);
		}
	}

	/**
	 * Runs like the vanilla wait for the initial chunks that follows it: the server thread runs chunk tasks between
	 * steps, and the load listener shows the progress. A world that stops before this is done loads normally after.
	 */
	@Inject(method = "prepareLevels", at = @At("HEAD"), cancellable = true)
	private void vanadium$pregenerate(CallbackInfo ci) {
		ServerLevel level = this.overworld();
		SeamLayout layout = SeamLayout.of(level);
		if (layout == null) {
			return;
		}
		// The map of the planet for the view from space is made on its own thread while the chunks load. A new world
		// waits for it, so the planet shows from the first join.
		CompletableFuture<byte[]> planet = PlanetMap.of(level);
		if (!this.vanadium$newWorld) {
			return;
		}
		ChunkPos spawn = ChunkPos.containing(this.selectLevelLoadFocusPos().pos());
		CubePregen pregen = CubePregen.start(level, layout, CubeSettings.of(level.getChunkSource().getGenerator()), spawn);
		if (pregen != null) vanadium$generateCube(pregen, planet, ci);
		for (var other : ((MinecraftServer) (Object) this).getAllLevels()) {
			if (ci.isCancelled()) return;
			if (!(other.getChunkSource().getGenerator() instanceof CubeSettings.Holder holder) || holder.vanadium$planet() == null) continue;
			var settings = CubeSettings.of(other.getChunkSource().getGenerator());
			var cube = SeamLayout.of(other);
			var face = new ChunkPos(cube.offsetX(settings.spawnFaceIndex()) >> 4, 0);
			var next = CubePregen.start(other, cube, settings, face);
			if (next != null) {
				CubePregen.track(other, cube, settings);
				vanadium$generateCube(next, CompletableFuture.completedFuture(null), ci);
			}
		}
	}

	@Unique
	private void vanadium$generateCube(CubePregen pregen, CompletableFuture<?> planet, CallbackInfo ci) {
		vanadium$LOGGER.info("Generating {} chunk columns of the cube before the first player joins", pregen.total());
		long start = Util.getMillis();
		long lastLog = start;
		// The vanilla tracker does not count this stage. It only makes the loading screen show the progress bar, and the
		// screen fills the bar from the counts in Progress. LOAD_INITIAL_CHUNKS here pushed the bar past its end.
		this.levelLoadListener.start(LevelLoadListener.Stage.PREPARE_GLOBAL_SPAWN, pregen.total());
		CubePregen.Progress progress = CubePregen.progress();
		if (progress != null) {
			progress.pregenTotal = pregen.total();
		}
		try (pregen) {
			while (this.isRunning() && (!pregen.tick() || !planet.isDone())) {
				if (progress != null) {
					progress.pregenDone = pregen.ready();
				}
				if (Util.getMillis() - lastLog > 5000L) {
					lastLog = Util.getMillis();
					vanadium$LOGGER.info("Generated {} of {} chunk columns", pregen.done(), pregen.total());
				}
				this.nextTickTimeNanos = Util.getNanos() + PREPARE_LEVELS_DEFAULT_DELAY_NANOS;
				this.waitUntilNextTick();
			}
			if (!this.isRunning()) {
				ci.cancel();
				return;
			}
			planet.join();
		}
		if (progress != null) {
			progress.pregenDone = pregen.total();
			progress.pregenFinished = true;
		}
		this.levelLoadListener.finish(LevelLoadListener.Stage.PREPARE_GLOBAL_SPAWN);
		vanadium$LOGGER.info("Generated {} chunk columns in {} s", pregen.total(), (Util.getMillis() - start) / 1000L);
	}

	@Inject(method = "stopServer", at = @At("TAIL"))
	private void vanadium$stopTracking(CallbackInfo ci) {
		CubePregen.stopTracking();
		SeamLayout.clearServerLevels();
		dev.vanadium.space.CelestialWorld.clear((MinecraftServer) (Object) this);
	}
}
