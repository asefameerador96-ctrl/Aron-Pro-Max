import type { Page } from "@playwright/test";

/** The request the Get Excel button makes: its own action plus every field of the filter form, exactly as the browser submits them. */
export async function excelRequest(page: Page): Promise<string> {
  return page.getByTestId("get-excel").evaluate((el) => {
    const button = el as HTMLButtonElement;
    const query = new URLSearchParams();
    for (const [k, v] of new FormData(button.form!, button)) query.append(k, String(v));
    return `${new URL(button.formAction).pathname}?${query.toString()}`;
  });
}
