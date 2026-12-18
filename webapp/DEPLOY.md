# Deploying to your own Cloudflare account

You run every command here yourself, in your own terminal. Never paste tokens, setup codes or
passwords into a chat, an issue, or a file in this repository. Everything here uses the
**Free plan**; nothing below adds a payment method or a paid resource.

## Free-plan limits this app is designed for

Checked 2026-12-18 in Cloudflare's official docs
([Workers limits](https://developers.cloudflare.com/workers/platform/limits/),
[D1 limits](https://developers.cloudflare.com/d1/platform/limits/),
[D1 pricing](https://developers.cloudflare.com/d1/platform/pricing/),
[static assets billing](https://developers.cloudflare.com/workers/static-assets/billing-and-limitations/)).
They can change; check again before relying on them.

| Limit (Free) | Value | How the app stays inside it |
|---|---|---|
| Worker requests | 100,000/day, reset 00:00 UTC; after that `/api/*` fails until reset | The app polls 3 s → 30 s with backoff and stops while hidden; static files are free and unlimited |
| CPU per request | 10 ms (waiting on D1 does not count) | Small handlers; long-poll time is waiting, not CPU |
| D1 queries per invocation | 50 (a `batch()` counts as one) | `chat/listen` polls every 3 s for at most 25 s, about 12 queries in all |
| D1 rows read | 5 million/day | Every query uses an index and is capped at 100 rows; a test checks rows read |
| D1 rows written | 100,000/day (index updates count too) | "Last seen" written at most every 30 s; no writes when polling |
| D1 bound parameters | 100 per query | `ack` accepts at most 90 ids |
| D1 row size | 2 MB | Text only; messages and saved prompts are at most 2000 characters |
| D1 database size | 500 MB per database, 5 GB total, 10 databases | Text only; export and prune old chats if it grows |
| Time Travel | 7 days | Plus `wrangler d1 export` backups |

When a daily limit is reached, D1 and the Worker return errors until the reset; the app shows
"Offline. Retrying." and keeps your unsent text.

## 0. Before you start

- A Cloudflare account (free).
- Node.js 20 or newer.
- Check the current Free-plan limits (see README) still suit you.

## 1. Log in to Wrangler (browser login, no API token)

```bash
cd webapp
npm install
npx wrangler login
```

A browser window opens on Cloudflare; approve it there.

## 2. The D1 database (already done)

Your database `blossom-bridge` already exists and its `database_id` is in `wrangler.toml`, so
skip this step. (For a fresh account it would be `npx wrangler d1 create blossom-bridge`,
then copying the printed id into `wrangler.toml`.)

## 3. Create the tables

```bash
npx wrangler d1 migrations apply blossom-bridge --remote
```

## 4. Choose your address

Passkeys are tied to the exact host name, so find it before creating a passkey. A first plain
deploy is harmless (nobody can sign in yet: there is no setup code) and prints the address,
for example `https://blossom-bridge-web.<your-subdomain>.workers.dev`:

```bash
npx wrangler deploy
```

If Cloudflare asks you to pick a workers.dev subdomain first, choose one in the dashboard. (A custom domain is possible later but
needs a domain on Cloudflare; ask before buying one.)

## 5. Set the setup code (secret)

Make a long random code on your own computer, for example:

```bash
openssl rand -base64 24
```

Then store it as a secret (Wrangler asks for the value; it is not shown or saved locally):

```bash
npx wrangler secret put SETUP_CODE
```

Keep the code somewhere private (a password manager) until you have created your passkey.

## 6. Deploy with your address

Replace the host below with the one printed in step 4, in both places:

```bash
npx wrangler deploy --var RP_ID:blossom-bridge-web.YOUR-SUBDOMAIN.workers.dev --var ORIGIN:https://blossom-bridge-web.YOUR-SUBDOMAIN.workers.dev
```

Use the same `--var` values on every later deploy (or put them in `wrangler.toml`'s `[vars]`).
If you deploy without them, the server expects `localhost` and passkey sign-in will fail.

## 7. Create your passkey

1. Open your address on the device you use most (for example Safari on your iPhone).
2. Enter the setup code, then approve with Face ID / Touch ID.
3. Signed in, use **Add a passkey** on each other device (Mac, Ubuntu laptop), or rely on
   iCloud Keychain / Google Password Manager syncing.
4. Close registration once you are done:

```bash
npx wrangler secret delete SETUP_CODE
```

## 8. Install the app

- **iPhone**: Safari → Share → Add to Home Screen.
- **macOS / Ubuntu**: Chrome or Edge → the install icon in the address bar. (Safari on macOS:
  File → Add to Dock.)

## 9. Connect an agent

Open Chat 1 (or 2, 3) → **Agent connection** → **Create new token**. Copy the base URL and the
token, and hand them to the agent privately. The token is shown once; create a new one to
rotate it, or **Turn off token** to disconnect the agent.

## Lost all passkeys (recovery)

Use this only if no device can sign in any more. Two separate switches must both be on, so a
leaked setup code alone can never add a passkey to a working account:

1. Make a **new** random setup code on your computer (`openssl rand -base64 24`) and store it:

```bash
npx wrangler secret put SETUP_CODE
```

2. Deploy with recovery switched on (same `--var` values as step 6, plus one more):

```bash
npx wrangler deploy --var RP_ID:blossom-bridge-web.YOUR-SUBDOMAIN.workers.dev --var ORIGIN:https://blossom-bridge-web.YOUR-SUBDOMAIN.workers.dev --var ALLOW_RECOVERY:1
```

3. Open the app. It shows the setup form with a recovery warning. Enter the new code and
   create a passkey. This **removes every old passkey and signs out every device**; your
   chats and agent tokens are kept.
4. Switch recovery off again at once, and remove the code:

```bash
npx wrangler deploy --var RP_ID:blossom-bridge-web.YOUR-SUBDOMAIN.workers.dev --var ORIGIN:https://blossom-bridge-web.YOUR-SUBDOMAIN.workers.dev
```

```bash
npx wrangler secret delete SETUP_CODE
```

Why this design: with only the setup code, anyone who once saw it could quietly add their own
passkey. Requiring a deploy (which only you can do, signed in to Cloudflare) closes that, and
replacing the old passkeys means a lost or stolen device cannot keep access.

## Day-to-day

- Live logs (no message text is logged): `npx wrangler tail`
- Usage against the free limits: Cloudflare dashboard → Workers & Pages → your Worker, and
  Storage & Databases → D1.
- Back up the database: `npx wrangler d1 export blossom-bridge --remote --output backup.sql`
  (contains your chats; keep it private and out of Git).
- New schema files: `npx wrangler d1 migrations apply blossom-bridge --remote`.

## Removing everything

Cloudflare dashboard → delete the Worker `blossom-bridge-web` and the D1 database
`blossom-bridge`. This permanently deletes all chats.
