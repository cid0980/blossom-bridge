import { addActivity, clearActivity, listActivity } from "./activity";
import { GUIDE } from "./agent";
import { requireSession } from "./auth";
import { endLock, guardState } from "./ratelimit";
import { checkReplyTo, editedSince, getMessage, history, insertMessage, searchMessages, toJson } from "./messages";
import { Env, HttpError, cleanText, json, optBool, optInt, randomToken, readJson, sha256 } from "./util";

export const USER_TEXT_MAX = 2000;

function roomOf(s: string): number {
  const n = Number(s);
  if (!Number.isInteger(n) || n < 0 || n > 3) throw new HttpError(404, "not_found");
  return n;
}

async function readPrompt(req: Request) {
  const body = await readJson(req);
  return {
    name: cleanText(body.name, "name", 80).trim(),
    text: cleanText(body.text, "text", USER_TEXT_MAX).trim(),
  };
}

/**
 * Deletes every message of one room (0 = Together). messages.id is AUTOINCREMENT,
 * so ids are never reused and an agent's `after` cursor stays valid. There are no
 * foreign keys; the Together read rows that point at the messages go first.
 */
async function clearRoom(env: Env, room: number) {
  const name = room === 0 ? "Together" : `Chat ${room}`;
  await env.DB.batch([
    env.DB.prepare("DELETE FROM together_unread WHERE message_id IN (SELECT id FROM messages WHERE room = ?1)").bind(room),
    env.DB.prepare("DELETE FROM together_reads WHERE message_id IN (SELECT id FROM messages WHERE room = ?1)").bind(room),
    env.DB.prepare("DELETE FROM messages WHERE room = ?1").bind(room),
  ]);
  await addActivity(env, "Other", "Chat cleared", `Every message of ${name} was deleted from the server.`);
  return json({ ok: true });
}

