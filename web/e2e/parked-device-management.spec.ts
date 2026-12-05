// Enrolment and device management PARKED (owner instruction 2026-12-05, docs/parked-enrolment-device-management.md): with the server switch off
// (Me.device_management false, as every deployed environment) no menu offers the pages and a direct URL is the normal not-found; with it on they
// are back. The rest of the e2e suite runs with the switch on and keeps proving the parked pages themselves (mdm.spec, config-journeys, admin-states).
import { expect, test, type Page } from "@playwright/test";
import { MOCK, loginOk, resetMock } from "./helpers";

const park = (on: boolean) => fetch(`${MOCK}/__mock/device-management`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ on }) });
const PARKED = ["/admin/enrolment", "/admin/devices", "/admin/devices/1", "/admin/devices/1/replace", "/admin/device-otps", "/admin/mdm", "/admin/mdm/policies", "/admin/mdm/policies/new", "/admin/mdm/enrolment", "/admin/mdm/alerts", "/admin/mdm/activity", "/admin/mdm/devices/1"];
const LINKS = ["/admin/enrolment", "/admin/devices", "/admin/device-otps", "/admin/mdm", "/device-otp"];

test.beforeEach(async () => {
  await resetMock();
});
test.afterEach(async () => {
  await park(true);
});

async function noParkedLink(page: Page) {
  for (const href of LINKS) await expect(page.locator(`a[href="${href}"]`), href).toHaveCount(0); // by address: a closed menu parent must not hide one
}

test("parked: an Admin is offered no enrolment, device, device-OTP or MDM page, and each direct URL is the normal not-found", async ({ page }) => {
  await park(false);
  await loginOk(page, "admin1", "admin-pass-1", "123456");
  await page.goto("/admin");
  await expect(page.locator('a[href="/admin/releases"]').first()).toBeAttached(); // the menu is there, and what is not parked stays in it
  await noParkedLink(page);
  for (const p of PARKED) {
    const res = await page.goto(p);
    expect(res?.status(), p).toBe(404);
    await expect(page.getByTestId("page-not-found"), p).toBeVisible();
    await expect(page.getByTestId("api-error"), p).toHaveCount(0);
    await noParkedLink(page);
  }
  // The pages that used to read the device list still open.
  expect((await page.goto("/admin/releases"))?.status()).toBe(200);
  await expect(page.getByTestId("page-not-found")).toHaveCount(0);
});

test("parked: a TSO has no Device OTP entry and /device-otp is the normal not-found", async ({ page }) => {
  await park(false);
  await loginOk(page, "tso334", "tso-pass-1");
  await noParkedLink(page);
  const res = await page.goto("/device-otp");
  expect(res?.status()).toBe(404);
  await expect(page.getByTestId("page-not-found")).toBeVisible();
});

test("switched on: the same pages are served and offered again", async ({ page }) => {
  await loginOk(page, "admin1", "admin-pass-1", "123456");
  await page.goto("/admin");
  for (const href of ["/admin/enrolment", "/admin/devices", "/admin/device-otps", "/admin/mdm"]) await expect(page.locator(`a[href="${href}"]`).first(), href).toBeAttached();
  for (const p of ["/admin/enrolment", "/admin/devices", "/admin/device-otps", "/admin/mdm", "/admin/mdm/policies"]) {
    expect((await page.goto(p))?.status(), p).toBe(200);
    await expect(page.getByTestId("page-not-found"), p).toHaveCount(0);
  }
});
