// Server side of the parked switch (see ./parked.ts): reads `device_management` from GET /v1/me, once per request.
import { cache } from "react";
import { notFound } from "next/navigation";
import { rawRequest } from "@/lib/api/raw";
import { requireSession } from "@/lib/auth/require";

/** True only when the API says the switch is on; an older API, an absent field or an unreachable API all read as parked. */
export const deviceManagementOn = cache(async (token: string): Promise<boolean> => {
  const r = await rawRequest<{ device_management?: boolean }>({ method: "GET", path: "/v1/me", token });
  return r.ok && r.data.device_management === true;
});

/** For the layout of a parked page: the normal not-found while the switch is off. */
export async function requireDeviceManagement(): Promise<void> {
  const session = await requireSession();
  if (!(await deviceManagementOn(session.at))) notFound();
}
