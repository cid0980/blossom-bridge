# Deploying to your own Cloudflare account

You run every command here yourself, in your own terminal. Never paste tokens, setup codes or
passwords into a chat, an issue, or a file in this repository. Everything here uses the
**Free plan**; nothing below adds a payment method or a paid resource.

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

## 2. Create the D1 database

```bash
npx wrangler d1 create blossom-bridge
```

Copy the printed `database_id` into `wrangler.toml` (replace the `00000000-…` placeholder).
The id is not a secret, but you may prefer not to commit it to a public repo.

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
