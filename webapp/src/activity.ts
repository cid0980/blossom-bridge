import { Env, HttpError, json, optInt } from "./util";

export const ACTIVITY_MAX = 200;
export const ACTIVITY_KINDS = ["Files", "Folders", "Deletes", "Security", "Other"] as const;
export type ActivityKind = (typeof ACTIVITY_KINDS)[number];

function tidy(value: string): string {
  const line = value.replace(/[\u0000-\u001F\u007F]/g, " ").replace(/\s+/g, " ").trim();
  return line.length <= 160 ? line : line.slice(0, 159) + "…";
}

/** Write a bounded event; no agent route exposes the owner-only read/clear APIs. */
export async function addActivity(env: Env, kind: ActivityKind, title: string, detail = "", now = Date.now()) {
  const entry = {
    created_ms: now,
    kind,
    title: tidy(title),
    detail: tidy(detail),
  };
  await env.DB.batch([
    env.DB.prepare("INSERT INTO activity_log (created_ms, kind, title, detail) VALUES (?1, ?2, ?3, ?4)")
      .bind(entry.created_ms, entry.kind, entry.title, entry.detail),
    env.DB.prepare(`DELETE FROM activity_log WHERE id NOT IN (
      SELECT id FROM activity_log ORDER BY id DESC LIMIT ?1
    )`).bind(ACTIVITY_MAX),
  ]);
}

export async function listActivity(env: Env, url: URL) {
  const query = (url.searchParams.get("q") ?? "").trim().slice(0, 80);
  const requestedKind = url.searchParams.get("kind") ?? "All types";
  const kind = requestedKind === "All types" ? null : requestedKind;
  if (kind !== null && !ACTIVITY_KINDS.includes(kind as ActivityKind)) {
    throw new HttpError(400, "invalid", { field: "kind" });
  }
  const limit = Math.min(optInt(url.searchParams.get("limit"), "limit", 1, 200) ?? 200, ACTIVITY_MAX);
  const rows = (await env.DB.prepare(
    `SELECT id, created_ms, kind, title, detail FROM activity_log
     WHERE (?1 IS NULL OR kind = ?1)
       AND (?2 = '' OR instr(lower(title || ' ' || detail), lower(?2)) > 0)
     ORDER BY id DESC LIMIT ?3`,
  ).bind(kind, query, limit).all()).results;
  return json({ entries: rows, kinds: ["All types", ...ACTIVITY_KINDS] });
}

export async function clearActivity(env: Env) {
  await env.DB.prepare("DELETE FROM activity_log").run();
  return json({ ok: true });
}
