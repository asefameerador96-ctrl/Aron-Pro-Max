import { excelFileName, safeFileName } from "@/lib/reports/file-name";
import { NextResponse, type NextRequest } from "next/server";
import { businessDate } from "@/lib/i18n";
import { authenticate, problemResponse } from "@/lib/api/guard";
import { canSeeReport, reportBySlug } from "@/lib/reports/catalog";
import { buildReportQuery, withFormat } from "@/lib/reports/query";
import { getExportJob, runReportRaw } from "@/lib/reports/server";

// GET /api/bff/reports/<slug>/export?<same filters as the screen>&format=xlsx|print|pdf
// Builds the query with the same function as the page (so the export equals the screen), asks the server for the workbook
// (logged, watermarked, formula-sanitised there: docs/24 s12.3) and streams it. 202 = an export job: back to the page with its id.
export async function GET(req: NextRequest, ctx: { params: Promise<{ slug: string }> }): Promise<NextResponse> {
  const auth = await authenticate(req, req.nextUrl.pathname);
  if (auth instanceof NextResponse) return auth;
  const { slug } = await ctx.params;
  const report = reportBySlug(slug);
  if (!report || !canSeeReport(report, auth.session.user.role)) return auth.finish(problemResponse(404, "ERR_NOT_FOUND"));
  // job=<id>: the state of an export job of this user (state=1), or its finished file under the report's name.
  const jobId = req.nextUrl.searchParams.get("job");
  if (jobId !== null) {
    if (!/^[0-9a-f-]{36}$/.test(jobId)) return auth.finish(problemResponse(400, "ERR_VALIDATION"));
    const job = await getExportJob(auth.session.at, jobId);
    if (!job.ok) return auth.finish(NextResponse.json(job.problem, { status: job.status, headers: { "Content-Type": "application/problem+json" } }));
    if (job.data.report_key !== report.key && job.data.report_key !== report.workbook) return auth.finish(problemResponse(404, "ERR_NOT_FOUND"));
    if (req.nextUrl.searchParams.get("state") === "1") return auth.finish(NextResponse.json({ status: job.data.status }, { headers: { "Cache-Control": "no-store" } }));
    if (job.data.status !== "done" || !job.data.download_url) return auth.finish(problemResponse(404, "ERR_NOT_FOUND"));
    const file = await fetch(job.data.download_url, { cache: "no-store" }).catch(() => null);
    if (!file?.ok || !file.body) return auth.finish(problemResponse(503, "ERR_SERVICE_UNAVAILABLE", { retryable: true }));
    const params: Record<string, string | string[]> = {};
    for (const k of new Set(req.nextUrl.searchParams.keys())) params[k] = req.nextUrl.searchParams.getAll(k);
    const own = /filename="([^"]+)"/.exec(file.headers.get("content-disposition") ?? "")?.[1];
    const name = own ? safeFileName(own) : excelFileName(report, buildReportQuery(report, params, auth.session.scope), businessDate(), job.data.report_key === report.workbook);
    return auth.finish(new NextResponse(file.body, { status: 200, headers: {
      "Content-Type": "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "Content-Disposition": `attachment; filename="${name}"`, "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff",
    } }));
  }
  const sp: Record<string, string | string[]> = {};
  for (const k of new Set(req.nextUrl.searchParams.keys())) sp[k] = req.nextUrl.searchParams.getAll(k);
  const fmt = req.nextUrl.searchParams.get("format");
  // book=1: the whole vendor workbook this sheet belongs to (contract 1.66.0), one xlsx file, always an export job on the server.
  const book = req.nextUrl.searchParams.get("book") === "1" ? report.workbook : undefined;
  if (req.nextUrl.searchParams.get("book") === "1" && !book) return auth.finish(problemResponse(400, "ERR_VALIDATION"));
  const format = book ? "xlsx" : fmt === "print" && report.print ? "print" : fmt === "pdf" && report.pdf ? "pdf" : report.excel === false ? null : "xlsx";
  if (!format) return auth.finish(problemResponse(400, "ERR_VALIDATION"));
  const q = withFormat(buildReportQuery(report, sp, auth.session.scope), format);
  // Excel-only pages (lane national-reports): an export with no rows is not handed out as an empty file; the page says "No data found on your selected Date".
  if ((report.excelOnly || report.buttons) && format === "xlsx" && !book) {
    const probe = await runReportRaw(auth.session.at, report.key, { ...buildReportQuery(report, sp, auth.session.scope), output: { format: "json", page: 1, page_size: 10 } });
    if (probe.ok) {
      const body = (await probe.response.json().catch(() => null)) as { total_rows?: number } | null;
      if (body && body.total_rows === 0) {
        const back = new URL(`/reports/${slug}`, "http://self.invalid");
        for (const [k, v] of req.nextUrl.searchParams) if (k !== "format" && k !== "book") back.searchParams.append(k, v);
        back.searchParams.set("empty", "1");
        return auth.finish(new NextResponse(null, { status: 303, headers: { Location: back.pathname + back.search } }));
      }
    }
  }
  const r = await runReportRaw(auth.session.at, book ?? report.key, q);
  if (!r.ok) return auth.finish(NextResponse.json(r.problem, { status: r.status, headers: { "Content-Type": "application/problem+json" } }));
  const type = r.response.headers.get("content-type") ?? "";
  if (r.response.status === 202) {
    const job = (await r.response.json().catch(() => null)) as { export_id?: string } | null;
    // A relative Location: the browser stays on its own host, so a spoofed X-Forwarded-Host cannot steer it.
    const back = new URL(`/reports/${slug}`, "http://self.invalid");
    for (const [k, v] of req.nextUrl.searchParams) if (k !== "format" && k !== "book") back.searchParams.append(k, v);
    if (job?.export_id && /^[0-9a-f-]{36}$/.test(job.export_id)) back.searchParams.set("job", job.export_id);
    return auth.finish(new NextResponse(null, { status: 303, headers: { Location: back.pathname + back.search } }));
  }
  const day = businessDate();
  const headers: Record<string, string> = { "Content-Type": type, "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" };
  // The vendor descriptive name (D-PORTAL-FAM-11); for the national pages whose sheet layout carries the campaign, location or promotion, the server's own name.
  const served = report.serverFileName ? /filename="([^"]+)"/.exec(r.response.headers.get("content-disposition") ?? "")?.[1] : undefined;
  if (format === "xlsx") headers["Content-Disposition"] = `attachment; filename="${served ? safeFileName(served) : excelFileName(report, q, day, Boolean(book))}"`;
  else headers["Content-Security-Policy"] = "default-src 'none'; style-src 'unsafe-inline'; img-src data:; sandbox";
  return auth.finish(new NextResponse(r.response.body, { status: 200, headers }));
}
