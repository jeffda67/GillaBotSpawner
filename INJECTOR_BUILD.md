# Gilla Bot Spawner — build record

## What it is

A Photon bot spawner APP for Gilla (Quest), built 2026-12-07 at sans's
ask: "make a photon bot spawner apk for gilla using Frida inject root...
make it detect the pid app and the library". Package
`com.sans.gillabot`, repo https://github.com/jeffda67/GillaBotSpawner.

It is an **injector, not a patcher**: it injects a Frida script into
the ORIGINAL running game with frida-inject as root. The game APK is
never touched.

## What is confirmed about Gilla (2026-12-07)

- GILLA is on the official Meta Quest store (free, Early Access v0.1.0,
  launched Nov 10 2026, by Play Gilla / Content Media LLC), Quest
  2/3/3S/Pro only. Store ID 1440338659156877. No official Quest APK
  download exists anywhere — the APK must be pulled from sans's Quest.
- The flat-screen Android game "Gilla: Online Multiplayer" by Mandcat
  LLC (com.MandcatGames.Gilla) is a DIFFERENT game — not the Quest VR
  game. Do not confuse the two.
- Stack (from Play Gilla's own docs): accounts via PlayFab, real-time
  rooms via **Photon**, headset integrity checks on the studio's own
  Azure security server (moved there from ShiftWorks Nov 18 & 23, 2026).
- Ceiling: if Photon auth needs a per-account PlayFab/Meta token, bots
  may be limited. The recon + APK dump will show it.

## v1 — RECON (not a spawner yet)

- `DETECT GAME` runs `pm list packages | grep -i gilla` as root and
  fills the package field; inject also logs the installed version and
  greps libil2cpp.so out of the live process maps (PID + library
  detection, as asked).
- The script (`app/src/main/assets/gilla-bots.js`) resolves il2cpp
  exports (domain/assemblies/image/class/method/runtime_invoke),
  lists assemblies containing "Photon", resolves PhotonNetwork /
  LoadBalancingClient / Room / PhotonView, then polls every 5 s and
  logs the Photon state: connected or not, current room name, player
  count / max players. Log tag `[GILLA]`, to
  `/data/local/tmp/gilla-inject.log`.
- Bot count / name prefix / room code fields exist in the UI and are
  passed into the script as template values, so v2 only changes the
  script, not the app.
- Room code blank = the room already open in the game.

## What v2 needs

The Gilla APK (pulled from sans's Quest — see below) to dump
libil2cpp.so + global-metadata.dat: AppId, AppVersion, region, room
join flow, player spawn events / PhotonView sync, and whether auth
carries a per-account token. Then the script creates additional
Photon clients (LoadBalancingClient) from inside the game process
and joins the same room as bots.

## Pulling the APK from the Quest (for sans)

In Termux on the Quest:
```
su
pm list packages | grep -i gilla
pm path <package-from-above>
su -c "cp <path-from-above> /sdcard/Download/Gilla.apk"
```
Then send Gilla.apk (Gofile/MEGA, like the GS/TOTF2 APKs).

## App

Package `com.sans.gillabot`, Kotlin, single Activity, plain Views,
zero libraries, minSdk 29, targetSdk 34. Files:

- `app/src/main/java/com/sans/gillabot/MainActivity.kt` — DETECT GAME,
  room / bot count / prefix fields, SPAWN BOTS, STOP BOTS, VERIFY, log.
- `app/src/main/java/com/sans/gillabot/Injector.kt` — shared engine:
  `runSu`, `detectGamePackage`, `findPid`, `launchGame` (monkey, no
  hardcoded activity), `detectGame`, `detectLibrary`, `inject`
  (generates the script per run from the asset template, stages
  frida-inject + script, nohup frida-inject), `stopBots`, `verify`.
- `app/src/main/assets/gilla-bots.js` — v1 recon script.
- `frida-inject` is NOT in the repo: the CI workflow downloads
  frida-inject 17.28.0 android-arm64 from the Frida release and
  md5-checks it (`cd28e21d009190639f6227498e747a9c`) before building.

## Verification (VM)

- Kotlin UI compiles cleanly with kotlinc 2.0.20 against android.jar
  API 34 (see below).
- On-device recon is the gate: DETECT GAME finds the package, SPAWN
  injects, VERIFY says RECON LIVE, and the log shows the Photon
  assemblies + the room line once he joins a room.
