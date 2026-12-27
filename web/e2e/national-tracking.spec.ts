// The national Daily Tracking Dashboard and Performance Leaderboard (lane national-tracking, D-NATTRACK-01..): the vendor pages rebuilt.
// Figures come from the deterministic mock (web/mock/tracking.ts); the arithmetic itself is pinned by the backend tests and the Vitest files.
import { axeViolations } from "./axe";
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

async function open(page: Page, path: string, testid: string, user: [string, string] = ["nat1", "nat-pass-1"]) {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await loginOk(page, user[0], user[1]);
  await page.getByTestId("user-menu").locator("summary").click();
  await page.getByRole("link", { name: "English" }).click();
  await page.goto(path);
  await expect(page.getByTestId(testid)).toBeVisible();
}

test("the national menu has Daily Tracking Dashboard and Performance Leaderboard", async ({ page }) => {
  await open(page, "/daily-tracking", "national-tracking");
  const nav = page.locator("nav");
  await expect(nav.getByRole("link", { name: "Daily Tracking Dashboard" }).first()).toHaveAttribute("href", "/daily-tracking");
  await expect(nav.getByRole("link", { name: "Performance Leaderboard" }).first()).toHaveAttribute("href", "/leaderboard");
});

test("daily tracking: filter pill, eight band cards, the grid with a pinned TOTAL row and the legend", async ({ page }) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  await open(page, "/daily-tracking", "national-tracking");
  await expect(page.getByRole("heading", { level: 1 })).toHaveText("Daily Tracking Dashboard");
  // The current portal opens with the filter closed.
  await expect(page.getByTestId("trk-filter-panel")).toBeHidden();
  await page.getByTestId("trk-filter-toggle").click();
  await expect(page.getByTestId("trk-filter-panel")).toBeVisible();
  await expect(page.getByTestId("trk-filter-apply")).toHaveText("Apply Filter");
  for (const id of ["sales", "memo"]) {
    await expect(page.getByTestId(`trk-${id}-bands`).locator("[data-band-card]")).toHaveCount(4);
    await expect(page.getByTestId(`trk-${id}-bands`)).toContainText("Below 80% Achievement");
    await expect(page.getByTestId(`trk-${id}-bands`)).toContainText("Routes");
  }
  await expect(page.getByTestId("trk-sales-share-0")).toHaveText(/^\d+\.\d{2}%$/);
  const grid = page.getByTestId("trk-grid");
  for (const h of ["Territory", "Route Name", "Route Code", "Maxim", "Avon", "Sunmoon", "Sales", "Memo", "Target", "Achievement", "Ach. %"]) await expect(grid.getByRole("columnheader", { name: new RegExp(`^${h.replace("%", "\%")}$`, "i") }).first()).toBeVisible();
  await expect(page.getByTestId("trk-total")).toContainText("TOTAL");
  await expect(grid.locator('[role="row"][data-route]')).toHaveCount(5);
  await expect(grid.locator("[data-band]").first()).toBeVisible();
  const legend = page.getByTestId("trk-legend");
  await expect(legend).toContainText(">=100% Achievement (Excellent)");
  await expect(legend).toContainText("Below 80% Achievement (Needs Improvement)");
});

test("daily tracking: the brand selector narrows the columns and the Excel link carries the brands", async ({ page }) => {
  await open(page, "/daily-tracking", "national-tracking");
  await expect(page.getByTestId("trk-grid").getByRole("columnheader", { name: "Avon", exact: true })).toBeVisible();
  await page.getByTestId("trk-brand-select").getByRole("button", { name: /All Brands/ }).click();
  await page.getByRole("option", { name: "Select All" }).getByRole("checkbox").uncheck();
  await page.getByRole("option", { name: "Maxim" }).getByRole("checkbox").check();
  await expect(page.getByTestId("trk-grid").getByRole("columnheader", { name: "Avon", exact: true })).toHaveCount(0);
  await expect(page.getByTestId("trk-download")).toHaveAttribute("href", /\/api\/bff\/tracking\/xlsx\?.*brands=1/);
  const res = await page.request.get((await page.getByTestId("trk-download").getAttribute("href"))!);
  expect(res.status()).toBe(200);
  expect(res.headers()["content-type"]).toContain("spreadsheetml");
  expect(res.headers()["content-disposition"]).toContain("Daily-Tracking-Dashboard-(");
});

test("daily tracking: a TSO reads only his territory", async ({ page }) => {
  await open(page, "/daily-tracking", "national-tracking", ["tso334", "tso-pass-1"]);
  await expect(page.getByTestId("trk-grid").locator('[role="row"][data-route]')).toHaveCount(2);
});

