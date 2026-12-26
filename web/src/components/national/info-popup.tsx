"use client";
// The round blue "i" at the foot of a sales card: opens a small white panel with one value and "Total Target" (portal re-capture N5). The
// numbers arrive as text from the page. A second press, a press outside or Escape closes it; Escape returns focus to the "i".
import { useEffect, useId, useRef, useState } from "react";

export interface InfoRow {
  label: string;
  value: string;
}

export function InfoPopup({ openLabel, title, rows, emptyText, testId }: { openLabel: string; title: string; rows: InfoRow[] | null; emptyText: string; testId: string }) {
  const [open, setOpen] = useState(false);
  const btn = useRef<HTMLButtonElement>(null);
  const box = useRef<HTMLDivElement>(null);
  const id = useId();
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      setOpen(false);
      btn.current?.focus();
    };
    const onDown = (e: MouseEvent) => {
      if (!box.current?.contains(e.target as Node) && !btn.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener("keydown", onKey);
    document.addEventListener("mousedown", onDown);
    return () => {
      document.removeEventListener("keydown", onKey);
      document.removeEventListener("mousedown", onDown);
    };
  }, [open]);
  return (
    <div className="no-print absolute bottom-2 end-3">
      <button ref={btn} type="button" aria-label={openLabel} aria-expanded={open} aria-controls={id} onClick={() => setOpen((o) => !o)} data-testid={testId} className="nat-i flex size-(--ctl-h) items-center justify-center rounded-full bg-accent text-on-accent hover:brightness-110 focus-visible:outline-(length:--focus-w) focus-visible:outline-offset-2 outline-focus">
        <svg viewBox="0 0 8 16" width={8} height={15} fill="currentColor" aria-hidden="true"><circle cx="4" cy="2.2" r="2" /><path d="M1 6h4.6v7.4H7V16H1v-2.6h1.4V8.6H1z" /></svg>
      </button>
      {open ? (
        <div ref={box} id={id} role="dialog" aria-label={title} data-testid={`${testId}-dialog`} className="nat-info absolute bottom-9 end-0 z-30">
          {rows ? (
            <dl>
              {rows.map((r) => (
                <div key={r.label} className="flex flex-col-reverse text-center">
                  <dt className="nat-green">{r.label}</dt>
                  <dd className="nat-orange-ink tabular-nums" data-testid={`${testId}-${r.label}`}>{r.value}</dd>
                </div>
              ))}
            </dl>
          ) : (
            <p className="text-caption text-secondary">{emptyText}</p>
          )}
        </div>
      ) : null}
    </div>
  );
}
