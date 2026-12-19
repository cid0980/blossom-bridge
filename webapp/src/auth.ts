import {
  generateAuthenticationOptions,
  generateRegistrationOptions,
  verifyAuthenticationResponse,
  verifyRegistrationResponse,
  type AuthenticatorTransport,
} from "@simplewebauthn/server";
import { addActivity } from "./activity";
import { assertNotLocked, recordFailure } from "./ratelimit";
import {
  Env,
  HttpError,
  b64url,
  clientIp,
  fromB64url,
  getCookie,
  json,
  randomToken,
  readJson,
  safeEqual,
  cleanText,
  sha256,
} from "./util";

export const SESSION_MS = 30 * 24 * 3600_000;
const CHALLENGE_MS = 5 * 60_000;

const secure = (env: Env) => env.ORIGIN.startsWith("https://");
export const sessionCookieName = (env: Env) => (secure(env) ? "__Host-bb_session" : "bb_session");
const challengeCookieName = (env: Env) => (secure(env) ? "__Host-bb_chal" : "bb_chal");

function cookie(env: Env, name: string, value: string, maxAgeS: number) {
  return `${name}=${value}; Path=/; HttpOnly; SameSite=Strict; Max-Age=${maxAgeS}${secure(env) ? "; Secure" : ""}`;
}

export interface Session {
  idHash: string;
  csrf: string;
}

/** Returns the session for this request, or null. */
export async function getSession(req: Request, env: Env): Promise<Session | null> {
  const raw = getCookie(req, sessionCookieName(env));
  if (!raw || !/^[A-Za-z0-9_-]{40,64}$/.test(raw)) return null;
  const idHash = await sha256(raw);
  const row = await env.DB.prepare("SELECT csrf FROM sessions WHERE id_hash = ?1 AND expires_ms > ?2")
    .bind(idHash, Date.now())
    .first<{ csrf: string }>();
  return row ? { idHash, csrf: row.csrf } : null;
}

/** For human routes: a valid session, plus Origin and CSRF checks on anything that changes state. */
export async function requireSession(req: Request, env: Env): Promise<Session> {
  const s = await getSession(req, env);
  if (!s) throw new HttpError(401, "unauthorized");
  if (req.method !== "GET" && req.method !== "HEAD") {
    assertSameOrigin(req, env);
    const sent = req.headers.get("x-csrf-token") || "";
    if (!(await safeEqual(sent, s.csrf))) throw new HttpError(403, "csrf");
  }
  return s;
}

export function assertSameOrigin(req: Request, env: Env) {
  // The quick tunnel's backend leg is plain http, so it forwards Origin with an
  // http scheme even from an https page. Accept the same host in either scheme;
  // every other origin is still rejected (CSRF stays intact).
  const seen = req.headers.get("origin");
  const httpOrigin = env.ORIGIN.replace(/^https:/, "http:");
  if (seen !== env.ORIGIN && seen !== httpOrigin) throw new HttpError(403, "bad_origin");
}

async function newSession(env: Env): Promise<{ cookie: string; csrf: string }> {
  const token = randomToken(32);
  const csrf = randomToken(24);
  const now = Date.now();
  await env.DB.batch([
    env.DB.prepare("DELETE FROM sessions WHERE expires_ms <= ?1").bind(now),
    env.DB.prepare("INSERT INTO sessions (id_hash, csrf, created_ms, expires_ms) VALUES (?1, ?2, ?3, ?4)").bind(
      await sha256(token),
      csrf,
      now,
      now + SESSION_MS,
    ),
  ]);
  return { cookie: cookie(env, sessionCookieName(env), token, SESSION_MS / 1000), csrf };
}

type ChallengeKind = "register" | "recover" | "login";

async function peekChallengeKind(req: Request, env: Env): Promise<string | null> {
  const id = getCookie(req, challengeCookieName(env));
  if (!id) return null;
  const r = await env.DB.prepare("SELECT kind FROM challenges WHERE id = ?1").bind(id).first<{ kind: string }>();
  return r?.kind ?? null;
}

async function saveChallenge(env: Env, kind: ChallengeKind, challenge: string) {
  const id = randomToken(24);
  const now = Date.now();
  await env.DB.batch([
    env.DB.prepare("DELETE FROM challenges WHERE expires_ms <= ?1").bind(now),
    env.DB.prepare("INSERT INTO challenges (id, challenge, kind, expires_ms) VALUES (?1, ?2, ?3, ?4)").bind(
      id,
      challenge,
      kind,
      now + CHALLENGE_MS,
    ),
  ]);
  return cookie(env, challengeCookieName(env), id, CHALLENGE_MS / 1000);
}