test("leaderboard: view modes, level and pills, bars, hero banner and the performer cards", async ({ page }) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  await open(page, "/leaderboard", "national-leaderboard");
  await expect(page.getByTestId("lb-mode-mtd")).toHaveAttribute("aria-current", "true");
  await expect(page.getByTestId("lb-mode-mtd")).toContainText("MTD Target vs Achievement");
  await expect(page.getByTestId("lb-mode-full")).toContainText("Target vs Achievement");
  await expect(page.getByTestId("lb-mode-vol")).toContainText("Volume Contribution");
  await expect(page.getByTestId("lb-apply")).toHaveText("Apply");
  await expect(page.getByTestId("lb-level-select")).toHaveValue("category");
  for (const p of ["cigarette", "bidi", "lighter", "match"]) await expect(page.getByTestId(`lb-pill-${p}`)).toBeVisible();
  await expect(page.getByTestId("lb-crumbs")).toContainText("All Wings");
  await expect(page.getByTestId("lb-bars")).toContainText("Achievement % by Wing");
  await expect(page.getByTestId("lb-hero-caption")).toHaveText("WING · CIGARETTE · MTD TARGET VS ACHIEVEMENT");
  await expect(page.getByTestId("lb-hero-value")).toHaveText(/^\d+\.\d%$/);
  // Wings 2 + 2 (two wings: the same members reversed), Divisions 3 + 3, Territories 4 + 4 here.
  await expect(page.locator('[data-card="wing"] [data-row]')).toHaveCount(4);
  await expect(page.locator('[data-card="division"] [data-row]')).toHaveCount(6);
  await expect(page.locator('[data-card="territory"] [data-row]')).toHaveCount(8);
  await expect(page.locator('[data-card="zone"]')).toHaveCount(0);
  await expect(page.getByTestId("national-leaderboard")).not.toContainText("dev toggle");
  const tones = await page.locator("[data-bar]").evaluateAll((els) => els.map((e) => e.getAttribute("data-tone")));
  expect(tones.length).toBe(2);
});

test("leaderboard: drill down a wing, the Performer Details dialog and the zone card without View", async ({ page }) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  await open(page, "/leaderboard", "national-leaderboard");
  await page.getByTestId("lb-bars").getByRole("link", { name: "Dhaka" }).click();
  await expect(page.getByTestId("lb-crumbs")).toContainText("Wing");
  await expect(page.getByTestId("lb-crumbs")).toContainText("Dhaka");
  await expect(page.getByTestId("lb-bars")).toContainText("Achievement % by Division");
  await expect(page.locator('[data-card="wing"]')).toHaveCount(0);
  await expect(page.locator('[data-card="zone"]')).toHaveCount(1);
  await expect(page.locator('[data-card="zone"] [data-testid^="lb-view-"]')).toHaveCount(0);
  await page.locator('[data-card="division"] [data-testid^="lb-view-"]').first().click();
  const dlg = page.getByTestId("lb-details");
  await expect(dlg).toBeVisible();
  await expect(dlg).toContainText("Performer Details");
  for (const h of ["WING", "DIVISION", "TERRITORY", "MONTHLY TARGET", "PACE TARGET TILL DATE", "ACTUAL MTD ACHIEVEMENT", "ACHIEVEMENT %", "MONTHLY ACHIEVEMENT PROJECTION"]) await expect(dlg.getByRole("columnheader", { name: new RegExp(`^${h.replace("%", "\%")}$`, "i") })).toBeVisible();
  await expect(dlg.locator('td[data-col="2"]')).toHaveText("-"); // below the node: a dash
  await dlg.getByRole("button", { name: "Close" }).click();
  await expect(dlg).toBeHidden();
  await page.getByTestId("lb-crumbs").getByRole("link", { name: /All Wings/ }).click();
  await expect(page.locator('[data-card="wing"]')).toHaveCount(1);
});

test("leaderboard: volume contribution has no View buttons and renames the lists", async ({ page }) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  await open(page, "/leaderboard", "national-leaderboard");
  await page.getByTestId("lb-mode-vol").click();
  await expect(page.getByTestId("lb-bars")).toContainText("Volume Contribution % by Wing");
  await expect(page.getByTestId("lb-cards")).toContainText("HIGHEST CONTRIBUTORS");
  await expect(page.getByTestId("lb-cards")).toContainText("LOWEST CONTRIBUTORS");
  await expect(page.locator('[data-testid^="lb-view-"]')).toHaveCount(0);
  await expect(page.getByTestId("lb-hero")).toContainText("TOTAL VOLUME");
  await expect(page.getByTestId("lb-hero-caption")).toContainText("VOLUME CONTRIBUTION");
});

