#!/usr/bin/env python3
"""Tests of tools/data/build_product_inputs.py on SYNTHETIC rows only: every name, code and price below is invented.
Run: python -I tools/data/tests/test_build_product_inputs.py
"""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import build_product_inputs as m  # noqa: E402
from build_account_inputs import Build  # noqa: E402


def row(code="T-1", cat="Cigarette", pack=20, outlet=9.2, cc=9.2, dist=7.935, rep=9.2, status="Active", sort=1, **kw):
    r = {
        "SKU Code": code, "Short Name": code, "Category": cat, "Segment": " Mid  Seg ", "Brand": "Test Brand", "Variant": "Test Variant", "Pack Size": pack,
        "Pack Type": "HLP", "Outlet Price (BDT)": outlet, "C&C Price (BDT)": cc, "Distributor Price (BDT)": dist, "Reporting Price (BDT)": rep, "Status": status, "Sort": sort,
    }
    r.update(kw)
    return r


class ConvertTest(unittest.TestCase):
    def conv(self, *rows):
        b = Build()
        return m.convert(list(rows), b), b

    def test_money_is_exact_milli_taka(self):
        self.assertEqual(m.to_mtk(7.935), 7935)
        self.assertEqual(m.to_mtk(0.833), 833)
        self.assertEqual(m.to_mtk(12.5), 12500)
        self.assertEqual(m.to_mtk(0), 0)
        self.assertIsNone(m.to_mtk(None))
        for bad in (1.2649999999999997, 0.0005, -1, "x"):
            with self.assertRaises(ValueError):
                m.to_mtk(bad)

    def test_columns_and_values(self):
        out, _ = self.conv(row())
        self.assertEqual(out, [["T-1", "T-1", "Cigarette", "Mid Seg", "Test Brand", "Test Variant", "20", "HLP", "1", "active", "9200", "9200", "7935", "9200"]])
        self.assertEqual(len(m.HEADER), len(out[0]))

    def test_zero_outlet_price_is_inactive_without_prices(self):
        out, b = self.conv(row(outlet=0, cc=0, dist=0, rep=0))
        self.assertEqual(out[0][9:], ["inactive", "", "", "", ""])
        self.assertEqual(b.counts["SKUs made inactive: outlet price 0"], 1)

    def test_other_zero_prices_are_blank_and_nto_is_not_a_column(self):
        out, _ = self.conv(row(dist=0, **{"NTO Price (BDT)": 5}))
        self.assertEqual(out[0][10:], ["9200", "9200", "", "9200"])
        self.assertNotIn("nto_price_mtk", m.HEADER)

    def test_inexact_price_and_duplicate_code_skip_the_row(self):
        out, b = self.conv(row(code="A"), row(code="B", dist=1.2649999999999997), row(code="a"))
        self.assertEqual([r[0] for r in out], ["A"])
        self.assertEqual(sum(v for k, v in b.counts.items() if k.startswith("rows skipped")), 2)

    def test_codes_are_kept_as_written(self):
        out, b = self.conv(row(code="X 20HL"))
        self.assertEqual(out[0][0], "X 20HL")
        self.assertEqual(b.counts["rows whose SKU code the database pattern refuses (the loader rejects them)"], 1)


if __name__ == "__main__":
    unittest.main()
