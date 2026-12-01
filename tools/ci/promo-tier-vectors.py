#!/usr/bin/env python3
"""Promotion quantity-tier vectors (D-PROMO-SLAB-01, T1 money). Owner: promotions lane.

Generates contract/fixtures/promo-tier-vectors.json: offers with quantity tiers (percent off, milli-taka per unit, same-SKU free goods), one
sale line each, and the discount the ONE shared calculation must give, computed here with Python integers only (an independent oracle: no
shared code with the Kotlin calculator). The Kotlin device test (android feature-sale PromoTierVectorsTest), the shared calculator test
(shared:rules PromoTierVectorsTest) and the server tests (backend sync PromoTierVectorsServerTest, masterdata AdminOfferTiersTest) all read this one
file, so the phone and the server cannot price a tier differently without a test failing.

Rounding rule (the same on both sides, documented here and in DECISIONS.md D-PROMO-SLAB-01): integer milli-taka only, no floating point.
  line gross   = div_half_up(qty_base x unit_price_mtk, price_per_qty)
  percent      = div_half_up(gross x bp, 10000), ONCE per line, half up
  per unit     = min(qty_base x mtk_per_unit, gross)
  free goods   = times x reward free units, times = qty_base div threshold, reward = the tier's; never more than the bought quantity;
                 valued at the list price, div_half_up(free x unit_price_mtk, price_per_qty)
  a value below 1 milli-taka (a percent or per-unit row) gives no row; a free-goods row of value 0 is still given.
The tier of a line is the ONE with from <= qty_base and (to is null or qty_base <= to): the rate applies to the WHOLE line quantity.

Usage: promo-tier-vectors.py [--write]   (default: --check, exit 1 when the committed file is not what this generates)
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
OUT = ROOT / "contract" / "fixtures" / "promo-tier-vectors.json"
DAY = "2026-12-10"
MAX_QTY = 100_000_000
MAX_MTK = 1_000_000_000_000


def div_half_up(n, d):
    q, r = divmod(n, d)  # n >= 0 here
    return q + 1 if r * 2 >= d else q


def tier_of(tiers, q):
    for t in tiers:
        if q >= t["from_qty_base"] and (t["to_qty_base"] is None or q <= t["to_qty_base"]):
            return t
    return None


def offer(oid, typ, tiers, threshold=None):
    return {
        "id": oid, "offer_version_id": oid * 10, "offer_type": typ, "level": "line", "valid_from": "2026-12-01", "valid_to": "2026-12-31",
        "threshold_qty_base": threshold, "discount_bp": None, "discount_mtk_per_unit": None, "reward_sku_id": 1 if typ == "free_qty" else None,
        "reward_qty_base": None, "qualifying": [], "scope": [], "tiers": tiers,
    }


def tier(frm, to, **benefit):
    return {"from_qty_base": frm, "to_qty_base": to, **{k: benefit.get(k) for k in ("discount_bp", "discount_mtk_per_unit", "reward_qty_base") if k in benefit}}


OFFERS = {
    "pct": offer(1, "pct_discount", [tier(10, 49, discount_bp=100), tier(50, 99, discount_bp=300), tier(100, None, discount_bp=500)]),
    "pct_half": offer(2, "pct_discount", [tier(1, 9, discount_bp=5), tier(10, 19, discount_bp=333), tier(20, None, discount_bp=1250)]),
    "per_unit": offer(3, "amount_per_unit", [tier(20, 39, discount_mtk_per_unit=100), tier(40, 79, discount_mtk_per_unit=250), tier(80, None, discount_mtk_per_unit=400)]),
    "per_unit_cap": offer(4, "amount_per_unit", [tier(1, 4, discount_mtk_per_unit=99_999), tier(5, None, discount_mtk_per_unit=1)]),
    "free": offer(5, "free_qty", [tier(6, 11, reward_qty_base=1), tier(12, 23, reward_qty_base=2), tier(24, None, reward_qty_base=3)], threshold=6),
    "single": offer(6, "pct_discount", [tier(1, None, discount_bp=10_000)]),
}
# (unit_price_mtk, price_per_qty) of the sale line each offer is tried on
PRICES = {"pct": (12_500, 1), "pct_half": (250_000, 20), "per_unit": (12_500, 1), "per_unit_cap": (12_500, 1), "free": (12_500, 1), "single": (777, 1)}


def qtys(o):
    s = {0, 1, 2}
    for t in o["tiers"]:
        for n in (t["from_qty_base"], t["to_qty_base"]):
            if n is not None:
                s.update({n - 1, n, n + 1})
    top = o["tiers"][-1]["from_qty_base"]
    s.update({top * 10, top * 1000, 9_999_999})
    th = o["threshold_qty_base"]
    if th:
        s.update({th - 1, th, th + 1, th * 2, th * 2 + 5})
    return sorted(x for x in s if x >= 0)


def expect(o, price, per, q):
    gross = div_half_up(q * price, per)
    t = tier_of(o["tiers"], q)
    none = {"kind": None, "qty_base": None, "value_mtk": None, "tier_from": None}
    if q < 1 or t is None:
        return none
    if o["offer_type"] == "pct_discount":
        v = div_half_up(gross * t["discount_bp"], 10_000)
        return {"kind": "offer", "qty_base": q, "value_mtk": v, "tier_from": t["from_qty_base"]} if v >= 1 else none
    if o["offer_type"] == "amount_per_unit":
        v = min(q * t["discount_mtk_per_unit"], gross)
        return {"kind": "offer", "qty_base": q, "value_mtk": v, "tier_from": t["from_qty_base"]} if v >= 1 else none
    times = q // o["threshold_qty_base"]
    if times < 1:
        return none
    reward = t["reward_qty_base"]
    free = q if reward > q // times else times * reward
    return {"kind": "free_goods", "qty_base": free, "value_mtk": div_half_up(free * price, per), "tier_from": t["from_qty_base"]}


def invalid(name, typ, threshold, tiers, index, field, code):
    return {"name": name, "offer_type": typ, "threshold_qty_base": threshold, "tiers": tiers, "issue": {"index": index, "field": field, "code": code}}


def bp(f, t, v):
    return tier(f, t, discount_bp=v)


def build():
    cases = []
    for key, o in OFFERS.items():
        price, per = PRICES[key]
        for q in qtys(o):
            cases.append({"name": f"{key}_q{q}", "offer": key, "unit_price_mtk": price, "price_per_qty": per, "qty_base": q, "expect": expect(o, price, per, q)})
    edits = []
    for key, path in (("pct", [49, 50, 99, 100, 49, 9, 10]), ("free", [11, 12, 23, 24, 12, 5, 6]), ("per_unit", [39, 40, 79, 80, 19, 20])):
        o = OFFERS[key]; price, per = PRICES[key]
        edits.append({"name": f"edit_{key}", "offer": key, "unit_price_mtk": price, "price_per_qty": per, "qty_path": path,
                      "expect": [expect(o, price, per, q) for q in path]})
    bad = [
        invalid("empty", "pct_discount", None, [], 0, "tiers", "tiers_empty"),
        invalid("overlap", "pct_discount", None, [bp(10, 50, 100), bp(50, None, 300)], 1, "from_qty_base", "tier_overlap"),
        invalid("gap", "pct_discount", None, [bp(10, 49, 100), bp(51, None, 300)], 1, "from_qty_base", "tier_gap"),
        invalid("not_ascending", "pct_discount", None, [bp(50, 99, 100), bp(10, None, 300)], 1, "from_qty_base", "tiers_not_ascending"),
        invalid("same_from", "pct_discount", None, [bp(10, 49, 100), bp(10, None, 300)], 1, "from_qty_base", "tiers_not_ascending"),
        invalid("last_closed", "pct_discount", None, [bp(10, 49, 100), bp(50, 99, 300)], 1, "to_qty_base", "tier_last_not_open"),
        invalid("open_in_the_middle", "pct_discount", None, [bp(10, None, 100), bp(50, None, 300)], 0, "to_qty_base", "tier_open_not_last"),
        invalid("to_before_from", "pct_discount", None, [bp(10, 9, 100), bp(10, None, 300)], 0, "to_qty_base", "tier_to_before_from"),
        invalid("from_zero", "pct_discount", None, [bp(0, None, 100)], 0, "from_qty_base", "out_of_range"),
        invalid("bp_zero", "pct_discount", None, [bp(1, None, 0)], 0, "discount_bp", "out_of_range"),
        invalid("bp_too_big", "pct_discount", None, [bp(1, None, 10_001)], 0, "discount_bp", "out_of_range"),
        invalid("benefit_missing", "pct_discount", None, [tier(1, None)], 0, "discount_bp", "tier_benefit_required"),
        invalid("wrong_benefit", "pct_discount", None, [tier(1, None, discount_mtk_per_unit=5)], 0, "discount_bp", "tier_benefit_required"),
        invalid("two_benefits", "amount_per_unit", None, [tier(1, None, discount_mtk_per_unit=5, discount_bp=5)], 0, "discount_mtk_per_unit", "tier_benefit_not_applicable"),
        invalid("per_unit_too_big", "amount_per_unit", None, [tier(1, None, discount_mtk_per_unit=MAX_MTK + 1)], 0, "discount_mtk_per_unit", "out_of_range"),
        invalid("threshold_beside_pct_tiers", "pct_discount", 5, [bp(10, None, 100)], 0, "threshold_qty_base", "threshold_not_applicable_with_tiers"),
        invalid("free_needs_threshold", "free_qty", None, [tier(6, None, reward_qty_base=1)], 0, "threshold_qty_base", "threshold_required_with_tiers"),
        invalid("free_reward_over_block", "free_qty", 6, [tier(6, 11, reward_qty_base=1), tier(12, None, reward_qty_base=7)], 1, "reward_qty_base", "exceeds_threshold"),
        invalid("free_first_tier_below_block", "free_qty", 6, [tier(5, None, reward_qty_base=1)], 0, "from_qty_base", "tier_below_threshold"),
        invalid("too_many", "pct_discount", None, [bp(i, i if i < 21 else None, 100) for i in range(1, 22)], 20, "tiers", "tiers_too_many"),
    ]
    return {
        "version": 1,
        "about": "Generated by tools/ci/promo-tier-vectors.py (integer-only Python oracle). Rounding: see the script header. Do not edit by hand.",
        "business_date": DAY, "max_qty_base": MAX_QTY, "max_mtk_per_unit": MAX_MTK,
        "offers": OFFERS, "cases": cases, "edit_sequences": edits, "invalid": bad,
    }


def main():
    text = json.dumps(build(), indent=1, ensure_ascii=False) + "\n"
    if "--write" in sys.argv:
        OUT.write_text(text, encoding="utf-8")
        print(f"wrote {OUT} ({len(text)} bytes)")
        return 0
    if not OUT.is_file() or OUT.read_text(encoding="utf-8") != text:
        print(f"{OUT} is not what this script generates: run it with --write", file=sys.stderr)
        return 1
    print("promo tier vectors are up to date")
    return 0


if __name__ == "__main__":
    sys.exit(main())