test("leaderboard: the by-product table sorts by a product header and the tabs keep a counter", async ({ page }) => {
  await page.setViewportSize({ width: 1600, height: 1000 });
  await open(page, "/leaderboard", "national-leaderboard");
  const block = page.getByTestId("lb-by-product");
  await expect(block).toContainText("By-Product Leaderboard");
  await expect(block.getByTestId("lb-counter")).toHaveCount(0); // nothing picked: no counter
  await expect(block.getByTestId("lb-sort-0")).toContainText("▼");
  await expect(block.getByTestId("lb-sort-1")).toContainText("⇅");
  await block.getByTestId("lb-sort-2").click();
  await expect(block.getByTestId("lb-sort-2")).toContainText("▼");
  await expect(block.getByTestId("lb-sort-0")).toContainText("⇅");
  await block.getByTestId("lb-tab-territory").click();
  await expect(page.getByTestId("lb-tab-territory")).toHaveAttribute("aria-current", "page");
  for (const h of ["#", "NAME"]) await expect(page.getByTestId("lb-by-product").getByRole("columnheader", { name: h })).toBeVisible();
});

test("daily tracking: a range over two months is refused with the current portal's words", async ({ page }) => {
  await open(page, "/daily-tracking", "national-tracking");
  await page.getByTestId("trk-filter-toggle").click();
  const panel = page.getByTestId("trk-filter-panel");
  const to = await panel.locator('input[name="to"]').inputValue();
  const before = new Date(Date.UTC(Number(to.slice(0, 4)), Number(to.slice(5, 7)) - 1, 0)).toISOString().slice(0, 10); // the last day of the month before
  await panel.locator('input[name="from"]').fill(before);
  await page.getByTestId("trk-filter-apply").click();
  await expect(page.getByTestId("trk-range-bad")).toHaveText("Start Date and End Date must be within the same month.");
  await expect(page).not.toHaveURL(/from=/);
  await panel.locator('input[name="from"]').fill(`${to.slice(0, 8)}01`);
  await page.getByTestId("trk-filter-apply").click();
  await expect(page).toHaveURL(new RegExp(`from=${to.slice(0, 8)}01&to=${to}`));
});

test("leaderboard: a new date range needs Apply and keeps the view", async ({ page }) => {
  await open(page, "/leaderboard?m=full", "national-leaderboard");
  await expect(page.getByTestId("lb-mode-full")).toHaveAttribute("aria-current", "true");
  // The field reads "01 Dec 26" and is chosen in the calendar only.
  const form = page.getByTestId("lb-range-form");
  await expect(form.getByRole("textbox", { name: "Start date" })).toHaveValue(/^\d{2} \w{3} \d{2}$/);
  const from = await form.locator('input[name="from"]').inputValue();
  await form.getByTestId("date-range-open").click();
  await form.locator(`[data-date="${from}"]`).click();
  await form.locator(`[data-date="${from}"]`).click();
  await expect(form.locator('input[name="to"]')).toHaveValue(from);
  await page.getByTestId("lb-apply").click();
  await expect(page).toHaveURL(/m=full/);
  await expect(page).toHaveURL(new RegExp(`from=${from}&to=${from}`));
});

test("Bangla: both pages render their labels in Bangla", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await loginOk(page, "nat1", "nat-pass-1");
  await page.goto("/leaderboard");
  await expect(page.getByTestId("lb-viewbar")).toContainText("ভিউ মোড");
  await page.goto("/daily-tracking");
  await expect(page.getByTestId("trk-sales-bands")).toContainText("রুট");
});

for (const theme of ["light", "dark", "sunlight"] as const) {
  test(`axe: the leaderboard has no WCAG A/AA violation (${theme})`, async ({ page }) => {
    await page.emulateMedia({ colorScheme: theme === "dark" ? "dark" : "light" });
    await page.addInitScript((th) => { try { localStorage.setItem("aron.theme", th); } catch {} }, theme);
    const failures: string[] = [];
    await open(page, "/leaderboard", "lb-by-product");
    for (const path of ["/leaderboard", "/leaderboard?m=vol"]) {
      await page.goto(path);
      await expect(page.getByTestId("lb-by-product")).toBeVisible();
      for (const v of await axeViolations(page, ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"])) for (const n of v.nodes) failures.push(`${path}: ${v.id} ${n.target.join(" ")} ${JSON.stringify(n.any[0]?.data ?? {}).slice(0, 140)}`);
    }
    expect(failures).toEqual([]);
  });
}
