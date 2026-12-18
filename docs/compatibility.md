# Supported versions

[Installation and upgrades](../README.md#install-and-upgrade) · [Migrating from Cubism](MIGRATION.md)

## Fabric

| Minecraft | Vanadium | Minimum loader | Java | Required mod |
| --- | --- | --- | --- | --- |
| 26.3 | 0.5.5+orbital.4 | [Fabric Loader](https://fabricmc.net/use/installer/) 0.20.1 | 25 | [Fabric API 0.165.0+26.3](https://modrinth.com/mod/fabric-api/version/EQKgpeKu) |

Use matching Vanadium versions on the client and server. Remove Cubism before
installing Vanadium. The Fabric API link is for this Minecraft release.

### Optional integrations

Vanadium works without these mods. Follow each mod's own dependency requirements.

| Use | Fabric versions for Minecraft 26.3 |
| --- | --- |
| Orbital sample reuse | [Beryllium 0.3.0](https://github.com/Shilohr/Beryllium/blob/main/docs/compatibility.md#fabric) |
| Rendering and shaders | [Sodium 0.9.3-beta.1](https://modrinth.com/mod/sodium/version/g6ju16VJ) and [Iris 1.11.7](https://modrinth.com/mod/iris/version/vTN4NRGW) |
| Distant terrain | [Voxy 0.2.20-beta](https://modrinth.com/mod/voxy/version/iIrM8ZKQ) and [Voxygen 3.0.0](https://modrinth.com/mod/voxy-worldgen/version/FZLopf8z) |
| Client utilities | [Entity Culling 1.11.3](https://modrinth.com/mod/entityculling/version/X1g3VhTx) and [Xaero's Minimap 26.6.2](https://modrinth.com/mod/xaeros-minimap/version/MfxfgXaO) |
| World generation | [Chunky 1.5.66](https://modrinth.com/mod/chunky/version/86FKD9qx) and [Lithostitched 2.0.6](https://modrinth.com/mod/lithostitched/version/pZgI6b2t) |

- [Beryllium](BERYLLIUM.md) can be installed independently on either side.
  Install it on the server or in single-player for orbital sample reuse.
- Voxy 0.2.20-beta requires Sodium 0.9.2 or a matching 0.9.3 build.
  [The orbital surface](ORBITAL_SURFACE.md) works without Voxy.
- For [Photon support](PHOTON.md), select the original Photon v1.4 ZIP in Iris.
  Other revisions do not receive the v1.4 shader changes.
- Xaero's Minimap also requires XaeroLib.
