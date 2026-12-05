import type { ReactNode } from "react";
import { Forbidden } from "@/components/forbidden";
import { loadMenuAccess } from "@/lib/menu/matrix";
import { Shell } from "@/components/shell";
import { guard } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";

export default async function DashboardsLayout({ children }: { children: ReactNode }) {
  const [{ allowed, session }, locale] = await Promise.all([guard(), getLocale()]);
  if (!allowed) return <Forbidden locale={locale} />;
  const { allowed: allowedMenus, grants, deviceManagement } = await loadMenuAccess(session.at, session.user.role);
  return (
    <Shell session={session} locale={locale} allowedMenus={allowedMenus} grants={grants} deviceManagement={deviceManagement}>
      {children}
    </Shell>
  );
}
