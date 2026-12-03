// Match Box Lifting Star rules in the portal (lane programme-rules, D-PROGRAMME-RULES-03): a typed ladder editor over the flat scalar `rules` of a superstar programme.
// The server reads `slabN_label`, `slabN_min_bp`, `slabN_amount_mtk`, `statusN_min_bp`, `statusN_en`, `statusN_bn`, `unit_divisor`, `sku_category` and `sku_ids` by name (SrStar);
// this module turns those keys into rows a person edits (percent of target, taka) and back, exactly: integer basis points, integer milli-taka, no floats. Keys it does not own are
// carried through untouched. Pure logic, no I/O. No payout value is invented: a new programme starts with no slab and no status line, and the server then shows none.
import { latinDigits, takaToMtk } from "./taka";

export type RuleScalar = string | number | boolean | null;
export type RulesMap = Record<string, RuleScalar>;

/** The registered limits (`cfg.programme.star_max_slabs`, `cfg.programme.star_max_status_bands`): what the server reads unless an administrator raised them. */
export const STAR_DEFAULT_SLABS = 6;
export const STAR_DEFAULT_BANDS = 4;
/** The registry's bounds of those two settings: the editor never offers more rows than a setting can ever allow. */
export const STAR_MAX_SLABS = 30;
export const STAR_MAX_BANDS = 12;
export const STAR_CATEGORIES = ["cigarette", "bidi", "match", "lighter"] as const;
export const STAR_MAX_SKU_IDS = 500;
/** 10,000 percent: far above any sensible threshold, below any overflow. */
const BP_MAX = 1_000_000;
const MTK_MAX = 1_000_000_000_000;

export interface SlabRow { label: string; minPct: string; amountTk: string }
export interface BandRow { minPct: string; en: string; bn: string }
export interface StarForm { unitDivisor: string; category: string; skuIds: string; slabs: SlabRow[]; bands: BandRow[] }
export const emptyStar = (): StarForm => ({ unitDivisor: "", category: "", skuIds: "", slabs: [], bands: [] });
export const emptySlab = (): SlabRow => ({ label: "", minPct: "", amountTk: "" });
export const emptyBand = (): BandRow => ({ minPct: "", en: "", bn: "" });

export type LadderErrorCode = "required" | "invalid" | "too_long" | "not_rising" | "too_many" | "duplicate";
export interface LadderError { field: string; code: LadderErrorCode }

/** Basis points as percent text with at most two decimals ("50", "12.5", "12.55"). */
export function bpToPct(bp: number): string {
  const whole = Math.floor(bp / 100);
  const frac = bp % 100;
  return frac === 0 ? String(whole) : `${whole}.${String(frac).padStart(2, "0").replace(/0$/, "")}`;
}
/** Percent text (Bangla digits accepted) to integer basis points; null when not a non-negative percent with at most two decimals, or above 10,000%. */
export function pctToBp(text: string): number | null {
  const m = /^(\d{1,5})(?:\.(\d{1,2}))?$/.exec(latinDigits(text.trim()));
  if (!m) return null;
  const v = Number(m[1]) * 100 + Number((m[2] ?? "").padEnd(2, "0") || "0");
  return v <= BP_MAX ? v : null;
}
/** Integer milli-taka as taka text with only the digits needed ("2500", "2500.5", "0.001"). */
export function mtkToTaka(mtk: number): string {
  // Digit-string arithmetic only: the money gate forbids division on a money path.
  const digits = String(mtk).padStart(4, "0");
  const whole = digits.slice(0, -3).replace(/^0+(?=\d)/, "");
  const frac = digits.slice(-3).replace(/0+$/, "");
  return frac ? `${whole}.${frac}` : whole;
}

const nonNegInt = (v: RuleScalar | undefined): number | null =>
  typeof v === "number" && Number.isSafeInteger(v) && v >= 0 ? v : typeof v === "string" && /^\d{1,15}$/.test(v.trim()) ? Number(v.trim()) : null;
const text = (v: RuleScalar | undefined): string => (v === null || v === undefined ? "" : String(v));

/** The keys of a programme's rules this editor owns (slabs, status lines, divisor, category, SKU list); every other key is carried through. */
const OWNED = /^(slab[1-9]\d{0,2}_(label|min_bp|amount_mtk)|status[1-9]\d{0,2}_(min_bp|en|bn))$/;
const OWNED_SINGLE = new Set(["unit_divisor", "sku_category", "sku_ids"]);

/** Which slab and status numbers a rules map defines (a number counts only with its `_min_bp`, as the server reads it), ascending. */
function indices(rules: RulesMap, prefix: "slab" | "status"): number[] {
  const re = new RegExp(`^${prefix}([1-9]\\d{0,2})_min_bp$`);
  return Object.keys(rules).map((k) => re.exec(k)).filter((m): m is RegExpExecArray => m !== null && nonNegInt(rules[m[0]]) !== null).map((m) => Number(m[1])).sort((a, b) => a - b);
}

/** The form a programme's rules show. A value the editor cannot read (a divisor that is not a whole number, a category outside the four) stays in the carried keys, never lost. */
export function starFromRules(rules: RulesMap | null | undefined): StarForm {
  const r = rules ?? {};
  const divisor = nonNegInt(r.unit_divisor);
  const category = typeof r.sku_category === "string" && (STAR_CATEGORIES as readonly string[]).includes(r.sku_category) ? r.sku_category : "";
  return {
    unitDivisor: divisor !== null && divisor >= 1 ? String(divisor) : "",
    category,
    skuIds: typeof r.sku_ids === "string" ? r.sku_ids : "",
    slabs: indices(r, "slab").map((n) => ({ label: text(r[`slab${n}_label`]), minPct: bpToPct(nonNegInt(r[`slab${n}_min_bp`])!), amountTk: mtkToTaka(nonNegInt(r[`slab${n}_amount_mtk`]) ?? 0) })),
    bands: indices(r, "status").map((n) => ({ minPct: bpToPct(nonNegInt(r[`status${n}_min_bp`])!), en: text(r[`status${n}_en`]), bn: text(r[`status${n}_bn`]) })),
  };
}

