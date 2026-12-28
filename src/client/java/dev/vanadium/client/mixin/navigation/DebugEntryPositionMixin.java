package dev.vanadium.client.mixin.navigation;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.vanadium.client.ClientConfig;
import dev.vanadium.client.SeamClient;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugEntryPosition;
import net.minecraft.client.gui.components.debug.DebugFact;
import net.minecraft.client.gui.components.debug.DebugGroup;
import net.minecraft.client.gui.components.debug.DebugGroups;
import net.minecraft.client.gui.components.debug.DebugScreenDisplayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.function.Consumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * On the cube the position lines show cube coordinates: 0 0 0 is the block at the center of the cube, and X, Y and Z
 * are the same axes on every face. The storage position follows on its own line when the client option showStorageLine is on.
 */
@Mixin(DebugEntryPosition.class)
public abstract class DebugEntryPositionMixin {
	@WrapOperation(method = "display", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/debug/DebugScreenDisplayer;addFactToGroup"))
	private void vanadium$cubeCoordinates(DebugScreenDisplayer display, DebugGroup group, String name, Consumer<DebugFact> value, Operation<Void> original) {
		SeamLayout layout = SeamClient.layout;
		Entity camera = Minecraft.getInstance().getCameraEntity();
		int face = layout == null || camera == null ? -1 : SeamInteraction.regionFace(layout, camera.getX(), camera.getZ());
		if (face < 0 || !(name.equals("XYZ") || name.equals("Block") || name.equals("Facing"))) {
			original.call(display, group, name, value);
			return;
		}
		int[] m = layout.rotation(face);
		if (name.equals("XYZ")) {
			// The center of the cube is the center of a block.
			double x = camera.getX() - layout.offsetX(face) - 0.5;
			double y = camera.getY() - layout.centerY - 0.5;
			double z = camera.getZ() - 0.5;
			Consumer<DebugFact> xyz = fact -> fact.formattedValue("%.3f / %.5f / %.3f",
				m[0] * x + m[1] * y + m[2] * z + 0.5, m[3] * x + m[4] * y + m[5] * z + 0.5, m[6] * x + m[7] * y + m[8] * z + 0.5);
			original.call(display, group, name, xyz);
			return;
		}
		if (name.equals("Block")) {
			BlockPos feet = camera.blockPosition();
			int[] block = new int[3];
			layout.toCube(face, feet.getX(), feet.getY(), feet.getZ(), block);
			Consumer<DebugFact> pos = fact -> fact.value(block[0]).text(" ").value(block[1] - layout.centerY).text(" ").value(block[2]);
			original.call(display, group, name, pos);
			if (ClientConfig.showStorageLine) {
				display.addToGroup(group, String.format(Locale.ROOT, "Storage: %.3f / %.5f / %.3f (block %d %d %d)",
					camera.getX(), camera.getY(), camera.getZ(), feet.getX(), feet.getY(), feet.getZ()));
			}
			return;
		}
		Direction facing = camera.getDirection();
		Direction cubeFacing = Direction.getApproximateNearest(
			m[0] * facing.getStepX() + m[2] * facing.getStepZ(),
			m[3] * facing.getStepX() + m[5] * facing.getStepZ(),
			m[6] * facing.getStepX() + m[8] * facing.getStepZ()
		);
		Consumer<DebugFact> direction = fact -> fact.formattedValue("%s (Towards %s %s) (%.1f / %.1f)", cubeFacing,
			cubeFacing.getAxisDirection() == Direction.AxisDirection.POSITIVE ? "positive" : "negative",
			cubeFacing.getAxis().getName().toUpperCase(Locale.ROOT), Mth.wrapDegrees(camera.getYRot()), Mth.wrapDegrees(camera.getXRot()));
		original.call(display, group, name, direction);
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
		displayer.addToGroup(DebugGroups.POSITION, "Cube face: " + (face < 0 ? "none" : face == SeamLayout.SPACE ? "space" : SeamLayout.FACES[face].name()));
	}
}
