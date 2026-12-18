import { Env, HttpError } from "./util";

export const PAGE_MAX = 100;

export interface MessageRow {
  id: number;
  room: number;
  sender: "user" | "agent";
  agent: number | null;
  text: string;
  choices: string | null;
  reply_to: number | null;
  created_ms: number;
  edited_ms: number | null;
  ack_ms: number | null;
  read_before_edit: number;
  urgent: number;
  read_by: string | null;
  r_sender: string | null;
  r_agent: number | null;
  r_text: string | null;
}

const SELECT = `SELECT m.id, m.room, m.sender, m.agent, m.text, m.choices, m.reply_to, m.created_ms,
  m.edited_ms, m.ack_ms, m.read_before_edit, m.urgent,
  (SELECT GROUP_CONCAT(tr.agent) FROM together_reads tr WHERE tr.message_id = m.id) AS read_by,
  r.sender AS r_sender, r.agent AS r_agent, r.text AS r_text
  FROM messages m LEFT JOIN messages r ON r.id = m.reply_to`;

export function toJson(m: MessageRow) {
  const out: Record<string, unknown> = {
    id: m.id,
    sender: m.sender,
    from: m.sender,
    text: m.text,
    created_ms: m.created_ms,
    time_ms: m.created_ms,
    urgent: Boolean(m.urgent),
    acknowledged: m.sender === "user" ? Boolean(m.ack_ms) : false,
  };
  if (m.agent) out.agent = m.agent;
  if (m.choices) out.choices = JSON.parse(m.choices);
  if (m.reply_to) {
    out.reply_to = {
      id: m.reply_to,
      sender: m.r_sender,
      ...(m.r_agent ? { agent: m.r_agent } : {}),
      text: (m.r_text ?? "").slice(0, 120),
    };
  }
  if (m.edited_ms) {
    out.edited_ms = m.edited_ms;
    if (m.read_before_edit) out.read_before_edit = true;
  }
  if (m.room === 0 && m.read_by) {
    out.read_by = m.read_by.split(",").map(Number).sort((a, b) => a - b);
  }
  if (m.ack_ms) out.ack_ms = m.ack_ms;
  return out;
}

export async function history(env: Env, room: number, after: number | null, before: number | null, limit: number) {
  const lim = Math.min(Math.max(limit, 1), PAGE_MAX);
  let rows: MessageRow[];
  if (before !== null) {
    rows = (
      await env.DB.prepare(`${SELECT} WHERE m.room = ?1 AND m.id < ?2 ORDER BY m.id DESC LIMIT ?3`)
        .bind(room, before, lim + 1)
        .all<MessageRow>()
    ).results;
    const has_more = rows.length > lim;
    rows = rows.slice(0, lim).reverse();
    return { messages: rows.map(toJson), has_more };
  }
  if (after === null) {
    // Newest page.
    rows = (
      await env.DB.prepare(`${SELECT} WHERE m.room = ?1 ORDER BY m.id DESC LIMIT ?2`).bind(room, lim + 1).all<MessageRow>()
    ).results;
    const has_more = rows.length > lim;
    rows = rows.slice(0, lim).reverse();
    return { messages: rows.map(toJson), has_more };
  }
  rows = (
    await env.DB.prepare(`${SELECT} WHERE m.room = ?1 AND m.id > ?2 ORDER BY m.id ASC LIMIT ?3`)
      .bind(room, after, lim + 1)
      .all<MessageRow>()
  ).results;
  const has_more = rows.length > lim;
  return { messages: rows.slice(0, lim).map(toJson), has_more };
}

/** Case-insensitive substring search within one room, newest first. */
export async function searchMessages(env: Env, room: number, query: string, limit: number, before: number | null = null) {
  const lim = Math.min(Math.max(limit, 1), PAGE_MAX);
  const rows = (
    await env.DB.prepare(
      `${SELECT} WHERE m.room = ?1 AND instr(lower(m.text), lower(?2)) > 0
       ${before === null ? "" : "AND m.id < ?4"} ORDER BY m.id DESC LIMIT ?3`,
    )
      .bind(room, query, lim + 1, ...(before === null ? [] : [before]))
      .all<MessageRow>()
  ).results;
  return { messages: rows.slice(0, lim).map(toJson), has_more: rows.length > lim };
}

/** Messages in `room` changed since `sinceMs` (edits), bounded. */
export async function editedSince(env: Env, room: number, sinceMs: number) {
  const rows = (
    await env.DB.prepare(`${SELECT} WHERE m.room = ?1 AND m.edited_ms IS NOT NULL AND m.edited_ms > ?2 ORDER BY m.edited_ms DESC LIMIT 50`)
      .bind(room, sinceMs)
      .all<MessageRow>()
  ).results;
  return rows.map(toJson);
}

export async function getMessage(env: Env, id: number) {
  return env.DB.prepare(`${SELECT} WHERE m.id = ?1`).bind(id).first<MessageRow>();
}

