// The sidebar as the vendor portal has it (lane portal-familiarity, D-PORTAL-FAM-01): two trees, the TSO's fifteen top entries and
// the head-office fourteen, with the vendor's parents, order and names. Which entries a user may see is still decided by `menuFor`
// (role lists, the role x menu matrix and an ADMIN's module grants); this file only places them. A vendor entry that has no page
// in ours is not in a tree at all, so the menu never holds a dead link (docs/portal-menu-map.md lists them).
// What the vendor menu does not have keeps a place after the vendor entries: "More reports" (our other report layouts), "More"
// (our other pages) and "Administration" (the admin tools, and the monitoring pages for ADMIN, SUPERADMIN, SUPPORT and NATIONAL).
import type { Role } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import type { MenuItem, MenuSection } from "./menu";

export interface NavNode {
  id: string;
  /** Absent for a single entry (rendered as a plain link, not a collapsible parent). */
  labelKey?: MessageKey;
  items: MenuItem[];
}

/** A menu item id, or the id with the vendor name it carries in this tree when that differs from the item's own label. */
type Leaf = string | readonly [id: string, labelKey: MessageKey];
interface Branch {
  id: string;
  /** Parent label; absent = a direct link (the first permitted leaf). */
  labelKey?: MessageKey;
  leaves: readonly Leaf[];
}

const PRODUCTS: readonly Leaf[] = ["products-category", "products-segment", "products-brand", "products-variant", "report-skus", "products-tree"];

/** The TSO sidebar of the vendor portal, in its order (Web User Manual p3). */
export const TSO_TREE: readonly Branch[] = [
  { id: "dashboard", leaves: ["dashboard"] },
  { id: "retailer", labelKey: "nav.retailer", leaves: ["report-browse-retailer", "admin-outlet-change"] },
  { id: "qc", labelKey: "pf.nav.qc", leaves: ["tso-qc-entry", "report-qc", "tso-wh-qc", "report-route-qc"] },
  { id: "sales-plan", leaves: ["admin-sales-plan"] },
  { id: "products", labelKey: "nav.products", leaves: PRODUCTS },
  { id: "route", labelKey: "nav.route_planning", leaves: ["routes"] },
  { id: "data-entry", labelKey: "pf.nav.data_entry", leaves: ["tso-web-entry", "tso-final-submit", "astha-web-entry"] },
  {
    id: "reports",
    labelKey: "nav.reports",
    leaves: [
      "report-std-memo-by-route", "report-sr-air-summary", "report-dss-by-route", "report-ds-rrs", "report-route-std", "report-download-upload-log", "report-final-submit-zone-log",
      "report-route-memo", ["report-cpr-bsr-by-route", "pf.nav.route_bsr_cpr"], "report-by-outlet-product", "report-astha-outlet", "report-gigo", "admin-kpi-payout",
    ],
  },
  { id: "target", labelKey: "pf.nav.target", leaves: ["target-set", "admin-territory-targets", "target-approve"] },
  { id: "supervisory", labelKey: "pf.nav.supervisory", leaves: ["report-amo-call"] },
  { id: "outlet", labelKey: "nav.outlet", leaves: ["report-outlet-requests", "admin-outlet-requests"] },
  { id: "wholesale", leaves: ["admin-wholesale"] },
  { id: "credentials", leaves: ["credentials"] },
  { id: "device-otp", leaves: ["tso-device-otp"] },
  { id: "astha-gift", labelKey: "pf.nav.astha_gift", leaves: ["astha-gift-panel", "report-astha-gift-choice"] },
];

/** The head-office sidebar of the vendor portal, in its order (portal capture 2026-12-04). Set Target, Target Approve List and Data
 *  Entry are the entries the capture's read-only account did not have: they show only to the roles that hold them. */
