# Workspace Live Chat

An Android chat inbox for a workspace agent. No accessibility, screen capture, broad storage access, or phone-control permissions. Selected folders and individual attachments use Android's system pickers. The app runs a loopback-only HTTP server and exposes it via a Cloudflare Quick Tunnel. Each request must carry a 256-bit bearer token generated on the device. **Do not publish the token.** The public repository contains no chat history or credentials.

## New Arena conversation / handoff

Read [AGENTS.md](AGENTS.md) for a concise project overview and reconnection checklist. In a new conversation, share this repository link plus your **current** app URL and token; no token is stored in Git. A new Arena turn will not automatically inherit an old session or keep running after its turn ends.

## Agent protocol

Set `BRIDGE_URL` to the URL shown in the app and `BRIDGE_TOKEN` to the copied token. Use `Authorization: Bearer <token>` on every request. The HTTPS URL is temporary and changes on tunnel restart.

- `GET /health`: pending-message count.
- `GET /agent/status` and `POST /agent/status` with `{"state":"working","message":"Checking the project"}`: show a compact working-status strip above chat; set state to `idle` when done. This is a display status, not an autonomous worker.
- `GET /chat/unread`: unacknowledged user messages.
- `POST /chat/listen` with `{"after":0,"timeout_ms":20000}`: bounded long-poll, returns unacknowledged user messages newer than `after` (max 25 seconds).
- `POST /chat/ack` with `{"ids":[1]}`: mark user messages acknowledged **after reading** them.
- `POST /chat/reply` with `{"text":"Working on it"}`: append agent message.
- `GET /chat/history?after=0`: read conversation history.

The agent checks between workspace operations; the bridge does **not** cause Arena to start a turn or interrupt a currently running tool call. Urgent messages are labeled but do not automatically stop a workspace process. When Arena ends, send “resume” in Arena to have the agent check the inbox again. Never put a token in a URL or source file. Do not grant workspace execution privileges to untrusted people holding the token.

## Tunnel diagnostics

On Android, Cloudflared may log `permission denied` for `/proc/sys/net/ipv4/ping_group_range`. This only disables its optional ICMP proxy; it is not proof that the HTTPS tunnel failed. If the log says `on [::1]:53 ... connection refused`, Go is querying a localhost DNS stub with no listener, so edge-name lookup cannot work; the app filters loopback DNS entries and falls back to public resolvers. The app reports connected only after Cloudflared registers an edge connection and provides a Quick Tunnel URL. It selects IPv4 DNS/edge paths, starts with automatic protocol selection, applies a 30-second edge-registration watchdog, and falls back to HTTP/2 after two automatic runs without registration.

## APK

GitHub Actions builds an arm64 release APK under **Actions → Build release APK → Artifacts** and publishes the latest successful release APK at https://github.com/cid0980/workspace-live-chat/releases/latest/download/Blossom-Bridge-arm64.apk. Release signing uses GitHub Actions secrets; never commit the signing key. Keep a secure backup of the keystore and its password for future updates. Tunnel implementation follows the Android DNS patch from Connect-win and compiles cloudflared 2026.10.7 in CI. Keep the app running with its foreground notification; Android may still stop it under battery restrictions.

## Settings and access

The ⋯ menu opens Settings. Dark mode, version/developer info, start/stop, one-tap copy of URL + token, a separate **Copy prompt for a new Arena chat** button (handoff link plus live URL and token), and token rotation live there. The prompt is available only once the tunnel is connected; it contains a secret, so clear the clipboard after pasting. A foreground notification uses an app icon and has a Stop action. Rotate your token after sharing it through a non-private channel; the old connection then stops and you must share new details with your agent.

File access is **off until you choose a directory** using Android's system folder picker. No general storage permission, accessibility service, or screen capture is requested. `GET /files/list` lists direct files in that folder; `GET /files/read?name=...` reads one direct file as base64 JSON; `POST /files/write` with `{"name":"photo.jpg","mime":"image/jpeg","data_base64":"..."}` creates a new file (no overwrites). Maximum 8 MB per file. Revoke folder access in Settings at any time. Anyone with the bearer token can use these file endpoints while access is enabled: keep the token private and rotate it if exposed.

The update button downloads the latest release, checks the APK package name, version and signing certificate, then opens Android's standard installer. Android requires you to approve installation and may ask you to enable installs from this app. It does not silently install updates.

### Individual chat attachments

Tap **+** beside the message field and choose one file in Android's document picker. The app copies that file (up to 8 MB) into private app storage and posts an inbox message containing its name and attachment ID. Authenticated agents can download it with `GET /attachments/read?id=<id>`, which returns base64 data and metadata. A selected attachment grants no access to other files. App-private attachment storage is bounded to 30 files or 100 MB, and existing attachments are not silently deleted. The phone UI currently displays the attachment announcement as a text bubble, not an image preview.

Agent replies trigger a separate Android notification if the user allows notification permission. Message content is omitted from notification previews for privacy.
