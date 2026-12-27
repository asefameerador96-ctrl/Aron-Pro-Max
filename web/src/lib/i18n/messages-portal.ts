// Strings of lane portal-familiarity (the vendor portal's menu, names, filters and steps). Each key holds [English, Bangla] so
// the two catalogues cannot drift; `pfEn` and `pfBn` are spread into messages-en.ts and messages-bn.ts. The vendor portal is
// English only: menu names in Bangla are the same names in Bangla letters, so a user finds the name he knows in either language.
const pairs = {
  "pf.nav.qc": ["QC", "কিউসি"],
  "pf.nav.data_entry": ["Data Entry", "ডেটা এন্ট্রি"],
  "pf.nav.target": ["Target", "টার্গেট"],
  "pf.nav.supervisory": ["Supervisory Module", "সুপারভাইজরি মডিউল"],
  "pf.nav.astha_gift": ["Astha Gift Panel", "আস্থা গিফট প্যানেল"],
  "pf.nav.route_bsr_cpr": ["Route wise BSR & CPR Report", "রুট ওয়াইজ বিএসআর ও সিপিআর রিপোর্ট"],
  "pf.nav.more_reports": ["More reports", "আরও রিপোর্ট"],
  "pf.nav.more": ["More", "আরও"],
  "pf.menu.set_target": ["Set Target", "সেট টার্গেট"],
  "pf.menu.target_approve": ["Target Approve List", "টার্গেট অ্যাপ্রুভ লিস্ট"],
  "pf.menu.target_revise": ["Target Revise List", "টার্গেট রিভাইজ লিস্ট"],

  "pf.user_menu": ["User menu: {who}", "ইউজার মেনু: {who}"],

  "pf.geo.wing": ["Wing", "উইং"],
  "pf.geo.division": ["Division", "ডিভিশন"],
  "pf.geo.territory": ["Territory", "টেরিটরি"],
  "pf.geo.house": ["House", "হাউস"],
  "pf.geo.zone": ["Zone", "জোন"],
  "pf.geo.route": ["Route", "রুট"],
  "pf.geo.route_hint": ["Choose 1 to {n} zones first", "আগে ১ থেকে {n}টি জোন বাছুন"],
  "pf.geo.route_failed": ["Routes could not be read", "রুট পড়া যায়নি"],

  "pf.rep.error_title": ["Error!", "ত্রুটি!"],
  "pf.rep.ok": ["Ok", "ঠিক আছে"],
  "pf.rep.download_report": ["Download Report", "রিপোর্ট ডাউনলোড"],
  "pf.title.route_std": ["Route Wise Live STD Report", "রুট অনুযায়ী লাইভ এসটিডি রিপোর্ট"],
  "pf.title.free_sample": ["Sample Entry Report", "স্যাম্পল এন্ট্রি রিপোর্ট"],
  "pf.title.tso_top_sheet": ["Top Sheet Day-End Performance Report", "টপ শিট দিন শেষের পারফরম্যান্স রিপোর্ট"],
  "pf.title.download_upload_log": ["Download Upload Log Report", "ডাউনলোড আপলোড লগ রিপোর্ট"],
  "pf.title.astha_gift_choice": ["Astha Gift Choice", "আস্থা গিফট চয়েস"],
  "pf.title.products_tree": ["Browse Products Tree", "পণ্যের ট্রি দেখুন"],
  "pf.title.tso_sr_daily": ["TSO SR Daily Dashboard Report", "টিএসও এসআর ডেইলি ড্যাশবোর্ড রিপোর্ট"],
  "pf.menu.tracking_by_route": ["Daily Tracking by Route", "রুট অনুযায়ী ডেইলি ট্র্যাকিং"],
  "pf.title.credentials": ["Change Password", "পাসওয়ার্ড পরিবর্তন"],
  "pf.title.tutorial": ["Tutorial Manual List", "টিউটোরিয়াল ম্যানুয়াল তালিকা"],
  "pf.routes.zone": ["Zone", "জোন"],
  "pf.routes.code": ["Route ID", "রুট আইডি"],
  "pf.routes.sr": ["Assigned SR", "নির্ধারিত এসআর"],
  "pf.routes.amo": ["Assigned AMO", "নির্ধারিত এএমও"],
  "pf.products.category": ["Category Name", "ক্যাটাগরির নাম"],
  "pf.products.segment": ["Segment Name", "সেগমেন্টের নাম"],
  "pf.products.brand": ["Brand Name", "ব্র্যান্ডের নাম"],
  "pf.products.variant": ["Variant Name", "ভ্যারিয়েন্টের নাম"],
  "pf.tree.expand": ["Expand", "খুলুন"],
  "pf.tree.collapse": ["Collapse", "বন্ধ করুন"],
  "pf.tutorial.sl": ["SL", "ক্রম"],
  "pf.tutorial.manual": ["Manual", "ম্যানুয়াল"],
  "pf.tutorial.action": ["Action", "অ্যাকশন"],
  "pf.tutorial.download": ["Download", "ডাউনলোড"],
  "pf.tutorial.watch": ["Watch", "দেখুন"],
  "pf.rep.date_range": ["Choose Date Range", "তারিখ বাছুন"],
  "pf.rep.start_date": ["Start date", "শুরুর তারিখ"],
  "pf.rep.end_date": ["End date", "শেষের তারিখ"],
  "pf.rep.open_calendar": ["Open the calendar", "ক্যালেন্ডার খুলুন"],
  "pf.rep.prev_year": ["Previous year", "আগের বছর"],
  "pf.rep.next_year": ["Next year", "পরের বছর"],
  "pf.rep.prev_month": ["Previous month", "আগের মাস"],
  "pf.rep.next_month": ["Next month", "পরের মাস"],
  "pf.rep.press_get_data": ["Choose the filters and press Get Data to see the report.", "ফিল্টার বেছে «তথ্য দেখুন» চাপলে রিপোর্ট দেখা যাবে।"],

  // Target > Set Target, Target Allocation Report, Target Approve List, Target Revise List
  "pf.title.target_set": ["Target Settings", "টার্গেট সেটিংস"],
  "pf.title.target_approve": ["Target Approval Panel", "টার্গেট অ্যাপ্রুভাল প্যানেল"],
  "pf.title.target_revise": ["Target Revise Panel", "টার্গেট রিভাইজ প্যানেল"],
  "pf.title.target_report": ["Report Target Allocation", "রিপোর্ট টার্গেট অ্যালোকেশন"],
} as const satisfies Record<string, readonly [string, string]>;

export type PortalMessageKey = keyof typeof pairs;

function half(i: 0 | 1): Record<PortalMessageKey, string> {
  return Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<PortalMessageKey, string>;
}

export const pfEn = half(0);
export const pfBn = half(1);
