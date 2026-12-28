# Vanadium

A Fabric mod for Minecraft 26.4 and 26.4.1 that makes the overworld a cube planet floating
in space, with face-relative gravity, explorable solar systems, and regional weather.

Vanadium is a fork of [Cubism by Coolpick](https://github.com/CoolpickB/Cubism).
Its mod ID is `vanadium_worlds`.

**Not an official Minecraft product. Not approved by or associated with Mojang or Microsoft.**

## Supported Mod Loaders

| Mod loader | Minecraft Java Edition |
| --- | --- |
| [Fabric](docs/compatibility.md#fabric) | 26.4, 26.4.1 |

## Install and upgrade

Install Java 25, Fabric Loader 0.20.1 or later and
[Fabric API 0.170.1](https://modrinth.com/mod/fabric-api/version/PBs6hru1).
Put `vanadium-0.5.8.jar` in `mods`. The same JAR works on both Minecraft
versions. Use matching game and Vanadium versions on the client and server.
Remove older Vanadium JARs and Cubism first.

Before [upgrading a 26.3 world](docs/MIGRATION.md#upgrading-from-minecraft-263),
back up the entire save and update your [optional mods](docs/compatibility.md#optional-integrations).
For Minecraft 26.3, keep Vanadium 0.5.7.

[Beryllium](docs/BERYLLIUM.md) is optional and installed separately. You can
add or remove it on either side while the game or server is stopped.

Cubism 0.3.x worlds, client options, and saved presets migrate automatically.
Original files and resumable receipts stay in `.vanadium-migration/v1` inside
the world or configuration directory. Conflicting old/new paths stop migration
with an error; see [migration details](docs/MIGRATION.md).

## Moon travel

Run `/celestial moon` with cheats enabled or operator permission to teleport
to a clear, sunlit patch of the moon's surface. The command follows the current
sun direction, checks the actual terrain, clears momentum and fall distance,
and preserves creative flight. If no clear sunlit landing is available, it
reports that instead of teleporting.

When a planet grows and its moon needs a new orbit, the editor leaves at
least four planetary radii between their centers. For a 10,000-block radius
Overworld, that's 40,000 blocks. [Older affected worlds](docs/SOLAR_SYSTEMS.md#clock-and-travel)
receive a one-time correction when opened.

## World and solar-system editor

During world creation, choose **Vanadium → Customize**. **Overworld** opens
with a terrain preview. Choose a seed or preset, search for biomes and
structures, and adjust terrain, climate, size, face biomes and generation.
Switch to **Solar System** to edit bodies and preview their orbits and skies.
New planets default to **Overworld 2**, **Overworld 3**, and so on; moons
have separate numbering. Select a new planet and choose **Edit world** for
its own seed, terrain and generation settings. Click the name above the cube
to cycle between planets. In **System**, a short line connects an offset
moon marker to its true location when the moon would overlap its parent.

Add planets and moons, edit their sizes, positions, velocities and rotations,
then play or scrub a gravity-driven forecast with clickable impact events.
A Sun-centered reference grid and **Top View** help judge placement. The
responsive editor shares configuration Undo/Redo across terrain and solar edits.
Pending fields survive navigation and resizing. **Apply All** commits them
together; **Done** validates the whole draft and returns to world creation.
Scrubbing changes only the forecast.

Dynamic systems use mutual gravity, spin, tides, material-dependent impacts,
massive fragments and accretion. Surviving fragments can become persistent,
landable moons. `/celestial` lists bodies; `/celestial body <id>` lands on one.
Existing worlds retain their original analytic planet/moon system.

See [controls, persistence and physical approximations](docs/SOLAR_SYSTEMS.md).

## Weather and rendering

Rain and thunderstorms vary across the planet. See [regional weather and commands](docs/REGIONAL_WEATHER.md)
for planet-wide overrides. Vanadium renders the [surface from orbit](docs/ORBITAL_SURFACE.md)
without an extra terrain mod. If you use Iris, see [Photon support](docs/PHOTON.md).

## Build

Use Java 25 and run:

```sh
./gradlew build
```

Find the mod and source JARs in `build/libs/`. Install only the regular JAR.

Licensed under [MIT](LICENSE).
Both the mod and source JARs include the [original attribution](NOTICE).
Report problems on the [Vanadium issue tracker](https://github.com/Shilohr/Vanadium/issues).
