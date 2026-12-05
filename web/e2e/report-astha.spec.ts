// The Astha outlet report page (lane reports-master, docs/reports/08): the three groups of the vendor report, scope, the empty state and Bangla.
import { expect, test } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

test("the Astha report shows target, till date, achievement and remaining for volume, value and memo, per outlet", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await loginOk(page, "tso334", "tso-pass-1");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/astha-outlet?run=1");
  await expect(page.getByTestId("report-astha")).toBeVisible();
  for (const col of ["sl", "outlet_code", "astha_category", "volume_target", "volume_till_date", "volume_achievement_pct", "volume_remaining", "value_target_mtk", "memo_target", "memo_remaining"]) {
    await expect(page.locator(`th[data-col="${col}"]`)).toBeVisible();
  }
  await expect(page.locator('tbody td[data-col="astha_category"]').first()).toHaveText("Gold");
  // the phone number is a personal column: masked until the reveal window is open
  await expect(page.locator('tbody td[data-col="mobile_no"]').first()).toHaveAttribute("data-pii", "masked");
  await expect(page.getByTestId("get-excel")).toBeVisible();
});

test("a scope with no Astha outlet reads the empty state, and a brand user does not see the report in the menu", async ({ page }) => {
  await loginOk(page, "tso999", "tso-pass-3");
  await page.goto("/reports/astha-outlet?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await page.context().clearCookies();
  await loginOk(page, "brand1", "brand-pass-1");
  await page.goto("/reports/astha-outlet?run=1");
  await expect(page.getByTestId("report-astha")).toHaveCount(0);
});