/** Reads and deletes the challenge (single use). */
async function takeChallenge(req: Request, env: Env, kind: ChallengeKind): Promise<string> {
  const id = getCookie(req, challengeCookieName(env));
  if (!id) throw new HttpError(400, "no_challenge");
  const row = await env.DB.prepare("DELETE FROM challenges WHERE id = ?1 AND kind = ?2 AND expires_ms > ?3 RETURNING challenge")
    .bind(id, kind, Date.now())
    .first<{ challenge: string }>();
  if (!row) throw new HttpError(400, "no_challenge");
  return row.challenge;
}

async function credentialCount(env: Env) {
  const r = await env.DB.prepare("SELECT COUNT(*) AS n FROM credentials").first<{ n: number }>();
  return r?.n ?? 0;
}

export async function handleAuth(req: Request, env: Env, path: string): Promise<Response> {
  if (path === "/api/session" && req.method === "GET") {
    const s = await getSession(req, env);
    const none = (await credentialCount(env)) === 0;
    const recovery = !none && !s && env.ALLOW_RECOVERY === "1";
    return json({ authenticated: !!s, setup_needed: none || recovery, recovery, ...(s ? { csrf: s.csrf } : {}) });
  }
  if (req.method !== "POST") throw new HttpError(405, "method_not_allowed");
  assertSameOrigin(req, env);
  const bucket = "human:" + clientIp(req);

  if (path === "/api/auth/register/options") {
    await assertNotLocked(env, bucket);
    const body = await readJson(req, 4096);
    const count = await credentialCount(env);
    const recovery = count > 0 && env.ALLOW_RECOVERY === "1" && !(await getSession(req, env));
    if (count === 0 || recovery) {
      // The first passkey needs the setup code the owner set as a secret.
      const code = typeof body.setup_code === "string" ? body.setup_code : "";
      if (!env.SETUP_CODE || env.SETUP_CODE.length < 12) throw new HttpError(503, "setup_code_not_configured");
      if (!(await safeEqual(code, env.SETUP_CODE))) {
        await recordFailure(env, bucket);
        throw new HttpError(403, "wrong_setup_code");
      }
    } else {
      // Adding another device requires being signed in already.
      await requireSession(req, env);
    }
    const existing = (await env.DB.prepare("SELECT id, transports FROM credentials").all<{ id: string; transports: string | null }>())
      .results;
    const options = await generateRegistrationOptions({
      rpName: env.RP_NAME,
      rpID: env.RP_ID,
      userName: "owner",
      userDisplayName: "Owner",
      userID: new TextEncoder().encode("blossom-bridge-owner"),
      attestationType: "none",
      excludeCredentials: existing.map((c) => ({
        id: c.id,
        transports: c.transports ? (JSON.parse(c.transports) as AuthenticatorTransport[]) : undefined,
      })),
      authenticatorSelection: { residentKey: "required", userVerification: "required" },
    });
    const setCookie = await saveChallenge(env, recovery ? "recover" : "register", options.challenge);
    return json(options, 200, { "set-cookie": setCookie });
  }

  if (path === "/api/auth/register/verify") {
    await assertNotLocked(env, bucket);
    const body = await readJson(req, 16384);
    // A "recover" challenge was only handed out after the setup code was checked
    // while ALLOW_RECOVERY was on; check the flag again in case it was turned off since.
    const recoverChallenge = await peekChallengeKind(req, env);
    const recovering = recoverChallenge === "recover";
    if (recovering && env.ALLOW_RECOVERY !== "1") throw new HttpError(403, "recovery_off");
    const expectedChallenge = await takeChallenge(req, env, recovering ? "recover" : "register");
    if (!recovering && (await credentialCount(env)) > 0) await requireSession(req, env);
    const name = body.name === undefined ? "Passkey" : cleanText(body.name, "name", 40).trim() || "Passkey";
    let verification;
    try {
      verification = await verifyRegistrationResponse({
        response: body as never,
        expectedChallenge,
        expectedOrigin: env.ORIGIN,
        expectedRPID: env.RP_ID,
        requireUserVerification: true,
      });
    } catch {
      throw new HttpError(400, "verification_failed");
    }
    if (!verification.verified || !verification.registrationInfo) throw new HttpError(400, "verification_failed");
    const c = verification.registrationInfo.credential;
    const insert = env.DB.prepare(
      "INSERT INTO credentials (id, public_key, counter, transports, name, created_ms) VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
    ).bind(c.id, b64url(c.publicKey), c.counter, JSON.stringify(c.transports ?? []), name, Date.now());
    if (recovering) {
      // Recovery replaces every old passkey and signs out every old session.
      await env.DB.batch([env.DB.prepare("DELETE FROM credentials"), env.DB.prepare("DELETE FROM sessions"), insert]);
    } else {
      await insert.run();
    }
    await addActivity(
      env,
      "Security",
      recovering ? "Recovery replaced passkeys" : "Passkey added",
      recovering ? "Recovery replaced every old passkey and signed out old sessions." : `Device passkey added: ${name}`,
    );
    const s = await newSession(env);
    return json({ ok: true, csrf: s.csrf }, 200, { "set-cookie": s.cookie });
  }

  if (path === "/api/auth/login/options") {
    await assertNotLocked(env, bucket);
    const options = await generateAuthenticationOptions({ rpID: env.RP_ID, userVerification: "required" });
    const setCookie = await saveChallenge(env, "login", options.challenge);
    return json(options, 200, { "set-cookie": setCookie });
  }

  if (path === "/api/auth/login/verify") {
    await assertNotLocked(env, bucket);
    const body = await readJson(req, 16384);
    const expectedChallenge = await takeChallenge(req, env, "login");
    const credId = typeof body.id === "string" ? body.id : "";
    const row = await env.DB.prepare("SELECT id, public_key, counter, transports FROM credentials WHERE id = ?1")
      .bind(credId)
      .first<{ id: string; public_key: string; counter: number; transports: string | null }>();
    if (!row) {
      await recordFailure(env, bucket);
      throw new HttpError(401, "unknown_passkey");
    }
    let verification;
    try {
      verification = await verifyAuthenticationResponse({
        response: body as never,
        expectedChallenge,
        expectedOrigin: env.ORIGIN,
        expectedRPID: env.RP_ID,
        requireUserVerification: true,
        credential: {
          id: row.id,
          publicKey: fromB64url(row.public_key),
          counter: row.counter,
          transports: row.transports ? JSON.parse(row.transports) : undefined,
        },
      });
    } catch {
      verification = null;
    }
    if (!verification?.verified) {
      await recordFailure(env, bucket);
      throw new HttpError(401, "verification_failed");
    }
    await env.DB.prepare("UPDATE credentials SET counter = ?1 WHERE id = ?2")
      .bind(verification.authenticationInfo.newCounter, row.id)
      .run();
    const s = await newSession(env);
    return json({ ok: true, csrf: s.csrf }, 200, { "set-cookie": s.cookie });
  }

  if (path === "/api/auth/logout-all") {
    await requireSession(req, env);
    await env.DB.prepare("DELETE FROM sessions").run();
    await addActivity(env, "Security", "Signed out everywhere", "Every browser session was ended.");
    return json({ ok: true }, 200, { "set-cookie": cookie(env, sessionCookieName(env), "", 0) });
  }

  if (path === "/api/auth/logout") {
    const s = await requireSession(req, env);
    await env.DB.prepare("DELETE FROM sessions WHERE id_hash = ?1").bind(s.idHash).run();
    await addActivity(env, "Security", "Signed out this device", "One browser session was ended.");
    return json({ ok: true }, 200, { "set-cookie": cookie(env, sessionCookieName(env), "", 0) });
  }

  // TEST COPY ONLY: password sign-in, active only when LOGIN_PASSWORD is set (.dev.vars).
  if (path === "/api/auth/password") {
    await assertNotLocked(env, bucket);
    if (!env.LOGIN_PASSWORD) throw new HttpError(404, "not_found");
    const body = await readJson(req, 4096);
    const pw = typeof body.password === "string" ? body.password : "";
    if (!(await safeEqual(pw, env.LOGIN_PASSWORD))) {
      await recordFailure(env, bucket);
      throw new HttpError(403, "wrong_password");
    }
    const s = await newSession(env);
    await addActivity(env, "Security", "Signed in with password", "Password sign-in used on the local test copy.");
    return json({ ok: true, csrf: s.csrf }, 200, { "set-cookie": s.cookie });
  }

  throw new HttpError(404, "not_found");
}
