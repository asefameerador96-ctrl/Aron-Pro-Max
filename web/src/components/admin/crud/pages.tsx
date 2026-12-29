// Server-rendered pages of the CRUD generator. The routes under src/app/admin/[entity] are one-line wrappers.
import Link from "next/link";
import { notFound, redirect } from "next/navigation";
import type { ReactNode } from "react";
import { canSee, canWriteModule, loadGrants, moduleOfApiPath } from "@/lib/admin/modules";
import { Forbidden } from "@/components/forbidden";
import { StatusChip } from "@/components/kit/chip";
import { currentPath, requireSession } from "@/lib/auth/require";
import { getLocale } from "@/lib/auth/service";
import { formatBusinessDate, formatDateTime, formatNumber, problemMessage, t, type Locale } from "@/lib/i18n";
import type { Problem } from "@/contract/types";
import { WEB_MFA_RESIGNIN } from "@/lib/api/client";
import { AuditHistory } from "../audit-history";
import { DataTable, type Column } from "../kit/data-table";
import { FilterBar, type FilterControl } from "../kit/filter-bar";
import { EntityForm, type FormFieldDef } from "./entity-form";
import { canRead, canWrite, entityCanEdit, isWritable, type ActionMeta, type AnyEntity, type AnyField } from "./meta";
import { getRow, history, listRows, loadMediaRefs, loadRefLabel, loadRefOptionsChecked, sanitizeFilters, type RefOption } from "./server"; // tso-manual W1: loadMediaRefs

type SearchParams = Record<string, string | string[] | undefined>;
const one = (v: string | string[] | undefined, max = 80): string | undefined => (Array.isArray(v) ? v[0] : v)?.slice(0, max) || undefined;
const CURSOR_MAX = 512; // PageCursor maxLength in the contract

/** 401 from the API: rotate the cookies once through the refresh route; a second 401 means sign in again. */
export async function onApiFailure(status: number, problem: Problem, locale: Locale): Promise<ReactNode> {
  if (status === 401) {
    const path = await currentPath();
    if (problem.code === (WEB_MFA_RESIGNIN as Problem["code"])) redirect(`/login?next=${encodeURIComponent(path)}`); // a password-only session of a role that needs the authenticator step: no refresh, sign in again
    redirect(path.includes("r=1") ? `/login?next=${encodeURIComponent(path)}` : `/api/bff/session/refresh?next=${encodeURIComponent(path + (path.includes("?") ? "&" : "?") + "r=1")}`);
  }
  if (status === 403) return <Forbidden locale={locale} />;
  if (status === 404) notFound();
  return (
    <p role="alert" data-testid="api-error" className="rounded border border-red-200 bg-red-50 p-3 text-red-800">
      {problemMessage(locale, problem.code)}
    </p>
  );
}

function optionLabel(locale: Locale, f: { options?: readonly string[]; optionKeys?: AnyField["optionKeys"] }, value: string): string {
  const key = f.optionKeys?.[value];
  return key ? t(locale, key) : value;
}

type RefOptions = Record<string, RefOption[]>;

interface RefLoad {
  refs: RefOptions;
  /** A referenced list could not be loaded: the form would otherwise show an empty required select with no explanation. */
  failed: boolean;
}

/**
 * Options of the `ref` fields and filters an entity page needs. One call per distinct referenced table (a table used by a
 * column and a filter is fetched once); `scope: "list"` loads only what the list shows (column fields and filters),
 * "form" loads the fields of the form.
 */
