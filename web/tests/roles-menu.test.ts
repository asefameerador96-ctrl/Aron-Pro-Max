import { describe, expect, it } from "vitest";
import { ADMIN_PORTAL_ROLES, ALL_ROLES, MFA_ROLES, WEB_ROLES, accessFor, routeGroup } from "@/lib/auth/roles";
import { MENU, menuFor, type MenuItem } from "@/lib/menu/menu";
import { arrangeNav } from "@/lib/menu/nav-tree";

describe("route groups and role gate", () => {
  it("classifies paths", () => {
    expect(routeGroup("/login")).toBe("public");
    expect(routeGroup("/api/bff/login")).toBe("public");
    expect(routeGroup("/api/bff/mfa/verify")).toBe("public");
    expect(routeGroup("/admin")).toBe("admin");
    expect(routeGroup("/admin/clusters/5")).toBe("admin");
    expect(routeGroup("/api/bff/admin/clusters")).toBe("admin");
    expect(routeGroup("/administrator")).toBe("dashboards"); // not a prefix match on a word
    expect(routeGroup("/")).toBe("dashboards");
  });
  it("admin routes: only the portal roles; everyone else is forbidden; anonymous is unauthenticated", () => {
    for (const r of ALL_ROLES) {
      expect(accessFor(r, "/admin/clusters"), r).toBe((ADMIN_PORTAL_ROLES as readonly string[]).includes(r) ? "ok" : "forbidden");
    }
    expect(accessFor(undefined, "/admin")).toBe("unauthenticated");
    expect(accessFor(undefined, "/login")).toBe("ok");
  });
  it("dashboards: web roles only (SR and AMO use the field apps)", () => {
    for (const r of ALL_ROLES) expect(accessFor(r, "/"), r).toBe((WEB_ROLES as readonly string[]).includes(r) ? "ok" : "forbidden");
    expect(WEB_ROLES).not.toContain("SR");
    expect(WEB_ROLES).not.toContain("AMO");
  });
  it("TOTP is required for ADMIN, SUPERADMIN and SUPPORT (docs/24 s6.5)", () => {
    expect([...MFA_ROLES].sort()).toEqual(["ADMIN", "SUPERADMIN", "SUPPORT"]);
  });
});

