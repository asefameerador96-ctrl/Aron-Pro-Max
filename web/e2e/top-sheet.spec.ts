// The Top Sheet of the current portal (D-PORTAL-PARITY-10) against the mock: legend, Total by default, three rows of headings, grades by location level.
import AxeBuilder from "@axe-core/playwright";
import { expect, test } from "@playwright/test";
import { hydrated, loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

test("top sheet: opens with its legend, reads by route on Total, then by zone", async ({ page }) => {
  await loginOk(page, "nat1", "nat-pass-1");
  await page.context().addCookies([{ name: "aron_locale", value: "en", url: "http://127.0.0.1:3100" }]);
  await page.goto("/reports/tso-top-sheet");
  await expect(page.getByTestId("grade-legend").getByRole("listitem")).toHaveCount(4);
  await expect(page.getByTestId("report-table")).toHaveCount(0);
  await expect(page.getByTestId("filter-brand-text")).toHaveText("Total,");
  await expect(page.getByTestId("filter-location")).toHaveValue("route");

  await hydrated(page.getByTestId("get-data"));
  await page.getByTestId("get-data").click();
  const table = page.getByTestId("report-table");
  await expect(table.locator("thead tr")).toHaveCount(3);
  await expect(table.locator("thead tr").nth(0)).toContainText("Total Routes");
  await expect(table.locator("thead tr").nth(1).locator("th")).toHaveText(["Sales", "Memo"]);
  await expect(table.locator("thead tr").nth(2).locator("th")).toHaveText(["A", "B", "C", "D", "A", "B", "C", "D"]);
  await expect(table.locator('tbody td[data-col="total_routes"]').first()).toHaveText("1");
  await expect(page.getByTestId("report-pager")).toHaveCount(0);
  const axe = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa"]).analyze();
  expect(axe.violations.map((v) => `${v.id}: ${v.nodes.length}`)).toEqual([]);

  await page.getByTestId("filter-location").selectOption("zone");
  await page.getByTestId("get-data").click();
  await expect(page).toHaveURL(/location=zone/);
  await expect(table.locator('th[data-col="route"]')).toHaveCount(0);
  await expect(table.locator('th[data-col="zone"]')).toHaveCount(1);
});
