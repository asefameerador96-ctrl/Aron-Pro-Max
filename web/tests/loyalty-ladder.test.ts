// Match Box Lifting Star ladder editor (lane programme-rules, D-PROGRAMME-RULES-03): exact basis-point and milli-taka conversion, round trip of the
// keys SrStar reads, carried keys, validation, and the form body (rules sent only when the ladder changed). Pure logic, no I/O.
import { describe, expect, it } from "vitest";
import { t } from "@/lib/i18n";
import { emptyForm, starFor, validateForm } from "@/lib/admin/loyalty";
import { SUBJECT_KEYS, summaryRows } from "@/lib/admin/approvals";
import {
  STAR_MAX_BANDS, STAR_MAX_SLABS, bpToPct, carriedRules, emptyBand, emptySlab, emptyStar, mtkToTaka, pctToBp, rulesFromStar, sameStar, starFromRules, type RulesMap,
} from "@/lib/admin/loyalty-ladder";

const U = "0b6d6c0e-8a5b-4d56-9f0a-000000000001";
const RULES: RulesMap = {
  unit_divisor: 1000, sku_category: "match", sku_ids: "11,12", other_key: "kept",
  slab1_label: "R1", slab1_min_bp: 10000, slab1_amount_mtk: 2500000,
  slab2_label: "R2", slab2_min_bp: 12550, slab2_amount_mtk: 5000500,
  status1_min_bp: 5000, status1_en: "Half way", status1_bn: "অর্ধেক",
};

describe("exact conversions", () => {
  it("basis points and percent text round trip with at most two decimals", () => {
    expect(bpToPct(10000)).toBe("100");
    expect(bpToPct(12550)).toBe("125.5");
    expect(bpToPct(1205)).toBe("12.05");
    expect(pctToBp("125.5")).toBe(12550);
    expect(pctToBp("১২৫.৫")).toBe(12550);
    expect(pctToBp("12.555")).toBeNull();
    expect(pctToBp("-1")).toBeNull();
    expect(pctToBp("100001")).toBeNull();
    for (const bp of [0, 1, 99, 100, 101, 5000, 99999]) expect(pctToBp(bpToPct(bp))).toBe(bp);
  });
  it("milli-taka and taka text are integers both ways", () => {
    expect(mtkToTaka(2500000)).toBe("2500");
    expect(mtkToTaka(5000500)).toBe("5000.5");
    expect(mtkToTaka(1)).toBe("0.001");
  });
});

