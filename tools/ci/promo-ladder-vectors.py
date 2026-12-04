#!/usr/bin/env python3
"""Promotion LADDER vectors (lane promo-engine-2, D-PROMO2-01..05, T1 money). Owner: promotions lane.

Generates contract/fixtures/promo-ladder-vectors.json: ladder offers in the SERVED shape (the bundle `offers` row with its `rule` member), memos, the day context, and the
promotion rows the ONE shared calculation (shared/rules PromoLadder) must give. Everything here is computed with Python integers only and shares no code with the Kotlin
calculator (an independent oracle). The server test (backend sync PromoLadderVectorsServerTest) reads this file; the phone test reads the same file.

The rule (the same on both sides):
  qualifying lines = sale lines of quantity >= 1 that meet the offer's products; every must_include product must be on one of them
  unit            = each qualifying line (basis line) or all of them (group, day); q = the unit's quantity; day measures q + the outlet's earlier quantity of the day
  below min_qty_base nothing; the measured quantity counts up to max_qty_base
  tier            = the highest tier whose from is reached; above its to: nothing for the LAST tier, else gap_rule (lower_tier | nothing)
  times           = 1 (flat) or measured div block (rate; below 1 nothing)
  benefits x times: cash, free units of a SKU (valued at the list price, div_half_up(qty x unit_price, price_per_qty)), gift pieces (value 0, no memo line);
                    a prize is the entry picked by the draw (SplitMix64 of the memo family UUID, the offer version and the tier), then paid like cash, SKU or gift
  day basis pays the difference to what the earlier quantity earned, per component, never below 0
  cap             = cash is at most limit less the cash the outlet already got today from the same group
  cash is at most what the unit's lines, and the whole memo, still cost
  cash is spread over the unit's lines: floor(cash x payable_i / payable), the milli-taka left go one each to the lines in ascending order that still have room
  in a group the best exclusive ladder applies (largest total value, tie to the lowest offer id), then every additive ladder; groups in order of their lowest offer id
Amounts are integer milli-taka (1 Tk = 1000 mtk); no floating point anywhere.

Usage: promo-ladder-vectors.py [--write]   (default: --check, exit 1 when the committed file is not what this generates)
"""
import hashlib
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
OUT = ROOT / "contract" / "fixtures" / "promo-ladder-vectors.json"
DAY = "2026-12-10"  # a Thursday
MASK = (1 << 64) - 1
GOLDEN = 0x9E3779B97F4A7C15
MAX_FREE = 10_000_000

# ---------------------------------------------------------------------------------------------------------------- synthetic master data
CIG, BIDI, LIGHTER, MATCH = 900, 901, 902, 903
# sku: (variant, brand, category, unit_price_mtk, price_per_qty)
SKUS = {
    101: (11, 1, CIG, 5200, 1), 102: (11, 1, CIG, 5200, 1),      # Black Diamond Advance 10s, 20s
    111: (21, 2, CIG, 6000, 1), 121: (31, 3, CIG, 6000, 1),      # Aris, Avon
    131: (41, 4, CIG, 7000, 1), 132: (42, 4, CIG, 7000, 1), 133: (43, 4, CIG, 9200, 1),  # Maxim R 10s, Maxim B 20s, Maxim Double Burst
    141: (51, 5, BIDI, 400, 1), 142: (52, 5, BIDI, 450, 1),      # bidi
    151: (61, 6, CIG, 6200, 1),                                  # Marise 10s
    161: (71, 7, LIGHTER, 16000, 1),                             # Aster lighter (box of 25)
    171: (81, 8, CIG, 9000, 1), 172: (82, 8, CIG, 9000, 1),      # Supreme FM, Supreme Signature
    181: (91, 9, LIGHTER, 15000, 1),                             # MAX lighter
    191: (95, 10, MATCH, 28000, 1),                              # Flame Box (base unit dozen)
    199: (99, 11, CIG, 5000, 1),                                 # a 5 Tk stick
}
GIFT_POLO, GIFT_FAN, GIFT_MUG, GIFT_PLATE, GIFT_SHIRT = 1, 2, 3, 4, 5


def refs(sku):
    v, b, c, _, _ = SKUS[sku]
    return [("sku", sku), ("variant", v), ("brand", b), ("category", c)]


def div_half_up(n, d):
    q, r = divmod(n, d)
    return q + 1 if r * 2 >= d else q


def gross(sku, qty):
    return div_half_up(qty * SKUS[sku][3], SKUS[sku][4])


def tk(x):
    """Taka (an int, or a decimal string like '2.50') as milli-taka."""
    s = str(x)
    whole, _, frac = s.partition(".")
    return int(whole) * 1000 + int((frac + "000")[:3])


# ---------------------------------------------------------------------------------------------------------------- the draw
def signed(x):
    return x - (1 << 64) if x >= (1 << 63) else x


def mix(x):
    z = (x + GOLDEN) & MASK
    z = ((z ^ (z >> 30)) * 0xBF58476D1CE4E5B9) & MASK
    z = ((z ^ (z >> 27)) * 0x94D049BB133111EB) & MASK
    return z ^ (z >> 31)


