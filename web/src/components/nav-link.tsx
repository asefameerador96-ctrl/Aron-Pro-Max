"use client";
import Link from "next/link";
import { usePathname } from "next/navigation";
import type { ReactNode } from "react";
import { NavIcon, type NavIconName } from "./nav-icons";

/** One nav item (web-glass s6, s7.1 recipe `.nv`): icon plus label; active = accent container, 1.5 px accent ring, aria-current.
 *  In the icon rail the label is hidden by CSS but stays in the accessible name and in the tooltip. */
/** True when `path` is the page of `href` or a page under it. */
export const navMatches = (href: string, path: string) => (href === "/" ? path === "/" : path === href || path.startsWith(`${href}/`));

/** `current` is set by a menu that knows all its entries (the one whose address fits the page best); without it the link judges alone. */
export function NavLink({ href, icon, label, children, onNavigate, current }: { href: string; icon?: NavIconName; label?: string; children?: ReactNode; onNavigate?: () => void; current?: boolean }) {
  const path = usePathname();
  const active = current ?? navMatches(href, path);
  const text = label ?? children;
  return (
    <Link href={href} aria-current={active ? "page" : undefined} title={label} className="nv rail-item focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus" onClick={onNavigate}>
      {icon ? <NavIcon name={icon} /> : null}
      <span className="rail-label min-w-0 flex-1 [overflow-wrap:anywhere]">{text}</span>
    </Link>
  );
}
