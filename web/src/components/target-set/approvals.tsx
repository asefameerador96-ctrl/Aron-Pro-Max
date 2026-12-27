"use client";
// Target > Target Approve List, the current portal's "Target Approval Panel" (lane portal-parity). One row per uploaded target: the details, the
// summary, the workbook, and what the caller's level may do. A DMO decides row by row; the Wing Manager and the National level tick rows and
// decide them together; the TSO deletes his target, asks for a revision, or deletes it after the revision was approved. The API says per
// row what is allowed (`can_decide`, `can_delete`, `can_revise`, `can_delete_target`) and judges every request again.
import { useRouter } from "next/navigation";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { Icon, type IconName } from "@/components/kit/icons";
import type { Problem, Role } from "@/contract/types";
import { brandSummary, typedFromSet, type Grid } from "@/lib/admin/target-grid";
import { statusCell, statusTone, type AllocationRow } from "@/lib/admin/territory-targets";
import { tp, type TpKey } from "@/lib/i18n/messages-targets-parity";
import { ErrorBox, Loading, SuccessNote, SureBox, TargetWindow } from "./dialogs";
import { TargetTable } from "./target-grid-table";
import { fetchGrid } from "./target-settings";

/** Sends one decision of an approval request; resolves to null when it was taken, else to the problem code. */
export async function decideRequest(requestId: number, version: number, decision: "approve" | "reject", note: string): Promise<string | null> {
  try {
    const res = await fetch("/api/bff/team-op", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      credentials: "same-origin",
      body: JSON.stringify({ op: "approval.decide", params: { request_id: String(requestId) }, body: { decision, decision_uuid: crypto.randomUUID() }, version, ...(note ? { reason: note } : {}) }),
    });
    return res.ok ? null : (((await res.json().catch(() => ({}))) as Partial<Problem>).code ?? "ERR_INTERNAL");
  } catch {
    return "ERR_SERVICE_UNAVAILABLE";
  }
}

/** `**word**` of a message in bold. */
const strong = (text: string) => text.split("**").map((part, i) => (i % 2 ? <strong key={i}>{part}</strong> : part));

type Ask = { kind: "decide"; decision: "approve" | "reject"; rows: AllocationRow[]; many: boolean } | { kind: "delete" | "revise"; row: AllocationRow };
type Look = { kind: "scope" | "summary"; row: AllocationRow; grid: Grid | null };
const NOTE_MIN = 10;

