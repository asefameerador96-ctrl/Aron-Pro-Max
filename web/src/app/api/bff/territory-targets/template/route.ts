import type { NextRequest, NextResponse } from "next/server";
import { proxyWorkbook } from "@/lib/admin/territory-targets-server";

/** GET /api/bff/territory-targets/template?territory_id=&month=: the semi-filled workbook of one territory and month. */
export async function GET(req: NextRequest): Promise<NextResponse> {
  return proxyWorkbook(req, "/v1/admin/territory-target-sets/template", "territory-target.xlsx");
}
