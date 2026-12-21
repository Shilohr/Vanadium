# Solar systems

## Creating a system

Open **Customize** on the Vanadium world preset. The **Overworld** tab opens
with the terrain preview and seed controls. **Solar System** switches to the
star, planets, moons and forecast. Both tabs share a single draft. The editor
remembers the selected solar body and camera when you visit the Overworld.
If you rename it, the inspector shows both the name and its role, for example
**Terra · Overworld**.

### Solar System

The tree shows the star, planets and their moons. **+ Planet** adds a planet; **+ Moon**
adds a moon around the selected body. Scroll the tree and click its branch
symbols to collapse or expand descendants. Arrow keys also navigate the tree.

Additional planets default to **Overworld 2**, **Overworld 3**, and so on. Adding
moons does not advance planet numbering. Existing names and physical IDs are
preserved; `home` remains the Overworld's internal ID.

To configure a new planet, choose **+ Planet → Body → Edit world** or select
the planet and open **Planet world**. Click the name above the cube to cycle
through editable planets. The same seed search, presets, terrain, climate,
face restrictions, size and generation controls apply to each planet. Choose
**Done** from any planet. The Overworld remains the starting world.

Wide windows show the tree, preview and inspector together. On compact windows,
**Bodies** opens the tree in the sidebar. Select **Body**, **Orbit** or
**Rotation** to edit the selected object, or **Events** to inspect impacts.
Click the active inspector tab to give the preview more room.

- **Body:** name, size, rounding, surface gravity and material. Editable worlds use
  diameter in chunks; procedural bodies and the star use radius in blocks.
- **Orbit:** distance, position and velocity relative to the parent. Moving
  a parent carries its children's relative initial conditions. **Circular
  orbit** estimates an initial tangential velocity; other bodies can perturb it.
  When a parent grows, the editor checks each moon's closest approach. If
  the orbit would enter the enlarged travel envelope, the editor places the
  moon at least four parent radii away, center to center, and sets a circular
  velocity in its orbital plane. Atmosphere, travel clearance and sibling
  moons can require a wider orbit. Growing the planet again scales the
  automatic fit. Safe custom orbits can be closer. Undo restores the size
  and orbits together.
- **Rotation:** rotation period in shared ticks, axial tilt relative to the
  orbital plane, axis longitude and orientation phase. Zero stops rotation.
  **Reverse** changes spin direction. **Tidal lock** sets the initial spin and
  orientation appropriate to the current orbit. Phase measures a body-fixed
  meridian around the spin axis and wraps at 360°; stopped bodies use the orbital
  pole as their reference. Changing only the period retains orientation.

New worlds start with a slower spin. At 20 ticks per second, the Overworld
turns once in about 39.6 minutes. Added planets and moons start at 48,000
ticks (40 minutes) per turn. The original Moon starts with one turn per
two orbits. Choose **Tidal lock** to start it with one turn per orbit.
These defaults do not rescale orbital speeds or the shared clock. Saved
systems and periods entered in **Rotation** keep their own values.

### Overworld and planet worlds

- **Seed:** enter a number or name, roll a **Random seed** or **Copy seed**
  to the clipboard. If the field is blank, Copy uses the resolved random
  number. The arrows beside the field navigate this planet's seed history.
  Changing an additional planet's seed affects only that planet. Changing
  the Overworld seed shifts every body's seed by the same amount, so set
  the Overworld seed first if you want specific seeds on other planets.
- **Terrain:** noise/flat generation, deepslate/core depths and the three
  flat-layer blocks. The pickaxe toggles the preview's cutaway; its handles
  also adjust layer depths.
- **Size:** diameter and edge rounding. **Apply All** updates the terrain
  preview and the same values in the solar **Body** inspector.
- **Climate** and **Faces:** climate pattern, temperature, humidity,
  land/ocean balance and surface-biome choices per face. Click a face label
  on the cube to open that face's list. **Allow all**
  clears the selected face's restriction.
- **Generation:** pre-generation and extra item sources.
  Pre-generation is available through 128 chunks across; larger worlds generate
  chunks as explored.

