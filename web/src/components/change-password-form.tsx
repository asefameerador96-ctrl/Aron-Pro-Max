"use client";
import { useState, type FormEvent } from "react";
import { checkPasswords, isValid, type PasswordCheck } from "@/lib/auth/password-policy";
import type { Problem } from "@/contract/types";
import { tv } from "@/lib/i18n/messages-reports-vendor";
import { useI18n } from "./i18n-provider";

type Field = "old" | "next" | "confirm";

/** Old, New and Confirm fields (also the forced change at login: `endpoint` and `onResponse` then continue the login) with the policy enforced before the request and authored errors per field (F-WEB-033). */
export function ChangePasswordForm({ endpoint = "/api/bff/password", onResponse, page = false }: { /** The Credentials page: the current portal's centred fields with a show button. */ page?: boolean; endpoint?: string; onResponse?: (body: Record<string, unknown>) => void } = {}) {
  const { t, problem, locale } = useI18n();
  const [shown, setShown] = useState<Partial<Record<Field, boolean>>>({});
  const [errors, setErrors] = useState<PasswordCheck>({});
  const [serverError, setServerError] = useState<string | null>(null);
  const [done, setDone] = useState(false);
  const [busy, setBusy] = useState(false);

  async function onSubmit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = e.currentTarget;
    const f = new FormData(form);
    const oldPw = String(f.get("old") ?? "");
    const newPw = String(f.get("next") ?? "");
    const check = checkPasswords(oldPw, newPw, String(f.get("confirm") ?? ""));
    setErrors(check);
    setServerError(null);
    if (!isValid(check)) return;
    setBusy(true);
    try {
      const res = await fetch(endpoint, { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ current_password: oldPw, new_password: newPw }) });
      if (res.ok) {
        form.reset();
        if (onResponse) onResponse((await res.json().catch(() => ({}))) as Record<string, unknown>);
        else setDone(true);
        return;
      }
      const p = (await res.json().catch(() => ({}))) as Partial<Problem>;
      const pointer = p.errors?.find((x) => x.pointer === "/current_password");
      if (pointer) setErrors({ old: "wrong_current" });
      else setServerError(problem(p.code));
    } catch {
      setServerError(t("error.network"));
    } finally {
      setBusy(false);
    }
  }

  const pageField = (name: Field, label: "rv.pw.old" | "rv.pw.new" | "rv.pw.confirm", auto: string) => (
    <div>
      <label htmlFor={`pw-${name}`} className="block text-[14px] font-bold text-(--vp-text)">{tv(locale, label)} <span aria-hidden="true" className="text-[#ff0000]">*</span></label>
      <div className="vp-pw">
        <input id={`pw-${name}`} name={name} type={shown[name] ? "text" : "password"} required autoComplete={auto} maxLength={128} placeholder={tv(locale, label)} aria-invalid={errors[name] ? true : undefined} aria-describedby={errors[name] ? `err-${name}` : undefined} data-testid={`pw-${name}`} />
        <button type="button" aria-label={`${tv(locale, "rv.pw.show")}: ${tv(locale, label)}`} aria-pressed={Boolean(shown[name])} onClick={() => setShown({ ...shown, [name]: !shown[name] })} data-testid={`pw-show-${name}`}>
          <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden="true">
            <path d="M2 12s4-7 10-7 10 7 10 7-4 7-10 7S2 12 2 12Z" /><circle cx="12" cy="12" r="3" />{shown[name] ? null : <path d="M4 20 20 4" />}
          </svg>
        </button>
      </div>
      {errors[name] ? <span id={`err-${name}`} role="alert" className="mt-1 block text-sm text-red-800" data-testid={`pw-error-${name}`}>{t(`credentials.error.${errors[name]}` as "credentials.error.required")}</span> : null}
    </div>
  );
  const input = "mt-1 w-full rounded border border-slate-300 px-3 py-2";
  const field = (name: Field, label: "credentials.old" | "credentials.new" | "credentials.confirm", auto: string) => (
    <label className="block text-sm font-medium">
      {t(label)}
      <input name={name} type="password" autoComplete={auto} maxLength={128} aria-invalid={errors[name] ? true : undefined} aria-describedby={errors[name] ? `err-${name}` : undefined} className={input} data-testid={`pw-${name}`} />
      {errors[name] ? (
        <span id={`err-${name}`} role="alert" className="mt-1 block text-sm text-red-800" data-testid={`pw-error-${name}`}>
          {t(`credentials.error.${errors[name]}` as "credentials.error.required")}
        </span>
      ) : null}
    </label>
  );
  return (
    <form method="post" onSubmit={onSubmit} noValidate className={page ? "mx-auto w-full max-w-[360px] space-y-[22px]" : "max-w-md space-y-4"} data-testid="password-form">
      {page ? (
        <>
          {pageField("old", "rv.pw.old", "current-password")}
          {pageField("next", "rv.pw.new", "new-password")}
          {pageField("confirm", "rv.pw.confirm", "new-password")}
          <div className="flex justify-center pt-[46px]"><button type="submit" disabled={busy} className="vp-btn vp-btn-excel vp-pw-btn">{tv(locale, "rv.pw.title")}</button></div>
        </>
      ) : (
        <>
          {field("old", "credentials.old", "current-password")}
          {field("next", "credentials.new", "new-password")}
          {field("confirm", "credentials.confirm", "new-password")}
          <button type="submit" disabled={busy} className="rounded bg-brand-700 px-4 py-2 font-semibold text-white disabled:opacity-60">
            {t("credentials.submit")}
          </button>
        </>
      )}
      {serverError ? (
        <p role="alert" className="rounded bg-red-50 p-3 text-sm text-red-900" data-testid="pw-server-error">
          {serverError}
        </p>
      ) : null}
      {done ? (
        <p role="status" className="rounded bg-emerald-50 p-3 text-sm text-emerald-900" data-testid="pw-done">
          {t("credentials.done")}
        </p>
      ) : null}
    </form>
  );
}
