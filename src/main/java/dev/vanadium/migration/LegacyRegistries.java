package dev.vanadium.migration;

import net.fabricmc.fabric.api.event.registry.DynamicRegistrySetupCallback;
import net.fabricmc.fabric.api.event.registry.FabricRegistry;
import net.fabricmc.fabric.api.event.registry.RegistryEntryAddedCallback;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

/** Identifier-based registry reads also need aliases; ResourceKey reads canonicalize at creation. */
public final class LegacyRegistries {
	private LegacyRegistries() {}

	public static void initialize() {
		for (Registry<?> registry : BuiltInRegistries.REGISTRY) {
			for (Identifier id : registry.keySet()) alias(registry, id);
		}
		DynamicRegistrySetupCallback.EVENT.register(view -> view.stream().forEach(LegacyRegistries::watch));
	}

	private static <T> void watch(Registry<T> registry) {
		RegistryEntryAddedCallback.event(registry).register((rawId, id, value) -> alias(registry, id));
	}

	private static void alias(Registry<?> registry, Identifier id) {
		if (!id.getNamespace().equals(LegacyIds.NAMESPACE)) return;
		Identifier old = Identifier.fromNamespaceAndPath("cubism", id.getPath());
		if (LegacyIds.canonical(registry.key().identifier(), old).equals(id)) {
			((FabricRegistry) registry).addAlias(old, id);
		}
	}
}
