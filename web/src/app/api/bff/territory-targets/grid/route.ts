import type { NextRequest, NextResponse } from "next/server";
import { handleTargetGrid } from "@/lib/admin/territory-targets-server";

/** GET /api/bff/territory-targets/grid?territory_id=&month=: the prepared target grid as JSON. */
export async function GET(req: NextRequest): Promise<NextResponse> {
  return handleTargetGrid(req);
}
