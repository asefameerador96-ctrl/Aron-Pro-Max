"use client";
import type { ReactNode } from "react";
import { registerCatalogue } from "#i18n-catalogues";
import messages from "#messages/en";

registerCatalogue("en", messages);

/** Loads the messages of this language in the browser before anything under it renders (D-PORTAL-PARITY-08). */
export function MessagesEn({ children }: { children: ReactNode }) {
  return children;
}
