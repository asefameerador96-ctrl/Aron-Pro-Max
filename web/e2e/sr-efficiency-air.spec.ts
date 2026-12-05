// The vendor SR Efficiency (AIR) report (docs/reports/04, lane reports-sr): one page per workbook sheet, tabs between them, the table, the Excel export, the empty state
// for a user with no data, and the long Bangla titles. Against the contract mock, like the other report pages (the figures are the backend API test's).
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

const SHEETS: [string, string][] = [
  ["sr-air-summary", "SR Efficiency: Summary"],
  ["sr-air-top-division", "SR Efficiency: Top Division"],
  ["sr-air-top-territory", "SR Efficiency: Top Territory"],
  ["sr-air-top-zone", "SR Efficiency: Top Zone"],
  ["sr-air-top-sr", "SR Efficiency: Top SR"],
  ["sr-air-raw", "SR Efficiency: Raw Data"],
  ["sr-air-first-call", "SR Efficiency: First Call After 10am"],
  ["sr-air-memo-one-sku", "SR Efficiency: Memo With 1 SKU (Cigarette)"],
  ["sr-air-memo-two-sku", "SR Efficiency: Memo With 2 SKU (Cigarette)"],
  ["sr-air-memo-no-blm", "SR Efficiency: Memo With No BLM"],
  ["sr-air-memo-no-internet", "SR Efficiency: Memo With No Internet"],
  ["sr-air-short-calls", "SR Efficiency: Avg Call < 3 Min"],
  ["sr-air-outside-geo", "SR Efficiency: Outside Geo > 10 Calls"],
];

test.beforeEach(async () => {
  await resetMock();
});
const start = async (page: Page, user = "tso334", pw = "tso-pass-1") => {
  await loginOk(page, user, pw);
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
};

for (const [key, title] of SHEETS) {
  test(`${key}: title, sheet tabs, table, Excel`, async ({ page }) => {
    await start(page);
    await page.goto(`/reports/${key}?run=1`);
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(title);
    await expect(page.getByTestId("report-sheets").getByRole("link")).toHaveCount(SHEETS.length);
    await expect(page.getByTestId(`sheet-${key}`)).toHaveAttribute("aria-current", "page");
    await expect(page.getByTestId("report-table")).toBeVisible();
    await expect(page.getByTestId("row-count")).toBeVisible();
    await expect(page.getByTestId("get-excel")).toBeVisible();
  });
}

test("a tab opens the next sheet and keeps the date range", async ({ page }) => {
  await start(page);
  await page.goto("/reports/sr-air-summary?run=1&from=2026-10-04&to=2026-10-04");
  await page.getByTestId("sheet-sr-air-top-zone").click();
  await expect(page).toHaveURL(/\/reports\/sr-air-top-zone\?.*from=2026-10-04/);
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("SR Efficiency: Top Zone");
});

test("a user with no data in reach gets the empty state, not an error", async ({ page }) => {
  await start(page, "tso999", "tso-pass-3");
  await page.goto("/reports/sr-air-raw?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});

test("Bangla titles on a narrow phone-width screen wrap and never scroll the page sideways", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1"); // the signed-in marker is a desktop element, so narrow the screen after it
  await page.setViewportSize({ width: 360, height: 780 });
  await page.goto("/reports/sr-air-memo-one-sku?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("এসআর দক্ষতা: ১ এসকেইউ মেমো (সিগারেট)");
  await expect(page.getByTestId("report-sheets")).toBeVisible();
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(1);
});
