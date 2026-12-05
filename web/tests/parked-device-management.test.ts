// Enrolment and device management PARKED (owner instruction 2026-12-05, D-OWNER-PARK-DEVICES-01, docs/parked-enrolment-device-management.md).
// Both states of the one server switch: off (every deployed environment) and on (the pages come back untouched).
import { describe, expect, it } from "vitest";
import { ADMIN_MENU } from "@/app/admin/menu";
import { CONFIG_MENU } from "@/app/admin/config-menu";
import type { Role } from "@/contract/types";
import { accessFor } from "@/lib/auth/roles";
import { rawRequest } from "@/lib/api/raw";
import { ownerLanding } from "@/lib/menu/landing";
import { loadMenuAccess } from "@/lib/menu/matrix";
import { MENU, menuFor } from "@/lib/menu/menu";
import { arrangeNav } from "@/lib/menu/nav-tree";
import { PARKED_PAGES, isParkedPage, withoutParked } from "@/lib/menu/parked";
import { admin, setupMock, token, tso } from "./helpers/harness";

const h = setupMock();

const ROLES: Role[] = ["TSO", "DMO", "WM", "TOP", "ANALYST", "BRAND", "SUPPORT", "ADMIN", "SUPERADMIN"];
const PARKED_IDS = ["cfg-devices", "cfg-enrolment", "cfg-device-otps", "tso-device-otp", "admin-mdm"];
const ids = (role: Role, on: boolean) => arrangeNav(menuFor(role, MENU, null, null, on), role).flatMap((n) => n.items.map((i) => i.id));

describe("which pages are parked", () => {
  it("the five menu rows of enrolment, devices, device OTP (admin and TSO) and MDM, and nothing else", () => {
    expect(MENU.filter((m) => isParkedPage(m.href)).map((m) => m.id).sort()).toEqual([...PARKED_IDS].sort());
    expect([...ADMIN_MENU, ...CONFIG_MENU].filter((m) => PARKED_IDS.includes(m.id))).toHaveLength(5); // the rows stay in the code
  });
  it("a parked root covers its sub-pages and a query, and no neighbour", () => {
    for (const p of ["/admin/devices", "/admin/devices/7", "/admin/devices/7/replace", "/admin/enrolment", "/admin/device-otps?zone=3341", "/admin/mdm", "/admin/mdm/policies/new", "/admin/mdm/devices/3", "/device-otp"]) expect(isParkedPage(p), p).toBe(true);
    // MFA enrolment, loyalty enrolments, releases and the rest of the portal are not parked.
    for (const p of ["/", "/admin", "/admin/releases", "/admin/loyalty", "/admin/team", "/admin/config/sync-health", "/admin/devices-x", "/device-otps", "/api/bff/mfa/enrol", "/sync-health"]) expect(isParkedPage(p), p).toBe(false);
    expect(PARKED_PAGES).toHaveLength(5);
  });
});

describe("switch off (parked): no role is offered a parked page", () => {
  it("no menu of any role lists one, flat or arranged", () => {
    for (const role of ROLES) {
      expect(menuFor(role, MENU, null, null, false).flatMap((s) => s.items).filter((i) => isParkedPage(i.href)), role).toEqual([]);
      for (const id of PARKED_IDS) expect(ids(role, false), `${role} ${id}`).not.toContain(id);
    }
  });
  it("everything else of each role's menu is exactly what it was", () => {
    for (const role of ROLES) {
      const on = ids(role, true);
      expect(ids(role, false), role).toEqual(on.filter((id) => !PARKED_IDS.includes(id)));
    }
  });
  it("an owner whose only module is mdm does not land on a parked page", () => {
    expect(ownerLanding("ADMIN", { mdm: "w" }, null, false)).not.toMatch(/^\/admin\/(mdm|devices|enrolment|device-otps)/);
    expect(ownerLanding("ADMIN", { mdm: "w" }, null)).not.toMatch(/^\/admin\/(mdm|devices|enrolment|device-otps)/); // parked is the default of the landing
  });
  it("the API says so in /v1/me, and its parked routes answer 404 in the problem format", async () => {
    h.mock.state.deviceManagement = false;
    const t = token(await admin());
    const access = await loadMenuAccess(t, "ADMIN");
    expect(access.deviceManagement).toBe(false);
    for (const path of ["/v1/admin/devices", "/v1/admin/enrolment-tokens", "/v1/admin/device-otps", "/v1/admin/mdm/devices", "/v1/admin/mdm/policies"]) {
      const r = await rawRequest<unknown>({ method: "GET", path, token: t });
      expect(r.ok, path).toBe(false);
      if (!r.ok) {
        expect(r.status, path).toBe(404);
        expect(r.problem.code, path).toBe("ERR_NOT_FOUND");
      }
    }
    // What is not parked still answers.
    expect((await rawRequest<unknown>({ method: "GET", path: "/v1/me", token: t })).ok).toBe(true);
  });
  it("an API that cannot be reached, or one older than 1.70.0, reads as parked", async () => {
    const t = token(await tso());
    const base = process.env.ARON_API_BASE_URL;
    process.env.ARON_API_BASE_URL = "http://127.0.0.1:9";
    try {
      expect((await loadMenuAccess(t, "TSO")).deviceManagement).toBe(false);
    } finally {
      process.env.ARON_API_BASE_URL = base;
    }
    expect(withoutParked([{ href: "/admin/mdm" }, { href: "/admin/team" }], false)).toEqual([{ href: "/admin/team" }]);
  });
});

describe("switch on: the pages are back, untouched", () => {
  it("the menu rows return for the roles that had them", () => {
    expect(ids("TSO", true)).toContain("tso-device-otp");
    for (const role of ["SUPPORT", "ADMIN", "SUPERADMIN"] as const) for (const id of ["cfg-devices", "cfg-enrolment", "cfg-device-otps"]) expect(ids(role, true), `${role} ${id}`).toContain(id);
    for (const role of ["ADMIN", "SUPERADMIN"] as const) expect(ids(role, true)).toContain("admin-mdm");
    expect(ids("SUPPORT", true)).not.toContain("admin-mdm");
    expect(withoutParked(MENU, true)).toBe(MENU);
  });
  it("the API says so in /v1/me and serves the routes; the route gate is the same in both states", async () => {
    const t = token(await admin());
    expect((await loadMenuAccess(t, "ADMIN")).deviceManagement).toBe(true);
    expect((await rawRequest<unknown>({ method: "GET", path: "/v1/admin/mdm/devices", token: t })).ok).toBe(true);
    expect(accessFor("SUPPORT", "/admin/devices")).toBe("ok");
    expect(accessFor("TSO", "/admin/mdm")).toBe("forbidden");
  });
});
