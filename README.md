# Claude Bridge

An Android app that makes Claude the "Hey Even" custom agent on Even Realities G2 glasses. It runs on your Claude Pro plan, with no API key and no per-use charges.

How it works:

- The app runs a small server on the phone. The Even app sends requests to it at `/v1/chat/completions` with a token.
- Each request runs **Claude Code in Termux**, signed in with your Claude account. Usage counts against your plan's normal limits.
- The app also hosts an **MCP server** (`/mcp`) that gives Claude Code the phone controls: read the screen, tap, type, swipe, open apps, send texts, place calls, read and reply to notifications, control media, set alarms and timers, and get your location.
- Claude Code brings its own web search, web fetch, and a full Linux shell (Termux) for coding.

## 1. Build the APK (GitHub Actions)

1. Push this folder to a new GitHub repository.
2. The **Build APK** workflow runs on every push. You can also start it from the Actions tab with **Run workflow**.
3. Download **ClaudeBridge-apk** from the run's Artifacts, unzip it, and install `app-debug.apk`.

## 2. Install Claude Code in Termux

1. Install **Termux from F-Droid** (https://f-droid.org/packages/com.termux/). The Play Store version is outdated and won't work.
2. Open Termux and run:
   ```
   pkg update && pkg install -y nodejs git ripgrep
   npm install -g @anthropic-ai/claude-code@2.1.112
   echo 'export DISABLE_AUTOUPDATER=1 USE_BUILTIN_RIPGREP=0' >> ~/.bashrc && source ~/.bashrc
   echo allow-external-apps=true >> ~/.termux/termux.properties
   termux-reload-settings
   claude
   ```
3. Claude Code starts. Choose **Claude account with subscription**, log in with your Pro account, then type `/exit`.

**Why 2.1.112:** starting with 2.1.113, Claude Code ships only as a native Linux binary, and there is no Android build, so newer versions won't start in Termux. 2.1.112 is the last release that runs on Node, and auto-update is turned off so it stays there. Community projects such as ferrumclaudepilgrim/claude-code-android patch newer versions to run on Android if you want the latest. The app works with those too.

**Don't set `ANTHROPIC_API_KEY` in Termux.** If it's set, Claude Code bills the API instead of using your plan. The app also clears it before every run.

## 3. Set up the app

1. Open **Claude Bridge**. Under **4. Let Claude control the phone**, tap **Allow** on every row:
   - **Run Claude Code in Termux.** This one is required.
   - **Screen control (Accessibility).** On Android 13 and later, first go to App info → ⋮ → **Allow restricted settings**.
   - **Notification access**, for reading and replying to messages and for media control.
   - **Display over other apps**, so Claude can open apps from your pocket.
   - **Battery: unrestricted.** Do this for both Claude Bridge and Termux. On Samsung, App info → Battery → **Unrestricted**.
   - **Texts, calls, contacts, location, notifications.**
2. Use **5. Try it here** to send a test, such as "what's my battery?".
3. In the Even app, go to Settings → Even AI → custom agent (**Add Agent** or **Agent Configuration**):
   - **URL:** `http://127.0.0.1:8787/v1/chat/completions`
   - **Token / API key:** the token shown in Claude Bridge
4. Allow **Claude Bridge** notifications in the Even app, so results from long tasks show on the glasses.

## How it behaves

- **Speed.** Each request starts Claude Code, so expect a few seconds before the first answer.
- **Long tasks.** If a task runs past the wait time (30 s by default), you get "On it…" right away and a notification when it's done. You can also say "status". Say "stop" to cancel and "new chat" to start fresh. Follow-up questions within 30 minutes continue the same Claude Code session.
- **Confirmation.** Before sending, calling, buying, booking or deleting anything, Claude asks you to confirm. The exception is a message where you already gave both the recipient and the exact words. You can turn this off in settings.
- **Locked phone.** Screen control needs the phone unlocked. Texts, calls, notification replies, media, alarms and web search work while it's locked. Samsung **Extend Unlock** keeps the phone unlocked in your pocket.
- **Usage limits.** Requests use your Pro plan's usage limits, the same ones as the Claude app. If you hit a limit, the glasses will say so.

## Security

- The server listens only on `127.0.0.1`, so only apps on this phone can reach it, and only with the token. The option "Also listen on Wi-Fi / Tailscale" exposes it on your network. That still requires the token, but it's plain HTTP.
- Anyone with the token can control your phone. Tap **New token** if it leaks, then update it in the Even app.
- The default Claude Code flags (`--allowedTools mcp__phone,WebSearch,WebFetch,Bash,Read,Write,Edit,Glob,Grep`) let it use those tools without asking. Asking isn't possible from the glasses anyway.
