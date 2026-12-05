// Outlet audiences (lane audience-rules; contract 1.57.0): gating by role and grant, the list with one audience of each state, the detail with the
// members and their figures, the rule form with its inline preview, publishing (the run pending, then ready), a new version, the approval answer,
// the refused run with its reason, and the audience picker of a discount programme.
import { expect, test, type Page } from "@playwright/test";
import { hydrated, loginOk, resetMock, runAudienceJob } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

// Login stores the user's own language (Bangla); the text assertions read English, so these switch after login.
const english = async (page: Page) => { await page.getByTestId("user-menu").locator("summary").click(); await page.getByRole("link", { name: "English" }).click(); await page.waitForLoadState("networkidle"); };
// msuper1 is the Super Admin of the master-data fixture: the mock answers its brand and SKU lists from mock/master-seed.ts (Max Royal is brand 5,
// Value Gold brand 6), the ids the audience mock judges a rule on. For `super1` the dashboard mock answers those lists with its own demo brands.
const superLogin = (page: Page) => loginOk(page, "msuper1", "super-pass-1", "123456");
const superEnglish = async (page: Page) => { await superLogin(page); await english(page); };
const REASON = "Owner asked for this audience";

/** Fills the new-audience form with one brand condition (Max Royal, brand 5) and the reason. */
async function fillBrandRule(page: Page, key: string, threshold: string) {
  await page.goto("/admin/audiences/new");
  await hydrated(page.getByTestId("audience-form"));
  await page.locator("#af-label-en").fill("Steady Max Royal buyers");
  await page.locator("#af-key").fill(key);
  await page.locator("#af-pick-0").selectOption("5");
  await page.getByTestId("af-add-id-0").click();
  await page.locator("#af-threshold-0").fill(threshold);
  await page.locator("#af-reason").fill(REASON);
}

test("gating: Super Admin sees the menu entry, the list and the New button", async ({ page }) => {
  await superLogin(page);
  await page.goto("/admin");
  await expect(page.locator('nav a[href="/admin/audiences"]').first()).toBeVisible();
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audiences-page")).toBeVisible();
  await expect(page.getByTestId("audience-new")).toBeVisible();
});

test("gating: a read grant sees the list and the detail without the write controls; no grant and a TSO see nothing", async ({ page, context }) => {
  await loginOk(page, "mdisc1", "disc-pass-1", "123456");
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audiences-page")).toBeVisible();
  await expect(page.getByTestId("audience-new")).toHaveCount(0);
  await page.getByTestId("audience-link-maxr_loyal").click();
  await expect(page.getByTestId("audience-detail-page")).toBeVisible();
  await expect(page.getByTestId("audience-edit")).toHaveCount(0);
  await page.goto("/admin/audiences/new");
  await expect(page.getByTestId("audience-form")).toHaveCount(0);
  await page.goto("/admin/audiences/maxr_loyal/edit");
  await expect(page.getByTestId("audience-form")).toHaveCount(0);
  await context.clearCookies();
  await loginOk(page, "mgrant1", "grant-pass-1", "123456");
  await page.goto("/admin");
  await expect(page.locator('a[href="/admin/audiences"]')).toHaveCount(0);
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audiences-page")).toHaveCount(0);
  await context.clearCookies();
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audiences-page")).toHaveCount(0);
  await expect(page.getByTestId("audience-link-maxr_loyal")).toHaveCount(0);
});

test("list: one audience of each state, with the rule in plain words and the release note", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audience-state-maxr_loyal")).toContainText("Ready");
  await expect(page.getByTestId("audience-state-maxr20_big")).toContainText("Being calculated");
  await expect(page.getByTestId("audience-state-value_mixed")).toContainText("Could not be made");
  await expect(page.getByTestId("audiences-page")).toContainText("in each of the last 3 months");
  await expect(page.getByTestId("audience-release-note")).toBeVisible();
  await expect(page.getByTestId("audience-direct-banner")).toBeVisible();
});

