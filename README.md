# Workspace Live Chat

An Android chat inbox for a workspace agent. No accessibility, screen capture, or phone-control permissions. Selected folders and individual attachments use Android's system pickers; reaching any folder by name is a separate switch that stays off until the user turns it on. The app runs a loopback-only HTTP server and exposes it via a Cloudflare Quick Tunnel. Each request must carry a 256-bit bearer token generated on the device. **Do not publish the token.** The public repository contains no chat history or credentials.

## New Arena conversation / handoff

Read [AGENTS.md](AGENTS.md) for a concise project overview and reconnection checklist. In a new conversation, share this repository link plus your **current** app URL and token; no token is stored in Git. A new Arena turn will not automatically inherit an old session or keep running after its turn ends.

## Agent protocol

Set `BRIDGE_URL` to the URL shown in the app and `BRIDGE_TOKEN` to the copied token. Use `Authorization: Bearer <token>` on every request. The HTTPS URL is temporary and changes on tunnel restart.

- `GET /health`: pending-message count.
- `GET /agent/status` and `POST /agent/status` with `{"state":"working","message":"Checking the project"}`: show a task bar just above the message box; set state to `idle` when done. Add an optional `"tasks":[{"text":"Run tests","state":"done"}]` list (up to 12 steps; state is `pending`, `active` or `done`) and the bar shows a progress ring with a count such as `2/4`, the current step and the one that follows. Tapping the bar opens the checklist below it: the header then reads `Tasks · 2 of 4 done`, finished steps are ticked and crossed out, and the step in progress has a pulsing dot. While the agent works, the bridge's ongoing notification shows the same steps with a progress bar (only the count when **Message previews** is off). Each update replaces the list. This is a display status, not an autonomous worker.
- The header shows whether an agent is actually there: every authenticated request counts as the agent being seen, so the app can say `Agent listening`, `Agent working`, or `No agent listening · last seen 12 min ago` and tell the user that unread messages are saved.
- `GET /chat/unread`: unacknowledged user messages.
- `POST /chat/listen` with `{"after":0,"timeout_ms":20000}`: bounded long-poll, returns unacknowledged user messages newer than `after` (max 25 seconds).
- `POST /chat/ack` with `{"ids":[1]}`: mark user messages acknowledged **after reading** them.
- `POST /chat/reply` with `{"text":"Working on it"}`: append agent message (up to 2000 characters). The chat shows simple formatting instead of the marks: `**bold**`, `` `code` ``, lines starting with `- ` or `1. ` as lists, `#` headings, and fenced code blocks, which get a **Copy** button. Replies longer than about 14 lines or 700 characters start folded behind **Show more**. Anything else is shown as written. Two optional fields:
  - `"choices":["Yes","Not yet"]` puts up to four answer buttons (each at most 40 characters) under the message. One tap sends that answer as a user message that quotes your question. The buttons belong to the newest question only and disappear once the user has written anything after it.
  - `"reply_to":123` quotes an earlier message (its ID from `/chat/unread` or `/chat/history`) above your reply; tapping the quote scrolls to the original. An unknown ID is refused.
- `POST /chat/image` with `{"name":"chart.png","data_base64":"...","caption":"Build times"}`: show a picture in the chat (JPEG, PNG, GIF or WebP, up to 8 MB; the type is read from the data, not the name). `caption` is optional and is formatted like a reply. The picture is kept in the app's private attachment store and counts toward its limit.
- `GET /chat/history?after=0`: read conversation history. An acknowledged user message carries `ack_ms`, the time it was first acknowledged. A message that answers another carries `reply_to` with the ID, sender and a short copy of the quoted message; a picture carries `image`; a question with buttons carries `choices`.
- After the newest user message is acknowledged, the chat shows `Read · working on a reply` until a reply arrives, the agent stops being seen, or three minutes pass. Acknowledge only what you have read and intend to answer.

