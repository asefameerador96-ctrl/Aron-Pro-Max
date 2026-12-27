"use client";
import { usePathname } from "next/navigation";
import type { NavSection } from "./sidebar";

/** The page title in the top bar (PARITY-SPEC s4): the page's own title, or the label of the menu entry that owns the current path, longest href first,
 *  so a drill-down or detail page shows its parent's name. `detail` names the pages that no menu entry owns. Nothing is shown when
 *  neither matches. */
export function TopBarTitle({ sections, detail = [] }: { sections: NavSection[]; detail?: readonly { href: string; title: string }[] }) {
  const path = usePathname();
  const own = detail.find((d) => path === d.href || path.startsWith(`${d.href}/`));
  const items = sections.flatMap((s) => s.items).sort((a, b) => b.href.length - a.href.length);
  const hit = items.find((i) => (i.href === "/" ? path === "/" || path.startsWith("/drill/") : path === i.href || path.startsWith(`${i.href}/`)));
  const title = own?.title ?? hit?.title ?? hit?.label;
  if (!title) return null;
  return (
    <p className="hidden min-w-0 truncate text-[18px] font-bold leading-6 text-(--vp-ink) md:block" data-testid="top-bar-title" title={title}>
      {title}
    </p>
  );
}
