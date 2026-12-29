"use client";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Button } from "@/components/kit/button";
import type { MessageKey } from "@/lib/i18n";
import { Field, inputClass } from "./field";

export interface PickOption { value: string; label: string }
export interface Pair { level: string; id: number }

/** A list of (level, item) pairs with a level select, an item select and Add; the item keeps its number when the level's list does not hold it. */
export function PairPicker({ id, value, onChange, options, levels, levelKey, max, emptyText, levelLabel, itemLabel, error }: {
  id: string; value: readonly Pair[]; onChange: (v: Pair[]) => void; options: Record<string, readonly PickOption[]>; levels: readonly string[]; levelKey: (level: string) => string; max: number;
  emptyText: string; levelLabel: string; itemLabel: string; error?: string | null;
}) {
  const { t } = useI18n();
  const [level, setLevel] = useState(levels[0]!);
  const [item, setItem] = useState("");
  const word = (l: string) => t(levelKey(l) as MessageKey);
  const label = (p: Pair) => options[p.level]?.find((o) => o.value === String(p.id))?.label ?? `#${p.id}`;
  const add = () => {
    const n = Number(item);
    if (!n || value.length >= max || value.some((p) => p.level === level && p.id === n)) return;
    onChange([...value, { level, id: n }]);
    setItem("");
  };
  return (
    <div className="space-y-3" data-testid={id}>
      {error ? <p role="alert" className="text-xs font-medium text-red-700">{error}</p> : null}
      {value.length === 0 ? <p className="text-body text-secondary" data-testid={`${id}-none`}>{emptyText}</p> : (
        <ul className="space-y-1">
          {value.map((p) => (
            <li key={`${p.level}:${p.id}`} className="flex items-center justify-between gap-2 text-body text-primary [overflow-wrap:anywhere]">
              <span>{word(p.level)} · {label(p)}</span>
              <Button type="button" variant="text" onClick={() => onChange(value.filter((x) => x !== p))} aria-label={t("camp.form.remove", { name: label(p) })}>×</Button>
            </li>
          ))}
        </ul>
      )}
      <div className="grid items-end gap-3 md:grid-cols-3">
        {levels.length > 1 ? (
          <Field label={levelLabel} htmlFor={`${id}-level`}>
            <select id={`${id}-level`} value={level} onChange={(e) => { setLevel(e.target.value); setItem(""); }} className={inputClass}>{levels.map((l) => <option key={l} value={l}>{word(l)}</option>)}</select>
          </Field>
        ) : null}
        <Field label={itemLabel} htmlFor={`${id}-item`}>
          <select id={`${id}-item`} value={item} onChange={(e) => setItem(e.target.value)} className={inputClass}>
            <option value="">{t("disc.form.pick")}</option>
            {(options[level] ?? []).map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
          </select>
        </Field>
        <Button type="button" variant="secondary" onClick={add} testId={`${id}-add`}>{t("camp.form.add")}</Button>
      </div>
    </div>
  );
}
