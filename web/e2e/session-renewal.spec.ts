// D-PORTAL-PARITY-22: an open, untouched dashboard outlives its access token. The renewal used to be a redirect inside the page's own background re-read, which the
// browser's router replayed without end: the page went blank until it was reloaded.
import { expect, test } from "@playwright/test";
import { MOCK, loginOk, resetMock } from "./helpers";

const ttl = (seconds: number) => fetch(`${MOCK}/__mock/access-ttl`, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ seconds }) });
const renewals = async () => ((await (await fetch(`${MOCK}/__mock/state`)).json()) as { refreshCount: number }).refreshCount;

test.beforeEach(resetMock);
test.afterEach(resetMock);

test("the dashboard stays on screen when its session is renewed during a background re-read", async ({ page }) => {
  test.setTimeout(60_000);
  await ttl(97); // renewed when less than 90 s are left: about 7 s after the sign-in
  await loginOk(page, "analyst1", "analyst-pass-1");
  await ttl(900); // the renewed token is a normal one
  const grid = page.getByTestId("nat-grid");
  await expect(grid).toBeVisible();
  const before = await renewals();
  let navigations = 0;
  page.on("framenavigated", (f) => { if (f === page.mainFrame()) navigations++; });
  await page.waitForTimeout(9_000);
  const answered = page.waitForResponse((r) => r.request().headers()["rsc"] === "1" && new URL(r.url()).pathname === "/" && r.status() === 200);
  await page.evaluate(() => window.dispatchEvent(new Event("focus"))); // coming back to the tab re-reads the page (FOCUS_MIN_MS)
  await answered;
  await page.waitForTimeout(3_000);
  expect(await renewals(), "the session was renewed").toBeGreaterThan(before);
  await expect(grid).toBeVisible();
  await expect(page.getByTestId("who")).toBeVisible();
  expect(new URL(page.url()).pathname).toBe("/");
  expect(navigations, "no redirect loop").toBeLessThan(5);
});
