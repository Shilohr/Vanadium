package dev.vanadium.mixin.migration;

import dev.vanadium.migration.LegacyIds;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Includes dimension keys embedded in players, entities, maps, and unvisited chunks. */
@Mixin(ResourceKey.class)
public abstract class ResourceKeyMixin {
	@ModifyVariable(
		method = "create(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/resources/ResourceKey;",
		at = @At("HEAD"), argsOnly = true
	)
	private static Identifier vanadium$legacyKey(Identifier id, ResourceKey<?> registry, Identifier original) {
		return LegacyIds.canonical(registry.identifier(), id);
	}
}
