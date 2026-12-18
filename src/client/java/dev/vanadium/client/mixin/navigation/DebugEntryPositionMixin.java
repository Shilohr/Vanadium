package dev.vanadium.client.mixin.navigation;

import dev.vanadium.client.ClientConfig;
import dev.vanadium.client.SeamClient;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugEntryPosition;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * On the cube the position lines show cube coordinates: 0 0 0 is the block at the center of the cube, and X, Y and Z
 * are the same axes on every face. The storage position follows on its own line when the client option showStorageLine is on.
 */
@Mixin(DebugEntryPosition.class)
public abstract class DebugEntryPositionMixin {
	@ModifyArg(method = "display", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/debug/DebugScreenDisplayer;addToGroup(Lnet/minecraft/resources/Identifier;Ljava/util/Collection;)V"), index = 1)
	private Collection<String> vanadium$cubeCoordinates(Collection<String> lines) {
		SeamLayout layout = SeamClient.layout;
		Entity camera = Minecraft.getInstance().getCameraEntity();
		if (layout == null || camera == null) {
			return lines;
		}
		int face = SeamInteraction.regionFace(layout, camera.getX(), camera.getZ());
		if (face < 0) {
			return lines;
		}
		int[] m = layout.rotation(face);
		// The center of the cube is the center of a block, so positions turn about it and floor to the block position.
		double x = camera.getX() - layout.offsetX(face) - 0.5;
		double y = camera.getY() - layout.centerY - 0.5;
		double z = camera.getZ() - 0.5;
		BlockPos feet = camera.blockPosition();
		int[] block = new int[3];
		layout.toCube(face, feet.getX(), feet.getY(), feet.getZ(), block);
		Direction facing = camera.getDirection();
		Direction cubeFacing = Direction.getApproximateNearest(
			m[0] * facing.getStepX() + m[2] * facing.getStepZ(),
			m[3] * facing.getStepX() + m[5] * facing.getStepZ(),
			m[6] * facing.getStepX() + m[8] * facing.getStepZ()
		);
		List<String> replaced = new ArrayList<>(lines);
		replaced.set(0, String.format(Locale.ROOT, "XYZ: %.3f / %.5f / %.3f",
			m[0] * x + m[1] * y + m[2] * z + 0.5, m[3] * x + m[4] * y + m[5] * z + 0.5, m[6] * x + m[7] * y + m[8] * z + 0.5));
		replaced.set(1, String.format(Locale.ROOT, "Block: %d %d %d", block[0], block[1] - layout.centerY, block[2]));
		replaced.set(3, String.format(Locale.ROOT, "Facing: %s (Towards %s %s) (%.1f / %.1f)", cubeFacing,
			cubeFacing.getAxisDirection() == Direction.AxisDirection.POSITIVE ? "positive" : "negative",
			cubeFacing.getAxis().getName().toUpperCase(Locale.ROOT), Mth.wrapDegrees(camera.getYRot()), Mth.wrapDegrees(camera.getXRot())));
		if (ClientConfig.showStorageLine) {
			replaced.add(2, String.format(Locale.ROOT, "Storage: %.3f / %.5f / %.3f (block %d %d %d)",
				camera.getX(), camera.getY(), camera.getZ(), feet.getX(), feet.getY(), feet.getZ()));
		}
		return replaced;
	}

	@Inject(method = "display", at = @At("TAIL"))
	private void vanadium$showCubeFace(
		DebugScreenDisplayer displayer, @Nullable Level level, @Nullable LevelChunk clientChunk, @Nullable LevelChunk serverChunk, CallbackInfo ci
	) {
		SeamLayout layout = SeamClient.layout;
		Entity camera = Minecraft.getInstance().getCameraEntity();
		if (layout == null || camera == null) {
			return;
		}
		int face = SeamInteraction.regionFace(layout, camera.getX(), camera.getZ());
		// Past the diagonal of its region, as under Steadfast, the camera is over the face that owns its position.
		int owner = face < 0 ? -1 : layout.crossingFace(camera.getX(), camera.getY(), camera.getZ(), 0.0);
		face = owner < 0 ? face : owner;
		displayer.addToGroup(DebugEntryPosition.GROUP, "Cube face: " + (face < 0 ? "none" : face == SeamLayout.SPACE ? "space" : SeamLayout.FACES[face].name()));
	}
}
