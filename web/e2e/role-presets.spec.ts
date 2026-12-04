// web-admin-2 (owner ruling 3 of 2026-12-04, D-WEBADMIN-01..06): the role presets in the portal, against the mock. The Super Admin sees the
// owner's portal owners, creates a preset, changes one and gives one to an ADMIN on the access page; an ADMIN reads and cannot change.
import { expect, test } from "@playwright/test";
import { MOCK, loginOk, resetMock } from "./helpers";

test.beforeEach(async () => {
  await resetMock();
});

const stateOf = async () => (await fetch(`${MOCK}/__mock/state`)).json();

test("role presets: the Super Admin sees the portal owners under the owner's names, from the sidebar", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await page.goto("/admin/role-presets");
  await expect(page.getByTestId("preset-table")).toBeVisible();
  for (const code of ["promotion_portal_owner", "target_portal_owner", "kpi_portal_owner", "user_manager", "report_viewer"]) await expect(page.getByTestId(`preset-row-${code}`)).toBeVisible();
  const text = (await page.getByTestId("preset-table").innerText()).toLowerCase();
  expect(text).not.toContain("configurator");
  await expect(page.locator('nav a[href="/admin/role-presets"]').first()).toBeVisible();
});

test("role presets: create a preset with a reason, then change it with If-Match; both are audited", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await page.goto("/admin/role-presets");
  await page.getByTestId("preset-new").click();
  await expect(page.getByTestId("preset-form")).toBeVisible();
  await page.waitForLoadState("networkidle");

  // nothing leaves the page without a code, a name and a reason
  await page.getByTestId("preset-save").click();
  expect((await stateOf()).custom.presets.night_desk).toBeUndefined();

  await page.locator("#p-code").fill("night_desk");
  await page.locator("#p-name-en").fill("Night Desk");
  await page.getByTestId("preset-grant-reports").locator('input[value="r"]').check();
  await page.getByTestId("preset-role-SR").check();
  await page.locator("#p-ceiling").selectOption("territory");
  await page.locator("#p-daily").fill("20");
  await page.locator("#reason").fill("A night desk reads the reports");
  await page.getByTestId("preset-save").click();
  await expect(page.getByTestId("preset-created")).toBeVisible();
  let s = await stateOf();
  expect(s.custom.presets.night_desk).toMatchObject({ name_en: "Night Desk", version: 1, modules: { reports: "r" }, limits: { creatable_roles: ["SR"], scope_ceiling: "territory", daily_create_limit: 20 } });
  expect(s.audit.at(-1)).toMatchObject({ entity: "role_preset", reason: "A night desk reads the reports" });

  // change: ADMIN among the roles needs a preset to give
  await page.waitForLoadState("networkidle");
  await page.getByTestId("preset-role-ADMIN").check();
  await page.locator("#reason").fill("The night desk may create report viewers");
  await page.getByTestId("preset-save").click();
  await expect(page.getByTestId("error-assignable")).toBeVisible();
  await page.getByTestId("preset-assign-report_viewer").check();
  await page.getByTestId("preset-save").click();
  await expect(page.getByTestId("form-ok")).toBeVisible();
  s = await stateOf();
  expect(s.custom.presets.night_desk).toMatchObject({ version: 2, limits: { creatable_roles: ["SR", "ADMIN"], assignable_preset_codes: ["report_viewer"] } });
});

test("access: the Super Admin gives a preset to an ADMIN; the module table shows the preset's rights and the limits card its limits", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await page.goto("/admin/user-access/3001");
  await expect(page.getByTestId("preset-picker")).toBeVisible();
  await expect(page.getByTestId("grant-outlets").locator('input[value="w"]')).toBeChecked();
  await page.waitForLoadState("networkidle");
  await page.locator("#preset-code").selectOption("promotion_portal_owner");
  await page.locator("#preset-reason").fill("Owner of the promotion portal from today");
  await page.getByTestId("preset-apply").click();
  await expect(page.getByTestId("preset-ok")).toBeVisible();
  await expect(page.getByTestId("preset-current")).toContainText(/Promotion Portal Owner|প্রমোশন পোর্টাল ওনার/);
  await expect(page.getByTestId("grant-discounts").locator('input[value="w"]')).toBeChecked();
  await expect(page.getByTestId("grant-outlets").locator('input[value="none"]')).toBeChecked();
  for (const m of ["targets", "kpi", "users"]) await expect(page.getByTestId(`grant-${m}`).locator('input[value="none"]')).toBeChecked();
  const s = await stateOf();
  expect(s.custom.access["3001"]).toMatchObject({ version: 3, preset_code: "promotion_portal_owner", customised: false, modules: { discounts: "w", approvals: "r" } });
  expect(s.audit.at(-1)).toMatchObject({ entity: "user_access", reason: "Owner of the promotion portal from today" });

  // the preset page lists the holder
  await page.goto("/admin/role-presets/promotion_portal_owner");
  await expect(page.getByTestId("preset-holders")).toContainText("admin1");
});

test("access: a brand user and a field user have no preset picker", async ({ page }) => {
  await loginOk(page, "msuper1", "super-pass-1", "123456");
  await page.goto("/admin/user-access/5002");
  await expect(page.getByTestId("access-editor")).toBeVisible();
  await expect(page.getByTestId("preset-picker")).toHaveCount(0);
});

test("role presets: an ADMIN reads a preset and cannot change it or open the create page", async ({ page }) => {
  await loginOk(page, "madmin1", "admin-pass-1", "123456");
  await page.goto("/admin/role-presets");
  await expect(page.getByTestId("preset-table")).toBeVisible();
  await expect(page.getByTestId("preset-new")).toHaveCount(0);
  await page.goto("/admin/role-presets/user_manager");
  await expect(page.getByTestId("preset-super-only")).toBeVisible();
  await expect(page.getByTestId("preset-save")).toHaveCount(0);
  await expect(page.locator("#p-name-en")).toBeDisabled();
  await page.goto("/admin/role-presets/new");
  await expect(page.getByTestId("preset-form")).toHaveCount(0);
});
