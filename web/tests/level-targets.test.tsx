// Wing, division, territory and zone targets (lane target-portal-2, contract 1.56.0): the sheet reader (CSV and XLSX), the copy-from-previous draft,
// the proxy rules, the preview-then-commit flow with the content hash through the BFF, the approval subject labels and the editor's states.
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import writeExcelFile from "write-excel-file/node";
import { readSheet } from "read-excel-file/node";
import { LevelTargetsEditor } from "@/components/admin/level-targets-editor";
import { parseCsv, toCsv } from "@/lib/admin/csv";
import {
  copyFromPrevious, draftSignature, emptyLookups, levelTargetRules, memoOf, parseLevelSheet, previousMonth, problemKey, quantityOf, templateCells, toRows, warningKey, HEADERS,
  type DraftLine, type LevelTarget, type Lookups,
} from "@/lib/admin/level-targets";
import { OPS } from "@/lib/admin/ops";
import { SUBJECT_KEYS } from "@/lib/admin/approvals";
import { moduleOfApiPath, moduleOfPage } from "@/lib/admin/modules";
import { t as translate } from "@/lib/i18n";
import { en } from "@/lib/i18n/messages-en";
import { bn } from "@/lib/i18n/messages-bn";
import { html, text } from "./helpers/render";
import { madmin, op, setupMock, support } from "./helpers/harness";

vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh() {}, push() {} }) }));

beforeEach(() => {
  vi.setSystemTime(new Date("2026-10-24T09:00:00Z"));
});
afterEach(() => {
  vi.useRealTimers();
});

const h = setupMock();
const NEXT = "2026-12";
const REASON = "Targets of the sales plan for December";
const B1 = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

const lookups = (): Lookups => {
  const l = emptyLookups();
  l.scopes.wing["W-CEN"] = { id: 11, name: "Central" };
  l.scopes.division["D-DHK"] = { id: 21, name: "Dhaka" };
  l.scopes.territory["T-DHK-N"] = { id: 31, name: "Dhaka North" };
  l.scopes.zone["Z-MIR"] = { id: 41, name: "Mirpur" };
  l.skus["MaxR-20S"] = { id: 1, unit: "stick", name: "Maxim Red 20s" };
  l.skus["SL"] = { id: 2, unit: "piece", name: "Lighter" };
  l.brands["Maxim"] = { id: 7, name: "Maxim" };
  return l;
};
const HEAD = ["level", "scope_code", "product_level", "product_code", "quantity_base", "unit", "memo_target"];

describe("cell readers", () => {
  it("quantities are exact decimal strings with at most 3 decimals", () => {
    expect(quantityOf("2500")).toBe("2500");
    expect(quantityOf(2500.5)).toBe("2500.5");
    expect(quantityOf("০.১২৫")).toBe("0.125"); // Bengali digits
    expect(quantityOf("1.2345")).toBeNull();
    expect(quantityOf("-1")).toBeNull();
    expect(quantityOf("1e3")).toBeNull();
    expect(quantityOf(1e21)).toBeNull();
    expect(quantityOf("")).toBeNull();
  });
  it("a memo target is a whole number and a blank cell is 0", () => {
    expect(memoOf("")).toBe(0);
    expect(memoOf(undefined)).toBe(0);
    expect(memoOf("৪০")).toBe(40);
    expect(memoOf("4.5")).toBeNull();
    expect(memoOf(-1)).toBeNull();
  });
  it("previousMonth steps back over a year end", () => {
    expect(previousMonth("2026-12")).toBe("2026-11");
    expect(previousMonth("2027-01")).toBe("2026-12");
  });
});

