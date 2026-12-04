import { expect, test, type Page } from "@playwright/test";
import writeExcelFile from "write-excel-file/node";
import { hydrated, loginOk, resetMock } from "./helpers";

// Territory target set (lane targets-parity, contract 1.61.0) against the mock (mock/territory-targets.ts): the TSO downloads the
// workbook, uploads it and submits; the DMO, the Wing Manager and the Target Portal Owner decide through the portal's whitelisted
// proxy; the Target Allocation Report shows the status of each level and exports to Excel.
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

/** One decision through POST /api/bff/team-op from the signed-in page (the same call the approval page makes). */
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
const requestIdOf = async (page: Page, territory: number) => Number((await page.getByTestId(`tts-review-${territory}`).getAttribute("href"))!.split("/").pop());

async function submitAsTso(page: Page) {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets");
  await hydrated(page.getByTestId("tts-file"));
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, 1200], ["R-334-01", 12, null], ["R-334-02", 12, 300]]));
  await page.getByTestId("tts-check").click();
  await expect(page.getByTestId("tts-summary")).toContainText("Territory - Banani  - Route Wise Target of -");
  await page.getByTestId("tts-reason").fill("Monthly target of the Banani territory");
  await page.getByTestId("tts-submit").click();
  await expect(page.getByTestId("tts-ok")).toBeVisible();
}

test("territory targets: the TSO downloads the workbook, sees sheet and server problems, then submits his territory", async ({ page }) => {
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets");
  // his own territory only, nothing uploaded yet
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("data-table")).toContainText("Banani");
  await expect(page.getByTestId("data-table")).toContainText("Not Uploaded");
  for (const h of ["Wing", "Division", "Territory", "Target Name", "Start Date", "End Date", "DMO Status", "WM Status", "National Status", "Upload Status"]) await expect(page.getByTestId("data-table").locator("thead")).toContainText(h);

  const [download] = await Promise.all([page.waitForEvent("download"), page.getByTestId("tts-download").click()]);
  expect(download.suggestedFilename()).toBe(`target-T-334-${month}.xlsx`);

  await hydrated(page.getByTestId("tts-file"));
  // a decimal quantity is found in the browser: nothing can be sent
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, "1.5"]]));
  await expect(page.getByTestId("tts-issues").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("tts-check")).toHaveCount(0);
  // a route of another territory is refused by the server, with the sheet row
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, 100], ["R-335-01", 11, 50]]));
  await page.getByTestId("tts-check").click();
  await expect(page.getByTestId("tts-server-issues").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("tts-submit")).toHaveCount(0);
  // a wrong file type
  await page.getByTestId("tts-file").setInputFiles({ name: "t.txt", mimeType: "text/plain", buffer: Buffer.from("a,b") });
  await expect(page.getByTestId("tts-file-error")).toBeVisible();

  // the good workbook: preview, reason, submit; the report row now waits for the DMO
  await page.getByTestId("tts-file").setInputFiles(await sheet([["R-334-01", 11, 1200], ["R-334-01", 12, null], ["R-334-02", 12, 300]]));
  await page.getByTestId("tts-check").click();
  await expect(page.getByTestId("tts-warnings")).toContainText("R-334-02");
  await page.getByTestId("tts-submit").click();
  await expect(page.getByTestId("tts-error")).toBeVisible(); // no reason yet
  await page.getByTestId("tts-reason").fill("Monthly target of the Banani territory");
  await page.getByTestId("tts-submit").click();
  await expect(page.getByTestId("tts-ok")).toBeVisible();
  const row = page.getByTestId("data-table").locator("tbody tr").first();
  await expect(row).toContainText("Territory - Banani  - Route Wise Target of -");
  await expect(row).toContainText("pending");
  await expect(row).toContainText("Uploaded");

  // another territory's workbook is refused by the API through the proxy
  expect(await page.evaluate(async () => (await fetch("/api/bff/territory-targets/template?territory_id=335", { credentials: "same-origin" })).status)).toBe(403);
});

test("territory targets: DMO, Wing Manager and the Target Portal Owner approve in order; the report shows each status and exports", async ({ page, context }) => {
  await submitAsTso(page);
  const id = await requestIdOf(page, 334);
  expect(await decide(page, id, 1, "approve")).toBe(409); // the maker cannot approve his own submission

  await context.clearCookies();
  await loginOk(page, "wm1", "wm-pass-1");
  await page.goto("/admin/territory-targets");
  expect(await decide(page, id, 1, "approve")).toBe(403); // not the Wing Manager's level yet

  await context.clearCookies();
  await loginOk(page, "dmo1", "dmo-pass-1");
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(2); // his division: Banani and Gulshan
  await expect(page.getByTestId("tts-read-only")).toBeVisible(); // a DMO does not upload
  await expect(page.getByTestId("tts-review-334")).toHaveAttribute("href", `/admin/approvals/${id}`);
  expect(await decide(page, id, 1, "approve")).toBe(200);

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

test("territory targets: a rejection returns the set to the TSO with the reason; another territory's TSO sees nothing of it", async ({ page, context }) => {
  await submitAsTso(page);
  const id = await requestIdOf(page, 334);

  await context.clearCookies();
  await loginOk(page, "dmo1", "dmo-pass-1");
  expect(await decide(page, id, 1, "reject", "short")).toBe(400);
  expect(await decide(page, id, 1, "reject", "The Banani route 1 target is too low")).toBe(200);

  await context.clearCookies();
  await loginOk(page, "tso334", "tso-pass-1");
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("tts-reason-334")).toContainText("The Banani route 1 target is too low");
  await expect(page.getByTestId("data-table")).toContainText("rejected (");

  await context.clearCookies();
  await loginOk(page, "tso999", "tso-pass-3");
  await page.goto("/admin/territory-targets");
  await expect(page.getByTestId("data-table").locator("tbody tr")).toHaveCount(1);
  await expect(page.getByTestId("data-table")).not.toContainText("Banani");
});
