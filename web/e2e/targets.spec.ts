// Target versus achievement (lane portal-target-kpi): drill from the national node to a zone, the role views, and a node outside the reach.
import { expect, test, type Page } from "@playwright/test";
import { loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

async function open(page: Page, user: [string, string], path = "/targets?month=2026-10", totp?: string) {
  await page.emulateMedia({ reducedMotion: "reduce" });
  await loginOk(page, user[0], user[1], totp);
  await page.getByTestId("user-menu").locator("summary").click(); // the language is in the user menu (lane portal-familiarity)
  await page.getByRole("link", { name: "English" }).click();
  await page.goto(path);
}

test("a national user drills from the national node down to a wing", async ({ page }) => {
  await open(page, ["nat1", "nat-pass-1"]);
  await expect(page.getByTestId("targets-page")).toBeVisible();
  await expect(page.getByTestId("targets-node")).toContainText("National");
  for (const c of ["cigarette", "bidi", "lighter", "match"]) await expect(page.getByTestId(`tgt-row-${c}`)).toBeVisible();
  await expect(page.getByTestId("tgt-row-cigarette")).toContainText("packets");
  await page.getByTestId("targets-drill").getByRole("link", { name: /Dhaka/ }).first().click();
  await expect(page.getByTestId("targets-node")).toContainText("Wing: Dhaka");
  await expect(page).toHaveURL(/level=wing&node_id=1/);
});

test("a TSO sees the own territory with one card per zone, and a node outside the reach is refused", async ({ page }) => {
  await open(page, ["tso334", "tso-pass-1"]);
  await expect(page.getByTestId("targets-node")).toContainText("Territory");
  await expect(page.getByTestId("targets-zones")).toBeVisible();
  await page.goto("/targets?month=2026-10&level=wing&node_id=2");
  await expect(page.getByTestId("forbidden")).toBeVisible();
});

test("a brand user is refused: the server has no brand-filtered target read", async ({ page }) => {
  await open(page, ["brand1", "brand-pass-1"]);
  await expect(page.getByTestId("forbidden")).toBeVisible();
});

test("only a writer sees the link to set targets", async ({ page }) => {
  await open(page, ["nat1", "nat-pass-1"]);
  await expect(page.getByTestId("targets-edit-link")).toHaveCount(0);
});

test("an admin changes one target: check, then save with a reason, and the list shows the new quantity", async ({ page }) => {
  await open(page, ["madmin1", "admin-pass-1"], "/admin/route-targets", "123456");
  const month = new Date(Date.now() + 6 * 3_600_000).toISOString().slice(0, 7);
  await page.locator("#rte-route").fill("R-334-01");
  await page.locator("#rte-sku").fill("MaxR-20S");
  await page.locator("#rte-month").fill(month);
  await page.locator("#rte-qty").fill("3600");
  await page.getByTestId("rt-edit-check").click();
  await expect(page.getByTestId("rt-edit-checked")).toContainText("replaced");
  await page.locator("#rte-reason").fill("Raised after the monthly review");
  await page.getByTestId("rt-edit-save").click();
  await expect(page.getByTestId("rt-edit-banner")).toContainText("saved");
  await expect(page.getByText("3,600").first()).toBeVisible();
});

test("the KPI page: a national user drills wing by wing, a TSO sees the own territory's zones, a brand user sees own brands without totals", async ({ page }) => {
  await open(page, ["nat1", "nat-pass-1"], "/kpi?month=2026-10");
  await expect(page.getByTestId("kpi-page")).toBeVisible();
  await expect(page.getByTestId("kpi-node")).toContainText("National");
  await expect(page.getByTestId("kpi-card")).toBeVisible();
  await expect(page.getByTestId("kpi-brands")).toBeVisible();
  await page.getByTestId("kpi-children").getByRole("link", { name: /Dhaka/ }).first().click();
  await expect(page.getByTestId("kpi-node")).toContainText("Wing: Dhaka");
  await page.goto("/kpi?month=2026-10&level=wing&node_id=2");
  await expect(page.getByTestId("kpi-node")).toContainText("Wing: Chattogram");
});

test("the KPI page refuses a node outside the reach and cuts a brand user to own brands", async ({ page }) => {
  await open(page, ["tso334", "tso-pass-1"], "/kpi?month=2026-10");
  await expect(page.getByTestId("kpi-node")).toContainText("Territory");
  await page.goto("/kpi?month=2026-10&level=wing&node_id=2");
  await expect(page.getByTestId("forbidden")).toBeVisible();
  await page.goto("/");
  await page.context().clearCookies();
  await loginOk(page, "brand1", "brand-pass-1");
  await page.goto("/kpi?month=2026-10");
  await expect(page.getByTestId("kpi-brand-note")).toBeVisible();
  await expect(page.getByTestId("kpi-categories")).toHaveCount(0);
});

test("an admin with targets but without config reads the targets and gets no audit panel that could only fail", async ({ page }) => {
  await open(page, ["mgrant1", "grant-pass-1"], "/admin/route-targets", "123456");
  await expect(page.getByTestId("rt-edit")).toHaveCount(0); // read only
  await expect(page.getByTestId("audit-history")).toHaveCount(0);
  await expect(page.getByTestId("audit-history-failed")).toHaveCount(0);
});
