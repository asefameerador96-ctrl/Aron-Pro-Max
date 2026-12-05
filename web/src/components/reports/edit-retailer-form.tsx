"use client";
import Link from "next/link";
import { useState } from "react";
import { useI18n } from "@/components/i18n-provider";
import { callMasterOp } from "@/components/admin/master-op-client";
import { normalisePhone } from "@/lib/phone";

export interface RetailerFacts {
  id: number;
  code: string;
  name: string;
  owner: string;
  contact: string;
  nid: string;
  address: string;
  lat: string;
  lng: string;
  tin: string;
  tradeLicense: string;
  wing: string;
  division: string;
  territory: string;
  zone: string;
  routeCode: string;
  route: string;
}

const box = "w-full rounded border border-slate-300 bg-white px-2 py-1 text-sm disabled:bg-slate-100";

function Section({ title, children, testid }: { title: string; children: React.ReactNode; testid: string }) {
  return (
    <fieldset className="space-y-3 rounded-lg border border-slate-200 bg-white p-4 shadow-sm" data-testid={testid}>
      <legend className="px-1 text-base font-semibold">{title}</legend>
      {children}
    </fieldset>
  );
}

function Row({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <label className="block text-sm">
      <span className="mb-1 block text-xs text-slate-500">{label}</span>
      {children}
    </label>
  );
}

/**
 * The Edit Retailer form: four sections, "Update" and "Cancel". A change goes through the existing outlet-change service (`outlet-request.create`: an info
 * request for name, owner, contact and address, a location request for the coordinates), so the audit and approval rules are the service's. Fields that
 * service has no proposal for (NID, TIN, trade licence, the zone points and the route) are shown and read-only. Without the right the whole form is read-only.
 */
