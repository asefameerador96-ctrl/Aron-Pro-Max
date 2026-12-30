// The kinds of record a form can look up by code or name (components/admin/kit/id-picker.tsx and its BFF route).
export const PICK_KINDS = ["wing", "division", "territory", "zone", "route", "outlet", "user", "amo", "sku", "brand"] as const;
export type PickKind = (typeof PICK_KINDS)[number];

/** The picker of a scope level, or null when the level has no list to search (global, role, geo_class, device). */
export function pickKindOf(level: string | undefined): PickKind | null {
  return (PICK_KINDS as readonly string[]).includes(level ?? "") ? (level as PickKind) : null;
}
