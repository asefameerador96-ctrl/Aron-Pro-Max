// The vendor Download and Upload Log (docs/reports/05, lane reports-sr): one date, one row per route; against the contract mock (the figures are the backend API test's).
import { expect, test } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

test("Download and Upload Log: title, one-date filter, table and Excel", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/download-upload-log?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Download Upload Log Report");
  await expect(page.getByTestId("report-table")).toBeVisible();
  await expect(page.getByTestId("row-count")).toBeVisible();
  await expect(page.getByTestId("get-excel")).toBeVisible();
  await expect(page.locator('input[name="date"]')).toHaveCount(1); // a single date, not a range
});

test("Download and Upload Log: a user with no data in reach gets the empty state", async ({ page }) => {
  await loginOk(page, "tso999", "tso-pass-3");
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto("/reports/download-upload-log?run=1");
  await expect(page.getByTestId("table-empty")).toBeVisible();
  await expect(page.getByTestId("report-error")).toHaveCount(0);
});

test("Download and Upload Log in Bangla on a phone-width screen does not scroll the page sideways", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1"); // the signed-in marker is a desktop element, so narrow the screen after it
  await page.setViewportSize({ width: 360, height: 780 });
  await page.goto("/reports/download-upload-log?run=1");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("ডাউনলোড আপলোড লগ রিপোর্ট");
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(1);
});
