package dev.vanadium.client.mixin.gui;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.client.gui.CustomizeVanadiumScreen;
import dev.vanadium.VanadiumMod;
import net.minecraft.client.gui.screens.worldselection.PresetEditor;
import net.minecraft.client.gui.screens.worldselection.WorldCreationContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Optional;

@Mixin(WorldCreationUiState.class)
public abstract class PresetEditorMixin {
	@Shadow public abstract WorldCreationContext getSettings();

	@Inject(method = "setSeed", at = @At("TAIL"))
	private void vanadium$reseedSolarDraft(String seed, CallbackInfo ci) {
		var context = getSettings();
		if (context != null && context.selectedDimensions().overworld() instanceof dev.vanadium.space.simulation.SystemDefinition.Holder holder) {
			var definition = holder.vanadium$solarSystem();
			if (definition != null) holder.vanadium$setSolarSystem(definition.withSeed(context.options().seed()));
		}
	}

	@Inject(method = "getPresetEditor", at = @At("HEAD"), cancellable = true)
	private void vanadium$getCubePresetEditor(CallbackInfoReturnable<PresetEditor> cir) {
		WorldCreationContext ctx = this.getSettings();
		if (ctx != null) {
			Optional<LevelStem> overworld = ctx.selectedDimensions().get(LevelStem.OVERWORLD);
			if (overworld.isPresent() && overworld.get().generator() instanceof NoiseBasedChunkGenerator generator
				&& generator.generatorSettings().is(VanadiumMod.SEAM_SETTINGS)) {
				cir.setReturnValue(CustomizeVanadiumScreen::new);
			}
		}
	}

	/**
	 * Re-Create keeps the saved dimensions only for a world type with an editor in the vanilla list. The cube has its
	 * editor from the method above, so without this the cube settings of the old world went back to the defaults.
	 */
	@WrapOperation(method = "updatePresetLists", at = @At(value = "INVOKE", target = "Ljava/util/Map;get(Ljava/lang/Object;)Ljava/lang/Object;"))
	private Object vanadium$cubeIsCustomizable(Map<?, ?> editors, Object key, Operation<Object> original) {
		if (key instanceof Optional<?> preset && preset.isPresent() && VanadiumMod.CUBE_PRESET.equals(preset.get())) {
			return (PresetEditor) CustomizeVanadiumScreen::new;
		}
		return original.call(editors, key);
	}
}
