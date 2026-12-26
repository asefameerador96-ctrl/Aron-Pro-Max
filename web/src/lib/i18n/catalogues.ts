// The message catalogues where size does not matter: the server, server rendering and the tests hold both languages.
// A browser build takes catalogues.browser.ts instead (package.json "imports", condition `browser`).
import { bn } from "./messages-bn";
import { en, type MessageKey } from "./messages-en";
import type { Locale } from "./types";

export type Catalogue = Readonly<Record<MessageKey, string>>;
const all: Record<Locale, Catalogue> = { bn, en };

export const catalogueOf = (locale: Locale): Catalogue => all[locale];
/** Nothing to do here: both languages are already present. */
export function registerCatalogue(_locale: Locale, _messages: Catalogue): void {}
