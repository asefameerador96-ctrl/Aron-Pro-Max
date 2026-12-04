import type { NextRequest, NextResponse } from "next/server";
import { handleAudiencePreview } from "@/lib/admin/audiences-server";

export async function POST(req: NextRequest): Promise<NextResponse> {
  return handleAudiencePreview(req);
}
