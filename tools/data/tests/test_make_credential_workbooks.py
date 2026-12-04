#!/usr/bin/env python3
"""Tests of tools/data/make_credential_workbooks.py on SYNTHETIC rows only: every name, id and password below is invented.
Run: python -I tools/data/tests/test_make_credential_workbooks.py   (needs openpyxl; skipped without it)
"""
import csv
import io
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import build_account_inputs as b  # noqa: E402
import make_credential_workbooks as m  # noqa: E402

try:
    import openpyxl
except ImportError:  # pragma: no cover
    openpyxl = None


@unittest.skipIf(openpyxl is None, "openpyxl is not importable")
class Workbooks(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="aron-mcw-")
        self.addCleanup(shutil.rmtree, self.dir, True)
        row = dict.fromkeys(b.MASTER_HEADER, "")
        row.update({"Wing Code": "1", "Wing": "Invented Wing", "Division Code": "D1", "Division": "Invented Division", "Territory Code": "T1",
                    "Territory": "Invented Territory", "House Code": "H1", "House": "Invented House", "Zone Code": "5001", "Zone": "Invented Zone",
                    "Route Code": "R1", "Route": "Invented Route", "Sales_Rep_Id": "ZZ10001", "Sales_Rep_Name": "=cmd|' /C calc'!A0"})
        second = dict(row, **{"Route Code": "R2", "Route": "Invented Route Two"})
        self.master = self.write_csv("master.csv", [b.MASTER_HEADER, [row[h] for h in b.MASTER_HEADER], [second[h] for h in b.MASTER_HEADER]])
        self.roster = self.write_csv("roster.csv", [b.ROSTER_HEADER,
                                                    ["AMO", "amo9001", "", "+Invented Amo", "zone", "5001", "", "active", "", "", "bn"],
                                                    ["TSO", "tsot1", "", "TSO, Invented Territory", "territory", "T1", "", "active", "", "", "bn"],
                                                    ["DMO", "dmod1", "", "DMO, Invented Division", "division", "D1", "", "active", "", "", "bn"],
                                                    ["WM", "wm1", "", "Wing Manager, Invented Wing", "wing", "1", "", "active", "", "", "bn"],
                                                    ["NATIONAL", "national01", "", "National User 01", "national", "", "", "active", "", "", "bn"],
                                                    ["NATIONAL", "national02", "", "National User 02", "national", "", "", "active", "", "", "bn"]])
        self.creds = os.path.join(self.dir, "creds")
        os.makedirs(os.path.join(self.creds, "SR"))
        head = m.CREDENTIAL_COLUMNS
        self.write_csv(os.path.join("creds", "SR", "T1.csv"), [head, ["zz10001", "=zzPASSone", "SR", "5001", "T1"], ["zz10009", "zzPASSnine", "SR", "", ""]])
        self.write_csv(os.path.join("creds", "AMO.csv"), [head, ["amo9001", "@zzPASStwo", "AMO", "5001", "T1"]])
        self.write_csv(os.path.join("creds", "rest.csv"), [head, ["tsot1", "-zzPASSthree", "TSO", "", "T1"], ["dmod1", "zzPASSfour", "DMO", "", ""], ["wm1", "zzPASSfive", "WM", "", ""],
                                                           ["national01", "zzPASSsix", "NATIONAL", "", ""], ["owner.admin", "zzPASSseven", "SUPERADMIN", "", ""]])
        self.out = os.path.join(self.dir, "out")

    def write_csv(self, name, rows):
        path = os.path.join(self.dir, name)
        with open(path, "w", encoding="utf-8", newline="") as f:
            csv.writer(f, lineterminator="\n").writerows(rows)
        return path

    def args(self):
        return m.parser().parse_args(["--credentials-dir", self.creds, "--master-csv", self.master, "--roster-csv", self.roster, "--out-dir", self.out])

    def sheet(self, book, name="logins"):
        wb = openpyxl.load_workbook(os.path.join(self.out, book))
        try:
            return [[c for c in row] for row in wb[name].iter_rows()]
        finally:
            pass

    def test_six_workbooks_with_the_joined_columns(self):
        out = io.StringIO()
        self.assertEqual(m.run(self.args(), out), 0)
        self.assertEqual(sorted(os.listdir(self.out)), sorted(name for name, _ in m.BOOKS.values()))
        sr = [[c.value for c in row] for row in self.sheet("SR logins.xlsx")]
        self.assertEqual(sr[0], m.BOOKS["SR"][1])
        self.assertEqual(sr[1], ["zz10001", "=cmd|' /C calc'!A0", "=zzPASSone", "R1 Invented Route; R2 Invented Route Two", "5001", "Invented Zone", "T1", "Invented Territory",
                                 "D1", "Invented Division", "1", "Invented Wing", "H1", "Invented House"])
        self.assertEqual(sr[2][:3], ["zz10009", None, "zzPASSnine"])
        self.assertEqual([[c.value for c in row] for row in self.sheet("SR logins.xlsx", "exceptions")][1:], [["not_in_master", "zz10009"]])
        amo = [[c.value for c in row] for row in self.sheet("AMO logins.xlsx")]
        self.assertEqual(amo[1], ["amo9001", "+Invented Amo", "@zzPASStwo", "5001", "Invented Zone", "T1", "Invented Territory", "D1", "Invented Division", "1", "Invented Wing"])
        tso = [[c.value for c in row] for row in self.sheet("TSO logins.xlsx")]
        self.assertEqual(tso[1], ["tsot1", "TSO, Invented Territory", "-zzPASSthree", "T1", "Invented Territory", "D1", "Invented Division", "1", "Invented Wing"])
        self.assertEqual([[c.value for c in row] for row in self.sheet("Wing Manager logins.xlsx")][1], ["wm1", "Wing Manager, Invented Wing", "zzPASSfive", "1", "Invented Wing"])
        nat = self.sheet("National User logins.xlsx")
        self.assertEqual(len(nat), 2)
        self.assertEqual([[c.value for c in row] for row in self.sheet("National User logins.xlsx", "exceptions")][1:], [["no_credential_in_these_files", "national02"]])
        self.assertIn("first login", [c.value for c in self.sheet("DMO logins.xlsx", "read me")[0]])

    def test_every_cell_is_text_so_nothing_runs_as_a_formula(self):
        m.run(self.args(), io.StringIO())
        for name, _ in m.BOOKS.values():
            wb = openpyxl.load_workbook(os.path.join(self.out, name))
            for ws in wb.worksheets:
                for row in ws.iter_rows():
                    for c in row:
                        if c.value is not None:
                            self.assertEqual(c.data_type, "s", "%s %s" % (name, c.coordinate))
                            self.assertEqual(c.number_format, "@")

    def test_the_console_gets_counts_only(self):
        out = io.StringIO()
        m.run(self.args(), out)
        text = out.getvalue()
        for value in ["zzPASS", "zz10001", "amo9001", "Invented", "owner.admin", "tsot1"]:
            self.assertNotIn(value, text)
        self.assertIn("SR: 2 logins, 1 exceptions", text)
        self.assertIn("credentials of other roles (in no workbook): 1", text)

    def test_the_git_tree_guard_and_the_empty_directory_rule_hold(self):
        clone = os.path.join(self.dir, "clone")
        os.makedirs(os.path.join(clone, ".git"))
        self.out = os.path.join(clone, "books")
        with self.assertRaises(b.Refused):
            m.run(self.args(), io.StringIO())
        self.assertFalse(os.path.exists(self.out))
        self.out = os.path.join(self.dir, "full")
        os.makedirs(self.out)
        open(os.path.join(self.out, "x"), "w").close()
        with self.assertRaises(b.Refused):
            m.run(self.args(), io.StringIO())

    def test_a_username_in_two_credential_files_is_refused_without_naming_it(self):
        self.write_csv(os.path.join("creds", "again.csv"), [m.CREDENTIAL_COLUMNS, ["amo9001", "zzPASSother", "AMO", "", ""]])
        with self.assertRaises(b.Refused) as c:
            m.run(self.args(), io.StringIO())
        self.assertNotIn("amo9001", str(c.exception))
        self.assertNotIn("zzPASS", str(c.exception))


if __name__ == "__main__":
    unittest.main()
