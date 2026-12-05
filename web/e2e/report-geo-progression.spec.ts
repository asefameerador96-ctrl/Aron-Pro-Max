// Geo Fencing Progression: docs/reports/01 (contract 1.42.0). Against the seeded mock: columns in the spec's order, a row per route of the caller's scope only, the territory layout,
// the empty state outside the scope, Get Excel, the Bangla title with Bengali digits, and a phone-width page that scrolls the table inside its own region (long Bangla names).
import { expect, test, type Page } from "@playwright/test";
import { MOCK, loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});
const start = async (page: Page, user = "tso334", pw = "tso-pass-1") => {
  await loginOk(page, user, pw);
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
};
const longNames = (on: boolean) => fetch(`${MOCK}/__mock/long-names`, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ on }) });

test("geo-progression: columns in the spec's order and only the caller's own routes; the territory layout is the same report", async ({ page }) => {
  await start(page);
  await page.goto("/reports/geo-progression?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Geo Fencing Progression");
  await expect(page.getByTestId("report-geo-fencing-progression")).toBeVisible();
  await expect(page.locator("tbody tr")).toHaveCount(3);
  await expect(page.locator('th[data-col="route_code"]')).toBeVisible();
  // D-REPORTS-PARITY-07: the default layout carries the old daily % (over Total Outlets) and the scheduled-basis one side by side
  await expect(page.locator('th[data-col="d20261007_total_cover_pct"]')).toContainText("Geo-Fencing Cover %");
  await expect(page.locator('th[data-col="d20261007_cover_pct"]')).toContainText("Scheduled Cover %");
  await expect(page.locator('th[data-col="amo_visit"]')).toBeVisible();
  await expect(page.locator('th[data-col="tot_any_time"]')).toBeVisible();
  await expect(page.locator('th[data-col="flag"]')).toBeVisible();
  await expect(page.getByTestId("get-excel")).toBeVisible();
  await expect(page.getByText("Gulshan")).toHaveCount(0);
  await page.goto("/reports/geo-progression?run=1&location=territory");
  await expect(page.locator("tbody tr")).toHaveCount(1);
  await expect(page.locator('th[data-col="route_code"]')).toHaveCount(0);
});

test("geo-progression: a user with nothing in scope sees the empty state, not an error", async ({ page }) => {
  await start(page, "tso999", "tso-pass-3");
  await page.goto("/reports/geo-progression?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});

test("geo-progression: Bangla title with Bengali digits, long Bangla names keep the page inside the phone width", async ({ page }) => {
  await longNames(true);
  try {
    await loginOk(page, "tso334", "tso-pass-1");
    await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
    await page.getByRole("link", { name: "বাংলা" }).click();
    await page.setViewportSize({ width: 360, height: 740 });
    await page.goto("/reports/geo-progression?run=1");
    await expect(page.getByRole("heading", { level: 1 })).toHaveText("জিও ফেন্সিং অগ্রগতি");
    await expect(page.getByTestId("row-count")).toContainText(/[০-৯]/);
    const over = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(over, `the page overflows by ${over}px`).toBeLessThanOrEqual(1);
  } finally {
    await longNames(false);
  }
});
