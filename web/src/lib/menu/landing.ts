// Where a portal owner lands (lane portal-familiarity, D-PORTAL-FAM-10). A portal owner is an ADMIN whose preset grants a few modules and
// not `reports`: the dashboard would answer "no access", so the home sends him to his own first page instead: the Target owner to the
// Target Approve List, the KPI owner to the KPI plans, the Promotion owner to the promotions, anyone else to the first entry of his menu.
// This only chooses a page; every page and the API judge the grants again.
import type { Role } from "@/contract/types";
import { canSee, type ModuleGrants } from "@/lib/admin/modules";
import { MENU, menuFor } from "./menu";
import { arrangeNav } from "./nav-tree";

const OWN_PAGE = [
  ["targets", "/admin/territory-targets/approve"],
  ["kpi", "/admin/kpi-plans"],
  ["discounts", "/admin/discounts"],
] as const;

/** The page to open instead of the dashboard, or null when the dashboard is the caller own home (or nothing at all is permitted). */
export function ownerLanding(role: Role, grants: ModuleGrants | null, allowed: ReadonlySet<string> | null = null, deviceManagement = false): string | null {
  if (role !== "ADMIN" || grants === null || canSee(grants, "reports")) return null;
  const hrefs = arrangeNav(menuFor(role, MENU, allowed, grants, deviceManagement), role).flatMap((n) => n.items.map((i) => i.href)).filter((h) => h !== "/");
  for (const [module, href] of OWN_PAGE) if (canSee(grants, module) && hrefs.includes(href)) return href;
  return hrefs[0] ?? null;
}
