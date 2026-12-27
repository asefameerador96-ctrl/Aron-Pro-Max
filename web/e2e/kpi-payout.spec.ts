// SR KPI payout (lane kpi-payout, contract 1.65.0) against the mock (mock/kpi-payout.ts): the KPI Portal Owner copies a month with a
// multiplier, changes and publishes it; an ADMIN without module kpi is refused; the engine rules, the lines of one SR and a new run; a TSO gets the KPI Report as Excel.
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

test("kpi plan: the engine rules are typed, checked and saved", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await english(page);
  await page.goto("/admin/kpi-plans/2026-11");
  await hydrated(page.getByTestId("kp-save"));
  await page.getByTestId("kp-r-on").check();
  await page.getByTestId("kp-r-days").fill("26");
  await page.getByTestId("kp-r-min-sales_maxim").fill("30000");
  await page.getByTestId("kp-c-floor-0").fill("89.5");
  // a pair needs two lines
  await page.getByTestId("kp-r-leading-0").selectOption("sales_maxim");
  await page.getByTestId("kp-reason").fill("Engine rules of November");
  await page.getByTestId("kp-save").click();
  await expect(page.getByTestId("kp-error")).toContainText("/rules/leading_pair");
  await page.getByTestId("kp-r-leading-0").selectOption("");
  await page.getByTestId("kp-save").click();
  await expect(page.getByTestId("kp-ok")).toBeVisible();
  await page.reload();
  await expect(page.getByTestId("kp-r-days")).toHaveValue("26");
  await expect(page.getByTestId("kp-r-min-sales_maxim")).toHaveValue("30000");
  await expect(page.getByTestId("kp-c-floor-0")).toHaveValue("89.50");
  await expect(page.getByTestId("kp-r-cpr-cap_bp")).toHaveValue("90.00");
});

test("kpi results: the lines of one SR in four blocks, and the preparation runs again with a reason", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await english(page);
  await page.goto("/admin/kpi-plans/2026-11/results?sr=9001");
  for (const s of ["cig_sales", "cig_memo", "blm", "cpr"]) await expect(page.getByTestId(`ks-section-${s}`)).toBeVisible();
  await expect(page.getByTestId("ks-earned-sales_maxim")).toContainText("501.79");
  await expect(page.getByTestId("ks-ach-sales_maxim")).toContainText("100.36 %");
  await expect(page.getByTestId("ks-reason-sales_maxim")).toContainText("Leading brand");
  await expect(page.getByTestId("ks-days")).toContainText("15 of 30");
  // the four blocks are never added up
  expect(await page.getByTestId("ks-lines").innerText()).not.toContain("Total");
  await hydrated(page.getByTestId("ks-reason"));
  await expect(page.getByTestId("ks-run")).toBeDisabled();
  await page.getByTestId("ks-reason").fill("Targets of two routes changed");
  await page.getByTestId("ks-run").click();
  await expect(page.getByTestId("ks-ok")).toBeVisible();
  await expect(page.getByTestId("ks-outcome")).toHaveText("Done");
  await expect(page.getByTestId("ks-runs")).toContainText("2 (shown)");
  await page.goto("/admin/kpi-plans/2026-11/results?sr=4242");
  await expect(page.getByTestId("ks-none")).toBeVisible();
});

test("kpi report: filters and Get Excel only, no table; the file carries the portal's name", async ({ page }) => {
  await loginOk(page, "mtso1", "tso-pass-1");
  await english(page);
  await page.goto("/admin/kpi-payout");
  await expect(page.getByTestId("kr-filter")).toBeVisible();
  await expect(page.getByTestId("kpi-report").locator("table")).toHaveCount(0);
  await hydrated(page.getByTestId("kr-excel"));
  await expect(page.getByTestId("kr-month")).toHaveValue("");
  await page.getByTestId("kr-month").selectOption("2026-11");
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("kr-excel").click()]);
  expect(download.suggestedFilename()).toBe("KPI Report List(SR KPI November 2026).xlsx");
  // a territory outside the reach is refused by the API
  const refused = await page.request.get("/api/bff/kpi-payout/xlsx?month=2026-11&territory=99");
  expect(refused.status()).toBe(403);
  await page.goto("/admin/kpi-plans/2026-11/results");
  await expect(page.getByTestId("forbidden")).toBeVisible();
});
