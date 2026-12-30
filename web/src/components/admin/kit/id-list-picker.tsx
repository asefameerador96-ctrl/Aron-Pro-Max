"use client";
// Several records chosen by code or name (IdPicker), kept as the comma-separated ids the forms already validate and send.
// Text that was typed but not picked stays in the value as "?text", so the form reports it instead of dropping it.
import { useEffect, useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { PickKind } from "@/lib/admin/pick";
import { IdPicker } from "./id-picker";

export const idsOf = (v: string): string[] => v.split(/[\s,]+/).filter((x) => /^[1-9][0-9]*$/.test(x));

/** The new value after the search box handed on `v`: a picked record joins the list once; typed text stays as "?text" behind it. */
export function nextIds(value: string, v: string, picked: boolean): string {
  const ids = idsOf(value);
  if (picked) return (ids.includes(v) ? ids : [...ids, v]).join(", ");
  return [...ids, ...(v ? [v] : [])].join(", ");
}

export function IdListPicker({ id, kind, value, onChange, className, invalid, testId }: { id: string; kind: PickKind; value: string; onChange: (v: string) => void; className: string; invalid?: boolean; testId?: string }) {
  const { t } = useI18n();
  const ids = idsOf(value);
  const [names, setNames] = useState<Record<string, string>>({});
  const [text, setText] = useState("");
  const unknown = ids.filter((x) => names[x] === undefined).slice(0, 40).join(",");
  useEffect(() => {
    if (unknown === "") return;
    const ctl = new AbortController();
    for (const x of unknown.split(","))
      fetch(`/api/bff/admin/pick?kind=${kind}&id=${x}`, { signal: ctl.signal, cache: "no-store" })
        .then(async (r) => (r.ok ? ((await r.json()) as { items: { label: string }[] }).items[0]?.label : undefined))
        .then((label) => setNames((s) => ({ ...s, [x]: label ?? `#${x}` })))
        .catch(() => undefined);
    return () => ctl.abort();
  }, [unknown, kind]);
  return (
    <div data-testid={testId} className="space-y-1">
      {ids.length ? (
        <ul className="flex flex-wrap gap-1">
          {ids.map((x) => (
            <li key={x} className="flex items-center gap-1 rounded border border-slate-300 bg-white px-2 py-0.5 text-sm">
              <span>{names[x] ?? `#${x}`}</span>
              <button type="button" className="underline" aria-label={`${t("def.remove")} ${names[x] ?? x}`} onClick={() => onChange(nextIds(ids.filter((y) => y !== x).join(","), text, false))}>×</button>
            </li>
          ))}
        </ul>
      ) : null}
      <IdPicker
        key={ids.length}
        id={id}
        kind={kind}
        value={text}
        invalid={invalid}
        className={className}
        onChange={(v, label) => {
          const picked = /^[1-9][0-9]*$/.test(v) && label !== undefined;
          if (picked) setNames((n) => ({ ...n, [v]: label }));
          setText(picked ? "" : v);
          onChange(nextIds(value, v, picked));
        }}
      />
    </div>
  );
}
