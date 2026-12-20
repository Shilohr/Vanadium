# Orbital surface

Vanadium renders the planet visible from space. Voxy is optional and
does not supply this mesh.

## Detail and geometry

Each cube face is a quadtree of 16×16-cell tiles. Selection follows projected
cell size, terrain height variation, coastlines and camera distance. A 25%
hysteresis margin reduces LOD oscillation. Parents remain visible until all
four children arrive.

The renderer selects at most 240 leaves (122,880 triangles). On an 8,192-block
world, a level-four tile samples every 32 blocks instead of the old 128-block
spacing; closer views can reach level eight, or two-block spacing. This is a
view-dependent budget, not a uniform whole-planet resolution guarantee.

Samples are radial positions in the physical cube frame. Generator heights
already include rounded edges and are not displaced by another rounded mesh.
Shared edges choose a canonical storage face. Fine boundaries lie on the
neighboring coarse triangle planes, including cube corners. Reciprocal-radius
interpolation preserves those planes under radial projection.

Photon and Complementary read the same stitched surface atlas. A page table
selects each tile; ray traversal tests its actual triangles. Photon reflections
interpolate the same vertex colors and use the relief normals. Mesh and atlas
uploads are committed together before the sky render pass. Photon invalidates
cloud history when that surface revision changes. Native meshes retain TAAU
viewport alignment.

On a surface, the sky pass clips the local body's mesh inside the effective
chunk range, with one chunk of overlap at the boundary. This keeps triangles
between sampled roofs or plants out of gaps in nearby blocks. From space the
full surface is visible.

## Surface data

The server captures generated chunks on its own thread. Each immutable snapshot
records the top visible block height, map color, biome-tinted grass/leaves, water
depth tint, and cold-biome state. This includes exposed tree canopies, roofs,
structures and player edits where they are resolved by the selected sampling grid.
Block, piston and fluid changes coalesce into new snapshots. Region invalidations
reach all connected observers, including those in the lunar dimension, even when
the server has evicted a tile still retained by a client.

Uncached columns use the actual generator's base height and rounded sea level,
with estimated biome colors. Sampling never loads or generates chunks. This is
a surface heightfield: caves, interiors, overhang undersides and subpixel blocks
are represented by normal chunk rendering on approach.

Snapshots and sampled tiles persist in the dimension's `data/vanadium-orbital-v1.dat`
or `data/vanadium-orbital-v2.dat` for dynamic bodies. The file has a version, seed and layout header and
is replaced atomically. It is a rebuildable rendering cache. It does not modify
chunk data or generation settings. Evicted or uncached columns revert to estimates
until their chunks are available again.

## Budgets

- Up to four chunk snapshots or 1.5 ms of snapshot work per server tick; an
  individual snapshot completes before that budget is checked.
- One coordinator and up to four lower-priority sampling workers per active
  world. Only immutable snapshots and generator queries run off-thread.
- At most 8,192 captured chunks and 768 sampled tiles in the per-world cache.
  Each sampler retains at most 8,192 estimated columns.
- Client cache: at most 768 tiles. Selection runs four times per second;
  mesh/atlas construction runs on one worker with at most one build pending.
- Each client supplies a replacement priority window of at most 32 tile IDs,
  so turning or descending cancels queued work for an old view. Server turns
  service at most two tiles and rotate among players.

A cold, unexplored large-world view refines progressively; populated caches
avoid repeating its terrain queries on later visits and reloads. The six root
tiles provide an initial complete body while finer data streams.