The agent checks between workspace operations; the bridge does **not** cause Arena to start a turn or interrupt a currently running tool call. Urgent messages are labeled but do not automatically stop a workspace process. When Arena ends, send “resume” in Arena to have the agent check the inbox again. Never put a token in a URL or source file. Do not grant workspace execution privileges to untrusted people holding the token. POST requests must include a bounded `Content-Length` (standard JSON clients do this automatically); chunked bodies are rejected. Up to four `/chat/listen` requests may wait concurrently; additional listeners receive HTTP 503. A refused request returns HTTP 400 with `"error":"invalid request"` and, where the app made the decision itself, a `detail` line that says why (for example `Unknown reply_to message ID`).

## In the chat

- **Reply to one message:** drag a message to the right, or hold it and choose **Reply**. It is quoted above the typing box and travels with the next message as `reply_to`. Holding a message also offers **Copy** for the whole message and **Select text**, which opens the message as plain text in a pop-up: hold a word, drag the handles and copy just that part (a login code out of a sentence, for example).
- **Pictures:** photos the user attaches and pictures from `POST /chat/image` are shown in the chat. A tap opens the picture full screen, where it can be pinched or double-tapped to zoom. Other files stay a file card.
- **Search:** ⋯ → **Search the chat** marks every match and steps through the messages that contain it, newest first. A match inside a folded reply opens it.
- **Cards above the typing box**, one at a time: *The bridge has a new address* (the tunnel restarted, and the address an agent last reached the app on is no longer the current one; **Copy new connection** copies the current URL and token for pasting into Arena, so clear the clipboard afterwards), *The bridge is offline* (after ten seconds without a tunnel), and *No agent is listening right now* (messages are waiting and no agent has been seen).
- **Home screen widget** (*Agent status*): the current step, a progress bar, and how many replies and messages are waiting. It shows only the status the bridge already holds, refreshes about once a minute while the bridge runs, and opens the chat when tapped.

Screenshots of these are in [docs/screenshots](docs/screenshots). They are drawn by the test build, not captured on a phone.

## Tunnel diagnostics

This app uses a temporary **Cloudflare Quick Tunnel** (`trycloudflare.com`), not a Cloudflare account/API-token connection. The URL changes whenever the tunnel restarts. The app reports `Tunnel connected` only after Cloudflared registers an edge connection and prints a Quick Tunnel URL; it also shows the local server/tunnel state under **Settings → Bridge status**.

Open **Settings → Cloudflare diagnostics** for a phone-side diagnosis and recent sanitized DNS, registration, and tunnel logs. **Copy report** copies the diagnosis, current bridge state, current temporary Quick Tunnel URL, and sanitized log tail; it never includes the bearer token. The report distinguishes an edge registration event from verified external HTTP reachability: a phone log showing `Registered tunnel connection` does not prove an Arena-side `/health` request succeeded. Quick Tunnel URLs change when the tunnel reconnects, so use the current URL shown in the report rather than an older copied address. An initial `on [::1]:53 ... connection refused` followed by successful DNS checks means the local-stub failure may be stale; use the latest resolver checks. A `permission denied` warning for `/proc/sys/net/ipv4/ping_group_range` only disables Cloudflared's optional ICMP proxy. A network that blocks DNS to port 53 may still prevent a connection. The service refreshes Cloudflared after the default network or its DNS configuration changes, lets Cloudflared select IPv4/IPv6 edge addresses automatically, starts with automatic transport, and switches to HTTP/2 after two automatic attempts fail. Both modes have a 30-second registration watchdog.

If an agent reports TLS EOF before it receives an HTTP status, that failure is not visible in the phone's Cloudflare log. First confirm **Bridge status** still says `Tunnel connected`, copy the latest URL/report, and retry authenticated `/health`. An HTTP `401` points to a token mismatch or rotation; `530`/`502` usually indicates a stale URL or unavailable tunnel. Share diagnostic reports only in a trusted/private channel: while the report omits the token, its current temporary URL is still connection information. Never share the bearer token in an issue, public log, or URL.

