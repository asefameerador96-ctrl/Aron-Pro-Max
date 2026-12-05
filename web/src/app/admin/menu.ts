// Admin portal menu entries, contributed to the shared menu (src/lib/menu/menu.ts). Master-data tables are NOT listed one
// by one: they live on the master-data hub (/admin/master-data), grouped by section, so the menu stays short as entities grow.
import type { MenuItem } from "@/lib/menu/menu";
import { KPI_PAYOUT_ROLES, KPI_PLAN_ROLES } from "@/lib/admin/kpi-plans";
import { TARGET_APPROVE_ROLES, TARGET_REVISE_ROLES, TERRITORY_TARGET_ROLES, TERRITORY_TARGET_SUBMIT_ROLES } from "@/lib/admin/territory-targets";
import { ADMIN_PORTAL_ROLES, APPROVAL_PAGE_ROLES, AUDIT_READ_ROLES, OUTLET_REQUEST_RAISE_ROLES, OUTLET_REQUEST_READ_ROLES, TEAM_CREDENTIAL_ROLES, WHOLESALE_MARK_ROLES } from "@/lib/auth/roles";

export const ADMIN_MENU: readonly MenuItem[] = [
  { id: "admin-home", labelKey: "menu.admin.home", href: "/admin", roles: ADMIN_PORTAL_ROLES, group: "admin" },
  { id: "admin-master-data", labelKey: "menu.admin.master_data", href: "/admin/master-data", roles: ADMIN_PORTAL_ROLES, group: "admin" },
  { id: "admin-outlet-requests", labelKey: "menu.admin.outlet_requests", href: "/admin/outlet-requests", roles: OUTLET_REQUEST_READ_ROLES, group: "admin" },
  { id: "admin-outlet-change", labelKey: "menu.admin.outlet_change", href: "/admin/outlet-change", roles: OUTLET_REQUEST_RAISE_ROLES, group: "admin" },
  { id: "admin-team", labelKey: "menu.admin.team", href: "/admin/team", roles: TEAM_CREDENTIAL_ROLES, group: "admin" },
  { id: "admin-radius", labelKey: "menu.admin.radius", href: "/admin/radius", roles: ["TSO"], group: "admin" },
  { id: "admin-wholesale", labelKey: "menu.admin.wholesale", href: "/admin/wholesale-marking", roles: WHOLESALE_MARK_ROLES, group: "admin" },
  { id: "admin-sales-plan", labelKey: "menu.admin.sales_plan", href: "/admin/sales-plan", roles: ["TSO"], group: "admin" }, // the TSO sets the Sales Plan of own zones (the portal roles reach it through master data)
  { id: "admin-mdm", labelKey: "menu.admin.mdm", href: "/admin/mdm", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  { id: "admin-discounts", labelKey: "menu.admin.discounts", href: "/admin/discounts", roles: ["ADMIN", "SUPERADMIN"], group: "admin" }, // portal-discount-web: listed for SUPERADMIN and an ADMIN with a `discounts` grant (module filter in menuFor)
  { id: "admin-campaigns", labelKey: "menu.admin.campaigns", href: "/admin/campaigns", roles: ["ADMIN", "SUPERADMIN"], group: "admin" }, // promo-portal: SUPERADMIN and an ADMIN with a `discounts` grant (module filter in menuFor)
  { id: "admin-audiences", labelKey: "menu.admin.audiences", href: "/admin/audiences", roles: ["ADMIN", "SUPERADMIN"], group: "admin" }, // audience-rules: SUPERADMIN and an ADMIN with a `discounts` grant (module filter in menuFor)
  { id: "admin-loyalty", labelKey: "menu.admin.loyalty", href: "/admin/loyalty", roles: ["ADMIN", "SUPERADMIN"], group: "admin" }, // portal-loyalty-web: SUPERADMIN and an ADMIN with a `loyalty` grant (module filter in menuFor)
  // web-admin-2 (D-WEBADMIN-06, owner ruling 3 of 2026-12-04): the configuration portals are direct entries, so a portal owner whose preset
  // does not carry `masterdata` still reaches its own portal. Each is listed for SUPERADMIN and for an ADMIN holding the page's module
  // (module filter in menuFor): users and role presets `users`, the target pages `targets`, the KPI registry `kpi`, prices `prices`.
  { id: "admin-users", labelKey: "menu.admin.users", href: "/admin/users", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  { id: "admin-role-presets", labelKey: "menu.admin.role_presets", href: "/admin/role-presets", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  { id: "admin-route-targets", labelKey: "menu.admin.route_targets", href: "/admin/route-targets", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  // portal-familiarity (D-PORTAL-FAM-04): the target work under the vendor names. Set Target for who submits, the report for every reader, the approve list for the
  // TSO (to follow his set) and the approvers, the revise list for the head-office levels (the vendor TSO menu does not have it).
  { id: "target-set", labelKey: "pf.menu.set_target", href: "/admin/territory-targets/set", roles: TERRITORY_TARGET_SUBMIT_ROLES, group: "admin" },
  { id: "admin-territory-targets", labelKey: "menu.admin.territory_targets", href: "/admin/territory-targets", roles: TERRITORY_TARGET_ROLES, group: "admin" },
  { id: "target-approve", labelKey: "pf.menu.target_approve", href: "/admin/territory-targets/approve", roles: TARGET_APPROVE_ROLES, group: "admin" },
  { id: "target-revise", labelKey: "pf.menu.target_revise", href: "/admin/territory-targets/revise", roles: TARGET_REVISE_ROLES, group: "admin" },
  { id: "admin-level-targets", labelKey: "menu.admin.level_targets", href: "/admin/level-targets", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  { id: "admin-kpi-targets", labelKey: "menu.admin.kpi_targets", href: "/admin/kpi-targets", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  { id: "admin-kpi-registry", labelKey: "menu.admin.kpi_registry", href: "/admin/kpi-registry", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  // lane reports-parity-2 for lane kpi-payout (docs/requests/menu-kpi-payout.md): the SR KPI plan (module `kpi`) and the KPI Report (module `reports`, as modules.ts maps the page)
  { id: "admin-kpi-plans", labelKey: "menu.admin.kpi_plans", href: "/admin/kpi-plans", roles: KPI_PLAN_ROLES, group: "admin" },
  { id: "admin-kpi-payout", labelKey: "menu.admin.kpi_payout", href: "/admin/kpi-payout", roles: KPI_PAYOUT_ROLES, group: "admin" },
  { id: "admin-prices", labelKey: "menu.admin.prices", href: "/admin/prices", roles: ["ADMIN", "SUPERADMIN"], group: "admin" },
  { id: "admin-approvals", labelKey: "menu.admin.approvals", href: "/admin/approvals", roles: APPROVAL_PAGE_ROLES, group: "admin" }, // approval-core: approver levels, NATIONAL (read) and the portal admins; an ADMIN needs the `approvals` grant (module filter in menuFor)
  { id: "admin-audit", labelKey: "menu.admin.audit", href: "/admin/audit", roles: AUDIT_READ_ROLES, group: "admin" },
  // tso-manual W1: the support console (TK-16). Shown only with Me.support_desk: its module `support` is withheld from the menu
  // grants without the desk permission (lib/admin/modules.ts grantsOf, D-TSO-MAN-22), and an ADMIN also needs the module grant.
  { id: "admin-tickets", labelKey: "tickets.menu", href: "/admin/tickets", roles: ADMIN_PORTAL_ROLES, group: "admin" },
];