New planets generate from their own settings, including the selected layers,
biomes and structures. **Generate Structures** in world creation applies to
the whole system. Moons, remnants and planets saved without individual world
settings retain their procedural terrain. Their **Terrain** and **Close-up**
views approximate the procedural surface. A failed terrain preview exposes
**Retry Preview** under **Seed**.

Under **Seed**, open **Biomes** or **Structures** to choose what a seed must
contain. Filter either list by name; hidden checks still count. Green marks
highlight biomes or pin structures on the preview. Requirements find matching
seeds; **Faces** controls generation. Presets in **Seed** and **Climate**
replace the current planet's climate, face biomes and search requirements. Select a
preset or paste a share code to preview its settings. Use **Save** to keep a
named copy, or **Use Preset** to apply it to this draft.
**Search** starts only when requested, from Seed or either requirements list.
**Stop search** keeps the best partial match, or the current seed if nothing
matched. Changing terrain, requirements or the planet being edited stops an active search; request Search again
for the new settings. **Reset Climate & Search** restores default climate and
face-biome choices and clears search requirements.

### Editing and preview controls

Scroll over the inspector, use its arrows, or focus an inspector control and use Page Up/Down to reach additional
fields and tools. Bounded angles and rounding have sliders beside their precise
numeric inputs. Editable worlds' diameters and rounding use whole numbers compatible with
the terrain settings. Edge rounding is at least 2 blocks, at most 96 blocks,
and strictly smaller than the planet's radius.

Pending text survives switching bodies, tabs, views and window sizes. An asterisk
marks an edited body. **Apply All** (Ctrl+Enter) validates every pending field and
commits them together. Changed solar starting conditions restart prediction at tick zero; a
validation with no solar change retains the forecast. Invalid input remains
available for correction; the inspector opens the first invalid field.
**Done** also applies all pending fields before returning the configuration to
world creation. **Reset Fields** discards only the selected body's unapplied
text. **Cancel** or Escape discards the entire editor session.

**Undo/Redo** (Ctrl+Z / Ctrl+Y or Ctrl+Shift+Z) tracks configuration changes,
including terrain, seed, requirements, presets, adding/removing bodies and
material/orbit/rotation tools. Undo first
discards pending text; Redo can restore it. Configuration history is separate
from forecast rewind. Undo/Redo that changes solar starting conditions also restarts
the forecast. Tools apply valid pending edits before making their change.

Drag the preview to orbit the camera, Shift+drag to pan, scroll to zoom, and
click a body to select it. **Focus** centers the selected body; **Fit System**
fits the current system. With the preview focused, arrows orbit, Shift+arrows
pan, +/- zoom, F focuses and Home fits. Each view retains its camera through
navigation and resizing. **System**, **Terrain**, **Close-up** and **Sky** choose the
view; compact layouts use one cycling view selector. In Sky, **Face** and **Site**
move the observer over the selected body's rounded surface.

In **System**, small stars have golden rays, planets have a blue square outline
and moons have a light diamond outline. Gold corners mark the selection.
When a moon would overlap its parent, its marker moves outward and a line
points back to its projected position. Click the marker or name to select it.
Zooming in reveals the true separation. The forecast, grid, other views and
actual orbits always use the physical positions.

**Grid** toggles a Sun-centered reference plane aligned with the default orbital
plane. Minor spacing adapts to zoom, every fifth line is major, and distant lines
fade. Labels use blocks and orbital-plane U/V coordinates, not the inspector's
parent-relative Cartesian X/Y/Z. **Top View** looks normal to that plane with U
right and V up, retaining zoom and pan.

Playback, **Start**, the timeline and impact navigation operate on the forecast.
Its cursor follows playback; the blue rail shows how much prediction is available.
Orange impact markers open the **Events** inspector and seek to that event.
Hover event entries for full source names and energy accounting. Left/Right on
the timeline step through time, Home rewinds, and End seeks to the available end.
Space toggles playback with the preview or timeline focused. The 1/10/100-day
forecast scale uses **24,000 shared ticks per day**, not a body's solar day.
Scrubbing never changes configured starting conditions. Terrain always previews
starting generation settings; switching to it pauses the forecast display and
retains its cursor.