To separate tunnel connectivity from URL/token problems, set `BRIDGE_URL` to the **current** URL shown by the app and set `BRIDGE_TOKEN` privately, then check the authenticated health endpoint:

```sh
curl --fail-with-body -H "Authorization: Bearer ${BRIDGE_TOKEN}" "${BRIDGE_URL%/}/health"
```

A `200` response with `ok: true` confirms the current tunnel and token work. `401` means the token is wrong or was rotated; `530`/`502` usually means the URL is stale or the tunnel is unavailable. Never put the token in the URL or commit it.

## APK

GitHub Actions builds an arm64 release APK under **Actions → Build release APK → Artifacts** and publishes the latest successful release APK at https://github.com/cid0980/workspace-live-chat/releases/latest/download/Blossom-Bridge-arm64.apk. Release signing uses GitHub Actions secrets; never commit the signing key. Keep a secure backup of the keystore and its password for future updates. Tunnel implementation follows the Android DNS patch from Connect-win and compiles cloudflared 2026.10.7 in CI. Keep the app running with its foreground notification; Android may still stop it under battery restrictions.

## Local development and tests

Use JDK 17, Android SDK platform 35, Gradle 8.10.2, and the Go version specified by Cloudflared's `go.mod`. The release keystore is not needed for debug builds or tests. Example from the repository root:

```sh
GO111MODULE=off go test ./cloudflared_patch
gradle --no-daemon testDebugUnitTest assembleDebug
```

To build a debug APK that also has a working tunnel binary, fetch the same Cloudflared source revision used by CI and build the ignored native-library output:

```sh
git clone https://github.com/cloudflare/cloudflared.git cloudflared-src
git -C cloudflared-src checkout 872b241f94871665c1c157adefcf90c11f0ead96 # Cloudflared 2026.10.7
cp cloudflared_patch/android_init.go cloudflared-src/cmd/cloudflared/
mkdir -p app/src/main/jniLibs/arm64-v8a
(cd cloudflared-src && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags='-s -w' -o ../app/src/main/jniLibs/arm64-v8a/libcloudflared.so ./cmd/cloudflared)
gradle --no-daemon assembleDebug
```

Release packaging requires `SIGNING_KEYSTORE_PATH` and `SIGNING_STORE_PASS`; do not place either value in Git or a shell command literal. CI tests the Go patch, Android unit tests, and a debug build. Pushes and manual CI runs also upload `workspace-live-chat-debug-apk` for device testing (1-day retention); debug builds have a different signature and cannot update a release-signed installation. A successful build still needs a device/network smoke test to verify Cloudflare registration.

## Settings and access

The ⋯ menu opens Settings. The rows of a section share one rounded container, and the right edge of a row says what a tap does: a switch (dark mode, message previews), a copy mark that turns into a tick with "Copied" for a moment, or an arrow for rows that open something. **Bridge status** is read-only: a dot and a badge (`Connected`, `Connecting`, `Stopped`) plus the current address on one line, updated while the screen is open. **Revoke folder access** is dimmed until a folder is shared. Dark mode, version/developer info, start/stop, one-tap copy of URL + token, **Cloudflare diagnostics** (with a token-free **Copy report** action), attachment management, a separate **Copy prompt for a new Arena chat** button (handoff link plus live URL and token), and token rotation live there. The prompt is available only once the tunnel is connected; it contains a secret, so clear the clipboard after pasting. A foreground notification uses an app icon and has a Stop action. Rotating the token revokes the old token immediately without restarting the tunnel; share the replacement privately.

File access is **off until you choose a directory** using Android's system folder picker. No accessibility service or screen capture is requested. `GET /files/list` lists direct files in that folder; `GET /files/read?name=...` reads one direct file as base64 JSON; `POST /files/write` with `{"name":"photo.jpg","mime":"image/jpeg","data_base64":"..."}` creates a new file (no overwrites). Maximum 8 MB per file. Revoke folder access in Settings at any time. Anyone with the bearer token can use these file endpoints while access is enabled: keep the token private and rotate it if exposed.

