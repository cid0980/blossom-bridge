import { handleAgent } from "./agent";
import { handleAuth } from "./auth";
import { handleHuman } from "./human";
import { Env, HttpError, json } from "./util";

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    const path = url.pathname;
    if (!path.startsWith("/api/")) return env.ASSETS.fetch(req);
    try {
      if (path.startsWith("/api/agent/")) return await handleAgent(req, env, path.slice("/api/agent".length), url);
      if (path === "/api/session" || path.startsWith("/api/auth/")) return await handleAuth(req, env, path);
      return await handleHuman(req, env, path, url);
    } catch (e) {
      if (e instanceof HttpError) return json({ ok: false, error: e.code, ...e.extra }, e.status, e.headers);
      // Never echo internal details (they could include user data).
      console.error("internal_error", e instanceof Error ? e.name : "unknown");
      return json({ ok: false, error: "internal" }, 500);
    }
  },
} satisfies ExportedHandler<Env>;