**Done** returns the shared terrain, seed and solar draft directly to Minecraft's
world-creation screen. A new world completed through this workspace selects
dynamic simulation. Existing worlds without a draft retain their analytic system.

## Clock and travel

One simulation drives both the editor forecast and live body positions and
orientations. Body-local daylight follows the actual sun direction, including
axial tilt, spin direction and eclipses. The body preview's solar-day readout is
an instantaneous estimate; inclined and eccentric systems need not have a
constant solar-day length.

The existing shared clock's pause and rate controls apply. Forward jumps
integrate intervening substeps and collisions; large jumps can take several
server ticks to finish. While catching up, the clock waits. Sleeping rests
the player without skipping orbital time.

Setting the clock backwards changes its label, not physical history. There
is no destructive live-rewind command: reversing impacts requires restoration
of the corresponding complete world save, including players and dimensions.
The editor can rewind exactly from its prediction checkpoints.

Use `/celestial` to list current physical IDs and `/celestial body <id>` to
find a safe daylight landing. Creative flight also transfers between bodies
as their local gravity becomes dominant.

Older editor versions could leave the original Moon on the small preset's
orbit after enlarging the Overworld. On load, Vanadium corrects that orbit
if it still lacks clearance. It also recognizes the close circular orbit
from the previous one-time repair. For an Overworld with a radius of 10,000
blocks, the new fit starts at 40,000 blocks unless more clearance is needed.
Only the Moon's current position and velocity change. The simulation then
continues under gravity, so the distance can vary.

`/celestial moon` targets the original Moon. It can also repair an older
custom orbit that started too close and still lacks clearance. The Moon
keeps its terrain, size, spin, name and seed. A normal eclipse can still
prevent a daylight landing; try again when the Sun is visible.

## Collisions and persistence

Physical IDs are independent of terrain containers. An impact records its
source states and descendants before new terrain is exposed. Retired source
terrain remains available for inheritance. Surviving voxels, block-entity
contents, players, beds, loaded entities and archived entity passenger trees
follow the stored lineage. Non-player entity transfers have their own
copy-on-write receipts and replay deduplication.

The simulation and impact journal are in `vanadium/solar-state.json` inside
the world; entity receipts are in `vanadium/entity-transfers/`. Additional
terrain uses `dimensions/vanadium_worlds/body/<physical-id>/`. The Overworld's
terrain stays in its original container. Surface caches and weather belong
to each dimension. Keep these files together when copying or restoring saves.

Old Vanadium/Cubism saves retain their terrain IDs and analytic orbits;
opening them does not opt them into destructive collision simulation.

## Physical and rendering model

This is a deterministic reduced model in blocks and shared ticks, with
`G = 1` and masses expressed as gravitational parameters. It uses adaptive
kick-drift-kick integration, mutual gravity, rounded-cube contact,
equilibrium-tide damping, strength/binding thresholds, mergers, hit-and-run
outcomes, fragmentation, spin breakup and tidal disruption. Impact accounting
includes mass, composition, linear/angular momentum, rotational energy,
self-binding, external gravitational potential and heat. Unresolved material
remains in massive debris bodies.

It is not a hydrodynamic or planetary-material solver. Material strengths,
binding coefficients and the largest-remnant/ejecta laws are game-scale
approximations inspired by [Leinhardt & Stewart's collision regimes](https://arxiv.org/abs/1106.6084).
Terrain uses deterministic, mass-weighted voxel partitions and integer
translations; overlapping/crushed crust is reduced to remnant material.
Vanilla states that cannot represent sideways blocks keep a representable
orientation. Interiors, fluids, thermal chemistry and detailed shock waves
are not continuum simulations.

The editor allows 32 initial bodies and the live simulation retains up to
128 massive bodies. Accretion at the resolution limit retains mass. A bound,
tidally and rotationally stable fragment is classified as a moon after 512
shared ticks. Its orbit is always integrated, rather than constrained to its
tree parent.

Native rendering draws all bodies. Adaptive terrain detail is retained for
the eight most visually significant landable bodies. Photon uses the nearest
atmosphere and the selected secondary body, plus the 16 most significant
additional bodies for distant depth, eclipses and off-screen reflections.
Pack interfaces with one moon light use the strongest angular reflector.
