# OpenDonut 🍩

**An open-source multi-server Minecraft world system based on DonutSMP's region system.**

OpenDonut lets multiple Minecraft servers share one continuous world. Players connect through a single
Velocity proxy and travel between servers by walking across region boundaries. When a player steps into
another server's region, the proxy transfers them there automatically — at the same global coordinates,
with their items, progress and dimension intact.

The goal is to recreate the region-based system used by DonutSMP in an open-source project that server
owners can run and configure themselves.

## How it works

Each backend server is assigned a rectangular region of a shared coordinate space. The Velocity proxy
routes players to the correct server based on their location.

For example, a network could have two servers split along the X axis:

```text
                       ┌─────────────────────────────┐
  player ────────────► │  Velocity  127.0.0.1:25565  │
                       │  + OpenDonut plugin         │
                       └──────────┬──────────┬───────┘
                                  │          │
                 X = [-100000,0)  │          │  X = [0,100000)
                                  ▼          ▼
                       ┌──────────────┐  ┌──────────────┐
                       │ Server1      │  │ Server2      │
                       │ Fabric 26.3  │  │ Fabric 26.3  │
                       │ + OpenDonut  │  │ + OpenDonut  │
                       │ Region: West │  │ Region: East │
                       └──────────────┘  └──────────────┘
```

Players never pick a server. A backend notices a player leaving its rectangle, sends an authenticated
request, and the proxy — which owns the routing table — decides where the player goes. Backends must
prove who they are (world name, seed, region, version) before they receive anyone.

## Features

- **Custom region layouts** — rectangular regions with any bounds you like: two servers, a 2×2 grid, or
  more. Regions are added by editing one YAML file, never Java code.
- **Proxy-authoritative routing** — a backend can request a transfer, but only the proxy decides, using
  its own copy of the config. Nothing is routed on a client's word.
- **Player data sync** — inventory, armour, off-hand, ender chest, health, hunger, XP, effects and more
  survive a transfer. The proxy stores one versioned snapshot per player (SQLite) and leases it to the
  server the player is on. Off by default until you turn it on.
- **Advancement sync** — advancement progress travels with the player under the same lease.
- **Statistics sync** — the statistics screen follows the player too, under the same rules.
- **Dimension sync** — a player who leaves the Nether on one backend arrives in the Nether on the next,
  at the same coordinates.
- **Portal replication** — the far side of a portal that straddles a boundary is rebuilt on the
  destination, so arriving players aren't stranded.
- **World time sync** — one backend is the time authority and the proxy keeps every other backend's
  clock in step, so the sun is in the same place on both sides of a border.
- **Cross-server chat** — chat on one backend is relayed to the others as plain text. Off by default.
- **Cross-server announcements** — with the chat relay on, join and leave lines, death messages and
  advancement announcements are shown on every backend, so the network reads as one server.
- **Cross-server commands** — a command that names a player on another backend runs there, and its output
  comes back to you: `/give <name> diamond` works no matter where they're standing.
- **Cross-server teleport** — `/tp <player>` takes you to another player, wherever on the network they
  are, at their exact position and dimension.
- **Synchronised tab list** — the players on other backends show up in TAB, with name and skin.
- **Silent borders** — walking across a region boundary announces nothing; it feels like walking, not
  like joining a server.
- **Hard region containment** — a backend never lets its neighbour's land become real: no mob spawning or
  chunk loading past the border, no block interaction outside the region, and dropped items are pushed
  back inside. On by default.
- **Visible borders** — a wall of particles marks the boundary a player is walking towards.
- **Configuration validation** — a CLI tool checks bounds, overlaps, gaps, addresses and chunk
  alignment before you start anything.

## Current status

OpenDonut is at **0.1.0-dev**. Transfers, verification, player data, advancements, statistics, dimensions,
portals, time sync, chat and announcement relay, and containment are implemented and were exercised live
on a two-server test network (see `tests/results/`). What is *not* here yet:

- Block edits and container contents are per-server — the worlds are separate files; only the shared
  seed makes unexplored terrain match.
