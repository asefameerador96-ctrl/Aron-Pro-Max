"use client";
// Glass sidebar (web-glass s5, s6): 264 px on lg and up, collapsible to a 72 px icon rail (remembered per browser, stamped as
// html[data-nav="rail"] before paint), the rail alone on md, and a drawer sheet below md. The role-driven menu is the only
// source of items; this file only lays it out.
import { usePathname } from "next/navigation";
import { useId, useRef, useState, useSyncExternalStore } from "react";
import { NAV_KEY } from "@/lib/ui/theme";
import { BrandMark } from "./brand-mark";
import { useI18n } from "./i18n-provider";
import { Icon } from "./kit/icons";
import { NavIcon, navIconFor, parentIconFor } from "./nav-icons";
import { IconButton } from "./kit/button";
import { LocaleSwitch } from "./locale-switch";
import { LogoutButton } from "./logout-button";
import { NavLink, navMatches } from "./nav-link";

export interface NavSection {
  id: string;
  /** null = a single entry shown as a plain link, not a collapsible parent. */
  label: string | null;
  /** `title`: the page title when it is not the menu name (the current portal often has two). */
  items: { id: string; href: string; label: string; title?: string }[];
}

function subscribeNav(cb: () => void): () => void {
  const mo = new MutationObserver(cb);
  mo.observe(document.documentElement, { attributes: true, attributeFilter: ["data-nav"] });
  return () => mo.disconnect();
}

/** The entry of the page on screen: the longest address that fits (so "/admin/territory-targets/set" marks Set Target, not also the report above it). */
export function currentHref(sections: readonly NavSection[], path: string): string | null {
  let best: string | null = null;
  for (const s of sections) for (const i of s.items) if (navMatches(i.href, path) && (best === null || i.href.length > best.length)) best = i.href;
  return best;
}

// Lane portal-familiarity (D-PORTAL-FAM-01): a parent is closed until the user opens it, as on the vendor portal; the parent of the page on
// screen starts open. Not a <details>: the icon rail hides the parent names and must show every entry, which CSS cannot do for a closed <details>.
function Group({ s, current, onNavigate }: { s: NavSection; current: string | null; onNavigate?: () => void }) {
  const [open, setOpen] = useState(s.items.some((i) => i.href === current));
  const id = useId();
  return (
    <div data-testid={`nav-group-${s.id}`}>
      <button type="button" aria-expanded={open} aria-controls={id} onClick={() => setOpen((o) => !o)} className="rail-group flex w-full cursor-pointer items-center text-start hover:bg-on-rail/8 focus-visible:outline-(length:--focus-w) focus-visible:-outline-offset-2 outline-focus">
        <NavIcon name={parentIconFor(s.id)} />
        <span className="min-w-0 flex-1">{s.label}</span>
        <Icon name="chevron-down" size={16} className={`transition-transform duration-fast ${open ? "rotate-180" : ""}`} />
      </button>
      <ul id={id} className="nav-items" data-open={open}>
        {s.items.map((i) => (
          <li key={i.id}>
            <NavLink href={i.href} icon={navIconFor(i.id)} label={i.label} onNavigate={onNavigate} current={i.href === current} />
          </li>
        ))}
      </ul>
    </div>
  );
}

function Groups({ sections, onNavigate }: { sections: NavSection[]; onNavigate?: () => void }) {
  const path = usePathname();
  const current = currentHref(sections, path);
  return (
    <>
      {sections.map((s) =>
        s.label === null ? (
          <div key={s.id}>
            <NavLink href={s.items[0]!.href} icon={navIconFor(s.items[0]!.id)} label={s.items[0]!.label} onNavigate={onNavigate} current={s.items[0]!.href === current} />
          </div>
        ) : (
          // Keyed by "holds the page on screen": after a navigation the new parent opens and the one left behind closes.
          <Group key={`${s.id}:${s.items.some((i) => i.href === current)}`} s={s} current={current} onNavigate={onNavigate} />
        ),
      )}
    </>
  );
}

export function Sidebar({ sections, appName, tagline }: { sections: NavSection[]; appName: string; tagline: string }) {
  const { t } = useI18n();
  // The rail state lives on <html data-nav> (stamped before paint); React only mirrors it, so there is no hydration mismatch.
  const rail = useSyncExternalStore(subscribeNav, () => document.documentElement.getAttribute("data-nav") === "rail", () => false);
  function toggle() {
    const next = !rail;
    const d = document.documentElement;
    if (next) d.setAttribute("data-nav", "rail");
    else d.removeAttribute("data-nav");
    try {
      localStorage.setItem(NAV_KEY, next ? "rail" : "full");
    } catch {
      /* preference only */
    }
  }
  return (
    <div className="shell-rail aron-rail fixed inset-y-0 start-0 z-[31] hidden flex-col md:flex" data-testid="sidebar">
      <div className="rail-head flex h-20 shrink-0 items-center justify-center" title={`${appName} · ${tagline}`}>
        <BrandMark size={86} plain className="-translate-x-1 translate-y-1" />
      </div>
      <button type="button" aria-label={t(rail ? "nav.expand" : "nav.collapse")} title={t(rail ? "nav.expand" : "nav.collapse")} aria-expanded={!rail} onClick={toggle} data-testid="nav-collapse" className="rail-toggle hidden focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus lg:flex">
        <Icon name={rail ? "chevron-right" : "chevron-left"} size={20} />
      </button>
      <nav aria-label={t("nav.sidebar")} className="min-h-0 flex-1 overflow-y-auto [scrollbar-width:thin]">
        <Groups sections={sections} />
      </nav>
      <div className="flex shrink-0 justify-center px-2 pb-8 pt-3">
        <LogoutButton variant="rail" />
      </div>
    </div>
  );
}

/** Below md: the hamburger in the top bar opens the same menu as a start-edge sheet (<dialog>, scrim, Esc closes, focus returns). */
export function NavDrawer({ sections, appName, who }: { sections: NavSection[]; appName: string; who: string }) {
  const { t } = useI18n();
  const ref = useRef<HTMLDialogElement>(null);
  const open = () => {
    ref.current?.showModal();
    document.documentElement.setAttribute("data-overlay", "");
  };
  const close = () => {
    ref.current?.close();
  };
  return (
    <>
      <IconButton icon="menu" label={t("nav.menu")} onClick={open} className="md:hidden" data-testid="nav-open" />
      <dialog ref={ref} onClose={() => document.documentElement.removeAttribute("data-overlay")} className="sheet-start aron-rail m-0 me-auto h-dvh max-h-dvh w-[min(320px,86vw)] max-w-none rounded-none rounded-e-sheet p-0 text-on-rail backdrop:bg-scrim" aria-label={t("nav.menu")} data-testid="nav-drawer">
        <div className="flex h-14 items-center justify-between gap-3 px-4">
          <div className="flex items-center gap-3">
            <BrandMark />
            <span className="text-heading text-on-rail">{appName}</span>
          </div>
          <IconButton icon="close" label={t("nav.close")} onClick={close} className="!text-on-rail hover:!bg-on-rail/15" />
        </div>
        <nav aria-label={t("nav.main")} className="h-[calc(100dvh-3.5rem-4.5rem)] overflow-y-auto px-3 py-2">
          <Groups sections={sections} onNavigate={close} />
        </nav>
        <div className="flex h-18 flex-wrap items-center justify-between gap-2 border-t border-on-rail/25 px-4">
          <span className="min-w-0 truncate text-caption text-on-rail/90" title={who}>
            {who}
          </span>
          <div className="sm:hidden">
            <LocaleSwitch />
          </div>
        </div>
      </dialog>
    </>
  );
}
