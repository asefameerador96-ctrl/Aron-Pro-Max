// BFF auth service: talks to /v1/auth/* with the contract client and turns results into sealed cookies.
// The browser only ever receives HttpOnly cookies and non-secret JSON (docs/24 s6.5).
import { cookies } from "next/headers";
import type { NextResponse } from "next/server";
import type { LoginResponse, Problem, ScopeSummary, UserSummary } from "@/contract/types";
import { apiClient, outcome, transportProblem, type ApiOutcome } from "@/lib/api/client";
import { DEFAULT_LOCALE, LOCALE_COOKIE, isLocale, type Locale } from "@/lib/i18n/types";
import { MFA_ROLES, hasRole } from "./roles";
import { MFA_COOKIE, MFA_PURPOSE, MFA_TTL_S, PWC_COOKIE, PWC_PURPOSE, PWC_TTL_S, REFRESH_SKEW_MS, RT_COOKIE, SESSION_COOKIE, SESSION_PURPOSE, cookieOptions } from "./cookies";
import { open, seal } from "./seal";
import { readSession, type SessionData } from "./session";

/** Web access tokens live 15 minutes (docs/24 s8.1); used when the response lacks an expiry. */
const FALLBACK_ACCESS_MS = 15 * 60_000;

export async function getSession(): Promise<SessionData | null> {
  const jar = await cookies();
  return readSession(jar.get(SESSION_COOKIE)?.value);
}

export async function getLocale(): Promise<Locale> {
  const jar = await cookies();
  const v = jar.get(LOCALE_COOKIE)?.value;
  return isLocale(v) ? v : DEFAULT_LOCALE;
}

export function needsRefresh(s: SessionData, now = Date.now()): boolean {
  return s.atExp - now < REFRESH_SKEW_MS;
}

/** The refresh token: the API sets it as the `aron_rt` Set-Cookie on the web; a body value is accepted as a fallback. */
export function extractRefreshToken(response: Response, bodyToken: string | null | undefined): string | null {
  for (const line of response.headers.getSetCookie?.() ?? []) {
    const m = /^aron_rt=([^;]+)/.exec(line);
    if (m?.[1]) return m[1];
  }
  return bodyToken ?? null;
}

export interface AuthCookies {
  session: SessionData;
  refreshToken: string | null;
  refreshExpiresAt: string | null;
}

export function sessionFromLogin(body: LoginResponse, rem = false): SessionData | null {
  if (!body.access_token) return null;
  return {
    at: body.access_token,
    atExp: body.access_expires_at ? Date.parse(body.access_expires_at) : Date.now() + FALLBACK_ACCESS_MS,
    user: body.user,
    scope: body.scope ?? null,
    ...(rem ? { rem: true } : {}),
    sat: Date.now(),
    act: Date.now(),
  };
}

/** Remember me lasts at most 30 days (docs/21: cfg.auth.web_remember_me_days 0..30). */
export const REMEMBER_MAX_DAYS = 30;

function ttlSeconds(refreshExpiresAt: string | null): number {
  const t = refreshExpiresAt ? Date.parse(refreshExpiresAt) : NaN;
  return Number.isFinite(t) ? Math.max(60, Math.min(REMEMBER_MAX_DAYS * 86_400, (t - Date.now()) / 1000)) : 8 * 3600;
}

/** Write the session cookies on a response. */
export function setAuthCookies(res: NextResponse, a: AuthCookies): void {
  const ttl = ttlSeconds(a.refreshExpiresAt);
  const persistent = a.session.rem === true;
  res.cookies.set(SESSION_COOKIE, seal(a.session, SESSION_PURPOSE, ttl), cookieOptions(ttl, persistent));
  if (a.refreshToken) res.cookies.set(RT_COOKIE, a.refreshToken, cookieOptions(ttl, persistent));
  res.cookies.delete(MFA_COOKIE);
  res.cookies.delete(PWC_COOKIE);
}

