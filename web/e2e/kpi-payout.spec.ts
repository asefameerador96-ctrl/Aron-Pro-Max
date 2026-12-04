// SR KPI payout (lane kpi-payout, contract 1.65.0) against the mock (mock/kpi-payout.ts): the KPI Portal Owner copies a month with a
// multiplier, changes and publishes it; an ADMIN without module kpi is refused; a TSO reads the KPI Report of own territory and gets the Excel.
import { expect, test, type Page } from "@playwright/test";
import { hydrated, loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

// The assertions read the English strings and Latin digits; the sign-in sets the language of the user, so the cookie follows it.
const english = (page: Page) => page.context().addCookies([{ name: "aron_locale", value: "en", url: "http://127.0.0.1:3100" }]);

test("kpi plan: copy November with a 200 % multiplier, then change the threshold and publish December", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await english(page);
  await page.goto("/admin/kpi-plans");
  await expect(page.getByTestId("kp-table")).toContainText("SR KPI November 2026");
  await expect(page.getByTestId("kp-total-2026-11")).toContainText("2,500");
  expect((await page.locator("main").innerText()).toLowerCase()).not.toContain("configurator");

  // the copy needs a reason; with one, December appears as a draft with every amount doubled
  await hydrated(page.getByTestId("kp-copy-submit"));
  await expect(page.getByTestId("kp-copy-to")).toHaveValue("2026-12");
  await page.getByTestId("kp-copy-multiplier").fill("200");
  await page.getByTestId("kp-copy-submit").click();
  await expect(page.getByTestId("kp-copy-error")).toBeVisible();
  await page.getByTestId("kp-copy-reason").fill("The SR total is doubled from this month");
  await page.getByTestId("kp-copy-submit").click();
  await expect(page.getByTestId("kp-copy-ok")).toBeVisible();
  await expect(page.getByTestId("kp-total-2026-12")).toContainText("5,000");
  await expect(page.getByTestId("kp-status-2026-12")).toHaveText("Draft");

  // open December: the amounts are the doubled ones; a threshold above the cap is refused before anything is sent
  await page.getByTestId("kp-open-2026-12").click();
  await expect(page.getByTestId("kp-copied")).toContainText("200.00");
  await hydrated(page.getByTestId("kp-save"));
  await expect(page.getByTestId("kp-a-taka-0")).toHaveValue("1000");
  await expect(page.getByTestId("kp-standard-total")).toContainText("5,000");
  await page.getByTestId("kp-threshold").fill("130");
  await page.getByTestId("kp-reason").fill("December rule of the SR KPI");
  await page.getByTestId("kp-save").click();
  await expect(page.getByTestId("kp-error")).toContainText("above_cap");
  await page.getByTestId("kp-threshold").fill("75");
  await page.getByTestId("kp-a-taka-0").fill("1200.50");
  await page.getByTestId("kp-status").selectOption("published");
  await page.getByTestId("kp-save").click();
  await expect(page.getByTestId("kp-ok")).toBeVisible();

  await page.goto("/admin/kpi-plans");
  await expect(page.getByTestId("kp-status-2026-12")).toHaveText("Published");
  await expect(page.getByTestId("kp-total-2026-12")).toContainText("5,200.50");
});

test("kpi plan: an ADMIN without the kpi module is refused", async ({ page }) => {
  await loginOk(page, "mgrant1", "grant-pass-1", "123456");
  await english(page);
  await page.goto("/admin/kpi-plans");
  await expect(page.getByTestId("forbidden")).toBeVisible();
  await page.goto("/admin/kpi-plans/2026-11");
  await expect(page.getByTestId("forbidden")).toBeVisible();
});

test("kpi report: a TSO sees the SRs of own territory, the rule figures and gets the Excel under the portal's file name", async ({ page }) => {
  await loginOk(page, "mtso1", "tso-pass-1");
  await english(page);
  await page.goto("/admin/kpi-payout");
  await expect(page.locator('select[name="month"]')).toHaveValue("2026-11");
  await expect(page.getByTestId("kr-basis")).toContainText("15");
  await expect(page.getByTestId("kr-earned-kpisr1")).toContainText("2,797.19");
  await expect(page.getByTestId("kr-cell-kpisr1-sales_maxim")).toContainText("501.79");
  await expect(page.getByTestId("kr-cell-kpisr1-sales_maxim")).toContainText("100.36 %");
  await expect(page.getByTestId("kr-cell-kpisr2-sales_maxim")).toContainText("0.00 %");
  await expect(page.getByTestId("kr-earned-kpisr3")).toHaveCount(0);
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("kr-excel").click()]);
  expect(download.suggestedFilename()).toBe("KPI Report List(SR KPI November 2026).xlsx");
  // a territory outside the reach is refused by the API
  await page.goto("/admin/kpi-payout?month=2026-11&level=territory&node_id=99");
  await expect(page.getByTestId("forbidden")).toBeVisible();
});
