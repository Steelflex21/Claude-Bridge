# Claude Bridge 3

Runs Claude Code on your phone (in Termux, on your Claude plan) and lets "Hey Even" on your Even G2 use it to control the phone.

## Build and install

1. Replace everything in your GitHub repo with these files. Delete the old files first, including old workflows in `.github`. Keep the repo **private**.
2. Open the repo's **Actions** tab, wait for **Build APK**, and download **ClaudeBridge-apk**.
3. Install it over the old app. Your URL, token and Termux setup carry over.
4. Open the app and allow anything red under **What Claude can control**.
5. Under **Claude Code setup**, press **Check**.

## Start, stop, restart

| Where | What |
|---|---|
| App, top card | Start, Stop, Restart, with live status and start time |
| Notification | Restart, Stop, next model |
| Quick Settings tile | Start or stop |
| Voice | "Restart the bridge" |

Only **port** and **other devices on Wi-Fi** need a restart, and the app shows a banner when one is due. Everything else applies to your next request.

## Voice commands that don't use Claude

- "Switch to Opus", "use Haiku", "go back to Sonnet", "which model"
- "Stop", "status", "new chat", "restart the bridge"
- "Yes" or "no" when asked to confirm

## Confirmations

With **Ask before sending, calling, buying or deleting** on, the app itself holds these actions until you say yes. For texts, calls, replies and calendar deletions, what you approve is exactly what it does.

- A text or call you fully dictate goes out without asking.
- For buttons inside apps, it goes by the button's label ("Send", "Buy now", "Place order"). A button with no readable label can get past this check.
- It can't see inside Termux commands. Turn off **Let Claude run commands in Termux** if you don't code by voice.

## Models

Each button uses Claude Code's own name for that model. Version 2.1.112, the last one that runs directly on Android, predates the newest models, so you may get an older Opus, Sonnet or Haiku. The Model card shows which exact model answered last. You can type an exact model name in Settings, though an old Claude Code version may not support it fully.

## Your own signing key (optional)

Without this, builds use the old shared key, which has a public password. To use your own, run this once and keep the file safe:

```
keytool -genkeypair -v -keystore release.jks -alias bridge -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 release.jks
```

Add these repo secrets: `KEYSTORE_BASE64` (the base64 text), `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`bridge`), `KEY_PASSWORD`. Then delete `app/debug.keystore`. You must uninstall the old app once, which resets its settings, token and permissions.

## Dashboard widget relay (optional)

1. In Cloudflare, create a KV namespace and a Worker, and paste in `relay/worker.js`.
2. In the Worker's settings, bind the KV namespace as `RELAY`, and add secrets `WRITE_KEY` and `READ_KEY` using the two copy buttons in the app.
3. Put the Worker's address in the app's relay card and press **Save and send now**.
4. Point the widget's `data.endpoint` at `https://<your-worker>/?key=<read key>`.

Fields to bind in `data.responseMap`: `agenda`, `tasks`, `messages`, `now_playing` (ready-made text), plus `title`, `artist`, `playing` and `updated`. For example: `"agenda": "$.agenda"`.

The app sends only when something changed, and at most every 90 seconds. With the widget's own 60-second refresh, expect a song title to lag by a few minutes at worst. The read key is stored in the widget package, so don't share that file.

## Flight HUD tab (3.1.0)

Open the side menu (☰, top left) to switch between **Claude** (everything above, unchanged) and **Flight HUD**.

The Flight HUD tab powers the *Flight HUD* Even Hub app on your G2. That app covers live flight status, gate and terminal changes, delays, a leave-by countdown, boarding times, connections, destination weather, nearby transit and a checklist. It replaces the Cloudflare worker: everything runs on the phone.

- **Server:** `http://127.0.0.1:8788`, reachable only from this phone. Claude's own server stays on 8787. It runs inside the Claude Bridge service, so the Stop button pauses it too.
- **Setup:**
  1. Paste an AeroDataBox key (RapidAPI) and a free Transitland key in the tab.
  2. Copy the token into Flight HUD's "Companion token" field in the Even app.
  3. Add your flight number in Flight HUD.
- **Alerts:** gate changes, delays, boarding, bag-drop cutoff and time to leave arrive as Claude Bridge notifications, so the Even app mirrors them to the glasses when Claude Bridge is allowed in its notification settings.
- **Code:** the Flight HUD engine lives in `app/src/main/java/com/flighthud/companion/`. It's plain Java with no extra dependencies.

## 3.2.0: Activity chat

- **Activity** is now a chat. Your messages, from the glasses or typed here, sit between Claude's replies, which are shown in full. Smaller grey lines mark system events like server starts and tool use.
- The Activity box has a fixed height and scrolls on its own, so you scroll up inside it for older messages. It stays at the newest message unless you've scrolled up.
- **Try it here** sits directly under Activity, and typed follow-ups keep the context of the last few messages.
- Long-press any message to copy it. **Copy all** and **Clear** are above the box.
- **Connect the Even app**, **What Claude can control** and **Claude Code setup** are inside **Settings** (3.2.1), which collapses with the arrow in its header and remembers whether it's open.