/** Rewrite only the session cookie (PII reveal swaps the access token; the refresh cookie is unchanged), living until the absolute limit. */
export function setSessionCookie(res: NextResponse, session: SessionData, absoluteDays: number): void {
  const ttl = Math.max(60, ((session.sat ?? Date.now()) + absoluteDays * 86_400_000 - Date.now()) / 1000);
  res.cookies.set(SESSION_COOKIE, seal(session, SESSION_PURPOSE, ttl), cookieOptions(ttl, session.rem === true));
}

export function setMfaCookie(res: NextResponse, mfaToken: string): void {
  res.cookies.set(MFA_COOKIE, seal({ mfaToken }, MFA_PURPOSE, MFA_TTL_S), cookieOptions(MFA_TTL_S));
}

export function readMfaToken(value: string | undefined): string | null {
  return open<{ mfaToken: string }>(value, MFA_PURPOSE)?.mfaToken ?? null;
}

export function setPasswordChangeCookie(res: NextResponse, token: string, remember: boolean): void {
  res.cookies.set(PWC_COOKIE, seal({ token, remember }, PWC_PURPOSE, PWC_TTL_S), cookieOptions(PWC_TTL_S));
}

export function readPasswordChange(value: string | undefined): { token: string; remember: boolean } | null {
  const v = open<{ token: string; remember: boolean }>(value, PWC_PURPOSE);
  return v?.token ? { token: v.token, remember: v.remember === true } : null;
}

export function clearAuthCookies(res: NextResponse): void {
  for (const n of [SESSION_COOKIE, RT_COOKIE, MFA_COOKIE, PWC_COOKIE]) res.cookies.delete(n);
}

/** Rotate the refresh cookie and mint a new access token, then re-read the principal (role and scope may have changed). */
export async function refreshSession(rt: string, rem = false, prevRole?: string, sat?: number): Promise<ApiOutcome<AuthCookies>> {
  const client = apiClient(undefined, { Cookie: `aron_rt=${rt}` });
  const r = await outcome(client.POST("/v1/auth/refresh", { body: { grant: "full", refresh_token: null } }));
  if (!r.ok) return r;
  const pair = r.data;
  const newRt = extractRefreshToken(r.response, pair.refresh_token) ?? rt;
  const me = await outcome(apiClient(pair.access_token).GET("/v1/me"));
  if (!me.ok) return me;
  // A role that became an MFA role since sign-in must sign in again with the second step; admin sessions are never persistent.
  const mfa = hasRole(me.data.user.role, MFA_ROLES);
  if (mfa && prevRole !== undefined && !hasRole(prevRole as never, MFA_ROLES)) return { ok: false, status: 401, problem: { ...transportProblem(401), code: "ERR_AUTH_MFA_INVALID" } };
  if (mfa) rem = false;
  return {
    ok: true,
    status: 200,
    response: r.response,
    data: {
      session: { at: pair.access_token, atExp: Date.parse(pair.access_expires_at), user: me.data.user, scope: me.data.scope, ...(rem ? { rem: true } : {}), sat: sat ?? Date.now(), act: Date.now() },
      refreshToken: newRt,
      refreshExpiresAt: pair.refresh_expires_at,
    },
  };
}

/** How long one renewal is shared: requests that left the browser with the old cookies (a page and its link prefetches) all get the same new session. */
const RENEWAL_SHARE_MS = 30_000;
const renewals = new Map<string, Promise<ApiOutcome<AuthCookies>>>();

/** One renewal per refresh token, however many requests ask at once: the token is single-use. A failure is not kept, so the next request tries again. */
export function renewSession(rt: string, s: SessionData): Promise<ApiOutcome<AuthCookies>> {
  const running = renewals.get(rt);
  if (running) return running;
  const p = refreshSession(rt, s.rem === true, s.user.role, s.sat);
  renewals.set(rt, p);
  const drop = () => { if (renewals.get(rt) === p) renewals.delete(rt); };
  p.then((r) => { if (r.ok) setTimeout(drop, RENEWAL_SHARE_MS).unref?.(); else drop(); }, drop);
  return p;
}

export type { LoginResponse, Problem, ScopeSummary, UserSummary };
