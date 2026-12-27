import type { NextRequest, NextResponse } from "next/server";
import { handleKpiPlanWrite } from "@/lib/admin/kpi-plans-server";

/** POST /api/bff/kpi-plans: save the KPI plan of a month, copy a month from another with a multiplier, or ask for its preparation again. */
export async function POST(req: NextRequest): Promise<NextResponse> {
  return handleKpiPlanWrite(req);
}
