// The menu is data: role -> items. Add an entry here (or contribute one from a route group, see ADMIN_MENU) and the
// shell renders it for the roles listed; nothing in the layout names a role (docs/23: menu driven from data).
import { ADMIN_MENU } from "@/app/admin/menu";
import { CONFIG_MENU } from "@/app/admin/config-menu";
import type { Role } from "@/contract/types";
import type { MessageKey } from "@/lib/i18n";
import { SUPPORT_DASHBOARD_PATHS, WEB_ROLES, type RoleList } from "@/lib/auth/roles";
import { CALL_ROLES } from "@/lib/dash/calls";
import { FLAGGED_MEMO_ROLES } from "@/lib/dash/flagged-memos";
import { REPORT_ROLES, WEB_REPORTS } from "@/lib/reports/catalog";
import { canSee, moduleOfPage, type ModuleGrants } from "@/lib/admin/modules";
import { withoutParked } from "./parked";

export type MenuGroup = "main" | "reports" | "products" | "admin" | "config";

export interface MenuItem {
  id: string;
  /** Page-registry id the role x menu x action matrix (cfg.web.menu_by_role) knows this item by; items without one are always shown. */
  menuId?: string;
  labelKey: MessageKey;
  href: string;
  roles: RoleList;
  group: MenuGroup;
}

/** Everyone with web access except SUPPORT, which keeps only the pages in SUPPORT_DASHBOARD_PATHS. */
const NOT_SUPPORT: RoleList = WEB_ROLES.filter((r) => r !== "SUPPORT");
const rolesFor = (href: string): RoleList => (SUPPORT_DASHBOARD_PATHS.some((p) => href === p) ? WEB_ROLES : NOT_SUPPORT);

/** What the server answers a BRAND user (`PortalLevels.BRAND_ROUTES`: the reads that can be cut to its brands). Every other page would only say "You are not allowed", so it is not in that menu. */
const BRAND_PAGES: ReadonlySet<string> = new Set(["dashboard", "kpi", "promotions", "credentials", "report-promotion"]);

const ALL_DASHBOARD_MENU: readonly MenuItem[] = [
  { id: "dashboard", labelKey: "menu.dashboard", href: "/", roles: rolesFor("/"), group: "main" },
  { id: "daily-tracking", labelKey: "menu.daily_tracking", href: "/daily-tracking", roles: rolesFor("/daily-tracking"), group: "main" },
  { id: "leaderboard", labelKey: "report.leaderboard", href: "/leaderboard", roles: REPORT_ROLES, group: "main" },
  { id: "tso-daily-tracking", labelKey: "pf.menu.tracking_by_route", href: "/tso-daily-tracking", roles: rolesFor("/tso-daily-tracking"), group: "main" },
  { id: "final-submit", labelKey: "menu.final_submit", href: "/final-submit", roles: rolesFor("/final-submit"), group: "main" },
  { id: "sync-health", labelKey: "menu.sync_health", href: "/sync-health", roles: rolesFor("/sync-health"), group: "main" },
  { id: "exceptions", labelKey: "menu.exceptions", href: "/exceptions", roles: rolesFor("/exceptions"), group: "main" },
  { id: "flagged-memos", labelKey: "menu.flagged_memos", href: "/flagged-memos", roles: FLAGGED_MEMO_ROLES, group: "main" },
  { id: "calls", labelKey: "menu.calls", href: "/calls", roles: CALL_ROLES, group: "main" },
  { id: "targets", labelKey: "menu.targets", href: "/targets", roles: NOT_SUPPORT.filter((r) => r !== "BRAND"), group: "main" },
  { id: "kpi", labelKey: "menu.kpi", href: "/kpi", roles: NOT_SUPPORT, group: "main" },
  { id: "promotions", labelKey: "menu.promotions", href: "/promotions", roles: NOT_SUPPORT, group: "main" },
  { id: "leave", labelKey: "menu.leave", href: "/leave", roles: rolesFor("/leave"), group: "main" },
  { id: "routes", labelKey: "menu.routes", href: "/routes", roles: rolesFor("/routes"), group: "main" },
  { id: "tutorial", labelKey: "menu.tutorial", href: "/tutorial", roles: rolesFor("/tutorial"), group: "main" },
  { id: "credentials", labelKey: "menu.credentials", href: "/credentials", roles: rolesFor("/credentials"), group: "main" },
  ...(["category", "segment", "brand", "variant"] as const).map((l): MenuItem => ({ id: `products-${l}`, labelKey: `menu.products.${l}`, href: `/products/${l}`, roles: NOT_SUPPORT, group: "products" })),
  { id: "products-tree", labelKey: "menu.products.tree", href: "/products/tree", roles: rolesFor("/products/tree"), group: "products" },
  ...WEB_REPORTS.filter((r) => r.menu !== false).map((r): MenuItem => ({ id: `report-${r.slug}`, labelKey: r.titleKey, href: `/reports/${r.slug}`, roles: r.roles ?? REPORT_ROLES, group: "reports" })),
];

export const DASHBOARD_MENU: readonly MenuItem[] = ALL_DASHBOARD_MENU.map((m) => (BRAND_PAGES.has(m.id) ? m : { ...m, roles: m.roles.filter((r) => r !== "BRAND") }));

export const MENU: readonly MenuItem[] = [...DASHBOARD_MENU, ...ADMIN_MENU, ...CONFIG_MENU];

export interface MenuSection {
  group: MenuGroup;
  labelKey: MessageKey;
  items: MenuItem[];
}

const GROUP_LABEL: Record<MenuGroup, MessageKey> = { main: "menu.group.main", reports: "menu.group.reports", products: "menu.group.products", admin: "menu.group.admin", config: "menu.group.config" };

/** `allowed`: menu ids the matrix grants this user (view); null = no matrix known, the static role lists decide alone. */
/** `grants`: an ADMIN's module claim (D-WEB-ADMIN-MENU-01): an entry whose module has no grant is hidden, not greyed; null = no module filter. */
/** `deviceManagement`: false drops the parked enrolment and device pages (./parked.ts); the shell passes what the server said, the default lists the whole menu. */
export function menuFor(role: Role, menu: readonly MenuItem[] = MENU, allowed: ReadonlySet<string> | null = null, grants: ModuleGrants | null = null, deviceManagement = true): MenuSection[] {
  menu = withoutParked(menu, deviceManagement);
  const sections: MenuSection[] = [];
  for (const group of ["main", "reports", "products", "admin", "config"] as const) {
    const items = menu.filter((m) => m.group === group && m.roles.includes(role) && (allowed === null || m.menuId === undefined || allowed.has(m.menuId)) && canSee(grants, moduleOfPage(m.href)));
    if (items.length) sections.push({ group, labelKey: GROUP_LABEL[group], items });
  }
  return sections;
}
