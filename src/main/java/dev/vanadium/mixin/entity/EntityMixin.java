package dev.vanadium.mixin.entity;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.vanadium.gravity.GravityEntityAccess;
import dev.vanadium.gravity.GravityLock;
import dev.vanadium.gravity.GravityMotion;
import dev.vanadium.seam.SeamInteraction;
import dev.vanadium.seam.SeamMovement;
import dev.vanadium.cube.SeamLayout;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.block.BaseRailBlock;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;
import org.joml.Quaternionf;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Mixin(Entity.class)
public abstract class EntityMixin implements GravityEntityAccess {
	/** Room under a step down for the fall of the tick, so that a drop of exactly the step height still counts. */
	@Unique private static final double STEP_DOWN_MARGIN = 0.1;

	@Shadow private Level level;
	@Shadow private Vec3 position;
	@Shadow public boolean noPhysics;

	@Shadow public abstract AABB getBoundingBox();
	@Shadow public abstract Vec3 getDeltaMovement();
	@Shadow public abstract void setDeltaMovement(Vec3 movement);
	@Shadow public abstract boolean onGround();
	@Shadow public abstract float maxUpStep();
	@Shadow public abstract double getGravity();
	@Shadow public abstract void setPos(double x, double y, double z);
	@Shadow private Vec3 collide(Vec3 movement) { return movement; }
	@Shadow public abstract boolean isInWater();
	@Shadow public abstract boolean isPassenger();
	@Shadow public abstract void setOnGround(boolean onGround);

	/** Whether the entity stood on the ground when its current move started. */
	@Unique private boolean vanadium$wasOnGround;
	@Unique private int vanadium$spaceFace = -1;
	@Unique private @Nullable Quaternionf vanadium$physicsFrame;
	@Unique private @Nullable Vec3 vanadium$lastDown;

	@Override
	public @Nullable Vec3 vanadium$lastDown() {
		return this.vanadium$lastDown;
	}

	@Override
	public void vanadium$setLastDown(Vec3 down) {
		this.vanadium$lastDown = down;
	}

	@Inject(method = "baseTick", at = @At("HEAD"))
	private void vanadium$rememberPhysicalUp(CallbackInfo ci) {
		GravityMotion.down((Entity) (Object) this, this.getBoundingBox().getCenter());
	}

	@Override
	public @Nullable Quaternionf vanadium$physicsFrame() {
		return this.vanadium$physicsFrame;
	}

	@Override
	public void vanadium$setPhysicsFrame(@Nullable Quaternionf frame) {
		this.vanadium$physicsFrame = frame;
	}

	@Override
	public int vanadium$spaceFace() {
		return this.vanadium$spaceFace;
	}

	@Override
	public void vanadium$setSpaceFace(int face) {
		this.vanadium$spaceFace = face;
	}

	/** Items, projectiles and falling blocks receive absolute acceleration exactly once. */
	@Inject(method = "applyGravity", at = @At("HEAD"), cancellable = true)
	private void vanadium$edgeGravity(CallbackInfo ci) {
		double gravity = this.getGravity();
		Vec3 pull = GravityMotion.acceleration((Entity) (Object) this, gravity);
		if (pull != null && gravity != 0.0) {
			pull = GravityMotion.supported((Entity) (Object) this, pull, this.getDeltaMovement());
			if ((Object) this instanceof AbstractMinecart cart && BaseRailBlock.isRail(this.level.getBlockState(cart.getCurrentBlockPosOrRailBelow()))) {
				// Rail motion projects the same field along the track in SeamCrossing.slopePull. Adding its
				// horizontal component here as well would accelerate the cart twice.
				pull = new Vec3(0.0, pull.y, 0.0);
			}
			this.setDeltaMovement(this.getDeltaMovement().add(pull));
			ci.cancel();
		}
	}

	/** The local player has its own moveRelative implementation; ordinary mob steering also needs an atmosphere. */
	@ModifyVariable(method = "moveRelative", at = @At("HEAD"), argsOnly = true)
	private float vanadium$airSteering(float speed) {
		Entity self = (Entity) (Object) this;
		if (self instanceof LivingEntity living && !self.onGround() && !living.isInLiquid() && !living.onClimbable()
			&& !living.isFallFlying() && !(self instanceof Player player && player.getAbilities().flying)) {
			return speed * (float) GravityMotion.airDensity(self);
		}
		return speed;
	}

