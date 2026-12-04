// Master-data pages that are not generated entities or code lists but belong on the master-data hub (F-ADM-046).
import type { MasterGroup } from "@/components/admin/crud/meta";
import { ADMIN_PORTAL_ROLES, SALES_PLAN_ROLES, type RoleList } from "@/lib/auth/roles";
import type { MessageKey } from "@/lib/i18n";

export interface MasterLink {
  id: string;
  href: string;
  labelKey: MessageKey;
  group: MasterGroup;
  roles: RoleList;
}

export const MASTER_LINKS: readonly MasterLink[] = [
  // The working-day calendar: weekend days (a config change) and holidays, make-up and emergency off-days.
  { id: "calendar", href: "/admin/calendar", labelKey: "cal.title", group: "lists", roles: ADMIN_PORTAL_ROLES },
  { id: "prices", href: "/admin/prices", labelKey: "menu.admin.prices", group: "products", roles: ADMIN_PORTAL_ROLES },
  // Route monthly targets (D-TARGET-MIN-01): the Excel upload behind the rings of the national dashboard and the route map.
  { id: "route-targets", href: "/admin/route-targets", labelKey: "menu.admin.route_targets", group: "routes", roles: ADMIN_PORTAL_ROLES },
  { id: "level-targets", href: "/admin/level-targets", labelKey: "menu.admin.level_targets", group: "routes", roles: ADMIN_PORTAL_ROLES },
  // KPI targets (brand memo target and KPI, month KPI and CPR, Star programme target, outlet campaign targets): the SR app's programme screens.
  { id: "kpi-targets", href: "/admin/kpi-targets", labelKey: "menu.admin.kpi_targets", group: "routes", roles: ADMIN_PORTAL_ROLES },
  // KPI registry (D-OWNER-CONFIG-PORTALS-01): which KPIs the SR KPI screen, dashboards and reports show, by role, effective-dated.
  { id: "kpi-registry", href: "/admin/kpi-registry", labelKey: "menu.admin.kpi_registry", group: "routes", roles: ADMIN_PORTAL_ROLES },
  // Houses with the same name in one territory: resolve so the dashboard House filter lists each active house once (docs/34 s2).
  { id: "house-dedupe", href: "/admin/house-dedupe", labelKey: "menu.admin.house_dedupe", group: "geography", roles: ADMIN_PORTAL_ROLES },
  // Outlet import from Excel: the channel is mandatory on every row (docs/34 s2).
  { id: "outlet-import", href: "/admin/outlet-import", labelKey: "oi.title", group: "outlets", roles: ["ADMIN", "SUPERADMIN"] },
  { id: "sales-plan", href: "/admin/sales-plan", labelKey: "menu.admin.sales_plan", group: "products", roles: SALES_PLAN_ROLES },
  { id: "sr-transfer", href: "/admin/sr-transfer", labelKey: "menu.admin.sr_transfer", group: "routes", roles: ADMIN_PORTAL_ROLES },
  { id: "code-lists", href: "/admin/code-lists/qc_fault_type", labelKey: "menu.config.qc_faults", group: "lists", roles: ADMIN_PORTAL_ROLES },
  { id: "print-templates", href: "/admin/print-templates", labelKey: "menu.config.print_templates", group: "lists", roles: ADMIN_PORTAL_ROLES },
  { id: "sr-lifecycle", href: "/admin/sr-lifecycle", labelKey: "menu.admin.sr_lifecycle", group: "routes", roles: ["ADMIN", "SUPERADMIN"] },
  { id: "tutorials", href: "/admin/tutorials", labelKey: "menu.admin.tutorials", group: "lists", roles: ADMIN_PORTAL_ROLES },
  { id: "surveys", href: "/admin/surveys", labelKey: "def.surveys.title", group: "lists", roles: ADMIN_PORTAL_ROLES },
  { id: "rubrics", href: "/admin/rubrics", labelKey: "def.rubrics.title", group: "lists", roles: ADMIN_PORTAL_ROLES },
  { id: "content", href: "/admin/content", labelKey: "def.content.title", group: "lists", roles: ADMIN_PORTAL_ROLES },
];
