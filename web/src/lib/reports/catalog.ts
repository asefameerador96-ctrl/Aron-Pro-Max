// The web report pages (docs/evidence/manuals, minus the deferred programmes of docs/27). One entry per backlog row;
// the page, filters, export and PII gating are the same engine for all of them, so a report is data, not code.
import type { Role, Schemas } from "@/contract/types";
import { WEB_ROLES, type RoleList } from "@/lib/auth/roles";
import type { MessageKey } from "@/lib/i18n";

export type ReportKey = Schemas["ReportKey"];
/** The filters a report names in the contract, and the choice only the STD Memo page draws (contract 1.72.0, a query field). */
export type FilterId = Schemas["ReportDefinition"]["filters"][number] | "std_memo_type";

export type ReportArea = "sales" | "field_force" | "outlet" | "day_control" | "geo" | "finance" | "ops";

export interface WebReport {
  /** Backlog row this page satisfies. */
  row: string;
  /** URL segment: /reports/<slug>. */
  slug: string;
  key: ReportKey;
  titleKey: MessageKey;
  area: ReportArea;
  /** Filters shown (a subset of what the server's registry honours; the server stays the authority). */
  filters: readonly FilterId[];
  /** Roles that see it in the menu; the server still decides what rows come back. */
  roles?: RoleList;
  /** One-day report (a single `date`) rather than a from/to range. */
  singleDate?: boolean;
  /** The filter box stands on the grey page without a card, its last field and its button on one line (the TSO SR Daily Dashboard Report). */
  boxOnly?: boolean;
  /** The current portal draws the filter box straight on the grey page, without the white card. */
  bare?: boolean;
  /** How far the white card runs, as measured on the current portal: "full" from the menu to the edge, "mid" 6 px short of both. Default 16 px short. */
  cardWidth?: "full" | "mid";
  /** The white card reaches the bottom of the window (Route wise STD, Match Box). */
  cardTall?: boolean;
  /** Pages whose buttons have another green or blue on the current portal. */
  shades?: { data?: "2"; excel?: "2" | "export" };
  /** The period is one month (the GIGO Report). */
  monthPicker?: boolean;
  /** Reports of one vendor workbook share a family: the page shows tabs for every sheet (SR Efficiency, AIR). */
  family?: string;
  /** false = reachable by link and tab only, not a menu entry of its own (the other sheets of a family). Default true. */
  menu?: boolean;
  /** The report offers a print view (DS-RRS, F-WEB-053). */
  print?: boolean;
  /** Default grouping when the report supports it. */
  grouping?: "total" | "day";
  /** Exports are allowed. Defaults to true; every export is a server-logged `xlsx` call. */
  excel?: boolean;
  /** The report offers "Download PDF" (an export job, always 202). */
  pdf?: boolean;
  /** Show one table per distinct value of this column (QC: Market and Warehouse apart). */
  splitBy?: string;
  /** Link a cell to another report filtered by an id carried in the row (DSS: route to outlet-wise sales). */
  drill?: { column: string; idColumn: string; to: string; param: "route" | "zone" | "territory" };
  /** A bar chart over two columns, drawn only when both exist in the result (histograms and trends). */
  chart?: { label: string; value: string };
  /** The geo-validation summary strip (mock, suspicious and force-sale counts) above the table. */
  geoStrip?: boolean;
  /** The one-file workbook this sheet belongs to (contract 1.66.0): the page offers it as a second Excel download, always an export job. */
  workbook?: ReportKey;
  /** The location levels the report honours (the `location` filter offers only these; the server refuses any other). */
  locations?: readonly LocationLevel[];
  // ---- lane national-reports (contract 1.68.0): the national pages as the vendor portal draws them ----
  /** The heading of the page when it differs from the menu name (the vendor's menu and page titles are not always the same words). */
  pageTitleKey?: MessageKey;
  /** The campaign / programme pick-list: data-driven (`report-pick-list`), the first option is the default unless `none`. */
  campaign?: { list: PickListName; label: MessageKey; none?: boolean };
  /** Filters and "Get Excel" only: no on-screen table, no Get Data button. An empty export says so on the page instead of handing out an empty file. */
  excelOnly?: boolean;
  /** The buttons of the filter box when they are not "Get Data" and "Get Excel": Get Excel alone, Get Data alone, or one "Download Report" (D-PORTAL-PARITY-02).
   *  A page without Get Data still draws its table for a link that asks for it (`run=1`: a drill, a sheet tab). */
  buttons?: "excel" | "data" | "download";
  /** Footer of the table: "1-10 of N items" with a size changer, "1-10 of N" with a size changer, or page numbers only (10 a page). */
  pager?: "items" | "count" | "pages";
  /** A paged report that finds nothing says so in the Error box, not in an empty table (the pages with a product filter group). */
  emptyBox?: boolean;
  /** A report without a pager that finds nothing: its headings over "No Data" (`table`) or a sentence on a white panel (`text`), and no Error box. */
  empty?: "table" | "text";
  /** A plain list: no filter box, read as the page opens, "Export Excel" above it; `size` a page in the order of the `sort` column (Browse SKUs). */
  openList?: { size: 20; sort: string };
  /** Rows on the one page of a report the current portal draws without a pager. */
  size?: 500;
  /** STD Memo: the Classification Type field (Total, Channel, Sub Channel) before the Report Type. */
  classification?: boolean;
  /** The page title again above the table. */
  heading?: boolean;
  /** The file name comes from the server (its sheet layout carries the vendor name with the campaign, location or promotion in it). */
  serverFileName?: boolean;
  /** The location filter has no "All": it opens on this level. */
  locationDefault?: LocationLevel;
  /** The two by-outlet reports: the product group and the sub channels come before the dates, five fields to a row, and Active Status is the outlet's (docs/reports/03). */
  outletGroup?: boolean;
  /** The filter box and the table stand as two cards on the grey page, 10 rows a page, every heading sorts. */
  cards?: boolean;
  /** With `cards`: the headings do not sort and the rows are low. */
  plainHead?: boolean;
  /** The product list is "Total" and the brands; it opens on Total (Top Sheet). */
  brandChoice?: boolean;
  /** The period opens on the first of the current month up to today. */
  monthToDate?: boolean;
  /** The legend of the grades A to D above the table. */
  grades?: boolean;
  /** Discount Report controls: Category (first real category by default), Promotion pick-list, Location Type, Date Grouping (By Date / Total). */
  discount?: boolean;
  /** Astha Report controls: Year, Quarter, Month (multi-select) and Report Type; they set the period. */
  astha?: boolean;
  /** Browse Retailer: nothing loads until a button is pressed; "Outlet Count" draws a closable alert with the count and no table. */
  outletCount?: boolean;
  /** A header search on every column (not the action column): sent as `column_filters`. */
  headerSearch?: boolean;
  /** The last column is an action: a pencil that opens the Edit Retailer page of the row. */
  editAction?: boolean;
}

