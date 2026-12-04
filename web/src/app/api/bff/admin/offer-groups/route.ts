import type { NextRequest, NextResponse } from "next/server";
import { handleOfferGroupList } from "@/lib/admin/offers-server";

export async function GET(req: NextRequest): Promise<NextResponse> {
  return handleOfferGroupList(req);
}
