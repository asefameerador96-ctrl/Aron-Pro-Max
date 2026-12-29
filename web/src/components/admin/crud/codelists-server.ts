// BFF write of a whole code list. Codes are immutable and never deleted (contract): the BFF refuses a list that drops a
// saved code, so a stale browser tab cannot silently remove one.
import { NextResponse, type NextRequest } from "next/server";
import { z } from "zod";
import type { CodeList } from "@/contract/types";
import { codeListByKey } from "@/app/admin/_codelists/registry";
import { apiClient, outcome } from "@/lib/api/client";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { isRealDate, reasonSchema, toFieldErrors } from "./validation";

export const CODELIST_WRITE_ROLES = ["ADMIN", "SUPERADMIN"] as const;

const date = z.string().refine(isRealDate, "invalid"); // 2026-13-45 is not a date
// attrs values are JsonScalar (string up to 2000, number, boolean, null); at most 20 members.
const scalar = z.union([z.string().max(2000), z.number().finite(), z.boolean(), z.null()]);
const Item = z
  .object({
    code: z.string().regex(/^[a-z][a-z0-9_]{1,40}$/),
    label_en: z.string().trim().min(1).max(120),
    label_bn: z.string().trim().max(120).nullable().optional(),
    sort: z.number().int(),
    valid_from: date.optional(),
    valid_to: date.nullable().optional(),
    attrs: z.record(z.string().min(1).max(60), z.union([scalar, z.array(scalar).max(50)])).refine((o) => Object.keys(o).length <= 20 && !Object.prototype.hasOwnProperty.call(o, "__proto__"), "too_big").optional(),
  })
  .strict()
  .refine((i) => !i.valid_from || !i.valid_to || i.valid_to >= i.valid_from, { message: "invalid", path: ["valid_to"] }); // an item that never applies
type AttrValue = string | number | boolean | null | (string | number | boolean | null)[];
const Body = z.object({ items: z.array(Item).min(1).max(100), reason: z.unknown() }).strict();

export async function handleCodeListPut(req: NextRequest, key: string): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  if (!(CODELIST_WRITE_ROLES as readonly string[]).includes(auth.session.user.role)) return problemResponse(403, "ERR_FORBIDDEN");
  const meta = codeListByKey(key);
  if (!meta) return problemResponse(404, "ERR_NOT_FOUND");
  const raw = await req.json().catch(() => null);
  const body = Body.safeParse(raw);
  const reason = reasonSchema.safeParse((raw as { reason?: unknown } | null)?.reason);
  const errors = [...(body.success ? [] : toFieldErrors(body.error, "")), ...(reason.success ? [] : toFieldErrors(reason.error, "/reason"))];
  if (!body.success || !reason.success) return problemResponse(400, "ERR_VALIDATION", { errors });

  const codes = body.data.items.map((i) => i.code);
  if (new Set(codes).size !== codes.length) return problemResponse(400, "ERR_VALIDATION", { errors: [{ pointer: "/items", code: "duplicate" }] });

  const current = await outcome(apiClient(auth.session.at).GET("/v1/admin/code-lists"));
  if (!current.ok) return auth.finish(NextResponse.json(current.problem, { status: current.status, headers: { "Content-Type": "application/problem+json" } }));
  const saved = current.data.lists.find((l) => l.list_key === key)?.items ?? [];
  const missing = saved.filter((s) => !codes.includes(s.code));
  if (missing.length) return problemResponse(400, "ERR_VALIDATION", { errors: missing.map(() => ({ pointer: "/items", code: "code_removed" })) });

  // Attributes: a list with an attribute spec must carry valid values; a list without one never takes attrs from the browser
  // (saved items keep what the server holds, new items have none), so a typo cannot create an attribute nobody reads.
  const spec = meta.attrs ?? [];
  const attrErrors: { pointer: string; code: string }[] = [];
  const items = body.data.items.map((i, n) => {
    const stored = saved.find((x) => x.code === i.code);
    const held = (stored?.attrs ?? {}) as Record<string, AttrValue>;
    if (spec.length === 0) return { ...i, attrs: held };
    // What the editor does not show stays as the server holds it; a member neither side knows is refused.
    const attrs: Record<string, AttrValue> = Object.fromEntries(Object.entries(held).filter(([k]) => !spec.some((a) => a.key === k)));
    for (const a of spec) {
      const v = i.attrs?.[a.key];
      const text = v === undefined || v === null || v === false ? "" : Array.isArray(v) ? v.join(",") : String(v).trim();
      if (text === "") {
        if (!a.optional) attrErrors.push({ pointer: `/items/${n}/attrs/${a.key}`, code: "required" });
        continue;
      }
      if (a.type === "flag" ? text !== "true" : a.options !== undefined && !a.options.includes(text)) attrErrors.push({ pointer: `/items/${n}/attrs/${a.key}`, code: "required" });
      attrs[a.key] = a.type === "flag" ? true : a.type === "list" ? text.split(",").map((x) => x.trim()).filter(Boolean) : text;
    }
    for (const k of Object.keys(i.attrs ?? {})) if (!spec.some((a) => a.key === k) && !(k in held)) attrErrors.push({ pointer: `/items/${n}/attrs/${k}`, code: "unknown_member" });
    return { ...i, attrs };
  });
  if (attrErrors.length) return problemResponse(400, "ERR_VALIDATION", { errors: attrErrors });

  const r = await outcome<CodeList>(apiClient(auth.session.at).PUT("/v1/admin/code-lists/{list_key}", { params: { path: { list_key: meta.key } }, body: { items: items.map((i) => ({ ...i, label_bn: i.label_bn ?? null })), change_reason: reason.data } }));
  if (!r.ok) return auth.finish(NextResponse.json(r.problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } }));
  return auth.finish(NextResponse.json({ list: r.data }));
}
