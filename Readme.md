# Distant Horizons – Seed Edition (unofficial)

An unofficial, modified build of [Distant Horizons](https://gitlab.com/distant-horizons-team/distant-horizons) that shows terrain you haven't explored yet on multiplayer servers, by generating it on your own computer from the world seed.

> **Made with AI.** All changes in this repository compared to the original mod were written by AI (Claude, using Claude Code), based on requests from the repository owner.
> The original Distant Horizons mod was made by James Seibel and the Distant Horizons team, not by AI as part of this project.

This project isn't affiliated with or supported by the Distant Horizons team. Please don't report problems with this build to them.

## What's different

- **Seed terrain on multiplayer.** The server doesn't need any mod. Real chunks always replace generated ones.
- **Closest and visible terrain first.** A quick rough layer is generated first, then the area around you gets full detail, starting with forests.
- **Villages and trees.** Full detail nearby, simplified buildings farther away. Simplified distant trees are optional and off by default.
- **No holes while moving.** Distant terrain stays visible until the real chunks have loaded.
- **Soft, rounded terrain edge** that fades into the sky where the generated terrain ends.
- **FPS limits.** Generation pauses below 70 FPS while moving, 40 while standing still and 30 while zoomed in. All three can be changed.
- **Zoom key** (hold <kbd>C</kbd> by default) with adjustable strength. The zoomed area is generated in more detail.
- **Up to 1000 chunks and more.** 1000 chunks were tested, this costs a noticeable amount of FPS.

## Requirements

- Minecraft Java Edition **26.3** with Fabric Loader and Fabric API

Only this version and loader were built and tested. The source still contains the original code for other versions and loaders, but the new features are only written for Minecraft 26.3 on Fabric.

## Installation

1. Back up `config/DistantHorizons.toml` and the `Distant_Horizons_server_data` folder in your `.minecraft` folder.
2. Remove any other Distant Horizons jar from the `mods` folder.
3. Put the jar from this repository's **Releases** page in the `mods` folder.
4. Join a server once. This creates `config/DistantHorizons-seeds.txt`.
5. Write the server's world seed in that file, one seed per line, and join again.

Servers send a hash of their seed to every client. Terrain is only generated if it matches a seed in the file, so a wrong seed never shows wrong terrain.

Seed terrain isn't used if the server has Distant Horizons itself, and it can't match servers with custom world generation.

**Only use this where it's allowed.** Seeing unexplored terrain can count as cheating on some servers.

## Settings

Everything is in **Options → Distant Horizons → Seed Terrain & Zoom**. The zoom key can be changed in Minecraft's **Controls** menu.

To see farther than 256 chunks, also raise **LOD Chunk Render Distance Radius** in the main Distant Horizons menu.

## Building

Needs a Java Development Kit (JDK) 25 or newer.

```
./gradlew -PmcVer=26.3.0 :fabric:assemble
```

The jar will be in `fabric/build/libs`.

The first commit is the unmodified Distant Horizons source (3.4.2-dev), the second one contains all changes. The original readme is in [Readme-original.md](Readme-original.md).

## License

Distant Horizons is Copyright (C) 2020 James Seibel and licensed under the [GNU LGPL v3](LICENSE.LESSER.txt) (which extends the [GNU GPL v3](LICENSE.txt)). This modified version uses the same license. It was modified in December 2026.

The Distant Horizons logos are © 2024 by Pankakes and licensed under [CC BY-SA 4.0](LICENSE-LOGOS.txt).
