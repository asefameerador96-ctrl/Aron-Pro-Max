import { expect, test, type Page } from "@playwright/test";
import writeExcelFile from "write-excel-file/node";
import { hydrated, loginOk, resetMock } from "./helpers";

// Territory target set (lanes targets-parity and portal-familiarity, contract 1.61.0 and 1.67.0) against the mock
// (mock/territory-targets.ts), under the vendor's page names: the TSO sets his target on Target > Set Target (the Excel upload in
// one step, or the on-screen route grid); the DMO, the Wing Manager and the Target Portal Owner decide on Target > Target Approve
// List, where they see the route lines; Target > Target Allocation Report shows the status of each level and exports to Excel.
test.beforeEach(async () => {
  await resetMock();
});

const XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const month = new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit" }).format(new Date()).slice(0, 7);
const HEAD = ["Route Code", "Route Name", "SR", "Variant ID", "Variant", "Category", "Unit", "Last Month Target", "Last Month Sale", "New Month Target", "Growth %"];
const sheet = async (rows: [string, number | string, number | string | null][]) => ({
  name: "target-T-334.xlsx",
  mimeType: XLSX,
  buffer: await writeExcelFile([HEAD, ...rows.map(([route, variant, qty]) => [route, "Route", "SR", variant, "Variant", "Cigarette", "stick", 1000, 900, qty, null])].map((r) => r.map((value) => (value === null ? null : { value })))).toBuffer(),
});

/** One decision through POST /api/bff/team-op from the signed-in page (the same call the approve list makes). */
async function decide(page: Page, requestId: number, version: number, decision: "approve" | "reject", reason?: string): Promise<number> {
  return page.evaluate(
    async ({ requestId, version, decision, reason }) => {
      const res = await fetch("/api/bff/team-op", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        credentials: "same-origin",
        body: JSON.stringify({ op: "approval.decide", params: { request_id: String(requestId) }, body: { decision, decision_uuid: crypto.randomUUID() }, version, ...(reason ? { reason } : {}) }),
      });
      return res.status;
    },
    { requestId, version, decision, reason },
  );
}

/** The TSO uploads the good workbook on Set Target (one step: choose the file, press Upload) and returns the approval request id. */
async function submitAsTso(page: Page): Promise<number> {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  await hydrated(page.getByTestId("tts-file"));
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, 1200], ["R-334-01", 12, null], ["R-334-02", 12, 300]]));
  await page.getByTestId("tts-submit").click();
  await expect(page.getByTestId("tts-ok")).toBeVisible();
  await expect(page.getByTestId("tts-summary")).toContainText("Territory - Banani  - Route Wise Target of -");
  await page.goto("/admin/territory-targets/approve");
  return Number(await page.getByTestId("tappr-view-334").getAttribute("data-request-id"));
}

test("Set Target: the TSO downloads the sample, sees sheet and server problems, uploads in one step with no reason, and the report shows it", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  // his own territory only; no "check" step and no reason box
  await expect(page.getByTestId("tset-territory").locator("option")).toHaveText(["Banani"]);
  await expect(page.getByTestId("tts-check")).toHaveCount(0);
  await expect(page.getByTestId("tts-reason")).toHaveCount(0);
  await expect(page.getByTestId("tset-month")).toHaveAttribute("type", "month");
  await expect(page.getByTestId("tset-month")).toHaveValue(month);

  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("tts-download").click()]);
  expect(download.suggestedFilename()).toBe(`target-T-334-${month}.xlsx`);

  await hydrated(page.getByTestId("tts-file"));
  await expect(page.getByTestId("tts-submit")).toBeDisabled(); // nothing chosen yet
  // a decimal quantity is found in the browser: nothing can be sent
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, "1.5"]]));
  await expect(page.getByTestId("tts-issues").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("tts-submit")).toBeDisabled();
  // a route of another territory is refused by the server with the sheet row; nothing is submitted
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, 100], ["R-335-01", 11, 50]]));
  await page.getByTestId("tts-submit").click();
  await expect(page.getByTestId("tts-server-issues").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("tts-error")).toBeVisible();
  // a wrong file type
  await page.getByTestId("tts-file").setInputFiles({ name: "t.txt", mimeType: "text/plain", buffer: Buffer.from("a,b") });
  await expect(page.getByTestId("tts-file-error")).toBeVisible();

  // the good workbook: one press of Upload submits it; the route with no SR is named
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, 1200], ["R-334-01", 12, null], ["R-334-02", 12, 300]]));
  await page.getByTestId("tts-submit").click();
  await expect(page.getByTestId("tts-ok")).toBeVisible();
  await expect(page.getByTestId("tts-warnings")).toContainText("R-334-02");

  // Target Allocation Report: his territory only, now waiting for the DMO
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("tts-upload")).toHaveCount(0); // the upload lives on Set Target
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  for (const h of ["Wing", "Division", "Territory", "Target Name", "Start Date", "End Date", "DMO Status", "WM Status", "National Status", "Upload Status"]) await expect(page.getByTestId("data-table").locator("thead")).toContainText(h);
  const row = page.getByTestId("data-table").locator("tbody tr").first();
  await expect(row).toContainText("Territory - Banani  - Route Wise Target of -");
  await expect(row).toContainText("pending");
  await expect(row).toContainText("Uploaded");
  await expect(page.locator('input[name="month"]')).toHaveAttribute("type", "month");

  // another territory's workbook is refused by the API through the proxy
  expect(await page.evaluate(async () => (await fetch("/api/bff/territory-targets/template?territory_id=335", { credentials: "same-origin" })).status)).toBe(403);
});

