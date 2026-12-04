import type { NextRequest, NextResponse } from "next/server";
import { handleCampaignCreate } from "@/lib/admin/campaigns-server";

export async function POST(req: NextRequest): Promise<NextResponse> {
  return handleCampaignCreate(req);
}
