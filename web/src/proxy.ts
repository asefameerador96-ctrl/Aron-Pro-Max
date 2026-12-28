// Optimistic route gate (Next.js 16 "proxy"). Pages and route handlers re-check the same policy (accessFor), so this is
// defence in depth and the place where the status codes come from: no session -> /login (pages) or 401 (BFF);
// wrong role -> a real HTTP 403 with a small localised page (a rewrite cannot set the status, and a redirect would hide the refusal).
import { NextResponse, type NextRequest } from "next/server";
import type { Problem } from "@/contract/types";
import { publicUrl } from "@/lib/api/origin";
import { RT_COOKIE, SESSION_COOKIE, SESSION_PURPOSE, cookieOptions } from "@/lib/auth/cookies";
import { sessionState, slid } from "@/lib/auth/limits";
import { seal } from "@/lib/auth/seal";
import { clearAuthCookies, needsRefresh, renewSession, setAuthCookies, type AuthCookies } from "@/lib/auth/service";
import { csp, newNonce, securityHeaders } from "@/lib/security-headers";
import { forbiddenPage } from "@/lib/forbidden-page";
import { LOCALE_COOKIE, isLocale, DEFAULT_LOCALE } from "@/lib/i18n/types";
import { entityCanEdit } from "@/components/admin/crud/meta";
import { entityBySlug } from "@/app/admin/_entities/registry";
import { accessFor } from "@/lib/auth/roles";
import { readSession } from "@/lib/auth/session";

function problem(status: 401 | 403): NextResponse {
  const code = status === 401 ? "ERR_UNAUTHENTICATED" : "ERR_FORBIDDEN";
  const body: Problem = { type: `urn:aron:problem:${code.toLowerCase()}`, title: code, status, code, request_id: crypto.randomUUID() };
  return NextResponse.json(body, { status, headers: { "Content-Type": "application/problem+json" } });
}

/**
 * An access token this close to the end of its life is renewed here, in place, before the page renders (D-PORTAL-PARITY-22). It is ahead of the server
 * components' own margin (REFRESH_SKEW_MS), so requireSession() does not have to redirect: a redirect thrown while the dashboard re-reads itself is replayed by
 * the browser's router for ever, because the renewal comes back to the same address, and the page goes blank.
 */
export const PROXY_REFRESH_LEAD_MS = 30_000;

/** Every response of the proxy carries the security headers (AUD-SEC-04); the nonce reaches Next through the request's CSP header. */
export async function proxy(req: NextRequest): Promise<NextResponse> {
  const nonce = newNonce();
  const raw = readSession(req.cookies.get(SESSION_COOKIE)?.value);
  const state = raw ? sessionState(raw) : "ok";
  let session = state === "ok" ? raw : null; // an idle or too-old session is no session
  let renewed: AuthCookies | null = null;
  let ended = false;
  const rt = req.cookies.get(RT_COOKIE)?.value;
  // Pages only: a data call renews by itself (guard.ts), and the refresh route must not be renewed twice.
  if (session && rt && req.method === "GET" && !req.nextUrl.pathname.startsWith("/api/") && needsRefresh(session, Date.now() + PROXY_REFRESH_LEAD_MS)) {
    const r = await renewSession(rt, session);
    if (r.ok) {
      renewed = r.data;
      session = r.data.session;
    } else if (r.status === 401 || r.status === 403) {
      ended = true;
      session = null;
    } // an outage keeps the old token: it still has time left, and the next request tries again
  }
  const res = route(req, session, nonce, renewed);
  // A handler may set a stricter policy of its own (the sandboxed print view): never overwrite one.
  for (const [k, v] of Object.entries(securityHeaders(nonce))) {
    // Middleware headers win over a route handler's, so a pass-through API call keeps the handler's own CSP (the sandboxed print view).
    if (k === "Content-Security-Policy" && req.nextUrl.pathname.startsWith("/api/") && res.headers.has("x-middleware-next")) continue;
    if (!res.headers.has(k)) res.headers.set(k, v);
  }
  if (raw && (state !== "ok" || ended)) clearAuthCookies(res);
  else if (renewed) setAuthCookies(res, renewed);
  else if (raw) {
    const next = slid(raw);
    if (next && !res.headers.get("location")?.includes("/login")) res.cookies.set(SESSION_COOKIE, seal(next, SESSION_PURPOSE, 30 * 86_400), cookieOptions(30 * 86_400, next.rem === true));
  }
  return res;
}

