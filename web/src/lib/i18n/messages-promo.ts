// Strings of the promotion report page (lane portal-promo-report, contract 1.30.0). [English, Bangla] pairs; messages-en.ts and messages-bn.ts spread the
// halves (tests/i18n.test.ts checks parity). Keys sit under `promo.`; `menu.promotions` is the only other.
const pairs = {
  "menu.promotions": ["Promotions", "প্রমোশন"],
  "promo.title": ["Promotions applied", "প্রয়োগ হওয়া প্রমোশন"],
  "promo.intro": ["The discounts and free goods the phones priced on memos, within your own reach. Voided and replaced memos are not counted.", "মেমোতে ফোন যে ছাড় ও বিনামূল্যের পণ্য হিসাব করেছে, আপনার নিজের আওতার মধ্যে। বাতিল ও বদলে যাওয়া মেমো গণনায় নেই।"],
  "promo.from": ["Start date", "শুরুর তারিখ"],
  "promo.to": ["End date", "শেষ তারিখ"],
  "promo.offer": ["Programme number", "কর্মসূচি নম্বর"],
  "promo.apply": ["Show", "দেখান"],
  "promo.reset": ["Reset", "রিসেট"],
  "promo.range_order": ["The end date is before the start date.", "শেষ তারিখ শুরুর তারিখের আগে।"],
  "promo.range_long": ["Choose at most {n} days.", "সর্বোচ্চ {n} দিন বেছে নিন।"],
  "promo.node": ["Area", "এলাকা"],
  "promo.level.national": ["National", "জাতীয়"],
  "promo.level.wing": ["Wing", "উইং"],
  "promo.level.division": ["Division", "বিভাগ"],
  "promo.level.territory": ["Territory", "টেরিটরি"],
  "promo.level.house": ["House", "হাউস"],
  "promo.level.zone": ["Zone", "জোন"],
  "promo.level.route": ["Route", "রুট"],
  "promo.up": ["My top area", "আমার শীর্ষ এলাকা"],
  "promo.drill": ["Open a lower level", "নিচের স্তর খুলুন"],
  "promo.drill.none": ["No lower level here.", "এখানে নিচের স্তর নেই।"],
  "promo.group": ["Group by", "দলবদ্ধ করুন"],
  "promo.group.offer": ["Programme", "কর্মসূচি"],
  "promo.group.day": ["Day", "দিন"],
  "promo.group.route": ["Route", "রুট"],
  "promo.totals": ["Totals", "মোট"],
  "promo.t.memos": ["Memos", "মেমো"],
  "promo.t.rows": ["Applied rows", "প্রয়োগ হওয়া সারি"],
  "promo.t.discount": ["Discount value", "ছাড়ের মূল্য"],
  "promo.t.free_qty": ["Free goods (base units)", "বিনামূল্যের পণ্য (মূল একক)"],
  "promo.t.free_value": ["Free goods at list price", "তালিকা দামে বিনামূল্যের পণ্য"],
  "promo.memo_note": ["A memo with two programmes counts in both rows, so the rows can add up to more memos than the total.", "দুটি কর্মসূচিযুক্ত মেমো দুই সারিতেই গণনা হয়, তাই সারির মেমো মোটের চেয়ে বেশি হতে পারে।"],
  "promo.flags": ["Memos held or flagged", "আটকানো বা ফ্ল্যাগ করা মেমো"],
  "promo.flag.promo_mismatch": ["Discount does not match the programme", "ছাড় কর্মসূচির সাথে মিলছে না"],
  "promo.flag.promo_not_applied": ["Programme not applied", "কর্মসূচি প্রয়োগ হয়নি"],
  "promo.flag.promo_incomplete": ["Programme data incomplete", "কর্মসূচির তথ্য অসম্পূর্ণ"],
  "promo.flags_hidden": ["Flag counts are not shown for a brand view.", "ব্র্যান্ড দৃশ্যে ফ্ল্যাগের সংখ্যা দেখানো হয় না।"],
  "promo.col.offer": ["Programme", "কর্মসূচি"],
  "promo.col.day": ["Day", "দিন"],
  "promo.col.route": ["Route", "রুট"],
  "promo.route_n": ["Route {n}", "রুট {n}"],
  "promo.empty": ["No promotion was applied in this range and area.", "এই সময়ে ও এলাকায় কোনো প্রমোশন প্রয়োগ হয়নি।"],
  "promo.next": ["Next page", "পরের পাতা"],
  "promo.first": ["First page", "প্রথম পাতা"],
  "promo.as_of": ["As of {time}", "{time} পর্যন্ত"],
} as const satisfies Record<string, readonly [string, string]>;

export type PromoMessageKey = keyof typeof pairs;

function half(i: 0 | 1): Record<PromoMessageKey, string> {
  return Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<PromoMessageKey, string>;
}

export const promoEn = half(0);
export const promoBn = half(1);