async function loadAllRefs(meta: AnyEntity, token: string, scope: "list" | "create" | "update" | { fields: readonly AnyField[] }, current?: Record<string, unknown>, zoneId?: string, shownRows: readonly Record<string, unknown>[] = []): Promise<RefLoad> {
  const wanted: { slot: string; ref: NonNullable<AnyField["ref"]> }[] = [];
  const fields: readonly AnyField[] =
    typeof scope === "object" ? scope.fields
    : scope === "list" ? meta.fields.filter((f) => f.column && f.refLabels !== false)
    : meta.fields.filter((f) => isWritable(f, scope));
  for (const f of fields) if (f.kind === "ref" && f.ref) wanted.push({ slot: f.name, ref: f.ref });
  if (scope === "list") for (const f of meta.filters) if (f.kind === "ref" && f.ref) wanted.push({ slot: `filter:${f.param}`, ref: f.ref });
  const byTable = new Map<string, Promise<{ options: RefOption[]; failed: boolean }>>();
  // A picker (create or edit form) hides retired code-list items (Silver) but keeps the one the record holds now; a list keeps them all, so the label of
  // an outlet that still has a retired tier stays readable.
  const picker = scope === "create" || scope === "update";
  const keepOf = (slot: string) => (current && current[slot] !== null && current[slot] !== undefined ? [String(current[slot])] : []);
  const tableKey = (r: NonNullable<AnyField["ref"]>, slot: string) => JSON.stringify([r.path, r.params, r.value, r.label, r.codeList, picker ? keepOf(slot) : null]);
  const zone = zoneId ?? (current?.zone_id === undefined || current.zone_id === null ? undefined : String(current.zone_id));
  // A list without a chosen zone labels the rows it shows (one read each) and offers no options for a `byZone` filter: the whole table is never loaded for a page of 25.
  const labelsOnly = async (w: { slot: string; ref: NonNullable<AnyField["ref"]> }) => {
    const ids = [...new Set(shownRows.map((r) => r[w.slot]).filter((v) => v !== null && v !== undefined).map(String))];
    const got = await Promise.all(ids.map(async (id) => ({ value: id, label: (await loadRefLabel(w.ref, id, token)) ?? id })));
    return { options: got, failed: false };
  };
  const load = (w: { slot: string; ref: NonNullable<AnyField["ref"]> }) =>
    scope === "list" && w.ref.byZone && !zone ? labelsOnly(w) : loadRefOptionsChecked(w.ref, token, picker ? { hideRetired: true, keep: keepOf(w.slot) } : undefined, zone);
  const keyOf = (w: { slot: string; ref: NonNullable<AnyField["ref"]> }) => tableKey(w.ref, w.slot) + (scope === "list" && w.ref.byZone && !zone ? w.slot : "");
  for (const w of wanted) if (!byTable.has(keyOf(w))) byTable.set(keyOf(w), load(w));
  const refs: RefOptions = {};
  let failed = false;
  for (const w of wanted) {
    const r = await byTable.get(keyOf(w))!;
    refs[w.slot] = r.options;
    failed ||= r.failed;
  }
  return { refs, failed };
}

function pathValue(row: Record<string, unknown>, path: string): unknown {
  return path.split(".").reduce<unknown>((o, k) => (o && typeof o === "object" ? (o as Record<string, unknown>)[k] : undefined), row);
}

function shown(locale: Locale, v: unknown): ReactNode {
  if (v === null || v === undefined || v === "") return null;
  if (typeof v === "boolean") return t(locale, v ? "common.yes" : "common.no");
  if (Array.isArray(v)) return v.length === 0 ? null : v.map(String).join(", ");
  if (typeof v === "number") return formatNumber(locale, v, { useGrouping: false, maximumFractionDigits: 7 });
  return String(v);
}

/** Read-only facts of the loaded row: members the form cannot edit and the proposal a decision is about. */
function Details({ items }: { items: { label: string; value: ReactNode }[] }) {
  if (items.length === 0) return null;
  return (
    <dl className="grid grid-cols-2 gap-2 rounded-lg border border-slate-200 bg-white p-4 text-sm md:grid-cols-3" data-testid="row-details">
      {items.map((i) => (
        <div key={i.label}>
          <dt className="text-slate-500">{i.label}</dt>
          <dd>{i.value}</dd>
        </div>
      ))}
    </dl>
  );
}

function RefFailure({ locale }: { locale: Locale }) {
  return (
    <p role="alert" data-testid="ref-error" className="rounded border border-red-200 bg-red-50 p-3 text-red-800">
      {t(locale, "error.ref_load")}
    </p>
  );
}

