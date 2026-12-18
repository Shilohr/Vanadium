# Photon v1.4

Vanadium adapts Photon v1.4 as Iris loads its shader sources. Install the original
`photon_v1.4.zip` and select it in Iris; the archive does not need modification.
Every edited source is fingerprinted before the adapter is enabled. A different
or modified pack keeps its own rendering instead of receiving a partial patch.

## Planetary rendering

- Server-authoritative [regional weather](REGIONAL_WEATHER.md) supplies cloud
  coverage and precipitation. Layered planetary densities use Photon's phase
  functions and quality settings, with billowed convective tops and sheared high
  wisps. Optional noctilucent and blocky clouds retain their pack controls.
  Body-anchored coordinates keep the field continuous around rounded edges.
- Atmospheric scattering uses Photon's optical coefficients integrated through
  the rounded planetary envelope. There is no observer-centered atmosphere on
  the moon or in space; a ray toward the planet still sees its air and clouds.
- The atmosphere extends `2 × clamp(0.75 × radius, 256, 512)` blocks above the
  planetary datum (512–1,024 blocks). The ordinary weather envelope retains its
  independent 256–512-block scale; ordinary cloud tops fit below 80% of that
  weather height. Raising the upper air therefore does not lift the cloud deck.
- The continuous density profile uses Photon's fast-falling aerosols, more slowly
  thinning molecular air, and ozone absorption. Six molecular scale heights span
  the shell, with a smooth final taper over its upper quarter. Geometric scale
  and optical-depth units change together, preserving the vertical optical column
  while leaving visible blue air above the clouds. Noctilucent clouds occupy
  82–84% of the full atmospheric height, with thin air continuing above them.
  This is an Earth-inspired compression of atmospheric layers, rather than a
  kilometer-for-block copy or discrete colored shells. Reference:
  [NOAA's atmospheric layers](https://www.noaa.gov/jetstream/atmosphere/layers-of-atmosphere).
- Loaded terrain depth clips foreground geometry. The adaptive planet's stitched
  triangle atlas and seeded lunar relief provide distant-body occlusion,
  including the far cloud layers. Reflection maps use the same planet triangles,
  perspective-correct colors and relief normals as the visible mesh.
  Native body meshes use the pack's active TAAU viewport, keeping their silhouettes
  aligned with atmospheric extinction and eclipse occlusion at reduced render scales.
- The physical sun illuminates the atmosphere and clouds, including planetary
  night and lunar eclipse silhouettes. Finite cloud shadows use the same density
  field on folded terrain. Shader sun/moon discs are replaced by Vanadium's bodies.
- The vanilla-scale sun is a softly rounded cube with warm luminous facets.
  Visible and off-screen reflected skies trace the same fixed heliocentric shape.
  A restrained, projected-area-normalized HDR radiance keeps the faces legible
  through the glow. Daylight intensity is independent of the visible size.
  Air, opaque bodies, foreground terrain, and clouds compose before Photon's bloom. Sunrise colors
  come from finite atmospheric extinction; lunar/vacuum views stay clear.
- Solar eclipse lighting samples the rounded-body silhouette over the finite
  cubic emitter, including a smaller moon entirely within the sun. Smooth water
  reflections use that physical shape instead of an overlapping area-light
  highlight. Rough materials retain their broad highlights when rough sky
  reflections are unavailable. Solar scattering and highlights share the
  physical angular bound rather than the pack's independent sun-size setting.
  Sixteen projected-area emitter samples are prepared once per view for cloud
  and atmosphere lighting, avoiding nested solar raymarches at every pixel.
- The distant moon's sunlit surface gains cool-white radiance at local night,
  fading through twilight and on lunar approach. Photon blooms it after cloud,
  atmosphere, and terrain occlusion. Phases, relief, and eclipses still control
  the illuminated surface; water reflections use the same lunar radiance,
  replacing the pack's additional round specular moon highlight.
- Underwater light paths use the current body's local up direction and nonnegative
  optical distances. A moon below the horizon cannot amplify red absorption or
  cast underwater light shafts; shadow-map reads are bounded.

## Time and history

Regional cloud animation follows the server's independent weather clock.
Disabling `minecraft:advance_weather` freezes transport and detail motion;
changing or pausing the solar clock does not reposition storms. Weather snapshots
reach every connected player, including lunar observers.

Cloud history reprojects through the previous rendered camera/body transform.
Dimension changes, large teleports, explicit time jumps, shader reloads,
orbital surface updates, and camera-fluid changes invalidate it. Fluid crossings
also reject scene TAA color history for that frame, preserving exposure adaptation
and resuming accumulation on the next frame. This avoids retaining the underwater
cloud footprint after surfacing. Camera-face transforms also rotate folded terrain normals,
lighting directions, and reflection lookups.

The adapter does not change celestial periods, surface gravity, lunar size,
travel, terrain generation, or sleeping/respawn rules. See
[solar systems](SOLAR_SYSTEMS.md).
