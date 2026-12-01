// Strings of the target-versus-achievement page (lane portal-target-kpi, D-OWNER-PROMO-01). Each key holds [English, Bangla] so the
// catalogues cannot drift; messages-en.ts and messages-bn.ts spread the two halves (tests/i18n.test.ts checks parity). Keys sit under `tgt.`.
const pairs = {
  "menu.targets": ["Target vs Achievement", "টার্গেট বনাম অর্জন"],
  "tgt.title": ["Target vs Achievement", "টার্গেট বনাম অর্জন"],
  "tgt.intro": ["Monthly target and achievement by geography. Figures come from the server and are limited to your own reach.", "ভৌগোলিক এলাকা অনুযায়ী মাসিক টার্গেট ও অর্জন। সংখ্যা সার্ভার থেকে আসে এবং আপনার নিজের আওতার মধ্যে সীমিত।"],
  "tgt.month": ["Month", "মাস"],
  "tgt.level": ["Level", "স্তর"],
  "tgt.apply": ["Show", "দেখান"],
  "tgt.node": ["Area", "এলাকা"],
  "tgt.as_of": ["As of {day}", "{day} পর্যন্ত"],
  "tgt.days": ["Day {elapsed} of {period}", "{period} দিনের {elapsed} দিন"],
  "tgt.basis": ["Till-date basis: {basis}", "এখন পর্যন্ত হিসাবের ভিত্তি: {basis}"],
  "tgt.basis.calendar_days": ["calendar days", "ক্যালেন্ডার দিন"],
  "tgt.basis.working_days": ["working days", "কর্মদিবস"],
  "tgt.basis.route_days": ["route days", "রুটের দিন"],
  "tgt.level.national": ["National", "জাতীয়"],
  "tgt.level.wing": ["Wing", "উইং"],
  "tgt.level.division": ["Division", "বিভাগ"],
  "tgt.level.territory": ["Territory", "টেরিটরি"],
  "tgt.level.house": ["House", "হাউস"],
  "tgt.level.zone": ["Zone", "জোন"],
  "tgt.level.route": ["Route", "রুট"],
  "tgt.drill": ["Open a lower level", "নিচের স্তর খুলুন"],
  "tgt.drill.none": ["No lower level here.", "এখানে নিচের স্তর নেই।"],
  "tgt.up": ["My top area", "আমার শীর্ষ এলাকা"],
  "tgt.zones": ["Zones", "জোনসমূহ"],
  "tgt.col.product": ["Product", "পণ্য"],
  "tgt.col.target": ["Target", "টার্গেট"],
  "tgt.col.achieved": ["Achieved", "অর্জন"],
  "tgt.col.pct": ["Achieved %", "অর্জন %"],
  "tgt.col.tilldate": ["Till-date target", "এখন পর্যন্ত টার্গেট"],
  "tgt.col.tilldate_pct": ["Till-date %", "এখন পর্যন্ত %"],
  "tgt.col.remaining": ["Remaining", "বাকি"],
  "tgt.col.base": ["Base units", "মূল একক"],
  "tgt.unit.pack": ["packets", "প্যাকেট"],
  "tgt.unit.box": ["boxes", "বক্স"],
  "tgt.unit.dozen": ["dozens", "ডজন"],
  "tgt.unit.stick": ["sticks", "শলাকা"],
  "tgt.unit.piece": ["pieces", "পিস"],
  "tgt.empty": ["No target rows for this month and area.", "এই মাস ও এলাকায় কোনো টার্গেট সারি নেই।"],
  "tgt.edit_link": ["Set or upload targets", "টার্গেট নির্ধারণ বা আপলোড"],
  "tgt.forbidden": ["This area is outside your reach.", "এই এলাকা আপনার আওতার বাইরে।"],
  "tgt.edit.title": ["Change one target", "একটি টার্গেট পরিবর্তন"],
  "tgt.edit.intro": ["Check first, then save. The change is audited with your reason; past months cannot be changed.", "আগে যাচাই করুন, তারপর সংরক্ষণ। পরিবর্তন আপনার কারণসহ অডিট হয়; আগের মাস বদলানো যায় না।"],
  "tgt.edit.route": ["Route code", "রুট কোড"],
  "tgt.edit.sku": ["SKU code", "এসকেইউ কোড"],
  "tgt.edit.month": ["Month (YYYY-MM)", "মাস (YYYY-MM)"],
  "tgt.edit.qty": ["Quantity (base units)", "পরিমাণ (বেস একক)"],
  "tgt.edit.check": ["Check", "যাচাই করুন"],
  "tgt.edit.save": ["Save change", "পরিবর্তন সংরক্ষণ"],
  "tgt.edit.ok_new": ["Valid: a new target will be added.", "সঠিক: নতুন টার্গেট যোগ হবে।"],
  "tgt.edit.ok_replace": ["Valid: the stored target will be replaced.", "সঠিক: সংরক্ষিত টার্গেট বদলে যাবে।"],
  "tgt.edit.saved": ["The target was saved.", "টার্গেট সংরক্ষিত হয়েছে।"],
  "tgt.edit.replayed": ["This change was already saved; nothing was doubled.", "এই পরিবর্তন আগেই সংরক্ষিত; কিছু দ্বিগুণ হয়নি।"],
  "tgt.edit.qty_invalid": ["Enter a whole number from 0 to 1,000,000,000.", "০ থেকে ১,০০০,০০০,০০০ এর মধ্যে পূর্ণসংখ্যা লিখুন।"],
  "tgt.edit.fields_required": ["Fill in the route, SKU, month and quantity.", "রুট, এসকেইউ, মাস ও পরিমাণ পূরণ করুন।"],
  "tgt.audit.title": ["Recent changes to targets", "টার্গেটের সাম্প্রতিক পরিবর্তন"],
} as const satisfies Record<string, readonly [string, string]>;

export type TargetsMessageKey = keyof typeof pairs;

function half(i: 0 | 1): Record<TargetsMessageKey, string> {
  return Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<TargetsMessageKey, string>;
}

export const tgtEn = half(0);
export const tgtBn = half(1);
