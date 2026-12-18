import { env, SELF } from "cloudflare:test";
import { beforeEach, describe, expect, it } from "vitest";
import { agent, human, makeSession, newIp, ORIGIN, tokensFor } from "./helpers";

type J = Record<string, any>;
const body = async (r: Response) => (await r.json()) as J;

let s: { cookie: string; csrf: string };
let t: Record<number, string>;
let ip: string;

beforeEach(async () => {
  s = await makeSession();
  t = await tokensFor(s);
  ip = newIp();
});

describe("human session", () => {
  it("rejects requests without a session", async () => {
    const r = await SELF.fetch(ORIGIN + "/api/overview");
    expect(r.status).toBe(401);
  });

  it("rejects an expired session", async () => {
    const old = await makeSession(-1000);
    const r = await human(old, "GET", "/api/overview");
    expect(r.status).toBe(401);
  });

  it("rejects writes without the CSRF token", async () => {
    const r = await human({ cookie: s.cookie, csrf: "wrong" }, "POST", "/api/rooms/1/messages", { text: "hi" });
    expect(r.status).toBe(403);
    expect((await body(r)).error).toBe("csrf");
  });

  it("rejects writes from another origin", async () => {
    const r = await human(s, "POST", "/api/rooms/1/messages", { text: "hi" }, { origin: "https://evil.example" });
    expect(r.status).toBe(403);
    expect((await body(r)).error).toBe("bad_origin");
  });

  it("reports setup state without a session", async () => {
    const r = await SELF.fetch(ORIGIN + "/api/session");
    expect(await body(r)).toMatchObject({ authenticated: false, setup_needed: true });
  });

  it("refuses the first passkey with a wrong setup code", async () => {
    const r = await SELF.fetch(ORIGIN + "/api/auth/register/options", {
      method: "POST",
      headers: { origin: ORIGIN, "content-type": "application/json", "cf-connecting-ip": ip },
      body: JSON.stringify({ setup_code: "nope" }),
    });
    expect(r.status).toBe(403);
  });

  it("gives registration options for the right setup code", async () => {
    const r = await SELF.fetch(ORIGIN + "/api/auth/register/options", {
      method: "POST",
      headers: { origin: ORIGIN, "content-type": "application/json", "cf-connecting-ip": ip },
      body: JSON.stringify({ setup_code: "test-setup-code-123456" }),
    });
    expect(r.status).toBe(200);
    const o = await body(r);
    expect(o.authenticatorSelection.userVerification).toBe("required");
    expect(r.headers.get("set-cookie")).toMatch(/HttpOnly; SameSite=Strict/);
  });

  it("validates message length", async () => {
    expect((await human(s, "POST", "/api/rooms/1/messages", { text: "x".repeat(2001) })).status).toBe(400);
    expect((await human(s, "POST", "/api/rooms/1/messages", { text: "   " })).status).toBe(400);
    expect((await human(s, "POST", "/api/rooms/9/messages", { text: "hi" })).status).toBe(404);
  });

  it("lets the owner edit only their own messages, and the edit is unread again", async () => {
    const m = (await body(await human(s, "POST", "/api/rooms/1/messages", { text: "first" }))).message;
    await agent(t[1], "POST", "/chat/ack", { ids: [m.id] }, ip);
    const e = await body(await human(s, "PATCH", `/api/rooms/1/messages/${m.id}`, { text: "second" }));
    expect(e.message).toMatchObject({ text: "second", read_before_edit: true });
    const u = await body(await agent(t[1], "GET", "/chat/unread", undefined, ip));
    expect(u.messages.map((x: J) => x.id)).toContain(m.id);

    const reply = await body(await agent(t[1], "POST", "/chat/reply", { text: "agent says" }, ip));
    const r = await human(s, "PATCH", `/api/rooms/1/messages/${reply.id}`, { text: "hijack" });
    expect(r.status).toBe(403);
  });
});

