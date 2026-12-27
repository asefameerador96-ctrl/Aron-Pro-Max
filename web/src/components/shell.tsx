import type { ReactNode } from "react";
import type { SessionData } from "@/lib/auth/session";
import { t, type Locale } from "@/lib/i18n";
import type { ModuleGrants } from "@/lib/admin/modules";
import { menuFor } from "@/lib/menu/menu";
import { arrangeNav } from "@/lib/menu/nav-tree";
import { BrandMark } from "./brand-mark";
import { ConnectionChip } from "./connection-chip";
import { LocaleSwitch } from "./locale-switch";
import { LogoutButton } from "./logout-button";
import { ScopeBadge } from "./scope-badge";
import { SearchField } from "./search-field";
import { NavDrawer, Sidebar, type NavSection } from "./sidebar";
import { TOP_BAR_SLOT } from "@/components/top-bar-slot";
import { UserMenu } from "./theme-menu";
import { TopBarSentinel } from "./top-bar-sentinel";
import { TopBarTitle } from "./top-bar-title";
import { pageTitleKey } from "@/lib/reports/page-title";

/** The Aron shell (PARITY-SPEC s4, owner directive 2026-10-18): crimson-purple gradient sidebar with the red Logout at its foot, a solid white top bar
 *  (page title in blue, scope, connection, and the avatar and name that open the user menu: language, search, theme; lane portal-familiarity), white cards on a light grey page. Shared by the dashboards and the admin portal.
 *  The scope badge sits in the user menu: the bar holds the title and the avatar only (D-PORTAL-PARITY-01). */
export function Shell({ session, locale, children, allowedMenus = null, grants = null, deviceManagement = false }: { session: SessionData; locale: Locale; children: ReactNode; allowedMenus?: ReadonlySet<string> | null; grants?: ModuleGrants | null; /** Me.device_management: false (the default) leaves the parked enrolment and device pages out of the menu. */ deviceManagement?: boolean }) {
  const sections: NavSection[] = arrangeNav(menuFor(session.user.role, undefined, allowedMenus, grants, deviceManagement), session.user.role).map((n) => ({ id: n.id, label: n.labelKey ? t(locale, n.labelKey) : null, items: n.items.map((i) => { const key = pageTitleKey(i.href); return { id: i.id, href: i.href, label: t(locale, i.labelKey), ...(key ? { title: t(locale, key) } : {}) }; }) }));
  const appName = t(locale, "app.name");
  const who = `${session.user.full_name} · ${t(locale, `role.${session.user.role}`)}`;
  return (
    <div className="min-h-dvh text-primary">
      <a href="#content" className="sr-only z-50 rounded-chip bg-accent-container px-3 py-2 text-body-strong text-accent-on-container focus:not-sr-only focus:fixed focus:start-3 focus:top-3">
        {t(locale, "nav.skip")}
      </a>
      <Sidebar sections={sections} appName={appName} tagline={t(locale, "app.tagline")} />
      <div className="shell-main flex min-h-dvh flex-col">
        <header className="glass-bar sticky top-0 z-30 flex min-h-(--topbar-h) flex-wrap items-center gap-x-2 gap-y-1 border-b border-transparent px-3 py-1 data-[scrolled]:border-divider data-[scrolled]:shadow-card sm:gap-x-3 md:ps-[34px] md:pe-3" data-testid="top-bar">
          <NavDrawer sections={sections} appName={appName} who={who} />
          <span className="flex items-center gap-2 md:hidden">
            <BrandMark size={32} />
            <span className="text-heading text-primary">{appName}</span>
          </span>
          <TopBarTitle sections={sections} detail={[{ href: "/retailer/editretailer", title: t(locale, "natrep.edit.title") }, { href: "/overview", title: t(locale, "dashboard.title") }]} />
          <div className="ms-auto flex items-center gap-1 sm:gap-2">
            <div id={TOP_BAR_SLOT} className="vp-pii relative me-2 empty:hidden" />
            <ConnectionChip />
            <UserMenu name={session.user.full_name} who={who}>
              <ScopeBadge scope={session.scope} locale={locale} />
              <LocaleSwitch />
              <SearchField />
            </UserMenu>
            <div className="md:hidden">
              <LogoutButton />
            </div>
          </div>
        </header>
        <TopBarSentinel />
        <main id="content" tabIndex={-1} className="page-in w-full flex-1 px-4 pb-4 pt-1.5">
          {children}
        </main>
      </div>
    </div>
  );
}
