import { expect, test, type Page } from "@playwright/test";
import { mockGrid, targetSheets, targetWorkbook } from "../mock/territory-targets";
import { hydrated, loginOk, resetMock } from "./helpers";

// The Target pages (docs/reports/14-territory-target.md, contract 1.73.0) against the mock: the TSO sets his target on "Target Settings" by
// typing in the grid or by uploading the filled sample; DMO, Wing Manager and the National level decide on the "Target Approval Panel"; an
// approved target is changed only through a revise request; "Report Target Allocation" is an Excel download.
test.beforeEach(async () => {
  await resetMock();
});

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const month = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit" }).format(new Date()).slice(0, 7);
const book = async (typed: Record<string, string>, territory = 334) => ({ name: "target-banani.xlsx", mimeType: XLSX, buffer: await targetWorkbook(targetSheets(mockGrid(territory, month), typed)) });
const cell = (route: string, variant: number) => `target-R-334-0${route}|${variant}`;

async function as(page: Page, user: string, pass: string, otp?: string) {
  await page.context().clearCookies();
  await loginOk(page, user, pass, otp);
}
/** The TSO types two targets on Set Target and saves them. */
async function setTarget(page: Page) {
  await as(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  await hydrated(page.getByTestId("target-apply"));
  await page.getByTestId("target-apply").click();
  await page.getByTestId(cell("1", 11)).fill("1500");
  await page.getByTestId(cell("2", 12)).fill("250");
  await page.getByTestId("target-save").click();
  await expect(page.getByTestId("target-success")).toBeVisible();
}
async function open(page: Page, path: string) {
  await page.goto(path);
  await hydrated(page.getByTestId(path.endsWith("/revise") ? "target-view" : "tappr-table"));
}

test("Target Settings: Apply opens the grid, totals follow the typing, one Save submits it, and it opens again with what was saved", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  await expect(page.getByTestId("target-month")).toHaveValue(month);
  await expect(page.getByTestId("target-table")).toHaveCount(0);
  await hydrated(page.getByTestId("target-apply"));
  await page.getByTestId("target-apply").click();
  const table = page.getByTestId("target-table");
  await expect(table.locator('tbody tr[data-kind="route"]')).toHaveCount(2); // the selling routes, not the AMO route
  await expect(table.locator('tbody tr[data-kind="zone"]')).toHaveCount(1);
  // nothing typed, then a decimal: refused before anything is sent
  await page.getByTestId("target-save").click();
  await expect(page.getByTestId("target-problems")).toBeVisible();
  await page.getByTestId(cell("1", 11)).fill("1.5");
  await page.getByTestId("target-save").click();
  await expect(page.getByTestId("target-problems").locator("li")).toHaveCount(1);
  await page.getByTestId(cell("1", 11)).fill("1500");
  await page.getByTestId(cell("2", 11)).fill("300");
  await expect(table.locator('tbody tr[data-kind="territory"]')).toContainText(/1,800|১,৮০০/);
  await page.getByTestId("target-save").click();
  await expect(page.getByTestId("target-success")).toBeVisible();
  await expect(page.getByTestId("target-table")).toHaveCount(0);

  await page.getByTestId("target-apply").click();
  await expect(page.getByTestId(cell("1", 11))).toHaveValue("1500");
  // another territory is refused by the API through the proxy
  expect(await page.evaluate(async (m) => (await fetch(`/api/bff/territory-targets/grid?territory_id=335&month=${m}`, { credentials: "same-origin" })).status, month)).toBe(403);
});

test("Target Settings: Download Sample gives the workbook; an uploaded workbook is shown, its problems are listed, and a good one is saved", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  await hydrated(page.getByTestId("target-sample"));
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("target-sample").click()]);
  expect(download.suggestedFilename()).toMatch(/\.xlsx$/);

  await page.getByTestId("target-upload").locator("summary").click();
  await page.getByTestId("target-file").setInputFiles({ name: "t.txt", mimeType: "text/plain", buffer: Buffer.from("a,b") });
  await expect(page.getByTestId("target-error")).toBeVisible();
  await page.getByTestId("target-error-ok").click();
  // the workbook of another territory: listed, Save stays off
  await page.getByTestId("target-file").setInputFiles(await book({ "R-335-01|11": "5" }, 335));
  await page.getByTestId("target-view-excel").click();
  await expect(page.getByTestId("target-problems")).toBeVisible();
  await expect(page.getByTestId("target-excel-save")).toBeDisabled();
  await page.getByTestId("target-excel-close").click();
  // the good workbook
  await page.getByTestId("target-file").setInputFiles(await book({ "R-334-01|11": "1200", "R-334-02|12": "300" }));
  await expect(page.getByTestId("target-file-name")).toHaveText("target-banani.xlsx");
  await page.getByTestId("target-view-excel").click();
  await expect(page.getByTestId("target-problems")).toHaveCount(0);
  await page.getByTestId("target-excel-save").click();
  await expect(page.getByTestId("target-success")).toBeVisible();
  await expect(page.getByTestId("target-excel")).toHaveCount(0);
});