describe("CSV", () => {
  it("reads quotes, CRLF, a byte-order mark and a semicolon separator, and round-trips toCsv", () => {
    expect(parseCsv('﻿a,b\r\n"x, y","say ""hi"""\r\n')).toEqual([["a", "b"], ["x, y", 'say "hi"']]);
    expect(parseCsv("a;b\n1;2")).toEqual([["a", "b"], ["1", "2"]]);
    expect(parseCsv("a\tb\n1\t2\n")).toEqual([["a", "b"], ["1", "2"]]);
    expect(parseCsv("a,b\n1,2")).toEqual([["a", "b"], ["1", "2"]]);
    const back = parseCsv(toCsv(["h1", "h2"], [["a,1", 'q"2']]));
    expect(back).toEqual([["h1", "h2"], ["a,1", 'q"2']]);
  });
});

describe("parseLevelSheet", () => {
  it("resolves codes to ids, defaults the unit to the SKU's base unit and keeps the sheet rows", () => {
    const r = parseLevelSheet([HEAD, ["wing", "W-CEN", "sku", "MaxR-20S", "90000", "stick", "300"], [], ["Territory", "T-DHK-N", "brand", "Maxim", "25000.5", "", ""], ["zone", "Z-MIR", "sku", "SL", "40", "", "5"]], lookups());
    expect(r.issues).toEqual([]);
    expect(toRows(r.lines)).toEqual([
      { scope_type: "wing", scope_id: 11, product_level: "sku", product_id: 1, std_target: "90000", std_unit: "stick", memo_target: 300 },
      { scope_type: "territory", scope_id: 31, product_level: "brand", product_id: 7, std_target: "25000.5", std_unit: "stick", memo_target: 0 },
      { scope_type: "zone", scope_id: 41, product_level: "sku", product_id: 2, std_target: "40", std_unit: "piece", memo_target: 5 },
    ]);
    expect(r.sheetRows).toEqual([2, 4, 5]);
  });
  it("accepts header aliases and works without the optional unit and memo columns", () => {
    const r = parseLevelSheet([["Scope Type", "Area", "Product Type", "SKU", "Qty"], ["division", "D-DHK", "sku", "MaxR-20S", "10"]], lookups());
    expect(r.issues).toEqual([]);
    expect(r.lines[0]).toMatchObject({ scope_id: 21, std_unit: "stick", memo_target: 0 });
  });
  it("reports every bad row with its sheet row and column, and adds nothing", () => {
    const r = parseLevelSheet(
      [HEAD, ["region", "W-CEN", "sku", "MaxR-20S", "1", "", ""], ["wing", "NOPE", "sku", "MaxR-20S", "1", "", ""], ["wing", "W-CEN", "sku", "NOPE", "1", "", ""], ["wing", "W-CEN", "variant", "MaxR-20S", "1", "", ""], ["wing", "W-CEN", "sku", "MaxR-20S", "x", "", ""], ["wing", "W-CEN", "sku", "MaxR-20S", "1", "box", ""], ["wing", "W-CEN", "sku", "MaxR-20S", "1", "", "2.5"], ["wing", "W-CEN", "sku", "MaxR-20S", "", "", ""]],
      lookups(),
    );
    expect(r.issues).toEqual([
      { row: 2, column: "level", code: "invalid" },
      { row: 3, column: "scope", code: "unknown_scope" },
      { row: 4, column: "product", code: "unknown_product" },
      { row: 5, column: "product_level", code: "invalid" },
      { row: 6, column: "quantity", code: "invalid" },
      { row: 7, column: "unit", code: "invalid" },
      { row: 8, column: "memo", code: "invalid" },
      { row: 9, column: "quantity", code: "required" },
    ]);
    expect(r.lines).toEqual([]);
  });
  it("a duplicate line, a missing header and an empty sheet are reported", () => {
    const dup = parseLevelSheet([HEAD, ["wing", "W-CEN", "sku", "MaxR-20S", "1", "", ""], ["wing", "W-CEN", "sku", "MaxR-20S", "2", "", ""]], lookups());
    expect(dup.issues).toEqual([{ row: 3, column: "scope", code: "duplicate" }]);
    expect(dup.lines).toHaveLength(1);
    expect(parseLevelSheet([["level", "scope_code"]], lookups()).issues.map((i) => i.code)).toEqual(["missing_header", "missing_header", "missing_header"]);
    expect(parseLevelSheet([HEAD], lookups()).issues).toEqual([{ row: 1, column: "sheet", code: "no_rows" }]);
  });
  it("reads an XLSX file written from the template and a CSV with the same content alike", async () => {
    const cells = templateCells();
    const l = lookups();
    l.scopes.wing["W-CEN"] = { id: 11, name: "Central" };
    l.skus["MaxR-20S"] = { id: 1, unit: "stick", name: "x" };
    const buf = await writeExcelFile(cells.map((row) => row.map((value) => ({ value })))).toBuffer();
    const fromXlsx = parseLevelSheet((await readSheet(buf)) as unknown[][], l);
    const fromCsv = parseLevelSheet(parseCsv(toCsv(cells[0]!, cells.slice(1))), l);
    expect(fromXlsx.issues).toEqual(fromCsv.issues);
    expect(fromXlsx.issues).toEqual([]);
    expect(toRows(fromXlsx.lines)).toEqual(toRows(fromCsv.lines));
    expect(cells[0]).toEqual(Object.values(HEADERS));
  });
});

