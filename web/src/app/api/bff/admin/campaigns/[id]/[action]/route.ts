import type { NextRequest, NextResponse } from "next/server";
import { handleCampaignAction } from "@/lib/admin/campaigns-server";

export async function POST(req: NextRequest, ctx: { params: Promise<{ id: string; action: string }> }): Promise<NextResponse> {
  const { id, action } = await ctx.params;
  return handleCampaignAction(req, id, action);
}