	@Inject(method = "checkBelowWorld", at = @At("HEAD"), cancellable = true)
	private void vanadium$lockedFallGoesOn(CallbackInfo ci) {
		SeamLayout layout = SeamLayout.of(this.level);
		// Space has no bottom: its storage Y is the cube Y, which goes far below the bottom of the world.
		if (GravityLock.fallsOn((Entity) (Object) this)
			|| layout != null && layout.regionAt(Mth.floor(this.position.x), Mth.floor(this.position.z)) == SeamLayout.SPACE) {
			ci.cancel();
		}
	}

	@Override
	public @Nullable Vec3 vanadium$edgePull() {
		return GravityMotion.pull((Entity) (Object) this);
	}

	@Unique
	private boolean vanadium$onCurve() {
		SeamLayout layout = SeamLayout.of(this.level);
		return layout != null && layout.inRoundedEdgeBand(Mth.floor(this.position.x), Mth.floor(this.position.z));
	}

	/** Boats do not step in vanilla. The ice of a frozen sea over a rounded edge stands in steps of a full block. */
	@ModifyReturnValue(method = "maxUpStep", at = @At("RETURN"))
	private float vanadium$boatStepOnCurve(float step) {
		return (Object) this instanceof AbstractBoat && this.vanadium$onCurve() ? Math.max(step, 1.0F) : step;
	}

	@Inject(method = "move", at = @At("HEAD"))
	private void vanadium$rememberGround(MoverType moverType, Vec3 delta, CallbackInfo ci) {
		this.vanadium$wasOnGround = this.onGround();
	}

	@ModifyVariable(method = "move", at = @At("HEAD"), argsOnly = true)
	private Vec3 vanadium$waitForCollisionData(Vec3 movement) {
		return SeamMovement.loadedMove((Entity) (Object) this, movement);
	}

	/**
	 * Over a rounded edge the ground falls away in steps. A living entity that walks off a step no higher than it can
	 * step up lands on the step below at once, as vanilla lifts it onto a step that rises. Only the side that
	 * simulates the entity does it: the server checks a player move with the client's position, which already landed.
	 */
	@Inject(method = "move", at = @At("TAIL"))
	private void vanadium$stepDownOnCurve(MoverType moverType, Vec3 delta, CallbackInfo ci) {
		if (moverType != MoverType.SELF || !this.vanadium$wasOnGround || this.onGround() || delta.y > 0.0 || this.noPhysics
			|| !((Object) this instanceof LivingEntity living) || living.isFallFlying() || living.onClimbable() || this.isInWater()
			|| this.isPassenger() || living instanceof Player player && player.getAbilities().flying || !this.vanadium$onCurve()) {
			return;
		}
		float step = this.maxUpStep();
		double reach = step + STEP_DOWN_MARGIN;
		Vec3 down = this.collide(new Vec3(0.0, -reach, 0.0));
		if (step <= 0.0F || down.y <= -reach + 1.0E-7) {
			return;
		}
		Vec3 drop = down;
		this.setPos(this.position.x + drop.x, this.position.y + drop.y, this.position.z + drop.z);
		this.setOnGround(true);
		Vec3 motion = this.getDeltaMovement();
		this.setDeltaMovement(new Vec3(motion.x, 0.0, motion.z));
	}

