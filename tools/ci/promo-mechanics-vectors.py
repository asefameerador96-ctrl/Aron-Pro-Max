#!/usr/bin/env python3
"""Promotion mechanics vectors (D-PROMO-MECH-01, T1 money). Owner: promo-mechanics lane.

Generates contract/fixtures/promo-mechanics-vectors.json: offers of the mechanics added after quantity tiers (cross-SKU free goods; later sections hold the
other mechanics), sale lines, and the rows the ONE shared calculation must give, computed here with Python integers only (an independent oracle: no shared
code with the Kotlin calculator). The Kotlin tests read this one file: shared:rules PromoMechanicsVectorsTest (the calculation), android feature-sale
PromoMechanicsVectorsTest (the phone: the offers are read the way the phone reads the bundle) and backend sync PromoMechanicsVectorsServerTest (the server: the
offers are built from the table members the way the server builds them). The phone and the server cannot price a mechanic differently without a test failing.
The tier vectors (promo-tier-vectors.json) are unchanged and keep passing.

Rounding rule (the same on both sides, D-PROMO-MECH-01 and D-PROMO-SLAB-01): integer milli-taka only, no floating point.
  line gross   = div_half_up(qty_base x unit_price_mtk, price_per_qty)
  free goods   = times x reward free units, times = qty_base div threshold, reward = the flat one or the one of the tier the bought quantity falls in.
                 Same SKU: never more than the bought quantity. Cross-SKU (buy A, get B): the free units are another pack, so the bought quantity is no
                 bound; the bound is the memo line limit (10,000,000 base units): above it the offer gives nothing.
                 Valued at the list price of the REWARD SKU, div_half_up(free x unit_price_mtk, price_per_qty); a reward SKU with no price gives nothing;
                 a price of 0 still gives the free units (a row of value 0).
  A cross-SKU offer needs the `cross_sku` flag: without it a line of another SKU than the reward earns nothing (the rule of every offer made before 1.36.0).
  At most one offer per line: the largest value wins, a tie goes to the lowest offer id.
  Stacking: an offer flagged `stacking: stackable` (percent or per-unit type only) can apply together with another stackable one ON ONE LINE: the best stackable PERCENT offer
                 takes its percent of the line gross, then the best stackable PER-UNIT offer takes min(qty x mtk_per_unit, what is left of the gross) off what is left. The pair applies
                 only when its total is STRICTLY more than the best single offer (any offer, exclusive or free goods); otherwise the single one applies as before. Two rows, one per offer.
                 A memo-level offer never stacks on a line; an `exclusive` offer (the default) never stacks.
  Free goods beside cash (1.51.0, D-MONEY-01, the vendor's rule: several offers run on one product and all add up): a STACKABLE free-goods offer gives its free units IN ADDITION to the stackable cash
                 rows of the line (the pair, else the best single stackable percent or per-unit offer). Row order: percent, per-unit, free goods. The bundle applies when its total value
                 (the cash rows plus the free goods' list value) is STRICTLY more than the best NON-stackable offer of the line; otherwise the rule above applies unchanged. A stackable free-goods offer with no
                 stackable cash offer on the line behaves as before (one row).
  Entire Memo (level `memo`): after the line offers, at most ONE memo-level offer per memo. The qualifying SALE lines (the offer's products, every line when none are listed;
                 a free line never counts) give the memo quantity (sum of qty_base) and the memo value (sum of gross, before any offer). The offer applies when
                 qty >= threshold_qty_base (if set) and value >= min_memo_value_mtk (if set); at least one is set, when both are set both must hold.
                 payable = value - the line OFFER values already applied to those lines (never below 0);
                 percent  = min(div_half_up(payable x bp, 10000), payable), once;   amount = min(discount_mtk_per_unit, payable) (at memo level this member is the amount off the memo);
                 a value below 1 gives no row. The row has no line and no SKU (line_index -1, sku_id null), qty_base = the memo quantity. The largest value wins, a tie the lowest offer id.

  Combo (D-PROMO-COMBO-01, level `memo`, `combo` = list of {sku_id, qty_base}, 2 to 10 items, one per SKU): a memo-level offer that needs EVERY item bought in the same memo. The SALE lines of an
                 item's SKU (a free line never counts) give its bought quantity; complete sets = min over the items of floor(bought / needed); fewer than 1 gives nothing (a partial set earns nothing).
                 Sets applied = 1 by default; with `per_set` = min(complete sets, max_sets). The benefit is taken after the line offers and, like Entire Memo, competes for the ONE memo-level slot
                 (largest value, a tie the lowest offer id):
                 base     = sum over the items of div_half_up(payable_item x sets x needed, bought_item) (the combo units' share of the item's lines' gross less the line OFFER rows on them; the share is
                            the payable itself when the units are all the bought quantity);
                 percent  = min(div_half_up(base x bp, 10000), base), once;   amount = min(discount_mtk_per_unit x sets, base) (the member is the whole amount off PER SET);
                 free goods = sets x reward_qty_base of the reward SKU at ITS list price (no price: nothing; above the memo line limit 10,000,000: nothing; a price of 0 still gives the units).
                 A percent or amount row is memo-level (line_index -1, sku_id null, qty_base = the combo units = sets x the sum of the needed quantities). A free-goods row has line_index = the first
                 line (lowest index) of any item, sku_id = the reward SKU, qty_base = the free units, and the reward price; its value competes for the memo slot like any other.
                 The memo-level rows come last in the list.

Usage: promo-mechanics-vectors.py [--write]   (default: --check, exit 1 when the committed file is not what this generates)
"""
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
OUT = ROOT / "contract" / "fixtures" / "promo-mechanics-vectors.json"
DAY = "2026-12-10"
MAX_FREE = 10_000_000


