#!/usr/bin/env python3
"""Tests of tools/data/build_account_inputs.py on SYNTHETIC rows only: every name, id and value below is invented.
Run: python -I tools/data/tests/test_build_account_inputs.py
"""
import csv
import io
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import build_account_inputs as m  # noqa: E402

FF_SQL = """-- dump
CREATE TABLE `master_field_forces` (
  `id` int NOT NULL AUTO_INCREMENT,
  `code` int DEFAULT NULL,
  `dep_id` int DEFAULT NULL,
  `fullname` varchar(50) NOT NULL,
  `email` varchar(50) DEFAULT NULL,
  `password` varchar(100) NOT NULL,
  `web_password` varchar(100) DEFAULT NULL,
  `username` varchar(12) DEFAULT NULL,
  `contact_no` varchar(31) DEFAULT NULL,
  `nid` bigint DEFAULT NULL,
  `user_type` int NOT NULL DEFAULT '41',
  `status` tinyint NOT NULL DEFAULT '1',
  `deleted_at` timestamp NULL DEFAULT NULL,
  PRIMARY KEY (`id`) USING BTREE
) ENGINE=InnoDB;
INSERT INTO `master_field_forces` VALUES (1,1,10,'Invented Amo One','zzEMAILmarker@invented.example','zzPASSmarker','zzWEBmarker','amo9001','zzPHONEmarker',9990001112223,42,1,NULL),(2,2,11,'Invented O\\'Amo, Two','zzEMAILmarker2@invented.example','zz,PASS)marker','zz''WEBmarker','amo9002','zzPHONEmarker',NULL,42,1,NULL);
INSERT INTO `master_field_forces` VALUES (3,3,10,'Invented Rep','e@invented.example','zzPASSmarker','x','zz10001','zzPHONEmarker',1,41,1,NULL),(4,4,12,'Invented Gone','e@invented.example','zzPASSmarker',NULL,'amo9004',NULL,NULL,42,0,NULL),(5,5,99,'Invented Nowhere','e@invented.example','zzPASSmarker',NULL,'amo9005',NULL,NULL,42,1,NULL),(6,6,12,'Invented Short','e@invented.example','zzPASSmarker',NULL,'am1',NULL,NULL,42,1,NULL);
"""
DEP_SQL = """CREATE TABLE `master_dep` (
  `id` int NOT NULL AUTO_INCREMENT,
  `code` int DEFAULT NULL,
  `name` varchar(50) NOT NULL,
  `email` varchar(50) DEFAULT NULL,
  `contact_no` varchar(50) DEFAULT NULL,
  PRIMARY KEY (`id`) USING BTREE
) ENGINE=InnoDB;
INSERT INTO `master_dep` VALUES (10,5001,'Invented Dep A','zzEMAILmarker@invented.example','zzPHONEmarker'),(11,5002,'Invented Dep B',NULL,NULL),(12,5003,'Invented Dep C',NULL,NULL),(99,7777,'Invented Dep X',NULL,NULL);
"""
MARKERS = ["zzEMAILmarker", "zzPASSmarker", "zzWEBmarker", "zzPHONEmarker", "PASS)marker", "9990001112223"]


def master_rows():
    rows = []
    for zone, terr, route, rep, shops in (("5001", "T1", "R1", "zz10001", 3), ("5002", "T1", "R2", "", 2), ("5003", "T2", "R3", "", 2)):
        for i in range(shops):
            row = dict.fromkeys(m.MASTER_HEADER, "")
            row.update({
                "Wing Code": "1", "Wing": "Invented Wing", "Division Code": "D1", "Division": "Invented Division", "Territory Code": terr,
                "Territory": "Invented Territory " + terr, "House Code": "H1", "House": "Invented House", "Zone Code": zone, "Zone": "Invented Zone " + zone,
                "Route Code": route, "Route": "Invented Route " + route, "Sales_Rep_Id": rep, "Sales_Rep_Name": "Invented Rep" if rep else "",
                "Outlet Code": "%s-%d" % (route, i), "Outlet Name": "Invented Shop %s %d" % (route, i), "Owner Name": "Invented Owner zzOWNERmarker",
                "Contact Number": "01700000000",
            })
            rows.append([row[h] for h in m.MASTER_HEADER])
    return rows


