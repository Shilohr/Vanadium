package dev.vanadium.mixin.tracking;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.network.CubeNetworking;
import dev.vanadium.seam.ItemAim;
import dev.vanadium.seam.SeamCrossing;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.terrain.TerrainView;
import dev.vanadium.terrain.TerrainMovement;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.core.PositionAndRotation;
import net.minecraft.network.protocol.game.ServerboundMoveVehiclePacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The movement check treats world Y as the vertical axis: it ignores errors on Y and reads Y for jumps.
 * These handlers move both rules to the local vertical axis of the player.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin implements ItemAim.Receiver, TerrainView.Connection {
	@Unique private final TerrainView vanadium$pageView = new TerrainView();
	@Override public TerrainView vanadium$terrainView() { return vanadium$pageView; }

	/** Minimum reach of a crossing, extended by already-known motion at orbital speeds. */
	@Unique private static final double MAX_CROSSING_MOVE = 32.0;

	@Shadow public ServerPlayer player;
	@Shadow private double lastGoodX;
	@Shadow private double lastGoodY;
	@Shadow private double lastGoodZ;
	@Shadow private double firstGoodX;
	@Shadow private double firstGoodY;
	@Shadow private double firstGoodZ;

	@Unique private CubeNetworking.ItemEyePayload vanadium$itemEye;
	@Unique private ServerPlayer vanadium$itemEyePlayer;
	@Unique private ServerLevel vanadium$itemEyeLevel;
	@Unique private ServerPlayer vanadium$motionPlayer;
	@Unique private ServerLevel vanadium$motionLevel;
	@Unique private double vanadium$stepSpeedSqr;

	/** Server players do not simulate travel; their proxy velocity is damped before movement packets are checked. */
	@WrapOperation(method = "tickPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;doTick()V"))
	private void vanadium$rememberImpulse(ServerPlayer player, Operation<Void> original) {
		this.vanadium$motionPlayer = player;
		this.vanadium$motionLevel = player.level();
		this.vanadium$stepSpeedSqr = player.getDeltaMovement().lengthSqr();
		original.call(player);
	}

	/** Keep accepted motion and server impulses valid through launch, orbit and reentry. */
	@ModifyExpressionValue(method = "handlePlayerPositionChange", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;lengthSqr()D", ordinal = 0))
	private double vanadium$orbitalPlayerSpeed(double speed) {
		return vanadium$planetaryFlight(this.player) ? vanadium$includingAcceptedMove(this.vanadium$movementSpeedSqr(this.player, speed),
			this.lastGoodX - this.firstGoodX, this.lastGoodY - this.firstGoodY, this.lastGoodZ - this.firstGoodZ) : speed;
	}

	@ModifyExpressionValue(method = "handleMoveVehicle", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/Vec3;lengthSqr()D", ordinal = 0))
	private double vanadium$orbitalVehicleSpeed(double speed, @Local Entity vehicle) {
		return vanadium$planetaryFlight(vehicle) ? vanadium$includingAcceptedMove(this.vanadium$movementSpeedSqr(vehicle, speed),
			this.vehicleLastGoodX - this.vehicleFirstGoodX, this.vehicleLastGoodY - this.vehicleFirstGoodY,
			this.vehicleLastGoodZ - this.vehicleFirstGoodZ) : speed;
	}

	/** firstGood is a server-tick origin: more than one client tick can have been accepted since that snapshot. */
	@Unique
	private static double vanadium$includingAcceptedMove(double speedSqr, double dx, double dy, double dz) {
		double reach = Math.sqrt(speedSqr) + Math.sqrt(dx * dx + dy * dy + dz * dz);
		return reach * reach;
	}

	@Inject(method = "teleport(Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;)V", at = @At("HEAD"))
	private void vanadium$clearImpulse(CallbackInfo ci) {
		this.vanadium$motionPlayer = null;
	}

	@Unique
	private double vanadium$movementSpeedSqr(Entity entity, double speed) {
		if (!vanadium$planetaryFlight(entity)) {
			return speed;
		}
		// getKnownSpeed is recorded only after the previous move passed vanilla's speed and collision checks.
		speed = Math.max(speed, entity.getKnownSpeed().lengthSqr());
		return entity == this.vanadium$motionPlayer && entity.level() == this.vanadium$motionLevel
			? Math.max(speed, this.vanadium$stepSpeedSqr) : speed;
	}

	@Unique
	private static boolean vanadium$planetaryFlight(Entity entity) {
		SeamLayout layout = SeamLayout.of(entity.level());
		// doTick can land the server's proxy before tickPlayer restores its pre-step position. That grounded
		// flag must not discard the accepted airborne speed used to validate the client's actual touchdown.
		return layout != null && layout.hasSpace()
			&& layout.regionAt(entity.getBlockX(), entity.getBlockZ()) >= 0;
	}

	@Override
	public void vanadium$receiveItemEye(CubeNetworking.ItemEyePayload payload) {
		this.vanadium$itemEye = payload;
		this.vanadium$itemEyePlayer = this.player;
		this.vanadium$itemEyeLevel = this.player.level();
	}

	/** Runs after the vanilla thread check and angle update, and scopes the eye to this use only. */
	@WrapOperation(method = "handleUseItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayerGameMode;useItem(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)Lnet/minecraft/world/InteractionResult;"))
	private InteractionResult vanadium$useFromShownEye(ServerPlayerGameMode gameMode, ServerPlayer player, Level level, ItemStack stack,
		InteractionHand hand, Operation<InteractionResult> original, @Local(argsOnly = true) ServerboundUseItemPacket packet) {
		CubeNetworking.ItemEyePayload eye = this.vanadium$itemEye;
		boolean matches = eye != null && eye.sequence() == packet.sequence()
			&& this.vanadium$itemEyePlayer == player && this.vanadium$itemEyeLevel == level;
		this.vanadium$itemEye = null;
		this.vanadium$itemEyePlayer = null;
		this.vanadium$itemEyeLevel = null;
		return matches ? ItemAim.use(player, eye.offset(), () -> original.call(gameMode, player, level, stack, hand))
			: original.call(gameMode, player, level, stack, hand);
	}

	/**
	 * A player crosses a diagonal on its own client. The first movement in the new face region makes the same crossing
	 * here, so the rest of the check sees a short move.
	 */
	@Inject(method = "handlePlayerPositionChange", at = @At("HEAD"))
	private void vanadium$followClientCrossing(
		double requestedX, double requestedY, double requestedZ, float requestedYRot, float requestedXRot, boolean isOnGround,
		boolean horizontalCollision, CallbackInfo ci
	) {
		SeamLayout layout = SeamLayout.of(this.player.level());
		if (layout == null || this.player.isPassenger()) {
			return;
		}
		int face = SeamInteraction.regionFace(layout, this.player.getX(), this.player.getZ());
		int toFace = SeamInteraction.regionFace(layout, requestedX, requestedZ);
		if (face < 0 || toFace < 0 || face == toFace) {
			return;
		}
		SeamCrossing.Turned turned = SeamCrossing.turned(layout, this.player, toFace);
		double reach = this.vanadium$crossingReach(this.player);
		if (turned.position().distanceToSqr(requestedX, requestedY, requestedZ) > reach * reach) {
			return;
		}
		if (toFace == SeamLayout.SPACE) {
			((GravityEntityAccess) this.player).vanadium$setSpaceFace(face);
		}
		Vec3 position = turned.position();
		this.player.absSnapTo(position.x, position.y, position.z, turned.yRot(), turned.xRot());
		this.player.setDeltaMovement(turned.velocity());
		this.firstGoodX = this.lastGoodX = position.x;
		this.firstGoodY = this.lastGoodY = position.y;
		this.firstGoodZ = this.lastGoodZ = position.z;
	}

	@Shadow private double vehicleFirstGoodX;
	@Shadow private double vehicleFirstGoodY;
	@Shadow private double vehicleFirstGoodZ;
	@Shadow private double vehicleLastGoodX;
	@Shadow private double vehicleLastGoodY;
	@Shadow private double vehicleLastGoodZ;

	@Unique private @Nullable TerrainMovement vanadium$pendingPageMove;

	/** Validate the actual step in its starting frame. A rejected packet must not change the graph's storage. */
	@WrapMethod(method = "handlePlayerPositionChange")
	private void vanadium$checkPageStep(double x, double y, double z, float yaw, float pitch, boolean grounded,
			boolean horizontalCollision, Operation<Void> original) {
		var position = new Vec3(x, y, z);
		var motion = player.isPassenger() ? null : TerrainMovement.packet(player, position, MAX_CROSSING_MOVE, true);
		if (motion == null) {
			original.call(x, y, z, yaw, pitch, grounded, horizontalCollision);
			return;
		}
		var inverse = new TerrainMovement(motion.to(), motion.from());
		var startFrame = inverse.feet(player, position);
		var look = inverse.from().lookTo(inverse.to(), yaw, pitch);
		vanadium$pendingPageMove = motion;
		try {
			original.call(startFrame.x, startFrame.y, startFrame.z, look.y, look.x, grounded, horizontalCollision);
		} finally {
			vanadium$pendingPageMove = null;
		}
	}

	@WrapMethod(method = "handleMoveVehicle")
	private void vanadium$checkVehiclePageStep(ServerboundMoveVehiclePacket packet, Operation<Void> original) {
		if (!player.level().getServer().isSameThread()) {
			original.call(packet);
			return;
		}
		var vehicle = player.getRootVehicle();
		var target = packet.movingTo();
		var motion = vehicle == player || vehicle.getControllingPassenger() != player ? null
			: TerrainMovement.packet(vehicle, target.position(), MAX_CROSSING_MOVE, true);
		if (motion == null) {
			original.call(packet);
			return;
		}
		var inverse = new TerrainMovement(motion.to(), motion.from());
		var look = inverse.from().lookTo(inverse.to(), target.yRot(), target.xRot());
		var startFrame = PositionAndRotation.of(inverse.feet(vehicle, target.position()), look.y, look.x);
		vanadium$pendingPageMove = motion;
		try {
			original.call(new ServerboundMoveVehiclePacket(startFrame, packet.onGround()));
		} finally {
			vanadium$pendingPageMove = null;
		}
	}

	@Inject(method = "handlePlayerPositionChange", at = @At(value = "FIELD", opcode = org.objectweb.asm.Opcodes.PUTFIELD,
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;lastGoodZ:D", shift = At.Shift.AFTER))
	private void vanadium$acceptedPlayerStep(CallbackInfo ci) {
		if (vanadium$pendingPageMove != null) vanadium$finishPageStep(player, vanadium$pendingPageMove);
		else if (!player.isPassenger()) TerrainMovement.accepted(player);
	}

	@Inject(method = "handleMoveVehicle", at = @At(value = "FIELD", opcode = org.objectweb.asm.Opcodes.PUTFIELD,
		target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;vehicleLastGoodZ:D", shift = At.Shift.AFTER))
	private void vanadium$acceptedVehicleStep(CallbackInfo ci) {
		var vehicle = player.getRootVehicle();
		if (vanadium$pendingPageMove == null) {
			TerrainMovement.accepted(vehicle);
			return;
		}
		var first = vanadium$pendingPageMove.feet(vehicle, new Vec3(vehicleFirstGoodX, vehicleFirstGoodY, vehicleFirstGoodZ));
		var last = vanadium$pendingPageMove.feet(vehicle, new Vec3(vehicleLastGoodX, vehicleLastGoodY, vehicleLastGoodZ));
		vehicleFirstGoodX = first.x;
		vehicleFirstGoodY = first.y;
		vehicleFirstGoodZ = first.z;
		vehicleLastGoodX = last.x;
		vehicleLastGoodY = last.y;
		vehicleLastGoodZ = last.z;
		vanadium$finishPageStep(vehicle, vanadium$pendingPageMove);
	}

	@Unique private void vanadium$finishPageStep(Entity root, TerrainMovement motion) {
		var first = motion.feet(player, new Vec3(firstGoodX, firstGoodY, firstGoodZ));
		var last = motion.feet(player, new Vec3(lastGoodX, lastGoodY, lastGoodZ));
		motion.carry(root);
		firstGoodX = first.x;
		firstGoodY = first.y;
		firstGoodZ = first.z;
		lastGoodX = last.x;
		lastGoodY = last.y;
		lastGoodZ = last.z;
		player.level().getChunkSource().move(player);
	}

	/**
	 * The vehicle that a player steers crosses on that client too, and the server follows the same way. This runs
	 * after vanilla's thread handoff and vehicle/validity checks and before the movement distance is measured, so a
	 * rejected packet can never move an entity from the network thread.
	 */
	@Inject(method = "handleMoveVehicle", at = @At(value = "INVOKE", ordinal = 0,
		target = "Lnet/minecraft/world/entity/Entity;getX()D"))
	private void vanadium$followClientVehicleCrossing(ServerboundMoveVehiclePacket packet, CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of(this.player.level());
		Entity vehicle = this.player.getRootVehicle();
		if (layout == null || vehicle == this.player || SeamCrossing.ridden(vehicle) != this.player) {
			return;
		}
		Vec3 requested = packet.movingTo().position();
		int face = SeamInteraction.regionFace(layout, vehicle.getX(), vehicle.getZ());
		int toFace = SeamInteraction.regionFace(layout, requested.x, requested.z);
		if (face < 0 || toFace < 0 || face == toFace) {
			return;
		}
		SeamCrossing.Turned turned = SeamCrossing.turned(layout, vehicle, toFace);
		double reach = this.vanadium$crossingReach(vehicle);
		if (turned.position().distanceToSqr(requested) > reach * reach) {
			return;
		}
		if (toFace == SeamLayout.SPACE) {
			((GravityEntityAccess) vehicle).vanadium$setSpaceFace(face);
		}
		Vec3 position = turned.position();
		vehicle.absSnapTo(position.x, position.y, position.z, turned.yRot(), turned.xRot());
		vehicle.setDeltaMovement(turned.velocity());
		this.vehicleFirstGoodX = this.vehicleLastGoodX = position.x;
		this.vehicleFirstGoodY = this.vehicleLastGoodY = position.y;
		this.vehicleFirstGoodZ = this.vehicleLastGoodZ = position.z;
		vehicle.positionRider(this.player);
	}

	/** Account for an already-known orbital/escape velocity; normal movement checks still run after the handoff. */
	@Unique
	private double vanadium$crossingReach(Entity entity) {
		return Math.max(MAX_CROSSING_MOVE, Math.sqrt(this.vanadium$movementSpeedSqr(entity, entity.getDeltaMovement().lengthSqr())) * 2.0 + 1.0);
	}

	/**
	 * Near a diagonal, the blocks under a player can belong to the next face, where the storage holds only cleared
	 * air. Collision reads those blocks from their owner, so this check must count them too. In space, vanilla's
	 * floating detector is inapplicable: a valid orbit need never descend along storage Y.
	 */
	@Inject(method = "noBlocksAround", at = @At("RETURN"), cancellable = true)
	private void vanadium$blocksAcrossSeam(Entity entity, CallbackInfoReturnable<Boolean> cir) {
		SeamLayout layout = SeamLayout.of(entity.level());
		if (cir.getReturnValueZ() && layout != null) {
			if (layout.regionAt(entity.getBlockX(), entity.getBlockZ()) == SeamLayout.SPACE) {
				cir.setReturnValue(false);
				return;
			}
			AABB box = entity.getBoundingBox().inflate(0.0625).expandTowards(0.0, -0.55, 0.0);
			cir.setReturnValue(entity.level().noBlockCollision(entity, box));
		}
	}
}
