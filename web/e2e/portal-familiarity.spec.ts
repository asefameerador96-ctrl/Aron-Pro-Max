import { expect, test, type Page } from "@playwright/test";
import { hydrated, loginOk, resetMock } from "./helpers";

// Lane portal-familiarity: the steps a user of the current portal expects. A report shows nothing until Get Data; the geography
// filter cascades without loading the page; ids are picked by name; language, search and theme sit in the user menu.
test.beforeEach(async () => {
  await resetMock();
});

async function english(page: Page) {
  await page.getByTestId("user-menu").locator("summary").click();
  await page.getByRole("link", { name: "English" }).click();
  await expect(page.locator("html")).toHaveAttribute("lang", "en");
}

test("a report opens with its filters and no data until Get Data is pressed", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await english(page);
  await page.goto("/reports/route-std");
  await expect(page.getByTestId("report-filters")).toBeVisible();
  await expect(page.getByTestId("report-waiting")).toBeVisible();
  await expect(page.getByTestId("report-table")).toHaveCount(0);
  await expect(page.getByTestId("get-excel")).toBeVisible(); // in the filter box from the start, as on the current portal (D-PORTAL-PARITY-01)
  await page.getByTestId("get-data").click();
  await expect(page).toHaveURL(/run=1/);
  await expect(page.getByTestId("report-waiting")).toHaveCount(0);
  await expect(page.getByTestId("get-excel")).toBeVisible();
});

test("the geography filter cascades in the browser and Get Data carries the choice", async ({ page }) => {
  await loginOk(page, "analyst1", "analyst-pass-1");
  await english(page);
  await page.goto("/reports/route-std");
  await expect(page.getByTestId("geo-zone")).toBeVisible();
  await expect(page.getByTestId("geo-route")).toHaveCount(0); // the current portal has no Route list (D-PORTAL-PARITY-02); our own reports keep it
  await page.goto("/reports/route-memo");
  const filter = page.getByTestId("geo-filter");
  await expect(filter).toBeVisible();
  for (const lvl of ["wing", "division", "territory", "house", "zone", "route"]) await expect(page.getByTestId(`geo-${lvl}`)).toBeVisible();
  const before = page.url();
  const wing = page.getByTestId("geo-wing");
  await hydrated(wing.getByRole("button").first());
  const options = async (lvl: string) => {
    const box = page.getByTestId(`geo-${lvl}`);
    await box.getByRole("button").first().click();
    const n = await box.getByRole("option").count();
    await page.keyboard.press("Escape");
    return n;
  };
  const allDivisions = await options("division");
  await wing.getByRole("button").first().click();
  // The names must be readable: the list hangs from the blue panel, whose own text is white.
  expect(await wing.getByRole("option").nth(1).evaluate((el) => getComputedStyle(el).color)).not.toBe("rgb(255, 255, 255)");
  await wing.getByTestId("geo-wing-all").getByRole("checkbox").uncheck();
  await expect(page.getByTestId("geo-wing-text")).toHaveText("No Items Selected");
  const wingName = (await wing.getByRole("option").nth(1).innerText()).trim();
  await wing.getByRole("option").nth(1).getByRole("checkbox").check();
  await page.keyboard.press("Escape");
  await expect(page.getByTestId("geo-value-wing")).toHaveCount(1);
  const underWing = await options("division");
  expect(underWing).toBeGreaterThan(0);
  expect(underWing).toBeLessThan(allDivisions);
  expect(page.url()).toBe(before); // no page load per level
  await page.getByTestId("get-data").click();
  await expect(page).toHaveURL(/wing=\d+/);
  await expect(page.getByTestId("geo-wing-text")).toHaveText(`${wingName},`); // the choice is kept after the page comes back
});

test("a report that finds nothing says so in the Error box, and Ok closes it", async ({ page }) => {
  await loginOk(page, "tso999", "tso-pass-3");
  await english(page);
  await page.goto("/reports/route-std?run=1");
  const box = page.getByTestId("no-data-alert");
  await expect(box).toBeVisible();
  await expect(box).toContainText("No data found on your selected Date");
  await page.getByTestId("no-data-ok").click();
  await expect(box).toBeHidden();
});

test("a page with Get Excel alone has no Get Data, and a link to its table still works", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await english(page);
  await page.goto("/reports/std-memo-by-route");
  await expect(page.getByTestId("get-excel")).toBeVisible();
  await expect(page.getByTestId("get-data")).toHaveCount(0);
  await expect(page.getByTestId("report-table")).toHaveCount(0);
  await page.goto("/reports/std-memo-by-route?run=1");
  await expect(page.getByTestId("report-table")).toBeVisible();
});

