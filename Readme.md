# Distant Horizons – Seed Edition (unofficial)

An unofficial, modified build of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) that shows terrain you haven't explored yet on multiplayer servers, by calculating it on your own computer from the world seed.

![Badlands, a savanna and a desert coast with terrain up to the horizon](images/badlands.jpg)

*The server only sends chunks up to 8 chunks away here. The rest of the horizon was calculated from the seed.*

> **Made with AI.** All changes in this repository compared to the original mod were written by AI (Claude, using Claude Code), based on requests from the repository owner.
> The original Distant Horizons mod was made by James Seibel and the Distant Horizons team, not by AI as part of this project.

This project isn't affiliated with or supported by the Distant Horizons team. Please don't report problems with this build to them.

## What's different

- **Seed terrain on multiplayer.** The server doesn't need any mod. Real chunks always replace calculated ones.
- **Finds the seed itself.** While you play in the Overworld, the bedrock and the structures around you (villages, ruined portals, igloos, desert pyramids, jungle temples, swamp huts) are remembered. A few structures are usually enough to calculate the seed; otherwise it's calculated once you go to the Nether, usually in less than a second. Nothing is sent to the server. Off by default, turn it on with **Find The Server's Seed** where it's allowed.
- **`/seed` and F3 show the seed** once the mod knows it, even if you aren't an operator. Click on the number in the chat to copy it.
- **The whole horizon after a few seconds.** Terrain past the closest area isn't generated chunk by chunk. A solver calculates only its height and climate directly from the seed, thousands of times faster than generating the chunks.
- **Forests, snow, villages, temples and outposts** in the distance, simplified. Closer than 32 chunks (adjustable) everything has its real shape. Past about 3,000 blocks groups of trees are drawn as one and buildings are plain boxes, so both stay visible up to about 12,000 blocks. Even farther away trees only color the ground.
- **Fast rendering.** Distant terrain is drawn from a few shared buffers, and terrain hidden behind mountains is skipped.
- **No holes while moving.** Distant terrain stays visible until the real chunks have loaded.
- **Terrain ahead first.** While you move, terrain improves in rings around you, and each ring starts with the direction you're going. This also works at elytra speed, where generation was paused before. Can be turned off with **Improve Terrain Ahead First**.
- **The Nether from the seed.** Its floors, ceilings, lava lakes and biomes are calculated like the Overworld. Before, a flat placeholder was generated and stored up to the maximum distance.
- **Dark caves.** Where a cave continues past the loaded chunks you see darkness instead of the terrain outside.
- **Everything stays saved.** Explored and generated terrain was always kept. Now the calculated horizon and the structures found in it are too, in a file of at most 64 MB per dimension, so they don't have to be calculated again the next time you join. Renaming a server in your server list doesn't lose its terrain anymore, as long as its address stays the same.
- **Correct badlands on Minecraft 26.3 and newer.** The pillars in eroded badlands were made of stone in earlier versions. Terrain that was already saved this way is found once and generated again. If you share terrain, all players should update.
- **Detailed buildings.** Farms, towers and houses keep every floor that can be seen from the outside. Before, only 6 layers per column were kept by default, so tall mob farms turned into dark, solid blocks. Floors in complete darkness get a little light in the distance so you can tell them apart. Layers nobody can see, like ore inside a mountain, are joined instead. Can be turned off with **Detailed Buildings**.
- **Soft, rounded terrain edge** that fades into the sky.
- **FPS limits.** Generation pauses below 70 FPS while moving, 40 while standing still and 30 while zoomed in. All three can be changed.
- **Zoom key** (hold <kbd>C</kbd> by default) with adjustable strength. The zoomed area gets more detail first, and only what you can see is loaded.
- **Up to 16,384 chunks far.** Mountains get some haze depending on their distance, so you can tell which ones are closer. It starts past 256 chunks and follows the fog settings.
- **Shared terrain (optional).** With a small server plugin, players see what others explored, built, or generated. See [below](#server-plugin).
- **Far away players (with the plugin).** On a server with the plugin you see the other players with their skin and name, also thousands of blocks away. Can be turned off with **Show Far Players**.

### Pictures

![A mob farm in the distance, before as solid blue pillars and after with all its floors](images/farm.jpg)

*A mob farm about 220 blocks away, with **Detailed Buildings** off and on.*

![The Nether, before with flat gray walls in the distance and after with real terrain](images/nether.jpg)

*The Nether in the previous version and in this one.*

![Snowy mountains with a pillager outpost, a frozen ocean behind them](images/snow.jpg)

*Snowy mountains with a pillager outpost.*

All pictures were taken in a separate test world on Minecraft 26.3.

### Measurements

Measured with Minecraft 26.3, a render distance of 1000 chunks and an i5-10400F with a GTX 1660 Super, standing still for about a minute after joining with an empty Distant Horizons folder:

| | First release | Third release |
|---|---|---|
| Terrain visible up to | about 2,000–2,900 blocks | 16,000 blocks, complete after about 15 s |
| CPU use (limited to 60 FPS) | 49% | 21% |
| Disk space | 20 MB | 7 MB |

At 4096 chunks the horizon is 65,536 blocks away. It was complete after about 15 seconds and ran at about 60 FPS with VSync, and CPU use dropped to 2–6% once everything was loaded (with the detailed distance set to 0). 16,384 chunks (262,144 blocks) also work and were complete after about 20 seconds, but look almost the same.

Zooming in 6 times, and joining a world for the first time with the detailed distance set to 100 chunks:

| | Third release | This version |
|---|---|---|
| 90% of the zoomed view has its final detail after | 11 s | 1.8–2.6 s |
| Same when zooming in there again | 11 s | under 0.2 s |
| Terrain up to 1,000 blocks away has its final detail after | 6.5–7.0 s | 4.4–4.7 s |
| Same up to 15,500 blocks | 7.9–8.3 s | 5.0–6.4 s |

Flying at about 39 blocks per second (elytra with rockets), without an FPS limit:

| | Second release | Third release |
|---|---|---|
| Terrain about to be reached that already has its real shape, 26.3 | 26% | 86% |
| Same on 26.2 | 7% | 57% |
| Average FPS on 26.3 | 379 | 341 |
| Average FPS on 26.2 | 234 | 207 |

This uses about 1.5 to 2 times as much CPU while flying. Below the FPS limit generation still pauses.

Real terrain is generated faster in this version, since only the part of each chunk that can be seen from outside is calculated. Terrain about to be reached that already has its real shape in the same flight:

| | Third release | This version |
|---|---|---|
| 26.4.1 | 73–87% | 93–96% |
| 26.3 | 95% | 99–100% |
| 26.2 | 59–67% | 69–73% |
| 1.21.11 | 26–43% | 63% |
| 1.21.1 | 26% | 90% |

Average FPS was up to about 11% lower, since more detailed terrain is drawn. The values of the third release differ from the first table because every flight is a bit different.

In the Nether for about 45 seconds:

| | Second release | Third release |
|---|---|---|
| Average FPS at a lava lake | 551 | 316 |
| Average FPS in a crimson forest | 391 | 368 |
| Disk space | 8.2 MB, almost only flat placeholders | 4.5 MB |

It's slower because there is terrain to draw now, before you saw gray walls.

A mob farm with 22 floors ran at 190 instead of 193 FPS from 220 blocks away, and at 178 instead of 182 FPS from 550 blocks away, with **Detailed Buildings** on instead of off.

These are single runs on one computer, yours will be different.

### Known limits

- Calculated terrain isn't exact. Compared with really generated terrain, 76% of the heights were identical and 93% differed by at most 2 blocks. Caves, overhangs and small details are missing.
- In the Nether, tunnels carved by the game, fortresses and bastions are missing until the real terrain was generated, and huge fungi are simplified. Real terrain is generated up to 32 chunks away (adjustable), because walls block the view long before that.
- The End is only generated on Minecraft 26.3 and newer.
- At elytra speed, terrain to your left and right mostly stays simplified until you slow down.
- Shaders (Iris) weren't tested with the new renderer.

## Requirements

Minecraft Java Edition with Fabric Loader and Fabric API. Use the jar that matches your version:

| Minecraft | Tested with |
|---|---|
| 26.4, 26.4.1 | 26.4.1 |
| 26.3 | 26.3 |
| 26.2 | 26.2 |
| 1.21.11 | 1.21.11 |
| 1.21, 1.21.1 | 1.21.1 |

The source still contains the original code for other versions and loaders, but the new features weren't tested there.

## Installation

1. Back up `config/DistantHorizons.toml` and the `Distant_Horizons_server_data` folder in your `.minecraft` folder.
2. Remove any other Distant Horizons jar from the `mods` folder.
3. Put the jar from this repository's **Releases** page in the `mods` folder.
4. Join a server. If you know its seed, write it in `config/DistantHorizons-seeds.txt` (created when you join), one seed per line, and join again.
5. If you don't know it and the server allows it, turn on **Find The Server's Seed** in the settings, then walk around in the Overworld; if that isn't enough, go to the Nether. Once the seed is found it shows on F3 and with `/seed`, and it's saved in the same file.

The seed can only be found if the server uses Minecraft's normal bedrock. Servers with flat bedrock or their own world generation don't work.

A seed is only used if it matches the server, so a wrong seed doesn't show wrong terrain. Up to Minecraft 26.3 servers send a hash of their seed that is compared. Newer servers don't, so the first chunks you receive are compared with the terrain of each seed instead.

Seed terrain isn't used if the server has Distant Horizons itself, and it can't match servers with custom world generation.

**Only use this where it's allowed.** Finding the seed and seeing unexplored terrain can count as cheating on some servers.

## Settings

Everything is in **Options → Distant Horizons → Seed Terrain & Zoom**. The zoom key can be changed in Minecraft's **Controls** menu.

To see farther than 256 chunks, also raise **LOD Chunk Render Distance Radius** in the main Distant Horizons menu.

If you used the first release, your old settings are kept. Set the detailed distance to 32 and the number of tasks to 1 to get the CPU use from the table.

## Server plugin

**Distant Horizons Share** is an optional plugin for Paper servers. The server doesn't generate anything, it only stores what the players' computers explored or generated and sends it to everyone who has this mod.

- Players who don't have the seed also see the shared terrain.
- Players that are close to each other split up the work, so nothing is generated twice.
- Buildings become visible from far away for everyone, including changes made while others are far away.
- Players with the mod see where the other players in the same world are, also far away (`share-player-positions` in the config). Spectators, invisible players, players hidden by other plugins and players with `distanthorizonsshare.players.hidden` are never shown.

It was tested with Paper 26.4.1, 26.3, 1.21.11 and 1.21.1, with up to two players at the same time.

1. Put `DistantHorizonsShare.jar` in the server's `plugins` folder and restart the server.
2. Optionally change `plugins/DistantHorizonsShare/config.yml`: bandwidth and storage limits, worlds that aren't shared, and whether the server provides its seed.

`/dhshare` shows how much is stored. Players can turn sharing off with **Share terrain** in the mod's settings, and the permissions `distanthorizonsshare.download` and `distanthorizonsshare.upload` control who takes part.

Before you install it:

- **Everyone with the mod can see bases** that any other player with the mod has been close to, and modified clients could notice where new terrain is being explored right now. Exclude worlds where that isn't wanted.
- **`share-seed` lets players read the world seed**, which can be used to find ores and structures. It's off by default. If it's on, players see the whole horizon without having to configure anything.
- The server can't check whether uploaded terrain is real. A player with a modified client could upload wrong terrain, so only allow uploads for players you trust.

## Building

Needs a Java Development Kit (JDK) 25 or newer. Replace the version with `26.4.0`, `26.2.0`, `1.21.11` or `1.21.1` for the others.

```
./gradlew -PmcVer=26.3.0 :fabric:assemble
./gradlew -p paper-plugin build
```

The jars will be in `fabric/build/libs` and `paper-plugin/build/libs`.

The original readme is in [Readme-original.md](Readme-original.md).

## Ideas this builds on

- Matthew Keeter, [Massively Parallel Rendering of Complex Closed-Form Implicit Surfaces](https://www.mattkeeter.com/research/mpr/keeter_mpr20.pdf): skipping parts of a formula that can't affect an area
- Brandon Lloyd and Parris Egbert, [Horizon Occlusion Culling for Real-time Rendering of Hierarchical Terrains](https://scholarsarchive.byu.edu/facpub/1070)
- Finding a seed from bedrock: [19MisterX98](https://github.com/19MisterX98/Nether_Bedrock_Cracker) and [MiranCZ](https://github.com/MiranCZ/BedrockSeedCracker). This mod uses its own calculation, which runs on the CPU

## License

Distant Horizons is Copyright (C) 2020 James Seibel and licensed under the [GNU LGPL v3](LICENSE.LESSER.txt) (which extends the [GNU GPL v3](LICENSE.txt)). This modified version uses the same license. It was modified in December 2026.

The Distant Horizons logos are © 2024 by Pankakes and licensed under [CC BY-SA 4.0](LICENSE-LOGOS.txt).
