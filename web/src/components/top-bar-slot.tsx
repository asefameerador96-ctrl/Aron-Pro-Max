"use client";
// Puts a control of a page into the top bar beside the user (from 64rem up), so that the page itself keeps the current portal's places.
// On a smaller screen, and before the script runs there, the control stands in the page.
import { useSyncExternalStore, type ReactNode } from "react";
import { createPortal } from "react-dom";

export const TOP_BAR_SLOT = "top-bar-slot";
const WIDE = "(min-width: 64rem)";
const subscribe = (changed: () => void) => {
  const q = window.matchMedia(WIDE);
  q.addEventListener("change", changed);
  return () => q.removeEventListener("change", changed);
};

export function InTopBar({ children }: { children: ReactNode }) {
  const wide = useSyncExternalStore(subscribe, () => window.matchMedia(WIDE).matches, () => false);
  const slot = wide ? document.getElementById(TOP_BAR_SLOT) : null;
  if (slot) return createPortal(children, slot);
  return <div className="empty:hidden lg:hidden">{children}</div>;
}
