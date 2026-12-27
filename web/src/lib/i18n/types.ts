export const LOCALES = ["bn", "en"] as const;
export type Locale = (typeof LOCALES)[number];
export const DEFAULT_LOCALE: Locale = "en"; // the portal opens in English (owner ruling 2026-12-28, D-PORTAL-PARITY-19)
/** Holds the language the user picked, nothing else. The older `aron_locale` was filled at sign-in from the account and is no longer read. */
export const LOCALE_COOKIE = "aron_lang";
export function isLocale(v: unknown): v is Locale {
  return v === "bn" || v === "en";
}
