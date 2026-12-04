import type { NextRequest, NextResponse } from "next/server";
import { handleOfferGroupPut } from "@/lib/admin/offers-server";

export async function PUT(req: NextRequest, ctx: { params: Promise<{ code: string }> }): Promise<NextResponse> {
  return handleOfferGroupPut(req, (await ctx.params).code);
}
