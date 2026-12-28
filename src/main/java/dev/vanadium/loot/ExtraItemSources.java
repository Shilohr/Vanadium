package dev.vanadium.loot;

import com.mojang.serialization.MapCodec;
import dev.vanadium.VanadiumMod;
import dev.vanadium.mixin.loot.AbstractVillagerInvoker;
import dev.vanadium.worldgen.CubeSettings;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.item.trading.TradeSet;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;

/**
 * The trades, gifts and drops that give a finite cube the items that its structures may not generate. The setting
 * belongs to each configured planet. Other dimensions use the Overworld setting.
 */
public final class ExtraItemSources {
	/** True in a cube world that has the setting on. Other worlds keep vanilla loot. */
	public static boolean enabled(ServerLevel level) {
		if (level.getChunkSource().getGenerator() instanceof CubeSettings.Holder holder && holder.vanadium$planet() != null)
			return CubeSettings.of(level.getChunkSource().getGenerator()).extraItemSources();
		return CubeSettings.of(level.getServer().overworld().getChunkSource().getGenerator()).extraItemSources();
	}

	/** Adds the trade set {@code vanadium_worlds:<path>} to the offers of a merchant, if the setting is on and the set exists. */
	public static void addTradeSet(AbstractVillagerInvoker merchant, ServerLevel level, MerchantOffers offers, String path) {
		if (!enabled(level)) {
			return;
		}
		ResourceKey<TradeSet> key = ResourceKey.create(Registries.TRADE_SET, Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, path));
		if (level.registryAccess().lookupOrThrow(Registries.TRADE_SET).get(key).isPresent()) {
			merchant.vanadium$addOffersFromTradeSet(level, offers, key);
		}
	}

	/** Loot tables use this as the condition {@code vanadium_worlds:extra_item_sources}. */
	public record Condition() implements LootItemCondition {
		public static final MapCodec<Condition> CODEC = MapCodec.unit(new Condition());

		@Override
		public void validate(net.minecraft.world.level.storage.loot.ValidationContext context) {}

		@Override
		public Boolean constantValue(ConstantConditionEvaluationContext context) {
			return null; // Depends on the active world's settings at loot time.
		}

		@Override
		public MapCodec<Condition> codec() {
			return CODEC;
		}

		@Override
		public boolean test(LootContext context) {
			return enabled(context.getLevel());
		}
	}

	public static void register() {
		Registry.register(BuiltInRegistries.LOOT_CONDITION_TYPE, Identifier.fromNamespaceAndPath(VanadiumMod.MOD_ID, "extra_item_sources"), Condition.CODEC);
	}

	private ExtraItemSources() {
	}
}
