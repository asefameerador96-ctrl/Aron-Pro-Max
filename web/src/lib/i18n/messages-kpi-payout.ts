// Strings of the SR KPI payout pages (lane kpi-payout, contract 1.65.0). Each key holds [English, Bangla] so the two catalogues cannot
// drift. The lane does not edit messages-en.ts or messages-bn.ts (lane W is their only writer): the pages read this file through `tk`.
// `tkEn` and `tkBn` are exported so lane W can spread them into the catalogues later (docs/requests/menu-kpi-payout.md). The KPI Report's
// column titles are the owner's and stay English in both languages, as in the workbook.
import type { Locale } from "./types";

const pairs = {
  "menu.admin.kpi_plans": ["SR KPI plan", "এসআর কেপিআই প্ল্যান"],
  "menu.admin.kpi_payout": ["KPI Report", "কেপিআই রিপোর্ট"],
  "kp.title": ["SR KPI plan", "এসআর কেপিআই প্ল্যান"],
  "kp.intro": [
    "The KPI amounts and the rule of each KPI month. Nothing is fixed in the system: set the amounts per month, or copy a month and multiply every amount. The KPI Report reads only a published month.",
    "প্রতিটি কেপিআই মাসের টাকার পরিমাণ ও নিয়ম। সিস্টেমে কিছুই স্থির নয়: প্রতি মাসে পরিমাণ ঠিক করুন, অথবা একটি মাস কপি করে সব পরিমাণ গুণ করুন। কেপিআই রিপোর্ট শুধু প্রকাশিত মাস পড়ে।",
  ],
  "kp.col.month": ["Month", "মাস"],
  "kp.col.name": ["Name", "নাম"],
  "kp.col.status": ["Status", "অবস্থা"],
  "kp.col.total": ["Standard total per SR", "প্রতি এসআরের মোট"],
  "kp.col.rule": ["Threshold / cap", "ন্যূনতম / সর্বোচ্চ"],
  "kp.col.components": ["Components", "উপাদান"],
  "kp.col.action": ["Action", "কাজ"],
  "kp.status.draft": ["Draft", "খসড়া"],
  "kp.status.published": ["Published", "প্রকাশিত"],
  "kp.open": ["Open", "খুলুন"],
  "kp.empty": ["No KPI month has a plan yet.", "এখনও কোনো কেপিআই মাসের প্ল্যান নেই।"],
  "kp.read_only": ["You can read the plans. Changing them needs write access to the KPI module.", "আপনি প্ল্যান দেখতে পারেন। পরিবর্তনের জন্য কেপিআই মডিউলে লেখার অনুমতি দরকার।"],
  "kp.new.title": ["Start a month", "একটি মাস শুরু করুন"],
  "kp.new.month": ["Month (YYYY-MM)", "মাস (YYYY-MM)"],
  "kp.new.open": ["Open the month", "মাস খুলুন"],
  "kp.copy.title": ["Copy a month with a multiplier", "গুণক দিয়ে একটি মাস কপি করুন"],
  "kp.copy.from": ["From month", "যে মাস থেকে"],
  "kp.copy.to": ["New month (YYYY-MM)", "নতুন মাস (YYYY-MM)"],
  "kp.copy.multiplier": ["Multiplier % (200 doubles every amount)", "গুণক % (২০০ দিলে সব পরিমাণ দ্বিগুণ)"],
  "kp.copy.submit": ["Copy as a draft", "খসড়া হিসেবে কপি করুন"],
  "kp.copy.done": ["Copied. The new month is a draft: check it and publish.", "কপি হয়েছে। নতুন মাস খসড়া: দেখে প্রকাশ করুন।"],
  "kp.reason": ["Reason for the change (at least 10 characters)", "পরিবর্তনের কারণ (কমপক্ষে ১০ অক্ষর)"],
  "kp.edit.title": ["KPI plan of {month}", "{month} মাসের কেপিআই প্ল্যান"],
  "kp.edit.new": ["This month has no plan yet. Saving creates it.", "এই মাসের প্ল্যান এখনও নেই। সংরক্ষণ করলে তৈরি হবে।"],
  "kp.edit.copied": ["Copied from {from} with multiplier {pct} %.", "{from} থেকে {pct} % গুণকে কপি করা।"],
  "kp.edit.back": ["All months", "সব মাস"],
  "kp.f.name": ["Name (as the KPI Month List shows it)", "নাম (কেপিআই মাসের তালিকায় যেমন দেখায়)"],
  "kp.f.status": ["Status", "অবস্থা"],
  "kp.f.basis": ["Day basis of the projection", "প্রজেকশনের দিনের ভিত্তি"],
  "kp.f.basis.calendar_days": ["Calendar days", "ক্যালেন্ডারের দিন"],
  "kp.f.basis.working_days": ["Working days of the zone", "জোনের কর্মদিবস"],
  "kp.f.include_today": ["Count today in the elapsed days", "আজকের দিন গণনায় ধরুন"],
  "kp.f.threshold": ["Threshold % (below it a component earns nothing)", "ন্যূনতম % (এর নিচে কিছু পাওয়া যায় না)"],
  "kp.f.cap": ["Cap % (the most a component pays)", "সর্বোচ্চ % (একটি উপাদানে সর্বোচ্চ প্রাপ্তি)"],
  "kp.f.brand_visible": ["Brand users may read this month's report (own brands only)", "ব্র্যান্ড ব্যবহারকারীরা এই মাসের রিপোর্ট দেখতে পারবেন (শুধু নিজের ব্র্যান্ড)"],
  "kp.c.title": ["Components", "উপাদান"],
  "kp.c.key": ["Key", "কী"],
  "kp.c.section": ["Section", "অংশ"],
  "kp.c.label": ["Column title", "কলামের শিরোনাম"],
  "kp.c.brand": ["Brand id", "ব্র্যান্ড আইডি"],
  "kp.c.category": ["Category", "ক্যাটাগরি"],
  "kp.c.source": ["Target from", "টার্গেটের উৎস"],
  "kp.c.display": ["Achievement shown", "অর্জন যেভাবে দেখাবে"],
  "kp.c.order": ["Order", "ক্রম"],
  "kp.c.active": ["Active", "সক্রিয়"],
  "kp.c.add": ["Add a component", "উপাদান যোগ করুন"],
  "kp.c.remove": ["Remove", "বাদ দিন"],
  "kp.section.cig_sales": ["Cigarette Sales", "সিগারেট বিক্রি"],
  "kp.section.cig_memo": ["Cigarette Memo", "সিগারেট মেমো"],
  "kp.section.blm": ["BLM (bidi, lighter, match)", "বিএলএম (বিড়ি, লাইটার, ম্যাচ)"],
  "kp.section.cpr": ["CPR", "সিপিআর"],
  "kp.source.route_targets": ["Route targets", "রুট টার্গেট"],
  "kp.source.route_kpi_upload": ["Route KPI upload", "রুট কেপিআই আপলোড"],
  "kp.source.plan_upload": ["Typed in this plan", "এই প্ল্যানে লেখা"],
  "kp.display.effective": ["0 below the threshold, the cap above it", "ন্যূনতমের নিচে ০, সর্বোচ্চের উপরে সর্বোচ্চ"],
  "kp.display.raw": ["The real percentage", "প্রকৃত শতাংশ"],
  "kp.a.title": ["KPI amounts", "কেপিআই পরিমাণ"],
  "kp.a.intro": [
    "One row per component and scope. The most specific row wins: SR, zone, territory, division, wing, then the default. Amounts are taka with at most two decimals.",
    "প্রতি উপাদান ও পরিসরে একটি সারি। সবচেয়ে নির্দিষ্ট সারি প্রযোজ্য: এসআর, জোন, টেরিটরি, বিভাগ, উইং, তারপর ডিফল্ট। পরিমাণ টাকায়, সর্বোচ্চ দুই দশমিক।",
  ],
  "kp.a.component": ["Component", "উপাদান"],
  "kp.a.scope": ["Scope", "পরিসর"],
  "kp.a.scope_id": ["Scope id", "পরিসরের আইডি"],
  "kp.a.amount": ["KPI amount (taka)", "কেপিআই পরিমাণ (টাকা)"],
  "kp.a.target": ["Typed target", "লেখা টার্গেট"],
  "kp.a.add": ["Add an amount row", "পরিমাণের সারি যোগ করুন"],
  "kp.a.total": ["Standard total per SR: {total}", "প্রতি এসআরের মোট: {total}"],
  "kp.scope.default": ["Default (everyone)", "ডিফল্ট (সবাই)"],
  "kp.scope.wing": ["Wing", "উইং"],
  "kp.scope.division": ["Division", "বিভাগ"],
  "kp.scope.territory": ["Territory", "টেরিটরি"],
  "kp.scope.zone": ["Zone", "জোন"],
  "kp.scope.sr": ["SR (user id)", "এসআর (ইউজার আইডি)"],
  "kp.save": ["Save the plan", "প্ল্যান সংরক্ষণ করুন"],
  "kp.saved": ["Saved.", "সংরক্ষিত হয়েছে।"],
  "kp.stale": ["Someone else changed this plan. Reload the page and try again.", "অন্য কেউ এই প্ল্যান পরিবর্তন করেছেন। পাতা রিলোড করে আবার চেষ্টা করুন।"],
  "kp.exists": ["That month already has a plan.", "ওই মাসের প্ল্যান আগে থেকেই আছে।"],
  "kp.failed": ["The request failed ({code}).", "অনুরোধ ব্যর্থ হয়েছে ({code})।"],
  "kp.network": ["The network request failed. Try again.", "নেটওয়ার্ক অনুরোধ ব্যর্থ। আবার চেষ্টা করুন।"],
  "kp.invalid": ["Check the marked values: {fields}", "চিহ্নিত মানগুলো দেখুন: {fields}"],
  "kr.title": ["KPI Report", "কেপিআই রিপোর্ট"],
  "kr.intro": [
    "The KPI of every SR of the selected area for a KPI month. Monthly_Projection is the sale so far carried to the full month; once the month is over it is the actual and the figures are final.",
    "নির্বাচিত এলাকার প্রতিটি এসআরের একটি কেপিআই মাসের কেপিআই। Monthly_Projection হলো এ পর্যন্ত বিক্রিকে পুরো মাসে নেওয়া হিসাব; মাস শেষ হলে এটিই প্রকৃত এবং হিসাব চূড়ান্ত।",
  ],
  "kr.month": ["KPI Month List", "কেপিআই মাসের তালিকা"],
  "kr.level": ["Area level", "এলাকার স্তর"],
  "kr.node": ["Area id", "এলাকার আইডি"],
  "kr.apply": ["Show", "দেখান"],
  "kr.all": ["My whole area", "আমার পুরো এলাকা"],
  "kr.excel": ["Get Excel", "এক্সেল নিন"],
  "kr.no_months": ["No KPI month is published yet.", "এখনও কোনো কেপিআই মাস প্রকাশিত হয়নি।"],
  "kr.empty": ["No SR in this area.", "এই এলাকায় কোনো এসআর নেই।"],
  "kr.final": ["Final: the month is over.", "চূড়ান্ত: মাস শেষ।"],
  "kr.projected": ["Projection through {date}: {elapsed} of {total} days.", "{date} পর্যন্ত প্রজেকশন: {total} দিনের মধ্যে {elapsed} দিন।"],
  "kr.not_started": ["No day of the month is counted yet.", "মাসের কোনো দিন এখনও গণনায় আসেনি।"],
  "kr.totals": ["{count} SRs. Total KPI Amount {amount}, Total Earned KPI {earned}.", "{count} জন এসআর। Total KPI Amount {amount}, Total Earned KPI {earned}।"],
  "kr.truncated": ["Showing the first {shown} rows; the Excel file has all {count}.", "প্রথম {shown} সারি দেখানো হচ্ছে; এক্সেল ফাইলে সব {count} আছে।"],
} as const satisfies Record<string, readonly [string, string]>;

export type TkKey = keyof typeof pairs;
const half = (i: 0 | 1) => Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<TkKey, string>;
export const tkEn = half(0);
export const tkBn = half(1);

/** Text of a key of this lane; `{name}` placeholders are replaced from `vars` (already formatted by the caller). */
export function tk(locale: Locale, key: TkKey, vars?: Record<string, string | number>): string {
  const raw = (locale === "bn" ? tkBn : tkEn)[key];
  if (!vars) return raw;
  return raw.replace(/\{(\w+)\}/g, (_m, name: string) => (vars[name] === undefined ? `{${name}}` : String(vars[name])));
}

export const isTkKey = (k: string): k is TkKey => Object.prototype.hasOwnProperty.call(pairs, k);
