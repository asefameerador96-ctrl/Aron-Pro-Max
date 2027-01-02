// The ladder builder and its live preview (lane promo-engine-2 PART 3): pick a shape, save a draft, read the steps on the detail page, ask the server what a memo
// would get (simulateCampaign with offer_ids), see a refused ladder named by its step, save a prize ladder and a new version, and name the group for the reports.
import { expect, test, type Page } from "@playwright/test";
import { hydrated, loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

const english = async (page: Page) => { await page.getByTestId("user-menu").locator("summary").click(); await page.getByRole("link", { name: "English" }).click(); await page.waitForLoadState("networkidle"); };
const superEnglish = async (page: Page) => { await loginOk(page, "super1", "super-pass-1", "123456"); await english(page); };
const REASON = "Owner asked for this ladder offer";

async function openBuilder(page: Page) {
  await page.goto("/admin/discounts");
  await page.getByTestId("ladder-new").click();
  await hydrated(page.getByTestId("ladder-form"));
}
async function basics(page: Page, code: string) {
  await page.getByTestId("lad-code").fill(code);
  await page.getByTestId("lad-title-en").fill(`${code} ladder`);
  await page.getByTestId("lad-from").fill("2026-12-01");
  await page.getByTestId("lad-to").fill("2099-12-31");
  await page.locator("#reason").fill(REASON);
}

test("the fixed-amount shape is saved as a draft and the server says what a memo gets", async ({ page }) => {
  await superEnglish(page);
  await openBuilder(page);
  await expect(page.getByTestId("lad-preset")).toHaveValue("fixed");
  await expect(page.getByTestId("lad-tiers").locator("> li")).toHaveCount(9);
  await basics(page, "BDA-LAD");
  await page.getByTestId("lad-group-name").fill("BDA");
  await page.getByTestId("lad-submit").click();

  await expect(page.getByTestId("offer-saved")).toBeVisible();
  await expect(page.getByTestId("offer-status")).toHaveText("Draft");
  await expect(page.getByTestId("offer-value")).toHaveText("Ladder with 9 steps");
  await expect(page.getByTestId("offer-ladder-steps").locator("li")).toHaveCount(9);
  await expect(page.getByTestId("offer-ladder-steps").locator("li").nth(3)).toContainText("220 to 439");

  const preview = page.getByTestId("ladder-preview");
  await hydrated(preview);
  await expect(page.getByTestId("prev-idle")).toBeVisible();
  await page.getByTestId("prev-qty").fill("220");
  await expect(page.getByTestId("prev-cash")).toHaveText(/Tk 40(\.0+)?$/);
  await expect(page.getByTestId("prev-rows")).toContainText("Step 4");
  await expect(page.getByTestId("prev-next")).toHaveText("220 more reach step 5.");
  // 400 sticks are still on the 220 step: the same forty taka, never more
  await page.getByTestId("prev-qty").fill("400");
  await expect(page.getByTestId("prev-next")).toHaveText("40 more reach step 5.");
  await expect(page.getByTestId("prev-result")).toHaveAttribute("data-state", "done");
  await expect(page.getByTestId("prev-cash")).toHaveText(/Tk 40(\.0+)?$/);
  await page.getByTestId("prev-qty").fill("29");
  await expect(page.getByTestId("prev-none")).toBeVisible();
  await expect(page.getByTestId("prev-cash")).toHaveText(/Tk 0(\.0+)?$/);
  await page.getByTestId("prev-qty").fill("");
  await expect(page.getByTestId("prev-idle")).toBeVisible();

  // the group carries its report name
  const groups = await page.request.get("/api/bff/admin/offer-groups");
  expect(groups.ok()).toBe(true);
  expect(((await groups.json()) as { items: { group_code: string; name_en: string | null; offer_count: number }[] }).items.find((g) => g.group_code === "BDA-LAD")).toMatchObject({ name_en: "BDA", offer_count: 1 });
});

test("a ladder the shared rule refuses is refused in the form, named by its step; nothing is sent", async ({ page }) => {
  await superEnglish(page);
  await openBuilder(page);
  await basics(page, "BAD-LAD");
  await page.getByTestId("lad-t1-from").fill("20");
  await page.getByTestId("lad-submit").click();
  await expect(page.getByTestId("lad-rule-error")).toHaveText("Step 2: The step must start above the step before it.");
  await expect(page.getByTestId("ladder-form")).toBeVisible();
  // a hole is only a warning
  await page.getByTestId("lad-t1-from").fill("70");
  await expect(page.getByTestId("lad-warnings")).toContainText("There is a hole after step 1");
  // a shape that needs a product cannot be saved before the product is chosen
  await page.getByTestId("lad-preset").selectOption("bonus_goods");
  await page.getByTestId("lad-submit").click();
  await expect(page.getByTestId("lad-rule-error")).toContainText("Step 1: A benefit is incomplete");
  await page.goto("/admin/discounts");
  await expect(page.getByTestId("offer-link-BAD-LAD")).toHaveCount(0);
});

test("a prize ladder shows its outcomes with their shares, and an edit saves a new version", async ({ page }) => {
  await superEnglish(page);
  await openBuilder(page);
  await page.getByTestId("lad-preset").selectOption("prize");
  await expect(page.getByTestId("lad-tiers").locator("> li")).toHaveCount(5);
  await expect(page.getByTestId("lad-t0-b0-p0")).toContainText("75% of memos");
  await basics(page, "PRIZE-LAD");
  await page.getByTestId("lad-submit").click();
  await expect(page.getByTestId("offer-saved")).toBeVisible();
  await hydrated(page.getByTestId("ladder-preview"));
  await page.getByTestId("prev-qty").fill("20");
  await expect(page.getByTestId("prev-prizes").locator("li")).toHaveCount(3);
  await expect(page.getByTestId("prev-prizes")).toContainText("4% of memos");
  await expect(page.getByTestId("prev-rows")).toContainText("outcome");
  await expect(page.getByTestId("prev-redraw")).toBeVisible();

  await page.getByTestId("offer-edit").click();
  await hydrated(page.getByTestId("ladder-form"));
  await expect(page.getByTestId("ladder-edit-page")).toBeVisible();
  await expect(page.getByTestId("lad-tiers").locator("> li")).toHaveCount(5);
  // saving with nothing changed is refused in the form
  await page.locator("#reason").fill(REASON);
  await page.getByTestId("lad-submit").click();
  await expect(page.getByTestId("ladder-banner")).toContainText("Nothing was changed");
  await page.getByTestId("lad-t0-from").fill("10");
  await page.getByTestId("lad-submit").click();
  await expect(page.getByTestId("offer-saved")).toContainText("2");
  await expect(page.getByTestId("offer-ladder-steps").locator("li").first()).toContainText("10 to 39");
});

test("a gift is picked by its name, and an offer that starts later is judged on its first day", async ({ page }) => {
  await superEnglish(page);
  await openBuilder(page);
  await page.getByTestId("lad-preset").selectOption("gift");
  const gift = page.getByTestId("lad-t0-b0-gift");
  await expect(gift).toHaveJSProperty("tagName", "SELECT");
  const name = (await gift.locator("option").nth(1).textContent())!;
  for (const id of ["lad-t0-b0-gift", "lad-t1-b0-gift"]) await page.getByTestId(id).selectOption({ index: 1 });
  await basics(page, "GIFT-LAD");
  await page.getByTestId("lad-from").fill("2099-01-01");
  await page.getByTestId("lad-submit").click();
  await expect(page.getByTestId("offer-saved")).toBeVisible();
  await expect(page.getByTestId("offer-ladder-steps").locator("li").first()).toContainText(name);
  await expect(page.getByTestId("prev-date")).toContainText("2099");
  await expect(page.getByTestId("prev-route")).not.toHaveValue("");
});

test("the builder reads in Bangla and an ADMIN with a read grant has no way in", async ({ page }) => {
  await loginOk(page, "super1", "super-pass-1", "123456");
  await page.goto("/admin/discounts/ladder/new");
  await hydrated(page.getByTestId("ladder-form"));
  await expect(page.getByTestId("lad-submit")).toHaveText("খসড়া হিসেবে সংরক্ষণ");
  await expect(page.getByTestId("lad-preset").locator("option").first()).toHaveText("প্রতি ধাপে নির্দিষ্ট টাকা");
  await page.context().clearCookies();
  await loginOk(page, "mdisc1", "disc-pass-1", "123456");
  await page.goto("/admin/discounts");
  await expect(page.getByTestId("ladder-new")).toHaveCount(0);
  await page.goto("/admin/discounts/ladder/new");
  await expect(page.getByTestId("ladder-form")).toHaveCount(0);
});
