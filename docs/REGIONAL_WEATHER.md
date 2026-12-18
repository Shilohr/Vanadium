# Regional clouds and weather

One server-owned weather field controls precipitation and cloud coverage across
the planet. Surface, orbital and lunar observers receive the same field. Photon,
Complementary and the native/Sodium renderer use it; lighting and fine cloud
detail depend on the renderer.

## Simulation

The seeded model transports moisture, temperature, cloud water, rain and
convection on a bounded 24-cell-per-face cubemap. Shared edge and corner vertices
have identical values. Winds follow the diagonal spin axis and the rounded
surface. Ocean evaporation, terrain uplift, rainout and descending air produce
regional wet conditions and rain shadows. Evolving pressure patterns and
subsidence keep clear areas between weather systems. Warm, moist fronts develop
thunderstorms naturally; cold stable air suppresses deep convection.

A background survey samples the world generator's height and biome data without
loading or generating chunks. It runs once for a new weather state. Initial
seeded weather evolves toward that geography without resetting. Player edits
and the viewer's location do not change the climate map.

The simulation advances once per 20 ticks. Every 40 ticks the server sends eight
byte channels at 3,750 vertices: low, middle and high cloud coverage, rain,
convection, humidity, temperature and uplift. A snapshot is 30,000 bytes
(approximately 15 kB/s per observer before packet compression). Clients blend
snapshots and use the same rounded-surface footprint for rain and cloud columns.

## Gameplay and controls

- Rain, snow and lightning are regional. Existing biome precipitation type,
  exposure and roof checks still apply.
- Farmland, cauldrons, fire, wet entities, fishing, mob weather behavior,
  monster-spawn darkness and positional loot weather predicates use local
  weather through spatial queries or scoped entity/block updates.
- Rain-column opacity, splash particles, sounds, sky darkening and weather
  attributes follow the local field. Distant storm clouds can remain visible
  from a dry region.
- `/weather clear`, `/weather rain` and `/weather thunder` apply temporary
  planet-wide overrides. Clear stops precipitation while allowing dry clouds.
  Transitions take about five seconds, plus snapshot interpolation.
- Minecraft 26.3 accepts tick durations and time suffixes, for example
  `/weather thunder 60s`. The override expires back into the evolving natural
  weather.
- `minecraft:advance_weather` freezes transport, detail motion and remaining
  override duration. Manual weather commands still transition while it is
  disabled. Pausing the game or freezing server ticks also pauses simulation.
- Weather has its own saved elapsed-tick clock. `/time` and a paused solar clock
  do not move or reset storms. Celestial day/night timing, phases, eclipses,
  gravity and resting/respawn behavior retain their existing rules.
- Lunar and vacuum locations have no local precipitation. Observers there still
  receive the planetary field for distant clouds.

Positionless server weather queries mean that weather exists somewhere on the
planet. Code requiring weather at a particular location should use
`WeatherWorld.rainAt`, `thunderAt`, or `WeatherWorld.at` around a vanilla query.
Loot contexts without an origin retain the positionless fallback.

## Rendering and persistence

Photon evaluates finite low/middle/high cloud volumes, with moisture-dependent
bases, billowed convective tops, layer shear and high ice wisps. Visible clouds,
cloud shadows and reflected skies share the density evaluator. History uses the
weather clock and the previous camera/body frame. Complementary samples the
same regional atlas in its cloud and shadow passes. Native/Sodium uses bounded,
translucent low/middle/high shells with simpler lighting; these also supply
Complementary's distant planetary clouds to lunar observers.
Native shells respect the cloud option independently of terrain render distance,
and blend continuously between the ground sky and the orbital atmosphere.

The field and detail coordinates are body-anchored and continuous across cube
seams. Small and large worlds use the existing independent cloud and atmospheric
height envelopes. Shader cloud quality/toggle settings still apply.

Exact simulation state, geography, clock and override envelopes are stored in
`vanadium_worlds:weather` saved data. Network quantization is separate from persistence.
Existing worlds acquire this data on load without changing terrain or saves'
celestial configuration.