export type PickListName = NonNullable<Schemas["ReportQuery"]["pick_list"]>;

export type LocationLevel = NonNullable<Schemas["ReportQuery"]["location"]>;


/** Roles of the geo and call reports: the report roles without BRAND (see the entries below). */
const GEO_ROLES: RoleList = WEB_ROLES.filter((r) => r !== "SUPPORT" && r !== "BRAND");
/** Roles that may open report pages at all (the server's own ACL narrows further). */
export const REPORT_ROLES: RoleList = WEB_ROLES.filter((r) => r !== "SUPPORT"); // the server answers SUPPORT 403 on every report (AZ-2)
/** The reports that are not product-by-brand reads: a BRAND user is refused by the server (docs/34 s1), so its menu does not show them either. */
const NO_BRAND: RoleList = REPORT_ROLES.filter((r) => r !== "BRAND");

const RANGE = ["period", "geo"] as const satisfies readonly FilterId[];
/** The product filter group of the current portal: Category, Product Type, Active Status, Select Products (drawn by ProductGroup when a report has all four). */
const PRODUCT_GROUP = ["category", "product_type", "active_status", "products"] as const satisfies readonly FilterId[];
const DAY = ["period", "geo"] as const satisfies readonly FilterId[];

// Lane portal-familiarity (D-PORTAL-FAM-06): one menu entry per vendor report name. Where two layouts answered to one name, the layout built from the
// owner's report documents carries the vendor name in the menu and the older one has `menu: false` (still reachable by its link, never deleted).
export const WEB_REPORTS: readonly WebReport[] = [
  { row: "F-WEB-002", slug: "retailers", key: "retailer-list", titleKey: "report.retailers", area: "outlet", filters: ["geo", "active_status", "sub_channels", "category", "outlet_code"], menu: false },
  // lane national-reports: Browse Retailer as the vendor draws it (Outlets: 25 columns, header search, Outlet Count, the pencil to Edit Retailer)
  { row: "NAT-07", slug: "browse-retailer", key: "browse-retailer", titleKey: "natrep.browse_retailer", pageTitleKey: "natrep.browse_retailer.page", area: "outlet", filters: ["geo", "column_filters"], roles: NO_BRAND, pager: "count", outletCount: true, headerSearch: true, editAction: true, bare: true },
  { row: "F-WEB-008", slug: "skus", key: "sku-list", titleKey: "report.skus", area: "sales", filters: [], openList: { size: 20, sort: "sort" }, pager: "pages" },
  { row: "F-WEB-011", slug: "task-planner", key: "task-planner", titleKey: "report.task_planner", area: "field_force", filters: [...DAY, "outlet_code"], singleDate: true, buttons: "data", bare: true }, // tso-manual W1 (XA-03): the server's outlet code filter
  { row: "F-WEB-012", slug: "geo-capture", key: "by-route-geo-capture", titleKey: "report.geo_capture", area: "geo", filters: ["geo"], menu: false },
  { row: "F-WEB-013", slug: "std-memo", key: "std-memo", titleKey: "report.std_memo", area: "sales", filters: ["period", "geo", "category", "product_type", "products", "date_grouping", "std_criteria", "memo_criteria", "field_force_type"], grouping: "total", menu: false },
  { row: "F-WEB-014", slug: "sr-efficiency", key: "sr-efficiency", titleKey: "report.sr_efficiency", area: "field_force", filters: [...RANGE, "field_force_type"], menu: false },
  { row: "F-WEB-015", slug: "route-std", cardTall: true, key: "route-std-live", titleKey: "report.route_std", pageTitleKey: "pf.title.route_std", area: "sales", filters: [...RANGE, ...PRODUCT_GROUP], roles: NO_BRAND, pager: "pages", emptyBox: true },
  { row: "F-WEB-016", slug: "data-entry-log", key: "data-entry-log", titleKey: "report.data_entry_log", area: "ops", filters: DAY, singleDate: true, menu: false },
  { row: "F-WEB-017", slug: "final-submit-log", key: "final-submit-log", titleKey: "report.final_submit_log", area: "day_control", filters: DAY, singleDate: true, menu: false },
  { row: "F-WEB-018", slug: "cpr-bsr", key: "route-bsr-cpr", titleKey: "report.cpr_bsr", area: "sales", filters: [...RANGE, "category"], menu: false },
  { row: "F-WEB-019", slug: "by-outlet", key: "by-outlet", titleKey: "report.by_outlet", area: "outlet", filters: [...RANGE, "category", "product_type", "active_status", "sub_channels", "outlet_code"], menu: false },
  { row: "F-WEB-021", slug: "gigo", cardWidth: "full", key: "gigo-workbook", titleKey: "report.gigo", area: "field_force", filters: DAY, monthPicker: true, excelOnly: true, roles: NO_BRAND },
  { row: "F-WEB-028V", slug: "tso-sr-daily", key: "tso-sr-daily-workbook", titleKey: "menu.tso_daily_tracking", pageTitleKey: "pf.title.tso_sr_daily", area: "field_force", filters: DAY, singleDate: true, excelOnly: true, boxOnly: true, roles: NO_BRAND },
  { row: "F-WEB-021A", slug: "gigo-attendance", key: "gigo", titleKey: "report.gigo_attendance", area: "field_force", filters: DAY, singleDate: true },
  { row: "F-WEB-024", slug: "by-outlet-by-day", key: "by-outlet-by-day", titleKey: "report.by_outlet_by_day", area: "outlet", filters: ["geo", ...PRODUCT_GROUP, "sub_channels", "period", "outlet_code"], buttons: "download", serverFileName: true, outletGroup: true },
  { row: "F-WEB-025", slug: "online-offline", key: "online-offline", titleKey: "report.online_offline", area: "ops", filters: RANGE, menu: false },
  { row: "F-WEB-026", slug: "free-sample", shades: { data: "2", excel: "export" }, key: "free-sample", titleKey: "report.free_sample", pageTitleKey: "pf.title.free_sample", area: "sales", filters: RANGE, size: 500, empty: "text", heading: true, bare: true },
  { row: "F-WEB-027", slug: "tso-top-sheet", key: "tso-top-sheet", titleKey: "report.tso_top_sheet", pageTitleKey: "pf.title.tso_top_sheet", area: "field_force", filters: ["geo", "products", "location", "period"], locations: ["wing", "division", "territory", "zone", "route"], locationDefault: "route", brandChoice: true, monthToDate: true, grades: true, size: 500 },
  { row: "F-WEB-031", slug: "sr-outlets", key: "sr-outlets", titleKey: "report.sr_outlets", area: "outlet", filters: RANGE },
  { row: "F-WEB-036", slug: "leaderboard", key: "leaderboard", titleKey: "report.leaderboard", area: "field_force", filters: ["period", "geo", "product_type", "location"], menu: false },
  { row: "F-WEB-044", slug: "suspicious-location", key: "suspicious-location", titleKey: "report.suspicious_location", area: "geo", filters: [...RANGE, "date_grouping"], grouping: "day", geoStrip: true, chart: { label: "business_date", value: "suspicious" } },
  { row: "F-WEB-053", slug: "ds-rrs", key: "ds-rrs", titleKey: "report.ds_rrs", area: "finance", filters: DAY, singleDate: true, print: true },
  { row: "F-WEB-054", slug: "amo-call", key: "amo-call", titleKey: "report.amo_call", area: "field_force", filters: [...RANGE, "field_force_type", "user_id", "report_type", "report_by"] },
  // WEB-S-23 (D-WEBPORTAL-15): the vendor DSS layout, one row per route with a column per product and the Total and outlet-class rows, under the DSS menu name.
  { row: "WEB-S-23", slug: "dss-by-route", key: "dss-by-route", titleKey: "report.dss_by_route", area: "sales", filters: [...DAY, "category", "product_type", "products"], singleDate: true },
  { row: "F-WEB-055", slug: "dss", key: "dss", titleKey: "report.dss", area: "sales", filters: [...RANGE, "category", "products", "sub_channels", "location"], menu: false },
  { row: "F-WEB-056", slug: "route-memo", key: "route-memo", titleKey: "report.route_memo", area: "sales", filters: [...RANGE, "category", "products"] },
  { row: "F-WEB-061", slug: "qc", key: "qc-report", titleKey: "report.qc", area: "ops", filters: [...RANGE, "qc_source"], pdf: true, splitBy: "source" },
  { row: "F-WEB-062", slug: "route-qc", key: "route-qc", titleKey: "report.route_qc", area: "ops", filters: [...RANGE, "qc_source"] },
  { row: "F-WEB-064", slug: "memo-number-gaps", key: "memo-number-gaps", titleKey: "report.memo_gaps", area: "ops", filters: RANGE },
  { row: "F-WEB-067", slug: "geofence-calibration", key: "geofence-calibration", titleKey: "report.geofence_calibration", area: "geo", filters: RANGE, chart: { label: "distance_band_m", value: "visits" } },
  // lane reports-sales (docs/reports/02, 03, 07, 11, D-REPORTS-SALES-01): wide reports, the column list follows the product level; the server refuses BRAND on all five
  { row: "RS-02", slug: "std-memo-by-route", cardWidth: "full", key: "std-memo-by-route", titleKey: "report.std_memo_by_route", area: "sales", filters: [...RANGE, "location", "date_grouping", ...PRODUCT_GROUP, "std_memo_type"], locations: ["wing", "division", "territory", "house", "zone", "route"], locationDefault: "wing", grouping: "total", buttons: "excel", classification: true },
  { row: "RS-03", slug: "by-outlet-product", key: "by-outlet-product", titleKey: "report.by_outlet_product", area: "outlet", filters: ["geo", ...PRODUCT_GROUP, "sub_channels", "std_memo_type", "period", "std_criteria", "memo_criteria", "outlet_code"], buttons: "download", serverFileName: true, outletGroup: true },
  { row: "RS-07", slug: "cpr-bsr-by-route", key: "cpr-bsr-by-route", titleKey: "report.cpr_bsr_by_route", area: "sales", filters: [...RANGE, ...PRODUCT_GROUP, "location"], locations: ["route", "zone", "territory", "division", "wing"], locationDefault: "route", pager: "pages", emptyBox: true },
  { row: "RS-11A", slug: "online-offline-sales", key: "online-offline-sales", titleKey: "report.online_offline_sales", area: "ops", filters: RANGE, buttons: "excel", family: "online-offline", workbook: "online-offline-workbook" },
  { row: "RS-11B", slug: "online-offline-calls", key: "online-offline-calls", titleKey: "report.online_offline_calls", area: "ops", filters: [...RANGE, "location"], family: "online-offline", menu: false, workbook: "online-offline-workbook" },
  // tso-manual W1 (XA-02, R-F-12): the TSO's visit plans with the two answers of the retailer questionnaire and the delegated task
  { row: "XA-02", slug: "tso-visit-log", key: "tso-visit-log", titleKey: "tsoman.report.tso_visit_log", area: "field_force", filters: RANGE },
  // reports-geo (docs/reports/01, 10, 12; contract 1.42.0). Outlet-level call facts cannot be cut by brand, so the BRAND level is not offered them (the server answers 403).
  { row: "GEO-01", slug: "geo-progression", key: "geo-fencing-progression", titleKey: "report.geo_progression", area: "geo", filters: [...RANGE, "location"], locations: ["route", "territory"], roles: GEO_ROLES, family: "geo-progression", menu: false },
  // The vendor's "By Route Geo Capture" is the route view of Geo Fencing Progression (outlets called inside the radius / outlets per route and day; D-OWNER-FOLLOW-APSIS-01 row 71).
  { row: "GEO-01R", slug: "by-route-geo-capture", key: "geo-fencing-progression", titleKey: "report.by_route_geo_capture", area: "geo", filters: [...RANGE, "geo"], locations: ["route"], roles: GEO_ROLES, family: "geo-progression", buttons: "excel", bare: true },
  { row: "GEO-10", slug: "by-outlet-geo-capture", key: "by-outlet-geo-capture", titleKey: "report.by_outlet_geo_capture", area: "geo", filters: RANGE, roles: GEO_ROLES },
  { row: "GEO-12A", slug: "zero-memo-reasoning", key: "by-outlet-zero-memo-reasoning", titleKey: "report.zero_memo_reasoning", area: "field_force", filters: RANGE, roles: GEO_ROLES },
  { row: "GEO-12B", slug: "no-internet-memo", key: "by-outlet-no-internet-memo", titleKey: "report.no_internet_memo", area: "field_force", filters: RANGE, roles: GEO_ROLES },
  // lane reports-sr (D-REPORTS-LOG-01): the vendor Download and Upload Log (per route) and Final Submit Log (per zone, with the Done / Not Done filter)
  { row: "R-05", slug: "download-upload-log", key: "download-upload-log", titleKey: "report.download_upload_log", pageTitleKey: "pf.title.download_upload_log", area: "ops", filters: DAY, singleDate: true },
  { row: "R-06", slug: "final-submit-zone-log", key: "final-submit-zone-log", titleKey: "report.final_submit_zone_log", area: "day_control", filters: [...DAY, "submit_status"], singleDate: true },
  // lane reports-sr (D-REPORTS-SRAIR-01): the vendor SR Efficiency (AIR) workbook, one page per sheet, tabs between them; only the Summary is a menu entry
  { row: "R-04-01", slug: "sr-air-summary", key: "sr-air-summary", titleKey: "report.sr_air.summary", area: "field_force", filters: RANGE, buttons: "excel", family: "sr-air", workbook: "sr-efficiency-workbook" },
  { row: "R-04-02", slug: "sr-air-top-division", key: "sr-air-top-division", titleKey: "report.sr_air.top_division", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-03", slug: "sr-air-top-territory", key: "sr-air-top-territory", titleKey: "report.sr_air.top_territory", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-04", slug: "sr-air-top-zone", key: "sr-air-top-zone", titleKey: "report.sr_air.top_zone", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-05", slug: "sr-air-top-sr", key: "sr-air-top-sr", titleKey: "report.sr_air.top_sr", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-06", slug: "sr-air-raw", key: "sr-air-raw", titleKey: "report.sr_air.raw", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-07", slug: "sr-air-first-call", key: "sr-air-first-call", titleKey: "report.sr_air.first_call", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-08", slug: "sr-air-memo-one-sku", key: "sr-air-memo-one-sku", titleKey: "report.sr_air.memo_one_sku", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-09", slug: "sr-air-memo-two-sku", key: "sr-air-memo-two-sku", titleKey: "report.sr_air.memo_two_sku", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-10", slug: "sr-air-memo-no-blm", key: "sr-air-memo-no-blm", titleKey: "report.sr_air.memo_no_blm", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-11", slug: "sr-air-memo-no-internet", key: "sr-air-memo-no-internet", titleKey: "report.sr_air.memo_no_internet", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-12", slug: "sr-air-short-calls", key: "sr-air-short-calls", titleKey: "report.sr_air.short_calls", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  { row: "R-04-13", slug: "sr-air-outside-geo", key: "sr-air-outside-geo", titleKey: "report.sr_air.outside_geo", area: "field_force", filters: RANGE, family: "sr-air", workbook: "sr-efficiency-workbook", menu: false },
  // lane reports-master (D-OWNER-GAPS-01, docs/reports/09, 08, 00): the promotion report (BRAND reads its own brands, cut live on the server), the Astha outlet report and the nine product master sheets
  { row: "GAP-09", slug: "promotion", cardWidth: "full", key: "promotion", titleKey: "report.promotion", pageTitleKey: "natrep.promotion.page", area: "sales", filters: [...RANGE, "category", "promotion", "location", "date_grouping"], roles: REPORT_ROLES, excelOnly: true, serverFileName: true, discount: true, grouping: "day", locations: ["wing", "division", "territory", "house", "route"], locationDefault: "wing" },
  // lane national-reports (D-NATIONAL-REPORTS-01..08, contract 1.68.0): the programme and reach pages of the national menu. BRAND is refused by the server (not brand-cut reports).
  { row: "NAT-01", slug: "trend-setter", key: "trend-setter", titleKey: "natrep.trend_setter", pageTitleKey: "natrep.trend_setter.page", area: "sales", filters: RANGE, roles: NO_BRAND, size: 500, empty: "table" },
  { row: "NAT-02", slug: "maxim-trend-setter", bare: true, key: "maxim-trend-setter", titleKey: "natrep.maxim_trend_setter", area: "sales", filters: [...RANGE, "programme"], roles: NO_BRAND, campaign: { list: "maxim_trend_setter", label: "natrep.filter.campaign_list" }, pager: "items" },
  { row: "NAT-03", slug: "superstar-campaign", key: "superstar-campaign", titleKey: "natrep.superstar_campaign", pageTitleKey: "natrep.superstar_campaign.page", area: "sales", filters: [...RANGE, "programme"], roles: NO_BRAND, campaign: { list: "superstar", label: "natrep.filter.campaign_list" }, pager: "items", bare: true },
  { row: "NAT-04", slug: "outlet-reach", cardWidth: "mid", key: "outlet-reach", titleKey: "natrep.outlet_reach", pageTitleKey: "natrep.outlet_reach.page", area: "field_force", filters: RANGE, roles: NO_BRAND, pager: "pages" },
  { row: "NAT-05A", slug: "campaign-gift-redemption", shades: { excel: "2" }, key: "campaign-gift-redemption", titleKey: "natrep.gift_redemption", pageTitleKey: "natrep.gift_redemption.page", area: "outlet", filters: ["geo", "programme"], roles: NO_BRAND, campaign: { list: "gift_redemption", label: "natrep.filter.campaign", none: true }, excelOnly: true, serverFileName: true, bare: true },
  { row: "NAT-05B", slug: "match-box-lifting-star", cardTall: true, key: "match-box-lifting-star", titleKey: "natrep.match_box", pageTitleKey: "natrep.match_box.page", area: "sales", filters: ["geo", "programme"], roles: NO_BRAND, campaign: { list: "match_box_lifting_star", label: "natrep.filter.program_list" }, excelOnly: true, serverFileName: true },
  { row: "NAT-05C", slug: "unique-memo", cardWidth: "full", key: "unique-memo", titleKey: "natrep.unique_memo", area: "sales", filters: [...RANGE, "location"], roles: NO_BRAND, excelOnly: true, serverFileName: true, locations: ["wing", "division", "territory", "zone", "route"], locationDefault: "wing" },
  { row: "NAT-05D", slug: "superstar-reward", key: "superstar-reward", titleKey: "natrep.superstar_reward", pageTitleKey: "natrep.superstar_reward.page", area: "sales", filters: ["geo", "programme"], roles: NO_BRAND, campaign: { list: "superstar", label: "natrep.filter.campaign_list" }, excelOnly: true, serverFileName: true, bare: true },
  { row: "NAT-05E", slug: "tri-max-reward", key: "tri-max-reward", titleKey: "natrep.trimax_reward", pageTitleKey: "natrep.trimax_reward.page", area: "sales", filters: ["geo", "programme"], roles: NO_BRAND, campaign: { list: "tri_max", label: "natrep.filter.promotion" }, excelOnly: true, serverFileName: true, bare: true },
  // The Dashboard's Geo Fencing card opens this page: the same workbook as By Route Geo Capture (unverified), Excel only.
  { row: "NAT-08", slug: "geo-fencing", key: "geo-fencing-progression", titleKey: "natrep.geo_fencing", area: "geo", filters: RANGE, roles: GEO_ROLES, excelOnly: true, menu: false },
  // vendor WEB-S-38 SR Outlets Reports (outlet requests by category and date range; D-OWNER-FOLLOW-APSIS-01 row 28). The route outlet list stays as "sr-outlets".
  { row: "WEB-S-38", slug: "outlet-requests", key: "outlet-requests", titleKey: "report.outlet_requests", area: "outlet", filters: [...RANGE, "request_type"], cards: true, roles: NO_BRAND },
  // The Outlet Approval Panel as the head office knows it, read only. The TSO and the DMO decide on /admin/outlet-requests; the admins have both.
  { row: "WEB-S-39", slug: "outlet-approval", key: "outlet-approval", titleKey: "menu.admin.outlet_requests", pageTitleKey: "report.outlet_approval_title", area: "outlet", filters: ["geo", "request_type"], cards: true, plainHead: true, roles: ["WM", "TOP", "NATIONAL", "ANALYST", "ADMIN", "SUPERADMIN"] },
  { row: "GAP-08", slug: "astha-outlet", shades: { excel: "2" }, key: "astha", titleKey: "report.astha_outlet", pageTitleKey: "natrep.astha.page", area: "outlet", filters: ["geo"], roles: NO_BRAND, excelOnly: true, serverFileName: true, astha: true, bare: true },
  // lane money-offers-programmes (D-MONEY-06, WEB-S-46): the Astha Gift Choice Report, with the Yes / No Gift Status filter
  { row: "WEB-S-46", slug: "astha-gift-choice", key: "astha-gift-choice", titleKey: "report.astha_gift_choice", pageTitleKey: "pf.title.astha_gift_choice", area: "outlet", filters: ["geo", "gift_status"], roles: NO_BRAND, buttons: "excel" },
  { row: "GAP-00-1", slug: "product-guide", key: "product-guide", titleKey: "report.product_guide", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-2", slug: "product-master", key: "product-master", titleKey: "report.product_master", area: "sales", filters: ["active_status"], roles: NO_BRAND },
  { row: "GAP-00-3", slug: "product-categories", key: "product-categories", titleKey: "report.product_categories", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-4", slug: "product-segments", key: "product-segments", titleKey: "report.product_segments", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-5", slug: "product-brands", key: "product-brands", titleKey: "report.product_brands", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-6", slug: "product-variants", key: "product-variants", titleKey: "report.product_variants", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-7", slug: "product-tree", key: "product-tree", titleKey: "report.product_tree", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-8", slug: "product-price-types", key: "product-price-types", titleKey: "report.product_price_types", area: "sales", filters: [], roles: NO_BRAND },
  { row: "GAP-00-9", slug: "product-data-issues", key: "product-data-issues", titleKey: "report.product_data_issues", area: "sales", filters: [], roles: NO_BRAND },
];

/** The report pages of the current portal's menu: their filter box has the five levels Wing to Zone and no Route. Our own reports keep Route. */
const VENDOR_PAGES: ReadonlySet<string> = new Set([
  "browse-retailer", "by-route-geo-capture", "task-planner", "std-memo-by-route", "sr-air-summary", "route-std", "download-upload-log", "final-submit-zone-log",
  "cpr-bsr-by-route", "by-outlet-product", "astha-outlet", "trend-setter", "gigo", "campaign-gift-redemption", "promotion", "by-outlet-by-day", "online-offline-sales",
  "free-sample", "tso-top-sheet", "tso-sr-daily", "match-box-lifting-star", "maxim-trend-setter", "unique-memo", "outlet-reach", "outlet-requests", "outlet-approval", "astha-gift-choice",
  "superstar-reward", "superstar-campaign", "tri-max-reward",
]);
/** True for a report whose filter box has the product filter group. */
export const hasProductGroup = (r: WebReport): boolean => PRODUCT_GROUP.every((f) => r.filters.includes(f));
export const isVendorPage = (r: WebReport): boolean => VENDOR_PAGES.has(r.slug);

export function reportBySlug(slug: string): WebReport | undefined {
  return WEB_REPORTS.find((r) => r.slug === slug);
}


export function canSeeReport(r: WebReport, role: Role): boolean {
  return (r.roles ?? REPORT_ROLES).includes(role);
}
