#!/usr/bin/env python3
"""Builds the two input files of the real-account run (docs/reference/real-accounts.md) from the owner's local files:

  master.csv      the master-data workbook as the CSV the master loader reads (32 columns), optionally with the rep of a
                  route filled in from the hierarchy workbook where the master data has none
  roster.csv      the supervisor and portal roster the roster loader reads: one AMO per field-force row of type 42,
                  one TSO per territory, one DMO per division, one Wing Manager per wing, N national users
  exceptions.csv  kind,code: what could not be resolved (codes of the hierarchy only)
  summary.txt     counts

The inputs are personal data.  Rules of this tool:
  * it never prints a row or a value: the console gets COUNTS only;
  * the columns password, web_password, nid, email and contact_no of a SQL dump are dropped while the dump is
    tokenised: their characters are skipped, never copied into a string;
  * the output directory must be new or empty and must not be inside a git working tree; files are owner-only.

Run (python -I, with openpyxl and pyxlsb importable):
  python -I tools/data/build_account_inputs.py --master-xlsb <file> --hierarchy-xlsx <file> \
      --field-forces-sql <master_field_forces.sql> --dep-sql <master_dep.sql> --out-dir <a new directory outside the repository>

A .csv file is accepted wherever a workbook is (the tests use that).
"""
import argparse
import collections
import csv
import os
import re
import sys

DROPPED = frozenset({"password", "web_password", "nid", "email", "contact_no"})

MASTER_HEADER = [
    "Wing Code", "Wing", "Division Code", "Division", "Territory Code", "Territory", "House Code", "House", "Zone Code", "Zone",
    "Route Code", "Route", "Visit Frequency", "Visit Day", "Sales_Rep_Id", "Sales_Rep_Name", "Phone_No", "Outlet Code", "Outlet Name",
    "Owner Name", "Contact Number", "Address", "Cluster Name", "Cluster Type", "Status", "Latitude", "Longitude", "Geo Classification",
    "Channel", "Sub-Channel", "Created At", "Updated At",
]
ROSTER_HEADER = ["role", "username", "employee_code", "display_name", "scope_kind", "scope_codes", "brands", "status", "phone", "email", "locale"]

USERNAME = re.compile(r"^[a-z][a-z0-9._-]{2,39}$")
# The AMO logs in on the phone: the roster load and the database check app_user_memo_username accept letters and digits only,
# 4 to 32 characters.  A field-force username outside that rule goes to exceptions.csv, or the whole roster would be refused.
AMO_USERNAME = re.compile(r"^[a-z][a-z0-9]{3,31}$")
# The roster load defaults an EMPTY locale cell to bn for these roles and to en for every other one.
BANGLA_ROLES = frozenset({"AMO", "TSO"})
CODE = re.compile(r"^[A-Za-z0-9_-]+$")
AMO_USER_TYPE = "42"
NAME_MAX = 80
HEADER_SEARCH_ROWS = 30


class Refused(Exception):
    """A refusal: the message never carries a value of an input file."""


# ---------------------------------------------------------------- output guard

def inside_git_tree(path):
    """True when the path, with every link and junction RESOLVED, lies inside a git working tree."""
    p = os.path.realpath(path)
    while True:
        if os.path.exists(os.path.join(p, ".git")):
            return True
        parent = os.path.dirname(p)
        if parent == p:
            return False
        p = parent


def prepare_out_dir(path):
    """The directory the files go to: outside every git working tree, new or empty, owner-only."""
    if not path:
        raise Refused("--out-dir is required")
    if inside_git_tree(path):
        raise Refused("the output directory is inside a git working tree: choose a directory outside every repository")
    if os.path.exists(path):
        if not os.path.isdir(path):
            raise Refused("the output path exists and is not a directory")
        if os.listdir(path):
            raise Refused("the output directory is not empty: choose a new directory")
    else:
        os.makedirs(path, mode=0o700)
    # Checked again on the directory that now exists: a link or junction on the way is resolved to where it really points.
    if inside_git_tree(path):
        try:
            os.rmdir(path)
        except OSError:
            pass
        raise Refused("the output directory is inside a git working tree: choose a directory outside every repository")
    try:
        os.chmod(path, 0o700)
    except OSError:
        pass
    return os.path.realpath(path)


def open_new(path):
    """A new owner-only text file; an existing file is never overwritten."""
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    return os.fdopen(fd, "w", encoding="utf-8", newline="")


