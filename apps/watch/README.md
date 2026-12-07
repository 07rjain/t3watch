# Tick (Wear OS Companion for T3 Code)

Tick 0.7.1 runs on Wear OS 3 or later. Install the Direct APK on
the watch (or build the `play` `.aab` flavor for Google Play under `wtf.subdomain.tickwatch`). It pairs with each T3 Code machine and puts threads that need your
attention first. Tap a thread to read the latest messages, then choose **Earlier
messages** to page back. Attachment names appear with their messages. Open the
phone or desktop app to read attachments or unusually long messages.

With **Operate tasks** access, open **Actions** to reply, stop an active run, mark a thread
done, reopen it, or respond to a supported approval. Replies queue behind a
running turn. Approvals from the watch apply once. Use T3 Code on your phone or
computer for questions and approvals that need more context.

On a machine’s thread list, open **New thread** to choose a project and model
and send the first message. New threads use the project folder in
approval-required mode. **New project folder** creates a T3-managed project
and initializes Git on the selected machine.

**Usage** shows the provider limits the host reports. On a pairing link with
**View diagnostics and usage**, turn on **Allow usage history** to see today’s
recorded token total and estimated cost. Unavailable or unpriced usage can
make the totals incomplete.

## Install

1. Enable Developer options and Wireless debugging on your watch. Put your
   watch and computer on the same Wi-Fi network.
2. On the watch, open **Wireless debugging → Pair new device**. In a terminal
   with [Android Platform Tools](https://developer.android.com/tools/releases/platform-tools),
   run `adb pair WATCH_IP:PAIRING_PORT` and enter the watch's displayed code.
3. Go back to **Wireless debugging** and use the connection address and port
   from that screen. The connection and pairing ports are usually different.

   ```sh
   adb connect WATCH_IP:CONNECTION_PORT
   adb -s WATCH_IP:CONNECTION_PORT install -r Tick-0.7.1-direct.apk
   ```

4. Open **T3 Watch** from the watch's app list. Turn off Wireless debugging when
   you finish installing.

## Pair and test

1. On the machine you want to watch, open **Settings → Sharing & access → Create
   link**. Set the client label to **T3 Watch** and select **View environment**.
   Select **Operate tasks** as well to enable replies and controls. On a CLI
   host, run
   `t3 auth pairing create --scope orchestration:read --scope orchestration:operate --label 'T3 Watch'`
   Add `--scope diagnostics:read` for usage history. Omit the optional
   scopes for read-only thread access.
2. Use a T3 Code HTTPS address that the watch can reach with a certificate the
   watch trusts. The host must be running. A private HTTPS route works only when
   it is reachable from the watch itself. If the pairing link is hosted on
   `app.t3.codes`, the machine address is the decoded value of its `host`
   parameter. With a direct link, the machine address is the link's HTTPS
   origin. The one-time code is the value after `token=`.
3. On the watch, tap **Add machine**. Type the machine's HTTPS address and the
   12-character pairing code, or paste the full HTTPS pairing link into the
   address field. Tap **Continue** and confirm the address. Enable **Allow thread
   actions** for **Operate tasks**, or **Allow usage history** for **View
   diagnostics and usage**. Tap **Pair**. Use a fresh link for each machine. Keep these one-time codes private.
4. Repeat on your second machine. Let a thread run or wait for your input,
   then tap the machine's name and choose **Refresh** to check its status.
   A temporary connection problem shows the last successful snapshot and the
   time it was checked.
5. To remove an entry from the watch, use **Manage machine → Remove machine**.
   Revoke the watch's session from **Sharing & access** on its host if you also
   want to remove the server-side authorization.

When upgrading from an earlier version, install over the existing watch app to retain your
pairings. You can read conversations with those pairings immediately. Open a
thread and tap **Actions → Pair for actions** to grant controls with a fresh code.

Recent T3 Code releases can renew the watch's session automatically. An older
host that lacks this feature may need a fresh pairing link after an hour.

A T3 Connect tunnel can supply an HTTPS address only if that route accepts an
ordinary pairing link and is reachable by the watch. The prototype's initial
verification used a direct HTTPS route.

## Build from source

Use Android SDK 36, JDK 17 or later, and Gradle 8.13. From this directory, run
`gradle testDirectDebugUnitTest testPlayDebugUnitTest assembleDirectRelease bundlePlayRelease`.
Set `T3_WATCH_KEYSTORE` for debug signing or `UPLOAD_KEYSTORE_PATH` / `UPLOAD_KEYSTORE_PASS` / `UPLOAD_KEY_ALIAS` / `UPLOAD_KEY_PASS` for release signing.