test("detail: a ready audience shows its count, the months counted and each member with its figures", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/audiences/maxr_loyal");
  await expect(page.getByTestId("audience-state")).toContainText("Ready");
  await expect(page.getByTestId("audience-rule").first()).toContainText("Outlets that bought at least");
  await expect(page.getByTestId("audience-run-complete")).toContainText("2 of 4 active outlets");
  await expect(page.getByTestId("audience-frozen-note")).toBeVisible();
  await expect(page.getByTestId("audience-members-table").getByTestId("audience-evidence-row")).toHaveCount(2);
  await expect(page.getByTestId("audience-members-table")).toContainText("Outlet no. 1");
  await expect(page.getByTestId("audience-version-offers-none-1")).toBeVisible();
});

test("detail: a refused run names its reason and that it is final; a version that waits says so; an older version keeps its members", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/audiences/value_mixed");
  await expect(page.getByTestId("audience-run-refused")).toContainText("not counted in the same unit");
  await expect(page.getByTestId("audience-run-refused")).toContainText("Publish a new version");
  await expect(page.getByTestId("audience-members-refused")).toBeVisible();
  await page.goto("/admin/audiences/maxr20_big");
  await expect(page.getByTestId("audience-state")).toContainText("Being calculated");
  await expect(page.getByTestId("audience-run-pending")).toBeVisible();
  await expect(page.getByTestId("audience-members-pending")).toBeVisible();
  await expect(page.getByTestId("audience-version")).toHaveCount(2);
  await page.getByTestId("audience-version-members-1").click();
  await expect(page.getByTestId("audience-members-table").getByTestId("audience-evidence-row")).toHaveCount(1);
  await page.goto("/admin/audiences/nobody_here");
  await expect(page.getByTestId("audience-missing")).toBeVisible();
});

test("form: the preview counts the outlets and shows the sample with the figures of each month, before anything is saved", async ({ page }) => {
  await superEnglish(page);
  await fillBrandRule(page, "steady_buyers", "60");
  await expect(page.getByTestId("af-sentence-0")).toContainText("Max Royal");
  await page.getByTestId("audience-preview-run").click();
  await expect(page.getByTestId("audience-preview-count")).toContainText("2");
  await expect(page.getByTestId("audience-preview-result")).toContainText("2 of 4 active outlets");
  await expect(page.getByTestId("audience-preview-sample").getByTestId("audience-evidence-row")).toHaveCount(2);
  await page.locator("#af-threshold-0").fill("1000000");
  await page.getByTestId("audience-preview-run").click();
  await expect(page.getByTestId("audience-preview-none")).toBeVisible();
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audience-link-steady_buyers")).toHaveCount(0); // a preview stores nothing
});

test("form: an incomplete rule marks its fields, and the preview asks to complete it first", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/audiences/new");
  await hydrated(page.getByTestId("audience-form"));
  await page.getByTestId("audience-preview-run").click();
  await expect(page.getByTestId("audience-preview-error")).toBeVisible();
  await page.getByTestId("af-submit").click();
  // a form that is not complete is never sent: each missing field says so beside itself (the banner is for the answer of a save)
  await expect(page.getByTestId("error-af-label-en")).toBeVisible();
  await expect(page.getByTestId("error-af-key")).toBeVisible();
  await expect(page.getByTestId("error-af-pick-0")).toContainText("Choose at least one");
  await expect(page.getByTestId("error-af-threshold-0")).toContainText("Enter the quantity.");
  await expect(page.getByTestId("error-af-reason")).toBeVisible();
  await expect(page.getByTestId("audience-form-banner")).toHaveCount(0);
  await expect(page).toHaveURL(/\/admin\/audiences\/new$/);
  await page.getByTestId("af-add-leaf").click();
  await expect(page.getByTestId("af-leaf-1")).toBeVisible();
  await expect(page.getByTestId("af-all-note")).toBeVisible();
  await page.getByTestId("af-leaf-remove-1").click();
  await expect(page.getByTestId("af-leaf-1")).toHaveCount(0);
});

test("publish: a new audience is version 1, its list is being calculated and then ready once the job has run", async ({ page }) => {
  await superEnglish(page);
  await fillBrandRule(page, "steady_buyers", "60");
  await page.getByTestId("af-submit").click();
  await expect(page.getByTestId("audience-detail-page")).toBeVisible();
  await expect(page.getByTestId("audience-saved")).toBeVisible();
  await expect(page.getByTestId("audience-run-pending")).toBeVisible();
  await expect(page.getByTestId("audience-members-pending")).toBeVisible();
  await page.goto("/admin/audiences/steady_buyers"); // a reload alone changes nothing: the list waits for the job
  await expect(page.getByTestId("audience-run-pending")).toBeVisible();
  await runAudienceJob();
  await page.goto("/admin/audiences/steady_buyers");
  await expect(page.getByTestId("audience-state")).toContainText("Ready");
  await expect(page.getByTestId("audience-run-complete")).toContainText("2 of 4 active outlets");
  await expect(page.getByTestId("audience-members-table").getByTestId("audience-evidence-row")).toHaveCount(2);
});