# ---------------------------------------------------------------- SQL dump reader

def sql_columns(text, table):
    m = re.search(r"CREATE TABLE `%s` \((.*?)\n\) ENGINE" % re.escape(table), text, re.S)
    if not m:
        raise Refused("the SQL file has no CREATE TABLE for " + table)
    return re.findall(r"^\s*`([^`]+)`", m.group(1), re.M)


def sql_rows(text, table, keep):
    """The rows of `INSERT INTO table VALUES (...),(...)` as dicts of the columns in `keep`.

    A column that is not kept, and every column of DROPPED whatever `keep` says, is skipped character by character:
    its value is never copied out of the dump.
    """
    cols = sql_columns(text, table)
    flags = [c in keep and c not in DROPPED for c in cols]
    marker = "INSERT INTO `%s` VALUES " % table
    pos = 0
    n = len(text)
    try:
        while True:
            start = text.find(marker, pos)
            if start < 0:
                return
            i = start + len(marker)
            while i < n and text[i] == "(":
                i += 1
                row = {}
                col = 0
                while True:
                    want = col < len(flags) and flags[col]
                    ch = text[i]
                    if ch == "'":
                        i += 1
                        buf = [] if want else None
                        while True:
                            ch = text[i]
                            if ch == "\\":
                                if want:
                                    buf.append(text[i + 1])
                                i += 2
                            elif ch == "'":
                                if text[i + 1] == "'":
                                    if want:
                                        buf.append("'")
                                    i += 2
                                else:
                                    i += 1
                                    break
                            else:
                                if want:
                                    buf.append(ch)
                                i += 1
                        if want:
                            row[cols[col]] = "".join(buf)
                    else:
                        j = i
                        while text[j] not in ",)":
                            j += 1
                        if want:
                            tok = text[i:j].strip()
                            row[cols[col]] = None if tok == "NULL" else tok
                        i = j
                    col += 1
                    if text[i] == ",":
                        i += 1
                        continue
                    i += 1
                    break
                if col != len(cols):
                    raise Refused("a row of %s has another number of values than the table has columns" % table)
                yield row
                if i < n and text[i] == ",":
                    i += 1
            pos = i
    except IndexError:
        raise Refused("the SQL file of %s ends inside a row" % table) from None


def read_sql(path, table, keep):
    try:
        with open(path, encoding="utf-8") as f:
            text = f.read()
    except OSError:
        raise Refused("cannot read the SQL file of " + table) from None
    return list(sql_rows(text, table, keep))


# ---------------------------------------------------------------- table readers

def cell_text(v):
    if v is None:
        return ""
    if isinstance(v, bool):
        return "true" if v else "false"
    if isinstance(v, float):
        return str(int(v)) if v == int(v) and abs(v) < 1e15 else repr(v)
    return str(v).strip()


def table_rows(path, sheet=None):
    """Rows (lists of text) of a .xlsb, .xlsx or .csv file; `sheet` picks a sheet by name, else the first."""
    low = path.lower()
    try:
        if low.endswith(".csv"):
            with open(path, encoding="utf-8-sig", newline="") as f:
                for row in csv.reader(f):
                    yield [c.strip() for c in row]
        elif low.endswith(".xlsb"):
            from pyxlsb import open_workbook
            with open_workbook(path) as wb:
                name = sheet if sheet in wb.sheets else wb.sheets[0]
                with wb.get_sheet(name) as sh:
                    for row in sh.rows():
                        yield [cell_text(c.v) for c in row]
        elif low.endswith(".xlsx"):
            import openpyxl
            wb = openpyxl.load_workbook(path, read_only=True, data_only=True)
            try:
                ws = wb[sheet] if sheet in wb.sheetnames else wb.worksheets[0]
                for row in ws.iter_rows(values_only=True):
                    yield [cell_text(c) for c in row]
            finally:
                wb.close()
        else:
            raise Refused("an input must be a .xlsb, .xlsx or .csv file")
    except (OSError, ImportError, KeyError):
        raise Refused("cannot read an input workbook (file missing, or openpyxl / pyxlsb not importable)") from None


def norm(h):
    return re.sub(r"[^a-z0-9]", "", h.lower())


