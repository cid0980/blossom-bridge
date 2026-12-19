export interface Env {
  DB: D1Database;
  ASSETS: Fetcher;
  RP_ID: string;
  RP_NAME: string;
  ORIGIN: string;
  SETUP_CODE?: string;
  /** Set to "1" only during passkey recovery (see DEPLOY.md). */
  ALLOW_RECOVERY?: string;
  /** TEST COPY ONLY: simple password sign-in when set. Never set on the deployed worker. */
  LOGIN_PASSWORD?: string;
}

export class HttpError extends Error {
  constructor(
    public status: number,
    public code: string,
    public extra: Record<string, unknown> = {},
    public headers: Record<string, string> = {},
  ) {
    super(code);
  }
}

export function json(data: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      ...headers,
    },
  });
}

export const MAX_BODY = 64 * 1024;

export async function readJson(req: Request, max = MAX_BODY): Promise<Record<string, unknown>> {
  const len = Number(req.headers.get("content-length") || 0);
  if (len > max) throw new HttpError(413, "too_large");
  const text = await req.text();
  if (text.length > max) throw new HttpError(413, "too_large");
  if (!text.trim()) return {};
  let v: unknown;
  try {
    v = JSON.parse(text);
  } catch {
    throw new HttpError(400, "bad_json");
  }
  if (typeof v !== "object" || v === null || Array.isArray(v)) throw new HttpError(400, "bad_json");
  return v as Record<string, unknown>;
}

export function b64url(bytes: Uint8Array): string {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

export function fromB64url(s: string): Uint8Array<ArrayBuffer> {
  const pad = s.replace(/-/g, "+").replace(/_/g, "/") + "===".slice((s.length + 3) % 4);
  const bin = atob(pad);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function randomToken(bytes = 32): string {
  return b64url(crypto.getRandomValues(new Uint8Array(bytes)));
}

export async function sha256(s: string): Promise<string> {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return b64url(new Uint8Array(d));
}

/** Compare two strings without an early exit on the first difference. */
export async function safeEqual(a: string, b: string): Promise<boolean> {
  const [ha, hb] = await Promise.all([sha256(a), sha256(b)]);
  let diff = 0;
  for (let i = 0; i < ha.length; i++) diff |= ha.charCodeAt(i) ^ hb.charCodeAt(i);
  return diff === 0;
}

export function getCookie(req: Request, name: string): string | null {
  const header = req.headers.get("cookie");
  if (!header) return null;
  for (const part of header.split(";")) {
    const i = part.indexOf("=");
    if (i < 0) continue;
    if (part.slice(0, i).trim() === name) return part.slice(i + 1).trim();
  }
  return null;
}

export function clientIp(req: Request): string {
  return req.headers.get("cf-connecting-ip") || "local";
}

// Control characters other than tab and newline are removed.
const CONTROL = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g;

export function cleanText(v: unknown, field: string, max: number, { allowEmpty = false } = {}): string {
  if (typeof v !== "string") throw new HttpError(400, "invalid", { field });
  const s = v.replace(/\r\n?/g, "\n").replace(CONTROL, "");
  if (!allowEmpty && !s.trim()) throw new HttpError(400, "empty", { field });
  if (s.length > max) throw new HttpError(400, "too_long", { field, max });
  return s;
}

export function optInt(v: unknown, field: string, min = 0, max = Number.MAX_SAFE_INTEGER): number | null {
  if (v === undefined || v === null || v === "") return null;
  const n = typeof v === "string" ? Number(v) : v;
  if (typeof n !== "number" || !Number.isInteger(n) || n < min || n > max) {
    throw new HttpError(400, "invalid", { field });
  }
  return n;
}

export function optBool(v: unknown, field: string): boolean | null {
  if (v === undefined || v === null) return null;
  if (typeof v !== "boolean") throw new HttpError(400, "invalid", { field });
  return v;
}

export function idList(v: unknown, max = 90): number[] {
  if (!Array.isArray(v) || v.length === 0 || v.length > max) throw new HttpError(400, "invalid", { field: "ids" });
  for (const x of v) {
    if (typeof x !== "number" || !Number.isInteger(x) || x < 1) throw new HttpError(400, "invalid", { field: "ids" });
  }
  return [...new Set(v as number[])];
}

export function choicesList(v: unknown): string[] | null {
  if (v === undefined || v === null) return null;
  if (!Array.isArray(v) || v.length === 0 || v.length > 4) throw new HttpError(400, "invalid", { field: "choices", max: 4 });
  return v.map((c) => cleanText(c, "choices", 40).trim());
}

export const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
