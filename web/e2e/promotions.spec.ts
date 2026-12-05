// Promotion report (lane portal-promo-report, contract 1.30.0): the grouping, the flag links into flagged memos, paging, the range check, the level views and a node outside the reach.
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

async function open(page: Page, user: [string, string], path: string) {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await loginOk(page, user[0], user[1]);
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto(path);
}

test("a national user reads the totals, groups by day, filters a programme and follows a flag into the flagged memos", async ({ page }) => {
  await open(page, ["nat1", "nat-pass-1"], "/promotions?from=2026-11-01&to=2026-11-07");
  await expect(page.getByTestId("promotions-page")).toBeVisible();
  await expect(page.getByTestId("promo-node")).toContainText("National");
  await expect(page.getByTestId("promo-total-memos")).toBeVisible();
  await expect(page.getByTestId("promo-row")).toHaveCount(3);
  await page.getByTestId("promo-group-day").click();
  await expect(page).toHaveURL(/group_by=day/);
  await expect(page.getByTestId("promo-row")).toHaveCount(7);
  await page.getByTestId("promo-group-offer").click();
  await page.getByTestId("promo-table").getByRole("link", { name: /BUY20GET2/ }).click();
  await expect(page).toHaveURL(/offer_id=12/);
  await expect(page).toHaveURL(/group_by=day/);
  await page.getByTestId("promo-flag-promo_mismatch").click();
  await expect(page).toHaveURL(/flagged-memos\?from=2026-11-01&to=2026-11-07&flag=promo_mismatch/);
});

test("a long list pages by cursor, and a range over 92 days or backwards is refused before any request", async ({ page }) => {
  await open(page, ["nat1", "nat-pass-1"], "/promotions?from=2026-09-01&to=2026-11-30&group_by=day");
  await expect(page.getByTestId("promo-row")).toHaveCount(50);
  await page.getByTestId("promo-next").click();
  await expect(page).toHaveURL(/cursor=/);
  await expect(page.getByTestId("promo-row")).toHaveCount(41); // 91 days in all
  await expect(page.getByTestId("promo-first")).toBeVisible();
  await page.goto("/promotions?from=2026-01-01&to=2026-12-01");
  await expect(page.getByTestId("promo-range-error")).toBeVisible();
  await page.goto("/promotions?from=2026-11-10&to=2026-11-01");
  await expect(page.getByTestId("promo-range-error")).toBeVisible();
});

test("a wing is opened from the national node, a TSO starts on the own territory, and a node outside the reach is refused", async ({ page }) => {
  await open(page, ["nat1", "nat-pass-1"], "/promotions?from=2026-11-01&to=2026-11-07");
  await page.getByTestId("promo-drill").getByRole("link", { name: /Dhaka/ }).first().click();
  await expect(page.getByTestId("promo-node")).toContainText("Wing: Dhaka");
  await page.context().clearCookies();
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/promotions?from=2026-11-01&to=2026-11-07");
  await expect(page.getByTestId("promo-node")).toContainText("Territory");
  await page.goto("/promotions?from=2026-11-01&to=2026-11-07&level=wing&node_id=2");
  await expect(page.getByTestId("forbidden")).toBeVisible();
});

test("a brand user sees the figures of its brands and no flag counts", async ({ page }) => {
  await open(page, ["brand1", "brand-pass-1"], "/promotions?from=2026-11-01&to=2026-11-07");
  await expect(page.getByTestId("promo-total-memos")).toBeVisible();
  await expect(page.getByTestId("promo-flags-hidden")).toBeVisible();
  await expect(page.getByTestId("promo-flag-promo_mismatch")).toHaveCount(0);
});
