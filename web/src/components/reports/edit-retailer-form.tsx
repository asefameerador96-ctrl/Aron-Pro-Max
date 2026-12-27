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
  house: string;
  zone: string;
  routeCode: string;
  route: string;
}

const box = "er-input";

function Section({ title, children, testid }: { title: string; children: React.ReactNode; testid: string }) {
  return (
    <section aria-label={title} data-testid={testid} className="er-section">
      <h2>{title}</h2>
      <div className="er-fields">{children}</div>
    </section>
  );
}

function Row({ label, required = false, className = "", children }: { label: string; required?: boolean; className?: string; children: React.ReactNode }) {
  return (
    <label className={`er-row ${className}`}>
      <span className="er-label">
        {required ? <span aria-hidden="true" className="er-star">*</span> : null}
        {label}:
      </span>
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
      className="er-form"
      data-testid="edit-retailer-form"
    >
      <Section title={t("natrep.edit.basic")} testid="section-basic">
        <Row required label={t("natrep.edit.outlet_name")}>
          <input value={v.name} onChange={(e) => set("name", e.target.value)} disabled={off} className={box} data-testid="f-name" />
        </Row>
        <Row required label={t("natrep.edit.owner_name")}>
          <input value={v.owner} onChange={(e) => set("owner", e.target.value)} disabled={off} className={box} data-testid="f-owner" />
        </Row>
        <Row required label={t("natrep.edit.contact")}>
          <input value={v.contact} onChange={(e) => set("contact", e.target.value)} disabled={off} className={box} inputMode="tel" data-testid="f-contact" />
        </Row>
        <Row label={t("natrep.edit.nid")}>
          <input value={facts.nid} disabled readOnly className={box} data-testid="f-nid" />
        </Row>
      </Section>
      <Section title={t("natrep.edit.address")} testid="section-address">
        <Row className="er-wide er-short" label={t("natrep.edit.address_field")}>
          <textarea value={v.address} onChange={(e) => set("address", e.target.value)} disabled={off} rows={3} className={box} data-testid="f-address" />
        </Row>
          <Row className="er-short" label={t("natrep.edit.longitude")}>
            <input value={v.lng} onChange={(e) => set("lng", e.target.value)} disabled={off} className={box} inputMode="decimal" data-testid="f-lng" />
          </Row>
          <Row className="er-short" label={t("natrep.edit.latitude")}>
            <input value={v.lat} onChange={(e) => set("lat", e.target.value)} disabled={off} className={box} inputMode="decimal" data-testid="f-lat" />
          </Row>
        <div className="er-wide">
          <button type="button" onClick={here} disabled={off} className="er-btn er-btn-main" data-testid="get-location">
            <svg aria-hidden="true" viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" strokeWidth="2"><path d="M12 21s-7-6.5-7-12a7 7 0 0 1 14 0c0 5.500-7 12-7 12z" /><circle cx="12" cy="9" r="2.500" /></svg>
            {t("natrep.edit.get_location")}
          </button>
          <p className="mt-2 text-[12px] text-secondary">{t("natrep.edit.get_location_hint")}</p>
        </div>
      </Section>
      <Section title={t("natrep.edit.business")} testid="section-business">
        <div className="er-wide">
          <h3>{t("natrep.edit.zone_points")}</h3>
          <dl className="er-points" data-testid="zone-points">
            {([["wing", facts.wing], ["division", facts.division], ["territory", facts.territory], ["house", facts.house], ["zone", facts.zone]] as const).map(([k, x]) => (
              <div key={k}>
                <dt>{t(`nat.f.${k}` as const)}</dt>
                <dd>{x}</dd>
              </div>
            ))}
          </dl>
          <p className="mt-3 text-[11px] text-success" data-testid="zone-points-hint">{t("natrep.edit.zone_points_hint")}</p>
        </div>
        <Row required label={t("natrep.edit.route")}>
          <select disabled className={box} value={facts.routeCode} data-testid="f-route">
            <option value={facts.routeCode}>{facts.route ? `${facts.route} (${facts.routeCode})` : ""}</option>
          </select>
        </Row>
        <div className="er-wide" data-testid="route-info">
          <h3>{t("natrep.edit.route_info")}</h3>
          <p className="er-info">
            {facts.routeCode ? <><strong>{t("trk.col.route_name")}:</strong> {`${facts.route} (${facts.routeCode})`}</> : t("natrep.edit.route_none")}
          </p>
        </div>
      </Section>
      <Section title={t("natrep.edit.additional")} testid="section-additional">
        <Row required label={t("natrep.edit.outlet_code")}>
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
        <p role={msg.ok ? "status" : "alert"} className={`mb-4 text-[14px] font-semibold ${msg.ok ? "text-success" : "text-danger"}`} data-testid="edit-message">
          {msg.text}
        </p>
      ) : null}
      <div className="er-end">
        <button type="submit" disabled={off || busy} className="er-btn er-btn-main" data-testid="update">
          {t("natrep.edit.update")}
        </button>
        <Link href="/reports/browse-retailer" className="er-btn" data-testid="cancel">
          {t("natrep.edit.cancel")}
        </Link>
      </div>
    </form>
  );
}
