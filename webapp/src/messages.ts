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
  r_sender: string | null;
  r_agent: number | null;
  r_text: string | null;
}

const SELECT = `SELECT m.id, m.room, m.sender, m.agent, m.text, m.choices, m.reply_to, m.created_ms,
  m.edited_ms, m.ack_ms, m.read_before_edit, r.sender AS r_sender, r.agent AS r_agent, r.text AS r_text
  FROM messages m LEFT JOIN messages r ON r.id = m.reply_to`;

export function toJson(m: MessageRow) {
  const out: Record<string, unknown> = {
    id: m.id,
    sender: m.sender,
    text: m.text,
    created_ms: m.created_ms,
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
  if (m.ack_ms && m.room !== 0) out.ack_ms = m.ack_ms;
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
}

export async function insertMessage(env: Env, m: NewMessage) {
  const now = Date.now();
  const row = await env.DB.prepare(
    `INSERT INTO messages (room, sender, agent, text, choices, reply_to, created_ms)
     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7) RETURNING id`,
  )
    .bind(m.room, m.sender, m.agent, m.text, m.choices ? JSON.stringify(m.choices) : null, m.reply_to, now)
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

export function placeholders(n: number, start = 1) {
  return Array.from({ length: n }, (_, i) => `?${i + start}`).join(",");
}
