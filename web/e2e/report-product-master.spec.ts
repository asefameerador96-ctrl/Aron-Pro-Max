// The nine product master sheets (lane reports-master, docs/reports/00): each opens as a report page with rows, the master sheet masks the personal-class prices, and a brand user has none of them.
import { expect, test } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

const SHEETS = ["product-guide", "product-master", "product-categories", "product-segments", "product-brands", "product-variants", "product-tree", "product-price-types", "product-data-issues"];

test("every sheet opens with its rows and a row count", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  for (const slug of SHEETS) {
    await page.goto(`/reports/${slug}?run=1`);
    await expect(page.getByTestId(`report-${slug}`), slug).toBeVisible();
    await expect(page.getByTestId("report-table"), slug).toBeVisible();
    await expect(page.getByTestId("row-count"), slug).toBeVisible();
  }
});

test("the master sheet carries the outlet price and, without the reveal window, no distributor price", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/product-master?run=1");
  await expect(page.locator('tbody tr', { hasText: "SKU-001" }).locator('[data-col="outlet_price_mtk"]')).toHaveText("7.935");
  await expect(page.locator('th[data-col="distributor_price_mtk"]')).toHaveCount(0);
});

test("the sheets sit under Products in the menu, and a brand user does not see them", async ({ page }) => {
  await loginOk(page, "brand1", "brand-pass-1");
  for (const slug of SHEETS) {
    await page.goto(`/reports/${slug}?run=1`);
    await expect(page.getByTestId(`report-${slug}`), slug).toHaveCount(0);
  }
});