describe("agent tokens", () => {
  it("each token reaches only its own chat", async () => {
    await human(s, "POST", "/api/rooms/1/messages", { text: "secret for one" });
    await human(s, "POST", "/api/rooms/2/messages", { text: "secret for two" });
    const u2 = await body(await agent(t[2], "GET", "/chat/unread", undefined, ip));
    expect(u2.messages.map((m: J) => m.text)).toEqual(["secret for two"]);
    const h2 = await body(await agent(t[2], "GET", "/chat/history?after=0", undefined, ip));
    expect(h2.messages.every((m: J) => m.text !== "secret for one")).toBe(true);
    expect((await body(await agent(t[3], "GET", "/health", undefined, ip))).chat).toBe(3);
  });

  it("cannot acknowledge or quote another chat's messages", async () => {
    const m = (await body(await human(s, "POST", "/api/rooms/1/messages", { text: "one" }))).message;
    const ack = await body(await agent(t[2], "POST", "/chat/ack", { ids: [m.id] }, ip));
    expect(ack.acknowledged).toBe(0);
    const r = await agent(t[2], "POST", "/chat/reply", { text: "x", reply_to: m.id }, ip);
    expect(r.status).toBe(400);
    expect((await body(r)).error).toBe("unknown_reply_to");
  });

  it("a rotated token stops working", async () => {
    const old = t[1];
    await human(s, "POST", "/api/rooms/1/token");
    expect((await agent(old, "GET", "/health", undefined, ip)).status).toBe(401);
  });

  it("locks an address after five wrong tokens, the right token included", async () => {
    for (let i = 0; i < 5; i++) {
      expect((await agent("wrong-token-wrong-token-" + i, "GET", "/health", undefined, ip)).status).toBe(401);
    }
    const r = await agent(t[1], "GET", "/health", undefined, ip);
    expect(r.status).toBe(429);
    const b = await body(r);
    expect(b.error).toBe("locked");
    expect(b.retry_after_s).toBeGreaterThan(500);
    expect(r.headers.get("retry-after")).toBeTruthy();
    // Another address is not affected.
    expect((await agent(t[1], "GET", "/health", undefined, newIp())).status).toBe(200);
  });

  it("validates reply limits", async () => {
    expect((await agent(t[1], "POST", "/chat/reply", { text: "x".repeat(2001) }, ip)).status).toBe(400);
    expect((await agent(t[1], "POST", "/chat/reply", { text: "q", choices: ["a", "b", "c", "d", "e"] }, ip)).status).toBe(400);
    expect((await agent(t[1], "POST", "/chat/reply", { text: "q", choices: ["x".repeat(41)] }, ip)).status).toBe(400);
    const ok = await body(await agent(t[1], "POST", "/chat/reply", { text: "q", choices: ["Yes", "Not yet"] }, ip));
    expect(ok.message.choices).toEqual(["Yes", "Not yet"]);
    const tasks = Array.from({ length: 13 }, (_, i) => ({ text: "t" + i, state: "pending" }));
    expect((await agent(t[1], "POST", "/agent/status", { state: "working", tasks }, ip)).status).toBe(400);
    expect((await agent(t[1], "POST", "/agent/status", { state: "working", message: "Testing", tasks: tasks.slice(0, 12) }, ip)).status).toBe(200);
    expect((await agent(t[1], "POST", "/chat/image", {}, ip)).status).toBe(501);
  });

  it("listen returns at once when there is something, and times out when there is not", async () => {
    await human(s, "POST", "/api/rooms/3/messages", { text: "hello" });
    const now = Date.now();
    const got = await body(await agent(t[3], "POST", "/chat/listen", { after: 0, timeout_ms: 20000 }, ip));
    expect(got.messages.length).toBe(1);
    expect(Date.now() - now).toBeLessThan(1500);

    const last = got.messages[0].id;
    const t0 = Date.now();
    const empty = await body(await agent(t[3], "POST", "/chat/listen", { after: last, timeout_ms: 2500 }, ip));
    expect(empty).toMatchObject({ messages: [], timed_out: true });
    expect(Date.now() - t0).toBeLessThan(5000);
  });
});

describe("Together", () => {
  it("reaches every agent except the author, and ack is per agent", async () => {
    const u = (await body(await human(s, "POST", "/api/rooms/0/messages", { text: "hi all" }))).message;
    await agent(t[1], "POST", "/together/say", { text: "agent one here" }, ip);
    const un1 = await body(await agent(t[1], "GET", "/together/unread", undefined, ip));
    const un2 = await body(await agent(t[2], "GET", "/together/unread", undefined, ip));
    expect(un1.messages.map((m: J) => m.text)).toEqual(["hi all"]);
    expect(un2.messages.map((m: J) => m.text)).toEqual(["hi all", "agent one here"]);
    expect(un2.messages[1].agent).toBe(1);

    await agent(t[2], "POST", "/together/ack", { ids: [u.id] }, ip);
    const after2 = await body(await agent(t[2], "GET", "/together/unread", undefined, ip));
    const after3 = await body(await agent(t[3], "GET", "/together/unread", undefined, ip));
    expect(after2.messages.length).toBe(1);
    expect(after3.messages.length).toBe(2);

    // Together messages never show up in private chats.
    const p = await body(await agent(t[2], "GET", "/chat/unread", undefined, ip));
    expect(p.messages.some((m: J) => m.text === "hi all" || m.text === "agent one here")).toBe(false);
  });
});

