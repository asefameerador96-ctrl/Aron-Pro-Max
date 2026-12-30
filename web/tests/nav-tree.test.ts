import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { currentHref } from "@/components/sidebar";
import { en } from "@/lib/i18n/messages-en";
import { MENU, menuFor } from "@/lib/menu/menu";
import { arrangeNav, NATIONAL_TREE, OPS_IDS, TSO_TREE, type NavNode } from "@/lib/menu/nav-tree";
import type { Role } from "@/contract/types";

// Lane portal-familiarity (D-PORTAL-FAM-01): the sidebar is the vendor portal's menu per role. These tests hold the vendor's
// parents, order and names, and the rule that a menu entry always has a page.
const nav = (role: Role, grants: Parameters<typeof menuFor>[3] = null) => arrangeNav(menuFor(role, MENU, null, grants), role);
const parents = (n: NavNode[]) => n.map((x) => (x.labelKey ? en[x.labelKey] : en[x.items[0]!.labelKey]));
const under = (n: NavNode[], id: string) => n.find((x) => x.id === id)?.items.map((i) => en[i.labelKey]) ?? [];
const TRAILING = ["More reports", "More", "Administration"];

describe("the TSO menu is the vendor's TSO tree", () => {
  const tso = nav("TSO");
  it("has the vendor's top entries in the vendor's order, then our extras", () => {
    expect(parents(tso)).toEqual([
      "Dashboard", "Retailer", "QC", "Sales Plan", "Products", "Route Planning", "Data Entry", "Reports", "Target", "Supervisory Module", "Outlet",
      "Retailer Wholesale Outlet", "Credentials", "SR Device OTP", "Astha Gift Panel", "More reports", "More",
    ]);
  });
  it("holds the vendor's entries under each parent, by the vendor's names", () => {
    expect(under(tso, "qc")).toEqual(["QC Entry", "QC Report (Market & Warehouse)", "Warehouse QC Entry", "Route wise QC Report"]);
    expect(under(tso, "products")).toEqual(["Browse Category", "Browse Segment", "Browse Brands", "Browse Variant", "Browse SKUs", "Browse Product Tree"]);
    expect(under(tso, "data-entry")).toEqual(["Web Entry", "Final Submit"]); // Astha Web Entry has no page yet: not shown
    expect(under(tso, "reports")).toEqual([
      "STD Memo Report", "SR Efficiency Report", "DSS Report", "DS-RRS Report", "Route wise STD Report", "Data Entry Log", "Final Submit Log Report", "Route wise Memo Report",
      "Route wise BSR & CPR Report", "By Outlet Report", "Astha Report", "GIGO Report", "KPI Report",
    ]);
    expect(under(tso, "target")).toEqual(["Set Target", "Target Allocation Report", "Target Approve List"]);
    expect(under(tso, "supervisory")).toEqual(["AMO Call Report"]);
    expect(under(tso, "outlet")).toEqual(["SR Outlets Reports", "Outlet Approval Panel"]);
    expect(under(tso, "astha-gift")).toEqual(["Astha Gift Choice Report"]);
  });
  it("has no Administration group and none of the monitoring pages", () => {
    expect(tso.some((n) => n.id === "administration")).toBe(false);
    const ids = tso.flatMap((n) => n.items.map((i) => i.id));
    for (const id of OPS_IDS) expect(ids).not.toContain(id);
  });
});

