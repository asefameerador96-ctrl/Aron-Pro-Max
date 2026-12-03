import type { NextRequest, NextResponse } from "next/server";
import { handleCampaignUpdate } from "@/lib/admin/campaigns-server";

export async function PATCH(req: NextRequest, ctx: { params: Promise<{ id: string }> }): Promise<NextResponse> {
  return handleCampaignUpdate(req, (await ctx.params).id);
}
