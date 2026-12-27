// The promotion report page (lane reports-master, docs/reports/09): the spec's columns, the category filter, the empty state for a scope with no memos, Bangla title, and the
// link from the promotion dashboard to this export.
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

async function start(page: Page, user: [string, string], english = true) {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await loginOk(page, user[0], user[1]);
  if (english) { await page.getByTestId("user-menu").locator("summary").click(); await page.getByRole("link", { name: "English" }).click(); }
}

test("the promotion report shows the spec's columns, one row per promotion and discount type, with the export buttons", async ({ page }) => {
  await start(page, ["tso334", "tso-pass-1"]);
  await page.goto("/reports/promotion?run=1");
  await expect(page.getByTestId("report-promotion")).toBeVisible();
  for (const col of ["business_date", "route_code", "brand", "discount_type", "volume", "value_mtk"]) await expect(page.locator(`th[data-col="${col}"]`)).toBeVisible();
  await expect(page.locator('tbody td[data-col="discount_type"]', { hasText: "Absolute Cash" }).first()).toBeVisible();
  await expect(page.locator('tbody td[data-col="discount_type"]', { hasText: "Product Discount" }).first()).toBeVisible();
  await expect(page.getByTestId("report-totals")).toHaveCount(0); // the pages of the current portal carry no totals line
  await expect(page.getByTestId("get-excel")).toBeVisible();
});

test("the category filter keeps only the rows of that category", async ({ page }) => {
  await start(page, ["tso334", "tso-pass-1"]);
  await page.goto("/reports/promotion?run=1&category=2");
  await expect(page.locator('tbody td[data-col="category"]', { hasText: "lighter" }).first()).toBeVisible();
  await expect(page.locator('tbody td[data-col="category"]', { hasText: "cigarette" })).toHaveCount(0);
});

test("a scope with no memo reads the empty state, and the title is in Bangla by default", async ({ page }) => {
  await start(page, ["tso999", "tso-pass-3"], false);
  await page.goto("/reports/promotion?run=1");
  await expect(page.getByTestId("report-promotion").getByRole("heading", { level: 1 })).toContainText("ডিসকাউন্ট রিপোর্ট"); // the current portal's name (lane portal-familiarity)
  await expect(page.getByTestId("table-empty")).toBeVisible();
});

test("the promotion dashboard links to the report with the same dates", async ({ page }) => {
  await start(page, ["nat1", "nat-pass-1"]);
  await page.goto("/promotions?from=2026-11-01&to=2026-11-07");
  await expect(page.getByTestId("promo-export").getByRole("link")).toHaveAttribute("href", "/reports/promotion?from=2026-11-01&to=2026-11-07");
  await page.getByTestId("promo-group-discount_type").click();
  await expect(page).toHaveURL(/group_by=discount_type/);
  await expect(page.getByTestId("promo-row")).toHaveCount(3);
  await page.getByTestId("promo-category").selectOption("lighter");
  await page.getByTestId("promo-form").getByRole("button").click();
  await expect(page).toHaveURL(/category=lighter/);
});
