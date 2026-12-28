// The answer of the session refresh route while the API is unreachable: a self-contained page (no React, no session) that tries again after 5 seconds. An empty
// answer here showed as a blank tab. Same texts as the dashboard's error box, from the catalogue.
import { NextResponse } from "next/server";
import { t, type Locale } from "@/lib/i18n";

export function retryPage(locale: Locale, next: string): NextResponse {
  const title = t(locale, "error.page.title");
  const again = `/api/bff/session/refresh?next=${encodeURIComponent(next)}`; // percent-encoded: nothing of it can leave the attribute
  const html = `<!doctype html><html lang="${locale}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="robots" content="noindex"><meta http-equiv="refresh" content="5"><title>${title}</title></head><body style="font-family:'Noto Sans Bengali',system-ui,sans-serif;background:#f8fafc;margin:0;display:grid;place-items:center;min-height:100vh"><main data-testid="session-retry" role="alert" style="background:#fff;border:1px solid #fecaca;border-radius:8px;padding:24px;max-width:28rem;text-align:center"><h1 style="color:#991b1b;font-size:1.25rem;margin:0 0 .5rem">${title}</h1><p style="color:#334155;margin:0 0 1rem">${t(locale, "error.generic")}</p><a href="${again}" style="background:#1d5fd1;color:#fff;padding:.5rem 1rem;border-radius:4px;text-decoration:none">${t(locale, "error.page.retry")}</a></main></body></html>`;
  return new NextResponse(html, { status: 503, headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store", "Retry-After": "5" } });
}
