package dev.vanadium.mixin.migration;

import dev.vanadium.migration.LegacyIds;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Covers saved repair/tool components and legacy datapack references to the mod's two tags. */
@Mixin(TagKey.class)
public abstract class TagKeyMixin {
	@ModifyVariable(method = "create", at = @At("HEAD"), argsOnly = true)
	private static Identifier vanadium$legacyTag(Identifier id, ResourceKey<?> registry, Identifier original) {
		Identifier key = registry.identifier();
		return LegacyIds.canonical(Identifier.fromNamespaceAndPath(key.getNamespace(), "tags/" + key.getPath()), id);
	}
}