describe("the head-office menu is the vendor's national tree, narrowed by role", () => {
  it("NATIONAL: the vendor's order; Target without Set Target; monitoring under Administration", () => {
    const n = nav("NATIONAL");
    expect(parents(n)).toEqual([
      "Dashboard", "Retailer", "Products", "Route Planning", "Reports", "Target", "Outlet", "Credentials", "Astha Gift Panel", "Tutorial", "Performance Leaderboard",
      "Superstar Program", "Daily Tracking Dashboard", "Tri-max Report", "More reports", "More", "Administration",
    ]);
    expect(under(n, "reports")).toEqual([
      "By Route Geo Capture", "Task Planner", "STD Memo Report", "SR Efficiency Report", "Route wise STD Report", "Data Entry Log", "Final Submit Log Report", "CPR & BSR Report",
      "By Outlet Report", "Astha Report", "Trend Setter", "GIGO Report", "Campaign Gift Redemption", "Discount Report", "By Outlet By Day Report", "KPI Report", "Online Offline Sales",
      "Free Sample Report", "TSO Top Sheet Performance Report", "TSO Daily Tracking Report Dashboard", "Match Box Lifting Star", "Maxim Trend Setter Campaign", "Unique Memo Report",
      "Outlet Reach Report",
    ]);
    expect(under(n, "superstar")).toEqual(["Superstar Reward", "Superstar Campaign Report"]);
    expect(under(n, "trimax")).toEqual(["Reward Report"]);
    expect(under(n, "target")).toEqual(["Target Allocation Report", "Target Approve List", "Target Revise List"]); // the National level approves last (D-TARGET-ENGINE)
    expect(under(n, "administration")).toEqual(["Sync health", "Exceptions", "Flagged memos", "Calls"]);
  });
  it("DMO and Wing Manager: the national tree plus their approve lists, no Administration", () => {
    for (const r of ["DMO", "WM"] as const) {
      const n = nav(r);
      expect(under(n, "target"), r).toEqual(["Target Allocation Report", "Target Approve List", "Target Revise List"]);
      expect(under(n, "outlet"), r).toEqual(["SR Outlets Reports", "Outlet Approval Panel"]);
      expect(n.some((x) => x.id === "administration"), r).toBe(false);
      for (const id of OPS_IDS) expect(n.flatMap((x) => x.items.map((i) => i.id)), r).not.toContain(id);
    }
  });
  it("BRAND: only the pages the server answers for its brands; no Target, no Outlet approval, no Administration", () => {
    const n = nav("BRAND");
    expect(n.flatMap((x) => (x.items.length ? x.items.map((i) => i.id) : [x.id])).sort()).toEqual(["admin-kpi-payout", "credentials", "dashboard", "kpi", "promotions", "report-promotion"]);
    expect(n.map((x) => x.id)).not.toContain("target");
    expect(n.map((x) => x.id)).not.toContain("administration");
  });
  it("the admin tools are one Administration group, for the admin roles only", () => {
    for (const r of ["TSO", "DMO", "WM", "BRAND", "ANALYST"] as const) expect(nav(r).some((x) => x.id === "administration"), r).toBe(false);
    for (const r of ["ADMIN", "SUPERADMIN"] as const) {
      const n = nav(r);
      expect(n[n.length - 1]!.id, r).toBe("administration");
      const admin = under(n, "administration");
      for (const label of ["Users and access", "Role presets", "Configuration", "Sync health"]) expect(admin, `${r} ${label}`).toContain(label);
      expect(n.filter((x) => x.labelKey === "menu.group.admin" || x.labelKey === "menu.group.config").length, r).toBe(1);
    }
  });
  it("a portal owner (an ADMIN with module grants) sees the tree cut to his modules", () => {
    const owner = nav("ADMIN", { targets: "w", approvals: "w" });
    expect(under(owner, "target")).toEqual(["Set Target", "Target Allocation Report", "Target Approve List", "Target Revise List"]);
    expect(owner.some((x) => x.id === "reports")).toBe(false);
    expect(owner.some((x) => x.id === "dashboard")).toBe(false);
  });
});

describe("the menu has no dead link and no doubled name", () => {
  const app = join(__dirname, "..", "src", "app");
  const pageOf = (href: string): boolean => {
    if (href === "/") return existsSync(join(app, "(dashboards)", "page.tsx"));
    const parts = href.split("/").filter(Boolean);
    const at = (root: string, segs: string[]): boolean => {
      if (segs.length === 0) return existsSync(join(root, "page.tsx"));
      const [head, ...rest] = segs;
      return (existsSync(join(root, head!)) && at(join(root, head!), rest)) || ["[slug]", "[id]", "[entity]", "[level]", "[kind]"].some((d) => existsSync(join(root, d)) && at(join(root, d), rest));
    };
    return at(app, parts) || at(join(app, "(dashboards)"), parts);
  };
  it("every entry of every role opens a page that exists", () => {
    for (const m of MENU) expect(pageOf(m.href), `${m.id} ${m.href}`).toBe(true);
  });
  it("every id a tree names is a menu entry or a vendor entry still without a page", () => {
    const known = new Set(MENU.map((m) => m.id));
    const waiting = new Set(["astha-web-entry", "astha-gift-panel"]); // shown the day their pages exist (docs/portal-menu-map.md)
    for (const b of [...TSO_TREE, ...NATIONAL_TREE]) for (const leaf of b.leaves) {
      const id = typeof leaf === "string" ? leaf : leaf[0];
      expect(known.has(id) || waiting.has(id), id).toBe(true);
    }
  });
  it("no two entries of the vendor parents of a role carry the same name", () => {
    for (const r of ["TSO", "DMO", "WM", "NATIONAL", "BRAND", "ANALYST", "ADMIN", "SUPERADMIN"] as const) {
      const names = nav(r).filter((n) => !TRAILING.includes(n.labelKey ? en[n.labelKey] : "")).flatMap((n) => n.items.map((i) => en[i.labelKey]));
      expect(names.filter((x, i) => names.indexOf(x) !== i), r).toEqual([]);
    }
  });
});