describe("D1 bound", () => {
  it("history pages are capped at 100", async () => {
    const stmts = Array.from({ length: 120 }, (_, i) =>
      env.DB.prepare("INSERT INTO messages (room, sender, text, created_ms) VALUES (2, 'user', ?1, ?2)").bind("m" + i, Date.now()),
    );
    await env.DB.batch(stmts);
    const r = await body(await human(s, "GET", "/api/rooms/2/messages?limit=100"));
    expect(r.messages.length).toBe(100);
    expect(r.has_more).toBe(true);
    expect((await human(s, "GET", "/api/rooms/2/messages?limit=500")).status).toBe(400);
  });
});

describe("rows read stay small on the polling path", () => {
  it("overview and edited_since do not scan the table", async () => {
    const stmts = Array.from({ length: 500 }, (_, i) =>
      env.DB.prepare("INSERT INTO messages (room, sender, text, created_ms) VALUES (?1, 'user', 'x', ?2)").bind(i % 4, Date.now()),
    );
    await env.DB.batch(stmts);
    const last = await env.DB.prepare("SELECT ?1 AS room, MAX(id) AS last_id FROM messages WHERE room = ?1").bind(1).run();
    expect(last.meta.rows_read).toBeLessThan(5);
    const ed = await env.DB.prepare(
      "SELECT m.id FROM messages m WHERE m.room = ?1 AND m.edited_ms IS NOT NULL AND m.edited_ms > ?2 ORDER BY m.edited_ms DESC LIMIT 50",
    )
      .bind(1, Date.now() - 1000)
      .run();
    expect(ed.meta.rows_read).toBeLessThan(5);
    const page = await env.DB.prepare("SELECT id FROM messages WHERE room = ?1 AND id > ?2 ORDER BY id LIMIT 101").bind(1, 1e9).run();
    expect(page.meta.rows_read).toBeLessThan(5);
    expect((await human(s, "GET", "/api/overview")).status).toBe(200);
  });
});

describe("D1 bound parameters", () => {
  it("accepts 90 ids per ack and refuses more (D1 allows 100 bound parameters)", async () => {
    const ids = Array.from({ length: 90 }, (_, i) => i + 1);
    expect((await agent(t[1], "POST", "/chat/ack", { ids }, ip)).status).toBe(200);
    expect((await agent(t[1], "POST", "/together/ack", { ids }, ip)).status).toBe(200);
    expect((await agent(t[1], "POST", "/chat/ack", { ids: [...ids, 91] }, ip)).status).toBe(400);
  });
});

describe("passkeys and sessions settings", () => {
  async function addCred(id: string) {
    await env.DB.prepare("INSERT INTO credentials (id, public_key, counter, transports, name, created_ms) VALUES (?1, 'pk', 0, '[]', ?2, ?3)")
      .bind(id, "Device " + id, Date.now())
      .run();
  }

  it("lists passkeys and refuses to remove the last one", async () => {
    await env.DB.prepare("DELETE FROM credentials").run();
    await addCred("aaa");
    await addCred("bbb");
    const list = await body(await human(s, "GET", "/api/passkeys"));
    expect(list.passkeys.map((p: J) => p.name)).toEqual(["Device aaa", "Device bbb"]);
    expect(list.passkeys[0]).not.toHaveProperty("public_key");
    expect((await human(s, "DELETE", "/api/passkeys/aaa")).status).toBe(200);
    const last = await human(s, "DELETE", "/api/passkeys/bbb");
    expect(last.status).toBe(409);
    expect((await body(last)).error).toBe("last_passkey");
    expect((await human(s, "DELETE", "/api/passkeys/zzz")).status).toBe(404);
  });

  it("adding a passkey once one exists needs a session, not the setup code", async () => {
    await env.DB.prepare("DELETE FROM credentials").run();
    await addCred("ccc");
    const anon = await SELF.fetch(ORIGIN + "/api/auth/register/options", {
      method: "POST",
      headers: { origin: ORIGIN, "content-type": "application/json", "cf-connecting-ip": ip },
      body: JSON.stringify({ setup_code: "test-setup-code-123456" }),
    });
    expect(anon.status).toBe(401);
    expect((await human(s, "POST", "/api/auth/register/options", {})).status).toBe(200);
    const st = await body(await SELF.fetch(ORIGIN + "/api/session"));
    expect(st).toMatchObject({ setup_needed: false, recovery: false });
  });

  it("sign out everywhere ends every session", async () => {
    const other = await makeSession();
    expect((await human(s, "POST", "/api/auth/logout-all")).status).toBe(200);
    expect((await human(other, "GET", "/api/overview")).status).toBe(401);
    expect((await human(s, "GET", "/api/overview")).status).toBe(401);
  });
});