describe("copy from the previous month", () => {
  const item = (o: Partial<LevelTarget>): LevelTarget => ({ id: 1, scope_type: "wing", scope_id: 11, month: "2026-11", product_level: "sku", product_id: 1, std_target: "9000.000", std_unit: "stick", memo_target: 300, updated_at: "2026-10-01T00:00:00Z", ...o }) as LevelTarget;
  it("turns the live lines into an editable draft and counts what it cannot place", () => {
    const { lines, skipped } = copyFromPrevious([item({}), item({ id: 2, scope_type: "route" as never }), item({ id: 3, scope_id: 999 }), item({ id: 4, scope_type: "zone", scope_id: 41, product_level: "brand", product_id: 7 })], lookups());
    expect(skipped).toBe(2);
    expect(lines.map((l) => `${l.scope_type}:${l.scope_code}:${l.product_level}:${l.product_code}:${l.std_target}`)).toEqual(["wing:W-CEN:sku:MaxR-20S:9000.000", "zone:Z-MIR:brand:Maxim:9000.000"]);
  });
  it("the draft signature ignores the order of the lines", () => {
    const a = copyFromPrevious([item({}), item({ id: 2, scope_type: "zone", scope_id: 41 })], lookups()).lines;
    expect(draftSignature(a)).toBe(draftSignature([...a].reverse()));
    expect(draftSignature(a)).not.toBe(draftSignature(a.slice(1)));
  });
});

describe("levelTargetRules", () => {
  const row = { scope_type: "wing", scope_id: 11, product_level: "sku", product_id: 1, std_target: "1.5", std_unit: "stick", memo_target: 3 };
  const base = { batch_uuid: B1, month: NEXT, rows: [row] };
  it("a preview sends dry_run true and no hash; a commit sends no dry_run and may carry the hash", () => {
    expect(levelTargetRules("validate", { ...base, dry_run: true })).toEqual([]);
    expect(levelTargetRules("validate", base)).toContainEqual({ pointer: "/dry_run", code: "invalid" });
    expect(levelTargetRules("validate", { ...base, dry_run: true, preview_sha256: "a".repeat(64) })).toContainEqual({ pointer: "/preview_sha256", code: "invalid" });
    expect(levelTargetRules("commit", base)).toEqual([]);
    expect(levelTargetRules("commit", { ...base, preview_sha256: "a".repeat(64) })).toEqual([]);
    expect(levelTargetRules("commit", { ...base, dry_run: true })).toContainEqual({ pointer: "/dry_run", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, preview_sha256: "xyz" })).toContainEqual({ pointer: "/preview_sha256", code: "invalid" });
  });
  it("refuses unknown members, bad ids and months, bad rows and duplicates", () => {
    expect(levelTargetRules("commit", { ...base, scope: "all" })).toContainEqual({ pointer: "/scope", code: "unknown_member" });
    expect(levelTargetRules("commit", { ...base, batch_uuid: "nope" })).toContainEqual({ pointer: "/batch_uuid", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, month: "2026-13" })).toContainEqual({ pointer: "/month", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, rows: [] })).toContainEqual({ pointer: "/rows", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, rows: [{ ...row, scope_type: "route" }] })).toContainEqual({ pointer: "/rows/0", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, rows: [{ ...row, std_target: 5 }] })).toContainEqual({ pointer: "/rows/0", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, rows: [{ ...row, extra: 1 }] })).toContainEqual({ pointer: "/rows/0", code: "invalid" });
    expect(levelTargetRules("commit", { ...base, rows: [row, row] })).toContainEqual({ pointer: "/rows/1", code: "duplicate" });
  });
});

