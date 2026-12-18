package dev.vanadium.mixin.space;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.vanadium.VanadiumMod;
import net.minecraft.server.level.Ticket;
import net.minecraft.world.level.TicketStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(TicketStorage.class)
public abstract class InheritanceTicketMixin {
	/** The shutdown loop still drains generation. Its source read releases this ticket on completion or failure. */
	@ModifyReturnValue(method = "lambda$deactivateTicketsOnClosing$0", at = @At("RETURN"))
	private static boolean vanadium$keepSourceUntilSnapshot(boolean deactivate, Ticket ticket, long pos) {
		return deactivate && ticket.getType() != VanadiumMod.INHERITANCE_TICKET;
	}
}