def seed_of(uuid_text):
    h = uuid_text.replace("-", "")
    return int(h[:16], 16), int(h[16:], 16)


def pick(hi, lo, version_id, tier_no, weights):
    rot = ((lo << 32) | (lo >> 32)) & MASK
    x = hi ^ rot ^ ((version_id * GOLDEN) & MASK) ^ tier_no
    r = (mix(x) >> 1) % sum(weights)
    run = 0
    for i, w in enumerate(weights):
        run += w
        if r < run:
            return i
    return len(weights) - 1


def uuid_n(n):
    h = hashlib.sha256(("promo-ladder-draw-%d" % n).encode()).hexdigest()[:32]
    h = h[:12] + "4" + h[13:16] + "8" + h[17:]
    return "%s-%s-%s-%s-%s" % (h[:8], h[8:12], h[12:16], h[16:20], h[20:])


# ---------------------------------------------------------------------------------------------------------------- offers
OFFERS = {}
_next = [0]


def cash(amount_tk):
    return {"kind": "cash", "amount_mtk": tk(amount_tk)}


def sku_b(sku, qty):
    return {"kind": "sku", "sku_id": sku, "qty": qty}


def gift(g, qty=1):
    return {"kind": "gift", "gift_id": g, "qty": qty}


def prize(amounts_tk, weights=(75, 21, 4)):
    return {"kind": "prize", "prizes": [{"weight": w, "amount_mtk": tk(a)} for a, w in zip(amounts_tk, weights)]}


def flat(frm, to, *benefits):
    return {"from_qty_base": frm, "to_qty_base": to, "kind": "flat", "block_qty_base": None, "benefits": list(benefits)}


def rate(frm, to, block, *benefits):
    return {"from_qty_base": frm, "to_qty_base": to, "kind": "rate", "block_qty_base": block, "benefits": list(benefits)}


def ladder(key, group, qualifying, tiers, basis="group", stacking="exclusive", min_q=None, max_q=None, gap="lower_tier", must=(), cap_tk=None, label=None):
    _next[0] += 1
    oid = _next[0]
    OFFERS[key] = {
        "id": oid, "offer_version_id": 1000 + oid, "code": "L-%s" % key.upper().replace("_", "-"), "group_code": group, "offer_type": "ladder", "level": "memo",
        "title_en": key.replace("_", " "), "title_bn": None, "valid_from": "2026-12-01", "valid_to": "2026-12-31", "stacking": stacking, "status": "active",
        "qualifying": [{"product_level": l, "product_id": i} for l, i in qualifying], "scope": [],
        "rule": {
            "basis": basis, "min_qty_base": min_q, "max_qty_base": max_q, "gap_rule": gap,
            "must_include": [{"product_level": l, "product_id": i} for l, i in must],
            "cap": None if cap_tk is None else {"limit_mtk": tk(cap_tk)},
            "memo_label_en": label, "memo_label_bn": None, "tiers": tiers,
        },
    }


def per_unit(key, group, qualifying, mtk_per_unit):
    """An OLD-type per-unit line offer flagged additive (pass B)."""
    _next[0] += 1
    oid = _next[0]
    OFFERS[key] = {
        "id": oid, "offer_version_id": 1000 + oid, "code": "A-%s" % key.upper().replace("_", "-"), "group_code": group, "offer_type": "amount_per_unit", "level": "line",
        "title_en": key.replace("_", " "), "title_bn": None, "valid_from": "2026-12-01", "valid_to": "2026-12-31", "stacking": "additive", "status": "active",
        "discount_mtk_per_unit": mtk_per_unit, "qualifying": [{"product_level": l, "product_id": i} for l, i in qualifying], "scope": [],
    }