function cell(locale: Locale, f: AnyField, row: Record<string, unknown>, refs: RefOptions = {}): ReactNode {
  const v = row[f.name];
  if (v === null || v === undefined || v === "") return <span className="text-slate-400">—</span>;
  if (f.media) {
    // tso-manual W1 (FB-12): a picture by its read URL (loadMediaRefs); a dash when the URL could not be read
    const url = refs[f.name]?.find((o) => o.value === String(v))?.label;
    // eslint-disable-next-line @next/next/no-img-element -- a compressed field photo from the storage origin (short-lived SAS URL); next/image would proxy it
    return url ? <img src={url} alt={t(locale, f.labelKey)} width={48} height={48} loading="lazy" data-testid="media-thumb" className="h-12 w-12 rounded border border-slate-200 object-cover" /> : <span className="text-slate-400">—</span>;
  }
  if (f.kind === "tags") {
    const codes = Array.isArray(v) ? v.map(String) : [];
    if (codes.length === 0) return <span className="text-slate-400">—</span>;
    return (
      <span className="flex flex-wrap gap-1" data-testid="row-tags">
        {codes.map((c) => (
          <StatusChip key={c} tone={c === "provisional_base" ? "warning" : "accent"} icon={null} data-flag={c}>
            {optionLabel(locale, f, c)}
          </StatusChip>
        ))}
      </span>
    );
  }
  if (f.kind === "date") return formatBusinessDate(locale, String(v));
  if (f.kind === "mask") return f.maskBits?.filter((_, bit) => (Number(v) & (1 << bit)) !== 0).map((k) => t(locale, k)).join(" ") ?? String(v);
  if (f.kind === "bool") return t(locale, v ? "common.yes" : "common.no");
  if (f.kind === "ref") return refs[f.name]?.find((o) => o.value === String(v))?.label ?? (f.ref?.value === "code" ? String(v) : formatNumber(locale, Number(v), { useGrouping: false })); // tso-manual W1: a code ref the list does not label shows its code, not NaN
  if (f.kind === "int") return formatNumber(locale, Number(v), { useGrouping: false });
  if (f.kind === "timestamp") return formatDateTime(locale, String(v));
  if (f.kind === "enum") return optionLabel(locale, f, String(v));
  return String(v);
}

/** Options an actor may not choose (docs/24 s8.5 restricted values) are not offered at all. */
function hidden(meta: AnyEntity | undefined, role: string | undefined, field: string, value: string): boolean {
  return (meta?.restrictedValues ?? []).some((r) => r.field === field && r.values.includes(value) && !(r.unlessRoles as readonly string[]).includes(role ?? ""));
}

function toFormField(locale: Locale, f: AnyField, refs: RefOptions = {}, meta?: AnyEntity, role?: string, row?: Record<string, unknown>): FormFieldDef {
  const kind: FormFieldDef["kind"] = f.kind === "timestamp" || f.kind === "tags" ? "text" : f.kind === "ref" || f.kind === "bool" ? "enum" : f.kind;
  const maskBits = f.kind === "mask" ? f.maskBits?.map((k) => t(locale, k)) : undefined;
  const options =
    f.kind === "ref" ? refs[f.name]
    : f.kind === "bool" ? [{ value: "true", label: t(locale, "common.yes") }, { value: "false", label: t(locale, "common.no") }]
    : f.options?.filter((o) => !hidden(meta, role, f.name, o)).map((o) => ({ value: o, label: optionLabel(locale, f, o) }));
  return { name: f.name, label: t(locale, f.labelKey), section: f.section ? t(locale, f.section) : undefined, kind, required: Boolean(f.required), noDefault: f.noDefault, nullable: Boolean(f.nullable), maxLength: f.phone ? undefined : f.maxLength, options, maskBits, assetPurpose: f.kind === "asset" ? f.asset?.purpose : undefined, previewUrl: f.kind === "asset" && f.asset && typeof row?.[f.asset.previewKey] === "string" ? (row[f.asset.previewKey] as string) : undefined };
}

/** The chosen value of a filter stays chosen when its options are not loaded (a `byZone` filter opened from a link without the zone). */
const withChosen = (options: RefOption[] | undefined, v: string | undefined) => (v && !(options ?? []).some((o) => o.value === v) ? [{ value: v, label: v }, ...(options ?? [])] : options);

