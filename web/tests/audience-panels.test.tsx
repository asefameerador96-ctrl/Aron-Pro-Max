// The audience screens' states (lane audience-rules): the rule form when empty and when it starts from a stored version, the preview with its
// count, sample and per-month figures, and the member table in packets or base units, in English and in Bangla.
import { describe, expect, it, vi } from "vitest";
import { AudienceFormView } from "@/components/admin/audience-form";
import { AudienceEvidenceTable, AudiencePreviewPanel } from "@/components/admin/audience-preview";
import { emptyAudienceForm, formFromVersion, leafUnits, type AudiencePreview, type AudienceRefs } from "@/lib/admin/audiences";
import { html, text } from "./helpers/render";

vi.mock("next/navigation", () => ({ useRouter: () => ({ refresh: () => undefined, push: () => undefined }) }));

const REFS: AudienceRefs = {
  brands: [{ id: 5, label: "Max Royal", base: "stick" }],
  skus: [{ id: 2, label: "Max Royal 20s", unit: { sku_id: 2, base_unit: "stick", pack_factor: 20, field_unit: "pack" } }],
};
const CATALOGUE = {
  measures: [
    { code: "brand_qty" as const, unit: "base_qty" as const, id_kind: "brand" as const, modes: ["every_month" as const, "total" as const], label_en: "Brands", label_bn: null },
    { code: "sku_qty" as const, unit: "base_qty" as const, id_kind: "sku" as const, modes: ["every_month" as const, "total" as const], label_en: "Products", label_bn: null },
  ],
  max_leaves: 4, max_ids: 20, max_lookback_months: 6,
};
const STORED = { key: "maxr20_big", label_en: "Big Max Royal 20s buyers", label_bn: null, lookback_months: 3, tree: { op: "all" as const, items: [{ measure: "sku_qty" as const, ids: [2], mode: "total" as const, threshold: 400 }] } };
const PREVIEW: AudiencePreview = {
  as_of_month: "2026-12-01", member_count: 2, evaluated_outlets: 4, watermark_at: "2026-12-03T05:00:00.000Z",
  sample: [
    { outlet_id: 1, evidence: { n: 3, leaves: [{ i: 0, months: [200, 200, 200], total: 600 }] } },
    { outlet_id: 2, evidence: { n: 3, leaves: [{ i: 0, months: [0, 40, 40], total: 80 }] } },
  ],
};
const packs = [leafUnits({ measure: "sku_qty", ids: [2] }, REFS)];

describe("rule form", () => {
  const create = (locale: "en" | "bn") => html(<AudienceFormView mode="create" initial={emptyAudienceForm()} latestVersion={0} refs={REFS} catalogue={CATALOGUE} backHref="/admin/audiences" />, locale);
  it("a new form shows one empty condition, the key field, the frozen note and the preview, in English", () => {
    const out = create("en");
    for (const id of ["audience-form", "af-leaf-0", "af-ids-none-0", "af-add-leaf", "af-frozen-note", "af-submit", "audience-preview", "audience-preview-run"]) expect(out).toContain(`data-testid="${id}"`);
    for (const id of ["af-key", "af-label-en", "af-label-bn", "af-lookback", "af-measure-0", "af-mode-0", "af-threshold-0", "af-reason"]) expect(out).toContain(`id="${id}"`);
    expect(out).not.toContain('data-testid="af-leaf-1"');
    expect(out).not.toContain('data-testid="audience-preview-result"');
    const words = text(out);
    expect(words).toContain("Publish audience");
    expect(words).toContain("Count the outlets");
    expect(words).toContain("No brand chosen yet");
  });
  it("the same form reads in Bangla with no English sentence left behind", () => {
    const words = text(create("bn"));
    expect(words).toContain("তালিকা প্রকাশ করুন");
    expect(words).toContain("আউটলেট গুনুন");
    expect(words).toContain("আরেকটি শর্ত যোগ করুন");
    expect(words).not.toContain("Publish audience");
    expect(words).not.toContain("Count the outlets");
  });
  it("a new version starts from the stored rule: the quantity in packets, the sentence of the condition and no key field to type", () => {
    const out = html(<AudienceFormView mode="version" initial={formFromVersion(STORED, REFS)} original={STORED} latestVersion={1} refs={REFS} catalogue={CATALOGUE} backHref="/admin/audiences/maxr20_big" />, "en");
    expect(out).toContain('data-testid="af-sentence-0"');
    const words = text(out);
    expect(words).toContain("Outlets that bought at least 20 packet(s) (400 stick(s)) of Max Royal 20s in total over the last 3 months");
    expect(words).toContain("Publish new version");
    expect(out).toMatch(/id="af-threshold-0"[^>]*value="20"|value="20"[^>]*id="af-threshold-0"/);
    expect(out).not.toMatch(/<input[^>]*id="af-key"(?![^>]*(disabled|readOnly|readonly))[^>]*>/);
  });
});

describe("preview", () => {
  const panel = (initial: AudiencePreview, locale: "en" | "bn" = "en") => html(<AudiencePreviewPanel request={() => null} units={packs} initial={initial} />, locale);
  it("shows the count of the active outlets, the months counted and each outlet with what it bought", () => {
    const out = panel(PREVIEW);
    for (const id of ["audience-preview-result", "audience-preview-count", "audience-preview-window", "audience-preview-sample"]) expect(out).toContain(`data-testid="${id}"`);
    expect(out.match(/data-testid="audience-evidence-row"/g)).toHaveLength(2);
    const words = text(out);
    expect(words).toContain("2 of 4 active outlets");
    expect(words).toContain("September 2026");
    expect(words).toContain("November 2026");
    expect(words).toContain("Outlet no. 1");
    expect(words).toContain("Outlet no. 2");
    expect(out).not.toContain('data-testid="audience-preview-none"');
  });
  it("says so when no outlet meets the rule", () => {
    const out = panel({ ...PREVIEW, member_count: 0, sample: [] });
    expect(out).toContain('data-testid="audience-preview-none"');
    expect(out).not.toContain('data-testid="audience-preview-sample"');
  });
  it("reads in Bangla with Bangla digits", () => {
    const words = text(panel(PREVIEW, "bn"));
    expect(words).toContain("৪টি সক্রিয় আউটলেটের মধ্যে ২টি");
    expect(words).toContain("আউটলেট নং ১");
    expect(words).not.toContain("active outlets");
  });
});

describe("member table", () => {
  const table = (members: AudiencePreview["sample"], units = packs) => text(html(<AudienceEvidenceTable members={members} asOfMonth="2026-12-01" units={units} caption="Members" />, "en"));
  it("shows whole packets when every figure is a whole number of packets", () => {
    const words = table([PREVIEW.sample[0]!]);
    expect(words).toContain("10");
    expect(words).toContain("30");
    expect(words).toContain("packet");
    expect(words).not.toContain("600");
  });
  it("shows base units when a figure is not a whole number of packets, and for a brand", () => {
    const odd = table([{ outlet_id: 3, evidence: { n: 2, leaves: [{ i: 0, months: [30, 50], total: 80 }] } }]);
    expect(odd).toContain("80");
    expect(odd).toContain("stick");
    const brand = table([{ outlet_id: 3, evidence: { n: 2, leaves: [{ i: 0, months: [60, 100], total: 160 }] } }], [leafUnits({ measure: "brand_qty", ids: [5] }, REFS)]);
    expect(brand).toContain("160");
    expect(brand).toContain("stick");
  });
});
