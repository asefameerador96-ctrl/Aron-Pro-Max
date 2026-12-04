import type { NextRequest, NextResponse } from "next/server";
import { handleAudienceVersion } from "@/lib/admin/audiences-server";

export async function PUT(req: NextRequest, ctx: { params: Promise<{ key: string }> }): Promise<NextResponse> {
  return handleAudienceVersion(req, (await ctx.params).key);
}