**All files access** is a second, separate way in, for users who would rather name a folder in the chat than pick one. It is **off by default**. Switching on **Settings → All files access → Open any folder by name** asks for confirmation and then opens Android's own "All files access" screen, where the permission is granted to this app; until both are done every `/storage` route answers 400 with the reason in `detail`. With it on, `GET /storage/status` says what is allowed, `GET /storage/list?path=Download` lists a folder (folders first, up to 500 entries), and `GET /storage/read?path=Download/notes.txt` returns one file as base64 JSON (up to 8 MB). Paths are relative to the phone's shared storage; a full `/storage/emulated/0/...` path works too, and nothing outside that storage can be reached, also not through `..` or a link. Reading is all there is until the user also switches on **Let the agent add files**; then `POST /storage/write` with `{"path":"Download/report.txt","data_base64":"..."}` creates a new file in an existing folder. Nothing is ever overwritten or renamed through the bridge, and an agent cannot delete anything by itself.

To **delete**, an agent can only ask: `POST /storage/delete-request` with `{"paths":["Download/old.apk","Download/empty folder"],"note":"why"}` (up to 200 paths) puts a card in the chat with a **Review and delete** button. The pop-up behind it lists every file and folder by name, with its size and place, and offers **Keep all** and **Delete**; closing it leaves the request waiting. Only the user's tap on **Delete** deletes anything, and no route of the server can give that answer. A folder can be named only when it is empty or everything inside it is named too, so the list on the screen is all that goes; folders at the top of the storage and Android's own folder are refused. A file that changed after the question was asked is left alone. The app then writes the outcome into the chat as a message from the user ("Deleted 3 files, 48.0 MB freed (delete request 7)."), and `GET /storage/delete-request?id=7` returns the request with its `state` (`waiting`, `deleted` or `declined`) and a `result` for each path. Android keeps other apps' private data (`Android/data`) out of reach either way. Anyone with the bearer token has the same reach while the switch is on, so keep the token private, rotate it if it is exposed, and switch the access off when it is not needed.

Every question or list Settings shows (diagnostics, start or stop, rotate the token, saved attachments, the update prompt, the all files confirmation) appears in a pop-up with the app's own colours, in dark and light mode.

The update button downloads the latest release, checks the APK package name, version and signing certificate, then opens Android's standard installer. Android requires you to approve installation and may ask you to enable installs from this app. It does not silently install updates.

### Individual chat attachments

Tap **+** beside the message field, choose **Attach files** and select one or several files in Android's document picker (long-press a file there to select more; up to 10 at once, sent in the order chosen). When a picture is on the clipboard, the same list offers **Paste a picture**; pasting into the message box (or a picture sent from the keyboard) attaches it too, on Android 12 and later. The app copies each file (up to 8 MB) into private app storage and posts an inbox message containing its name and attachment ID. Authenticated agents can download it with `GET /attachments/read?id=<id>`, which returns base64 data and metadata. A selected attachment grants no access to other files. App-private attachment storage is bounded to 30 files or 100 MB; open **Settings → Manage saved attachments** to explicitly remove files you no longer need. Deleting a file leaves its chat announcement in history, but the attachment can no longer be downloaded. An attached photo is shown in the chat as a picture; when its file has been deleted, the message falls back to a file card. Pictures an agent sends with `POST /chat/image` are stored and managed the same way.

Agent replies trigger a separate Android notification if the user allows notification permission. The notification shows what the reply says, and stacks the replies that arrived since the chat was last open; it is not posted while the chat is on screen and clears when the chat opens. A lock screen set to hide sensitive content shows only a generic line, and **Settings → Message previews** turns the text off entirely.

The notification has two actions. **Reply** takes an answer right there (and offers the agent's `choices` as suggestions); the answer is saved as a normal user message and the conversation stays in the notification. **Mark as read** clears it. On Android 12 and later the phone must be unlocked before an answer is sent. The reply goes to a receiver inside the app that other apps cannot call.
