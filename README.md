# T3 Watch

Standalone Wear OS 3+ client for [T3 Code](https://github.com/pingdotgg/t3code). Pair multiple T3 Code machines over HTTPS with DPoP proof-of-possession auth, triage threads from your wrist, approve tool calls once, reply or queue messages, start new threads, and check live provider limits.

## Download (`v0.6.0`)

- **APK**: [T3-Watch-Standalone-0.6.0.apk](https://github.com/07rjain/t3watch/releases/download/v0.6.0/T3-Watch-Standalone-0.6.0.apk) (156,743 bytes / 153 KB · Wear OS 3+ / API 30+ · zero third-party runtime dependencies)
- **SHA-256**: `e6cab805574885c55d107811e99dee065a304bedde86e9370f65bfa67344787a`

Verify the download before installing:

```sh
echo "e6cab805574885c55d107811e99dee065a304bedde86e9370f65bfa67344787a  T3-Watch-Standalone-0.6.0.apk" | sha256sum -c -
```

## Features

- **Multi-machine pairing**: Connect multiple T3 Code environments using HTTPS pairing links or 12-character one-time codes with per-machine DPoP keys.
- **Attention-first thread triage**: Threads are grouped into **Needs attention**, **Working**, and **Recent** with T3 Code's dark design system and status indicators.
- **Conversation history**: Read recent messages with user message bubbles, proposed plan cards, attachment names, and **Earlier messages** pagination.
- **One-time approvals & actions**: Approve once or decline supported tool requests inline, send or queue replies behind active turns, stop running turns, and mark threads done or reopen them.
- **Start work from the watch**: Create new threads by picking a project and model, or create a new T3-managed Git project folder.
- **Usage & provider limits**: View remaining-quota bars colored by provider and optional daily token and estimated spend totals.
- **In-app updates & release notes**: Check GitHub Releases from the watch, read release notes on the wrist, verify SHA-256 checksums automatically, and upgrade in place via `PackageInstaller`.

## Install on Wear OS

1. On your watch, enable **Developer options** and **Wireless debugging** while connected to the same Wi-Fi network as your computer.
2. Open **Wireless debugging → Pair new device** on the watch, then pair with [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools):

   ```sh
   adb pair WATCH_IP:PAIRING_PORT
   ```

3. Return to the **Wireless debugging** screen for the connection port (different from the pairing port) and install the APK:

   ```sh
   adb connect WATCH_IP:CONNECTION_PORT
   adb -s WATCH_IP:CONNECTION_PORT install -r T3-Watch-Standalone-0.6.0.apk
   ```

4. Launch **T3 Watch** on your watch and disable Wireless debugging when finished. Upgrading with `adb install -r` keeps existing machine pairings.

## Pair a T3 Code Machine

1. On your T3 Code host, open **Settings → Sharing & access → Create link** (label: **T3 Watch**) and grant **View environment**, plus **Operate tasks** for replies/approvals and **View diagnostics and usage** for daily usage totals. Or create a link from the CLI:

   ```sh
   t3 auth pairing create \
     --scope orchestration:read \
     --scope orchestration:operate \
     --scope diagnostics:read \
     --label 'T3 Watch'
   ```

2. Ensure the host's HTTPS address is reachable from the watch with a certificate the watch trusts.
3. On T3 Watch, tap **Add machine**, enter the HTTPS address and 12-character code (or paste the full pairing link into the address field), confirm permissions, and tap **Pair**.

## Repository Layout

- `apps/watch/` — Pure Kotlin + Android Views Wear OS application (`codes.t3.watch`, `minSdk 30`, `targetSdk 35`, `compileSdk 36`).
- `web/` — Standalone landing page built with Vite + TypeScript.

## Build From Source

### Wear OS App (`apps/watch`)

Requires Android SDK 36, JDK 17+, and Gradle 8.13:

```sh
cd apps/watch
gradle testDebugUnitTest assembleDebug
```

Set `T3_WATCH_KEYSTORE` to sign updates with a custom keystore.

### Landing Page (`web`)

```sh
cd web
npm install
npm run dev
```
