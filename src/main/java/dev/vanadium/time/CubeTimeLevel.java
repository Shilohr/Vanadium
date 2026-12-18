package dev.vanadium.time;

import org.jspecify.annotations.Nullable;

/** Added to {@link net.minecraft.world.level.Level} for {@link CubeTime}. */
public interface CubeTimeLevel {
	/** Null in any level but the cube. */
	CubeTime.@Nullable State vanadium$cubeTime();

	void vanadium$setCubeTime(CubeTime.State state);

	int vanadium$skyDarken();

	void vanadium$setSkyDarken(int skyDarken);
}
