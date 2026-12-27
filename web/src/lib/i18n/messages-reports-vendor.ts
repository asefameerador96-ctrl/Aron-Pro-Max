// Words of the report filters as the current portal writes them (lane portal-parity, D-PORTAL-PARITY-05). Each key holds [English, Bangla].
// Server components read this file through `tv` and hand the text down as props, so none of it is in the JavaScript a dashboard loads.
import type { Locale } from "./types";

const pairs = {
  "rv.category": ["Category", "ক্যাটাগরি"],
  "rv.product_type": ["Product Type", "প্রোডাক্ট টাইপ"],
  "rv.product_type.category": ["Category", "ক্যাটাগরি"],
  "rv.product_type.segment": ["Segment", "সেগমেন্ট"],
  "rv.product_type.brand": ["Brand", "ব্র্যান্ড"],
  "rv.product_type.variant": ["Variant", "ভ্যারিয়েন্ট"],
  "rv.product_type.sku": ["SKU", "এসকেইউ"],
  "rv.active_status": ["Active Status", "সক্রিয় অবস্থা"],
  "rv.active_status.all": ["All", "সব"],
  "rv.active_status.active": ["Currently Active", "বর্তমানে সক্রিয়"],
  "rv.location.house": ["Distribution House", "ডিস্ট্রিবিউশন হাউস"],
  "rv.group.total": ["Total", "মোট"],
  "rv.group.day": ["By Day", "দিন অনুযায়ী"],
  "rv.group.week": ["By Week", "সপ্তাহ অনুযায়ী"],
  "rv.group.month": ["By Month", "মাস অনুযায়ী"],
  "rv.group.year": ["By Year", "বছর অনুযায়ী"],
  "rv.std_memo_type": ["Report Type", "রিপোর্টের ধরন"],
  "rv.std_memo_type.std_memo": ["STD MEMO", "এসটিডি ও মেমো"],
  "rv.std_memo_type.std": ["STD", "এসটিডি"],
  "rv.std_memo_type.memo": ["MEMO", "মেমো"],
  "rv.select_status": ["Select Status", "অবস্থা নির্বাচন করুন"],
  "rv.export_excel": ["Export Excel", "এক্সেল নিন"],
  "rv.std_criteria": ["STD Criteria ('000)", "এসটিডি শর্ত ('০০০)"],
  "rv.memo_criteria": ["Memo Criteria", "মেমো শর্ত"],
  "rv.outlet_code": ["Outlet Code", "আউটলেট কোড"],
  "rv.select_month": ["Select month", "মাস নির্বাচন করুন"],
  "rv.sort_by": ["Sort", "সাজান"],
  "rv.outlet_type": ["Outlet Type", "আউটলেটের ধরন"],
  "rv.select_outlet_type": ["Select Outlet Type", "আউটলেটের ধরন নির্বাচন করুন"],
  "rv.report_category": ["Report Category", "রিপোর্টের ধরন"],
  "rv.select_campaign": ["Select Campaign", "ক্যাম্পেইন নির্বাচন করুন"],
  "rv.date_range": ["Date Range", "তারিখের পরিসর"],
  "rv.select_category": ["Select Category", "ক্যাটাগরি নির্বাচন করুন"],
  "rv.sub_channel": ["Sub Channel", "সাব চ্যানেল"],
  "rv.enter_outlet_code": ["Enter Outlet Code", "আউটলেট কোড লিখুন"],
  "rv.date": ["Date", "তারিখ"],
  "rv.location_level": ["Location Level", "লোকেশন লেভেল"],
  "rv.total": ["Total", "মোট"],
  "rv.grades": ["Legend — What A, B, C and D Mean", "নির্দেশিকা — A, B, C ও D-এর অর্থ"],
  "rv.grade.a": [">=100% Achievement", "১০০% বা বেশি অর্জন"],
  "rv.grade.b": ["90% - <100% Achievement", "৯০% থেকে ১০০%-এর কম অর্জন"],
  "rv.grade.c": ["80% - <90% Achievement", "৮০% থেকে ৯০%-এর কম অর্জন"],
  "rv.grade.d": ["Below 80% Achievement", "৮০%-এর কম অর্জন"],
  "rv.products": ["Select Products", "পণ্য নির্বাচন করুন"],
} satisfies Record<string, readonly [string, string]>;

export type TvKey = keyof typeof pairs;

export const tv = (locale: Locale, key: TvKey): string => pairs[key][locale === "bn" ? 1 : 0];
