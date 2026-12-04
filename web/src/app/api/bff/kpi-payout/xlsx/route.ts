import type { NextRequest, NextResponse } from "next/server";
import { proxyKpiPayoutWorkbook } from "@/lib/admin/kpi-plans-server";

/** GET /api/bff/kpi-payout/xlsx?month=&level=&node_id=: the KPI Report as Excel (the Get Excel button). */
export async function GET(req: NextRequest): Promise<NextResponse> {
  return proxyKpiPayoutWorkbook(req);
}