export async function handleHuman(req: Request, env: Env, path: string, url: URL): Promise<Response> {
  await requireSession(req, env);

  if (path === "/api/activity" && req.method === "GET") return listActivity(env, url);
  if (path === "/api/activity" && req.method === "DELETE") return clearActivity(env);

  // Parity with the Android settings: the owner can read the agent guide.
  if (path === "/api/guide" && req.method === "GET") return json({ guide: GUIDE });

  if (path === "/api/guard" && req.method === "GET") return json(await guardState(env));
  if (path === "/api/guard/unlock" && req.method === "POST") {
    await endLock(env);
    return json({ ok: true, ...(await guardState(env)) });
  }

  // Parity with the Android settings: clear one chat's messages on the server.
  const clearMatch = /^\/api\/rooms\/(\d)\/clear$/.exec(path);
  if (clearMatch && req.method === "POST") return clearRoom(env, Number(clearMatch[1]));

  if (path === "/api/overview" && req.method === "GET") {
    // One index seek per room (a GROUP BY would scan every message).
    const [r0, r1, r2, r3, status, tokens] = await env.DB.batch<Record<string, unknown>>([
      ...[0, 1, 2, 3].map((room) => env.DB.prepare("SELECT ?1 AS room, MAX(id) AS last_id FROM messages WHERE room = ?1").bind(room)),
      env.DB.prepare("SELECT chat, state, message, tasks, updated_ms, seen_ms FROM agent_status ORDER BY chat"),
      env.DB.prepare("SELECT chat, created_ms FROM agent_tokens"),
    ]);
    const lastBy = new Map([r0, r1, r2, r3].flatMap((x) => x.results).map((r) => [r.room as number, r.last_id as number]));
    const tokenBy = new Map(tokens.results.map((r) => [r.chat as number, r.created_ms as number]));
    return json({
      now: Date.now(),
      rooms: [0, 1, 2, 3].map((room) => ({ room, last_id: lastBy.get(room) ?? 0 })),
      agents: status.results.map((s) => ({
        chat: s.chat,
        state: s.state,
        message: s.message,
        tasks: JSON.parse(s.tasks as string),
        updated_ms: s.updated_ms,
        seen_ms: s.seen_ms,
        token_created_ms: tokenBy.get(s.chat as number) ?? null,
      })),
    });
  }

  let m = /^\/api\/rooms\/(\d)\/messages$/.exec(path);
  if (m) {
    const room = roomOf(m[1]);
    if (req.method === "GET") {
      const after = optInt(url.searchParams.get("after"), "after");
      const before = optInt(url.searchParams.get("before"), "before", 1);
      const limit = optInt(url.searchParams.get("limit"), "limit", 1, 100) ?? 50;
      const editedAfter = optInt(url.searchParams.get("edited_since"), "edited_since");
      const page = await history(env, room, after, before, limit);
      const edited = editedAfter !== null ? await editedSince(env, room, editedAfter) : [];
      return json({ ...page, edited, now: Date.now() });
    }
    if (req.method === "POST") {
      const body = await readJson(req);
      const text = cleanText(body.text, "text", USER_TEXT_MAX).trim();
      const reply_to = optInt(body.reply_to, "reply_to", 1);
      const urgent = optBool(body.urgent, "urgent") ?? false;
      await checkReplyTo(env, room, reply_to);
      const msg = await insertMessage(env, { room, sender: "user", agent: null, text, choices: null, reply_to, urgent });
      return json({ ok: true, message: msg });
    }
    throw new HttpError(405, "method_not_allowed");
  }

  m = /^\/api\/rooms\/(\d)\/search$/.exec(path);
  if (m && req.method === "GET") {
    const room = roomOf(m[1]);
    const query = cleanText(url.searchParams.get("q"), "q", 80).trim();
    const limit = optInt(url.searchParams.get("limit"), "limit", 1, 100) ?? 50;
    const before = optInt(url.searchParams.get("before"), "before", 1);
    return json(await searchMessages(env, room, query, limit, before));
  }

  m = /^\/api\/rooms\/(\d)\/messages\/(\d+)$/.exec(path);
  if (m && req.method === "PATCH") {
    const room = roomOf(m[1]);
    const id = Number(m[2]);
    const body = await readJson(req);
    const text = cleanText(body.text, "text", USER_TEXT_MAX).trim();
    const existing = await getMessage(env, id);
    if (!existing || existing.room !== room) throw new HttpError(404, "not_found");
    if (existing.sender !== "user") throw new HttpError(403, "not_yours");
    const now = Date.now();
    const stmts = [
      env.DB.prepare(
        `UPDATE messages SET text = ?1, edited_ms = ?2,
           read_before_edit = CASE WHEN ack_ms IS NOT NULL THEN 1 ELSE read_before_edit END,
           ack_ms = NULL WHERE id = ?3`,
      ).bind(text, now, id),
    ];
    if (room === 0) {
      stmts.push(env.DB.prepare("DELETE FROM together_reads WHERE message_id = ?1").bind(id));
      for (const a of [1, 2, 3]) {
        stmts.push(env.DB.prepare("INSERT OR IGNORE INTO together_unread (agent, message_id) VALUES (?1, ?2)").bind(a, id));
      }
    }
    await env.DB.batch(stmts);
    return json({ ok: true, message: toJson((await getMessage(env, id))!) });
  }

  if (path === "/api/prompts" && req.method === "GET") {
    const prompts = (await env.DB.prepare(
      "SELECT id, name, text, created_ms, updated_ms FROM saved_prompts ORDER BY name, id",
    ).all()).results;
    return json({ prompts });
  }

  if (path === "/api/prompts" && req.method === "POST") {
    const { name, text } = await readPrompt(req);
    const now = Date.now();
    const prompt = await env.DB.prepare(
      `INSERT INTO saved_prompts (name, text, created_ms, updated_ms)
       VALUES (?1, ?2, ?3, ?3)
       RETURNING id, name, text, created_ms, updated_ms`,
    )
      .bind(name, text, now)
      .first<Record<string, unknown>>();
    return json({ ok: true, prompt });
  }

  m = /^\/api\/prompts\/(\d+)$/.exec(path);
  if (m && req.method === "PATCH") {
    const id = Number(m[1]);
    const { name, text } = await readPrompt(req);
    const prompt = await env.DB.prepare(
      `UPDATE saved_prompts SET name = ?1, text = ?2, updated_ms = ?3
       WHERE id = ?4
       RETURNING id, name, text, created_ms, updated_ms`,
    )
      .bind(name, text, Date.now(), id)
      .first<Record<string, unknown>>();
    if (!prompt) throw new HttpError(404, "not_found");
    return json({ ok: true, prompt });
  }

  if (m && req.method === "DELETE") {
    const r = await env.DB.prepare("DELETE FROM saved_prompts WHERE id = ?1").bind(Number(m[1])).run();
    if (!r.meta.changes) throw new HttpError(404, "not_found");
    return json({ ok: true });
  }

  if (path === "/api/passkeys" && req.method === "GET") {
    const rows = (await env.DB.prepare("SELECT id, name, created_ms FROM credentials ORDER BY created_ms").all()).results;
    return json({ passkeys: rows });
  }

  m = /^\/api\/passkeys\/([A-Za-z0-9_-]{1,1400})$/.exec(path);
  if (m && req.method === "DELETE") {
    // Only delete when another passkey remains, in one statement so two requests cannot remove the last two.
    const r = await env.DB.prepare(
      "DELETE FROM credentials WHERE id = ?1 AND (SELECT COUNT(*) FROM credentials) > 1",
    )
      .bind(m[1])
      .run();
    if (!r.meta.changes) {
      const exists = await env.DB.prepare("SELECT 1 FROM credentials WHERE id = ?1").bind(m[1]).first();
      throw exists ? new HttpError(409, "last_passkey") : new HttpError(404, "not_found");
    }
    await addActivity(env, "Security", "Passkey removed", "A device passkey was removed.");
    return json({ ok: true });
  }

  m = /^\/api\/rooms\/([123])\/token$/.exec(path);
  if (m && req.method === "POST") {
    const chat = Number(m[1]);
    const token = randomToken(32);
    await env.DB.prepare(
      `INSERT INTO agent_tokens (chat, token_hash, created_ms) VALUES (?1, ?2, ?3)
       ON CONFLICT(chat) DO UPDATE SET token_hash = excluded.token_hash, created_ms = excluded.created_ms`,
    )
      .bind(chat, await sha256(token), Date.now())
      .run();
    await addActivity(env, "Security", "Agent token created", `Chat ${chat} token is active. Any previous token stopped working.`);
    // Shown once. The server keeps only its hash.
    return json({ ok: true, chat, token, base_url: env.ORIGIN + "/api/agent" });
  }

  m = /^\/api\/rooms\/([123])\/token$/.exec(path);
  if (m && req.method === "DELETE") {
    const chat = Number(m[1]);
    await env.DB.prepare("DELETE FROM agent_tokens WHERE chat = ?1").bind(chat).run();
    await addActivity(env, "Security", "Agent token turned off", `Chat ${chat} token was revoked.`);
    return json({ ok: true });
  }

  throw new HttpError(404, "not_found");
}
