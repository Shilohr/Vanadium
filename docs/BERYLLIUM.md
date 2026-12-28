# Optional Beryllium integration

[Beryllium](https://github.com/Shilohr/Beryllium) is a separate optimization
mod. Vanadium builds and runs without it. On Minecraft 26.4, put
`beryllium-fabric-0.3.0+mc26.4.jar` in `mods`. This build requires exactly
26.4. On 26.4.1, leave it out until a matching build is available.
Stop the game or server before adding or removing it. No world conversion is needed.

Both peers need the same Vanadium version. Each can choose independently
whether to install Beryllium. For orbital sample reuse, install it on the
server or in the single-player instance. Without the grid helper, Vanadium
samples each point directly.

The orbital surface worker can inherit coincident parent and sibling samples,
including the exact columns each ray consulted. It retains up to 16 recent grids
per open surface and skips reuse for rays that visited more than eight columns.
Changed captures or storage bindings retire the grids. They are never saved.
Raised roofs are filtered once per tile in their existing traversal order.
Set `-Dvanadium.orbitalReuse=off` or `-Dvanadium.orbitalRoofs=off` independently
to use the original sampling or traversal on the next launch. Neither feature
activates a terrain renderer or changes generation.

With Lithium installed, Lithium controls its serializer. Beryllium can handle
[mixed local palettes](https://github.com/Shilohr/Beryllium/blob/main/docs/configuration.md#palette-packing)
inside it on supported versions.
Vanadium also opts out of Lithium's `mixin.world.tick_scheduler` because
Vanadium records and restores scheduled tick order in `LevelChunkTicks`.
This override belongs to Vanadium; a standalone Beryllium installation
can use Lithium's scheduler.