BDA_TIERS = [(30, 59, 5), (60, 119, 10), (120, 219, 20), (220, 439, 40), (440, 659, 80), (660, 1099, 120), (1100, 1999, 200), (2000, 9999, 365), (10000, None, 1800)]
ladder("bda", "BDA", [("variant", 11)], [flat(f, t, cash(a)) for f, t, a in BDA_TIERS])
ladder("bda_capped", "BDA-CAP", [("variant", 11)], [flat(f, t, cash(a)) for f, t, a in BDA_TIERS], cap_tk=365)
ARIS = [(60, 80, 20), (100, 180, 30), (200, 380, 60), (400, 580, 120), (600, 780, 180), (800, 980, 240), (1000, 1180, 300), (1200, 1380, 360), (1400, 1580, 420), (1600, 1780, 480), (1800, 1980, 540), (2000, None, 600)]
ladder("aris", "ARIS", [("brand", 2)], [flat(f, t, cash(a)) for f, t, a in ARIS])
ladder("aris_gap_nothing", "ARIS-N", [("brand", 2)], [flat(f, t, cash(a)) for f, t, a in ARIS], gap="nothing")
ladder("avon", "AVON", [("brand", 3)], [flat(f, t, cash(a)) for f, t, a in ARIS])
ladder("maxim", "MAXIM", [("brand", 4)], [flat(40, 59, cash(15)), flat(60, 79, cash(25)), flat(80, 99, cash(30)), flat(100, None, cash(40))])
ladder("bidi", "BIDI", [("category", BIDI)], [flat(500, 999, cash(10)), flat(1000, 1499, cash(15)), flat(1500, 1999, cash(20)), flat(2000, 2999, cash(25)), flat(3000, 3499, cash(30)), flat(3500, 4999, cash(50)), flat(5000, 9999, cash(70)), flat(10000, None, cash(100))])
ladder("pair", "PAIR", [("brand", 2), ("brand", 3)], [flat(60, None, cash(20))])
ladder("rate_card", "RC", [("brand", 2), ("brand", 3), ("brand", 4)], [rate(1000, None, 1000, cash(25))], stacking="additive")
ladder("msb", "MSB", [("variant", 61)], [rate(20, None, 20, cash(1))], stacking="additive")
ladder("maxdb_price", "MDB-PI", [("variant", 43)], [rate(20, None, 20, cash("18.40"))], stacking="additive")
ladder("aster_card", "ASTER-RC", [("sku", 161)], [rate(25, None, 25, cash("2.50"))], stacking="additive")
ladder("aster_day", "ASTER-DAY", [("sku", 161)], [rate(25, None, 25, cash(10))], stacking="additive")
ladder("abul", "ABUL", [("variant", 52)], [rate(3000, None, 1000, cash(20))])
ladder("amber", "AMBER", [("variant", 61)], [rate(60, None, 10, cash(2))], max_q=2000)
ladder("green_packs", "GREEN-P", [("variant", 61)], [rate(200, None, 200, sku_b(151, 10))], max_q=3000)
ladder("aster_steps", "ASTER", [("sku", 161)], [rate(25, 49, 25, cash(10)), rate(50, 99, 25, cash(15)), rate(100, None, 25, cash(20))])
ladder("aster_wholesale", "ASTER-W", [("sku", 161)], [rate(200, None, 25, cash(10))])
GREEN = [(210, 419, 10), (420, 629, 20), (630, 839, 30), (840, 1049, 40), (1050, 1249, 50), (1250, 2099, 60), (2100, 3149, 100), (3150, 4199, 150), (4200, None, 200)]
ladder("green_bonus", "GREEN-B", [("variant", 61)], [flat(f, t, sku_b(151, n)) for f, t, n in GREEN])
ladder("supreme_together", "SUPREME", [("variant", 81), ("variant", 82)], [flat(50, None, sku_b(171, 10))], must=[("variant", 81), ("variant", 82)])
ladder("supreme_single", "SUPREME", [("variant", 81)], [flat(50, None, sku_b(171, 10))])
ladder("maxdb_gift", "MDB-G", [("variant", 43)], [flat(60, 99, gift(GIFT_POLO)), flat(100, None, gift(GIFT_FAN))])
ladder("two_gifts", "TWO-G", [("variant", 43)], [flat(100, None, gift(GIFT_FAN), gift(GIFT_POLO))])
ladder("shirt_per_block", "SHIRT", [("variant", 43)], [rate(40, None, 40, gift(GIFT_SHIRT))])
ladder("mugs", "MUGS", [("brand", 8)], [flat(60, 119, gift(GIFT_MUG)), flat(120, None, gift(GIFT_MUG, 2))])
ladder("max_lighter", "MAXL", [("sku", 181)], [flat(25, 49, sku_b(191, 1)), flat(50, None, gift(GIFT_PLATE))])
ladder("magic_box", "MAGIC", [("brand", 4)], [flat(20, 39, prize([5, 10, 15])), flat(40, 59, prize([15, 25, 30])), flat(60, 79, prize([25, 30, 40])), flat(80, 99, prize([30, 40, 50])), rate(100, None, 100, prize([40, 50, 100]))])
ladder("aster_prize", "ASTER-P", [("sku", 161)], [flat(25, None, prize([10, 20, 30], (36, 46, 18)))])
ladder("goods_prize", "GOODS-P", [("variant", 61)], [flat(20, None, {"kind": "prize", "prizes": [{"weight": 50, "sku_id": 151, "qty": 10}, {"weight": 30, "gift_id": GIFT_MUG, "qty": 1}, {"weight": 20, "amount_mtk": tk(5)}]})])
ladder("super_star", "SS", [("category", CIG)], [flat(100, 149, cash(500)), flat(150, 249, cash(750)), flat(250, 399, cash(1250)), flat(400, 499, cash(2000)), flat(500, None, cash(2500))], label="SS Reward")
ladder("day_goods", "DAY-G", [("variant", 61)], [rate(20000, None, 10000, sku_b(151, 400))], basis="day")
ladder("day_cash", "DAY-C", [("variant", 61)], [rate(20000, None, 10000, cash(1550))], basis="day")
ladder("line_basis", "LINE", [("brand", 4)], [flat(40, None, cash(15))], basis="line")
ladder("closed_top", "CLOSED", [("brand", 2)], [flat(60, 99, cash(20)), flat(100, 199, cash(30))])
ladder("min_ladder", "MINL", [("brand", 2)], [flat(10, None, cash(5))], min_q=50)
ladder("big_small", "EXCL", [("brand", 3)], [flat(10, None, cash(5))])
ladder("big_large", "EXCL", [("brand", 3)], [flat(10, None, cash(9))])
ladder("big_tie", "EXCL", [("brand", 3)], [flat(10, None, cash(9))])
per_unit("old_additive", "OLD-A", [("brand", 3)], 100)

