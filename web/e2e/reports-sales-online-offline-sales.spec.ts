// Online/Offline Sales (docs/reports/11): cigarette sticks by the online or offline flag. Lane reports-sales: the page is the generic report engine over the server's definition; this spec holds its states.
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});
const PATH = "/reports/online-offline-sales?run=1";
const start = async (page: Page, user = "tso334", pw = "tso-pass-1") => {
  await loginOk(page, user, pw);
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
};

test("the page shows the rows of the caller's reach with the filters, the totals and Get Excel", async ({ page }) => {
  await start(page);
  await page.goto(PATH);
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Online Offline Sales");
  // contract 1.66.0: the four sheets of the vendor workbook as one file (an export job on the server)
  await expect(page.getByTestId("get-workbook")).toHaveAttribute("href", /book=1/);
  await expect(page.getByTestId("report-filters")).toBeVisible();
  await expect(page.getByTestId("report-table")).toBeVisible();
  await expect(page.getByTestId("row-count")).toBeVisible();
  await expect(page.getByTestId("get-excel")).toBeVisible();
});

test("in Bangla the title and the digits are Bangla", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto(PATH);
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("অনলাইন অফলাইন বিক্রি");
  await expect(page.getByTestId("row-count")).toContainText(/[০-৯]/);
});

test("a user whose reach holds no route sees the empty state, not another territory's rows", async ({ page }) => {
  await start(page, "tso999", "tso-pass-3");
  await page.goto(PATH);
  await expect(page.getByTestId("table-empty")).toBeVisible();
});