export function EditRetailerForm({ facts, canEdit }: { facts: RetailerFacts; canEdit: boolean }) {
  const { t, problem } = useI18n();
  const [v, setV] = useState({ name: facts.name, owner: facts.owner, contact: facts.contact, address: facts.address, lat: facts.lat, lng: facts.lng });
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const set = (k: keyof typeof v, val: string) => setV((x) => ({ ...x, [k]: val }));
  const off = !canEdit;

  function here() {
    navigator.geolocation?.getCurrentPosition((p) => setV((x) => ({ ...x, lat: p.coords.latitude.toFixed(6), lng: p.coords.longitude.toFixed(6) })));
  }

  async function update() {
    setMsg(null);
    const info: Record<string, unknown> = {};
    if (v.name.trim() !== facts.name.trim() && v.name.trim()) info.name = v.name.trim();
    // A personal field that was masked for this caller has nothing to compare with: only what is typed is proposed.
    if (v.owner.trim() !== facts.owner.trim() && v.owner.trim()) info.owner_name = v.owner.trim();
    if (v.address.trim() !== facts.address.trim() && v.address.trim()) info.address = v.address.trim();
    const phone = normalisePhone(v.contact);
    if (v.contact.trim() !== facts.contact.trim() && v.contact.trim() && !phone.unusable && phone.value) info.contact_number = phone.value;
    const location = v.lat !== facts.lat || v.lng !== facts.lng ? { lat: Number(v.lat), lng: Number(v.lng) } : null;
    if (location && (!Number.isFinite(location.lat) || !Number.isFinite(location.lng) || Math.abs(location.lat) > 90 || Math.abs(location.lng) > 180)) {
      setMsg({ ok: false, text: problem("ERR_VALIDATION") });
      return;
    }
    if (Object.keys(info).length === 0 && !location) {
      setMsg({ ok: false, text: t("natrep.edit.no_change") });
      return;
    }
    setBusy(true);
    const reason = t("natrep.edit.reason");
    const send = async (type: "info" | "location", proposed: Record<string, unknown>): Promise<{ ok: boolean; code?: string }> => {
      const r = await callMasterOp("outlet-request.create", { body: { request_uuid: crypto.randomUUID(), request_type: type, outlet_id: facts.id, proposed }, reason });
      return r.ok ? { ok: true } : { ok: false, code: r.problem.code };
    };
    const sends: Promise<{ ok: boolean; code?: string }>[] = [];
    if (Object.keys(info).length) sends.push(send("info", info));
    if (location) sends.push(send("location", location));
    const done = await Promise.all(sends);
    setBusy(false);
    const bad = done.find((d) => !d.ok);
    setMsg(bad ? { ok: false, text: problem(bad.code ?? "ERR_INTERNAL") } : { ok: true, text: t("natrep.edit.sent") });
  }

  return (
    <form
      onSubmit={(e) => {
        e.preventDefault();
        if (canEdit) void update();
      }}
      noValidate
      className="space-y-4"
      data-testid="edit-retailer-form"
    >
      <Section title={t("natrep.edit.basic")} testid="section-basic">
        <Row label={t("natrep.edit.outlet_name")}>
          <input value={v.name} onChange={(e) => set("name", e.target.value)} disabled={off} className={box} data-testid="f-name" />
        </Row>
        <Row label={t("natrep.edit.owner_name")}>
          <input value={v.owner} onChange={(e) => set("owner", e.target.value)} disabled={off} className={box} data-testid="f-owner" />
        </Row>
        <Row label={t("natrep.edit.contact")}>
          <input value={v.contact} onChange={(e) => set("contact", e.target.value)} disabled={off} className={box} inputMode="tel" data-testid="f-contact" />
        </Row>
        <Row label={t("natrep.edit.nid")}>
          <input value={facts.nid} disabled readOnly className={box} data-testid="f-nid" />
        </Row>
      </Section>
      <Section title={t("natrep.edit.address")} testid="section-address">
        <Row label={t("natrep.edit.address_field")}>
          <textarea value={v.address} onChange={(e) => set("address", e.target.value)} disabled={off} rows={3} className={box} data-testid="f-address" />
        </Row>
        <div className="grid gap-3 sm:grid-cols-2">
          <Row label={t("natrep.edit.longitude")}>
            <input value={v.lng} onChange={(e) => set("lng", e.target.value)} disabled={off} className={box} inputMode="decimal" data-testid="f-lng" />
          </Row>
          <Row label={t("natrep.edit.latitude")}>
            <input value={v.lat} onChange={(e) => set("lat", e.target.value)} disabled={off} className={box} inputMode="decimal" data-testid="f-lat" />
          </Row>
        </div>
        <div>
          <button type="button" onClick={here} disabled={off} className="rounded bg-green-600 px-3 py-1.5 text-sm font-semibold text-white disabled:opacity-50" data-testid="get-location">
            {t("natrep.edit.get_location")}
          </button>
          <span className="ml-2 text-xs text-slate-500">{t("natrep.edit.get_location_hint")}</span>
        </div>
      </Section>
      <Section title={t("natrep.edit.business")} testid="section-business">
        <Row label={t("natrep.edit.zone_points")}>
          <span className="flex flex-wrap gap-2" data-testid="zone-points">
            {[facts.wing, facts.division, facts.territory, facts.zone].map((x, i) => (
              <span key={i} className="rounded border border-slate-300 bg-slate-50 px-2 py-1 text-sm">
                {x}
              </span>
            ))}
          </span>
          <span className="mt-1 block text-xs text-green-700" data-testid="zone-points-hint">
            {t("natrep.edit.zone_points_hint")}
          </span>
        </Row>
        <Row label={t("natrep.edit.route")}>
          <select disabled className={box} value={facts.routeCode} data-testid="f-route">
            <option value={facts.routeCode}>{facts.route ? `${facts.route} (${facts.routeCode})` : ""}</option>
          </select>
        </Row>
        <div className="rounded border border-slate-200 bg-slate-50 p-3 text-sm" data-testid="route-info">
          <p className="mb-1 text-xs font-semibold text-slate-500">{t("natrep.edit.route_info")}</p>
          {facts.routeCode ? <p>{`${facts.route} (${facts.routeCode})`}</p> : <p>{t("natrep.edit.route_none")}</p>}
        </div>
      </Section>
      <Section title={t("natrep.edit.additional")} testid="section-additional">
        <Row label={t("natrep.edit.outlet_code")}>
          <input value={facts.code} disabled readOnly className={box} data-testid="f-code" />
        </Row>
        <Row label={t("natrep.edit.tin")}>
          <input value={facts.tin} disabled readOnly className={box} data-testid="f-tin" />
        </Row>
        <Row label={t("natrep.edit.trade_license")}>
          <input value={facts.tradeLicense} disabled readOnly className={box} data-testid="f-trade" />
        </Row>
      </Section>
      {msg ? (
        <p role={msg.ok ? "status" : "alert"} className={`rounded p-3 text-sm ${msg.ok ? "bg-green-50 text-green-900" : "bg-red-50 text-red-900"}`} data-testid="edit-message">
          {msg.text}
        </p>
      ) : null}
      <div className="flex gap-2">
        <button type="submit" disabled={off || busy} className="rounded bg-brand-700 px-4 py-1.5 text-sm font-semibold text-white disabled:opacity-50" data-testid="update">
          {t("natrep.edit.update")}
        </button>
        <Link href="/reports/browse-retailer" className="rounded border border-slate-300 bg-white px-4 py-1.5 text-sm font-semibold" data-testid="cancel">
          {t("natrep.edit.cancel")}
        </Link>
      </div>
    </form>
  );
}