/** The members of [rules] the editor does not own: carried into every save unchanged. */
export function carriedRules(rules: RulesMap | null | undefined): RulesMap {
  const r = rules ?? {};
  const out: RulesMap = {};
  const divisor = nonNegInt(r.unit_divisor);
  for (const [k, v] of Object.entries(r)) {
    if (OWNED.test(k)) continue;
    if (k === "unit_divisor" && divisor !== null && divisor >= 1) continue;
    if (k === "sku_category" && typeof v === "string" && (STAR_CATEGORIES as readonly string[]).includes(v)) continue;
    if (k === "sku_ids" && typeof v === "string") continue;
    out[k] = v;
  }
  return out;
}

const norm = (f: StarForm): string => JSON.stringify({
  d: f.unitDivisor.trim(), c: f.category, i: f.skuIds.replace(/\s+/g, ""),
  s: f.slabs.map((s) => [s.label.trim(), pctToBp(s.minPct) ?? s.minPct.trim(), takaToMtk(s.amountTk) ?? s.amountTk.trim()]),
  b: f.bands.map((b) => [pctToBp(b.minPct) ?? b.minPct.trim(), b.en.trim(), b.bn.trim()]),
});
/** True when [a] and [b] say the same ladder (so an untouched editor sends no `rules` at all). */
export const sameStar = (a: StarForm, b: StarForm): boolean => norm(a) === norm(b);

const len = (s: string): number => Array.from(s.trim()).length;

/** Checks the editor and builds the full `rules` object (carried keys plus the typed ones). `errors` empty = `rules` is ready to send. */
export function rulesFromStar(f: StarForm, carried: RulesMap): { rules: RulesMap; errors: LadderError[] } {
  const errors: LadderError[] = [];
  const err = (field: string, code: LadderErrorCode) => errors.push({ field, code });
  const rules: RulesMap = { ...carried };
  const divisor = f.unitDivisor.trim();
  if (divisor) {
    if (/^[1-9]\d{0,8}$/.test(latinDigits(divisor))) rules.unit_divisor = Number(latinDigits(divisor));
    else err("star.unitDivisor", "invalid");
  }
  if (f.category) {
    if ((STAR_CATEGORIES as readonly string[]).includes(f.category)) rules.sku_category = f.category;
    else err("star.category", "invalid");
  }
  const ids = f.skuIds.split(",").map((x) => latinDigits(x.trim())).filter((x) => x !== "");
  if (f.skuIds.trim()) {
    if (ids.some((x) => !/^[1-9]\d{0,14}$/.test(x))) err("star.skuIds", "invalid");
    else if (new Set(ids).size !== ids.length) err("star.skuIds", "duplicate");
    else if (ids.length > STAR_MAX_SKU_IDS) err("star.skuIds", "too_many");
    else rules.sku_ids = ids.join(",");
  }
  if (f.slabs.length > STAR_MAX_SLABS) err("star.slabs", "too_many");
  let last = -1;
  f.slabs.forEach((s, i) => {
    const n = i + 1;
    const k = (m: string) => `star.slab.${i}.${m}`;
    if (len(s.label) > 40) err(k("label"), "too_long");
    else if (s.label.trim()) rules[`slab${n}_label`] = s.label.trim();
    const bp = s.minPct.trim() ? pctToBp(s.minPct) : null;
    if (!s.minPct.trim()) err(k("minPct"), "required");
    else if (bp === null) err(k("minPct"), "invalid");
    else if (bp <= last) err(k("minPct"), "not_rising");
    if (bp !== null) { last = bp; rules[`slab${n}_min_bp`] = bp; }
    const mtk = s.amountTk.trim() ? takaToMtk(s.amountTk) : null;
    if (!s.amountTk.trim()) err(k("amountTk"), "required");
    else if (mtk === null || mtk < 0 || mtk > MTK_MAX) err(k("amountTk"), "invalid");
    else rules[`slab${n}_amount_mtk`] = mtk;
  });
  if (f.bands.length > STAR_MAX_BANDS) err("star.bands", "too_many");
  last = -1;
  f.bands.forEach((b, i) => {
    const n = i + 1;
    const k = (m: string) => `star.band.${i}.${m}`;
    const bp = b.minPct.trim() ? pctToBp(b.minPct) : null;
    if (!b.minPct.trim()) err(k("minPct"), "required");
    else if (bp === null) err(k("minPct"), "invalid");
    else if (bp <= last) err(k("minPct"), "not_rising");
    if (bp !== null) { last = bp; rules[`status${n}_min_bp`] = bp; }
    if (!b.en.trim()) err(k("en"), "required");
    else if (len(b.en) > 80) err(k("en"), "too_long");
    else rules[`status${n}_en`] = b.en.trim();
    if (len(b.bn) > 80) err(k("bn"), "too_long");
    else if (b.bn.trim()) rules[`status${n}_bn`] = b.bn.trim();
  });
  return { rules, errors };
}

/** Plain-text check of a whole rules map against the editor's own keys (for the tests and the review: every typed key present, nothing else owned left over). */
export const isOwnedKey = (k: string): boolean => OWNED.test(k) || OWNED_SINGLE.has(k);