export async function EntityListPage({ meta, searchParams }: { meta: AnyEntity; searchParams: SearchParams }) {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  if (!canRead(meta, session.user.role)) return <Forbidden locale={locale} />;
  const grants = await loadGrants(session.at, session.user.role);
  const mod = moduleOfApiPath(meta.api.collection);
  if (!canSee(grants, mod)) return <Forbidden locale={locale} />;
  const writable = canWrite(meta, session.user.role) && canWriteModule(grants, mod); // an ADMIN with a read grant sees the table without actions

  const rawQuery: Record<string, string | undefined> = {};
  for (const f of meta.filters) rawQuery[f.param] = one(searchParams[f.param]);
  const query = sanitizeFilters(meta, rawQuery);
  const cursor = one(searchParams.cursor, CURSOR_MAX);
  const byZone = meta.fields.some((f) => f.column && f.ref?.byZone) || meta.filters.some((f) => f.ref?.byZone);
  const rows = listRows(meta, session.at, query, cursor);
  const [r, { refs, failed }] = await Promise.all([rows, byZone && !query.zone_id ? rows.then((x) => loadAllRefs(meta, session.at, "list", undefined, undefined, x.ok ? x.data.items : [])) : loadAllRefs(meta, session.at, "list", undefined, query.zone_id)]);
  if (!r.ok) return onApiFailure(r.status, r.problem, locale);
  Object.assign(refs, await loadMediaRefs(meta.fields.filter((f) => f.column), session.at, r.data.items)); // tso-manual W1 (FB-12)

  const columns: Column<Record<string, unknown>>[] = meta.fields
    .filter((f) => f.column)
    .map((f) => ({ key: f.name, header: t(locale, f.labelKey), render: (row) => cell(locale, f, row, refs), align: f.kind === "int" ? "right" : "left" }));
  const hint = cursor ? `&c=${encodeURIComponent(cursor)}` : "";
  const editable = entityCanEdit(meta);
  const rowActions = (meta.actions ?? []).filter((a) => (a.writeRoles ?? meta.writeRoles).includes(session.user.role));
  const rowLinks = (meta.links ?? []).filter((l) => (l.roles ?? meta.writeRoles).includes(session.user.role));
  if (editable || rowActions.length > 0 || rowLinks.length > 0) {
    columns.push({
      key: "_actions",
      header: t(locale, "common.actions"),
      render: (row) => {
        const id = encodeURIComponent(String(row[meta.idField]));
        return (
          <span className="flex flex-wrap gap-3">
            {writable && editable ? (
              <Link className="text-brand-700 underline" href={`/admin/${meta.slug}/${id}${hint ? `?${hint.slice(1)}` : ""}`}>
                {t(locale, "common.edit")}
              </Link>
            ) : null}
            {rowLinks.filter((l) => !l.when || l.when(row)).map((l) => (
              <Link key={l.key} className="text-brand-700 underline" data-testid={`link-${l.key}`} href={l.href(String(row[meta.idField]))}>
                {t(locale, l.labelKey)}
              </Link>
            ))}
            {rowActions
              .filter((a) => !a.when || a.when(row))
              .map((a) => (
                <Link key={a.key} className="text-brand-700 underline" data-testid={`action-${a.key}`} href={`/admin/${meta.slug}/${id}/${a.key}${hint ? `?${hint.slice(1)}` : ""}`}>
                  {t(locale, a.labelKey)}
                </Link>
              ))}
          </span>
        );
      },
    });
  }

  const controls: FilterControl[] = meta.filters.map((f) => ({
    param: f.param,
    label: t(locale, f.labelKey),
    kind: f.kind === "ref" ? "enum" : f.kind,
    value: query[f.param] ?? "",
    options: f.kind === "ref" ? withChosen(refs[`filter:${f.param}`], query[f.param]) : f.options?.map((o) => ({ value: o, label: optionLabel(locale, f, o) })),
  }));
  const keep = new URLSearchParams();
  for (const [k, v] of Object.entries(query)) if (v) keep.set(k, v);
  if (r.data.next_cursor) keep.set("cursor", r.data.next_cursor);
  const nextHref = r.data.next_cursor ? `/admin/${meta.slug}?${keep.toString()}` : null;

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-2xl font-bold">{t(locale, meta.labelKey)}</h1>
        {writable && meta.canCreate !== false ? (
          <Link href={`/admin/${meta.slug}/new`} data-testid="create-link" className="rounded bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700">
            {t(locale, "admin.new", { entity: t(locale, meta.singularKey) })}
          </Link>
        ) : !writable ? (
          <p className="text-sm text-slate-600">{t(locale, "admin.read_only")}</p>
        ) : null}
      </div>
      {failed ? <RefFailure locale={locale} /> : null}
      <FilterBar controls={controls} applyLabel={t(locale, "common.filter")} clearLabel={t(locale, "common.clear")} allLabel={t(locale, "common.all")} clearHref={`/admin/${meta.slug}`} />
      <DataTable columns={columns} rows={r.data.items} rowKey={(row) => String(row[meta.idField])} empty={t(locale, "common.empty")} caption={t(locale, meta.labelKey)} />
      {nextHref ? (
        <p>
          <Link href={nextHref} data-testid="next-page" className="text-brand-700 underline">
            {t(locale, "common.next")} →
          </Link>
        </p>
      ) : null}
    </div>
  );
}

