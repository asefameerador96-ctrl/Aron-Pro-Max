"use client";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";

/** The closable info alert of the Outlet Count button ("Outlet Count: 660"). */
export function ClosableAlert({ children }: { children: React.ReactNode }) {
  const { t } = useI18n();
  const [shown, setShown] = useState(true);
  if (!shown) return null;
  return (
    <div role="alert" className="flex items-center justify-between rounded border border-sky-300 bg-sky-50 px-3 py-2 text-sm text-sky-900" data-testid="outlet-count-alert">
      <span>{children}</span>
      <button type="button" aria-label={t("natrep.alert_close")} onClick={() => setShown(false)} className="ml-4 text-lg leading-none">×</button>
    </div>
  );
}