export const NATIONAL_TREE: readonly Branch[] = [
  { id: "dashboard", leaves: ["dashboard"] },
  { id: "retailer", labelKey: "nav.retailer", leaves: ["report-browse-retailer", "admin-outlet-change"] },
  { id: "products", labelKey: "nav.products", leaves: PRODUCTS },
  { id: "route", labelKey: "nav.route_planning", leaves: ["routes"] },
  { id: "data-entry", labelKey: "pf.nav.data_entry", leaves: ["tso-web-entry", "tso-final-submit", "astha-web-entry", "tso-qc-entry", "tso-wh-qc"] },
  {
    id: "reports",
    labelKey: "nav.reports",
    leaves: [
      "report-by-route-geo-capture", "report-task-planner", "report-std-memo-by-route", "report-sr-air-summary", "report-route-std", "report-download-upload-log", "report-final-submit-zone-log",
      "report-cpr-bsr-by-route", "report-by-outlet-product", "report-astha-outlet", "report-trend-setter", "report-gigo", "report-campaign-gift-redemption", "report-promotion", "report-by-outlet-by-day", "admin-kpi-payout",
      "report-online-offline-sales", "report-free-sample", "report-tso-top-sheet", "report-tso-sr-daily", "report-match-box-lifting-star", "report-maxim-trend-setter",
      "report-unique-memo", "report-outlet-reach",
    ],
  },
  { id: "target", labelKey: "pf.nav.target", leaves: ["target-set", "admin-territory-targets", "target-approve", "target-revise"] },
  { id: "outlet", labelKey: "nav.outlet", leaves: ["report-outlet-requests", "report-outlet-approval", "admin-outlet-requests"] },
  { id: "credentials", leaves: ["credentials"] },
  { id: "astha-gift", labelKey: "pf.nav.astha_gift", leaves: ["report-astha-gift-choice"] },
  { id: "tutorial", leaves: ["tutorial"] },
  { id: "leaderboard", leaves: ["leaderboard"] },
  { id: "superstar", labelKey: "natrep.nav.superstar", leaves: ["report-superstar-reward", "report-superstar-campaign"] },
  { id: "daily-tracking", leaves: ["daily-tracking"] },
  { id: "trimax", labelKey: "natrep.nav.trimax", leaves: ["report-tri-max-reward"] },
];

/** Monitoring pages the vendor portal never had: under Administration, for the admin roles and the national user only. */
export const OPS_IDS: readonly string[] = ["sync-health", "exceptions", "flagged-memos", "calls"];
const ADMIN_TOOL_ROLES: readonly Role[] = ["ADMIN", "SUPERADMIN", "SUPPORT"];
const OPS_ROLES: readonly Role[] = [...ADMIN_TOOL_ROLES, "NATIONAL"];

export function treeFor(role: Role): readonly Branch[] {
  return role === "TSO" ? TSO_TREE : NATIONAL_TREE;
}

export function arrangeNav(sections: readonly MenuSection[], role: Role): NavNode[] {
  const all = sections.flatMap((s) => s.items.map((i) => ({ i, group: s.group })));
  const byId = new Map(all.map(({ i }) => [i.id, i]));
  const placed = new Set<string>();
  const nodes: NavNode[] = [];
  for (const b of treeFor(role)) {
    const items: MenuItem[] = [];
    for (const leaf of b.leaves) {
      const [id, label] = typeof leaf === "string" ? [leaf, undefined] : leaf;
      const item = byId.get(id);
      // An admin has the read-only panel here and the page with the actions under Administration.
      if (!item || (id === "admin-outlet-requests" && byId.has("report-outlet-approval"))) continue;
      placed.add(id);
      items.push(label ? { ...item, labelKey: label } : item);
    }
    if (items.length === 0) continue;
    nodes.push(b.labelKey ? { id: b.id, labelKey: b.labelKey, items } : { id: b.id, items: [items[0]!] });
  }
  const moreReports: MenuItem[] = [];
  const more: MenuItem[] = [];
  const administration: MenuItem[] = [];
  for (const { i, group } of all) {
    if (placed.has(i.id)) continue;
    if (OPS_IDS.includes(i.id)) {
      if (OPS_ROLES.includes(role)) administration.push(i);
    } else if (group === "reports") moreReports.push(i);
    else if ((group === "admin" || group === "config") && ADMIN_TOOL_ROLES.includes(role)) administration.push(i);
    else more.push(i);
  }
  if (moreReports.length) nodes.push({ id: "more-reports", labelKey: "pf.nav.more_reports", items: moreReports });
  if (more.length) nodes.push({ id: "more", labelKey: "pf.nav.more", items: more });
  if (administration.length) nodes.push({ id: "administration", labelKey: "menu.group.admin", items: administration });
  return nodes;
}
