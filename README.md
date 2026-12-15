# Workspace Live Chat

A minimal Android chat inbox for a workspace agent. No accessibility, screen capture, storage access, or phone-control permissions. The app runs a loopback-only HTTP server and exposes it via a Cloudflare Quick Tunnel. Each request must carry a 256-bit bearer token generated on the device. **Do not publish the token.** The public repository contains no chat history or credentials.

## Agent protocol

Set `BRIDGE_URL` to the URL shown in the app and `BRIDGE_TOKEN` to the copied token. Use `Authorization: Bearer <token>` on every request. The HTTPS URL is temporary and changes on tunnel restart.

- `GET /health`: pending-message count.
- `GET /agent/status` and `POST /agent/status` with `{"state":"working","message":"Checking the project"}`: show a small working-pose status card; set state to `idle` when done. This is a display status, not an autonomous worker.
- `GET /chat/unread`: unacknowledged user messages.
- `POST /chat/listen` with `{"after":0,"timeout_ms":20000}`: bounded long-poll, returns unacknowledged user messages newer than `after` (max 25 seconds).
- `POST /chat/ack` with `{"ids":[1]}`: mark user messages acknowledged **after reading** them.
- `POST /chat/reply` with `{"text":"Working on it"}`: append agent message.
- `GET /chat/history?after=0`: read conversation history.

The agent checks between workspace operations; the bridge does **not** cause Arena to start a turn or interrupt a currently running tool call. Urgent messages are labeled but do not automatically stop a workspace process. When Arena ends, send “resume” in Arena to have the agent check the inbox again. Never put a token in a URL or source file. Do not grant workspace execution privileges to untrusted people holding the token.

## APK

GitHub Actions builds an arm64 release APK under **Actions → Build release APK → Artifacts** and publishes the latest successful release APK at https://github.com/cid0980/workspace-live-chat/releases/latest/download/Workspace-Chat-arm64.apk. Release signing uses GitHub Actions secrets; never commit the signing key. Keep a secure backup of the keystore and its password for future updates. Tunnel implementation follows the Android DNS patch from Connect-win and compiles cloudflared 2026.10.7 in CI. Keep the app running with its foreground notification; Android may still stop it under battery restrictions.
