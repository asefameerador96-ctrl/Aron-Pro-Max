import type { NextRequest, NextResponse } from "next/server";
import { handleTargetAction } from "@/lib/admin/territory-targets-server";

/** POST /api/bff/territory-targets/action: delete a target, or send a revise request for an approved one. */
export async function POST(req: NextRequest): Promise<NextResponse> {
  return handleTargetAction(req);
}
