// By Outlet Geo Capture: docs/reports/10 (contract 1.42.0). Against the seeded mock: Capture_Count and Is_Base_Update per outlet of the caller's scope only, the empty state outside it,
// Get Excel, the Bangla title with Bengali digits, and a phone-width page that scrolls the table inside its own region (long Bangla names).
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

test("by-outlet-geo-capture: Capture_Count and Is_Base_Update per outlet, only the caller's own outlets", async ({ page }) => {
  await start(page);
  await page.goto("/reports/by-outlet-geo-capture?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("By Outlet Geo Capture");
  await expect(page.getByTestId("report-by-outlet-geo-capture")).toBeVisible();
  await expect(page.locator('th[data-col="capture_count"]')).toContainText("Capture_Count");
  await expect(page.locator('th[data-col="is_base_update"]')).toContainText("Is_Base_Update");
  await expect(page.locator('td[data-col="is_base_update"]', { hasText: "Yes" }).first()).toBeVisible();
  await expect(page.getByTestId("report-totals")).toBeVisible();
  await expect(page.getByTestId("get-excel")).toBeVisible();
  await expect(page.getByText("Gulshan")).toHaveCount(0);
});

test("by-outlet-geo-capture: a user with nothing in scope sees the empty state, not an error", async ({ page }) => {
  await start(page, "tso999", "tso-pass-3");
  await page.goto("/reports/by-outlet-geo-capture?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});

test("by-outlet-geo-capture: Bangla title with Bengali digits, long Bangla names keep the page inside the phone width", async ({ page }) => {
  await longNames(true);
  try {
    await loginOk(page, "tso334", "tso-pass-1");
    await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
    await page.getByRole("link", { name: "বাংলা" }).click();
    await page.setViewportSize({ width: 360, height: 740 });
    await page.goto("/reports/by-outlet-geo-capture?run=1");
    await expect(page.getByRole("heading", { level: 1 })).toHaveText("আউটলেট অনুযায়ী জিও ক্যাপচার");
    await expect(page.getByTestId("row-count")).toContainText(/[০-৯]/);
    const over = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(over, `the page overflows by ${over}px`).toBeLessThanOrEqual(1);
  } finally {
    await longNames(false);
  }
});
