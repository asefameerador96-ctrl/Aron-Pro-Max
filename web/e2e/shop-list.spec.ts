// The shop list of a campaign and the Astha retailers of a quarter, loaded from a workbook (D-CAMPAIGN-SHOPS-01), and the campaign settings of the programme form.
import { expect, test, type Page } from "@playwright/test";
import writeExcelFile from "write-excel-file/node";
import { hydrated, loginOk, resetMock } from "./helpers";

test.beforeEach(async () => { await resetMock(); });

// The mock users read Bangla; the assertions read English.
const english = async (page: Page) => { await page.getByTestId("user-menu").locator("summary").click(); await page.getByRole("link", { name: "English" }).click(); await page.waitForLoadState("networkidle"); };
const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const book = async (rows: (string | number | null)[][]) => ({ name: "list.xlsx", mimeType: XLSX, buffer: await writeExcelFile(rows.map((r) => r.map((value) => (value === null ? null : { value })))).toBuffer() });

test("a campaign: settings, products and rewards in the form, then its shops from the business's list", async ({ page }) => {
  await loginOk(page, "super1", "super-pass-1", "123456");
  await english(page);
  await page.goto("/admin/loyalty/new");
  await hydrated(page.getByTestId("lf-submit"));
  await page.locator("#lf-kind").selectOption("campaign");
  await page.locator("#lf-code").fill("MAXIM-JAN");
  await page.locator("#lf-name-en").fill("Maxim January");
  await page.locator("#lf-from").fill("2027-01-01");
  await page.locator("#lf-to").fill("2027-01-31");
  await expect(page.getByTestId("lf-camp")).toBeVisible();
  await page.locator("#lf-camp-memo").fill("100");
  await page.locator("#lf-camp-day").fill("16");
  await page.locator("#lf-camp-pct").fill("40");
  await page.getByTestId("lf-add-tier").click();
  await page.locator("#lf-tier-0-code").fill("silver");
  await page.locator("#lf-tier-0-en").fill("Silver");
  await page.locator("#lf-tier-0-threshold").fill("2000");
  await page.locator("#lf-tier-0-reward").fill("3000");
  await page.locator("#lf-qual-item").selectOption({ index: 1 });
  await page.getByTestId("lf-qual-add").click();
  await expect(page.getByTestId("lf-qual").locator("li")).toHaveCount(1);
  await page.locator("#lf-reason").fill("Owner approved this campaign");
  await page.getByTestId("lf-submit").click();
  await expect(page.getByTestId("loyalty-detail-page")).toBeVisible();
  await expect(page.getByTestId("programme-campaign")).toContainText("3,000");

  await page.locator("#shl-memo").fill("14");
  await page.getByTestId("shl-file").setInputFiles(await book([
    ["Maxim list"], ["Brand Dept."],
    ["SL", "Outlets Name", "C Code", "Maxim", null], [null, null, null, "Proposed Monthly Target", "Category"],
    [1, "Shop A", "SHOP-21", 2000, "Silver"], [2, "Shop B", "NOBODY", 2000, "Silver"],
  ]));
  await page.getByTestId("shl-check").click();
  await expect(page.getByTestId("shl-server-issues")).toContainText("Sheet row 6");
  await page.getByTestId("shl-flag-skip_errors").check();
  await page.getByTestId("shl-check").click();
  await page.getByTestId("shl-upload").locator("textarea").fill("List of the brand department");
  await page.getByTestId("shl-commit").click();
  await expect(page.getByTestId("form-ok")).toBeVisible();
  await page.reload();
  await expect(page.getByText("SHOP-21 · Mock shop 21")).toBeVisible();
});

test("Astha retailers: the quarter's list is checked, stored, and a list with an unknown shop names its row", async ({ page }) => {
  await loginOk(page, "madmin1", "admin-pass-1", "123456");
  await english(page);
  await page.goto("/admin/loyalty");
  await page.getByTestId("astha-retailers-link").click();
  await expect(page.getByTestId("astha-retailers-page")).toBeVisible();
  await hydrated(page.getByTestId("ast-file"));
  await page.getByTestId("ast-file").setInputFiles(await book([["C Code", "std_target", "memo_target"], ["SHOP-5", 5000, 12], ["GONE", 100, 2]]));
  await page.getByTestId("ast-check").click();
  await expect(page.getByTestId("ast-server-issues")).toContainText("Sheet row 3");
  await expect(page.getByTestId("ast-server-issues").locator("li")).toHaveCount(1); // one line for the row, not one per month
  await page.getByTestId("ast-leave-out").click();
  await page.getByTestId("ast-check").click();
  await expect(page.getByTestId("ast-summary")).toContainText("3");
  await page.getByTestId("ast-upload").locator("textarea").fill("Astha list of the quarter");
  await page.getByTestId("ast-commit").click();
  await expect(page.getByTestId("form-ok")).toBeVisible();
});
