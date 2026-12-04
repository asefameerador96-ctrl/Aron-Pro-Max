import { describe, expect, it } from "vitest";
import { ADMIN_PORTAL_ROLES, ALL_ROLES, MFA_ROLES, WEB_ROLES, accessFor, routeGroup } from "@/lib/auth/roles";
import { MENU, menuFor, type MenuItem } from "@/lib/menu/menu";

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
    // TSO and ANALYST see the outlet approval panel they may read (docs/24 s8.5); a TSO also has the team password page.
    for (const r of ["TSO", "ANALYST"] as const) {
      expect(menuFor(r).map((s) => s.group), r).toEqual(["main", "reports", "products", "admin"]);
    }
    expect(menuFor("TSO").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin/outlet-requests", "/admin/outlet-change", "/admin/team", "/admin/radius", "/admin/wholesale-marking", "/admin/sales-plan", "/admin/approvals"]); // approval-core: + /admin/approvals for the approver levels; web-portal-pages: + wholesale-marking and sales-plan
    expect(menuFor("WM").find((s) => s.group === "admin")?.items.map((i) => i.href), "WM").toEqual(["/admin/outlet-requests", "/admin/approvals"]);
    expect(menuFor("TOP").find((s) => s.group === "admin")?.items.map((i) => i.href), "TOP").toEqual(["/admin/outlet-requests"]);
    // ANALYST also reads the audit log (docs/24 s8.5, listAudit).
    expect(menuFor("ANALYST").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin/outlet-requests", "/admin/audit"]);
    expect(menuFor("DMO").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin/outlet-requests", "/admin/outlet-change", "/admin/approvals"]);
    // tso-manual W1: /admin/tickets is in the static role list of the portal roles; the shell hides it without Me.support_desk (grantsOf, checker-tickets)
    expect(menuFor("SUPPORT").find((s) => s.group === "admin")?.items.map((i) => i.href)).toEqual(["/admin", "/admin/master-data", "/admin/team", "/admin/audit", "/admin/tickets"]);
    expect(menuFor("ADMIN").map((s) => s.group)).toEqual(["main", "reports", "products", "admin", "config"]);
  });
  it("keeps the admin menu short: master-data tables hang off one hub, not one menu entry each", () => {
    const admin = menuFor("ADMIN").find((s) => s.group === "admin");
    expect(admin?.items.map((i) => i.href)).toEqual(["/admin", "/admin/master-data", "/admin/outlet-requests", "/admin/team", "/admin/wholesale-marking", "/admin/mdm", "/admin/discounts", "/admin/campaigns", "/admin/audiences", "/admin/loyalty", "/admin/approvals", "/admin/audit", "/admin/tickets"]); // approval-core: + /admin/approvals; tso-manual W1: + /admin/tickets; portal-discount-web: + /admin/discounts; promo-portal: + /admin/campaigns; audience-rules: + /admin/audiences
  });
  it("a new item with a role list appears for exactly those roles", () => {
    const extra: MenuItem = { id: "x", labelKey: "menu.dashboard", href: "/x", roles: ["DMO"], group: "main" };
    expect(menuFor("DMO", [...MENU, extra]).flatMap((s) => s.items).some((i) => i.id === "x")).toBe(true);
    expect(menuFor("TSO", [...MENU, extra]).flatMap((s) => s.items).some((i) => i.id === "x")).toBe(false);
  });
});