describe("core chat parity", () => {
  beforeEach(async () => {
    // Earlier D1 load tests intentionally leave more than one unread page behind.
    // Start each parity test caught up so its new message cannot fall beyond LIMIT 100.
    await env.DB.batch([
      env.DB.prepare("UPDATE messages SET ack_ms = ?1 WHERE room IN (0, 1) AND sender = 'user' AND ack_ms IS NULL").bind(Date.now()),
      env.DB.prepare("DELETE FROM together_unread WHERE agent = 1"),
    ]);
  });

  it("carries urgent flags and compatible message metadata", async () => {
    const created = await body(await human(s, "POST", "/api/rooms/1/messages", { text: "urgent parity", urgent: true }));
    expect(created.message).toMatchObject({ text: "urgent parity", urgent: true, from: "user", acknowledged: false });
    expect(created.message.time_ms).toBe(created.message.created_ms);
    const unread = await body(await agent(t[1], "GET", "/chat/unread", undefined, ip));
    expect(unread.messages.find((m: J) => m.id === created.message.id).urgent).toBe(true);
    expect((await human(s, "POST", "/api/rooms/1/messages", { text: "bad flag", urgent: "yes" })).status).toBe(400);
    const normal = await body(await human(s, "POST", "/api/rooms/1/messages", { text: "normal parity" }));
    expect(normal.message.urgent).toBe(false);
    const trimmed = await body(await human(s, "POST", "/api/rooms/1/messages", { text: "  trimmed parity\n" }));
    expect(trimmed.message.text).toBe("trimmed parity");
  });

  it("searches case-insensitively within only the requested room, newest first", async () => {
    await human(s, "POST", "/api/rooms/1/messages", { text: "Needle-Parity first" });
    await human(s, "POST", "/api/rooms/2/messages", { text: "needle-parity other room" });
    await human(s, "POST", "/api/rooms/1/messages", { text: "second NEEDLE-PARITY match" });
    const r = await body(await human(s, "GET", "/api/rooms/1/search?q=needle-parity"));
    expect(r.messages.map((m: J) => m.text)).toEqual(["second NEEDLE-PARITY match", "Needle-Parity first"]);
    expect(r.messages.every((m: J) => !m.text.includes("other room"))).toBe(true);
    const firstPage = await body(await human(s, "GET", "/api/rooms/1/search?q=needle-parity&limit=1"));
    expect(firstPage.messages[0].text).toBe("second NEEDLE-PARITY match");
    expect(firstPage.has_more).toBe(true);
    const olderPage = await body(await human(s, "GET", `/api/rooms/1/search?q=needle-parity&limit=1&before=${firstPage.messages[0].id}`));
    expect(olderPage.messages[0].text).toBe("Needle-Parity first");
    expect(olderPage.has_more).toBe(false);
    expect((await human(s, "GET", "/api/rooms/1/search")).status).toBe(400);
    expect((await human(s, "GET", "/api/rooms/1/search?q=x&limit=500")).status).toBe(400);
  });

  it("creates, lists, edits and deletes saved prompts, including duplicate names", async () => {
    await env.DB.prepare("DELETE FROM saved_prompts").run();
    expect((await human(s, "POST", "/api/prompts", { name: "", text: "x" })).status).toBe(400);
    const created = await body(await human(s, "POST", "/api/prompts", { name: "  Greeting  ", text: "  Hello from a prompt  " }));
    expect(created.prompt).toMatchObject({ name: "Greeting", text: "Hello from a prompt" });
    const duplicate = await body(await human(s, "POST", "/api/prompts", { name: "greeting", text: "Duplicate names are allowed" }));
    expect(duplicate.prompt.name).toBe("greeting");
    const list = await body(await human(s, "GET", "/api/prompts"));
    expect(list.prompts).toHaveLength(2);
    const updated = await body(await human(s, "PATCH", `/api/prompts/${created.prompt.id}`, { name: "Welcome", text: "Updated text" }));
    expect(updated.prompt).toMatchObject({ name: "Welcome", text: "Updated text" });
    expect((await human(s, "DELETE", `/api/prompts/${created.prompt.id}`)).status).toBe(200);
    expect((await human(s, "DELETE", `/api/prompts/${created.prompt.id}`)).status).toBe(404);
  });

  it("uses the Android 2000-character prompt limit", async () => {
    expect((await human(s, "POST", "/api/prompts", { name: "Long", text: "x".repeat(2001) })).status).toBe(400);
    const ok = await human(s, "POST", "/api/prompts", { name: "Long", text: "x".repeat(2000) });
    expect(ok.status).toBe(200);
  });

  it("tracks Together reads per agent and makes an edited message unread again", async () => {
    const userMessage = (await body(await human(s, "POST", "/api/rooms/0/messages", { text: "read receipt parity" }))).message;
    const agentMessage = (await body(await agent(t[1], "POST", "/together/say", { text: "agent receipt parity" }, ip))).message;
    await agent(t[1], "POST", "/together/ack", { ids: [userMessage.id] }, ip);
    await agent(t[2], "POST", "/together/ack", { ids: [userMessage.id] }, ip);
    // Authors do not mark their own messages as read.
    await agent(t[1], "POST", "/together/ack", { ids: [agentMessage.id] }, ip);

    const page = await body(await human(s, "GET", "/api/rooms/0/messages?limit=100"));
    const read = page.messages.find((m: J) => m.id === userMessage.id);
    expect(read.read_by).toEqual([1, 2]);
    expect(read.acknowledged).toBe(true);
    expect(read.ack_ms).toBeTypeOf("number");
    const own = page.messages.find((m: J) => m.id === agentMessage.id);
    expect(own.read_by).toBeUndefined();

    const edited = await body(await human(s, "PATCH", `/api/rooms/0/messages/${userMessage.id}`, { text: "edited receipt parity" }));
    expect(edited.message.acknowledged).toBe(false);
    expect(edited.message.read_by).toBeUndefined();
    expect(edited.message.read_before_edit).toBe(true);
    const unread = await body(await agent(t[1], "GET", "/together/unread", undefined, ip));
    expect(unread.messages.some((m: J) => m.id === userMessage.id)).toBe(true);
  });

  it("keeps Activity owner-only, filterable, bounded and clearable", async () => {
    await env.DB.prepare("DELETE FROM activity_log").run();
    await human(s, "POST", "/api/rooms/1/token");
    const list = await body(await human(s, "GET", "/api/activity?kind=Security&q=Chat%201"));
    expect(list.entries[0]).toMatchObject({ kind: "Security", title: "Agent token created" });
    expect(list.entries[0].detail).toContain("Chat 1");
    expect((await body(await human(s, "GET", "/api/activity?kind=Files"))).entries).toEqual([]);
    expect((await human(s, "GET", "/api/activity?kind=Unknown")).status).toBe(400);
    expect((await agent(t[2], "GET", "/activity", undefined, ip)).status).toBe(404);
    expect((await agent(t[2], "DELETE", "/activity", {}, ip)).status).toBe(404);

    const refusedIp = newIp();
    await agent("wrong-token-wrong-token-activity", "GET", "/health", undefined, refusedIp);
    const security = await body(await human(s, "GET", "/api/activity?q=Refused"));
    expect(JSON.stringify(security)).not.toContain(refusedIp);
    expect(JSON.stringify(security)).not.toContain("wrong-token-wrong-token-activity");

    await env.DB.prepare("DELETE FROM activity_log").run();
    const stmts = Array.from({ length: 205 }, (_, i) =>
      env.DB.prepare("INSERT INTO activity_log (created_ms, kind, title, detail) VALUES (?1, 'Other', ?2, '')")
        .bind(Date.now(), "entry-" + i),
    );
    await env.DB.batch(stmts);
    await human(s, "POST", "/api/rooms/1/token");
    const bounded = await body(await human(s, "GET", "/api/activity?limit=200"));
    expect(bounded.entries).toHaveLength(200);
    expect(bounded.entries[0].title).toBe("Agent token created");
    expect((await human(s, "DELETE", "/api/activity")).status).toBe(200);
    expect((await body(await human(s, "GET", "/api/activity"))).entries).toEqual([]);
  });

  it("listens to private chat and Together together, and Together alone", async () => {
    const privateBefore = await body(await agent(t[1], "GET", "/chat/unread", undefined, ip));
    if (privateBefore.messages.length) {
      await agent(t[1], "POST", "/chat/ack", { ids: privateBefore.messages.map((m: J) => m.id) }, ip);
    }
    const togetherBefore = await body(await agent(t[1], "GET", "/together/unread", undefined, ip));
    if (togetherBefore.messages.length) {
      await agent(t[1], "POST", "/together/ack", { ids: togetherBefore.messages.map((m: J) => m.id) }, ip);
    }

    const privateMessage = (await body(await human(s, "POST", "/api/rooms/1/messages", { text: "private listen parity" }))).message;
    const togetherMessage = (await body(await human(s, "POST", "/api/rooms/0/messages", { text: "together listen parity" }))).message;
    const got = await body(await agent(t[1], "POST", "/chat/listen", {
      after: 0,
      together: true,
      together_after: 0,
      timeout_ms: 20000,
    }, ip));
    expect(got.messages.some((m: J) => m.id === privateMessage.id)).toBe(true);
    expect(got.together.some((m: J) => m.id === togetherMessage.id)).toBe(true);
    expect(got.turns_left).toBeTypeOf("number");
    expect(got.pending).toBeTypeOf("number");

    await agent(t[1], "POST", "/chat/ack", { ids: [privateMessage.id] }, ip);
    await agent(t[1], "POST", "/together/ack", { ids: [togetherMessage.id] }, ip);
    const empty = await body(await agent(t[1], "POST", "/chat/listen", {
      after: privateMessage.id,
      together: true,
      together_after: togetherMessage.id,
      timeout_ms: 2500,
    }, ip));
    expect(empty).toMatchObject({ messages: [], together: [], timed_out: true });

    const aloneMessage = (await body(await human(s, "POST", "/api/rooms/0/messages", { text: "Together alone parity" }))).message;
    const alone = await body(await agent(t[1], "POST", "/together/listen", { after: togetherMessage.id, timeout_ms: 20000 }, ip));
    expect(alone.messages.some((m: J) => m.id === aloneMessage.id)).toBe(true);
    expect(alone.you).toBe(1);
    const paused = await body(await agent(t[1], "POST", "/agent/status", { state: "paused", message: "Paused parity" }, ip));
    expect(paused).toMatchObject({ state: "paused", message: "Paused parity", tasks: [] });
  });

  it("enforces four Together replies per agent and resets after an owner message", async () => {
    await human(s, "POST", "/api/rooms/0/messages", { text: "turn question" });
    for (let i = 0; i < 4; i++) {
      const r = await body(await agent(t[1], "POST", "/together/say", { text: "answer " + i }, ip));
      expect(r.turns_left).toBe(3 - i);
    }
    const blocked = await agent(t[1], "POST", "/together/say", { text: "one too many" }, ip);
    expect(blocked.status).toBe(400);
    const blockedBody = await body(blocked);
    expect(blockedBody.error).toBe("turn_limit");
    expect(blockedBody.turns_left).toBe(0);

    // Another agent and private replies are not blocked by Agent 1's limit.
    expect((await agent(t[2], "POST", "/together/say", { text: "agent two can write" }, ip)).status).toBe(200);
    expect((await agent(t[1], "POST", "/chat/reply", { text: "private still works" }, ip)).status).toBe(200);

    await human(s, "POST", "/api/rooms/0/messages", { text: "next owner question" });
    const reset = await body(await agent(t[1], "POST", "/together/say", { text: "reset answer" }, ip));
    expect(reset.turns_left).toBe(3);
    const unread = await body(await agent(t[1], "GET", "/together/unread", undefined, ip));
    expect(unread.turns_left).toBe(3);
  });
});
