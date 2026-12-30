"use client";
// One record chosen by its code or name: type two characters, the server searches, pick a row (or press Enter on the only match).
// The value handed on is the record's id, which nobody has to know. Text that was typed but not picked is handed on as "?text",
// which no form accepts as an id, so a half-typed name is reported and never dropped or read as a number.
// A caller who may not read the list gets a plain id box, so the screen still works.
import { useEffect, useState, type KeyboardEvent } from "react";
import { useI18n } from "@/components/i18n-provider";
import type { PickKind } from "@/lib/admin/pick";

interface Hit {
  id: string;
  code: string;
  label: string;
}

interface Props {
  id: string;
  kind: PickKind;
  value: string;
  onChange?: (id: string, label?: string) => void;
  /** Set for a GET form: the id travels in a hidden input of this name. */
  name?: string;
  className: string;
  invalid?: boolean;
  disabled?: boolean;
  ariaLabel?: string;
}

const isId = (v: string) => /^[1-9][0-9]{0,14}$/.test(v);

async function ask(query: string, signal: AbortSignal): Promise<{ items: Hit[]; refused: boolean }> {
  const r = await fetch(`/api/bff/admin/pick?${query}`, { signal, cache: "no-store" });
  return r.ok ? { items: ((await r.json()) as { items: Hit[] }).items, refused: false } : { items: [], refused: r.status === 403 };
}

export function IdPicker({ id, kind, value: given, onChange, name, className, invalid, disabled, ariaLabel }: Props) {
  const { t } = useI18n();
  const [own, setOwn] = useState(given); // the value of a GET form, which has no parent state
  const value = onChange ? given : own;
  const [text, setText] = useState<string | null>(null); // null: show the label of the chosen record
  const [open, setOpen] = useState(false);
  const [at, setAt] = useState(-1);
  const [names, setNames] = useState<Record<string, string>>({});
  const [found, setFound] = useState<{ key: string; items: Hit[] }>({ key: "", items: [] });
  const [refused, setRefused] = useState(false);
  const q = (text ?? "").trim();
  const key = `${kind}:${q}`;
  const known = names[`${kind}:${value}`];

  const emit = (v: string, label?: string) => {
    setOwn(v);
    onChange?.(v, label);
  };
  useEffect(() => {
    if (q.length < 2) return;
    const ctl = new AbortController();
    const timer = setTimeout(() => {
      ask(`kind=${kind}&q=${encodeURIComponent(q)}`, ctl.signal)
        .then((r) => {
          setRefused(r.refused);
          setFound({ key: `${kind}:${q}`, items: r.items });
          setAt(-1);
        })
        .catch(() => undefined);
    }, 250);
    return () => {
      clearTimeout(timer);
      ctl.abort();
    };
  }, [q, kind]);
  useEffect(() => {
    if (!isId(value) || known !== undefined) return;
    const ctl = new AbortController();
    ask(`kind=${kind}&id=${value}`, ctl.signal)
      .then((r) => {
        setRefused(r.refused);
        const label = r.items[0]?.label;
        if (label) setNames((s) => ({ ...s, [`${kind}:${value}`]: label }));
      })
      .catch(() => undefined);
    return () => ctl.abort();
  }, [value, kind, known]);

  if (refused)
    return <input id={id} name={name} value={value.replace(/^\?/, "")} onChange={(e) => emit(e.target.value)} inputMode="numeric" disabled={disabled} aria-label={ariaLabel} aria-invalid={invalid ? true : undefined} className={className} placeholder={t("pick.id")} />;

  const ready = found.key === key;
  const hits = ready ? found.items : [];
  const choose = (h: Hit) => {
    setNames((s) => ({ ...s, [`${kind}:${h.id}`]: h.label }));
    emit(h.id, h.label);
    setText(null);
    setOpen(false);
  };
  const only = hits.length === 1 ? hits[0] : hits.find((h) => h.code.toLowerCase() === q.toLowerCase());
  const onKey = (e: KeyboardEvent) => {
    if (!open || q.length < 2) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") {
      e.preventDefault();
      const step = e.key === "ArrowDown" ? 1 : -1;
      setAt((i) => (hits.length === 0 ? -1 : i < 0 ? (step === 1 ? 0 : hits.length - 1) : (i + step + hits.length) % hits.length));
    } else if (e.key === "Enter") {
      e.preventDefault();
      const h = hits[at] ?? only;
      if (h) choose(h);
    } else if (e.key === "Escape") setOpen(false);
  };
  const shown = text ?? (value.startsWith("?") ? value.slice(1) : (known ?? (isId(value) ? `#${value}` : "")));
  return (
    <span className="relative block" data-testid={`pick-${id}`}>
      {name ? <input type="hidden" name={name} value={value} /> : null}
      <input
        id={id}
        type="text"
        role="combobox"
        aria-expanded={open && q.length >= 2}
        aria-controls={`${id}-list`}
        aria-autocomplete="list"
        aria-activedescendant={open && at >= 0 ? `${id}-o${at}` : undefined}
        aria-label={ariaLabel}
        aria-invalid={invalid ? true : undefined}
        autoComplete="off"
        disabled={disabled}
        placeholder={t("pick.search")}
        value={shown}
        onFocus={(e) => e.target.select()}
        onChange={(e) => {
          setText(e.target.value);
          emit(e.target.value.trim() === "" ? "" : `?${e.target.value.trim()}`);
          setOpen(true);
        }}
        onKeyDown={onKey}
        onBlur={() => {
          if (open && ready && only) choose(only);
          setOpen(false);
        }}
        className={className}
      />
      {open && q.length >= 2 ? (
        <ul id={`${id}-list`} role="listbox" aria-label={t("pick.search")} className="absolute z-20 mt-1 max-h-56 w-full min-w-56 overflow-auto rounded border border-slate-300 bg-white text-sm shadow-lg">
          {!ready ? <li className="px-3 py-1.5 text-slate-600">{t("pick.wait")}</li> : hits.length === 0 ? <li className="px-3 py-1.5 text-slate-600">{t("pick.none")}</li> : null}
          {hits.map((h, i) => (
            <li key={h.id} id={`${id}-o${i}`} role="option" aria-selected={i === at} className={`cursor-pointer px-3 py-1.5 ${i === at ? "bg-slate-200" : "hover:bg-slate-100"}`} onMouseDown={(e) => { e.preventDefault(); choose(h); }}>
              {h.label}
            </li>
          ))}
        </ul>
      ) : null}
    </span>
  );
}
