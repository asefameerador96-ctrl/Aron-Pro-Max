import type { MessageKey } from "@/lib/i18n";
import { reportBySlug } from "./catalog";

const PAGES: Partial<Record<string, MessageKey>> = { "/products/tree": "pf.title.products_tree", "/tutorial": "pf.title.tutorial" };

/** The title of a page whose title is not its menu name (D-PORTAL-PARITY-02). */
export function pageTitleKey(href: string): MessageKey | undefined {
  return href.startsWith("/reports/") ? reportBySlug(href.slice("/reports/".length))?.pageTitleKey : PAGES[href];
}
