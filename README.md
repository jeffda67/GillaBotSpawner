# Gilla Bot Spawner

Spawns Photon bot players into your Gilla room on Quest, with root.
No PC, no Termux.

- **DETECT GAME** — finds the installed Gilla package, PID and library.
- **SPAWN BOTS** — injects the bot script into the running game.
  Set the room code (blank = the room already open), bot count and
  bot name prefix first.
- **STOP BOTS** — kills the injector.
- **VERIFY** — one line: RECON LIVE / NOT LIVE / LOADED BUT NOT RUNNING.

## v1 is recon, v2 spawns

v1 does not spawn bots yet. It reads the live Photon state out of the
game process and logs it: which Photon assemblies/classes exist
(PUN 2 vs Realtime vs Fusion), whether the client is connected, the
current room name and player count. The real spawn logic (v2) is
written against what v1 finds, plus the APK dump (AppId, AppVersion,
room flow, player spawn events).

## Why an injector, not a patcher APK

This app never touches the game APK, so the original signature stays
intact.

## Known ceiling

Gilla routes accounts through PlayFab and runs headset integrity
checks on its own Azure security server. If Photon auth needs a
per-account token, bots may be limited — the recon + APK dump will
show it.

## Build

GitHub Actions (`.github/workflows/android.yml`) builds the debug APK on
every push to main. `frida-inject` 17.28.0 is downloaded at build time
(md5-checked) and is not stored in the repo.

## Requirements

- Rooted Quest (Singularity/Magisk) — injection needs root.
- Original Gilla installed from the Meta store.
- Join a room first, then spawn, so the recon can read the live room.
