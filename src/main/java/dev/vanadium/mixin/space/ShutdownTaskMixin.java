package dev.vanadium.mixin.space;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.thread.BlockableEventLoop;
import net.minecraft.util.thread.ReentrantBlockableEventLoop;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ReentrantBlockableEventLoop.class)
public abstract class ShutdownTaskMixin<R extends Runnable> extends BlockableEventLoop<R> {
	protected ShutdownTaskMixin(String name, boolean propagatesCrashes) {
		super(name, propagatesCrashes);
	}

	@Inject(method = "doRunTask", at = @At("HEAD"), cancellable = true)
	private void vanadium$runClosingWorkerTask(R task, CallbackInfo ci) {
		if (!((Object) this instanceof MinecraftServer server) || !server.isStopped() || server.isSameThread()) return;

		// A stopped server executes worker submissions inline. The callback still has to run, but
		// racing the server thread's nesting counter can keep waitUntilNextTick true forever.
		super.doRunTask(task);
		ci.cancel();
	}
}