describe("menu is driven from data", () => {
  it("shows the admin group only to the portal roles", () => {
    // TSO sees the outlet approval panel, ANALYST the audit log (docs/24 s8.5); a TSO also has the team password page.
    for (const r of ["TSO", "ANALYST"] as const) {
      expect(menuFor(r).map((s) => s.group), r).toEqual(["main", "reports", "products", "admin"]);
    }
    expect(menuFor("TSO").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin/outlet-requests", "/admin/outlet-change", "/admin/team", "/admin/radius", "/admin/wholesale-marking", "/admin/sales-plan", "/admin/territory-targets/set", "/admin/territory-targets", "/admin/territory-targets/approve", "/admin/kpi-payout", "/admin/approvals"] /* portal-familiarity: Set Target, Target Allocation Report and Target Approve List; reports-parity-2: + /admin/kpi-payout (docs/requests/menu-kpi-payout.md) */); // web-admin-2: + /admin/territory-targets (docs/requests/menu-targets-parity.md, D-WEBADMIN-08) // approval-core: + /admin/approvals for the approver levels; web-portal-pages: + wholesale-marking and sales-plan
    expect(menuFor("WM").find((s) => s.group === "admin")?.items.map((i) => i.href), "WM").toEqual(["/admin/territory-targets", "/admin/territory-targets/approve", "/admin/territory-targets/revise", "/admin/kpi-payout", "/admin/approvals"]);
    expect(menuFor("TOP").find((s) => s.group === "admin"), "TOP").toBeUndefined();
    // The levels that read the outlet requests and do not decide them have the read-only list instead (D-PORTAL-PARITY-13); the deciders keep the page with the actions.
    const hrefs = (x: Parameters<typeof menuFor>[0]) => menuFor(x).flatMap((s) => s.items.map((i) => i.href));
    for (const x of ["WM", "TOP", "NATIONAL", "ANALYST"] as const) { expect(hrefs(x), x).toContain("/reports/outlet-approval"); expect(hrefs(x), x).not.toContain("/admin/outlet-requests"); }
    for (const x of ["TSO", "DMO"] as const) { expect(hrefs(x), x).toContain("/admin/outlet-requests"); expect(hrefs(x), x).not.toContain("/reports/outlet-approval"); }
    // An admin has both: the current portal's panel under Outlet, the page with the actions under Administration (D-PORTAL-PARITY-17).
    for (const x of ["ADMIN", "SUPERADMIN"] as const) {
      const nav = arrangeNav(menuFor(x), x);
      expect(nav.find((n) => n.id === "outlet")?.items.map((i) => i.id), x).toEqual(["report-outlet-requests", "report-outlet-approval"]);
      expect(nav.find((n) => n.id === "administration")?.items.map((i) => i.id), x).toContain("admin-outlet-requests");
    }
    // ANALYST also reads the audit log (docs/24 s8.5, listAudit).
    expect(menuFor("ANALYST").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin/kpi-payout", "/admin/audit"]);
    expect(menuFor("DMO").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin/outlet-requests", "/admin/outlet-change", "/admin/territory-targets", "/admin/territory-targets/approve", "/admin/territory-targets/revise", "/admin/kpi-payout", "/admin/approvals"]);
    // tso-manual W1: /admin/tickets is in the static role list of the portal roles; the shell hides it without Me.support_desk (grantsOf, checker-tickets)
    expect(menuFor("SUPPORT").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin", "/admin/master-data", "/admin/team", "/admin/territory-targets", "/admin/territory-targets/revise", "/admin/audit", "/admin/tickets"]);
    expect(menuFor("ADMIN").map((s) => s.group)).toEqual(["main", "reports", "products", "admin", "config"]);
  });
  it("keeps the admin menu short: master-data tables hang off one hub, not one menu entry each", () => {
    const admin = menuFor("ADMIN").find((s) => s.group === "admin");
    expect(admin?.items.map((i) => i.href)).toEqual(["/admin", "/admin/master-data", "/admin/outlet-requests", "/admin/team", "/admin/wholesale-marking", "/admin/mdm", "/admin/discounts", "/admin/campaigns", "/admin/audiences", "/admin/loyalty", "/admin/users", "/admin/role-presets", "/admin/route-targets", "/admin/territory-targets/set", "/admin/territory-targets", "/admin/territory-targets/approve", "/admin/territory-targets/revise", "/admin/level-targets", "/admin/kpi-targets", "/admin/kpi-registry", "/admin/kpi-plans", "/admin/kpi-payout", "/admin/prices", "/admin/approvals", "/admin/audit", "/admin/tickets"]); // web-admin-2 (D-WEBADMIN-06/08, owner ruling 3 of 2026-12-04): the configuration portals are direct entries so a portal owner without `masterdata` reaches its own portal; the master-data TABLES still hang off the hub; // approval-core: + /admin/approvals; tso-manual W1: + /admin/tickets; portal-discount-web: + /admin/discounts; promo-portal: + /admin/campaigns; audience-rules: + /admin/audiences
  });
  it("a new item with a role list appears for exactly those roles", () => {
    const extra: MenuItem = { id: "x", labelKey: "menu.dashboard", href: "/x", roles: ["DMO"], group: "main" };
    expect(menuFor("DMO", [...MENU, extra]).flatMap((s) => s.items).some((i) => i.id === "x")).toBe(true);
    expect(menuFor("TSO", [...MENU, extra]).flatMap((s) => s.items).some((i) => i.id === "x")).toBe(false);
  });
});

// web-admin-2 (owner ruling 3 of 2026-12-04, D-WEBADMIN-06): what each seeded portal owner sees in the Administration group. The grants are the
// seeded presets of V0393; an entry of a module the preset does not carry is hidden (the server refuses it too, AdminModules.kt).
describe("a portal owner sees its own portal", () => {
  const hrefs = (g: Parameters<typeof menuFor>[3]) => menuFor("ADMIN", undefined, null, g).find((s) => s.group === "admin")?.items.map((i) => i.href) ?? [];
  it("Promotion Portal Owner: promotions, campaigns, audiences and approvals; no targets, KPI, users or presets", () => {
    const m = hrefs({ discounts: "w", approvals: "r", products: "r", masterdata: "r", reports: "r" });
    for (const h of ["/admin/discounts", "/admin/campaigns", "/admin/audiences", "/admin/approvals"]) expect(m).toContain(h);
    for (const h of ["/admin/users", "/admin/role-presets", "/admin/route-targets", "/admin/territory-targets", "/admin/level-targets", "/admin/kpi-targets", "/admin/kpi-registry", "/admin/prices", "/admin/loyalty", "/admin/mdm"]) expect(m, h).not.toContain(h);
  });
  it("Target Portal Owner: the target pages and approvals; no KPI registry, promotions or users", () => {
    const m = hrefs({ targets: "w", approvals: "w", routes: "r", products: "r", masterdata: "r", reports: "r" });
    for (const h of ["/admin/route-targets", "/admin/territory-targets", "/admin/level-targets", "/admin/kpi-targets", "/admin/approvals"]) expect(m).toContain(h);
    for (const h of ["/admin/kpi-registry", "/admin/discounts", "/admin/users", "/admin/role-presets"]) expect(m, h).not.toContain(h);
  });
  it("KPI Portal Owner: the KPI registry without the master-data hub; User Manager: users and role presets only", () => {
    const kpi = hrefs({ kpi: "w", targets: "r", products: "r", approvals: "r", reports: "r" });
    expect(kpi).toContain("/admin/kpi-registry");
    expect(kpi).not.toContain("/admin/master-data");
    expect(kpi).not.toContain("/admin/discounts");
    const um = hrefs({ users: "w", credentials: "w" });
    expect(um).toEqual(["/admin", "/admin/team", "/admin/users", "/admin/role-presets"]);
  });
});
