// A screen that needs a place asks for its code or name, never for a database number (kit/id-picker.tsx).
import { expect, test } from "@playwright/test";
import { hydrated, loginOk, pick, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

test("holiday: the zone is found by name, a name that was not picked is refused, a new level empties the place", async ({ page }) => {
  await loginOk(page, "madmin1", "admin-pass-1", "123456");
  await page.goto("/admin/calendar");
  await hydrated(page.locator("#f-scope_type"));
  await page.locator("#f-scope_type").selectOption("zone");
  const box = page.locator("#f-scope_id");
  await box.fill("no such zone");
  await expect(page.locator("#f-scope_id-list")).not.toContainText("Mirpur");
  await page.getByTestId("holiday-form").locator('button[type="submit"]').click();
  await expect(page.getByTestId("error-f-scope_id")).toBeVisible();
  await pick(page, "#f-scope_id", "Mirpur");
  await expect(box).toHaveValue(/Mirpur/);
  await page.locator("#f-scope_type").selectOption("territory");
  await expect(page.locator("#f-scope_id")).toHaveValue("");
});

test("calendar: a day for the whole company asks for no place", async ({ page }) => {
  await loginOk(page, "madmin1", "admin-pass-1", "123456");
  await page.goto("/admin/calendar");
  await hydrated(page.locator("#f-scope_type"));
  await expect(page.locator("#f-scope_id")).toHaveCount(0);
  await page.locator("#f-scope_type").selectOption("zone");
  await expect(page.locator("#f-scope_id")).toBeVisible();
});

test("geofence: the place is chosen by name and still named after the page reloads", async ({ page }) => {
  await loginOk(page, "madmin1", "admin-pass-1", "123456");
  await page.goto("/admin/config/geofence");
  const form = page.getByTestId("scope-picker");
  await hydrated(form.locator('select[name="level"]'));
  await form.locator('select[name="level"]').selectOption("zone");
  await pick(page, "#geo-area", "Mirpur");
  await form.locator('button[type="submit"]').click();
  await expect(page).toHaveURL(/level=zone&id=\d+/);
  await expect(page.locator("#geo-area")).toHaveValue(/Mirpur/);
});