describe("registration", () => {
  it("the operations are whitelisted for ADMIN and SUPERADMIN, the commit carries the reason, and the page is a targets-module page", () => {
    expect(OPS["level-targets.validate"]).toMatchObject({ method: "PUT", path: "/v1/admin/targets", reason: null });
    expect(OPS["level-targets.commit"]).toMatchObject({ method: "PUT", path: "/v1/admin/targets", reason: "change_reason" });
    expect([...OPS["level-targets.commit"].roles]).toEqual(["ADMIN", "SUPERADMIN"]);
    expect(moduleOfPage("/admin/level-targets")).toBe("targets");
    expect(moduleOfApiPath("/v1/admin/target-revisions/5/decision")).toBe("targets");
  });
  it("every target approval subject has a label in English and Bangla", () => {
    for (const s of ["route_target_commit", "route_kpi_target_commit", "supervisor_target_commit", "sales_plan_change", "astha_target_upload", "target_revision"]) {
      const key = SUBJECT_KEYS[s];
      expect(key, s).toBeDefined();
      expect(en[key!], s).toBeTruthy();
      expect(bn[key!], s).toBeTruthy();
    }
  });
  it("problem and warning codes map to a message, unknown codes to the generic one", () => {
    for (const c of ["unknown_scope", "unit_not_base", "out_of_scope", "past_month", "duplicate_row"]) expect(en[problemKey(c) as keyof typeof en]).toBeTruthy();
    expect(problemKey("brand_new_code")).toBe("ltg.problem.other");
    expect(warningKey("replaces_live")).toBe("ltg.warning.replaces_live");
    expect(warningKey("x")).toBe("ltg.warning.other");
  });
});