	@WrapOperation(method = "pick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;clip(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
	private BlockHitResult vanadium$pickAcrossSeams(Level level, ClipContext context, Operation<BlockHitResult> original) {
		SeamLayout layout = SeamLayout.of(level);
		return layout == null ? original.call(level, context) : SeamInteraction.clip(level, layout, context);
	}

	/*
	 * Distances measure across seams: a point or an entity of another face region counts where it shows, next to
	 * this entity, not where it is stored hundreds of blocks away. Mob targeting, despawning and natural spawning all
	 * read distances through these methods.
	 */
	@ModifyReturnValue(method = "distanceToSqr(DDD)D", at = @At("RETURN"))
	private double vanadium$pointDistanceAcrossSeams(
		double distance, @Local(argsOnly = true, ordinal = 0) double x, @Local(argsOnly = true, ordinal = 1) double y, @Local(argsOnly = true, ordinal = 2) double z
	) {
		Vec3 self = this.vanadium$positionInRegionOf(x, z);
		return self == null ? distance : self.distanceToSqr(x, y, z);
	}

	@ModifyReturnValue(method = "distanceToSqr(Lnet/minecraft/world/phys/Vec3;)D", at = @At("RETURN"))
	private double vanadium$vectorDistanceAcrossSeams(double distance, @Local(argsOnly = true) Vec3 pos) {
		Vec3 self = this.vanadium$positionInRegionOf(pos.x, pos.z);
		return self == null ? distance : self.distanceToSqr(pos);
	}

	@ModifyReturnValue(method = "distanceTo(Lnet/minecraft/world/entity/Entity;)F", at = @At("RETURN"))
	private float vanadium$entityDistanceAcrossSeams(float distance, @Local(argsOnly = true) Entity entity) {
		Vec3 self = this.vanadium$positionInRegionOf(entity.getX(), entity.getZ());
		return self == null ? distance : (float) self.distanceTo(entity.position());
	}

	@ModifyReturnValue(method = "closerThan(Lnet/minecraft/world/entity/Entity;D)Z", at = @At("RETURN"))
	private boolean vanadium$closerAcrossSeams(boolean closer, @Local(argsOnly = true) Entity other, @Local(argsOnly = true) double distance) {
		Vec3 self = this.vanadium$positionInRegionOf(other.getX(), other.getZ());
		return self == null ? closer : self.closerThan(other.position(), distance);
	}

	/**
	 * Above the atmosphere the wedge of a face is wider than its storage strip. An entity moves into space before it
	 * gets to the strip edge (see SeamLayout.spaceHandoff), so the strip edges are walls, as the world border is, only
	 * for an entity faster than that margin per tick. The space region has walls at its own edges.
	 */
	@ModifyReturnValue(
		method = "collectCollidersIgnoringWorldBorder(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Ljava/util/List;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;",
		at = @At("RETURN")
	)
	private static List<VoxelShape> vanadium$stripWalls(List<VoxelShape> colliders, @Local(argsOnly = true) @Nullable Entity source, @Local(argsOnly = true) Level level, @Local(argsOnly = true) AABB box) {
		SeamLayout layout = source == null ? null : SeamLayout.of(level);
		Vec3 center = box.getCenter();
		int face = layout == null ? -1 : SeamInteraction.regionFace(layout, center.x, center.z);
		if (face < 0) {
			return colliders;
		}
		double half = face == SeamLayout.SPACE ? SeamLayout.SPACE_HALF : layout.spacing / 2.0;
		double minX = layout.offsetX(face) - half;
		double maxX = layout.offsetX(face) + half;
		double reach = Math.max(Math.max(box.getXsize(), box.getZsize()), 1.0) * 2.0;
		if (box.minX - minX > reach && maxX - box.maxX > reach && box.minZ + half > reach && half - box.maxZ > reach) {
			return colliders;
		}
		List<VoxelShape> all = new ArrayList<>(colliders);
		all.add(Shapes.join(
			Shapes.INFINITY,
			Shapes.box(minX, Double.NEGATIVE_INFINITY, -half + 1.0, maxX, Double.POSITIVE_INFINITY, half - 1.0),
			BooleanOp.ONLY_FIRST
		));
		return all;
	}

	/** This entity moved into the face region of {@code (x, z)}, or null when it is already in that region. */
	@Unique
	private @Nullable Vec3 vanadium$positionInRegionOf(double x, double z) {
		SeamLayout layout = SeamLayout.of(this.level);
		int[] m = layout == null ? null : SeamInteraction.regionMotion(layout, this.position.x, this.position.z, x, z);
		return m == null ? null : SeamInteraction.move(m, this.position);
	}
}