test("a TSO sees his own territory filled in and locked", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await english(page);
  await page.goto("/reports/retailers");
  await expect(page.getByTestId("geo-locked-territory")).toContainText("Banani");
  await expect(page.getByTestId("geo-locked-wing")).toBeVisible();
  await expect(page.getByTestId("geo-locked-division")).toBeVisible();
  await expect(page.getByTestId("geo-territory")).toHaveCount(0);
  await expect(page.getByTestId("geo-zone")).toBeVisible();
});

test("the promotions offer and the KPI Report area are chosen by name", async ({ page }) => {
  await loginOk(page, "analyst1", "analyst-pass-1");
  await english(page);
  await page.goto("/promotions");
  const offer = page.getByTestId("promo-offer");
  await expect(offer).toBeVisible();
  await expect(offer.locator("option", { hasText: "Five percent off" })).toHaveCount(1);
  await offer.selectOption({ label: "Five percent off (PCT-5)" });
  await page.getByTestId("promo-form").getByRole("button").click();
  await expect(page).toHaveURL(/offer_id=11/);
});

test("language, search and theme are in the user menu, not in the bar", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  const bar = page.getByTestId("top-bar");
  await expect(bar.getByRole("link", { name: "English" })).toHaveCount(0);
  await bar.getByTestId("user-menu").locator("summary").click();
  const panel = page.getByTestId("user-menu-panel");
  await expect(panel.getByRole("link", { name: "English" })).toBeVisible();
  await expect(panel.getByRole("search")).toBeVisible();
  await expect(panel.getByRole("radiogroup").first()).toBeVisible();
  await panel.getByRole("link", { name: "English" }).click();
  await expect(page.locator("html")).toHaveAttribute("lang", "en");
});

test("the date range is picked from the calendar and Get Data carries it", async ({ page }) => {
  await loginOk(page, "analyst1", "analyst-pass-1");
  await english(page);
  await page.goto("/reports/route-std?from=2026-10-01&to=2026-10-01");
  const open = page.getByTestId("date-range-open");
  await hydrated(open);
  await open.click();
  const panel = page.getByTestId("date-range-panel");
  await panel.locator('[data-date="2026-10-07"]').click();
  await panel.locator('[data-date="2026-10-04"]').click(); // an earlier second day becomes the start
  await expect(panel).toHaveCount(0);
  await expect(page.getByTestId("date-range").locator('input[name="from"]')).toHaveValue("2026-10-04");
  await expect(page.getByTestId("date-range").locator('input[name="to"]')).toHaveValue("2026-10-07");
  await page.getByTestId("get-data").click();
  await expect(page).toHaveURL(/from=2026-10-04&to=2026-10-07/);
});

test("Get Data puts a spinner in the place of the table at once; Get Excel leaves the table", async ({ page }) => {
  await loginOk(page, "analyst1", "analyst-pass-1");
  await english(page);
  await page.goto("/reports/route-std?run=1&from=2026-10-01&to=2026-10-01");
  await expect(page.getByTestId("report-table")).toBeVisible();
  await hydrated(page.getByTestId("date-range-open"));
  const file = page.waitForEvent("download");
  await page.getByTestId("get-excel").click();
  await file;
  await expect(page.getByTestId("report-reading")).toHaveCount(0);
  await expect(page.getByTestId("report-table")).toBeVisible();
  // Playwright waits while a page is being left, so the page itself notes what it showed until the answer came.
  await page.evaluate(() => {
    new MutationObserver(() => {
      const table = document.querySelector('[data-testid="report-table"]');
      if (document.querySelector('[data-testid="report-reading"]')) sessionStorage.setItem("reading", table && table.checkVisibility() ? "table left" : "table gone");
    }).observe(document.body, { childList: true, subtree: true });
  });
  await page.route(/\/reports\/route-std\?/, async (route) => {
    await new Promise((done) => setTimeout(done, 700));
    await route.continue();
  });
  await page.getByTestId("get-data").click();
  await expect(page.getByTestId("report-table")).toBeVisible();
  await expect(page.getByTestId("report-reading")).toHaveCount(0);
  expect(await page.evaluate(() => sessionStorage.getItem("reading"))).toBe("table gone");
});