def with_header(rows, wanted, need):
    """Finds the header row (it is on row 5 of the hierarchy workbook, row 1 of the master data) and yields dicts.

    `wanted` are the column names looked for (matched by letters and digits only); a row is the header when it carries
    every name of `need`.
    """
    want = {norm(w): w for w in wanted}
    needn = {norm(x) for x in need}
    index = None
    for no, row in enumerate(rows, 1):
        if index is None:
            found = {}
            for i, c in enumerate(row):
                k = norm(c)
                if k in want and want[k] not in found:
                    found[want[k]] = i
            if needn <= {norm(k) for k in found}:
                index = found
            elif no >= HEADER_SEARCH_ROWS:
                raise Refused("no header row in the first %d rows of an input" % HEADER_SEARCH_ROWS)
            continue
        if not any(row):
            continue
        yield {name: (row[i] if i < len(row) else "") for name, i in index.items()}
    if index is None:
        raise Refused("an input has no header row")


# ---------------------------------------------------------------- the build

class Build:
    def __init__(self):
        self.counts = collections.OrderedDict()
        self.exceptions = []

    def count(self, key, n=1):
        self.counts[key] = self.counts.get(key, 0) + n

    def exception(self, kind, code):
        self.exceptions.append((kind, code))
        self.count("exception " + kind)


def hierarchy_reps(path):
    """route code -> (rep id, rep name) of the hierarchy workbook (sheet 'Route - SR', header on row 5)."""
    out = {}
    twice = set()
    for r in with_header(table_rows(path, "Route - SR"), ["Route Code", "SR ID", "SR Name"], ["Route Code", "SR ID"]):
        route, rep = r["Route Code"], r["SR ID"]
        if not route or not rep:
            continue
        if route in out and out[route][0].lower() != rep.lower():
            twice.add(route)
            if rep.lower() > out[route][0].lower():
                continue
        out[route] = (rep, r.get("SR Name", ""))
    return out, twice


def build_master(b, master_path, out_path, reps_by_route):
    """Writes master.csv and returns the hierarchy facts the roster needs."""
    geo = {"wing": {}, "division": {}, "territory": {}, "zone": {}}
    rep_ids = set()
    filled_routes = set()
    with open_new(out_path) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(MASTER_HEADER)
        for r in with_header(table_rows(master_path), MASTER_HEADER, ["Zone Code", "Outlet Name", "Territory Code"]):
            b.count("master rows")
            for level, code, name in (("wing", "Wing Code", "Wing"), ("division", "Division Code", "Division"), ("territory", "Territory Code", "Territory"), ("zone", "Zone Code", "Zone")):
                c = r.get(code, "")
                if c and c not in geo[level]:
                    geo[level][c] = r.get(name, "")
            rep = r.get("Sales_Rep_Id", "")
            if not rep:
                hit = reps_by_route.get(r.get("Route Code", "")) if reps_by_route is not None else None
                if hit:
                    r["Sales_Rep_Id"], r["Sales_Rep_Name"] = hit
                    rep = hit[0]
                    b.count("master rows with the rep filled from the hierarchy")
                    filled_routes.add(r["Route Code"])
                else:
                    b.count("master rows without a rep")
            if rep:
                rep_ids.add(rep.lower())
            w.writerow([r.get(h, "") for h in MASTER_HEADER])
    b.count("routes with the rep filled from the hierarchy", len(filled_routes))
    for level in ("wing", "division", "territory", "zone"):
        b.count(level + " codes in the master data", len(geo[level]))
    b.count("rep ids in master.csv", len(rep_ids))
    return geo, rep_ids


def position_name(prefix, name, code):
    return ("%s, %s" % (prefix, name or code))[:NAME_MAX]


