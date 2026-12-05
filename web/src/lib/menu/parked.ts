// PARKED: enrolment and device management (owner instruction 2026-12-05, D-OWNER-PARK-DEVICES-01, docs/parked-enrolment-device-management.md).
// The server holds ONE switch (`ARON_DEVICE_MGMT_ENABLED`, default off) and says its state in GET /v1/me as `device_management` (contract 1.70.0).
// While it is off the portal lists none of these pages in any menu, and a direct URL answers the normal not-found; the pages, their views, the
// menu rows and the role rules all stay in the code, so turning the switch on brings every one of them back with no deployment of the portal.
import type { MenuItem } from "./menu";

/** The parked page roots: the page itself and everything under it. */
export const PARKED_PAGES = ["/admin/enrolment", "/admin/devices", "/admin/device-otps", "/admin/mdm", "/device-otp"] as const;

export function isParkedPage(href: string): boolean {
  const path = href.split(/[?#]/)[0] ?? "";
  return PARKED_PAGES.some((p) => path === p || path.startsWith(`${p}/`));
}

/** The menu without the parked rows when the switch is off; the menu itself when it is on. */
export function withoutParked<T extends Pick<MenuItem, "href">>(menu: readonly T[], deviceManagement: boolean): readonly T[] {
  return deviceManagement ? menu : menu.filter((m) => !isParkedPage(m.href));
}
