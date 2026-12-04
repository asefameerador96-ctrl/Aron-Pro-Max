import type { NextRequest, NextResponse } from "next/server";
import { handleTerritoryTargetSubmit } from "@/lib/admin/territory-targets-server";

/** POST /api/bff/territory-targets: preview (validate) or submit (commit) the target of one territory and month. */
export async function POST(req: NextRequest): Promise<NextResponse> {
  return handleTerritoryTargetSubmit(req);
}