export async function EntityCreatePage({ meta, searchParams = {} }: { meta: AnyEntity; searchParams?: SearchParams }) {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  if (!canWrite(meta, session.user.role) || meta.canCreate === false || !canWriteModule(await loadGrants(session.at, session.user.role), moduleOfApiPath(meta.api.collection))) return <Forbidden locale={locale} />;
  // A table with `byZone` references (outlets) is entered zone by zone: the zone is chosen first, and the form offers the clusters and routes of that zone.
  const zoneField = meta.fields.find((f) => f.name === "zone_id" && isWritable(f, "create"));
  const needsZone = zoneField?.ref !== undefined && meta.fields.some((f) => f.ref?.byZone && isWritable(f, "create"));
  const zoneRaw = one(searchParams.zone_id);
  const zone = needsZone && zoneRaw && /^[0-9]{1,15}$/.test(zoneRaw) ? zoneRaw : undefined;
  if (needsZone && !zone) {
    const z = await loadRefOptionsChecked(zoneField!.ref!, session.at);
    return (
      <div className="space-y-4">
        <h1 className="text-2xl font-bold">{t(locale, "admin.new", { entity: t(locale, meta.singularKey) })}</h1>
        {z.failed ? <RefFailure locale={locale} /> : null}
        <form method="get" className="max-w-md space-y-3 rounded-lg border border-slate-200 bg-white p-4" data-testid="choose-zone">
          <label className="block text-sm text-slate-700">
            <span className="mb-1 block">{t(locale, zoneField!.labelKey)}</span>
            <select name="zone_id" required defaultValue="" className="w-full rounded border border-slate-300 bg-white px-2 py-1.5 text-sm">
              <option value="">{t(locale, "common.none")}</option>
              {z.options.map((o) => (
                <option key={o.value} value={o.value}>
                  {o.label}
                </option>
              ))}
            </select>
          </label>
          <p className="text-sm text-slate-600">{t(locale, "admin.zone.pick_zone")}</p>
          <button type="submit" className="rounded bg-brand-600 px-4 py-2 text-sm font-semibold text-white hover:bg-brand-700">
            {t(locale, "admin.zone.continue")}
          </button>
        </form>
      </div>
    );
  }
  const { refs, failed } = await loadAllRefs(meta, session.at, "create", undefined, zone);
  if (zone) refs.zone_id = (refs.zone_id ?? []).filter((o) => o.value === zone);
  const fields = meta.fields.filter((f) => isWritable(f, "create")).map((f) => toFormField(locale, f, refs, meta, session.user.role));
  const initial = Object.fromEntries(fields.map((f) => [f.name, f.kind === "enum" && f.required && !f.noDefault ? (f.options?.[0]?.value ?? "") : ""]));
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-bold">{t(locale, "admin.new", { entity: t(locale, meta.singularKey) })}</h1>
      {failed ? <RefFailure locale={locale} /> : null}
      {zone ? (
        <Link href={`/admin/${meta.slug}/new`} data-testid="change-zone" className="text-sm text-brand-700 underline">
          {t(locale, "admin.zone.change_zone")}
        </Link>
      ) : null}
      <EntityForm mode="create" slug={meta.slug} fields={fields} initial={initial} listHref={`/admin/${meta.slug}`} reasonStored={meta.reasonOnCreate !== null} preview={meta.preview ? { kind: meta.preview, base: {} } : undefined} />
    </div>
  );
}

