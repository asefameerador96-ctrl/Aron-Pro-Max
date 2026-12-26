// The vendor Final Submit Log (docs/reports/06, lane reports-sr): one date, one row per zone, the Done / Not Done filter; against the contract mock.
import { excelRequest } from "./excel-request";
import { expect, test } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

test("Final Submit Log: title, Submit status filter, table and Excel", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/final-submit-zone-log?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Final Submit Log Report");
  await expect(page.getByTestId("filter-submit-status")).toBeVisible();
  await expect(page.getByTestId("filter-submit-status").locator("option")).toHaveText(["Select Status", "Done", "Not Done"]);
  await expect(page.getByTestId("report-table")).toBeVisible();
  await expect(page.getByTestId("get-excel")).toBeVisible();
});

test("Final Submit Log: the chosen status is kept in the page address and the Excel link", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/final-submit-zone-log?run=1&submit=not_done");
  await expect(page.getByTestId("filter-submit-status")).toHaveValue("not_done");
  expect(await excelRequest(page)).toMatch(/submit=not_done/);
});

test("Final Submit Log: a user with no data in reach gets the empty state", async ({ page }) => {
  await loginOk(page, "tso999", "tso-pass-3");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/final-submit-zone-log?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});
