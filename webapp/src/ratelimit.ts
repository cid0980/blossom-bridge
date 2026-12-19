import { addActivity } from "./activity";
import { Env, HttpError } from "./util";

export const WINDOW_MS = 60_000;
export const MAX_FAILURES = 5;
export const LOCK_MS = 10 * 60_000;

export async function assertNotLocked(env: Env, bucket: string, now = Date.now()) {
  const r = await env.DB.prepare("SELECT locked_until_ms FROM auth_failures WHERE bucket = ?1")
    .bind(bucket)
    .first<{ locked_until_ms: number | null }>();
  if (r?.locked_until_ms && r.locked_until_ms > now) {
    const s = Math.ceil((r.locked_until_ms - now) / 1000);
    throw new HttpError(429, "locked", { retry_after_s: s }, { "retry-after": String(s) });
  }
}

/** What the Connection page shows: any active lock, and how many wrong tokens recently. */
export async function guardState(env: Env, now = Date.now()) {
  const r = await env.DB.prepare(
    "SELECT MAX(locked_until_ms) AS until, SUM(CASE WHEN window_start_ms > ?1 THEN count ELSE 0 END) AS wrong FROM auth_failures",
  )
    .bind(now - WINDOW_MS)
    .first<{ until: number | null; wrong: number | null }>();
  const until = r?.until && r.until > now ? r.until : null;
  return { locked: until !== null, until_ms: until, wrong: Number(r?.wrong ?? 0) };
}

/** The owner ends a lock from Settings, Connection — the right token answers again at once. */
export async function endLock(env: Env, now = Date.now()) {
  await env.DB.prepare(
    "UPDATE auth_failures SET locked_until_ms = NULL, count = 0, window_start_ms = ?1 WHERE locked_until_ms > ?1 OR window_start_ms > ?2",
  )
    .bind(now, now - WINDOW_MS)
    .run();
  await addActivity(env, "Security", "Wrong-token lock ended", "Requests with the right token are answered again.", now);
}

/** Counts one failure; after MAX_FAILURES within WINDOW_MS the bucket is locked for LOCK_MS. */
export async function recordFailure(env: Env, bucket: string, now = Date.now()) {
  await env.DB.prepare(
    `INSERT INTO auth_failures (bucket, count, window_start_ms, locked_until_ms) VALUES (?1, 1, ?2, NULL)
     ON CONFLICT(bucket) DO UPDATE SET
       count = CASE WHEN ?2 - window_start_ms > ?3 THEN 1 ELSE count + 1 END,
       window_start_ms = CASE WHEN ?2 - window_start_ms > ?3 THEN ?2 ELSE window_start_ms END,
       locked_until_ms = CASE WHEN (CASE WHEN ?2 - window_start_ms > ?3 THEN 1 ELSE count + 1 END) >= ?4
                              THEN ?2 + ?5 ELSE locked_until_ms END`,
  )
    .bind(bucket, now, WINDOW_MS, MAX_FAILURES, LOCK_MS)
    .run();
  await addActivity(
    env,
    "Security",
    bucket.startsWith("agent:") ? "Refused agent token" : "Refused owner sign-in",
    "A request was refused. No IP address or credential is stored in Activity.",
    now,
  );
}