# ---------------------------------------------------------------------------------------------------------------- the oracle


def outcome(o, measured, seed):
    s = o["rule"]
    if s["min_qty_base"] is not None and measured < s["min_qty_base"]:
        return None
    m = min(measured, s["max_qty_base"]) if s["max_qty_base"] is not None else measured
    idx = -1
    for i, t in enumerate(s["tiers"]):
        if t["from_qty_base"] <= m:
            idx = i
    if idx < 0:
        return None
    t = s["tiers"][idx]
    if t["to_qty_base"] is not None and m > t["to_qty_base"] and (idx == len(s["tiers"]) - 1 or s["gap_rule"] == "nothing"):
        return None
    times = 1 if t["kind"] == "flat" else m // t["block_qty_base"]
    if times < 1:
        return None
    tier_no = idx + 1
    out = {"tier_no": tier_no, "cash": 0, "cash_prize": None, "goods": []}
    for b in t["benefits"]:
        if b["kind"] == "cash":
            out["cash"] += times * b["amount_mtk"]
        elif b["kind"] == "sku":
            out["goods"].append(("sku", b["sku_id"], times * b["qty"], None))
        elif b["kind"] == "gift":
            out["goods"].append(("gift", b["gift_id"], times * b["qty"], None))
        elif seed is not None:
            hi, lo = seed_of(seed)
            n = pick(hi, lo, o["offer_version_id"], tier_no, [p["weight"] for p in b["prizes"]])
            p = b["prizes"][n]
            if "amount_mtk" in p:
                out["cash"] += times * p["amount_mtk"]
                out["cash_prize"] = n + 1
            elif "sku_id" in p:
                out["goods"].append(("sku", p["sku_id"], times * p["qty"], n + 1))
            else:
                out["goods"].append(("gift", p["gift_id"], times * p["qty"], n + 1))
    return out


def qualifies(o, sku):
    q = [(x["product_level"], x["product_id"]) for x in o["qualifying"]]
    return not q or any(r in q for r in refs(sku))


def row(line_index, o, kind, sku, qty, value, basis, tier_no=None, prize_no=None, gift_id=None, prior_qty=None, prior_value=None, unit_price=None, per=None):
    return {"line_index": line_index, "offer_id": o["id"], "offer_version_id": o["offer_version_id"], "kind": kind, "sku_id": sku, "gift_id": gift_id, "qty_base": qty,
            "value_mtk": value, "basis_qty_base": basis, "tier_no": tier_no, "prize_no": prize_no, "prior_qty_base": prior_qty, "prior_value_mtk": prior_value,
            "unit_price_mtk": unit_price, "price_per_qty": per}