describe("preview, then commit exactly the previewed content (through the BFF)", () => {
  const rows = [
    { scope_type: "wing", scope_id: 11, product_level: "sku", product_id: 1, std_target: "9000", std_unit: "stick", memo_target: 300 },
    { scope_type: "territory", scope_id: 31, product_level: "sku", product_id: 1, std_target: "2500.5", std_unit: "stick", memo_target: 40 },
  ];
  it("the preview writes nothing and answers the hash; a commit with it is saved once and replays; other content under the hash is 409", async () => {
    const c = await madmin();
    const pv = await (await op(c, { op: "level-targets.validate", body: { batch_uuid: B1, month: NEXT, rows, dry_run: true } })).json();
    expect(pv.data).toMatchObject({ dry_run: true, rows: 2, inserted: 2, updated: 0, unchanged: 0, errors: [] });
    expect(pv.data.content_sha256).toMatch(/^[0-9a-f]{64}$/);
    expect(h.mock.state.custom.levelTargets).toHaveLength(0);
    // the same rows in another order have the same hash
    const pv2 = await (await op(c, { op: "level-targets.validate", body: { batch_uuid: B1, month: NEXT, rows: [...rows].reverse(), dry_run: true } })).json();
    expect(pv2.data.content_sha256).toBe(pv.data.content_sha256);
    expect((await op(c, { op: "level-targets.commit", body: { batch_uuid: B1, month: NEXT, rows, preview_sha256: pv.data.content_sha256 }, reason: "short" })).status).toBe(400);
    const edited = [{ ...rows[0]!, std_target: "9001" }, rows[1]!];
    const bad = await op(c, { op: "level-targets.commit", body: { batch_uuid: "cccccccc-cccc-4ccc-8ccc-cccccccccccc", month: NEXT, rows: edited, preview_sha256: pv.data.content_sha256 }, reason: REASON });
    expect(bad.status).toBe(409);
    expect(h.mock.state.custom.levelTargets).toHaveLength(0);
    const ok = await op(c, { op: "level-targets.commit", body: { batch_uuid: B1, month: NEXT, rows, preview_sha256: pv.data.content_sha256 }, reason: REASON });
    expect(ok.status).toBe(200);
    expect((await ok.json()).data).toMatchObject({ inserted: 2, revision_status: "approved" });
    const again = await op(c, { op: "level-targets.commit", body: { batch_uuid: B1, month: NEXT, rows, preview_sha256: pv.data.content_sha256 }, reason: REASON });
    expect((await again.json()).data).toMatchObject({ inserted: 2 });
    expect(h.mock.state.custom.levelTargets).toHaveLength(2); // no double numbers
    const other = await op(c, { op: "level-targets.commit", body: { batch_uuid: B1, month: NEXT, rows: [rows[0]] }, reason: REASON });
    expect(other.status).toBe(409); // same batch id, other content
    expect(h.mock.state.audit.at(-1)).toMatchObject({ entity: "target_revision", reason: REASON });
  });
  it("shape rules answer 400 before the API is called, and SUPPORT cannot preview or commit", async () => {
    const c = await madmin();
    const calls = h.calls().length;
    expect((await op(c, { op: "level-targets.validate", body: { batch_uuid: B1, month: NEXT, rows: [{ ...rows[0]!, scope_type: "route" }], dry_run: true } })).status).toBe(400);
    expect(h.calls().length).toBe(calls);
    const s = await support();
    for (const o of ["level-targets.validate", "level-targets.commit"]) expect((await op(s, { op: o, body: { batch_uuid: B1, month: NEXT, rows, ...(o.endsWith("validate") ? { dry_run: true } : {}) }, reason: REASON })).status).toBe(403);
  });
});

describe("the editor's states", () => {
  const props = { month: NEXT, lookups: lookups(), previous: [] as LevelTarget[], previousMonth: "2026-11" };
  it("opens with an empty draft, the copy, upload and add-line parts, and no save before a preview", () => {
    const markup = html(<LevelTargetsEditor {...props} />);
    expect(markup).toContain('data-testid="ltg-draft-empty"');
    expect(text(markup)).toContain(translate("en", "ltg.draft_empty"));
    expect(markup).toContain('data-testid="ltg-copy"');
    expect(markup).toContain('data-testid="ltg-file"');
    expect(markup).toContain('data-testid="ltg-save"');
    expect(markup).toMatch(/<button[^>]*disabled[^>]*data-testid="ltg-save"/);
    expect(markup).not.toContain('data-testid="ltg-preview"'); // no preview block before a preview
  });
  it("renders in Bangla with wrapping cells for long text", () => {
    const markup = html(<LevelTargetsEditor {...props} />, "bn");
    expect(text(markup)).toContain(translate("bn", "ltg.draft_empty"));
    expect(markup).toContain("break-words");
  });
  it("English and Bangla carry every message of the states (loading, offline, error, empty)", () => {
    for (const k of ["ltg.loading", "ltg.offline", "ltg.error_load", "ltg.draft_empty", "ltg.live_empty", "ltg.history_empty"] as const) {
      expect(en[k]).toBeTruthy();
      expect(bn[k]).toBeTruthy();
      expect(bn[k]).not.toBe(en[k]);
    }
  });
});

describe("the line draft type", () => {
  it("a DraftLine keeps codes for display and ids for the request", () => {
    const l: DraftLine = { scope_type: "wing", scope_id: 1, product_level: "sku", product_id: 2, std_target: "3", std_unit: "stick", memo_target: 0, scope_code: "W", product_code: "S" };
    expect(Object.keys(toRows([l])[0]!)).not.toContain("scope_code");
  });
});
