#!/usr/bin/env python3
"""Tests of tools/data/build_vendor_inputs.py on SYNTHETIC rows only: every name, code, phone and password below is invented.
Run: python -I tools/data/tests/test_build_vendor_inputs.py
"""
import csv
import io
import os
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import build_vendor_inputs as m  # noqa: E402


def table(name, cols, rows):
    """A dump file of one table: `rows` are already SQL value lists; two INSERT lines when there is more than one row."""
    head = "CREATE TABLE `%s` (\n%s\n  PRIMARY KEY (`id`)\n) ENGINE=InnoDB;\n" % (name, "\n".join("  `%s` text," % c for c in cols))
    half = max(1, len(rows) // 2)
    lines = [rows[:half], rows[half:]] if len(rows) > 1 else [rows]
    return head + "".join("INSERT INTO `%s` VALUES %s;\n" % (name, ",".join(chunk)) for chunk in lines if chunk)


TABLES = {
    "master_locations": (["id", "code", "location_type", "parent_id", "slug"], [
        "(1,901,18,0,'Wing Invented')", "(2,902,19,99,'Division Invented')", "(3,903,21,2,'Territory Invented')", "(4,904,20,3,'House Invented')",
        "(5,905,18,0,'Wing Wrong Parent')",
    ]),
    "master_dep": (["id", "code", "name", "email", "status"], [
        "(10,7001,'Zone One','zzEMAILmarker',1)", "(11,7002,'Zone Two','zzEMAILmarker',1)", "(12,7003,'Zone No Chain','zzEMAILmarker',1)",
    ]),
    "master_dep_location_mapping": (["id", "dep_id", "location_type", "location_id", "status"], [
        "(1,10,18,1,1)", "(2,10,19,2,1)", "(3,10,21,3,1)", "(4,10,20,4,1)", "(5,11,18,1,1)", "(6,11,19,2,1)", "(7,11,21,3,1)", "(8,11,20,4,1)",
        "(9,12,18,1,1)", "(10,12,19,2,0)",
    ]),
    "master_section_configuration": (["id", "slug"], ["(1,'(Sat, Mon, Wed)')", "(3,'Daily')", "(7,'AMO')", "(10,'Daily')", "(11,'Daily')"]),
    "master_routes": (["id", "code", "slug", "dep_id", "type", "status"], [
        "(100,50001,'Route A',10,41,1)", "(101,50002,'BR',10,41,1)", "(102,1,'BR',10,41,1)", "(103,2,'Institutional Sales',10,41,1)",
        "(104,3,'AMO-Zone One',10,42,1)", "(105,50003,'Route Gone',10,41,0)", "(106,50004,'Route Two SRs',11,41,1)",
    ]),
    "master_sections": (["id", "route_id", "section_config_id", "status"], [
        "(200,100,1,1)", "(201,101,3,1)", "(202,102,10,1)", "(203,103,11,1)", "(204,104,7,1)", "(205,105,3,1)", "(206,106,3,1)",
    ]),
    "master_field_forces": (["id", "dep_id", "fullname", "email", "password", "web_password", "username", "contact_no", "nid", "user_type", "status", "deleted_at"], [
        "(1,10,'Invented Rep One','zzEMAILmarker','Zz1234567','zzWEBmarker','SR90001','1700000001',999,41,1,NULL)",
        "(2,10,'Invented Rep Two','zzEMAILmarker','it''s,Pw#1','zzWEBmarker','sr90002','8801700000002',999,41,1,NULL)",
        "(3,11,'Invented Rep Three','zzEMAILmarker','$2y$10$" + "a" * 53 + "','zzWEBmarker','sr90003','',999,41,1,NULL)",
        "(4,11,'Invented Rep Four','zzEMAILmarker','" + "ab" * 16 + "','zzWEBmarker','sr90004','',999,41,1,NULL)",
        "(5,10,'Invented Gone','zzEMAILmarker','Zz7654321','zzWEBmarker','sr90005','',999,41,0,NULL)",
        "(6,10,'amo7001','zzEMAILmarker','Am@12345','zzWEBmarker','amo7001','',999,42,1,NULL)",
        "(7,11,'AMO-Custom Name','zzEMAILmarker','Am#54321','zzWEBmarker','amo7002','',999,42,1,NULL)",
    ]),
    "master_ff_route_mapping": (["id", "field_force_id", "route_id", "start_date", "end_date", "status"], [
        "(1,1,100,'2026-01-10','2026-01-01',1)", "(2,2,101,NULL,NULL,1)", "(3,5,105,NULL,NULL,1)", "(4,3,106,NULL,NULL,1)", "(5,4,106,NULL,NULL,1)",
        "(6,6,104,NULL,NULL,1)",
    ]),
    "master_outlet_section_mapping": (["id", "outlet_id", "section_id", "status"], [
        "(1,1001,200,1)", "(2,1002,200,1)", "(3,1003,201,1)", "(4,1004,205,1)", "(5,1005,200,1)", "(6,1005,201,1)", "(7,1006,200,0)", "(8,1007,206,1)",
        "(9,1008,200,1)",
    ]),
    "master_category": (["id", "parent", "type", "slug", "display_label"], [
        "(29,0,5,'DCC Channel','DCC Channel')", "(30,0,5,'Astha Channel','Astha Channel')", "(31,0,5,'GT Channel','GT Channel')",
        "(32,29,27,'DCC','DCC')", "(33,30,27,'Gold','Gold')", "(38,31,27,'GT','GT')", "(64,0,26,'Urban','Urban')",
    ]),
    "master_clusters": (["id", "cluster_type_id", "slug", "display_label"], ["(1,160,'Cluster Invented','Cluster Invented')"]),
    "master_geo_config": (["id", "outlet_id", "latitude", "longitude", "allowable_distance", "status"], [
        "(1,1001,23.7001,90.4001,30,1)", "(2,1002,23.7002,90.4002,30,1)", "(3,1003,23.7003,90.4003,50,1)", "(4,1007,23.7007,90.4007,40,1)",
    ]),
    "master_outlet_classifications": (["id", "outlet_id", "category_type", "category_id", "status"], [
        "(1,1001,27,38,1)", "(2,1001,26,64,1)", "(3,1002,27,33,1)", "(4,1003,27,32,1)", "(5,1007,27,38,1)", "(6,1008,27,38,1)",
    ]),
    "master_outlets": (["id", "name", "owner_name", "contact_number", "address", "nid", "tin", "trade_license", "outlet_code", "cluster_type", "cluster_id", "status", "created_at", "updated_at"], [
        "(1001,'Shop \\'One\\'','Owner One','01700000011','','zzNIDmarker','zzTINmarker','zzTLmarker','" + "\ufeff" + "OUT1001',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1002,'Shop Two','Owner Two','01700000012','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1002',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1003,'Shop Three','Owner Three','01700000013','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1003',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1004,'Shop On Gone Route','Owner','01700000014','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1004',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1005,'Shop Twice Mapped','Owner','01700000015','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1005',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1006,'Shop Unmapped','Owner','01700000016','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1006',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1007,'Shop No Rep','Owner','01700000017','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1007',160,1,1,'2026-01-05 10:00:00',NULL)",
        "(1008,'Shop Closed','Owner','01700000018','','zzNIDmarker','zzTINmarker','zzTLmarker','OUT1008',160,1,0,'2026-01-05 10:00:00',NULL)",
    ]),
}
SECRETS = ["Zz1234567", "it's,Pw#1", "Am@12345", "Am#54321", "Zz7654321", "zzWEBmarker", "zzEMAILmarker", "zzNIDmarker", "zzTINmarker", "zzTLmarker"]
PEOPLE = ["Invented Rep", "Owner One", "Shop Two", "01700000011", "1700000001"]


class VendorInputsTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="aron-vendor-test-")
        self.dump = os.path.join(self.tmp, "dump")
        os.mkdir(self.dump)
        for name, (cols, rows) in TABLES.items():
            with open(os.path.join(self.dump, name + ".sql"), "w", encoding="utf-8", newline="\n") as f:
                f.write(table(name, cols, rows))
        self.out = os.path.join(self.tmp, "out")

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def build(self, *extra):
        console = io.StringIO()
        code = m.run(m.parser().parse_args(["--dump-dir", self.dump, "--out-dir", self.out, *extra]), out=console)
        self.assertEqual(code, 0)
        return console.getvalue()

    def rows(self, name):
        with open(os.path.join(self.out, name), encoding="utf-8", newline="") as f:
            return list(csv.DictReader(f))

    def test_master_rows_follow_the_vendor_tables(self):
        self.build()
        rows = {r["Outlet Code"]: r for r in self.rows("master.csv")}
        # 1004 is on an inactive route, 1005 has two active mappings, 1006 has none, 1008 is closed itself.
        self.assertEqual(sorted(rows), ["OUT1001", "OUT1002", "OUT1003", "OUT1007"])
        one = rows["OUT1001"]  # the zero-width character in front of the code is gone
        self.assertEqual([one[k] for k in ("Wing Code", "Division Code", "Territory Code", "House Code", "Zone Code", "Route Code")], ["901", "902", "903", "904", "7001", "50001"])
        self.assertEqual(one["Wing"], "Wing Invented")  # from the mapping rows, never from parent_id
        self.assertEqual((one["Visit Frequency"], one["Visit Day"]), ("", "(Sat, Mon, Wed)"))
        self.assertEqual((one["Sales_Rep_Id"], one["Phone_No"]), ("sr90001", "1700000001"))  # lower case; the mapping that ends before it starts still counts
        self.assertEqual((one["Outlet Name"], one["Channel"], one["Sub-Channel"], one["Geo Classification"]), ("Shop 'One'", "GT Channel", "--", "Urban"))
        self.assertEqual((one["Latitude"], one["Longitude"], one["Cluster Name"]), ("23.7001", "90.4001", "Cluster Invented"))
        self.assertEqual((rows["OUT1002"]["Channel"], rows["OUT1002"]["Sub-Channel"]), ("Astha Channel", "Gold"))
        # A route named BR whose section is an ordinary one stays a normal route; the per-zone BR (configuration 10) is not one.
        self.assertEqual((rows["OUT1003"]["Route Code"], rows["OUT1003"]["Sales_Rep_Id"]), ("50002", "sr90002"))
        self.assertEqual(rows["OUT1007"]["Sales_Rep_Id"], "")  # two SRs on one route: nobody is guessed

    def test_roster_has_todays_amo_usernames_and_numbered_positions(self):
        self.build()
        rows = {r["username"]: r for r in self.rows("roster.csv")}
        self.assertEqual(sorted(rows), ["amo7001", "amo7002", "dmo902", "tso903", "wm901"])
        self.assertEqual((rows["amo7001"]["display_name"], rows["amo7001"]["scope_kind"], rows["amo7001"]["scope_codes"]), ("AMO-Zone One", "zone", "7001"))
        self.assertEqual(rows["amo7002"]["display_name"], "AMO-Custom Name")
        self.assertEqual((rows["tso903"]["role"], rows["tso903"]["scope_kind"], rows["tso903"]["scope_codes"]), ("TSO", "territory", "903"))
        self.assertEqual((rows["dmo902"]["scope_kind"], rows["wm901"]["scope_kind"]), ("division", "wing"))
        with open(os.path.join(self.out, "exceptions.csv"), encoding="utf-8") as f:
            self.assertIn("zone_without_full_chain,7003", f.read())

    def test_radius_is_one_row_per_territory_and_one_per_outlet_that_differs(self):
        self.build()
        self.assertEqual([(r["scope_kind"], r["scope_code"], r["radius_m"]) for r in self.rows("geo-radius.csv")], [("territory", "903", "30"), ("outlet", "OUT1003", "50"), ("outlet", "OUT1007", "40")])

    def test_without_the_switch_no_password_is_read_or_written(self):
        console = self.build()
        self.assertFalse(os.path.exists(os.path.join(self.out, "passwords.csv")))
        for name in os.listdir(self.out):
            with open(os.path.join(self.out, name), encoding="utf-8") as f:
                text = f.read()
            for s in SECRETS:
                self.assertNotIn(s, text, name)
        for s in SECRETS + PEOPLE:
            self.assertNotIn(s, console)

    def test_passwords_go_to_one_file_only_and_hash_shaped_values_are_held(self):
        console = self.build("--with-passwords")
        with open(os.path.join(self.out, "passwords.csv"), encoding="utf-8", newline="") as f:
            got = list(csv.reader(f))
        # Active SR and AMO only, the value byte for byte (quote and comma included); the bcrypt-shaped and the 32-hex value are not written.
        self.assertEqual(got, [["username", "password"], ["sr90001", "Zz1234567"], ["sr90002", "it's,Pw#1"], ["amo7001", "Am@12345"], ["amo7002", "Am#54321"]])
        for name in ("master.csv", "roster.csv", "geo-radius.csv", "exceptions.csv", "summary.txt"):
            with open(os.path.join(self.out, name), encoding="utf-8") as f:
                text = f.read()
            for s in SECRETS:
                self.assertNotIn(s, text, name)
        for s in SECRETS + PEOPLE:
            self.assertNotIn(s, console)
        self.assertIn("passwords written: 4", console)
        self.assertIn("passwords hash-shaped (not written): 2", console)
        with open(os.path.join(self.out, "summary.txt"), encoding="utf-8") as f:
            self.assertIn("distinct password values: 4", f.read())

    def test_purge_overwrites_and_deletes_and_refuses_a_foreign_directory(self):
        self.build("--with-passwords")
        self.assertEqual(m.main(["purge", "--out-dir", self.out]), 0)
        self.assertFalse(os.path.exists(self.out))
        os.mkdir(self.out)
        with open(os.path.join(self.out, "keep.txt"), "w") as f:
            f.write("x")
        self.assertEqual(m.main(["purge", "--out-dir", self.out]), 2)
        self.assertTrue(os.path.exists(os.path.join(self.out, "keep.txt")))

    def test_the_output_directory_must_be_new_and_outside_a_repository(self):
        os.mkdir(self.out)
        with open(os.path.join(self.out, "x"), "w") as f:
            f.write("x")
        with self.assertRaises(m.Refused):
            self.build()
        repo = os.path.join(self.tmp, "repo")
        os.makedirs(os.path.join(repo, ".git"))
        with self.assertRaises(m.Refused):
            m.run(m.parser().parse_args(["--dump-dir", self.dump, "--out-dir", os.path.join(repo, "out")]), out=io.StringIO())

    def test_a_skipped_column_is_never_copied(self):
        path = os.path.join(self.dump, "master_field_forces.sql")
        rows = list(m.stream_rows(path, "master_field_forces", {"id", "password", "web_password", "nid", "email", "username"}))
        self.assertEqual(len(rows), 7)
        self.assertEqual(sorted(rows[0]), ["id", "username"])
        with_secret = list(m.stream_rows(path, "master_field_forces", {"id", "password", "web_password"}, secret_ok=True))
        self.assertEqual(sorted(with_secret[0]), ["id", "password"])
        self.assertEqual(with_secret[1]["password"], "it's,Pw#1")


if __name__ == "__main__":
    unittest.main()