test("Set Target: Apply opens the route grid with last month's figures; typed targets are saved as one submission", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/set");
  await expect(page.getByTestId("tgrid")).toHaveCount(0); // the grid opens on Apply
  await page.getByTestId("tset-apply").click();
  await hydrated(page.getByTestId("tgrid-save"));
  // the selling routes of the territory (no AMO route) and the variants of the product type
  await expect(page.getByTestId("tgrid-table").locator("tbody tr")).toHaveCount(2);
  await expect(page.getByTestId("tgrid-table")).not.toContainText("R-334-A1");
  await expect(page.getByTestId("tgrid-R-334-01-11")).toHaveValue("");
  // nothing typed, then a decimal: refused in the browser
  await page.getByTestId("tgrid-save").click();
  await expect(page.getByTestId("tgrid-error")).toBeVisible();
  await page.getByTestId("tgrid-R-334-01-11").fill("1.5");
  await page.getByTestId("tgrid-save").click();
  await expect(page.getByTestId("tgrid-error")).toBeVisible();
  await page.getByTestId("tgrid-R-334-01-11").fill("1500");
  await page.getByTestId("tgrid-R-334-02-12").fill("250");
  await page.getByTestId("tgrid-save").click();
  await expect(page.getByTestId("tgrid-ok")).toBeVisible();

  // the approve list shows the TSO his own upload with its route lines, and no decision buttons
  await page.goto("/admin/territory-targets/approve");
  await expect(page.getByTestId("data-table").first().locator("tbody tr")).toHaveCount(1);
  await page.getByTestId("tappr-view-334").click();
  const detail = page.getByTestId("tappr-detail");
  await expect(detail).toContainText("Territory - Banani  - Route Wise Target of -");
  await expect(detail.getByTestId("data-table").locator("tbody tr")).toHaveCount(2);
  await expect(detail).toContainText("R-334-01");
  await expect(detail).toContainText("MaxR");
  await expect(page.getByTestId("tappr-actions")).toHaveCount(0);

  // the grid opens again with what was saved
  await page.goto(`/admin/territory-targets/set?territory_id=334&month=${month}`);
  await expect(page.getByTestId("tgrid-R-334-01-11")).toHaveValue("1500");
});