test("publish: a rule the server refuses (mixed units) shows the reason on the form and stores nothing", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/audiences/new");
  await hydrated(page.getByTestId("audience-form"));
  await page.locator("#af-label-en").fill("Value Gold buyers");
  await page.locator("#af-key").fill("value_two");
  await page.locator("#af-pick-0").selectOption("6");
  await page.getByTestId("af-add-id-0").click();
  await page.locator("#af-threshold-0").fill("10");
  await page.locator("#af-reason").fill(REASON);
  await page.getByTestId("af-submit").click();
  await expect(page.getByTestId("audience-form-banner")).toContainText("not counted in the same unit");
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audience-link-value_two")).toHaveCount(0);
});

test("new version: starts from the latest rule, refuses an unchanged save, and appends version 2 while version 1 stays", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/audiences/maxr_loyal");
  await page.getByTestId("audience-edit").click();
  await expect(page.getByTestId("audience-edit-page")).toBeVisible();
  await hydrated(page.getByTestId("audience-form"));
  await expect(page.locator("#af-threshold-0")).toHaveValue("60");
  await page.locator("#af-reason").fill(REASON);
  await page.getByTestId("af-submit").click();
  await expect(page.getByTestId("audience-form-banner")).toContainText("Nothing was changed");
  await page.locator("#af-threshold-0").fill("100");
  await page.getByTestId("af-submit").click();
  await expect(page.getByTestId("audience-detail-page")).toBeVisible();
  await expect(page.getByTestId("audience-saved")).toContainText("Version 2");
  await expect(page.getByTestId("audience-version")).toHaveCount(2);
  await expect(page.getByTestId("audience-version-state-2")).toContainText("Being calculated");
  await runAudienceJob();
  await page.goto("/admin/audiences/maxr_loyal");
  await expect(page.getByTestId("audience-run-complete").first()).toContainText("1 of 4 active outlets");
  await expect(page.getByTestId("audience-version-state-1")).toContainText("Ready");
});

test("discount programme: the picker offers only audiences whose list is ready, and the saved programme shows under that version", async ({ page }) => {
  await superEnglish(page);
  await page.goto("/admin/discounts/new");
  await hydrated(page.getByTestId("offer-form"));
  await expect(page.getByTestId("of-audience")).toBeVisible();
  const options = page.locator("#of-audience-pick option");
  // no audience, then maxr_loyal v1. The list call gives the LATEST version of each audience only: maxr20_big's latest (v2) still waits for its
  // list, so that audience is not offered (its older v1 neither), and value_mixed was refused.
  await expect(options).toHaveCount(2);
  await expect(options.nth(0)).toContainText("No audience");
  await expect(options.nth(1)).toContainText("Loyal Max Royal buyers · version 1 · 2 outlets");
  await expect(page.locator("#of-audience-pick")).not.toContainText("Big Max Royal 20s");
  await expect(page.locator("#of-audience-pick")).not.toContainText("Value Gold");
  await page.locator("#of-audience-pick").selectOption({ index: 1 });
  await expect(page.getByTestId("of-audience-notes")).toBeVisible();
  await expect(page.getByTestId("of-audience-release")).toBeVisible();
});

test("bangla: the list, the detail and the form read in Bangla", async ({ page }) => {
  await superLogin(page);
  await page.goto("/admin/audiences");
  await expect(page.getByTestId("audiences-page")).toContainText("আউটলেট তালিকা");
  await expect(page.getByTestId("audience-state-maxr_loyal")).toContainText("প্রস্তুত");
  await page.goto("/admin/audiences/maxr_loyal");
  await expect(page.getByTestId("audience-rule").first()).toContainText("প্রতি মাসে কমপক্ষে");
  await page.goto("/admin/audiences/new");
  await expect(page.getByTestId("af-submit")).toContainText("তালিকা প্রকাশ করুন");
});
