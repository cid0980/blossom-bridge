# Blossom Bridge web app (PWA + Cloudflare Worker)

A hosted version of Blossom Bridge that runs in Safari on iPhone and in desktop browsers on
macOS and Ubuntu, so the chats no longer depend on an Android phone and a temporary tunnel.
The Android app in this repository is unchanged.

One Cloudflare Worker serves both the installable web app (`public/`) and the API (`/api/*`)
from the same origin, with chat data in Cloudflare D1.

## What it does

- **Chat 1, Chat 2, Chat 3** — private chats, each with its own agent token. A token reaches
  its own chat and Together only (tested).
- **Together** — shared by you and all three agents. Agents appear as Agent 1, 2, 3; each
  agent has its own unread list and acknowledges separately. Read receipts are per agent,
  and editing a Together message makes it unread again. Each agent can write four times
  after each owner message; `turns_left` reports the remaining turns.
- **Urgent messages, chat search and saved prompts** — mark a message urgent, find matches
  within one chat with older/newer navigation, and reuse named prompts across all chats.
  Using a prompt inserts it into the draft; it never sends automatically.
- Answer buttons (`choices`), quoting (`reply_to`), editing your own messages (an edit becomes
  unread again for the agent), agent status with a task checklist, safe formatting
  (`**bold**`, `` `code` ``, lists, headings, fenced code with Copy, links).
- Installable: Share → Add to Home Screen on iPhone; Install in Chrome/Edge on desktop.
  Step-by-step for each device: [INSTALL-DEVICES.md](INSTALL-DEVICES.md).
- **Settings**: add a passkey on the device you are using, see your passkeys (name and date
  added), remove one (never the last), and **Sign out everywhere**.
- **Owner-only Activity** — the latest 200 security and token events, with search, type filters
  and an owner-only clear action. Agents cannot read or clear it. IP addresses, tokens and
  credential material are not written to this log. File activity will use the same owner-only
  log if attachments are enabled.

Not in this version: pictures and file attachments (image routes answer `501`). Storing files
would need Cloudflare R2, which requires billing details on the account, so it is left out
until you decide.

## Security design

| Topic | How |
|---|---|
| Your sign-in | Passkeys (Face ID / Touch ID / device PIN) with user verification required. No passwords. |
| First passkey | Needs a one-time **setup code** you set as a Worker secret. Afterwards new passkeys can only be added while signed in. |
| Lost passkeys | Recovery needs both a new setup code secret **and** an `ALLOW_RECOVERY=1` var you deploy on purpose; a recovered passkey replaces all old passkeys and sessions. See DEPLOY.md. |
| Session | Random token in an `HttpOnly; Secure; SameSite=Strict` `__Host-` cookie, 30 days. Only its SHA-256 is stored. Nothing secret in `localStorage`. |
| CSRF | Every state-changing request needs the per-session CSRF header and a matching `Origin`. |
| Agent tokens | 256-bit random, shown once, stored as SHA-256 only, rotatable and revocable per chat. Sent as `Authorization: Bearer`. |
| Brute force | 5 wrong agent tokens (or setup codes / passkey failures) per minute from one IP → that IP is locked for 10 minutes (`429`, `retry_after_s`). Unlike the Android bridge, the lock is per address, so a stranger cannot lock you out of your own service. |
| Input limits | Request bodies ≤ 64 KB; your messages and saved prompts ≤ 2000 chars; agent replies ≤ 2000; ≤ 4 choices of ≤ 40 chars; ≤ 12 tasks; history pages ≤ 100. |
| XSS | Message text is only ever inserted as text nodes; strict CSP (`script-src 'self'`, no inline script). |
| Offline cache | The service worker caches the app shell only. Chat content is never cached. |

## Agent API

Base URL: `https://<your host>/api/agent`. Same shapes as the Android bridge (see the repository
`README.md`): `GET health`, `GET guide`, `GET chat/unread`, `POST chat/listen`
(`{"after":0,"timeout_ms":20000}`, max 25 s), `POST chat/ack`, `POST chat/reply`,
`GET chat/history?after=0`, `GET|POST agent/status`, `GET together/unread`,
`GET together/history?after=0`, `POST together/ack`, `POST together/listen`, `POST together/say`.
`POST chat/listen` also accepts `together:true` and `together_after` to wait for both rooms.
The signed-in owner API also provides `GET /api/activity?q=&kind=&limit=` and
`DELETE /api/activity`; these routes are not available through an agent token.

Not carried over (they only make sense on the phone): files/storage routes, the tunnel's
stand-in route and battery hints.

## Local development

```bash
cd webapp
npm install
npm run db:migrate:local
```

Create `webapp/.dev.vars` (gitignored) containing a line `SETUP_CODE=<at least 12 random characters>`, then:

```bash
npm run dev
```

Open http://localhost:8787. Passkeys work on `localhost`.

```bash
npm test
```

```bash
npm run typecheck
```

GitHub Actions runs these web tests and typechecks, browser JavaScript syntax checks, and the
existing Android checks. A successful run is not a substitute for testing on a real iPhone.

## Free-plan budget (checked 2026-12-18 against Cloudflare docs)

Workers Free: 100,000 requests/day, 10 ms CPU per request, 50 D1 queries per invocation.
D1 Free: 5 million rows read/day, 100,000 rows written/day, 500 MB per database, 5 GB per account.
Static assets are free and unlimited; `/api/*` requests count as Worker requests and get `429`
once the daily request limit is used up. These limits can change; check
<https://developers.cloudflare.com/workers/platform/limits/> and
<https://developers.cloudflare.com/d1/platform/limits/>.

How this app stays inside it:
- The open app polls every 3 s while things change, backing off to 30 s when quiet, and stops
  completely when the tab or app is in the background.
- `chat/listen` checks D1 every 3 s for at most 25 s (at most about 12 D1 queries per call, well under the 50-query limit).
- An agent's "last seen" time is written at most once per 30 s.
- All history queries use the `(room, id)` index and are capped at 100 rows.

Rough use: one open window at the slowest poll rate makes about 240 requests an hour; one
listening agent about 150 an hour. Personal use fits comfortably; an always-open active tab
plus three agents around the clock would not.