class Fixture(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp(prefix="aron-bai-")
        self.addCleanup(shutil.rmtree, self.dir, True)
        self.master = self.write_csv("master-in.csv", [m.MASTER_HEADER] + master_rows())
        # The hierarchy workbook has its header on row 5 and an empty first column.
        blank = [""] * 4
        self.hierarchy = self.write_csv("hierarchy.csv", [blank, ["", "Wing > Division > Territory > Route > SR", "", ""], blank, blank,
                                                          ["", "Route Code", "Route", "SR ID", "SR Name"],
                                                          ["", "R1", "Invented Route R1", "ZZ10001", "Invented Rep"],
                                                          ["", "R2", "Invented Route R2", "ZZ10002", "Invented Rep Two"]])
        self.ff = self.write("ff.sql", FF_SQL)
        self.dep = self.write("dep.sql", DEP_SQL)
        self.out = os.path.join(self.dir, "out")

    def write(self, name, text):
        path = os.path.join(self.dir, name)
        with open(path, "w", encoding="utf-8", newline="") as f:
            f.write(text)
        return path

    def write_csv(self, name, rows):
        buf = io.StringIO()
        csv.writer(buf, lineterminator="\n").writerows(rows)
        return self.write(name, buf.getvalue())

    def args(self, *extra):
        return m.parser().parse_args(["--master-xlsb", self.master, "--hierarchy-xlsx", self.hierarchy, "--field-forces-sql", self.ff,
                                      "--dep-sql", self.dep, "--out-dir", self.out, "--national", "3", *extra])

    def read(self, name):
        with open(os.path.join(self.out, name), encoding="utf-8", newline="") as f:
            return list(csv.reader(f))

    def all_output_text(self):
        text = ""
        for name in os.listdir(self.out):
            with open(os.path.join(self.out, name), encoding="utf-8") as f:
                text += f.read()
        return text


class SqlDump(unittest.TestCase):
    def test_the_dropped_columns_never_leave_the_tokeniser(self):
        keep = {"id", "dep_id", "fullname", "username", "user_type", "status", "deleted_at", "password", "web_password", "nid", "email", "contact_no"}
        rows = list(m.sql_rows(FF_SQL, "master_field_forces", keep))
        self.assertEqual(len(rows), 6)
        for row in rows:
            self.assertEqual(set(row) & m.DROPPED, set(), "a dropped column is not returned even when the caller asks for it")
            for marker in MARKERS:
                self.assertNotIn(marker, repr(row))
        self.assertEqual(rows[0]["username"], "amo9001")
        self.assertEqual(rows[1]["fullname"], "Invented O'Amo, Two", "escapes, commas and brackets inside a string do not shift the columns")
        self.assertEqual(rows[1]["user_type"], "42")
        self.assertIsNone(rows[0]["deleted_at"])

    def test_a_broken_dump_is_refused_without_its_content(self):
        with self.assertRaises(m.Refused) as c:
            list(m.sql_rows(FF_SQL[:FF_SQL.index("zzWEBmarker") + 4], "master_field_forces", {"id"}))
        self.assertNotIn("zz", str(c.exception))
        with self.assertRaises(m.Refused):
            list(m.sql_rows("INSERT INTO `t` VALUES (1);", "t", {"id"}))


class OutDir(Fixture):
    def test_a_directory_inside_a_git_working_tree_is_refused(self):
        clone = os.path.join(self.dir, "clone")
        os.makedirs(os.path.join(clone, ".git"))
        self.out = os.path.join(clone, "data", "out")
        with self.assertRaises(m.Refused):
            m.run(self.args(), io.StringIO())
        self.assertFalse(os.path.exists(self.out), "nothing was created")
        # The repository this test lives in is refused as well.
        here = os.path.dirname(os.path.abspath(__file__))
        if m.inside_git_tree(here):
            with self.assertRaises(m.Refused):
                m.prepare_out_dir(os.path.join(here, "zz-out"))
            self.assertFalse(os.path.exists(os.path.join(here, "zz-out")))

    def link(self, target, name):
        """A symbolic link (or, on Windows without that right, a junction) to a directory; None when this machine can make neither."""
        path = os.path.join(self.dir, name)
        try:
            os.symlink(target, path, target_is_directory=True)
            return path
        except (OSError, NotImplementedError):
            pass
        try:
            import _winapi
            _winapi.CreateJunction(target, path)
            return path
        except (ImportError, AttributeError, OSError):
            return None

    def test_a_link_or_junction_into_a_git_working_tree_is_refused(self):
        clone = os.path.join(self.dir, "clone")
        os.makedirs(os.path.join(clone, ".git"))
        os.makedirs(os.path.join(clone, "data"))
        link = self.link(os.path.join(clone, "data"), "looks-outside")
        if link is None:
            self.skipTest("this machine can make neither a symbolic link nor a junction")
        self.assertTrue(m.inside_git_tree(link), "the guard resolves the link")
        # Both a new directory behind the link and the (empty) linked directory itself are refused, and nothing is written.
        for out in (os.path.join(link, "out"), link):
            self.out = out
            with self.assertRaises(m.Refused):
                m.run(self.args(), io.StringIO())
        self.assertEqual(os.listdir(os.path.join(clone, "data")), [], "nothing was created inside the working tree")
        # A link to a directory outside every working tree is fine, and the tool reports the real directory.
        plain = os.path.join(self.dir, "plain")
        os.makedirs(plain)
        ok = self.link(plain, "plain-link")
        self.assertEqual(m.prepare_out_dir(os.path.join(ok, "out")), os.path.realpath(os.path.join(plain, "out")))

    def test_a_non_empty_directory_is_refused_and_nothing_is_overwritten(self):
        os.makedirs(self.out)
        with open(os.path.join(self.out, "keep.txt"), "w") as f:
            f.write("kept")
        with self.assertRaises(m.Refused):
            m.run(self.args(), io.StringIO())
        self.assertEqual(os.listdir(self.out), ["keep.txt"])

    def test_main_reports_a_refusal_with_exit_code_2(self):
        os.makedirs(self.out)
        open(os.path.join(self.out, "x"), "w").close()
        self.assertEqual(m.main(["--master-xlsb", self.master, "--field-forces-sql", self.ff, "--dep-sql", self.dep, "--out-dir", self.out]), 2)


class Build(Fixture):
    def test_the_console_gets_counts_only(self):
        out = io.StringIO()
        self.assertEqual(m.run(self.args("--fill-reps-from-hierarchy"), out), 0)
        text = out.getvalue()
        for line in text.strip().splitlines()[:-1]:
            self.assertRegex(line, r"^[A-Za-z0-9 .()_-]+: [0-9]+$")
        for value in ["Invented", "invented", "amo9001", "zz10001", "ZZ10002", "5001", "R1-0", "01700000000", "zzOWNERmarker"] + MARKERS:
            self.assertNotIn(value, text)
        self.assertEqual(sorted(os.listdir(self.out)), ["exceptions.csv", "master.csv", "roster.csv", "summary.txt"])

    def test_no_output_file_carries_a_dropped_column(self):
        m.run(self.args("--fill-reps-from-hierarchy"), io.StringIO())
        text = self.all_output_text()
        for marker in MARKERS:
            self.assertNotIn(marker, text)

    def test_the_header_on_row_5_is_found_and_reps_are_filled_only_when_asked(self):
        m.run(self.args("--fill-reps-from-hierarchy"), io.StringIO())
        rows = self.read("master.csv")
        self.assertEqual(rows[0], m.MASTER_HEADER)
        rep = m.MASTER_HEADER.index("Sales_Rep_Id")
        route = m.MASTER_HEADER.index("Route Code")
        by_route = {}
        for r in rows[1:]:
            by_route.setdefault(r[route], set()).add(r[rep])
        self.assertEqual(by_route, {"R1": {"zz10001"}, "R2": {"ZZ10002"}, "R3": {""}}, "a rep of the master data is kept; an empty one is filled; a route the hierarchy lacks stays empty")
        self.assertEqual(len(rows), 1 + 7)
        shutil.rmtree(self.out)
        m.run(self.args(), io.StringIO())
        self.assertEqual({r[rep] for r in self.read("master.csv")[1:]}, {"zz10001", ""})

    def test_the_header_may_be_on_row_1_and_a_file_without_one_is_refused(self):
        rows = list(m.with_header(iter([["Route Code", "SR ID"], ["R1", "x"]]), ["Route Code", "SR ID"], ["Route Code", "SR ID"]))
        self.assertEqual(rows, [{"Route Code": "R1", "SR ID": "x"}])
        with self.assertRaises(m.Refused):
            list(m.with_header(iter([["a", "b"]] * 40), ["Route Code"], ["Route Code"]))

    def test_the_roster_follows_the_username_rules(self):
        m.run(self.args(), io.StringIO())
        rows = self.read("roster.csv")
        self.assertEqual(rows[0], m.ROSTER_HEADER)
        got = {(r[0], r[1], r[4], r[5]) for r in rows[1:]}
        self.assertEqual(got, {
            ("AMO", "amo9001", "zone", "5001"), ("AMO", "amo9002", "zone", "5002"),
            ("TSO", "tsot1", "territory", "T1"), ("TSO", "tsot2", "territory", "T2"), ("DMO", "dmod1", "division", "D1"), ("WM", "wm1", "wing", "1"),
            ("NATIONAL", "national01", "national", ""), ("NATIONAL", "national02", "national", ""), ("NATIONAL", "national03", "national", ""),
        })
        for r in rows[1:]:
            self.assertEqual((r[7], r[8], r[9]), ("active", "", ""), "no phone and no e-mail reach the roster")
            # Intended change (review of 2026-12-04): Bangla for the phone roles only; an empty cell lets the roster load default the others to en.
            self.assertEqual(r[10], "bn" if r[0] in ("AMO", "TSO") else "", "locale: bn for AMO and TSO, the loader's default (en) for the rest")
        self.assertEqual(sorted(self.read("exceptions.csv")[1:]), [["amo_username_rule", "5003"], ["amo_zone_not_in_master", "7777"], ["zone_without_amo", "5003"]])

    def test_an_amo_username_the_roster_load_would_refuse_is_an_exception(self):
        # The roster load and the database accept ^[a-z][a-z0-9]{3,31}$ for an AMO: one bad row there refuses the whole file.
        geo = {"wing": {}, "division": {}, "territory": {}, "zone": {str(5000 + i): "Z" for i in range(1, 8)}}
        deps = [{"id": str(i), "code": str(5000 + i)} for i in range(1, 8)]
        names = ["amo.9001", "amo_9002", "amo-9003", "amo", "a" + "1" * 32, "9amo004", "amo9007"]
        ffs = [{"user_type": "42", "status": "1", "deleted_at": None, "dep_id": str(i), "username": n, "fullname": "Invented"} for i, n in enumerate(names, 1)]
        b = m.Build()
        rows = m.build_roster(b, geo, set(), ffs, deps, 0)
        self.assertEqual([(r[0], r[1], r[5]) for r in rows], [("AMO", "amo9007", "5007")])
        self.assertEqual(sorted(x for x in b.exceptions if x[0] == "amo_username_rule"), [("amo_username_rule", str(5000 + i)) for i in range(1, 7)])
        # The other roles keep the general rule (dot, underscore and hyphen allowed).
        self.assertTrue(m.USERNAME.match("tso-t_1.x"))

    def test_a_username_taken_by_a_rep_is_an_exception_not_a_second_account(self):
        b = m.Build()
        geo = {"wing": {"1": "W"}, "division": {}, "territory": {"01": "T"}, "zone": {}}
        rows = m.build_roster(b, geo, {"tso01"}, [], [], 0)
        self.assertEqual([r[1] for r in rows], ["wm1"])
        self.assertEqual(b.exceptions, [("tso_username_taken", "01")])


if __name__ == "__main__":
    unittest.main()
