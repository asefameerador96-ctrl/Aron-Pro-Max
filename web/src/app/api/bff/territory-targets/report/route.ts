import type { NextRequest, NextResponse } from "next/server";
import { proxyWorkbook } from "@/lib/admin/territory-targets-server";

/** GET /api/bff/territory-targets/report?from=&to=&territory_ids=: the Target Allocation Report as Excel. */
export async function GET(req: NextRequest): Promise<NextResponse> {
  return proxyWorkbook(req, "/v1/admin/territory-target-sets/allocation-report", "target-allocation-report.xlsx");
}
