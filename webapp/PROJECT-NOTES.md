# Project notes (decisions so far)

Working notes from building the hosted web app, so a later session or contributor
can pick up where this left off. No secrets belong in this file.

## Goal
Use Blossom Bridge from an iPhone and from Ubuntu/macOS desktops without an Android
phone running a tunnel. One responsive, installable web app (PWA) plus a hosted
backend. The Android app in `app/` stays as it is.

## Decisions
- **Hosting:** Cloudflare Free plan. One Worker serves the PWA (`public/`) and the
  API (`/api/*`) from the same origin, with D1 for data. No paid resources.
- **Owner sign-in:** passkeys (WebAuthn) with an HttpOnly, SameSite=Strict session
  cookie and a CSRF header. No tokens in localStorage. The first passkey needs a
  one-time `SETUP_CODE` secret (at least 12 characters); recovery needs a new code
  plus a deploy with `ALLOW_RECOVERY=1`.
- **Agents:** one bearer token per chat (1–3), stored only as a SHA-256 hash and
  shown once. A token reaches its own chat and Together, nothing else. The API under
  `/api/agent/` mirrors the Android bridge's routes (health, guide, chat/*,
  agent/status, together/*).
- **Wrong tokens:** 5 in a minute lock that client address for 10 minutes. This is
  per address, unlike the Android app's global lock, so a stranger can't lock you out.
- **Core chat parity:** urgent flags, room-scoped search, owner-wide saved prompts, combined
  private/Together listening and four Together replies per agent after each owner message.
  Saved prompts allow duplicate names, insert at the cursor and never send automatically.
- **Reads and Activity:** Together reads are per agent and reset on edit. The owner-only cloud
  Activity log holds 200 security/token events and has no agent read or clear route.
- **Pictures/attachments:** not supported yet (text only). D1 rows max out at 2 MB,
  and R2 needs billing details, so this waits for an explicit decision.
- **Quotas:** `chat/listen` polls D1 every 3 s for at most 25 s (the Free plan allows
  50 queries per request), ack lists are capped at 90 ids, and presence writes are
  throttled to once per 30 s. The PWA polls only while visible, with backoff.

## Verified Cloudflare Free-plan limits (checked 2026-12-18)
100,000 Worker requests/day; 10 ms CPU per request; 50 D1 queries per invocation;
D1: 5M rows read/day, 100k rows written/day, 500 MB per database, 5 GB total.
See `DEPLOY.md` for sources.

## Status
- Deployed to the owner's workers.dev address, with D1 migrations applied.
- Owner passkey sign-in works on the live site (tested in desktop Chrome).
- Core parity code adds urgent flags, search, saved prompts and Together listen/turn routes,
  with regression tests and a webapp job in GitHub Actions. Device verification is still needed.
- Next: test an Arena agent against Chat 1, set up the iPhone (Safari, Add to Home
  Screen), and decide on attachments and notifications.

## Redeploying
Always pass the live address settings, or passkey sign-in breaks:
`npx wrangler deploy --var RP_ID:<host> --var ORIGIN:https://<host>` (see `DEPLOY.md`).