def div_half_up(n, d):
    q, r = divmod(n, d)  # n >= 0 here
    return q + 1 if r * 2 >= d else q


def tier_of(tiers, q):
    for t in tiers:
        if q >= t["from_qty_base"] and (t["to_qty_base"] is None or q <= t["to_qty_base"]):
            return t
    return None


def ci(sku, q):
    return {"sku_id": sku, "qty_base": q}


def offer(oid, typ, **kw):
    o = {
        "id": oid, "offer_version_id": oid * 10, "offer_type": typ, "level": "line", "valid_from": "2026-12-01", "valid_to": "2026-12-31",
        "threshold_qty_base": None, "discount_bp": None, "discount_mtk_per_unit": None, "reward_sku_id": None, "reward_qty_base": None,
        "qualifying": [], "scope": [], "tiers": [], "cross_sku": False, "min_memo_value_mtk": None, "stacking": "exclusive",
        "combo": [], "per_set": False, "max_sets": None,
    }
    o.update(kw)
    return o


def tier(frm, to, reward):
    return {"from_qty_base": frm, "to_qty_base": to, "reward_qty_base": reward}


# SKU prices (unit_price_mtk, price_per_qty). Sku 1 and 2 are cigarette packs priced per stick, sku 3 per 20, sku 4 is free of charge, sku 9 has NO price.
PRICES = {1: (12_500, 1), 2: (80_000, 20), 3: (250_000, 20), 4: (0, 1)}

