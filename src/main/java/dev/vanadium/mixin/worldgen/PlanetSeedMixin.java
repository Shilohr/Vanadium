package dev.vanadium.mixin.worldgen;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.vanadium.space.simulation.BodyDefinition;
import dev.vanadium.worldgen.CubeSettings;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/** The ServerLevel constructor argument is the obfuscated biome seed. ChunkMap and
 * StructureCheck read the raw world seed separately, both during construction. */
@Mixin(ServerLevel.class)
public abstract class PlanetSeedMixin {
	@Unique private @Nullable BodyDefinition vanadium$seedOwner;

	@ModifyExpressionValue(method = "<init>", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/dimension/LevelStem;generator()Lnet/minecraft/world/level/chunk/ChunkGenerator;"))
	private ChunkGenerator vanadium$rememberPlanet(ChunkGenerator generator) {
		if (generator instanceof CubeSettings.Holder holder) vanadium$seedOwner = holder.vanadium$planet();
		return generator;
	}

	@ModifyExpressionValue(method = {"<init>", "getSeed"}, at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/levelgen/WorldOptions;seed()J"))
	private long vanadium$planetSeed(long seed) {
		return vanadium$seedOwner == null ? seed : vanadium$seedOwner.seed();
	}
}