export function TargetApprovals({ rows, role, month }: { rows: AllocationRow[]; role: Role; month: string }) {
  const { locale, problem, number } = useI18n();
  const router = useRouter();
  const t = (key: TpKey, vars?: Record<string, string | number>) => tp(locale, key, vars);
  const [picked, setPicked] = useState<number[]>([]);
  const [ask, setAsk] = useState<Ask | null>(null);
  const [look, setLook] = useState<Look | null>(null);
  const [note, setNote] = useState("");
  const [noteShort, setNoteShort] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const many = role !== "TSO" && role !== "DMO";
  const open = rows.filter((r) => r.can_decide);
  const chosen = open.filter((r) => picked.includes(r.territory.id));

  function start(a: Ask) {
    setNote("");
    setNoteShort(false);
    setAsk(a);
  }
  async function show(kind: Look["kind"], row: AllocationRow) {
    setLook({ kind, row, grid: null });
    const r = await fetchGrid(row.territory.id, month);
    if ("grid" in r) return setLook((l) => (l?.row === row ? { kind, row, grid: r.grid } : l));
    setLook(null);
    setError(r.code === null ? t("tgt.network") : problem(r.code));
  }
  async function decide(a: Extract<Ask, { kind: "decide" }>) {
    const text = note.trim();
    if (text !== "" && Array.from(text).length < NOTE_MIN) return setNoteShort(true);
    setBusy(true);
    const failed: { name: string; code: string }[] = [];
    for (const r of a.rows) {
      const code = await decideRequest(r.approval_request_id!, r.approval_row_version!, a.decision, text || (a.decision === "reject" ? tp("en", "tgt.a.no_note") : ""));
      if (code) failed.push({ name: r.territory.name, code });
    }
    setBusy(false);
    setAsk(null);
    setPicked([]);
    if (failed.length === 0) setDone(t(a.decision === "approve" ? "tgt.a.approved_ok" : "tgt.a.rejected_ok"));
    else if (a.rows.length === 1) setError(problem(failed[0]!.code));
    else setError(t("tgt.a.some_failed", { done: number(a.rows.length - failed.length), failed: number(failed.length), names: failed.map((f) => `${f.name} (${problem(f.code)})`).join(", ") }));
    router.refresh();
  }
  async function act(a: Extract<Ask, { kind: "delete" | "revise" }>) {
    setBusy(true);
    let failure: string | null = null;
    try {
      const res = await fetch("/api/bff/territory-targets/action", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        credentials: "same-origin",
        body: JSON.stringify({ op: a.kind, set_id: a.row.set_id, ...(a.kind === "revise" ? { request_uuid: crypto.randomUUID() } : {}) }),
      });
      if (!res.ok) failure = problem(((await res.json().catch(() => ({}))) as Partial<Problem>).code);
    } catch {
      failure = t("tgt.network");
    }
    setBusy(false);
    setAsk(null);
    if (failure) setError(failure);
    else setDone(t(a.kind === "delete" ? "tgt.a.deleted_ok" : "tgt.a.revise_ok"));
    router.refresh();
  }

  const status = (r: AllocationRow, cell: string) => {
    const text = statusCell(r, cell);
    return <span data-tone={text === null ? "wait" : statusTone(cell)} className="vp-status">{text ?? t("tgt.a.pending")}</span>;
  };
  const icon = (name: IconName, tone: string, label: string, onClick: () => void, testId: string) => (
    <button type="button" className="vp-icon-btn" data-tone={tone} aria-label={label} title={label} onClick={onClick} data-testid={testId}><Icon name={name} size={16} /></button>
  );
  const title = ask?.kind === "decide" ? t(ask.many ? (ask.decision === "approve" ? "tgt.a.approve_many_title" : "tgt.a.reject_many_title") : ask.decision === "approve" ? "tgt.a.approve_title" : "tgt.a.reject_title") : "";

  return (
    <>
      {many ? (
        <div className="flex justify-end gap-3">
          <button type="button" className="vp-btn vp-btn-data vp-btn-short" disabled={chosen.length === 0} onClick={() => start({ kind: "decide", decision: "approve", rows: chosen, many: true })} data-testid="tappr-approve">{t("tgt.a.approve")}</button>
          <button type="button" className="vp-btn vp-btn-red vp-btn-short" disabled={chosen.length === 0} onClick={() => start({ kind: "decide", decision: "reject", rows: chosen, many: true })} data-testid="tappr-reject">{t("tgt.a.reject")}</button>
        </div>
      ) : null}
      <div className="overflow-x-auto">
        <table className="vp-table vp-table-mid w-full" data-testid="tappr-table">
          <caption className="sr-only">{t("tgt.a.details", { territory: month })}</caption>
          <thead>
            <tr>
              {many ? (
                <th scope="col">
                  <input type="checkbox" className="size-4" aria-label={t("tgt.a.select_all")} disabled={open.length === 0} checked={open.length > 0 && chosen.length === open.length} onChange={(e) => setPicked(e.target.checked ? open.map((r) => r.territory.id) : [])} data-testid="tappr-all" />
                </th>
              ) : null}
              {(["tgt.c.wing", "tgt.c.division", "tgt.c.territory", "tgt.a.reject_count", "tgt.a.dmo", "tgt.a.wm", "tgt.a.national", "tgt.a.action"] as const).map((k) => <th key={k} scope="col">{t(k)}</th>)}
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 ? <tr><td colSpan={many ? 9 : 8} data-testid="tappr-empty">{t("tgt.a.empty")}</td></tr> : null}
            {rows.map((r) => {
              const id = r.territory.id;
              const on = picked.includes(id) && r.can_decide;
              return (
                <tr key={id} data-selected={on || undefined} data-testid={`tappr-row-${id}`} data-request-id={r.approval_request_id ?? undefined}>
                  {many ? <td><input type="checkbox" className="size-4" aria-label={t("tgt.a.select", { territory: r.territory.name })} disabled={!r.can_decide} checked={on} onChange={(e) => setPicked((p) => (e.target.checked ? [...p, id] : p.filter((x) => x !== id)))} data-testid={`tappr-pick-${id}`} /></td> : null}
                  <td>{r.wing.name}</td>
                  <td>{r.division.name}</td>
                  <td>{r.territory.name}</td>
                  <td>{number(r.reject_count)}</td>
                  <td data-testid={`tappr-dmo-${id}`}>{status(r, r.dmo_status)}</td>
                  <td data-testid={`tappr-wm-${id}`}>{status(r, r.wm_status)}</td>
                  <td data-testid={`tappr-national-${id}`}>{status(r, r.national_status)}</td>
                  <td>
                    <span className="vp-row-actions">
                      {icon("eye", "green", t("tgt.a.details", { territory: r.territory.name }), () => void show("scope", r), `tappr-view-${id}`)}
                      {icon("error", "orange", t("tgt.a.summary", { territory: r.territory.name }), () => void show("summary", r), `tappr-summary-${id}`)}
                      <a href={`/api/bff/territory-targets/template?territory_id=${id}&month=${month}`} download className="vp-icon-btn" data-tone="plain" aria-label={t("tgt.a.download", { territory: r.territory.name })} title={t("tgt.a.download", { territory: r.territory.name })} data-testid={`tappr-download-${id}`}><Icon name="download" size={16} /></a>
                      {role === "DMO" && r.can_decide ? (
                        <>
                          {icon("check", "indigo", t("tgt.a.approve_one", { territory: r.territory.name }), () => start({ kind: "decide", decision: "approve", rows: [r], many: false }), `tappr-ok-${id}`)}
                          {icon("close", "red", t("tgt.a.reject_one", { territory: r.territory.name }), () => start({ kind: "decide", decision: "reject", rows: [r], many: false }), `tappr-no-${id}`)}
                        </>
                      ) : null}
                      {r.can_delete ? <button type="button" className="vp-chip-btn" data-tone="red" onClick={() => start({ kind: "delete", row: r })} data-testid={`tappr-delete-${id}`}>{t("tgt.a.delete_permission")}</button> : null}
                      {r.can_revise ? <button type="button" className="vp-chip-btn" data-tone="indigo" onClick={() => start({ kind: "revise", row: r })} data-testid={`tappr-revise-${id}`}>{t("tgt.a.revise_request")}</button> : null}
                      {r.can_delete_target ? <button type="button" className="vp-chip-btn" data-tone="red" onClick={() => start({ kind: "delete", row: r })} data-testid={`tappr-delete-target-${id}`}>{t("tgt.a.delete_target")}</button> : null}
                    </span>
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {look ? (
        <TargetWindow title={t(look.kind === "scope" ? "tgt.a.scope_title" : "tgt.a.summary_title")} size={look.kind === "scope" ? "wide" : "mid"} testId="target-look" onClose={() => setLook(null)}>
          {look.grid === null ? <Loading /> : look.kind === "scope" ? (
            <TargetTable grid={look.grid} typed={typedFromSet(look.grid)} view="short" fixed={["wing", "division", "territory", "house", "zone", "route"]} sticky={4} caption={t("tgt.a.scope_title")} />
          ) : (
            <Summary row={look.row} grid={look.grid} />
          )}
        </TargetWindow>
      ) : null}
      {ask?.kind === "decide" ? (
        <TargetWindow
          title={title}
          size="small"
          testId="target-decide"
          onClose={() => setAsk(null)}
          footer={
            <>
              <button type="button" className="vp-btn vp-btn-grey vp-btn-short" disabled={busy} onClick={() => setAsk(null)}>{t("tgt.a.cancel")}</button>
              <button type="button" className={`vp-btn ${ask.decision === "approve" ? "vp-btn-data" : "vp-btn-red"}`} disabled={busy} onClick={() => void decide(ask)} data-testid="target-decide-yes">{t(ask.decision === "approve" ? "tgt.a.confirm_approve" : "tgt.a.confirm_reject")}</button>
            </>
          }
        >
          <p>{strong(ask.many ? t(ask.decision === "approve" ? "tgt.a.approve_many_ask" : "tgt.a.reject_many_ask", { n: number(ask.rows.length) }) : t(ask.decision === "approve" ? "tgt.a.approve_ask" : "tgt.a.reject_ask", { name: ask.rows[0]!.target_name }))}</p>
          <label className="mt-4 block">
            <span className="mb-1 block font-semibold">{t("tgt.a.note")}</span>
            <textarea rows={3} maxLength={500} value={note} onChange={(e) => { setNote(e.target.value); setNoteShort(false); }} placeholder={t("tgt.a.note_hint")} aria-invalid={noteShort || undefined} className="vp-note-field" data-testid="target-note" />
          </label>
          {noteShort ? <p role="alert" className="text-danger-on-container" data-testid="target-note-short">{t("tgt.a.note_short")}</p> : null}
        </TargetWindow>
      ) : null}
      {ask && ask.kind !== "decide" ? <SureBox text={t(ask.kind === "delete" ? "tgt.a.delete_ask" : "tgt.a.revise_ask")} tone={ask.kind === "delete" ? "bad" : "good"} busy={busy} onYes={() => void act(ask)} onNo={() => setAsk(null)} /> : null}
      {error ? <ErrorBox text={error} onClose={() => setError(null)} /> : null}
      {done ? <SuccessNote text={done} onClose={() => setDone(null)} /> : null}
    </>
  );
}

function Summary({ row, grid }: { row: AllocationRow; grid: Grid }) {
  const { locale, number } = useI18n();
  const t = (key: TpKey, vars?: Record<string, string | number>) => tp(locale, key, vars);
  const lines = brandSummary(grid, typedFromSet(grid));
  const facts: [TpKey, string][] = [["tgt.a.name", row.target_name], ["tgt.c.wing", row.wing.name], ["tgt.c.division", row.division.name], ["tgt.c.territory", row.territory.name], ["tgt.a.target_month", new Intl.DateTimeFormat(locale === "bn" ? "bn-BD" : "en-GB", { month: "long", timeZone: "UTC" }).format(new Date(`${row.month}-01T00:00:00Z`))]];
  return (
    <div className="space-y-4" data-testid="target-summary">
      <dl className="vp-facts">{facts.map(([k, v]) => <div key={k}><dt>{t(k)}</dt><dd>{v}</dd></div>)}</dl>
      {row.reject_reason ? <p className="text-danger-on-container">{t("tgt.returned", { reason: row.reject_reason })}</p> : null}
      <h3 className="font-bold">{t("tgt.a.brandwise")}</h3>
      <table className="vp-table vp-table-mid w-full">
        <thead><tr><th scope="col">{t("tgt.a.brand")}</th><th scope="col">{t("tgt.c.last_sale")}</th><th scope="col">{t("tgt.c.target")}</th></tr></thead>
        <tbody>{lines.map((l) => <tr key={l.brand}><td>{l.brand}</td><td>{number(l.lastMonth)}</td><td>{number(l.target)}</td></tr>)}</tbody>
      </table>
    </div>
  );
}
