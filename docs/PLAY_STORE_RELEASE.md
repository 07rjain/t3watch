# Releasing Tick to Google Play Store

Tick ships two Gradle flavors from a single codebase (`apps/watch`):

| Flavor | Package ID | Output | Distribution | Self-Updater (`REQUEST_INSTALL_PACKAGES`) |
| --- | --- | --- | --- | --- |
| `play` | `wtf.subdomain.tickwatch` | `.aab` (`bundlePlayRelease`) | Google Play Store | **Excluded** (Play policy compliant; links to Play Store + keeps Release Notes) |
| `direct` | `codes.t3.watch` | `.apk` (`assembleDirectRelease`) | GitHub Releases sideloading | **Included** (upgrades existing `0.3.0`–`0.6.0` watches in place) |

## One-Time Google Play Console Setup

### 1. Generate a Permanent Upload Keystore (keep outside Git!)
Never upload a debug/prototype keystore to Google Play. Create a dedicated RSA 2048 upload key once and back it up securely:

```sh
keytool -genkeypair -v \
  -keystore tick-play-upload.jks \
  -alias tick-upload \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Tick Watch, O=Tick, C=US"
```

### 2. Create the App in Google Play Console
1. Open **Google Play Console → Create app**:
   - **App name**: `Tick — for T3 Code` (or `Tick`)
   - **Package name**: `wtf.subdomain.tickwatch`
   - **Category**: Productivity / Developer Tools
2. Enable **Wear OS** form factor under **Setup → Advanced settings → Form factors → Add Wear OS**.
3. Configure **Privacy Policy URL**: `https://tickwatch.subdomain.wtf/privacy`
4. Complete **App content → Data safety**: declare **"No, my app does not collect or share any user data"** (Tick has zero analytics/tracking and connects only to the user's own paired T3 Code host).
5. Upload store listing assets:
   - **App icon (512×512 PNG)**: exported from `brand/tick-icon.svg`
   - **Feature graphic (1024×500 PNG)**
   - **Wear OS screenshots**: 4 square (`384×384` or `450×450`) screenshots from a Wear OS emulator (Machines, Threads, Thread Detail approval, Usage).
6. Add a short **Reviewer Note** under **App access**:
   > *"Tick is a Wear OS companion client for T3 Code servers. Reviewers without a T3 Code server can tap **Try demo** on the home screen to test every screen offline (threads, inline approvals, replies, and usage bars)."*

### 3. Manual First `.aab` Upload (Required Once by Google Play)
Google Play's API cannot create a brand-new app's first release. Build & sign the `play` bundle once and upload it manually to **Internal testing** or **Closed testing**:

```sh
cd apps/watch
UPLOAD_KEYSTORE_PATH=/path/to/tick-play-upload.jks \
UPLOAD_KEYSTORE_PASS='...' \
UPLOAD_KEY_ALIAS=tick-upload \
UPLOAD_KEY_PASS='...' \
gradle --no-daemon bundlePlayRelease
```

Upload `apps/watch/build/outputs/bundle/playRelease/T3Watch-play-release.aab` in Play Console and opt into **Play App Signing**.

> **Note for personal Play accounts (created after Nov 2023):** Google requires 12 opted-in testers on a Closed Testing track for 14 continuous days before Production access unlocks. Organization accounts skip this gate.

## Automated Future Releases (GitHub → Google Play)

Once the first `.aab` is uploaded manually, every subsequent release is automated by `.github/workflows/release.yml`:

1. In Google Cloud Console, enable **Google Play Android Developer API** and create a Service Account JSON key.
2. In **Play Console → Users and permissions**, invite that service account email with **Release to production / testing tracks** permission for `wtf.subdomain.tickwatch`.
3. Add these 5 GitHub repository secrets in **Settings → Secrets and variables → Actions**:
   - `PLAY_SERVICE_ACCOUNT_JSON` — contents of the Google Cloud service account JSON
   - `UPLOAD_KEYSTORE_BASE64` — `base64 -w0 tick-play-upload.jks`
   - `UPLOAD_KEYSTORE_PASS`
   - `UPLOAD_KEY_ALIAS` (`tick-upload`)
   - `UPLOAD_KEY_PASS`
4. Bump `versionCode` and `versionName` in `apps/watch/build.gradle`, commit, and tag:

```sh
git tag v0.8.0 && git push origin main --tags
```

GitHub Actions automatically runs all unit tests, publishes `Tick-0.8.0-direct.apk` + `.SHA256` to GitHub Releases, uploads `Tick-0.8.0-play.aab` to Google Play, and `tickwatch.subdomain.wtf` dynamically pulls the latest release metadata.
