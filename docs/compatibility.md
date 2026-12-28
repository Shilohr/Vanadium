# Supported versions

[Installation and upgrades](../README.md#install-and-upgrade) · [Migrating from Cubism](MIGRATION.md)

## Fabric

| Minecraft | Vanadium | Minimum loader | Java | Required mod |
| --- | --- | --- | --- | --- |
| 26.4, 26.4.1 | 0.5.8 | [Fabric Loader](https://fabricmc.net/use/installer/) 0.20.1 | 25 | [Fabric API 0.170.1+26.4.1](https://modrinth.com/mod/fabric-api/version/PBs6hru1) |
| 26.3 | 0.5.7 | [Fabric Loader](https://fabricmc.net/use/installer/) 0.20.1 | 25 | [Fabric API 0.165.0+26.3](https://modrinth.com/mod/fabric-api/version/EQKgpeKu) |

Use matching Minecraft and Vanadium versions on the client and server. Remove
Cubism before installing Vanadium. The Fabric API build labeled `+26.4.1`
supports both 26.4 and 26.4.1.

### Optional integrations

Vanadium works without these mods. Follow each mod's own dependency requirements.

| Use | Fabric versions for Minecraft 26.4 and 26.4.1 |
| --- | --- |
| Rendering and shaders | [Sodium 0.9.4](https://modrinth.com/mod/sodium/version/Q5eO2uNw) and [Iris 1.12.5](https://modrinth.com/mod/iris/version/nBF8yX1c) |
| Client utilities | [Entity Culling 1.12.3](https://modrinth.com/mod/entityculling/version/kPeEL9g4), [Xaero's Minimap 26.6.4](https://modrinth.com/mod/xaeros-minimap/version/RtnsXSIr) and [Xaero's World Map 1.47.5](https://modrinth.com/mod/xaeros-world-map/version/b2k8JmOb) |
| World generation | [Chunky 1.5.123](https://modrinth.com/mod/chunky/version/bxJB76HB) and [Lithostitched 2.0.9](https://modrinth.com/mod/lithostitched/version/acSsBxLl) |
| Optimization | [Lithium 0.27.1](https://modrinth.com/mod/lithium/version/8yeb3Imo) |
| Orbital sample reuse (26.4 only) | [Beryllium 0.3.0 for 26.4](https://github.com/Shilohr/Beryllium/releases/tag/v0.3.0) |

- Install [Beryllium](BERYLLIUM.md) on the server or in single-player for
  orbital sample reuse. Its 26.4 build requires that exact game version.
- [The orbital surface](ORBITAL_SURFACE.md) works on both releases without
  Voxy. The listed 26.3 builds of Voxy and Voxygen do not support 26.4 or 26.4.1.
- For [Photon support](PHOTON.md), select the original Photon v1.4 ZIP in Iris.
  Other revisions do not receive the v1.4 shader changes.
- Both listed Xaero mods include XaeroLib. Lithostitched can change the
  layout of newly generated structures such as trial chambers.

### Minecraft 26.3 archive

| Use | Fabric versions for Minecraft 26.3 |
| --- | --- |
| Orbital sample reuse | [Beryllium 0.3.0](https://github.com/Shilohr/Beryllium/blob/main/docs/compatibility.md#fabric) |
| Rendering and shaders | [Sodium 0.9.3-beta.1](https://modrinth.com/mod/sodium/version/g6ju16VJ) and [Iris 1.11.7](https://modrinth.com/mod/iris/version/vTN4NRGW) |
| Distant terrain | [Voxy 0.2.20-beta](https://modrinth.com/mod/voxy/version/iIrM8ZKQ) and [Voxygen 3.0.0](https://modrinth.com/mod/voxy-worldgen/version/FZLopf8z) |
| Client utilities | [Entity Culling 1.11.3](https://modrinth.com/mod/entityculling/version/X1g3VhTx) and [Xaero's Minimap 26.6.2](https://modrinth.com/mod/xaeros-minimap/version/MfxfgXaO) |
| World generation | [Chunky 1.5.66](https://modrinth.com/mod/chunky/version/86FKD9qx) and [Lithostitched 2.0.6](https://modrinth.com/mod/lithostitched/version/pZgI6b2t) |

- Voxy 0.2.20-beta requires Sodium 0.9.2 or a matching 0.9.3 build.
- Xaero's Minimap also requires XaeroLib.