def build_roster(b, geo, rep_ids, field_forces, deps, national):
    """The roster rows.  A username that breaks the rule or is taken twice is an exception, never a guessed name."""
    rows = []
    taken = set(rep_ids)

    def add(role, username, name, kind, code):
        if not (AMO_USERNAME if role == "AMO" else USERNAME).match(username):
            b.exception(role.lower() + "_username_rule", code)
            return False
        if username in taken:
            b.exception(role.lower() + "_username_taken", code)
            return False
        taken.add(username)
        rows.append([role, username, "", name, kind, code, "", "active", "", "", "bn" if role in BANGLA_ROLES else ""])
        b.count("roster " + role)
        return True

    dep_code = {d.get("id"): d.get("code") for d in deps}
    zones_with_amo = collections.Counter()
    for ff in field_forces:
        if ff.get("user_type") != AMO_USER_TYPE:
            continue
        b.count("field-force rows of type 42")
        if ff.get("status") != "1" or ff.get("deleted_at") is not None:
            b.count("field-force rows of type 42 not active (left out)")
            continue
        zone = dep_code.get(ff.get("dep_id")) or ""
        if zone not in geo["zone"]:
            b.exception("amo_zone_not_in_master", zone if CODE.match(zone) else "")
            continue
        username = (ff.get("username") or "").strip().lower()
        name = (ff.get("fullname") or "").strip()[:NAME_MAX] or position_name("AMO", geo["zone"][zone], zone)
        if add("AMO", username, name, "zone", zone):
            zones_with_amo[zone] += 1
    for zone in sorted(geo["zone"]):
        if zones_with_amo[zone] == 0:
            b.exception("zone_without_amo", zone)
        elif zones_with_amo[zone] > 1:
            b.exception("zone_with_two_amos", zone)

    for role, level, prefix, kind in (("TSO", "territory", "tso", "territory"), ("DMO", "division", "dmo", "division"), ("WM", "wing", "wm", "wing")):
        for code in sorted(geo[level]):
            if not CODE.match(code):
                b.exception(level + "_code_shape", "")
                continue
            add(role, prefix + code.lower(), position_name(role if role != "WM" else "Wing Manager", geo[level][code], code), kind, code)

    for i in range(1, national + 1):
        add("NATIONAL", "national%02d" % i, "National User %02d" % i, "national", "")
    return rows


def run(args, out=sys.stdout):
    b = Build()
    if args.national < 0 or args.national > 99:
        raise Refused("--national must be between 0 and 99")
    out_dir = prepare_out_dir(args.out_dir)
    reps_by_route = None
    if args.hierarchy_xlsx:
        reps_by_route, twice = hierarchy_reps(args.hierarchy_xlsx)
        b.count("hierarchy routes with a rep", len(reps_by_route))
        for route in sorted(twice):
            b.exception("hierarchy_route_with_two_reps", route if CODE.match(route) else "")
    if args.fill_reps_from_hierarchy and reps_by_route is None:
        raise Refused("--fill-reps-from-hierarchy needs --hierarchy-xlsx")
    geo, rep_ids = build_master(b, args.master_xlsb, os.path.join(out_dir, "master.csv"), reps_by_route if args.fill_reps_from_hierarchy else None)
    field_forces = read_sql(args.field_forces_sql, "master_field_forces", {"id", "dep_id", "fullname", "username", "user_type", "status", "deleted_at"})
    deps = read_sql(args.dep_sql, "master_dep", {"id", "code"})
    b.count("field-force rows", len(field_forces))
    b.count("dep rows", len(deps))
    roster = build_roster(b, geo, rep_ids, field_forces, deps, args.national)
    with open_new(os.path.join(out_dir, "roster.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(ROSTER_HEADER)
        w.writerows(roster)
    b.count("roster rows", len(roster))
    with open_new(os.path.join(out_dir, "exceptions.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["kind", "code"])
        w.writerows(b.exceptions)
    lines = ["%s: %d" % kv for kv in b.counts.items()]
    with open_new(os.path.join(out_dir, "summary.txt")) as f:
        f.write("\n".join(lines) + "\n")
    for line in lines:
        print(line, file=out)
    print("files written: master.csv, roster.csv, exceptions.csv, summary.txt", file=out)
    return 0


def parser():
    p = argparse.ArgumentParser(description="Build master.csv and roster.csv for the real-account run. Prints counts only.")
    p.add_argument("--master-xlsb", required=True, help="the master-data workbook (.xlsb, .xlsx or .csv)")
    p.add_argument("--hierarchy-xlsx", help="the hierarchy workbook (header on row 5; .xlsx or .csv of the sheet 'Route - SR')")
    p.add_argument("--field-forces-sql", required=True, help="the dump of master_field_forces")
    p.add_argument("--dep-sql", required=True, help="the dump of master_dep (dep code = zone code)")
    p.add_argument("--out-dir", required=True, help="a new or empty directory outside every git working tree")
    p.add_argument("--national", type=int, default=20, help="the number of national users (default 20)")
    p.add_argument("--fill-reps-from-hierarchy", action="store_true", help="fill the rep of a master row without one from the hierarchy workbook's route")
    return p


def main(argv=None):
    args = parser().parse_args(argv)
    try:
        return run(args)
    except Refused as e:
        print("refused: %s" % e, file=sys.stderr)
        return 2
    except Exception as e:  # never a traceback with a row in it
        print("failed: %s" % type(e).__name__, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
