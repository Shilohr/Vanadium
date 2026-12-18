package dev.vanadium.terrain;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import dev.vanadium.terrain.TerrainAddress.Cell;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData.RespawnData;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Set;

/** Resolve the point vanilla chose: the bed head and the safe stand beside it can belong to different pages. */
public final class TerrainTravel {
	private TerrainTravel() {}

	/** Scale the player's logical flat coordinates, without narrowing a page anchor to a BlockPos or double. */
	public static Cell scaledCell(@Nullable TerrainFrame frame, Vec3 position, double scale) {
		var block = BlockPos.containing(position);
		var fraction = position.subtract(Vec3.atCenterOf(block));
		var cell = frame == null ? new Cell(block.getX(), block.getY(), block.getZ()) : frame.local(block);
		if (frame != null) fraction = frame.face().toLocal(fraction);
		return new Cell(scaled(cell.x(), fraction.x, scale), scaled(cell.y(), fraction.y, 1), scaled(cell.z(), fraction.z, scale));
	}

	private static long scaled(long cell, double fromCenter, double scale) {
		return BigDecimal.valueOf(cell).add(BigDecimal.valueOf(fromCenter + 0.5)).multiply(BigDecimal.valueOf(scale))
			.setScale(0, RoundingMode.FLOOR).longValueExact();
	}

	public static ServerPlayer.@Nullable RespawnConfig spawn(MinecraftServer server, ServerPlayer.@Nullable RespawnConfig config) {
		if (config == null) return null;
		var data = config.respawnData();
		var access = TerrainBlockAccess.redirect(server.getLevel(data.dimension()), data.pos());
		if (access == null || access.owner() == null) return config;
		var look = access.source().coordinates().lookTo(access.owner().coordinates(), data.yaw(), data.pitch());
		return new ServerPlayer.RespawnConfig(RespawnData.of(access.level().dimension(), access.pos(), look.y, look.x), config.forced());
	}

	public static @Nullable TeleportTransition arrival(Entity entity, @Nullable TeleportTransition transition) {
		if (transition == null || TerrainBlockAccess.bindings(transition.newLevel()) == null) return transition;
		var absolute = PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(entity),
			PositionMoveRotation.of(transition), transition.relatives());
		var access = TerrainBlockAccess.redirect(transition.newLevel(), BlockPos.containing(absolute.position()));
		if (access == null) return transition;
		if (access.owner() == null) return null;
		var from = access.source().coordinates();
		var to = access.owner().coordinates();
		var look = from.lookTo(to, absolute.yRot(), absolute.xRot());
		return new TeleportTransition(access.level(), from.pointTo(to, absolute.position()), from.vectorTo(to, absolute.deltaMovement()),
			look.y, look.x, transition.missingRespawnBlock(), transition.asPassenger(), Set.of(), transition.postTeleportTransition());
	}
}