test("Target Approval Panel: the TSO sees details and summary; DMO, Wing Manager and National approve in order", async ({ page }) => {
  await setTarget(page);
  await open(page, "/admin/territory-targets/approve");
  await expect(page.getByTestId("tappr-ok-334")).toHaveCount(0);
  await page.getByTestId("tappr-view-334").click();
  await expect(page.getByTestId("target-look").getByTestId("target-table").locator('tbody tr[data-kind="route"]')).toHaveCount(2);
  await page.getByTestId("target-look-close").click();
  await page.getByTestId("tappr-summary-334").click();
  await expect(page.getByTestId("target-summary")).toContainText("Maxim");
  await expect(page.getByTestId("target-summary")).toContainText(/1,500|১,৫০০/);

  // not the Wing Manager's turn yet
  await as(page, "wm1", "wm-pass-1");
  await open(page, "/admin/territory-targets/approve");
  await expect(page.getByTestId("tappr-pick-334")).toBeDisabled();
  await expect(page.getByTestId("tappr-approve")).toBeDisabled();

  await as(page, "dmo1", "dmo-pass-1");
  await page.goto("/admin/territory-targets/set");
  await expect(page.getByTestId("forbidden")).toBeVisible();
  await open(page, "/admin/territory-targets/approve");
  await page.getByTestId("tappr-ok-334").click();
  await page.getByTestId("target-decide-yes").click();
  await expect(page.getByTestId("target-success")).toBeVisible();
  await expect(page.getByTestId("tappr-dmo-334")).toContainText(/approved \(\d{4}-\d\d-\d\d \d\d:\d\d (AM|PM)\)/);
  await expect(page.getByTestId("tappr-ok-334")).toHaveCount(0);

  for (const [user, pass, col] of [["wm1", "wm-pass-1", "wm"], ["nat1", "nat-pass-1", "national"]] as const) {
    await as(page, user, pass);
    await open(page, "/admin/territory-targets/approve");
    await page.getByTestId("tappr-pick-334").check();
    await page.getByTestId("tappr-approve").click();
    await page.getByTestId("target-decide-yes").click();
    await expect(page.getByTestId(`tappr-${col}-334`)).toContainText("approved (");
  }
});

test("a rejection counts and returns the target with the note; a short note is refused; the TSO deletes a target nobody decided", async ({ page }) => {
  await setTarget(page);
  await as(page, "dmo1", "dmo-pass-1");
  await open(page, "/admin/territory-targets/approve");
  await page.getByTestId("tappr-no-334").click();
  await page.getByTestId("target-note").fill("short");
  await page.getByTestId("target-decide-yes").click();
  await expect(page.getByTestId("target-note-short")).toBeVisible();
  await page.getByTestId("target-note").fill("The Banani route 1 target is too low");
  await page.getByTestId("target-decide-yes").click();
  await expect(page.getByTestId("target-success")).toBeVisible();

  await as(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  await expect(page.getByTestId("target-returned-334")).toContainText("The Banani route 1 target is too low");
  await setTarget(page);
  await open(page, "/admin/territory-targets/approve");
  await page.getByTestId("tappr-delete-334").click();
  await page.getByTestId("target-sure-no").click();
  await expect(page.getByTestId("tappr-row-334")).toBeVisible();
  await page.getByTestId("tappr-delete-334").click();
  await page.getByTestId("target-sure-yes").click();
  await expect(page.getByTestId("tappr-row-334")).toHaveCount(0);

  await as(page, "tso999", "tso-pass-3");
  await page.goto("/admin/territory-targets/approve");
  await expect(page.getByTestId("tappr-empty")).toBeVisible();
});

test("Target Revise Panel: an approved target is revised through the three levels, then the TSO may delete it", async ({ page }) => {
  await setTarget(page);
  const levels = [["dmo1", "dmo-pass-1"], ["wm1", "wm-pass-1"], ["nat1", "nat-pass-1"]] as const;
  for (const [user, pass] of levels) {
    await as(page, user, pass);
    await open(page, "/admin/territory-targets/approve");
    if (user === "dmo1") await page.getByTestId("tappr-ok-334").click();
    else {
      await page.getByTestId("tappr-pick-334").check();
      await page.getByTestId("tappr-approve").click();
    }
    await page.getByTestId("target-decide-yes").click();
    await expect(page.getByTestId("target-success")).toBeVisible();
  }
  await as(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/revise");
  await expect(page.getByTestId("forbidden")).toBeVisible();
  await open(page, "/admin/territory-targets/approve");
  await expect(page.getByTestId("tappr-delete-target-334")).toHaveCount(0);
  await page.getByTestId("tappr-revise-334").click();
  await page.getByTestId("target-sure-yes").click();
  await expect(page.getByTestId("target-success")).toBeVisible();
  for (const [user, pass] of levels) {
    await as(page, user, pass);
    await open(page, "/admin/territory-targets/revise");
    await page.getByTestId("trev-approve-334").click();
    await page.getByTestId("target-sure-yes").click();
    await expect(page.getByTestId("target-success")).toBeVisible();
    await expect(page.getByTestId("trev-approve-334")).toHaveCount(0);
  }
  await as(page, "tso334", "tso-pass-1");
  await open(page, "/admin/territory-targets/approve");
  await page.getByTestId("tappr-delete-target-334").click();
  await page.getByTestId("target-sure-yes").click();
  await expect(page.getByTestId("tappr-row-334")).toHaveCount(0);
});

test("Report Target Allocation: a range and Download Excel, no table; a refusal shows the portal's own box", async ({ page }) => {
  await loginOk(page, "dmo1", "dmo-pass-1");
  await page.goto("/admin/territory-targets");
  await hydrated(page.getByTestId("target-report-download"));
  await expect(page.getByTestId("target-report").locator("table")).toHaveCount(0);
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("target-report-download").click()]);
  expect(download.suggestedFilename()).toContain(`Target Allocation Report(${month}-01 to ${month}-`);
  await page.route("**/api/bff/territory-targets/report?**", (r) => r.fulfill({ status: 500, body: "{}" }));
  await page.getByTestId("target-report-download").click();
  await expect(page.getByTestId("target-error")).toBeVisible();
});
