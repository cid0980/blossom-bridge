import { env, SELF } from "cloudflare:test";

export const ORIGIN = "http://localhost:8787";
let ipCounter = 0;
/** A fresh client IP per test so lockouts never leak between tests. */
export const newIp = () => `10.0.0.${++ipCounter}`;

export async function sha256(s: string) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  let b = "";
  for (const x of new Uint8Array(d)) b += String.fromCharCode(x);
  return btoa(b).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** Creates a session directly in D1 (passkey ceremonies need a real authenticator). */
export async function makeSession(expiresInMs = 3600_000) {
  const token = "s".repeat(10) + crypto.randomUUID().replace(/-/g, "");
  const csrf = "csrf-" + crypto.randomUUID();
  await env.DB.prepare("INSERT INTO sessions (id_hash, csrf, created_ms, expires_ms) VALUES (?1, ?2, ?3, ?4)")
    .bind(await sha256(token), csrf, Date.now(), Date.now() + expiresInMs)
    .run();
  return { cookie: `bb_session=${token}`, csrf };
}

export async function human(
  s: { cookie: string; csrf: string },
  method: string,
  path: string,
  body?: unknown,
  extra: Record<string, string> = {},
) {
  const headers: Record<string, string> = { cookie: s.cookie, "x-csrf-token": s.csrf, origin: ORIGIN, ...extra };
  if (body !== undefined) headers["content-type"] = "application/json";
  return SELF.fetch(ORIGIN + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
}

export async function agent(token: string, method: string, path: string, body?: unknown, ip = "10.9.9.9") {
  const headers: Record<string, string> = { authorization: `Bearer ${token}`, "cf-connecting-ip": ip };
  if (body !== undefined) headers["content-type"] = "application/json";
  return SELF.fetch(ORIGIN + "/api/agent" + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
}

export async function tokensFor(s: { cookie: string; csrf: string }) {
  const out: Record<number, string> = {};
  for (const chat of [1, 2, 3]) {
    const r = await human(s, "POST", `/api/rooms/${chat}/token`);
    out[chat] = ((await r.json()) as { token: string }).token;
  }
  return out;
}
