// Call review and call detail (lane call-detail-web, contract 1.40.0, D-CALLDETAIL-01): the query of GET /v1/supervisor/call-photos built from the URL,
// and the typed reads. Server only for the reads. Scope comes from the token on the server; the page sends a business date and a cursor, nothing else.
import type { Role, Schemas } from "@/contract/types";
import { rawRequest } from "@/lib/api/raw";
import type { ApiOutcome } from "@/lib/api/client";
import { isCalendarDate } from "@/lib/dates";

export type CallDetail = Schemas["CallDetail"];
export type CallReviewRow = Schemas["CallPhotoReviewRow"];
export type CallReviewPage = Schemas["CallPhotoReviewPage"];

/** Portal levels that open the pages (docs/34 s1; the server decides again): BRAND has no call dimension, SR and AMO no portal login, SUPPORT keeps its short list. */
export const CALL_ROLES = ["SUPERADMIN", "ADMIN", "NATIONAL", "TOP", "ANALYST", "WM", "DMO", "TSO"] as const satisfies readonly Role[];

export const PAGE_SIZE = 50;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export const isVisitUuid = (v: unknown): v is string => typeof v === "string" && UUID.test(v);

const first = (v: string | string[] | undefined): string | undefined => (Array.isArray(v) ? v[0] : v);

export interface CallsQuery {
  date: string;
  cursor: string | undefined;
  /** Set when the date is after today: the page says so instead of sending a request. */
  future: boolean;
}

export function parseCallsQuery(sp: Record<string, string | string[] | undefined>, today: string): CallsQuery {
  const raw = first(sp.date);
  const date = isCalendarDate(raw) ? raw : today;
  const cursor = first(sp.cursor)?.slice(0, 512) || undefined;
  return { date, cursor, future: date > today };
}

/** The URL of the review page for a date (the paging and reset links; `cursor` is the page). */
export function callsHref(date: string, cursor?: string): string {
  const p = new URLSearchParams({ date });
  if (cursor) p.set("cursor", cursor);
  return `/calls?${p.toString()}`;
}

export const getCallReview = (token: string, q: { date: string; cursor?: string }): Promise<ApiOutcome<CallReviewPage>> =>
  rawRequest<CallReviewPage>({ method: "GET", path: "/v1/supervisor/call-photos", token, query: { business_date: q.date, cursor: q.cursor, limit: PAGE_SIZE } });

export const getCallDetail = (token: string, visitUuid: string): Promise<ApiOutcome<CallDetail>> =>
  rawRequest<CallDetail>({ method: "GET", path: `/v1/supervisor/calls/${visitUuid}`, token });