export async function EntityEditPage({ meta, id, searchParams }: { meta: AnyEntity; id: string; searchParams: SearchParams }) {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  if (!canRead(meta, session.user.role)) return <Forbidden locale={locale} />;
  if (!entityCanEdit(meta)) notFound(); // an entity without an edit (assignments, holidays) has no edit URL
  if (!canWrite(meta, session.user.role) || !canWriteModule(await loadGrants(session.at, session.user.role), moduleOfApiPath(meta.api.collection))) return <Forbidden locale={locale} />;
  const row = await getRow(meta, session.at, id, one(searchParams.c, CURSOR_MAX));
  if (!row.ok) return onApiFailure(row.status, row.problem, locale);
  if (!row.data) notFound();
  const [hist, { refs, failed }] = await Promise.all([history(meta, session.at, id), loadAllRefs(meta, session.at, "update", row.data as Record<string, unknown>)]);

  const fields = meta.fields.filter((f) => isWritable(f, "update")).map((f) => toFormField(locale, f, refs, meta, session.user.role, row.data as Record<string, unknown>));
  const initial = Object.fromEntries(fields.map((f) => [f.name, row.data?.[f.name] === null || row.data?.[f.name] === undefined ? "" : String(row.data[f.name])]));
  const version = Number(row.data.version);
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-bold">{t(locale, "admin.edit", { entity: t(locale, meta.singularKey) })}</h1>
      {failed ? <RefFailure locale={locale} /> : null}
      <Details items={meta.fields.filter((f) => f.mode === "readonly" && !f.column).map((f) => ({ label: t(locale, f.labelKey), value: cell(locale, f, row.data as Record<string, unknown>, refs) }))} />
      <EntityForm mode="update" slug={meta.slug} id={id} version={version} fields={fields} initial={initial} listHref={`/admin/${meta.slug}`} reasonStored={meta.reasonOnUpdate !== null} preview={meta.preview ? { kind: meta.preview, base: Object.fromEntries(["category_code", "base_unit", "base_per_pack", "entry_unit_default"].map((k) => [k, String(row.data?.[k] ?? "")])) } : undefined} />
      <AuditHistory entries={hist.ok ? hist.data.items : []} failed={!hist.ok} locale={locale} />
    </div>
  );
}

function actionField(f: ActionMeta["fields"][number]): AnyField {
  return { ...f, mode: "rw" } as unknown as AnyField;
}

/** Page of a row action: the row's summary, the action's inputs and the mandatory reason. */
export async function EntityActionPage({ meta, id, actionKey, searchParams }: { meta: AnyEntity; id: string; actionKey: string; searchParams: SearchParams }) {
  const [session, locale] = await Promise.all([requireSession(), getLocale()]);
  const action = meta.actions?.find((a) => a.key === actionKey);
  if (!action) notFound();
  if (!(action.writeRoles ?? meta.writeRoles).includes(session.user.role)) return <Forbidden locale={locale} />;
  const row = await getRow(meta, session.at, id, one(searchParams.c, CURSOR_MAX));
  if (!row.ok) return onApiFailure(row.status, row.problem, locale);
  if (!row.data) notFound();
  if (action.when && !action.when(row.data)) notFound();
  const { refs } = await loadAllRefs(meta, session.at, { fields: action.fields.map(actionField) });
  const fields = action.fields.map((f) => toFormField(locale, actionField(f), refs));
  const initial = Object.fromEntries(fields.map((f) => [f.name, ""]));
  const summary = meta.fields.filter((f) => f.column).slice(0, 6);
  // Summary labels: one GET per referenced value (never the whole table).
  const summaryRefs: RefOptions = {};
  await Promise.all(summary.filter((f) => f.kind === "ref" && f.ref).map(async (f) => {
    const id = String((row.data as Record<string, unknown>)[f.name] ?? "");
    const label = await loadRefLabel(f.ref!, id, session.at);
    if (label) summaryRefs[f.name] = [{ value: id, label }];
  }));
  Object.assign(summaryRefs, await loadMediaRefs(summary, session.at, [row.data as Record<string, unknown>])); // tso-manual W1 (FB-12)
  return (
    <div className="space-y-4">
      <h1 className="text-2xl font-bold">{t(locale, action.labelKey)}</h1>
      <dl className="grid grid-cols-2 gap-2 rounded-lg border border-slate-200 bg-white p-4 text-sm md:grid-cols-3" data-testid="row-summary">
        {summary.map((f) => (
          <div key={f.name}>
            <dt className="text-slate-500">{t(locale, f.labelKey)}</dt>
            <dd>{cell(locale, f, row.data as Record<string, unknown>, summaryRefs)}</dd>
          </div>
        ))}
      </dl>
      <Details items={(meta.detailFields ?? []).flatMap((d) => { const v = shown(locale, pathValue(row.data as Record<string, unknown>, d.path)); return v === null ? [] : [{ label: t(locale, d.labelKey), value: v }]; })} />
      <EntityForm mode="action" slug={meta.slug} action={action.key} submitLabel={t(locale, action.labelKey)} id={id} version={action.ifMatch ? Number(row.data.version) : undefined} fields={fields} initial={initial} listHref={`/admin/${meta.slug}`} />
    </div>
  );
}
