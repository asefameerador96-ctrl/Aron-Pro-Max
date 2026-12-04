import type { NextRequest, NextResponse } from "next/server";
import { handleCampaignSimulate } from "@/lib/admin/campaigns-server";

export async function POST(req: NextRequest): Promise<NextResponse> {
  return handleCampaignSimulate(req);
}
