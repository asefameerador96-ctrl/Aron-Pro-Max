// Call review and call detail (D-CALLDETAIL-01) against the seeded mock: the day's list in the caller's reach, a call opened from it with the force-sale distance and
// limit and the connection facts, the same "not found" for a call outside the reach, the BRAND refusal, a provisional base point with its way to the outlet
// approval queue (flag column and filter), Bangla at phone width with a very long outlet name, and an axe pass.
import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock, hydrated } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});
const DAY = "/calls?date=2026-10-07";
const U = (n: number) => `00000000-0000-4000-8000-${String(900000 + n).padStart(12, "0")}`;
const english = async (page: Page) => {
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
};

test("a WM sees the day's calls and opens one: distance against the limit, the held-for-review note and the connection facts", async ({ page }) => {
  await loginOk(page, "wm1", "wm-pass-1");
  await english(page);
  await page.goto(DAY);
  await expect(page.getByTestId("calls")).toBeVisible();
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(4);
  await expect(page.getByTestId("call-row-conn-none")).toHaveCount(1); // the older phone
  await hydrated(page.getByTestId(`call-open-${U(1)}`));
  await page.getByTestId(`call-open-${U(1)}`).click();
  await expect(page).toHaveURL(new RegExp(`/calls/${U(1)}$`));
  await expect(page.getByTestId("call-force-line")).toContainText("1.5 km from the outlet; the limit here is 1.0 km.");
  await expect(page.getByTestId("call-force-beyond")).toBeVisible();
  await expect(page.getByTestId("call-force-reason")).toContainText("wrong_place");
  await expect(page.getByTestId("call-net")).toHaveText("Mobile data");
  await expect(page.getByTestId("call-signal")).toContainText("87 dBm");
  await expect(page.getByTestId("call-printer")).toContainText("Yes");
  await expect(page.getByTestId("call-print-pos")).toContainText("23.81, 90.37");
  await page.getByTestId("call-back").click();
  await expect(page).toHaveURL(/\/calls\?date=2026-10-07/);
});

test("a call of an older phone says it sent no connection facts", async ({ page }) => {
  await loginOk(page, "wm1", "wm-pass-1");
  await english(page);
  await page.goto(`/calls/${U(3)}`);
  await expect(page.getByTestId("call-conn-none")).toBeVisible();
  await expect(page.getByTestId("call-sec-force")).toHaveCount(0);
});

test("a TSO sees only its territory; a call outside it is the same not-found as an unknown call", async ({ page }) => {
  await loginOk(page, "tso335", "tso-pass-2");
  await english(page);
  await page.goto(DAY);
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  await page.goto(`/calls/${U(1)}`); // Banani, territory 334
  await expect(page.getByTestId("call-not-found")).toBeVisible();
  await page.goto("/calls/00000000-0000-4000-8000-0000000fffff");
  await expect(page.getByTestId("call-not-found")).toBeVisible();
  await page.goto("/calls/not-a-uuid");
  await expect(page.getByTestId("call-detail")).toHaveCount(0);
});

test("a day with no call shows the empty state and a later day is explained, not sent", async ({ page }) => {
  await loginOk(page, "wm1", "wm-pass-1");
  await english(page);
  await page.goto("/calls?date=2026-10-01");
  await expect(page.getByTestId("calls-empty")).toBeVisible();
  await page.goto("/calls?date=2999-01-01");
  await expect(page.getByTestId("calls-future")).toBeVisible();
  await expect(page.getByTestId("data-table")).toHaveCount(0);
});

test("BRAND gets the forbidden page and no menu entry; a national user reads every territory", async ({ page }) => {
  await loginOk(page, "brand1", "brand-pass-1");
  await english(page);
  await page.goto(DAY);
  await expect(page.getByTestId("forbidden")).toBeVisible();
  await expect(page.locator('a[href="/calls"]')).toHaveCount(0);
  await page.context().clearCookies();
  await loginOk(page, "nat1", "nat-pass-1");
  await english(page);
  await page.goto(DAY);
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(4);
  await expect(page.locator('a[href="/calls"]').first()).toBeVisible();
});

test("a provisional base point is flagged on the call and leads to the approval queue, where it is marked and filterable", async ({ page }) => {
  await loginOk(page, "wm1", "wm-pass-1");
  await english(page);
  await page.goto(`/calls/${U(4)}`);
  await expect(page.getByTestId("call-provisional")).toContainText("awaits AMO verification");
  await expect(page.getByTestId("call-unlisted")).toBeVisible();
  await expect(page.getByTestId("call-basis-now")).toContainText("Provisional base point");
  await page.context().clearCookies();
  await loginOk(page, "dmo1", "dmo-pass-1");
  await english(page);
  await page.goto("/admin/outlet-requests");
  await expect(page.locator('[data-flag="provisional_base"]')).toHaveCount(1);
  await expect(page.locator('[data-flag="provisional_base"]')).toContainText("Provisional base, awaiting AMO verification");
  await page.goto("/admin/outlet-requests?flag=provisional_base");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("data-table")).toContainText("Mirpur Tea Stall");
  await expect(page.getByTestId("data-table")).not.toContainText("New Corner Mart");
});

test("Bangla at phone width with a very long outlet name: no page overflow, Bangla labels", async ({ page }) => {
  await loginOk(page, "wm1", "wm-pass-1");
  await page.setViewportSize({ width: 360, height: 800 }); // after login: the user name in the top bar is hidden on a phone
  await page.goto(`/calls/${U(4)}`);
  await expect(page.getByTestId("call-detail")).toContainText("কলের বিস্তারিত");
  await expect(page.getByTestId("call-sec-connection")).toContainText("নেটওয়ার্ক নেই");
  await expect(page.getByTestId("call-detail")).toContainText("বনানী মার্কেটের পাশে নতুন খোলা মুদি দোকান");
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth);
  expect(overflow).toBeLessThanOrEqual(0);
  await page.goto(DAY);
  await expect(page.getByTestId("calls")).toContainText("দিনের কল");
});

for (const width of [1366, 360]) {
  test(`axe: no WCAG A/AA violation on the detail and the list (${width}px)`, async ({ page }) => {
    await loginOk(page, "wm1", "wm-pass-1");
    await english(page);
    await page.setViewportSize({ width, height: 900 });
    for (const path of [`/calls/${U(1)}`, DAY]) {
      await page.goto(path);
      await expect(page.getByTestId(path.startsWith("/calls/") ? "call-detail" : "calls")).toBeVisible();
      const r = await new AxeBuilder({ page }).withTags(["wcag2a", "wcag2aa"]).analyze();
      expect(r.violations, JSON.stringify(r.violations.map((v) => v.id))).toEqual([]);
    }
  });
}
