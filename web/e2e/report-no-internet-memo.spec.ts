// By Outlet No Internet Memo: docs/reports/12, layout b (contract 1.42.0). Against the seeded mock: Sale_Status, Internet_Speed, Data_Connection and Zero_Sale per day, the owner's name kept out
// without the personal-data permission, the empty state outside the scope, Get Excel, the Bangla title with Bengali digits, and a phone-width page (long Bangla names).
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

test("no-internet-memo: four columns per day, the speed empty, no personal column", async ({ page }) => {
  await start(page);
  await page.goto("/reports/no-internet-memo?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("By Outlet No Internet Memo");
  await expect(page.getByTestId("report-by-outlet-no-internet-memo")).toBeVisible();
  for (const m of ["sale_status", "internet_speed", "data_connection", "zero_sale"]) await expect(page.locator(`th[data-col="d20261007_${m}"]`)).toBeVisible();
  await expect(page.locator('td[data-col="d20261007_data_connection"]').first()).toHaveText("No");
  await expect(page.locator('th[data-col="owner_name"]')).toHaveCount(0);
  await expect(page.getByTestId("get-excel")).toBeVisible();
  await expect(page.getByText("Gulshan")).toHaveCount(0);
});

test("no-internet-memo: a user with nothing in scope sees the empty state, not an error", async ({ page }) => {
  await start(page, "tso999", "tso-pass-3");
  await page.goto("/reports/no-internet-memo?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});

test("no-internet-memo: Bangla title with Bengali digits, long Bangla names keep the page inside the phone width", async ({ page }) => {
  await longNames(true);
  try {
    await loginOk(page, "tso334", "tso-pass-1");
    await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
    await page.getByRole("link", { name: "বাংলা" }).click();
    await page.setViewportSize({ width: 360, height: 740 });
    await page.goto("/reports/no-internet-memo?run=1");
    await expect(page.getByRole("heading", { level: 1 })).toHaveText("আউটলেট অনুযায়ী ইন্টারনেট ছাড়া মেমো");
    await expect(page.getByTestId("row-count")).toContainText(/[০-৯]/);
    const over = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(over, `the page overflows by ${over}px`).toBeLessThanOrEqual(1);
  } finally {
    await longNames(false);
  }
});
