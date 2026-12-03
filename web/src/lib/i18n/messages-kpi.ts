// Strings of the KPI dashboard page (lane portal-target-kpi, D-OWNER-PROMO-01). [English, Bangla] pairs; messages-en.ts and messages-bn.ts spread the halves
// (tests/i18n.test.ts checks parity). Keys sit under `kpi.`.
const pairs = {
  "menu.kpi": ["KPI", "কেপিআই"],
  "kpi.title": ["KPI", "কেপিআই"],
  "kpi.intro": ["The same KPI figures the sales representatives see in their app, summed for the area you open. Achievement runs through the last closed day.", "বিক্রয় প্রতিনিধিরা অ্যাপে যে কেপিআই দেখেন সেই একই সংখ্যা, আপনার খোলা এলাকার জন্য যোগ করে। অর্জন শেষ বন্ধ হওয়া দিন পর্যন্ত।"],
  "kpi.through": ["Achievement through {day}", "{day} পর্যন্ত অর্জন"],
  "kpi.no_day": ["No closed day in this month yet", "এই মাসে এখনও কোনো বন্ধ দিন নেই"],
  "kpi.routes": ["{n} routes, {k} with KPI data", "{n}টি রুট, {k}টিতে কেপিআই তথ্য আছে"],
  "kpi.card.title": ["Month card", "মাসের কার্ড"],
  "kpi.card.allocated": ["KPI allocated", "বরাদ্দ কেপিআই"],
  "kpi.card.volume": ["Cigarette volume", "সিগারেটের পরিমাণ"],
  "kpi.card.memo": ["Memos", "মেমো"],
  "kpi.card.cpr": ["CPR allocation", "সিপিআর বরাদ্দ"],
  "kpi.card.achieved_note": ["Achieved KPI money is not defined yet.", "অর্জিত কেপিআই টাকা এখনও নির্ধারিত হয়নি।"],
  "kpi.card.brand_note": ["Your view is limited to your own brands: only the memo total is shown.", "আপনার দৃশ্য নিজের ব্র্যান্ডে সীমিত: শুধু মেমোর যোগফল দেখানো হয়।"],
  "kpi.target": ["Target", "টার্গেট"],
  "kpi.achieved": ["Achieved", "অর্জন"],
  "kpi.brands": ["Brand KPI", "ব্র্যান্ড কেপিআই"],
  "kpi.categories": ["Bidi, lighter and match", "বিড়ি, লাইটার ও ম্যাচ"],
  "kpi.col.brand": ["Brand", "ব্র্যান্ড"],
  "kpi.col.category": ["Category", "ক্যাটাগরি"],
  "kpi.col.volume_target": ["Volume target", "পরিমাণ টার্গেট"],
  "kpi.col.volume_achieved": ["Volume achieved", "পরিমাণ অর্জন"],
  "kpi.col.volume_pct": ["Volume %", "পরিমাণ %"],
  "kpi.col.memo_target": ["Memo target", "মেমো টার্গেট"],
  "kpi.col.memo_achieved": ["Memos achieved", "মেমো অর্জন"],
  "kpi.col.memo_pct": ["Memo %", "মেমো %"],
  "kpi.col.alloc": ["KPI allocated", "বরাদ্দ কেপিআই"],
  "kpi.col.area": ["Area", "এলাকা"],
  "kpi.col.sr": ["SR", "এসআর"],
  "kpi.col.routes": ["Routes", "রুট"],
  "kpi.cat.bidi": ["Bidi", "বিড়ি"],
  "kpi.cat.match": ["Match", "ম্যাচ"],
  "kpi.cat.lighter": ["Lighter", "লাইটার"],
  "kpi.unit_note": ["Quantities are in base units (sticks, pieces, dozens).", "পরিমাণ মূল এককে (শলাকা, পিস, ডজন)।"],
  "kpi.children": ["Drill down", "নিচের স্তরে দেখুন"],
  "kpi.children_truncated": ["Only the first 300 are listed.", "প্রথম ৩০০টি দেখানো হয়েছে।"],
  "kpi.empty": ["No KPI targets or sales in this month for this area.", "এই মাসে এই এলাকায় কোনো কেপিআই টার্গেট বা বিক্রি নেই।"],
  "kpi.level.national": ["National", "জাতীয়"],
  "kpi.level.wing": ["Wing", "উইং"],
  "kpi.level.division": ["Division", "বিভাগ"],
  "kpi.level.territory": ["Territory", "টেরিটরি"],
  "kpi.level.house": ["House", "হাউস"],
  "kpi.level.zone": ["Zone", "জোন"],
  "kpi.level.route": ["Route", "রুট"],
  "kpi.up": ["My top area", "আমার শীর্ষ এলাকা"],
  "kpi.month": ["Month", "মাস"],
  "kpi.apply": ["Show", "দেখান"],
} as const satisfies Record<string, readonly [string, string]>;

export type KpiMessageKey = keyof typeof pairs;

function half(i: 0 | 1): Record<KpiMessageKey, string> {
  return Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<KpiMessageKey, string>;
}

export const kpiEn = half(0);
export const kpiBn = half(1);