OFFERS = {
    # buy 20 of sku 1 (a pack of 20), get 10 of sku 2 free, repeating
    "cross_flat": offer(1, "free_qty", threshold_qty_base=20, reward_sku_id=2, reward_qty_base=10, cross_sku=True, qualifying=[{"product_level": "sku", "product_id": 1}]),
    # the free units may exceed the bought block (another pack): buy 10, get 40 free
    "cross_big": offer(2, "free_qty", threshold_qty_base=10, reward_sku_id=3, reward_qty_base=40, cross_sku=True, qualifying=[{"product_level": "sku", "product_id": 1}]),
    # tiered: 20-39 gives 10 per block, 40 and more gives 25 per block
    "cross_tiers": offer(3, "free_qty", threshold_qty_base=20, reward_sku_id=2, cross_sku=True, qualifying=[{"product_level": "sku", "product_id": 1}],
                         tiers=[tier(20, 39, 10), tier(40, None, 25)]),
    # reward is free of charge: the units are given and the row is worth 0
    "cross_free_sku": offer(4, "free_qty", threshold_qty_base=20, reward_sku_id=4, reward_qty_base=5, cross_sku=True, qualifying=[{"product_level": "sku", "product_id": 1}]),
    # reward has no price: the offer gives nothing
    "cross_no_price": offer(5, "free_qty", threshold_qty_base=20, reward_sku_id=9, reward_qty_base=5, cross_sku=True, qualifying=[{"product_level": "sku", "product_id": 1}]),
    # NOT flagged cross: the reward is another SKU, so a line of sku 1 earns nothing (the pre-1.36.0 rule)
    "not_flagged": offer(6, "free_qty", threshold_qty_base=20, reward_sku_id=2, reward_qty_base=10, qualifying=[{"product_level": "sku", "product_id": 1}]),
    # flagged cross but the reward is the bought SKU itself: the same-SKU rule (never more free than bought)
    "cross_self": offer(7, "free_qty", threshold_qty_base=20, reward_sku_id=1, reward_qty_base=30, cross_sku=True),
    # a percent offer to compete with: the best value wins
    "pct10": offer(8, "pct_discount", discount_bp=1000, qualifying=[{"product_level": "sku", "product_id": 1}]),
    # stackable offers on sku 1 (a percent and a per-unit one stack on one line; the exclusive one and the free goods never do)
    "st_pct5": offer(21, "pct_discount", discount_bp=500, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    "st_pct10": offer(22, "pct_discount", discount_bp=1000, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    "st_amt": offer(23, "amount_per_unit", discount_mtk_per_unit=100, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    "st_amt_big": offer(24, "amount_per_unit", discount_mtk_per_unit=20_000, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    "ex_pct20": offer(25, "pct_discount", discount_bp=2000, qualifying=[{"product_level": "sku", "product_id": 1}]),
    "st_free": offer(26, "free_qty", threshold_qty_base=20, reward_qty_base=2, reward_sku_id=1, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    "st_free_big": offer(29, "free_qty", threshold_qty_base=20, reward_qty_base=10, reward_sku_id=1, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    "ex_free": offer(28, "free_qty", threshold_qty_base=20, reward_qty_base=2, reward_sku_id=1, qualifying=[{"product_level": "sku", "product_id": 1}]),
    "st_amt_gt": offer(27, "amount_per_unit", discount_mtk_per_unit=300, threshold_qty_base=50, stacking="stackable", qualifying=[{"product_level": "sku", "product_id": 1}]),
    # Entire Memo offers (level memo): a percent or an amount off the memo once a memo quantity and/or value threshold is met
    "memo_pct_value": offer(11, "pct_discount", level="memo", discount_bp=500, min_memo_value_mtk=1_000_000),
    "memo_pct_qty": offer(12, "pct_discount", level="memo", discount_bp=300, threshold_qty_base=100),
    "memo_amount": offer(13, "amount_per_unit", level="memo", discount_mtk_per_unit=50_000, min_memo_value_mtk=500_000),
    "memo_both": offer(14, "pct_discount", level="memo", discount_bp=1000, threshold_qty_base=40, min_memo_value_mtk=400_000, qualifying=[{"product_level": "sku", "product_id": 1}]),
    "memo_amount_big": offer(15, "amount_per_unit", level="memo", discount_mtk_per_unit=10_000_000_000, min_memo_value_mtk=1),
    # Combo offers (D-PROMO-COMBO-01): a set of SKUs with quantities bought together
    "combo_pct": offer(31, "pct_discount", level="memo", discount_bp=1000, combo=[ci(1, 20), ci(2, 10)]),
    "combo_amount": offer(32, "amount_per_unit", level="memo", discount_mtk_per_unit=50_000, combo=[ci(1, 20), ci(3, 20)]),
    "combo_free": offer(33, "free_qty", level="memo", reward_sku_id=2, reward_qty_base=10, combo=[ci(1, 20), ci(3, 20)]),
    "combo_set_pct": offer(34, "pct_discount", level="memo", discount_bp=500, per_set=True, max_sets=3, combo=[ci(1, 10), ci(2, 20)]),
    "combo_set_amount": offer(35, "amount_per_unit", level="memo", discount_mtk_per_unit=20_000, per_set=True, max_sets=5, combo=[ci(1, 10), ci(3, 10)]),
    "combo_set_free_zero_price": offer(36, "free_qty", level="memo", reward_sku_id=4, reward_qty_base=2, per_set=True, max_sets=4, combo=[ci(1, 10), ci(2, 10)]),
    "combo_amount_big": offer(37, "amount_per_unit", level="memo", discount_mtk_per_unit=10_000_000_000, combo=[ci(1, 1), ci(2, 1)]),
    "combo_free_no_price": offer(38, "free_qty", level="memo", reward_sku_id=9, reward_qty_base=5, combo=[ci(1, 1), ci(2, 1)]),
    "combo_set_free_huge": offer(39, "free_qty", level="memo", reward_sku_id=2, reward_qty_base=10_000_000, per_set=True, max_sets=2, combo=[ci(1, 1), ci(2, 1)]),
    "combo_free_huge_once": offer(40, "free_qty", level="memo", reward_sku_id=2, reward_qty_base=10_000_000, combo=[ci(1, 1), ci(2, 1)]),
    "combo_three": offer(41, "pct_discount", level="memo", discount_bp=2000, combo=[ci(1, 5), ci(2, 5), ci(3, 5)]),
    # the free units would pass the memo line limit: the offer gives nothing
    "cross_huge": offer(9, "free_qty", threshold_qty_base=1, reward_sku_id=2, reward_qty_base=10_000_000, cross_sku=True, qualifying=[{"product_level": "sku", "product_id": 1}]),
}


def line_of(sku, q):
    price, per = PRICES.get(sku, (1_000, 1))
    return {"sku_id": sku, "qty_base": q, "unit_price_mtk": price, "price_per_qty": per}


def custom(sku, q, price, per=1, free=False):
    l = {"sku_id": sku, "qty_base": q, "unit_price_mtk": price, "price_per_qty": per}
    if free:
        l["free"] = True
    return l


def memo_candidate(o, lines, rows):
    idx = [i for i, l in enumerate(lines) if not l.get("free") and l["qty_base"] >= 1
           and (not o["qualifying"] or any(x["product_level"] == "sku" and x["product_id"] == l["sku_id"] for x in o["qualifying"]))]
    if not idx:
        return None
    qty = sum(lines[i]["qty_base"] for i in idx)
    gross = sum(div_half_up(lines[i]["qty_base"] * lines[i]["unit_price_mtk"], lines[i]["price_per_qty"]) for i in idx)
    if o["threshold_qty_base"] is not None and qty < o["threshold_qty_base"]:
        return None
    if o["min_memo_value_mtk"] is not None and gross < o["min_memo_value_mtk"]:
        return None
    taken = sum(r["value_mtk"] for r in rows if r["kind"] == "offer" and r["line_index"] in idx)
    payable = max(0, gross - taken)
    if o["offer_type"] == "pct_discount":
        v = min(div_half_up(payable * o["discount_bp"], 10_000), payable)
    else:
        v = min(o["discount_mtk_per_unit"], payable)
    if v < 1:
        return None
    return {"line_index": -1, "offer_id": o["id"], "kind": "offer", "sku_id": None, "qty_base": qty, "value_mtk": v, "unit_price_mtk": 0, "price_per_qty": 1}


def combo_candidate(o, lines, rows):
    per_item = []
    for item in o["combo"]:
        idx = [i for i, l in enumerate(lines) if not l.get("free") and l["qty_base"] >= 1 and l["sku_id"] == item["sku_id"]]
        if not idx:
            return None
        per_item.append((item, idx, sum(lines[i]["qty_base"] for i in idx)))
    complete = min(b // item["qty_base"] for item, _, b in per_item)
    if complete < 1:
        return None
    sets = min(complete, o["max_sets"]) if o["per_set"] else 1
    units = sum(sets * item["qty_base"] for item, _, _ in per_item)
    if o["offer_type"] == "free_qty":
        rsku = o["reward_sku_id"]
        if rsku not in PRICES:
            return None
        rp, rper = PRICES[rsku]
        if o["reward_qty_base"] > MAX_FREE // sets:
            return None
        free = sets * o["reward_qty_base"]
        first = min(min(idx) for _, idx, _ in per_item)
        return {"line_index": first, "offer_id": o["id"], "kind": "free_goods", "sku_id": rsku, "qty_base": free, "value_mtk": div_half_up(free * rp, rper),
                "unit_price_mtk": rp, "price_per_qty": rper}
    base = 0
    for item, idx, bought in per_item:
        gross = sum(div_half_up(lines[i]["qty_base"] * lines[i]["unit_price_mtk"], lines[i]["price_per_qty"]) for i in idx)
        taken = sum(r["value_mtk"] for r in rows if r["kind"] == "offer" and r["line_index"] in idx)
        payable = max(0, gross - taken)
        mine = sets * item["qty_base"]
        base += payable if mine == bought else div_half_up(payable * mine, bought)
    if o["offer_type"] == "pct_discount":
        v = min(div_half_up(base * o["discount_bp"], 10_000), base)
    else:
        v = min(o["discount_mtk_per_unit"] * sets, base)
    if v < 1:
        return None
    return {"line_index": -1, "offer_id": o["id"], "kind": "offer", "sku_id": None, "qty_base": units, "value_mtk": v, "unit_price_mtk": 0, "price_per_qty": 1}


def candidate(o, line, idx):
    """The row offer `o` gives on `line`, or None."""
    q = line["qty_base"]
    if line.get("free"):
        return None
    gross = div_half_up(q * line["unit_price_mtk"], line["price_per_qty"])
    if q < 1:
        return None
    qual = o["qualifying"]
    if qual and not any(x["product_level"] == "sku" and x["product_id"] == line["sku_id"] for x in qual):
        return None
    if o["offer_type"] in ("pct_discount", "amount_per_unit"):
        if o["threshold_qty_base"] is not None and q < o["threshold_qty_base"]:
            return None
        if o["offer_type"] == "pct_discount":
            v = min(div_half_up(gross * o["discount_bp"], 10_000), gross)
        else:
            per = o["discount_mtk_per_unit"]
            v = gross if per > gross // q else q * per
        return None if v < 1 else {"line_index": idx, "offer_id": o["id"], "kind": "offer", "sku_id": line["sku_id"], "qty_base": q, "value_mtk": v,
                                  "unit_price_mtk": 0, "price_per_qty": 1}
    # free goods
    rsku = o["reward_sku_id"]
    cross = rsku != line["sku_id"]
    if cross and not o["cross_sku"]:
        return None
    if cross:
        if rsku not in PRICES:
            return None
        rp, rper = PRICES[rsku]
    else:
        rp, rper = line["unit_price_mtk"], line["price_per_qty"]
    times = q // o["threshold_qty_base"]
    if times < 1:
        return None
    if o["tiers"]:
        t = tier_of(o["tiers"], q)
        if t is None:
            return None
        reward = t["reward_qty_base"]
    else:
        reward = o["reward_qty_base"]
    if cross:
        if reward > MAX_FREE // times:
            return None
        free = times * reward
    else:
        free = q if reward > q // times else times * reward
    return {"line_index": idx, "offer_id": o["id"], "kind": "free_goods", "sku_id": rsku if cross else line["sku_id"], "qty_base": free,
            "value_mtk": div_half_up(free * rp, rper), "unit_price_mtk": rp, "price_per_qty": rper}


def better(c, b):
    return b is None or c["value_mtk"] > b["value_mtk"] or (c["value_mtk"] == b["value_mtk"] and c["offer_id"] < b["offer_id"])


def amount_row(o, line, idx, left):
    q = line["qty_base"]
    if q < 1 or left < 1:
        return None
    qual = o["qualifying"]
    if qual and not any(x["product_level"] == "sku" and x["product_id"] == line["sku_id"] for x in qual):
        return None
    if o["threshold_qty_base"] is not None and q < o["threshold_qty_base"]:
        return None
    per = o["discount_mtk_per_unit"]
    v = left if per > left // q else q * per
    if v < 1:
        return None
    return {"line_index": idx, "offer_id": o["id"], "kind": "offer", "sku_id": line["sku_id"], "qty_base": q, "value_mtk": v, "unit_price_mtk": 0, "price_per_qty": 1}


def apply(offer_keys, lines):
    rows = []
    for i, line in enumerate(lines):
        best = None
        cands = []
        for k in offer_keys:
            if OFFERS[k]["level"] == "memo":
                continue
            c = candidate(OFFERS[k], line, i)
            if c is None:
                continue
            cands.append((k, c))
            if better(c, best):
                best = c
        pct = None
        for k, c in cands:
            if OFFERS[k]["stacking"] == "stackable" and OFFERS[k]["offer_type"] == "pct_discount" and better(c, pct):
                pct = c
        amt = None
        if pct is not None:
            gross = div_half_up(line["qty_base"] * line["unit_price_mtk"], line["price_per_qty"])
            left = gross - pct["value_mtk"]
            for k, _ in cands:
                if OFFERS[k]["stacking"] == "stackable" and OFFERS[k]["offer_type"] == "amount_per_unit":
                    c = amount_row(OFFERS[k], line, i, left)
                    if c is not None and better(c, amt):
                        amt = c
        pair_raw = [pct, amt] if pct is not None and amt is not None else None
        pair = pair_raw if pair_raw is not None and pct["value_mtk"] + amt["value_mtk"] > (best["value_mtk"] if best else 0) else None
        # free goods beside cash (1.51.0): a stackable free-goods offer is added to the stackable cash rows of the line
        fg = None
        single = None
        for k, c in cands:
            if OFFERS[k]["stacking"] != "stackable":
                continue
            if OFFERS[k]["offer_type"] == "free_qty":
                if better(c, fg):
                    fg = c
            elif better(c, single):
                single = c
        cash = pair_raw if pair_raw is not None else ([single] if single is not None else None)
        if fg is not None and cash is not None:
            rival = None
            for k, c in cands:
                if OFFERS[k]["stacking"] != "stackable" and better(c, rival):
                    rival = c
            total = fg["value_mtk"] + sum(r["value_mtk"] for r in cash)
            if total > (rival["value_mtk"] if rival else 0):
                rows.extend(cash)
                rows.append(fg)
                continue
        if pair is not None:
            rows.extend(pair)
            continue
        if best is not None:
            rows.append(best)
    best = None
    for k in offer_keys:
        if OFFERS[k]["level"] != "memo":
            continue
        c = combo_candidate(OFFERS[k], lines, rows) if OFFERS[k]["combo"] else memo_candidate(OFFERS[k], lines, rows)
        if c is None:
            continue
        if best is None or c["value_mtk"] > best["value_mtk"] or (c["value_mtk"] == best["value_mtk"] and c["offer_id"] < best["offer_id"]):
            best = c
    if best is not None:
        rows.append(best)
    return rows


def case(name, offer_keys, lines):
    return {"name": name, "offers": offer_keys, "lines": lines, "expect": apply(offer_keys, lines)}


def build():
    cross = []
    for key, qtys in (
        ("cross_flat", [0, 1, 19, 20, 21, 39, 40, 41, 59, 60, 100, 1000]),
        ("cross_big", [9, 10, 11, 20, 100]),
        ("cross_tiers", [19, 20, 39, 40, 41, 59, 60, 80, 99, 1000]),
        ("cross_free_sku", [19, 20, 45]),
        ("cross_no_price", [20, 100]),
        ("not_flagged", [20, 40]),
        ("cross_self", [19, 20, 40, 50, 100]),
        ("cross_huge", [1, 2]),
    ):
        for q in qtys:
            cross.append(case(f"{key}_q{q}", [key], [line_of(1, q)]))
    # the offer on a line it does not qualify on (sku 3), and one memo with several lines
    cross.append(case("cross_flat_other_sku", ["cross_flat"], [line_of(3, 40)]))
    cross.append(case("cross_two_lines", ["cross_flat"], [line_of(1, 40), line_of(3, 40), line_of(1, 20)]))
    # competition on one line: the larger value wins; at equal value the lower offer id
    cross.append(case("cross_vs_pct", ["cross_flat", "pct10"], [line_of(1, 20)]))
    cross.append(case("cross_vs_pct_big", ["cross_flat", "pct10"], [line_of(1, 100)]))
    cross.append(case("order_of_offers_is_irrelevant", ["pct10", "cross_flat"], [line_of(1, 100)]))
    # edits of the quantity: the rows follow the current quantity (3 paths, the tier changes twice or more)
    edits = []
    for key, path in (("cross_tiers", [19, 20, 39, 40, 19, 60]), ("cross_flat", [20, 19, 40, 0, 21])):
        edits.append({"name": f"edit_{key}", "offers": [key], "qty_path": path, "sku_id": 1,
                      "expect": [apply([key], [line_of(1, q)]) for q in path]})
    memo = []
    for key, qtys in (("memo_pct_value", [0, 1, 79, 80, 81, 200]), ("memo_pct_qty", [99, 100, 101, 500]), ("memo_amount", [39, 40, 41, 1000]), ("memo_amount_big", [1, 10])):
        for q in qtys:
            memo.append(case(f"{key}_q{q}", [key], [line_of(1, q)]))
    memo.append(case("memo_amount_two_lines", ["memo_amount"], [line_of(1, 30), line_of(2, 40)]))
    memo.append(case("memo_amount_two_lines_just_short", ["memo_amount"], [line_of(1, 30), line_of(2, 39)]))
    memo.append(case("memo_pct_value_half_up", ["memo_pct_value"], [custom(1, 80, 12_500), custom(5, 1, 10)]))
    memo.append(case("memo_pct_value_half_up_below", ["memo_pct_value"], [custom(1, 80, 12_500), custom(5, 1, 9)]))
    memo.append(case("memo_both_39", ["memo_both"], [line_of(1, 39), line_of(3, 100)]))
    memo.append(case("memo_both_40", ["memo_both"], [line_of(1, 40), line_of(3, 100)]))
    memo.append(case("memo_both_qty_not_value", ["memo_both"], [custom(1, 40, 9_999)]))
    memo.append(case("memo_both_value_not_qty", ["memo_both"], [custom(1, 39, 20_000)]))
    memo.append(case("memo_free_line_never_counts", ["memo_amount"], [line_of(1, 30), custom(2, 100, 80_000, 20, free=True)]))
    memo.append(case("memo_amount_capped_at_payable", ["memo_amount_big"], [line_of(1, 3), line_of(2, 5)]))
    memo.append(case("memo_tie_lowest_offer_id", ["memo_amount", "memo_pct_value"], [line_of(1, 80)]))
    memo.append(case("memo_larger_value_wins", ["memo_pct_qty", "memo_amount", "memo_pct_value"], [line_of(1, 200)]))
    memo.append(case("memo_one_per_memo", ["memo_pct_qty", "memo_pct_value"], [line_of(1, 100), line_of(2, 40)]))
    # a memo offer after the line offers: its benefit is on what the qualifying lines still cost
    memo.append(case("memo_after_line_offer", ["pct10", "memo_pct_value"], [line_of(1, 100)]))
    memo.append(case("memo_after_line_offer_two_lines", ["pct10", "cross_flat", "memo_amount"], [line_of(1, 40), line_of(3, 20)]))
    memo.append(case("memo_threshold_on_gross_not_payable", ["pct10", "memo_pct_value"], [line_of(1, 80)]))
    memo.append(case("memo_line_offer_alone_without_memo_threshold", ["pct10", "memo_pct_value"], [line_of(1, 30)]))
    stack = []
    for q in (1, 5, 10, 49, 50, 100, 1000):
        stack.append(case(f"stack_pct10_amt_q{q}", ["st_pct10", "st_amt"], [line_of(1, q)]))
    for name, keys in (
        ("stack_best_of_each", ["st_pct5", "st_pct10", "st_amt", "st_amt_big"]),
        ("stack_pct_alone_does_not_stack", ["st_pct10"]),
        ("stack_amt_alone_does_not_stack", ["st_amt"]),
        ("stack_two_pct_only_the_best", ["st_pct5", "st_pct10"]),
        ("stack_exclusive_bigger_than_the_pair", ["st_pct10", "st_amt", "ex_pct20"]),
        ("stack_exclusive_with_a_stackable_pct_stays_single", ["st_pct5", "st_amt", "ex_pct20"]),
        ("stack_free_goods_beside_the_pair", ["st_pct10", "st_amt", "st_free"]),
        ("stack_free_goods_worth_more_than_the_pair_still_beside_it", ["st_pct10", "st_amt", "st_free_big"]),
        ("stack_free_goods_beside_one_percent", ["st_pct10", "st_free"]),
        ("stack_free_goods_beside_one_amount", ["st_amt", "st_free"]),
        ("stack_free_goods_alone_stays_one_row", ["st_free"]),
        ("stack_exclusive_free_goods_never_stack", ["st_pct10", "st_amt", "ex_free"]),
        ("stack_free_goods_beside_cash_but_exclusive_bigger", ["st_pct5", "st_free", "ex_pct20"]),
        ("stack_free_goods_beside_cash_and_exclusive_smaller", ["st_pct10", "st_free", "ex_free"]),
        ("stack_amount_with_a_threshold", ["st_pct10", "st_amt_gt"]),
        ("stack_order_of_offers_is_irrelevant", ["st_amt_big", "st_amt", "st_pct10", "st_pct5"]),
    ):
        for q in (1, 40, 60):
            stack.append(case(f"{name}_q{q}", keys, [line_of(1, q)]))
    stack.append(case("stack_cap_at_what_is_left", ["st_pct10", "st_amt_big"], [line_of(1, 1)]))
    stack.append(case("stack_rounding_percent_then_amount", ["st_pct5", "st_amt"], [custom(1, 3, 3_333), custom(1, 7, 1_001)]))
    stack.append(case("stack_two_lines_one_stacks", ["st_pct10", "st_amt"], [line_of(1, 40), line_of(3, 40)]))
    stack.append(case("stack_then_the_memo_offer", ["st_pct10", "st_amt", "memo_pct_value"], [line_of(1, 100)]))
    stack_edits = []
    for keys, path in ((["st_pct10", "st_amt", "ex_pct20"], [1, 49, 50, 1, 100]), (["st_pct10", "st_amt_gt"], [49, 50, 51, 10])):
        stack_edits.append({"name": "edit_" + "_".join(keys), "offers": keys, "qty_path": path, "sku_id": 1, "expect": [apply(keys, [line_of(1, q)]) for q in path]})
    memo_edits = []
    for key, path in (("memo_pct_value", [79, 80, 79, 200, 0]), ("memo_pct_qty", [99, 100, 20, 150])):
        memo_edits.append({"name": f"edit_{key}", "offers": [key], "qty_path": path, "sku_id": 1, "expect": [apply([key], [line_of(1, q)]) for q in path]})
    combo = []

    def cc(name, keys, lines):
        combo.append(case(name, keys, lines))

    # a partial set gives nothing, a complete set once
    cc("combo_pct_only_first_item", ["combo_pct"], [line_of(1, 20)])
    cc("combo_pct_only_second_item", ["combo_pct"], [line_of(2, 10)])
    cc("combo_pct_second_item_short", ["combo_pct"], [line_of(1, 20), line_of(2, 9)])
    cc("combo_pct_first_item_short", ["combo_pct"], [line_of(1, 19), line_of(2, 10)])
    cc("combo_pct_exact_set", ["combo_pct"], [line_of(1, 20), line_of(2, 10)])
    cc("combo_pct_double_quantity_still_once", ["combo_pct"], [line_of(1, 40), line_of(2, 20)])
    cc("combo_pct_extra_units_prorata", ["combo_pct"], [line_of(1, 30), line_of(2, 10)])
    cc("combo_pct_split_lines_of_one_sku", ["combo_pct"], [line_of(1, 12), line_of(2, 10), line_of(1, 8)])
    cc("combo_pct_with_other_lines", ["combo_pct"], [line_of(3, 40), line_of(1, 20), line_of(2, 10)])
    cc("combo_pct_free_line_never_counts", ["combo_pct"], [line_of(1, 20), custom(2, 10, 80_000, 20, free=True)])
    cc("combo_pct_zero_qty_line", ["combo_pct"], [line_of(1, 20), line_of(2, 0)])
    cc("combo_pct_rounding_half_up", ["combo_pct"], [custom(1, 20, 12_345), custom(2, 10, 81_111, 20)])
    cc("combo_amount_one_set", ["combo_amount"], [line_of(1, 20), line_of(3, 20)])
    cc("combo_amount_two_sets_still_once", ["combo_amount"], [line_of(1, 40), line_of(3, 40)])
    cc("combo_amount_partial", ["combo_amount"], [line_of(1, 20), line_of(3, 19)])
    cc("combo_amount_big_capped_at_the_combo_value", ["combo_amount_big"], [line_of(1, 1), line_of(2, 1), line_of(3, 50)])
    cc("combo_free_one_set", ["combo_free"], [line_of(1, 20), line_of(3, 20)])
    cc("combo_free_two_sets_still_once", ["combo_free"], [line_of(1, 60), line_of(3, 40)])
    cc("combo_free_partial", ["combo_free"], [line_of(1, 20)])
    cc("combo_free_no_price", ["combo_free_no_price"], [line_of(1, 1), line_of(2, 1)])
    cc("combo_free_huge_once_is_allowed", ["combo_free_huge_once"], [line_of(1, 1), line_of(2, 1)])
    cc("combo_free_huge_sets_over_the_limit", ["combo_set_free_huge"], [line_of(1, 5), line_of(2, 5)])
    cc("combo_free_huge_one_set_fits", ["combo_set_free_huge"], [line_of(1, 1), line_of(2, 1)])
    cc("combo_three_items", ["combo_three"], [line_of(1, 5), line_of(2, 5), line_of(3, 5)])
    cc("combo_three_items_one_short", ["combo_three"], [line_of(1, 5), line_of(2, 5), line_of(3, 4)])
    # per set: floor of the smallest ratio, at most max_sets
    for q1, q2 in ((10, 20), (9, 20), (10, 19), (20, 40), (30, 60), (40, 80), (100, 200), (35, 45), (100, 20)):
        cc(f"combo_set_pct_{q1}_{q2}", ["combo_set_pct"], [line_of(1, q1), line_of(2, q2)])
    for q1, q3 in ((10, 10), (25, 25), (50, 50), (60, 60), (100, 30)):
        cc(f"combo_set_amount_{q1}_{q3}", ["combo_set_amount"], [line_of(1, q1), line_of(3, q3)])
    for q in (10, 20, 40, 100):
        cc(f"combo_set_free_zero_price_{q}", ["combo_set_free_zero_price"], [line_of(1, q), line_of(2, q)])
    # against the line offers (they are priced first, the combo takes its share of what is left) and the other memo-level offers
    cc("combo_after_a_line_offer", ["pct10", "combo_pct"], [line_of(1, 20), line_of(2, 10)])
    cc("combo_after_a_line_offer_extra_units", ["pct10", "combo_pct"], [line_of(1, 50), line_of(2, 10)])
    cc("combo_after_stacked_line_offers", ["st_pct10", "st_amt", "combo_pct"], [line_of(1, 20), line_of(2, 10)])
    cc("combo_amount_after_a_line_offer_cap", ["ex_pct20", "combo_amount"], [line_of(1, 20), line_of(3, 20)])
    cc("combo_free_next_to_a_line_offer", ["pct10", "combo_free"], [line_of(1, 20), line_of(3, 20)])
    cc("combo_free_next_to_cross_sku_free_goods", ["cross_flat", "combo_free"], [line_of(1, 20), line_of(3, 20)])
    cc("combo_vs_entire_memo_combo_wins", ["memo_pct_value", "combo_pct"], [line_of(1, 20), line_of(2, 10)])
    cc("combo_vs_entire_memo_entire_wins", ["memo_pct_qty", "combo_pct"], [line_of(1, 120), line_of(2, 10)])
    cc("combo_vs_combo_larger_wins", ["combo_pct", "combo_amount", "combo_free"], [line_of(1, 20), line_of(2, 10), line_of(3, 20)])
    cc("combo_vs_combo_per_set_amount_smaller", ["combo_set_amount", "combo_amount"], [custom(1, 20, 10_000), custom(3, 20, 60_000, 20)])
    cc("combo_tie_with_entire_memo_lowest_offer_id", ["combo_amount", "memo_amount"], [line_of(1, 20), line_of(3, 20)])
    cc("combo_free_value_competes_with_percent", ["combo_free", "combo_pct"], [line_of(1, 20), line_of(2, 10), line_of(3, 20)])
    cc("combo_order_of_offers_is_irrelevant", ["combo_free", "combo_amount", "combo_pct"], [line_of(1, 20), line_of(2, 10), line_of(3, 20)])
    cc("combo_with_a_cross_sku_offer_on_another_line", ["combo_pct", "cross_big"], [line_of(1, 20), line_of(2, 10)])
    combo_edits = []
    for keys, path in (
        (["combo_pct"], [[line_of(1, 20), line_of(2, 10)], [line_of(1, 20), line_of(2, 9)], [line_of(1, 20)], [line_of(1, 40), line_of(2, 30)], []]),
        (["combo_set_pct"], [[line_of(1, 10), line_of(2, 20)], [line_of(1, 30), line_of(2, 60)], [line_of(1, 100), line_of(2, 200)], [line_of(1, 9), line_of(2, 200)]]),
        (["combo_free", "pct10"], [[line_of(1, 20), line_of(3, 20)], [line_of(1, 20), line_of(3, 19)], [line_of(1, 100), line_of(3, 20)]]),
    ):
        combo_edits.append({"name": "edit_" + "_".join(keys), "offers": keys, "line_path": path, "expect": [apply(keys, ls) for ls in path]})
    return {
        "version": 1,
        "about": "Generated by tools/ci/promo-mechanics-vectors.py (integer-only Python oracle). Rounding: see the script header. Do not edit by hand.",
        "business_date": DAY,
        "prices": {str(k): {"unit_price_mtk": v[0], "price_per_qty": v[1]} for k, v in PRICES.items()},
        "offers": OFFERS,
        "cross_sku_cases": cross,
        "cross_sku_edit_sequences": edits,
        "stacking_cases": stack,
        "stacking_edit_sequences": stack_edits,
        "memo_cases": memo,
        "memo_edit_sequences": memo_edits,
        "combo_cases": combo,
        "combo_edit_sequences": combo_edits,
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
    print("promo mechanics vectors are up to date")
    return 0


if __name__ == "__main__":
    sys.exit(main())