def ladder_rows(o, lines, applied, seed, day_prior, cap_prior_map):
    s = o["rule"]
    idx = [i for i, (sku, qty) in enumerate(lines) if qty >= 1 and qualifies(o, sku)]
    if not idx:
        return []
    for m in s["must_include"]:
        ref = (m["product_level"], m["product_id"])
        if not any(ref in refs(lines[i][0]) for i in idx):
            return []
    units = [[i] for i in idx] if s["basis"] == "line" else [idx]
    capped = s["cap"] is not None
    cap_prior = max(0, cap_prior_map.get(o["group_code"], 0)) if capped else None
    cap_left = max(0, s["cap"]["limit_mtk"] - cap_prior) if capped else None
    prior = max(0, day_prior.get(o["offer_version_id"], 0)) if s["basis"] == "day" else None
    mine = []
    for unit in units:
        q = sum(lines[i][1] for i in unit)
        now = outcome(o, q + (prior or 0), seed)
        if now is None:
            continue
        before = outcome(o, prior, seed) if prior else None
        c = max(0, now["cash"] - (before["cash"] if before else 0))
        goods = []
        for kind, gid, qty, pz in now["goods"]:
            had = sum(x[2] for x in before["goods"] if x[0] == kind and x[1] == gid) if before else 0
            if qty - had >= 1:
                goods.append((kind, gid, qty - had, pz))
        if capped:
            c = min(c, cap_left)
        seen = applied + mine
        payable = [max(0, gross(*lines[i]) - sum(r["value_mtk"] for r in seen if r["kind"] == "offer" and r["line_index"] == i)) for i in unit]
        unit_payable = sum(payable)
        memo_room = max(0, sum(gross(*l) for l in lines) - sum(r["value_mtk"] for r in seen if r["kind"] == "offer"))
        c = min(c, unit_payable, memo_room)
        if c >= 1:
            share = [c * p // unit_payable for p in payable]
            left = c - sum(share)
            while left > 0:
                for n in range(len(unit)):
                    if left > 0 and share[n] < payable[n]:
                        share[n] += 1
                        left -= 1
            for n, i in enumerate(unit):
                if share[n] >= 1:
                    mine.append(row(i, o, "offer", lines[i][0], lines[i][1], share[n], q, now["tier_no"], now["cash_prize"], None, prior, cap_prior))
            if capped:
                cap_left -= c
        for kind, gid, qty, pz in goods:
            if qty > MAX_FREE:
                continue
            if kind == "sku":
                mine.append(row(unit[0], o, "free_goods", gid, qty, gross(gid, qty), q, now["tier_no"], pz, None, prior, cap_prior, SKUS[gid][3], SKUS[gid][4]))
            else:
                mine.append(row(unit[0], o, "free_goods", None, qty, 0, q, now["tier_no"], pz, gid, prior, cap_prior))
    return mine


def apply(keys, lines, seed=None, day_prior=None, cap_prior=None):
    offers = sorted((OFFERS[k] for k in keys), key=lambda o: (o["id"], o["offer_version_id"]))
    out = []
    # pass B: old-type per-unit line offers flagged additive
    for i, (sku, qty) in enumerate(lines):
        for o in offers:
            if o["offer_type"] != "amount_per_unit" or not qualifies(o, sku) or qty < 1:
                continue
            taken = sum(r["value_mtk"] for r in out if r["kind"] == "offer" and r["line_index"] == i)
            v = min(min(qty * o["discount_mtk_per_unit"], gross(sku, qty)), max(0, gross(sku, qty) - taken))
            if v >= 1:
                out.append(row(i, o, "offer", sku, qty, v, qty))
    # pass C: ladders by group
    ladders = [o for o in offers if o["offer_type"] == "ladder"]
    groups = {}
    for o in ladders:
        groups.setdefault(o["group_code"], []).append(o)
    for g in sorted(groups.values(), key=lambda g: min(o["id"] for o in g)):
        best, best_value = None, -1
        for o in g:
            if o["stacking"] == "additive":
                continue
            r = ladder_rows(o, lines, list(out), seed, day_prior or {}, cap_prior or {})
            if not r:
                continue
            v = sum(x["value_mtk"] for x in r)
            if v > best_value:
                best, best_value = r, v
        if best:
            out += best
        for o in g:
            if o["stacking"] == "additive":
                out += ladder_rows(o, lines, list(out), seed, day_prior or {}, cap_prior or {})
    return out


CASES = []


def case(name, keys, lines, want_cash_tk=None, want_free=None, seed=None, day_prior=None, cap_prior=None):
    """want_cash_tk and want_free are the proof cells of the lane spec: the oracle must give exactly them, or this script fails (a second, hand-written check of the oracle)."""
    dp = {OFFERS[k]["offer_version_id"]: v for k, v in (day_prior or {}).items()}
    rows = apply(keys, lines, seed, dp, cap_prior)
    got_cash = sum(r["value_mtk"] for r in rows if r["kind"] == "offer")
    if want_cash_tk is not None and got_cash != tk(want_cash_tk):
        raise SystemExit("case %s: the oracle gives %d mtk cash, the spec says %s Tk" % (name, got_cash, want_cash_tk))
    got_free = sorted((("gift", r["gift_id"]) if r["gift_id"] is not None else ("sku", r["sku_id"])) + (r["qty_base"],) for r in rows if r["kind"] == "free_goods")
    if want_free is not None and got_free != sorted(want_free):
        raise SystemExit("case %s: the oracle gives free %s, the spec says %s" % (name, got_free, sorted(want_free)))
    if sum(r["value_mtk"] for r in rows if r["kind"] == "offer") > sum(gross(*l) for l in lines):
        raise SystemExit("case %s: discounted below zero" % name)
    CASES.append({
        "name": name, "offers": list(keys), "lines": [{"sku_id": s, "qty_base": q, "gross_mtk": gross(s, q)} for s, q in lines], "seed": seed,
        "day_prior_qty": {str(k): v for k, v in dp.items()}, "cap_prior_mtk": cap_prior or {}, "expect": rows,
    })
    return rows


def build_cases():
    # R1 / catalogue A: highest slab reached, once (Black Diamond Advance)
    for q, want in [(10, 0), (20, 0), (220, 40), (240, 40), (400, 40), (420, 40), (3000, 365), (4000, 365), (10000, 1800)]:
        case("bda_%d" % q, ["bda"], [(101, q)], want)
    r = case("bda_spread_100_120", ["bda"], [(101, 100), (102, 120)], 40)
    assert [x["value_mtk"] for x in r] == [18182, 21818], r
    # band ladder with gaps (Aris), the hole at 90, and two ladders on one memo
    for q, want in [(60, 20), (80, 20), (90, 20), (100, 30), (380, 60), (2500, 600), (50, 0)]:
        case("aris_%d" % q, ["aris"], [(111, q)], want)
    case("aris_gap_nothing_90", ["aris_gap_nothing"], [(111, 90)], 0)
    case("aris_gap_nothing_100", ["aris_gap_nothing"], [(111, 100)], 30)
    case("aris_and_avon_both_pay", ["aris", "avon"], [(111, 100), (121, 200)], 90)
    case("maxim_family_two_skus", ["maxim"], [(131, 20), (132, 40)], 25)
    case("bidi_category_504", ["bidi"], [(141, 504)], 10)
    case("bidi_category_499", ["bidi"], [(141, 499)], 0)
    case("pair_two_brands_reach_60", ["pair"], [(111, 40), (121, 20)], 20)
    # cash per whole block
    for q, want in [(999, 0), (1500, 25), (2000, 50)]:
        case("rate_card_%d" % q, ["rate_card"], [(131, q)], want)
    for q, want in [(20, 1), (30, 1), (40, 2), (100, 5), (200, 10)]:
        case("msb_%d" % q, ["msb"], [(151, q)], want)
    case("maxdb_price_30", ["maxdb_price"], [(133, 30)], "18.40")
    case("maxdb_price_40", ["maxdb_price"], [(133, 40)], "36.80")
    for q, want in [(25, "2.50"), (30, "2.50"), (75, "7.50"), (300, 30)]:
        case("aster_card_%d" % q, ["aster_card"], [(161, q)], want)
    # minimum then blocks
    for q, want in [(2900, 0), (3000, 60), (3500, 60), (4000, 80)]:
        case("abul_%d" % q, ["abul"], [(142, q)], want)
    # range then block
    for q, want in [(50, 0), (60, 12), (2000, 400), (2500, 400)]:
        case("amber_%d" % q, ["amber"], [(151, q)], want)
    case("green_packs_400", ["green_packs"], [(151, 400)], 0, [("sku", 151, 20)])
    case("green_packs_3400", ["green_packs"], [(151, 3400)], 0, [("sku", 151, 150)])
    # per-box rate by step
    for q, want in [(25, 10), (30, 10), (50, 30), (75, 45), (100, 80), (300, 240)]:
        case("aster_steps_%d" % q, ["aster_steps"], [(161, q)], want)
    case("aster_wholesale_200", ["aster_wholesale"], [(161, 200)], 80)
    case("aster_wholesale_199", ["aster_wholesale"], [(161, 199)], 0)
    # two additive offers add up (R5)
    for boxes, want in [(1, "12.50"), (2, 25), (12, 150)]:
        case("aster_card_plus_day_%d_boxes" % boxes, ["aster_card", "aster_day"], [(161, 25 * boxes)], want)
    # bonus goods at fixed points
    for q, n in [(210, 10), (1100, 50), (1250, 60)]:
        case("green_bonus_%d" % q, ["green_bonus"], [(151, q)], 0, [("sku", 151, n)])
    case("green_bonus_209", ["green_bonus"], [(151, 209)], 0, [])
    # A and B together
    case("supreme_together_30_20", ["supreme_together", "supreme_single"], [(171, 30), (172, 20)], 0, [("sku", 171, 10)])
    case("supreme_fm_alone_50", ["supreme_together", "supreme_single"], [(171, 50)], 0, [("sku", 171, 10)])
    case("supreme_together_needs_both", ["supreme_together"], [(171, 50)], 0, [])
    # gifts
    for q, g in [(60, GIFT_POLO), (99, GIFT_POLO), (120, GIFT_FAN)]:
        case("maxdb_gift_%d" % q, ["maxdb_gift"], [(133, q)], 0, [("gift", g, 1)])
    case("maxdb_gift_59", ["maxdb_gift"], [(133, 59)], 0, [])
    case("two_gifts_in_one_step", ["two_gifts"], [(133, 100)], 0, [("gift", GIFT_FAN, 1), ("gift", GIFT_POLO, 1)])
    case("shirt_per_block_80", ["shirt_per_block"], [(133, 80)], 0, [("gift", GIFT_SHIRT, 2)])
    case("mugs_130", ["mugs"], [(171, 130)], 0, [("gift", GIFT_MUG, 2)])
    case("max_lighter_25_free_match", ["max_lighter"], [(181, 25)], 0, [("sku", 191, 1)])
    case("max_lighter_50_plate", ["max_lighter"], [(181, 50)], 0, [("gift", GIFT_PLATE, 1)])
    # prizes: every entry of the step is reached with some seed; the same seed gives the same prize after an edit of the quantity inside the tier
    seen = {}
    n = 0
    while len(seen) < 3:
        u = uuid_n(n)
        n += 1
        p = pick(*seed_of(u), OFFERS["magic_box"]["offer_version_id"], 5, [75, 21, 4])
        seen.setdefault(p, u)
    for p, want in [(0, 80), (1, 100), (2, 200)]:
        r = case("magic_box_250_prize_%d" % (p + 1), ["magic_box"], [(131, 250)], want, seed=seen[p])
        assert all(x["prize_no"] == p + 1 and x["tier_no"] == 5 for x in r)
    a = case("magic_box_edit_before", ["magic_box"], [(131, 20)], seed=uuid_n(7))
    b = case("magic_box_edit_after", ["magic_box"], [(131, 30)], seed=uuid_n(7))
    assert a[0]["prize_no"] == b[0]["prize_no"] and a[0]["value_mtk"] == b[0]["value_mtk"]
    case("magic_box_no_seed_gives_nothing", ["magic_box"], [(131, 250)], 0)
    case("aster_prize_one_box", ["aster_prize"], [(161, 25)], seed=uuid_n(11))
    for k in range(20, 26):
        case("goods_prize_seed_%d" % k, ["goods_prize"], [(151, 20)], seed=uuid_n(k))
    # reward pay-out with a memo label; never below zero
    for q, want in [(100, 500), (149, 500), (150, 750), (600, 2500)]:
        case("super_star_%d" % q, ["super_star"], [(131, q)], want)
    case("super_star_never_below_zero", ["super_star"], [(199, 100)], 500)
    # day total
    case("day_goods_first_memo", ["day_goods"], [(151, 12000)], 0, [])
    case("day_goods_second_memo", ["day_goods"], [(151, 9000)], 0, [("sku", 151, 800)], day_prior={"day_goods": 12000})
    case("day_goods_third_memo", ["day_goods"], [(151, 10000)], 0, [("sku", 151, 400)], day_prior={"day_goods": 21000})
    case("day_cash_second_memo", ["day_cash"], [(151, 9000)], 3100, day_prior={"day_cash": 12000})
    case("day_cash_third_memo", ["day_cash"], [(151, 10000)], 1550, day_prior={"day_cash": 21000})
    # daily cap (G-25, off unless the ladder carries a cap)
    case("cap_first_220", ["bda_capped"], [(101, 220)], 40)
    case("cap_then_2000", ["bda_capped"], [(101, 2000)], 325, cap_prior={"BDA-CAP": tk(40)})
    case("cap_660_then_3340", ["bda_capped"], [(101, 3340)], 245, cap_prior={"BDA-CAP": tk(120)})
    case("cap_1100_then_1100", ["bda_capped"], [(101, 1100)], 165, cap_prior={"BDA-CAP": tk(200)})
    case("cap_used_up", ["bda_capped"], [(101, 220)], 0, cap_prior={"BDA-CAP": tk(365)})
    case("cap_off_pays_in_full", ["bda"], [(101, 2000)], 365, cap_prior={"BDA": tk(40)})
    # basis line, closed top, minimum, exclusive competition in one group, an old-type additive offer under a ladder
    case("line_basis_each_line", ["line_basis"], [(131, 40), (132, 39), (132, 0)], 15)
    case("line_basis_two_lines", ["line_basis"], [(131, 40), (132, 50)], 30)
    case("closed_top_above_gives_nothing", ["closed_top"], [(111, 200)], 0)
    case("closed_top_inside", ["closed_top"], [(111, 199)], 30)
    case("min_ladder_below", ["min_ladder"], [(111, 49)], 0)
    case("min_ladder_at", ["min_ladder"], [(111, 50)], 5)
    r = case("exclusive_group_largest_wins_tie_lowest_id", ["big_small", "big_large", "big_tie"], [(121, 10)], 9)
    assert [x["offer_id"] for x in r] == [OFFERS["big_large"]["id"]]
    case("old_additive_under_a_ladder", ["old_additive", "avon"], [(121, 100)], 40)
    case("ladder_capped_by_what_the_line_still_costs", ["old_additive", "super_star"], [(199, 100)], 500)


def build_draws():
    out = []
    for n in range(40):
        u = uuid_n(n)
        w = [[75, 21, 4], [36, 46, 18], [1, 1], [10000, 1, 1, 1, 1, 1]][n % 4]
        out.append({"seed": u, "offer_version_id": 1000 + n * 37, "tier_no": 1 + n % 5, "weights": w, "pick": pick(*seed_of(u), 1000 + n * 37, 1 + n % 5, w)})
    counts = [0, 0, 0]
    for n in range(10000):
        counts[pick(*seed_of(uuid_n(n)), 1028, 1, [75, 21, 4])] += 1
    for got, want in zip(counts, (7500, 2100, 400)):
        if abs(got - want) > 150:
            raise SystemExit("draw distribution %s is more than 1.5 points off 75/21/4" % counts)
    return out, {"count": 10000, "seed_rule": "the first 16 bytes of SHA-256('promo-ladder-draw-<n>') with the UUID v4 version and variant nibbles set, n from 0", "offer_version_id": 1028, "tier_no": 1, "weights": [75, 21, 4], "picks": counts}


def build_invalid():
    def scheme(tiers, **kw):
        s = {"basis": "group", "min_qty_base": None, "max_qty_base": None, "gap_rule": "lower_tier", "must_include": [], "cap": None, "memo_label_en": None, "memo_label_bn": None, "tiers": tiers}
        s.update(kw)
        return s

    def bad(name, rule, index, field, code, qualifying=()):
        return {"name": name, "qualifying": [{"product_level": l, "product_id": i} for l, i in qualifying], "rule": rule, "index": index, "field": field, "code": code}

    return [
        bad("no_tiers", scheme([]), -1, "tiers", "tiers_empty"),
        bad("too_many_tiers", scheme([flat(i, i, cash(1)) for i in range(1, 22)]), -1, "tiers", "tiers_too_many"),
        bad("not_ascending", scheme([flat(100, 199, cash(1)), flat(50, 60, cash(1))]), 1, "from_qty_base", "tiers_not_ascending"),
        bad("overlap", scheme([flat(10, 50, cash(1)), flat(50, None, cash(2))]), 1, "from_qty_base", "tier_overlap"),
        bad("open_tier_not_last", scheme([flat(10, None, cash(1)), flat(50, None, cash(2))]), 0, "to_qty_base", "tier_open_not_last"),
        bad("to_before_from", scheme([flat(10, 5, cash(1))]), 0, "to_qty_base", "tier_to_before_from"),
        bad("rate_without_block", scheme([{"from_qty_base": 10, "to_qty_base": None, "kind": "rate", "block_qty_base": None, "benefits": [cash(1)]}]), 0, "block_qty_base", "block_required"),
        bad("flat_with_block", scheme([{"from_qty_base": 10, "to_qty_base": None, "kind": "flat", "block_qty_base": 10, "benefits": [cash(1)]}]), 0, "block_qty_base", "block_not_applicable"),
        bad("no_benefit", scheme([flat(10, None)]), 0, "benefits", "benefit_required"),
        bad("four_benefits", scheme([flat(10, None, cash(1), gift(1), gift(2), gift(3))]), 0, "benefits", "benefit_too_many"),
        bad("two_cash", scheme([flat(10, None, cash(1), cash(2))]), 0, "benefits", "benefit_too_many"),
        bad("cash_with_a_sku", scheme([flat(10, None, {"kind": "cash", "amount_mtk": 1000, "sku_id": 5})]), 0, "benefits", "benefit_shape"),
        bad("one_prize_only", scheme([flat(10, None, {"kind": "prize", "prizes": [{"weight": 1, "amount_mtk": 1000}]})]), 0, "benefits", "prize_too_few"),
        bad("seven_prizes", scheme([flat(10, None, {"kind": "prize", "prizes": [{"weight": 1, "amount_mtk": 1000}] * 7})]), 0, "benefits", "prize_too_many"),
        bad("prize_weight_zero", scheme([flat(10, None, {"kind": "prize", "prizes": [{"weight": 0, "amount_mtk": 1000}, {"weight": 1, "amount_mtk": 1000}]})]), 0, "benefits", "prize_weight"),
        bad("prize_entry_two_kinds", scheme([flat(10, None, {"kind": "prize", "prizes": [{"weight": 1, "amount_mtk": 1000, "gift_id": 1, "qty": 1}, {"weight": 1, "amount_mtk": 1000}]})]), 0, "benefits", "benefit_shape"),
        bad("prize_on_a_day_total", scheme([flat(10, None, prize([1, 2, 3]))], basis="day"), 0, "benefits", "benefit_shape"),
        bad("must_include_not_qualifying", scheme([flat(10, None, cash(1))], must_include=[{"product_level": "variant", "product_id": 82}]), -1, "must_include", "must_include_not_qualifying", [("variant", 81)]),
        bad("cap_without_cash", scheme([flat(10, None, gift(1))], cap={"limit_mtk": 1000}), -1, "cap", "cap_needs_cash"),
        bad("max_below_min", scheme([flat(10, None, cash(1))], min_qty_base=100, max_qty_base=50), -1, "max_qty_base", "out_of_range"),
        bad("from_zero", scheme([flat(0, None, cash(1))]), 0, "from_qty_base", "out_of_range"),
    ]


def build():
    build_cases()
    draws, dist = build_draws()
    return {
        "version": 1,
        "about": "Generated by tools/ci/promo-ladder-vectors.py (integer-only Python oracle). The rule is in the script header. Do not edit by hand.",
        "business_date": DAY,
        "skus": {str(s): {"refs": [{"product_level": l, "product_id": i} for l, i in refs(s)], "unit_price_mtk": SKUS[s][3], "price_per_qty": SKUS[s][4]} for s in sorted(SKUS)},
        "offers": OFFERS, "cases": CASES, "draws": draws, "draw_distribution": dist, "invalid": build_invalid(),
    }


def main():
    text = json.dumps(build(), indent=1, ensure_ascii=False) + "\n"
    if "--write" in sys.argv:
        OUT.write_text(text, encoding="utf-8", newline="\n")
        print(f"wrote {OUT} ({len(text)} bytes, {len(CASES)} cases)")
        return 0
    if not OUT.is_file() or OUT.read_text(encoding="utf-8") != text:
        print(f"{OUT} is not what this script generates: run it with --write", file=sys.stderr)
        return 1
    print("promo ladder vectors are up to date")
    return 0


if __name__ == "__main__":
    sys.exit(main())
