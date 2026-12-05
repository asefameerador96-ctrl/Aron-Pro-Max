"use client";
// An SR chosen by name (lane portal-familiarity, D-PORTAL-FAM-09): type two letters of the name or username, the server searches, pick a row.
// The value is the user id; it is never typed. When the caller may not read the user list the id box of before is shown, so the page still works.
import { useEffect, useState } from "react";

interface Hit {
  id: number;
  label: string;
}

const digits = (s: string) => s.replace(/[^0-9]/g, "");

export function SrPicker({ value, onChange, className, labels, testId }: { value: string; onChange: (id: string) => void; className: string; labels: { search: string; none: string; chosen: (id: string) => string; change: string; id: string }; testId: string }) {
  const [needle, setNeedle] = useState("");
  const [found, setFound] = useState<{ q: string; items: Hit[]; refused: boolean }>({ q: "", items: [], refused: false });
  const [name, setName] = useState<string | null>(null);
  const [editing, setEditing] = useState(value === "");
  const q = needle.trim();
  useEffect(() => {
    if (q.length < 2) return;
    const ctl = new AbortController();
    const timer = setTimeout(() => {
      fetch(`/api/bff/admin/sr-search?q=${encodeURIComponent(q)}`, { signal: ctl.signal, cache: "no-store" })
        .then(async (r) => (r.ok ? { items: ((await r.json()) as { items: Hit[] }).items, refused: false } : { items: [] as Hit[], refused: r.status === 403 }))
        .then((res) => setFound({ q, ...res }))
        .catch(() => undefined);
    }, 250);
    return () => {
      clearTimeout(timer);
      ctl.abort();
    };
  }, [q]);
  if (found.refused) return <input value={value} onChange={(e) => onChange(digits(e.target.value))} inputMode="numeric" className={className} aria-label={labels.id} data-testid={`${testId}-id`} />;
  if (!editing && value !== "")
    return (
      <span className="flex items-center gap-2" data-testid={`${testId}-chosen`}>
        <span>{name ?? labels.chosen(value)}</span>
        <button type="button" className="underline" onClick={() => setEditing(true)}>{labels.change}</button>
      </span>
    );
  const hits = found.q === q ? found.items : [];
  return (
    <span className="block">
      <input type="search" value={needle} onChange={(e) => setNeedle(e.target.value)} className={className} aria-label={labels.search} placeholder={labels.search} data-testid={`${testId}-search`} />
      {q.length >= 2 && found.q === q ? (
        <ul className="mt-1 max-h-40 overflow-auto rounded border border-slate-300 bg-white text-sm" data-testid={`${testId}-hits`}>
          {hits.length === 0 ? <li className="px-2 py-1 text-slate-600">{labels.none}</li> : null}
          {hits.map((h) => (
            <li key={h.id}>
              <button type="button" className="block w-full px-2 py-1 text-start hover:bg-slate-100" onClick={() => { onChange(String(h.id)); setName(h.label); setEditing(false); setNeedle(""); }}>
                {h.label}
              </button>
            </li>
          ))}
        </ul>
      ) : null}
    </span>
  );
}
