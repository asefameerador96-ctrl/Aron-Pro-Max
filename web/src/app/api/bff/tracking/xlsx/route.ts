import { NextResponse, type NextRequest } from "next/server";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { defaultWorkDate } from "@/lib/dates";
import { businessDate } from "@/lib/i18n";
import { fetchTrackingXlsx } from "@/lib/national/tracking-server";
import { parseTracking } from "@/lib/tracking/query";

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

/** GET /api/bff/tracking/xlsx?from=&to=&<geo lists>&brands=1,2: the Daily Tracking grid as Excel (the download button of the grid card). The
 *  window and the geography are parsed again here (only known members pass); the server cuts the file to the reach of the token. */
export async function GET(req: NextRequest): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const sp: Record<string, string> = {};
  for (const [k, v] of req.nextUrl.searchParams) sp[k] = v;
  const today = businessDate();
  const q = parseTracking(sp, defaultWorkDate(today), today);
  const brandIds = (sp.brands ?? "").split(",").map(Number).filter((n) => Number.isSafeInteger(n) && n > 0).slice(0, 100);
  const r = await fetchTrackingXlsx(auth.session.at, q.from, q.to, { date: q.to, ...q.geo }, brandIds);
  if (!(r instanceof Response)) return auth.finish(problemResponse(r.status, r.code));
  const name = /filename="([A-Za-z0-9 ._()-]{1,120})"/.exec(r.headers.get("content-disposition") ?? "")?.[1] ?? `Daily-Tracking-Dashboard-(${q.from}-to-${q.to}).xlsx`;
  return auth.finish(new NextResponse(await r.arrayBuffer(), { status: 200, headers: { "Content-Type": XLSX, "Content-Disposition": `attachment; filename="${name}"`, "Cache-Control": "no-store" } }));
}
