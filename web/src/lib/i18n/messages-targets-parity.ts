// Strings of the territory target page (lane targets-parity, contract 1.61.0). Each key holds [English, Bangla] so the two
// catalogues cannot drift. The lane does not edit messages-en.ts or messages-bn.ts (lane W is their only writer): the page
// reads this file through `tp`. `tpEn` and `tpBn` are exported so lane W can spread them into the catalogues later
// (docs/requests/menu-targets-parity.md). The report's column titles and status words are the owner's and stay English in
// both languages, as in the workbook.
import type { Locale } from "./types";

const pairs = {
  "menu.admin.territory_targets": ["Territory targets and approval", "টেরিটরি টার্গেট ও অনুমোদন"],
  "appr.subject.territory_target_set": ["Territory route-wise target", "টেরিটরির রুটভিত্তিক টার্গেট"],
  "tts.title": ["Territory targets", "টেরিটরি টার্গেট"],
  "tts.intro": [
    "Download the workbook of a territory and month, type the new month target, upload it and submit. The DMO, the Wing Manager and the Target Portal Owner approve it in that order. Quantities are base units (sticks, pieces, dozens).",
    "টেরিটরি ও মাসের ওয়ার্কবুক ডাউনলোড করুন, নতুন মাসের টার্গেট লিখুন, আপলোড করে জমা দিন। ডিএমও, উইং ম্যানেজার ও টার্গেট পোর্টাল ওনার পরপর অনুমোদন দেন। পরিমাণ মূল এককে (স্টিক, পিস, ডজন)।",
  ],
  "tts.month": ["Month (YYYY-MM)", "মাস (YYYY-MM)"],
  "tts.wing": ["Wing", "উইং"],
  "tts.division": ["Division", "বিভাগ"],
  "tts.territory": ["Territory", "টেরিটরি"],
  "tts.all": ["All", "সব"],
  "tts.apply": ["Show", "দেখান"],
  "tts.report_title": ["Target Allocation Report", "টার্গেট অ্যালোকেশন রিপোর্ট"],
  "tts.export": ["Export to Excel", "এক্সেলে নামান"],
  "tts.empty": ["No territory in your reach for this filter.", "এই ফিল্টারে আপনার আওতায় কোনো টেরিটরি নেই।"],
  "tts.col.action": ["Action", "কাজ"],
  "tts.download": ["Download workbook", "ওয়ার্কবুক ডাউনলোড"],
  "tts.review": ["Open approval", "অনুমোদন খুলুন"],
  "tts.review_decide": ["Approve or reject", "অনুমোদন বা বাতিল করুন"],
  "tts.reject_reason": ["Returned: {reason}", "ফেরত: {reason}"],
  "tts.lines": ["{lines} lines, {total} base units", "{lines} লাইন, {total} মূল একক"],
  "tts.upload_title": ["Upload and submit", "আপলোড ও জমা"],
  "tts.upload_territory": ["Territory", "টেরিটরি"],
  "tts.upload_file": ["Filled workbook (.xlsx)", "পূরণ করা ওয়ার্কবুক (.xlsx)"],
  "tts.upload_hint": [
    "Use the workbook downloaded for this territory and month. Only the columns Route Code, Variant ID and New Month Target are read; a row with an empty New Month Target is left out.",
    "এই টেরিটরি ও মাসের জন্য ডাউনলোড করা ওয়ার্কবুক ব্যবহার করুন। শুধু Route Code, Variant ID ও New Month Target কলাম পড়া হয়; New Month Target ফাঁকা থাকলে সারিটি বাদ যায়।",
  ],
  "tts.bad_type": ["Choose an .xlsx file.", "একটি .xlsx ফাইল বাছুন।"],
  "tts.too_big": ["The file is larger than 5 MB.", "ফাইলটি ৫ এমবির বেশি।"],
  "tts.read_failed": ["The file could not be read.", "ফাইলটি পড়া যায়নি।"],
  "tts.issues_title": ["Problems in the sheet", "শিটের সমস্যা"],
  "tts.issue_row": ["Row", "সারি"],
  "tts.issue_column": ["Column", "কলাম"],
  "tts.issue_problem": ["Problem", "সমস্যা"],
  "tts.column.route": ["Route Code", "Route Code"],
  "tts.column.variant": ["Variant ID", "Variant ID"],
  "tts.column.quantity": ["New Month Target", "New Month Target"],
  "tts.column.month": ["Month", "মাস"],
  "tts.column.sheet": ["Sheet", "শিট"],
  "tts.problem.missing_header": ["The column is missing from the header row.", "শিরোনাম সারিতে কলামটি নেই।"],
  "tts.problem.required": ["A value is required.", "মান দিতে হবে।"],
  "tts.problem.invalid": ["The value is not valid (whole numbers only).", "মানটি সঠিক নয় (শুধু পূর্ণ সংখ্যা)।"],
  "tts.problem.duplicate": ["The route and variant appear twice.", "রুট ও ভ্যারিয়েন্ট দুবার আছে।"],
  "tts.problem.too_many_rows": ["More than 20,000 rows.", "২০,০০০-এর বেশি সারি।"],
  "tts.problem.no_rows": ["No row has a New Month Target.", "কোনো সারিতে New Month Target নেই।"],
  "tts.problem.unknown_route": ["The route is not known or not active.", "রুটটি অজানা বা সক্রিয় নয়।"],
  "tts.problem.not_selling_route": ["The route is not a selling (SR) route.", "রুটটি বিক্রয় (এসআর) রুট নয়।"],
  "tts.problem.route_not_in_territory": ["The route is not in this territory.", "রুটটি এই টেরিটরির নয়।"],
  "tts.problem.unknown_variant": ["The variant is not known or has no active SKU.", "ভ্যারিয়েন্টটি অজানা বা এর সক্রিয় এসকেইউ নেই।"],
  "tts.problem.invalid_quantity": ["The quantity is not a whole number in range.", "পরিমাণটি সীমার মধ্যে পূর্ণ সংখ্যা নয়।"],
  "tts.problem.duplicate_row": ["The route and variant appear twice.", "রুট ও ভ্যারিয়েন্ট দুবার আছে।"],
  "tts.problem.past_month": ["A past month cannot be changed.", "গত মাস বদলানো যায় না।"],
  "tts.problem.generic": ["The row was refused.", "সারিটি গ্রহণ করা হয়নি।"],
  "tts.check": ["Check with the server", "সার্ভারে যাচাই করুন"],
  "tts.summary": [
    "{name}: {rows} rows read, {lines} target lines on {routes} routes and {variants} variants, {total} base units in total.",
    "{name}: {rows} সারি পড়া হয়েছে, {routes} রুট ও {variants} ভ্যারিয়েন্টে {lines} টার্গেট লাইন, মোট {total} মূল একক।",
  ],
  "tts.warning_no_sr": ["Routes with no SR assigned: {routes}", "এসআর ছাড়া রুট: {routes}"],
  "tts.reason": ["Reason for this submission (10 to 500 characters)", "জমা দেওয়ার কারণ (১০ থেকে ৫০০ অক্ষর)"],
  "tts.reason_short": ["Write a reason of at least 10 characters.", "কমপক্ষে ১০ অক্ষরের কারণ লিখুন।"],
  "tts.submit": ["Submit for approval", "অনুমোদনের জন্য জমা দিন"],
  "tts.submitted": ["Submitted. It now waits for approval.", "জমা হয়েছে। এখন অনুমোদনের অপেক্ষায়।"],
  "tts.applied": ["Submitted and approved.", "জমা ও অনুমোদিত হয়েছে।"],
  "tts.replayed": ["This submission was already received.", "এই জমা আগেই গৃহীত হয়েছে।"],
  "tts.failed": ["The request failed ({code}).", "অনুরোধ ব্যর্থ হয়েছে ({code})।"],
  "tts.network": ["The network request failed. Try again.", "নেটওয়ার্ক অনুরোধ ব্যর্থ। আবার চেষ্টা করুন।"],
  "tts.read_only": ["You can read the report. Upload and submission are for the TSO of the territory.", "আপনি রিপোর্ট দেখতে পারেন। আপলোড ও জমা টেরিটরির টিএসওর কাজ।"],
} as const satisfies Record<string, readonly [string, string]>;

export type TpKey = keyof typeof pairs;
const half = (i: 0 | 1) => Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<TpKey, string>;
export const tpEn = half(0);
export const tpBn = half(1);

/** Text of a key of this lane; `{name}` placeholders are replaced from `vars` (already formatted by the caller). */
export function tp(locale: Locale, key: TpKey, vars?: Record<string, string | number>): string {
  const raw = (locale === "bn" ? tpBn : tpEn)[key];
  if (!vars) return raw;
  return raw.replace(/\{(\w+)\}/g, (_m, name: string) => (vars[name] === undefined ? `{${name}}` : String(vars[name])));
}

export const isTpKey = (k: string): k is TpKey => Object.prototype.hasOwnProperty.call(pairs, k);