- Mobs, pets and item entities don't cross a boundary.
- Scoreboards, teams, respawn points and game mode stay per-server.
- Arrival is a teleport, not a seamless hand-off.

See [docs/architecture.md](docs/architecture.md) for the design, the reasoning and the full list of
limitations.

## Requirements

| Component | Version |
|---|---|
| Java | 25 |
| Minecraft | 26.3 |
| Fabric Loader | 0.20.1 |
| Velocity | 4.3.1 |
| Gradle | 9.8.2 (included wrapper) |
| Fabric API | 0.166.2+26.3 |
| FabricProxy-Lite | 2.12.0 |

Every backend needs Fabric, Fabric API, FabricProxy-Lite and the OpenDonut mod. The proxy needs the
OpenDonut plugin.

## Getting started

### 1. Build the project

```bash
./gradlew build          # Windows: gradlew.bat build
```

### 2. Validate your configuration

```bash
java -jar common/build/libs/opendonut-tools-0.1.0-dev.jar check config/opendonut.example.yml
```

### 3. Generate and configure the world seed

```bash
java -jar common/build/libs/opendonut-tools-0.1.0-dev.jar seed config/opendonut.example.yml
```

Put the resolved value in every backend's `server.properties` as `level-seed=<value>` **before** the
world is created.

### 4. Generate a bridge secret

```bash
java -jar common/build/libs/opendonut-tools-0.1.0-dev.jar secret secrets/bridge-secret.txt
```

Copy the generated secret to the Velocity proxy and every backend server.

### 5. Install

Follow the [installation guide](docs/installation.md), which covers the proxy, the backends, secure
forwarding and first start. Adding more servers later is a config edit — see
[docs/adding-servers.md](docs/adding-servers.md).

## Documentation

| Document | Contents |
|---|---|
| [docs/architecture.md](docs/architecture.md) | How the system works and why, the bridge protocol, what is and isn't synchronised |
| [docs/configuration.md](docs/configuration.md) | Every configuration key, coordinate rules, chunk alignment |
| [docs/installation.md](docs/installation.md) | Installing the proxy and backends, seeding worlds, running tests |
| [docs/adding-servers.md](docs/adding-servers.md) | Adding servers without touching code |
| [docs/troubleshooting.md](docs/troubleshooting.md) | Symptoms and diagnoses, including seed changes and failed transfers |
| [docs/plan-player-data-sync.md](docs/plan-player-data-sync.md) | The player-data design: rejected options, what shipped, what's next |
| [docs/plan-time-sync.md](docs/plan-time-sync.md) | The time-sync design and the remaining phases |
| [CONTRIBUTING.md](CONTRIBUTING.md) | Building, testing and review standards |

## Project layout

```
OpenDonut/
├── common/            pure Java: config, regions, bridge protocol, player data, CLI
├── fabric-mod/        the Minecraft backend integration
├── velocity-plugin/   the Velocity proxy integration
├── config/            annotated example configuration
├── docs/              the documents listed above
├── examples/          two-server and four-server configurations
├── tests/             live-test notes and captured results
└── tools/             helper scripts for local setups
```

`common` is deliberately free of Minecraft and Velocity classes: it runs inside both programs and as the
standalone CLI, and it's what makes the routing engine testable without a server.

## Testing

```bash
./gradlew test                       # unit tests
./gradlew :common:toolsJar           # the self-contained admin CLI
```

The suite covers region lookups in every corner (including negative coordinates), configuration
diagnostics, bridge frame tampering, the player-data store semantics and the time-sync coordinator.
Live two-server runs are recorded in `tests/results/`.

## Contributing

Issues and pull requests are welcome. [CONTRIBUTING.md](CONTRIBUTING.md) covers the build and the review
standards. If you're reporting a routing problem, please include the output of the CLI's `check`,
`report` and `route` commands — it says more than a description.

## License

MIT — see [LICENSE](LICENSE).

OpenDonut is not affiliated with, endorsed by or connected to DonutSMP, Mojang, Microsoft, Fabric or
Velocity.
