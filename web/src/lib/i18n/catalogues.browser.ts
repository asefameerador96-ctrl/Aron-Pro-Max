// The message catalogues in a browser: empty until the provider of the active language registers its own (messages-provider-*.tsx),
// so one language is downloaded, not two (D-PORTAL-PARITY-08).
import type { MessageKey } from "./messages-en";
import type { Locale } from "./types";

export type Catalogue = Readonly<Record<MessageKey, string>>;
const loaded: Partial<Record<Locale, Catalogue>> = {};
const NONE = {} as Catalogue;

/** The language asked for, or the one that is loaded while a language switch is under way. */
export const catalogueOf = (locale: Locale): Catalogue => loaded[locale] ?? loaded.bn ?? loaded.en ?? NONE;
export function registerCatalogue(locale: Locale, messages: Catalogue): void {
  loaded[locale] = messages;
}
