import { expect, type Locator, type Page } from "@playwright/test";

export const MOCK = `http://127.0.0.1:${process.env.E2E_MOCK_PORT ?? 4010}`;

export async function resetMock(): Promise<void> {
  await fetch(`${MOCK}/__mock/reset`, { method: "POST" });
}

/** Runs the membership job of the audience mock: every version that waits for its outlet list gets it (the real job runs a few minutes after a save). */
export async function runAudienceJob(): Promise<void> {
  await fetch(`${MOCK}/__mock/audience-job`, { method: "POST" });
}

/** Password step. Use `totp` for admin roles (the mock accepts 123456). */
export async function login(page: Page, username: string, password: string, totp?: string): Promise<void> {
  await page.goto("/login");
  await page.getByTestId("login-form").locator('input[name="username"]').fill(username);
  await page.getByTestId("login-form").locator('input[name="password"]').fill(password);
  await page.getByTestId("login-form").locator('button[type="submit"]').click();
  if (totp) {
    await expect(page.getByTestId("mfa-form")).toBeVisible();
    await page.getByTestId("mfa-form").locator('input[name="code"]').fill(totp);
    await page.getByTestId("mfa-form").locator('button[type="submit"]').click();
  }
}

/** Login that must succeed: also waits for the post-login navigation so later `goto` calls do not race it. */
export async function loginOk(page: Page, username: string, password: string, totp?: string): Promise<void> {
  await login(page, username, password, totp);
  await expect(page.getByTestId("who")).toBeVisible();
  // The sign-in finishes with client navigations: away from /login to "/", and for a role whose home redirects (SUPPORT: "/" -> /sync-health)
  // a second one. A `goto` issued while they are still in flight is superseded and aborts (net::ERR_ABORTED, route-targets "SUPPORT reads").
  // Wait for the landing and for the network to settle so every spec's next goto starts from a settled page.
  await page.waitForURL((u) => !u.pathname.startsWith("/login"));
  await page.waitForLoadState("networkidle");
}

/** A Dhaka business date `n` days from now (the portal refuses past dates, so tests use relative ones). */
export function dhakaPlus(n: number): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone: "Asia/Dhaka", year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date(Date.now() + n * 86_400_000));
}

/** Wait until React has attached to an element (hydration done). A click or fill before that is lost or reverted, which makes a journey flaky under load. */
export async function hydrated(locator: Locator): Promise<void> {
  await expect(locator).toBeVisible();
  await locator.evaluate((el) => new Promise<void>((resolve, reject) => {
    const started = Date.now();
    const check = () => {
      if (Object.keys(el).some((k) => k.startsWith("__reactProps$"))) resolve();
      else if (Date.now() - started > 15_000) reject(new Error("element never hydrated"));
      else setTimeout(check, 25);
    };
    check();
  }));
}

/** Open a parent of the side menu (lane portal-familiarity: a parent is closed until it is opened or holds the page on screen). */
export async function openNav(page: Page, group: string): Promise<void> {
  const button = page.getByTestId("sidebar").getByTestId(`nav-group-${group}`).getByRole("button").first();
  await hydrated(button);
  if ((await button.getAttribute("aria-expanded")) !== "true") await button.click();
  await expect(button).toHaveAttribute("aria-expanded", "true");
}

/** The one source of the dashboard performance budget (docs/31): JS on the wire (KB), LCP (ms) and CLS. Used by dash-perf and discounts-quality. */
export const BUDGET = { jsKbGzip: 300, lcpMs: 3500, cls: 0.1 } as const;

/** Answers the record picker for outlets the mock's outlet list does not hold: every number typed is one shop of that id. */
export async function anyRecordCanBePicked(page: Page): Promise<void> {
  await page.route("**/api/bff/admin/pick?*", (route) => {
    const u = new URL(route.request().url());
    const id = u.searchParams.get("id") ?? u.searchParams.get("q") ?? "";
    return route.fulfill({ json: { items: /^[1-9]\d*$/.test(id) ? [{ id, code: id, label: `${id} · Shop ${id}` }] : [] } });
  });
}

/** Types into a record picker (kit/id-picker.tsx) and takes the first row found. */
export async function pick(page: Page, selector: string, text: string): Promise<void> {
  await page.locator(selector).fill(text);
  await page.locator(`${selector}-list`).getByRole("option").first().click();
  await expect(page.locator(selector)).toHaveValue(/ · /);
}
