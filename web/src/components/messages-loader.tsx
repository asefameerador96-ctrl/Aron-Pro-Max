"use client";
import dynamic from "next/dynamic";
import type { ReactNode } from "react";
import type { Locale } from "@/lib/i18n";

// One chunk per language: the page preloads and runs the active one before anything under it hydrates (D-PORTAL-PARITY-08).
const MessagesBn = dynamic(() => import("./messages-provider-bn").then((m) => m.MessagesBn));
const MessagesEn = dynamic(() => import("./messages-provider-en").then((m) => m.MessagesEn));

export function MessagesLoader({ locale, children }: { locale: Locale; children: ReactNode }) {
  const Messages = locale === "bn" ? MessagesBn : MessagesEn;
  return <Messages>{children}</Messages>;
}