describe("rules and the editor", () => {
  it("reads the keys the server reads and writes them back unchanged", () => {
    const star = starFromRules(RULES);
    expect(star.unitDivisor).toBe("1000");
    expect(star.category).toBe("match");
    expect(star.slabs).toEqual([{ label: "R1", minPct: "100", amountTk: "2500" }, { label: "R2", minPct: "125.5", amountTk: "5000.5" }]);
    expect(star.bands).toEqual([{ minPct: "50", en: "Half way", bn: "অর্ধেক" }]);
    const built = rulesFromStar(star, carriedRules(RULES));
    expect(built.errors).toEqual([]);
    expect(built.rules).toEqual(RULES);
    expect(sameStar(star, starFromRules(RULES))).toBe(true);
  });
  it("keeps the keys it does not own", () => {
    expect(carriedRules(RULES)).toEqual({ other_key: "kept" });
    expect(carriedRules({ unit_divisor: "abc", sku_category: "bogus" })).toEqual({ unit_divisor: "abc", sku_category: "bogus" });
  });
  it("invents no payout: a new ladder is empty and builds no slab key", () => {
    expect(rulesFromStar(emptyStar(), {})).toEqual({ rules: {}, errors: [] });
  });
  it("checks the rows", () => {
    const f = { ...emptyStar(), slabs: [{ label: "A", minPct: "50", amountTk: "10" }, { label: "B", minPct: "50", amountTk: "x" }, { ...emptySlab() }], bands: [{ ...emptyBand() }] };
    const e = rulesFromStar(f, {}).errors.map((x) => `${x.field}:${x.code}`);
    expect(e).toEqual(["star.slab.1.minPct:not_rising", "star.slab.1.amountTk:invalid", "star.slab.2.minPct:required", "star.slab.2.amountTk:required", "star.band.0.minPct:required", "star.band.0.en:required"]);
  });
  it("limits the rows and the SKU list", () => {
    const many = { ...emptyStar(), slabs: Array.from({ length: STAR_MAX_SLABS + 1 }, (_, i) => ({ label: "", minPct: String(i + 1), amountTk: "1" })), bands: Array.from({ length: STAR_MAX_BANDS + 1 }, (_, i) => ({ minPct: String(i + 1), en: "x", bn: "" })) };
    const e = rulesFromStar(many, {}).errors.map((x) => `${x.field}:${x.code}`);
    expect(e).toContain("star.slabs:too_many");
    expect(e).toContain("star.bands:too_many");
    expect(rulesFromStar({ ...emptyStar(), skuIds: "1,1" }, {}).errors).toEqual([{ field: "star.skuIds", code: "duplicate" }]);
    expect(rulesFromStar({ ...emptyStar(), skuIds: "1,a" }, {}).errors).toEqual([{ field: "star.skuIds", code: "invalid" }]);
    expect(rulesFromStar({ ...emptyStar(), unitDivisor: "0" }, {}).errors).toEqual([{ field: "star.unitDivisor", code: "invalid" }]);
  });
});

describe("the programme form body", () => {
  const base = { ...emptyForm(), kind: "superstar" as const, code: "STAR-1", name_en: "Star", active_from: "2027-01-01", active_to: "2027-03-31", reason: "Owner approved the ladder" };
  it("sends no rules when the ladder is untouched, and rules when it changed", () => {
    const same = { ...base, rules: RULES, star: starFromRules(RULES) };
    expect(validateForm(same, "edit", U).body).not.toHaveProperty("rules");
    const changed = { ...same, star: { ...same.star, slabs: [{ label: "R1", minPct: "100", amountTk: "3000" }] } };
    const body = validateForm(changed, "edit", U).body as { rules?: RulesMap } | null;
    expect(body?.rules?.slab1_amount_mtk).toBe(3000000);
    expect(body?.rules?.other_key).toBe("kept");
    expect(body?.rules).not.toHaveProperty("slab2_min_bp");
  });
  it("only a superstar programme has the editor", () => {
    expect(starFor("astha", emptyStar())).toBeNull();
    expect(starFor("superstar", null)).toEqual(emptyStar());
    expect(validateForm({ ...base, kind: "astha", star: null }, "create", U).body).not.toHaveProperty("rules");
  });
  it("reports ladder errors as field errors and sends nothing", () => {
    const bad = { ...base, star: { ...emptyStar(), slabs: [{ label: "", minPct: "", amountTk: "" }] } };
    const r = validateForm(bad, "create", U);
    expect(r.body).toBeNull();
    expect(r.errors.map((x) => x.field)).toContain("star.slab.0.minPct");
  });
});

describe("approval texts", () => {
  it("names the two new subjects and their summary members in both languages", () => {
    expect(Object.keys(SUBJECT_KEYS)).toEqual(expect.arrayContaining(["programme_activation", "gift_change"]));
    for (const k of Object.values(SUBJECT_KEYS)) {
      expect(t("en", k)).not.toBe(k);
      expect(t("bn", k)).not.toBe(t("en", k));
    }
    const rows = summaryRows({ code: "G1", points_cost: 40, points_cost_before: 30, op: "update" }, (n) => n.toString());
    expect(rows.map((r) => r.labelKey)).toEqual(["appr.sum.code", "appr.sum.points_cost", "appr.sum.points_cost_before", "appr.sum.op"]);
  });
});
