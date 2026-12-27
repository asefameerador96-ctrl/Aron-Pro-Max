// D-PORTAL-PARITY-19 (owner ruling 2026-12-28): the portal opens in English for everyone; Bangla is the user's own choice and stays.
// The report pages have no lock button (it stays on the audit log).
import { expect, test } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.use({ storageState: { cookies: [], origins: [] } });
test.beforeEach(async () => {
  await resetMock();
});

test("a new browser: English on the sign-in page and after it, also for an account stored as Bangla; a chosen Bangla stays", async ({ page }) => {
  await page.goto("/login");
  await expect(page.locator("html")).toHaveAttribute("lang", "en");
  await loginOk(page, "nat1", "nat-pass-1");
  await expect(page.locator("html")).toHaveAttribute("lang", "en");
  await page.getByTestId("user-menu").locator("summary").click();
  await page.getByRole("link", { name: "বাংলা" }).click();
  await expect(page.locator("html")).toHaveAttribute("lang", "bn");
  await page.context().clearCookies({ name: /^aron_(sess|rt)$/ });
  await loginOk(page, "nat1", "nat-pass-1");
  await expect(page.locator("html")).toHaveAttribute("lang", "bn");
});

test("the language an earlier sign-in stored by itself is not a choice: English", async ({ page, baseURL }) => {
  await page.context().addCookies([{ name: "aron_locale", value: "bn", url: baseURL! }]);
  await loginOk(page, "admin1", "admin-pass-1", "123456");
  await expect(page.locator("html")).toHaveAttribute("lang", "en");
});

test("an administrator has no lock button on a report and keeps it on the audit log", async ({ page }) => {
  await loginOk(page, "admin1", "admin-pass-1", "123456");
  await page.goto("/reports/route-std");
  await expect(page.getByTestId("get-data")).toBeVisible();
  await expect(page.getByTestId("pii-open")).toHaveCount(0);
  await page.goto("/admin/audit");
  await expect(page.getByTestId("pii-open")).toBeVisible();
});
