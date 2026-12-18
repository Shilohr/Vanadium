package dev.vanadium.client.mixin.gui;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.vanadium.client.ClientConfig;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Arrays;

/** Adds the saved, client-local Edge Camera Tilt option to Accessibility. */
@Mixin(AccessibilityOptionsScreen.class)
public abstract class AccessibilityOptionsScreenMixin {
	@ModifyReturnValue(method = "options", at = @At("RETURN"))
	private static OptionInstance<?>[] vanadium$addCameraOptions(OptionInstance<?>[] options) {
		OptionInstance<Boolean> edgeTilt = OptionInstance.createBoolean(
			"options.vanadium_worlds.edgeCameraTilt",
			OptionInstance.cachedConstantTooltip(Component.translatable("options.vanadium_worlds.edgeCameraTilt.tooltip")),
			ClientConfig.edgeCameraTilt(),
			ClientConfig::setEdgeCameraTilt
		);
		OptionInstance<?>[] result = Arrays.copyOf(options, options.length + 1);
		result[options.length] = edgeTilt;
		return result;
	}
}
