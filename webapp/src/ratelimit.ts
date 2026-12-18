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
