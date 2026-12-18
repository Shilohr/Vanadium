package dev.vanadium.client.mixin.player;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.seam.ItemAim;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.prediction.PredictiveAction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {
	// The server reads the hit as an offset from the entity. A hit across a seam shows outside the region of the entity.
	@ModifyExpressionValue(method = "interact", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/EntityHitResult;getLocation()Lnet/minecraft/world/phys/Vec3;"))
	private Vec3 vanadium$hitInEntityRegion(Vec3 location, @Local(argsOnly = true) Entity entity) {
		SeamLayout layout = SeamLayout.of(entity.level());
		return layout == null ? location : SeamInteraction.intoRegionOf(layout, location, entity.getX(), entity.getZ());
	}

	/**
	 * The client predicts a use with the same block logic as the server. Next to a seam that logic reads blocks outside
	 * the wedge, such as the block under a comparator or around fire, so the prediction reads across the seam as the
	 * server does. See {@code LevelMixin}.
	 */
	@WrapMethod(method = "useItemOn")
	private InteractionResult vanadium$predictUseOnAcrossSeams(LocalPlayer player, InteractionHand hand, BlockHitResult hit, Operation<InteractionResult> original) {
		return SeamInteraction.predict(() -> original.call(player, hand, hit));
	}

	@WrapMethod(method = "useItem")
	private InteractionResult vanadium$predictUseAcrossSeams(Player player, InteractionHand hand, Operation<InteractionResult> original) {
		return SeamInteraction.predict(() -> original.call(player, hand));
	}

	/** Send the tick's crosshair eye immediately before its matching vanilla use packet. */
	@WrapOperation(method = "useItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/MultiPlayerGameMode;startPrediction(Lnet/minecraft/client/multiplayer/ClientLevel;Lnet/minecraft/client/multiplayer/prediction/PredictiveAction;)V"))
	private void vanadium$sendItemEye(MultiPlayerGameMode gameMode, ClientLevel level, PredictiveAction prediction, Operation<Void> original,
		@Local(argsOnly = true) Player player) {
		if (SeamLayout.of(level) == null || !ClientPlayNetworking.canSend(CubeNetworking.ItemEyePayload.TYPE)) {
			original.call(gameMode, level, prediction);
			return;
		}
		original.call(gameMode, level, (PredictiveAction) sequence -> {
			Vec3 eye = ItemAim.eye(player, player.getEyePosition());
			ClientPlayNetworking.send(new CubeNetworking.ItemEyePayload(sequence, eye.subtract(player.position())));
			return prediction.predict(sequence);
		});
	}
}
