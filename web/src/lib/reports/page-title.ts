import type { MessageKey } from "@/lib/i18n";
import { reportBySlug } from "./catalog";

const PAGES: Partial<Record<string, MessageKey>> = {
  "/products/tree": "pf.title.products_tree",
  "/credentials": "pf.title.credentials",
  "/tutorial": "pf.title.tutorial",
  "/admin/territory-targets": "pf.title.target_report",
  "/admin/territory-targets/set": "pf.title.target_set",
  "/admin/territory-targets/approve": "pf.title.target_approve",
  "/admin/territory-targets/revise": "pf.title.target_revise",
};

/** The title of a page whose title is not its menu name (D-PORTAL-PARITY-02). */
export function pageTitleKey(href: string): MessageKey | undefined {
  return href.startsWith("/reports/") ? reportBySlug(href.slice("/reports/".length))?.pageTitleKey : PAGES[href];
}
