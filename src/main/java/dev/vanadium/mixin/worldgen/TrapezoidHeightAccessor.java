package dev.vanadium.mixin.worldgen;

import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.heightproviders.TrapezoidHeight;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(TrapezoidHeight.class)
public interface TrapezoidHeightAccessor {
	@Accessor("minInclusive")
	VerticalAnchor vanadium$min();

	@Accessor("maxInclusive")
	VerticalAnchor vanadium$max();
}
