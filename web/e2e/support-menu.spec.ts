// SUPPORT lands on sync health and is refused the other dashboard pages with a real 403 (docs/24 s8.5; nothing here needs a backend change).
import { expect, test } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

test("SUPPORT lands on /sync-health, sees no report menu, and is refused the other dashboard pages", async ({ page }) => {
  await loginOk(page, "support1", "support-pass-1", "123456");
  await expect(page).toHaveURL(/\/sync-health/); // the login lands on "/", which sends SUPPORT to sync health
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await expect(page).toHaveURL(/\/sync-health/);
  await expect(page.locator("h1").first()).toBeVisible();
  await expect(page.getByTestId("zone-table")).toBeVisible(); // runs on the sync-health read alone
  await expect(page.getByTestId("sync-login").getByTestId("not-available")).toBeVisible();
  await expect(page.locator('a[href="/reports/retailers"]')).toHaveCount(0); // by address: a closed parent must not hide it
  for (const p of ["/daily-tracking", "/reports/retailers", "/leave"]) {
    const res = await page.goto(p);
    expect(res?.status(), p).toBe(403);
  }
});

test("SUPPORT reads the weekend days on the calendar through its resolve grant, without the edit form", async ({ page }) => {
  await loginOk(page, "support1", "support-pass-1", "123456");
  const res = await page.goto("/admin/calendar");
  expect(res?.status()).toBe(200);
  await expect(page.getByTestId("weekend-days")).not.toHaveText("—");
  await expect(page.getByTestId("weekend-form")).toHaveCount(0);
  await expect(page.getByTestId("weekend-unavailable")).toHaveCount(0);
});