describe("the entry of the page on screen", () => {
  it("is the longest address that fits, so a page under another entry marks only itself", () => {
    const sections = [{ id: "target", label: "Target", items: [{ id: "a", href: "/admin/territory-targets", label: "" }, { id: "b", href: "/admin/territory-targets/set", label: "" }] }, { id: "d", label: null, items: [{ id: "d", href: "/", label: "" }] }];
    expect(currentHref(sections, "/admin/territory-targets/set")).toBe("/admin/territory-targets/set");
    expect(currentHref(sections, "/admin/territory-targets")).toBe("/admin/territory-targets");
    expect(currentHref(sections, "/")).toBe("/");
    expect(currentHref(sections, "/reports/x")).toBeNull();
  });
});

// docs/portal-menu-map.md is written from the trees, so it cannot drift from the menu: `PF_WRITE_MENU_MAP=1 npx vitest run tests/nav-tree.test.ts` rewrites it.
describe("docs/portal-menu-map.md", () => {
  const WITHOUT_PAGE = [
    ["Data Entry > Astha Web Entry", "the API (`getAsthaWebEntry`, `saveAsthaWebEntry`) is in the contract but not served by the backend yet"],
    ["Astha Gift Panel > Astha Gift Choice Panel", "the write (`putGiftChoices`) is in the contract but not served by the backend yet; the Astha Gift Choice Report is there"],
    ["Reports > Loyalty Program - Diamond League Report", "not built: the owner left this report out of the national reports lane"],
  ] as const;
  const byId = new Map(MENU.map((m) => [m.id, m]));
  const rows = (tree: typeof TSO_TREE) =>
    tree.flatMap((b) =>
      b.leaves.flatMap((leaf) => {
        const [id, label] = typeof leaf === "string" ? [leaf, undefined] : leaf;
        const item = byId.get(id);
        if (!item) return [];
        const name = en[label ?? item.labelKey];
        return [`| ${b.labelKey ? `${en[b.labelKey]} > ${name}` : name} | \`${item.href}\` |`];
      }),
    );
  const text = [
    "# Portal menu map (lane portal-familiarity)",
    "",
    "Written by `web/tests/nav-tree.test.ts` from `web/src/lib/menu/nav-tree.ts`; do not edit by hand.",
    "Each line is a menu entry of the current portal, by its name there, and the page of ours it opens. A user sees an entry only when",
    "his role (and, for an ADMIN, his module grants) allows it; the server decides the data on every page again.",
    "",
    "## TSO menu",
    "",
    "| Entry of the current portal | Our page |",
    "|---|---|",
    ...rows(TSO_TREE),
    "",
    "## Head-office menu (National, Wing Manager, DMO, Brand, Admin)",
    "",
    "| Entry of the current portal | Our page |",
    "|---|---|",
    ...rows(NATIONAL_TREE),
    "",
    "## Entries of the current portal that have no page yet (not shown in the menu)",
    "",
    "| Entry of the current portal | Why |",
    "|---|---|",
    ...WITHOUT_PAGE.map(([entry, why]) => `| ${entry} | ${why} |`),
    "",
    "## Ours, not in the current portal",
    "",
    "Pages the current portal does not have are listed after its entries: other report layouts under \"More reports\", other pages under",
    "\"More\", and the admin tools under \"Administration\" (with Sync health, Exceptions, Flagged memos and Calls for ADMIN, SUPERADMIN,",
    "SUPPORT and NATIONAL).",
    "",
  ].join("\n");
  const file = join(__dirname, "..", "..", "docs", "portal-menu-map.md");
  it("is the menu the trees build", () => {
    if (process.env.PF_WRITE_MENU_MAP === "1") writeFileSync(file, text);
    expect(existsSync(file)).toBe(true);
    expect(readFileSync(file, "utf8").replace(/\r\n/g, "\n")).toBe(text);
  });
});
