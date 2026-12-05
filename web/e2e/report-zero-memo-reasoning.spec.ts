// By Outlet Zero Memo Reasoning: docs/reports/12, layout a (contract 1.42.0). Against the seeded mock: Sales_Status and Reason per day, the owner's name kept out without the personal-data
// permission, the empty state outside the scope, Get Excel, the Bangla title with Bengali digits, and a phone-width page that scrolls the table inside its own region (long Bangla names).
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

test("zero-memo-reasoning: the SR, the outlet and a Sales_Status and Reason per day; no personal column", async ({ page }) => {
  await start(page);
  await page.goto("/reports/zero-memo-reasoning?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("By Outlet Zero Memo Reasoning");
  await expect(page.getByTestId("report-by-outlet-zero-memo-reasoning")).toBeVisible();
  await expect(page.locator('th[data-col="sr_id"]')).toContainText("Sr_Id");
  await expect(page.locator('th[data-col="d20261007_sales_status"]')).toContainText("Sales_Status");
  await expect(page.locator('th[data-col="d20261007_reason"]')).toContainText("Reason");
  await expect(page.locator('td[data-col="d20261007_reason"]').first()).toHaveText("Stock Available");
  await expect(page.locator('th[data-col="owner_name"]')).toHaveCount(0);
  await expect(page.getByTestId("get-excel")).toBeVisible();
  await expect(page.getByText("Gulshan")).toHaveCount(0);
});

test("zero-memo-reasoning: a user with nothing in scope sees the empty state, not an error", async ({ page }) => {
  await start(page, "tso999", "tso-pass-3");
  await page.goto("/reports/zero-memo-reasoning?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});

test("zero-memo-reasoning: Bangla title with Bengali digits, long Bangla names keep the page inside the phone width", async ({ page }) => {
  await longNames(true);
  try {
    await loginOk(page, "tso334", "tso-pass-1");
    await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
    await page.getByRole("link", { name: "বাংলা" }).click();
    await page.setViewportSize({ width: 360, height: 740 });
    await page.goto("/reports/zero-memo-reasoning?run=1");
    await expect(page.getByRole("heading", { level: 1 })).toHaveText("আউটলেট অনুযায়ী জিরো মেমোর কারণ");
    await expect(page.getByTestId("row-count")).toContainText(/[০-৯]/);
    const over = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
    expect(over, `the page overflows by ${over}px`).toBeLessThanOrEqual(1);
  } finally {
    await longNames(false);
  }
});