test("Target Approve List: DMO, Wing Manager and the Target Portal Owner approve in order; the report shows each status and exports", async ({ page, context }) => {
  const id = await submitAsTso(page);
  expect(await decide(page, id, 1, "approve")).toBe(409); // the maker cannot approve his own submission

  await context.clearCookies();
  await loginOk(page, "wm1", "wm-pass-1");
  await page.goto("/admin/territory-targets/approve");
  expect(await decide(page, id, 1, "approve")).toBe(403); // not the Wing Manager's level yet
  await page.getByTestId("tappr-view-334").click();
  await expect(page.getByTestId("tappr-detail")).toBeVisible();
  await expect(page.getByTestId("tappr-actions")).toHaveCount(0);

  await context.clearCookies();
  await loginOk(page, "dmo1", "dmo-pass-1");
  await page.goto("/admin/territory-targets/set");
  await expect(page.getByTestId("forbidden")).toBeVisible(); // a DMO does not set targets
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(2); // his division: Banani and Gulshan
  await page.goto("/admin/territory-targets/approve");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1); // only the uploaded one
  await expect(page.getByTestId("tappr-status-334")).toContainText("ডিএমও"); // "DMO approval pending"
  // View: the route lines of the upload, then Approve with no reason
  await page.getByTestId("tappr-view-334").click();
  const detail = page.getByTestId("tappr-detail");
  await expect(detail.getByTestId("data-table").locator("tbody tr")).toHaveCount(2);
  await expect(detail).toContainText("R-334-02");
  await hydrated(page.getByTestId("tappr-approve"));
  await page.getByTestId("tappr-approve").click();
  await expect(page.getByTestId("tappr-ok")).toBeVisible();
  await expect(page.getByTestId("tappr-status-334")).toContainText("ডব্লিউএমও"); // "WMO approval pending"
  await expect(page.getByTestId("tappr-actions")).toHaveCount(0);

  await context.clearCookies();
  await loginOk(page, "wm1", "wm-pass-1");
  expect(await decide(page, id, 2, "approve")).toBe(200);

  await context.clearCookies();
  await loginOk(page, "admin1", "admin-pass-1", "123456");
  expect(await decide(page, id, 3, "approve")).toBe(200);
  await page.goto(`/admin/territory-targets?month=${month}&division_id=10`);
  const row = page.getByTestId("data-table").locator("tbody tr", { hasText: "Banani" });
  await expect(row.locator("td", { hasText: /^approved \(\d{4}-\d\d-\d\d \d\d:\d\d (AM|PM)\)$/ })).toHaveCount(3);
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(2); // the division filter leaves the outer territory out
  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("tts-export").click()]);
  expect(download.suggestedFilename()).toBe(`target-allocation-report-${month}.xlsx`);
});

test("Target Approve List: a rejection needs a reason and returns the set to the TSO with it; another territory's TSO sees nothing of it", async ({ page, context }) => {
  const id = await submitAsTso(page);

  await context.clearCookies();
  await loginOk(page, "dmo1", "dmo-pass-1");
  await page.goto("/admin/territory-targets/approve?view=334");
  expect(await decide(page, id, 1, "reject", "short")).toBe(400);
  await hydrated(page.getByTestId("tappr-reject"));
  await page.getByTestId("tappr-reject").click();
  await expect(page.getByTestId("tappr-error")).toBeVisible(); // no reason yet
  await page.getByTestId("tappr-reason").fill("The Banani route 1 target is too low");
  await page.getByTestId("tappr-reject").click();
  await expect(page.getByTestId("tappr-ok")).toBeVisible();

  await context.clearCookies();
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("tts-reason-334")).toContainText("The Banani route 1 target is too low");
  await expect(page.getByTestId("data-table")).toContainText("rejected (");
  await page.goto("/admin/territory-targets/set");
  await expect(page.getByTestId("tset-returned")).toContainText("The Banani route 1 target is too low");

  await context.clearCookies();
  await loginOk(page, "tso999", "tso-pass-3");
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("data-table")).not.toContainText("Banani");
  await page.goto("/admin/territory-targets/approve");
  await expect(page.getByTestId("table-empty")).toBeVisible();
});

test("Target Revise List: a list page over the target revisions for the head-office levels; a TSO has no such page", async ({ page, context }) => {
  await loginOk(page, "wm1", "wm-pass-1");
  await page.goto("/admin/territory-targets/revise");
  await expect(page.locator("h1")).toBeVisible();
  await expect(page.locator('input[name="month"]')).toHaveAttribute("type", "month");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("data-table")).toContainText("wing: Dhaka Wing");
  await page.goto("/admin/territory-targets/revise?month=2031-01");
  await expect(page.getByTestId("table-empty")).toBeVisible();

  await context.clearCookies();
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets/revise");
  await expect(page.getByTestId("forbidden")).toBeVisible();
});