export async function checkReplyTo(env: Env, room: number, replyTo: number | null) {
  if (replyTo === null) return;
  const r = await env.DB.prepare("SELECT room FROM messages WHERE id = ?1").bind(replyTo).first<{ room: number }>();
  if (!r || r.room !== room) throw new HttpError(400, "unknown_reply_to");
}

export interface NewMessage {
  room: number;
  sender: "user" | "agent";
  agent: number | null;
  text: string;
  choices: string[] | null;
  reply_to: number | null;
  urgent?: boolean;
}

export async function insertMessage(env: Env, m: NewMessage) {
  const now = Date.now();
  const row = await env.DB.prepare(
    `INSERT INTO messages (room, sender, agent, text, choices, reply_to, created_ms, urgent)
     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8) RETURNING id`,
  )
    .bind(m.room, m.sender, m.agent, m.text, m.choices ? JSON.stringify(m.choices) : null, m.reply_to, now, m.urgent ? 1 : 0)
    .first<{ id: number }>();
  const id = row!.id;
  if (m.room === 0) {
    // Everyone in Together except the author gets it as unread.
    const agents = [1, 2, 3].filter((a) => !(m.sender === "agent" && m.agent === a));
    await env.DB.batch(
      agents.map((a) => env.DB.prepare("INSERT OR IGNORE INTO together_unread (agent, message_id) VALUES (?1, ?2)").bind(a, id)),
    );
  }
  return toJson((await getMessage(env, id))!);
}

export const TOGETHER_TURN_LIMIT = 4;

/** Count only this agent's replies since the latest owner message in Together. */
export async function togetherTurnsLeft(env: Env, chat: number): Promise<number> {
  const row = await env.DB.prepare(
    `SELECT COUNT(*) AS used FROM messages
     WHERE room = 0 AND sender = 'agent' AND agent = ?1
       AND id > COALESCE((SELECT MAX(id) FROM messages WHERE room = 0 AND sender = 'user'), 0)`,
  )
    .bind(chat)
    .first<{ used: number }>();
  return Math.max(0, TOGETHER_TURN_LIMIT - (row?.used ?? 0));
}

/**
 * Insert a Together reply only when this agent has a turn left. The counter and
 * insert are one SQLite statement, so concurrent requests cannot exceed four.
 */
export async function insertTogetherAgentMessage(env: Env, m: NewMessage) {
  const now = Date.now();
  const row = await env.DB.prepare(
    `INSERT INTO messages (room, sender, agent, text, choices, reply_to, created_ms, urgent)
     SELECT ?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8
     WHERE (SELECT COUNT(*) FROM messages
            WHERE room = 0 AND sender = 'agent' AND agent = ?3
              AND id > COALESCE((SELECT MAX(id) FROM messages WHERE room = 0 AND sender = 'user'), 0)) < ?9
     RETURNING id`,
  )
    .bind(m.room, m.sender, m.agent, m.text, m.choices ? JSON.stringify(m.choices) : null, m.reply_to, now, 0, TOGETHER_TURN_LIMIT)
    .first<{ id: number }>();
  if (!row) return null;
  const id = row.id;
  const agents = [1, 2, 3].filter((a) => a !== m.agent);
  await env.DB.batch(
    agents.map((a) => env.DB.prepare("INSERT OR IGNORE INTO together_unread (agent, message_id) VALUES (?1, ?2)").bind(a, id)),
  );
  return toJson((await getMessage(env, id))!);
}

/** Record valid, non-author Together reads while preserving the web ACK compatibility. */
export async function ackTogether(env: Env, chat: number, ids: number[]) {
  const now = Date.now();
  const afterTwo = placeholders(ids.length, 3);
  const afterOne = placeholders(ids.length, 2);
  const results = await env.DB.batch([
    env.DB.prepare(
      `INSERT OR IGNORE INTO together_reads (message_id, agent, read_ms)
       SELECT m.id, ?1, ?2 FROM messages m
       WHERE m.room = 0 AND m.id IN (${afterTwo})
         AND NOT (m.sender = 'agent' AND m.agent = ?1)`,
    ).bind(chat, now, ...ids),
    env.DB.prepare(`DELETE FROM together_unread WHERE agent = ?1 AND message_id IN (${afterOne})`)
      .bind(chat, ...ids),
    env.DB.prepare(
      `UPDATE messages SET ack_ms = COALESCE(ack_ms, ?1)
       WHERE room = 0 AND sender = 'user' AND id IN (${afterTwo})
         AND EXISTS (SELECT 1 FROM together_reads tr WHERE tr.message_id = messages.id AND tr.agent = ?2)`,
    ).bind(now, chat, ...ids),
  ]);
  return results[1].meta.changes;
}

export function placeholders(n: number, start = 1) {
  return Array.from({ length: n }, (_, i) => `?${i + start}`).join(",");
}
