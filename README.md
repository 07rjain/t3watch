# Tick — Wear OS Smartwatch Companion for T3 Code

**Tick** (formerly T3 Watch) is an independent, open-source Wear OS 3+ smartwatch app built to pair directly with your [T3 Code](https://github.com/pingdotgg/t3code) desktop or CLI machines over HTTPS with hardware-backed DPoP keys. Triage coding agent threads from your wrist, approve tool calls once, reply or queue follow-ups, launch new threads, and check live provider limits.

Website: **[https://tickwatch.subdomain.wtf](https://tickwatch.subdomain.wtf)** · Privacy policy: **[/privacy](https://tickwatch.subdomain.wtf/privacy)**

## Download (`v0.7.1`)

- **Direct APK** (sideload / upgrades `0.3.0`–`0.6.0` in place): [Tick-0.7.1-direct.apk](https://github.com/07rjain/t3watch/releases/download/v0.7.1/Tick-0.7.1-direct.apk) (`169,199 bytes` / `165 KB` · Wear OS 3+ / API 30+ · zero third-party runtime dependencies)
- **SHA-256**: `dfa9766598910a32b5492c39304887dc1092f8e1e3e87a61952e190e78f47ebe`
- **Google Play AAB** (`wtf.subdomain.tickwatch`, no `REQUEST_INSTALL_PACKAGES`): [Tick-0.7.1-play-unsigned.aab](https://github.com/07rjain/t3watch/releases/download/v0.7.1/Tick-0.7.1-play-unsigned.aab) (`163,246 bytes` / `159 KB`)

Verify the Direct APK before installing:

```sh
echo "dfa9766598910a32b5492c39304887dc1092f8e1e3e87a61952e190e78f47ebe  Tick-0.7.1-direct.apk" | sha256sum -c -
```

## Features

- **Direct T3 Code pairing**: Connect multiple T3 Code environments using one-time HTTPS pairing links or 12-character codes bound to per-machine Android Keystore DPoP keys.
- **Attention-first thread triage**: Threads sort into **Needs attention**, **Working**, and **Recent** with live status indicators.
- **Inline approvals & actions**: Read conversations, approve once or decline supported tool calls, queue replies behind active runs, stop running turns, and settle or reopen threads.
- **Start work from your wrist**: Launch new approval-required threads by picking project, provider, and model, or initialize a new T3 Git project folder.
- **Usage & remaining-quota bars**: View provider-colored quota windows and optional daily token/spend totals.
- **Smooth native Wear OS UX**: Hardware-accelerated directional transitions, press spring feedback, rotary crown scrolling, round-screen safe padding, offline **Demo Mode**, and release notes viewer.

## Install on Wear OS (Direct Sideload)

```sh
adb pair WATCH_IP:PAIRING_PORT
adb connect WATCH_IP:CONNECTION_PORT
adb -s WATCH_IP:CONNECTION_PORT install -r Tick-0.7.1-direct.apk
```

Upgrading from T3 Watch `0.3.0`–`0.6.0` with `adb install -r` (or via `0.6.0`'s in-app updater) preserves all saved machine pairings.

## Pair a T3 Code Machine

1. In T3 Code, open **Settings → Sharing & access → Create link** (label: **Tick**) or run:

   ```sh
   t3 auth pairing create \
     --scope orchestration:read \
     --scope orchestration:operate \
     --scope diagnostics:read \
     --label 'Tick'
   ```

2. On **Tick**, tap **Add machine**, paste the pairing link or enter the HTTPS host and 12-character code, confirm scopes, and tap **Pair**.
3. Want to preview offline first? Tap **Try demo** on the home screen.

## Google Play Store Distribution

See [docs/PLAY_STORE_RELEASE.md](docs/PLAY_STORE_RELEASE.md) and [.github/workflows/release.yml](.github/workflows/release.yml) for the `play` (`wtf.subdomain.tickwatch`) vs `direct` (`codes.t3.watch`) flavor split, first-time Play Console checklist, and automated tag-triggered GitHub → Google Play releases.

## Build From Source

```sh
cd apps/watch
gradle testDirectDebugUnitTest testPlayDebugUnitTest assembleDirectRelease bundlePlayRelease
```

```sh
cd web
npm install
npm run build
```