/** The request's Cookie header with some values replaced. */
function withCookies(req: NextRequest, values: Record<string, string>): string {
  const all = new Map(req.cookies.getAll().map((c) => [c.name, c.value]));
  for (const [k, v] of Object.entries(values)) all.set(k, v);
  return [...all].map(([k, v]) => `${k}=${encodeURIComponent(v)}`).join("; ");
}

function route(req: NextRequest, session: ReturnType<typeof readSession>, nonce: string, renewed: AuthCookies | null) {
  const { pathname, search } = req.nextUrl;
  const access = accessFor(session?.user.role, pathname);
  const isApi = pathname.startsWith("/api/");

  // Write pages of an entity (create, edit) need its write roles: a read-only portal role gets a real 403 there too.
  // Match the decoded path: /admin/clusters/%31 is /admin/clusters/1.
  let decoded = pathname;
  try {
    decoded = decodeURIComponent(pathname);
  } catch {
    /* an undecodable path keeps the raw form */
  }
  const writePage = /^\/admin\/([^/]+)\/(new|[0-9]+|[0-9a-f]{8}-[0-9a-f-]{27})(?:\/([^/]+))?\/?$/.exec(decoded);
  const entity = writePage?.[1] ? entityBySlug(writePage[1]) : undefined;
  const actionRoles = writePage?.[3] ? entity?.actions?.find((a) => a.key === writePage[3])?.writeRoles : undefined;
  const noCreate = writePage?.[2] === "new" && entity?.canCreate === false;
  if (access === "ok" && session && entity && (noCreate || !(actionRoles ?? entity.writeRoles).includes(session.user.role))) {
    const l = req.cookies.get(LOCALE_COOKIE)?.value;
    return forbiddenPage(isLocale(l) ? l : DEFAULT_LOCALE);
  }

  // The admin segment streams behind a loading boundary, so a notFound() in the page would answer 200: send an edit URL of an
  // entity that has no edit (route assignments) to a path that does not exist.
  if (access === "ok" && entity && writePage?.[2] !== "new" && !writePage?.[3] && !entityCanEdit(entity)) {
    return NextResponse.rewrite(publicUrl(req, "/__not-found"));
  }

  if (access === "ok") {
    if (pathname === "/login" && session) return NextResponse.redirect(publicUrl(req, "/"));
    // Server components need the requested path (layouts cannot read it) to send an expiring session through the refresh route.
    const headers = new Headers(req.headers);
    headers.set("x-aron-path", pathname + search);
    headers.set("content-security-policy", csp(nonce));
    headers.set("x-nonce", nonce);
    // The page behind this request reads the renewed session, not the one the browser sent.
    if (renewed) headers.set("cookie", withCookies(req, { [SESSION_COOKIE]: seal(renewed.session, SESSION_PURPOSE, 15 * 60), ...(renewed.refreshToken ? { [RT_COOKIE]: renewed.refreshToken } : {}) }));
    return NextResponse.next({ request: { headers } });
  }
  if (access === "unauthenticated") {
    if (isApi) return problem(401);
    return NextResponse.redirect(publicUrl(req, `/login?next=${encodeURIComponent(pathname + search)}`));
  }
  if (isApi) return problem(403);
  const l = req.cookies.get(LOCALE_COOKIE)?.value;
  return forbiddenPage(isLocale(l) ? l : DEFAULT_LOCALE);
}

// The paths the gate must NOT see: build assets, and the public static files a signed-out visitor needs (the sign-in page draws
// the Aron logo and every tab asks for the icons; behind the gate they would be redirected to the login HTML). The icon, logo,
// favicon and robots names are exact and $-anchored, so /icon.png.bak, /brand/x.png or /favicon.ico/ stay behind the gate;
// _next/static and _next/image are plain prefixes, as they always were (build output only). Nothing else opens. The pattern
// must be one literal (Next reads it at build time), so it cannot be built from a list; tests/brand-assets.test.ts holds it to a
// table and to the files that actually sit in public/brand.
export const config = {
  matcher: ["/((?!_next/static|_next/image|robots\\.txt$|favicon\\.ico$|icon\\.png$|apple-icon\\.png$|brand/aron-mark-64\\.png$|brand/aron-mark-128\\.png$|brand/aron-mark-256\\.png$).*)"],
};
