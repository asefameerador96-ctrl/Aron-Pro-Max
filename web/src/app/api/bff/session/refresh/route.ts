import { NextResponse, type NextRequest } from "next/server";
import { publicUrl, safeNext } from "@/lib/api/origin";
import { RT_COOKIE, SESSION_COOKIE } from "@/lib/auth/cookies";
import { readSession } from "@/lib/auth/session";
import { DEFAULT_LOCALE, LOCALE_COOKIE, isLocale } from "@/lib/i18n/types";
import { retryPage } from "@/lib/retry-page";
import { clearAuthCookies, refreshSession, setAuthCookies } from "@/lib/auth/service";

/** Pages send an expiring session here (GET navigation, SameSite=Strict cookies): rotate the cookies, then go back. */
export async function GET(req: NextRequest) {
  const next = safeNext(req.nextUrl.searchParams.get("next"));
  const toLogin = () => NextResponse.redirect(publicUrl(req, `/login?next=${encodeURIComponent(next)}`));
  const rt = req.cookies.get(RT_COOKIE)?.value;
  if (!rt) return toLogin();
  const old = readSession(req.cookies.get(SESSION_COOKIE)?.value);
  const r = await refreshSession(rt, old?.rem === true, old?.user.role, old?.sat);
  if (!r.ok && r.status !== 401 && r.status !== 403) {
    // Transport or server error: do not destroy the session. The browser may be standing on this address, so it gets a page that tries again by itself.
    const l = req.cookies.get(LOCALE_COOKIE)?.value;
    return retryPage(isLocale(l) ? l : DEFAULT_LOCALE, next);
  }
  if (!r.ok) {
    const res = toLogin();
    clearAuthCookies(res);
    return res;
  }
  const res = NextResponse.redirect(publicUrl(req, next));
  setAuthCookies(res, r.data);
  return res;
}
