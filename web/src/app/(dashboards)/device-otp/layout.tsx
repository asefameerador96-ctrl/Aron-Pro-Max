// PARKED page (src/lib/menu/parked.ts): the normal not-found while the server switch `ARON_DEVICE_MGMT_ENABLED` is off; unchanged when it is on.
import type { ReactNode } from "react";
import { requireDeviceManagement } from "@/lib/menu/device-management";

export default async function ParkedLayout({ children }: { children: ReactNode }) {
  await requireDeviceManagement();
  return children;
}
