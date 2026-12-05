#!/usr/bin/env python3
"""Builds products.csv, the input of the ops command `product-load` (docs/runbooks/real-accounts-final.md, step V7a), from the owner's product master
workbook (sheet `Product Master`; one row per SKU).

  products.csv  sku_code, short_name, category, segment, brand, variant, pack_size, pack_type, sort, status,
                outlet_price_mtk, cc_price_mtk, distributor_price_mtk, reporting_price_mtk
  summary.txt   counts only

Rules (decided by the lead):
  * money is integer MILLI-TAKA (app.sku_price.amount_mtk) of ONE base unit, converted exactly with Decimal, never float: 7.935 Tk is 7935;
    a price with more than three decimals is not exact: the row is skipped and counted;
  * a SKU whose outlet price is 0 is written with status inactive and no price; the NTO price is not loaded; a C&C, distributor or
    reporting price of 0 on a priced SKU is left blank (no price row);
  * prices are per base unit exactly as in the workbook (per stick for cigarettes and bidi, per box for lighters, per dozen for matches);
    `pack_size` is the base units per pack, as written;
  * text is trimmed and its white space collapsed; codes are kept as written.

Rules of this tool: it never prints a row or a value (the console and summary.txt get COUNTS only); the output directory must be new or
empty and outside every git working tree; files are owner-only.

Run (python -I, with openpyxl importable):
  python -I tools/data/build_product_inputs.py --workbook <Aron_Product_Master.xlsx> --out <new directory outside every repository>
"""
import argparse
import csv
import os
import re
import sys
from decimal import Decimal, InvalidOperation

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_account_inputs import Build, Refused, open_new, prepare_out_dir  # noqa: E402

SHEET = "Product Master"
REQUIRED = [
    "SKU Code", "Short Name", "Category", "Segment", "Brand", "Variant", "Pack Size", "Pack Type", "Outlet Price (BDT)", "C&C Price (BDT)",
    "Distributor Price (BDT)", "Reporting Price (BDT)", "Status", "Sort",
]
HEADER = [
    "sku_code", "short_name", "category", "segment", "brand", "variant", "pack_size", "pack_type", "sort", "status",
    "outlet_price_mtk", "cc_price_mtk", "distributor_price_mtk", "reporting_price_mtk",
]
PRICE_COLUMNS = ["Outlet Price (BDT)", "C&C Price (BDT)", "Distributor Price (BDT)", "Reporting Price (BDT)"]
CATEGORIES = {"cigarette", "bidi", "lighter", "match"}
SKU_CODE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,39}$")
SPACE = re.compile(r"\s+")


def clean(v):
    return SPACE.sub(" ", str(v)).strip() if v is not None else ""


def to_mtk(v):
    """Milli-taka of a price cell, exactly; None for an empty cell; raises ValueError when the value is not an exact non-negative thousandth."""
    if v is None or (isinstance(v, str) and not v.strip()):
        return None
    if isinstance(v, bool):
        raise ValueError("price")
    try:
        d = Decimal(str(v).strip().replace(",", ""))
    except InvalidOperation:
        raise ValueError("price") from None
    m = d * 1000
    if not d.is_finite() or d < 0 or m != m.to_integral_value():
        raise ValueError("price")
    return int(m)


def to_int(v):
    if v is None or isinstance(v, bool):
        raise ValueError("int")
    d = Decimal(str(v).strip())
    if d != d.to_integral_value():
        raise ValueError("int")
    return int(d)


def read_rows(path):
    try:
        import openpyxl
        wb = openpyxl.load_workbook(path, read_only=True, data_only=True)
    except Exception:
        raise Refused("cannot read the workbook (file missing, or openpyxl not importable)") from None
    try:
        if SHEET not in wb.sheetnames:
            raise Refused("the workbook has no sheet '%s'" % SHEET)
        it = wb[SHEET].iter_rows(values_only=True)
        header = [clean(c) for c in next(it, ())]
        missing = [c for c in REQUIRED if c not in header]
        if missing:
            raise Refused("the sheet lacks %d required column(s)" % len(missing))
        index = {name: header.index(name) for name in REQUIRED}
        return [{name: (row[i] if i < len(row) else None) for name, i in index.items()} for row in it if any(c is not None and clean(c) for c in row)]
    finally:
        wb.close()


def convert(rows, b):
    """products.csv rows (lists of strings) from workbook rows; counts into b."""
    out = []
    seen = set()
    for r in rows:
        b.count("workbook rows")
        code = clean(r["SKU Code"])
        try:
            prices = [to_mtk(r[c]) for c in PRICE_COLUMNS]
            pack = to_int(r["Pack Size"])
            sort = to_int(r["Sort"])
        except (ValueError, InvalidOperation):
            b.count("rows skipped: a price is not an exact thousandth, or a number is not a whole number")
            continue
        names = [clean(r[c]) for c in ("Short Name", "Category", "Segment", "Brand", "Variant")]
        if not code or not all(names):
            b.count("rows skipped: code or a name is empty")
            continue
        if code.lower() in seen:
            b.count("rows skipped: SKU code twice in the sheet")
            continue
        seen.add(code.lower())
        if names[1].lower() not in CATEGORIES:
            b.count("rows with a category the database does not know (the loader rejects them)")
        if not SKU_CODE.match(code):
            b.count("rows whose SKU code the database pattern refuses (the loader rejects them)")
        status = "inactive" if clean(r["Status"]).lower() == "inactive" else "active"
        outlet = prices[0]
        if not outlet:
            status = "inactive"
            if clean(r["Status"]).lower() != "inactive":
                b.count("SKUs made inactive: outlet price 0")
            prices = [None] * 4
        else:
            for i in (1, 2, 3):
                if prices[i] == 0:
                    prices[i] = None
                    b.count("zero prices left blank (not outlet)")
        b.count("rows written")
        b.count("status " + status)
        out.append([code, names[0], names[1], names[2], names[3], names[4], str(pack), clean(r["Pack Type"]), str(sort), status] + ["" if p is None else str(p) for p in prices])
    return out


def run(args, out=sys.stdout):
    b = Build()
    if not args.workbook or not os.path.isfile(args.workbook):
        raise Refused("--workbook must be the product master workbook")
    out_dir = prepare_out_dir(args.out)
    rows = convert(read_rows(args.workbook), b)
    with open_new(os.path.join(out_dir, "products.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(HEADER)
        w.writerows(rows)
    lines = ["%s: %d" % kv for kv in b.counts.items()]
    with open_new(os.path.join(out_dir, "summary.txt")) as f:
        f.write("\n".join(lines) + "\n")
    for line in lines:
        print(line, file=out)
    print("files written: products.csv, summary.txt", file=out)
    return 0


def main(argv=None):
    p = argparse.ArgumentParser(description="Build products.csv for the ops command product-load. Prints counts only.")
    p.add_argument("--workbook", required=True, help="the product master workbook (.xlsx)")
    p.add_argument("--out", required=True, help="a new or empty directory outside every git working tree")
    try:
        return run(p.parse_args(argv))
    except Refused as e:
        print("refused: %s" % e, file=sys.stderr)
        return 2
    except Exception as e:  # never a traceback with a row in it
        print("failed: %s" % type(e).__name__, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
