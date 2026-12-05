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

  "pf.rep.press_get_data": ["Choose the filters and press Get Data to see the report.", "ফিল্টার বেছে «তথ্য দেখুন» চাপলে রিপোর্ট দেখা যাবে।"],

  // Target > Set Target, Target Allocation Report, Target Approve List, Target Revise List
  "pf.tgt.set_intro": [
    "Choose the territory and the month. Press Apply to type the target of each route on screen and save, or download the sample, fill it and upload it. The DMO, the Wing Manager and the Target Portal Owner then approve it.",
    "টেরিটরি ও মাস বাছুন। Apply চাপলে প্রতিটি রুটের টার্গেট স্ক্রিনে লিখে সেভ করা যায়, অথবা স্যাম্পল ডাউনলোড করে পূরণ করে আপলোড করুন। এরপর ডিএমও, উইং ম্যানেজার ও টার্গেট পোর্টাল ওনার অনুমোদন করেন।",
  ],
  "pf.tgt.settings": ["Target Settings", "টার্গেট সেটিংস"],
  "pf.tgt.month": ["Month", "মাস"],
  "pf.tgt.apply": ["Apply", "অ্যাপ্লাই"],
  "pf.tgt.upload_panel": ["Upload Excel Panel Section", "এক্সেল আপলোড প্যানেল"],
  "pf.tgt.download_sample": ["Download Sample", "স্যাম্পল ডাউনলোড"],
  "pf.tgt.upload": ["Upload", "আপলোড"],
  "pf.tgt.rows_refused": ["Nothing was saved. Correct the rows below and send again.", "কিছুই সেভ হয়নি। নিচের সারিগুলো ঠিক করে আবার পাঠান।"],
  "pf.tgt.no_territory": ["No territory is open for you to set a target in this month.", "এই মাসে টার্গেট দেওয়ার জন্য আপনার কোনো টেরিটরি খোলা নেই।"],
  "pf.tgt.returned": ["Returned: {reason}", "ফেরত: {reason}"],
  "pf.tgt.grid_title": ["Route targets: {territory}, {month}", "রুট টার্গেট: {territory}, {month}"],
  "pf.tgt.grid_caption": ["Target of each route and variant", "প্রতিটি রুট ও ভ্যারিয়েন্টের টার্গেট"],
  "pf.tgt.grid_hint": [
    "Type the month target of each route in base units (sticks, pieces, dozens). Under each box: last month target / last month sale. An empty box is no target.",
    "প্রতিটি রুটের মাসিক টার্গেট মূল এককে (শলাকা, পিস, ডজন) লিখুন। প্রতিটি ঘরের নিচে: গত মাসের টার্গেট / গত মাসের বিক্রি। খালি ঘর মানে টার্গেট নেই।",
  ],
  "pf.tgt.grid_empty": ["This territory has no selling route or no product to set a target for.", "এই টেরিটরিতে টার্গেট দেওয়ার মতো বিক্রয় রুট বা পণ্য নেই।"],
  "pf.tgt.grid_failed": ["The route lines could not be read. Try again.", "রুটের লাইনগুলো পড়া যায়নি। আবার চেষ্টা করুন।"],
  "pf.tgt.product_type": ["Product Type", "প্রোডাক্ট টাইপ"],
  "pf.tgt.route": ["Route", "রুট"],
  "pf.tgt.sr": ["SR", "এসআর"],
  "pf.tgt.save": ["Save", "সেভ"],
  "pf.tgt.no_values": ["Type at least one target.", "অন্তত একটি টার্গেট লিখুন।"],
  "pf.tgt.bad_value": ["{route}, {variant}: whole numbers only.", "{route}, {variant}: শুধু পূর্ণ সংখ্যা।"],
  "pf.tgt.report_intro": [
    "The uploaded target of each territory for the month and where its approval stands. Get Excel downloads the same rows.",
    "মাসের প্রতিটি টেরিটরির আপলোড করা টার্গেট এবং তার অনুমোদনের অবস্থা। Get Excel একই সারিগুলো নামায়।",
  ],
  "pf.tgt.get_excel": ["Get Excel", "এক্সেল নিন"],
  "pf.tgt.view": ["View", "ভিউ"],
  "pf.tgt.view_decide": ["View and approve", "দেখে অনুমোদন করুন"],
  "pf.tgt.download": ["Download", "ডাউনলোড"],
  "pf.tgt.approve_intro": [
    "The uploaded targets of the month. View shows the route lines; the DMO, the Wing Manager and the Target Portal Owner approve or reject, each at his own step.",
    "মাসের আপলোড করা টার্গেট। View-তে রুটের লাইন দেখা যায়; ডিএমও, উইং ম্যানেজার ও টার্গেট পোর্টাল ওনার নিজ নিজ ধাপে অনুমোদন বা বাতিল করেন।",
  ],
  "pf.tgt.approve_empty": ["No target has been uploaded in your area for this month.", "এই মাসে আপনার এলাকায় কোনো টার্গেট আপলোড হয়নি।"],
  "pf.tgt.col.name": ["Target Name", "টার্গেট নেম"],
  "pf.tgt.col.target_type": ["Target Type", "টার্গেট টাইপ"],
  "pf.tgt.col.start": ["Start Date", "স্টার্ট ডেট"],
  "pf.tgt.col.end": ["End Date", "এন্ড ডেট"],
  "pf.tgt.col.approval": ["Approval Status", "অ্যাপ্রুভাল স্ট্যাটাস"],
  "pf.tgt.col.dmo": ["DMO Status", "ডিএমও স্ট্যাটাস"],
  "pf.tgt.col.wm": ["WM Status", "ডব্লিউএম স্ট্যাটাস"],
  "pf.tgt.col.action": ["Action", "অ্যাকশন"],
  "pf.tgt.all_products": ["All", "সব"],
  "pf.tgt.route_wise": ["Route Wise", "রুট ওয়াইজ"],
  "pf.tgt.st.pending_1": ["DMO approval pending", "ডিএমও অনুমোদনের অপেক্ষায়"],
  "pf.tgt.st.pending_2": ["WMO approval pending", "ডব্লিউএমও অনুমোদনের অপেক্ষায়"],
  "pf.tgt.st.pending_3": ["National approval pending", "ন্যাশনাল অনুমোদনের অপেক্ষায়"],
  "pf.tgt.st.pending_n": ["Approval pending", "অনুমোদনের অপেক্ষায়"],
  "pf.tgt.st.approved": ["Approved", "অনুমোদিত"],
  "pf.tgt.st.rejected": ["Rejected", "বাতিল"],
  "pf.tgt.st.superseded": ["Replaced by a newer upload", "নতুন আপলোডে প্রতিস্থাপিত"],
  "pf.tgt.st.not_uploaded": ["Not uploaded", "আপলোড হয়নি"],
  "pf.tgt.detail_status": ["{status}. {lines} lines, {total} base units in total.", "{status}। {lines} লাইন, মোট {total} মূল একক।"],
  "pf.tgt.lines_caption": ["Route lines of the target", "টার্গেটের রুট লাইন"],
  "pf.tgt.no_lines": ["This upload has no open line to show.", "এই আপলোডে দেখানোর মতো কোনো খোলা লাইন নেই।"],
  "pf.tgt.line.route_code": ["Route Code", "রুট কোড"],
  "pf.tgt.line.route_name": ["Route Name", "রুটের নাম"],
  "pf.tgt.line.variant": ["Variant", "ভ্যারিয়েন্ট"],
  "pf.tgt.line.category": ["Category", "ক্যাটাগরি"],
  "pf.tgt.line.unit": ["Unit", "একক"],
  "pf.tgt.line.last_target": ["Last Month Target", "গত মাসের টার্গেট"],
  "pf.tgt.line.last_sale": ["Last Month Sale", "গত মাসের বিক্রি"],
  "pf.tgt.line.new_target": ["New Month Target", "নতুন মাসের টার্গেট"],
  "pf.tgt.line.growth": ["Growth %", "প্রবৃদ্ধি %"],
  "pf.tgt.approve": ["Approve", "অনুমোদন"],
  "pf.tgt.reject": ["Reject", "বাতিল"],
  "pf.tgt.reject_reason": ["Reason, needed only to reject (10 to 500 characters)", "কারণ, শুধু বাতিল করতে লাগে (১০ থেকে ৫০০ অক্ষর)"],
  "pf.tgt.reason_short": ["To reject, write a reason of at least 10 characters.", "বাতিল করতে কমপক্ষে ১০ অক্ষরের কারণ লিখুন।"],
  "pf.tgt.approved_ok": ["Approved.", "অনুমোদিত হয়েছে।"],
  "pf.tgt.rejected_ok": ["Rejected. The target went back to the TSO with your reason.", "বাতিল হয়েছে। আপনার কারণসহ টার্গেট টিএসওর কাছে ফেরত গেছে।"],
  "pf.tgt.revise_intro": ["The revisions of the wing, division, territory and zone targets of the month.", "মাসের উইং, ডিভিশন, টেরিটরি ও জোন টার্গেটের সংশোধনগুলো।"],
  "pf.tgt.revise_empty": ["No target revision for this month.", "এই মাসে কোনো টার্গেট সংশোধন নেই।"],
} as const satisfies Record<string, readonly [string, string]>;

export type PortalMessageKey = keyof typeof pairs;

function half(i: 0 | 1): Record<PortalMessageKey, string> {
  return Object.fromEntries(Object.entries(pairs).map(([k, v]) => [k, v[i]])) as Record<PortalMessageKey, string>;
}

export const pfEn = half(0);
export const pfBn = half(1);
