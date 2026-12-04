#!/usr/bin/env python3
"""Joins the credential files of the first-password batch with master.csv and roster.csv into the six workbooks of
docs/reference/credentials-plan.md: SR, AMO, TSO, DMO, Wing Manager and National User logins.

The credential files hold plaintext first passwords.  Rules of this tool:
  * it prints COUNTS only, never a username, a name or a password;
  * the output directory must be new or empty and must not be inside a git working tree (the same guard as
    build_account_inputs.py);
  * EVERY cell is written as text, so a value that starts with = + - or @ is shown, never run as a formula.

Run (python -I, with openpyxl importable):
  python -I tools/data/make_credential_workbooks.py --credentials-dir <the downloaded first-passwords directory> \
      --master-csv <master.csv> --roster-csv <roster.csv> --out-dir <a new directory outside the repository>
"""
import argparse
import collections
import csv
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_account_inputs import Refused, prepare_out_dir  # noqa: E402

CREDENTIAL_COLUMNS = ["username", "password", "role", "zone_code", "territory_code"]

WING = ["wing code", "wing"]
DIVISION = ["division code", "division"] + WING
TERRITORY = ["territory code", "territory"] + DIVISION
ZONE = ["zone code", "zone"] + TERRITORY
BOOKS = collections.OrderedDict([
    ("SR", ("SR logins.xlsx", ["username", "name", "initial password", "routes"] + ZONE + ["house code", "house"])),
    ("AMO", ("AMO logins.xlsx", ["username", "name", "initial password"] + ZONE)),
    ("TSO", ("TSO logins.xlsx", ["username", "name", "initial password"] + TERRITORY)),
    ("DMO", ("DMO logins.xlsx", ["username", "name", "initial password"] + DIVISION)),
    ("WM", ("Wing Manager logins.xlsx", ["username", "name", "initial password"] + WING)),
    ("NATIONAL", ("National User logins.xlsx", ["username", "name", "initial password"])),
])
READ_ME = [
    "These are first-time passwords. Each one works once: the first login asks for a new password.",
    "A first-time password stops working on its expiry date. An administrator can issue a new one.",
    "Give each person only their own row. Do not forward this file. Delete it when the hand-over is done.",
    "The sheet 'exceptions' lists accounts this file could not describe fully (codes only).",
]


def read_csv(path, need):
    try:
        with open(path, encoding="utf-8-sig", newline="") as f:
            r = csv.DictReader(f)
            if r.fieldnames is None or not set(need) <= {h.strip() for h in r.fieldnames}:
                raise Refused("an input file lacks a column it must have")
            for row in r:
                yield {(k or "").strip(): (v or "").strip() for k, v in row.items()}
    except OSError:
        raise Refused("cannot read an input file") from None


def credentials(directory):
    """Every .csv under the directory with the batch's header; username -> (password, role)."""
    if not os.path.isdir(directory):
        raise Refused("--credentials-dir is not a directory")
    out = {}
    files = 0
    for root, _, names in sorted(os.walk(directory)):
        for name in sorted(names):
            if not name.lower().endswith(".csv"):
                continue
            files += 1
            for row in read_csv(os.path.join(root, name), ["username", "password"]):
                if row["username"] in out:
                    raise Refused("a username is in the credential files twice: use the files of ONE run")
                out[row["username"]] = (row["password"], row.get("role", ""))
    return out, files


def master_facts(path):
    """Hierarchy names by code and, per rep, the routes and the place."""
    geo = {"zone": {}, "territory": {}, "division": {}, "wing": {}}
    reps = {}
    for r in read_csv(path, ["Zone Code", "Territory Code", "Division Code", "Wing Code", "Sales_Rep_Id"]):
        wing = [r["Wing Code"], r.get("Wing", "")]
        division = [r["Division Code"], r.get("Division", "")] + wing
        territory = [r["Territory Code"], r.get("Territory", "")] + division
        zone = [r["Zone Code"], r.get("Zone", "")] + territory
        geo["wing"].setdefault(r["Wing Code"], wing)
        geo["division"].setdefault(r["Division Code"], division)
        geo["territory"].setdefault(r["Territory Code"], territory)
        geo["zone"].setdefault(r["Zone Code"], zone)
        rep = r["Sales_Rep_Id"].lower()
        if rep:
            fact = reps.get(rep)
            if fact is None:
                fact = reps[rep] = {"name": r.get("Sales_Rep_Name", ""), "routes": collections.OrderedDict(), "place": zone + [r.get("House Code", ""), r.get("House", "")]}
            if r.get("Route Code"):
                fact["routes"].setdefault(r["Route Code"], r.get("Route", ""))
    return geo, reps


def text_sheet(ws, header, rows):
    """Writes every cell as TEXT (data type string, format @): nothing is ever a formula."""
    for i, line in enumerate([header] + rows, 1):
        for j, v in enumerate(line, 1):
            c = ws.cell(row=i, column=j)
            c.value = "" if v is None else str(v)
            c.data_type = "s"
            c.number_format = "@"


def run(args, out=sys.stdout):
    try:
        import openpyxl
    except ImportError:
        raise Refused("openpyxl is not importable") from None
    out_dir = prepare_out_dir(args.out_dir)
    creds, files = credentials(args.credentials_dir)
    geo, reps = master_facts(args.master_csv)
    roster = {r["username"]: r for r in read_csv(args.roster_csv, ["role", "username", "display_name", "scope_codes"])}
    print("credential files: %d, credentials: %d" % (files, len(creds)), file=out)

    rows = {role: [] for role in BOOKS}
    exceptions = {role: [] for role in BOOKS}
    other = 0
    for username in sorted(creds):
        password, role = creds[username]
        if role == "SR" or (not role and username in reps):
            fact = reps.get(username.lower())
            if fact is None:
                exceptions["SR"].append(["not_in_master", username])
                rows["SR"].append([username, "", password, ""] + [""] * (len(ZONE) + 2))
            else:
                routes = "; ".join("%s %s" % (c, n) if n else c for c, n in fact["routes"].items())
                rows["SR"].append([username, fact["name"], password, routes] + fact["place"])
            continue
        entry = roster.get(username)
        role = role or (entry["role"] if entry else "")
        if role not in BOOKS:
            other += 1
            continue
        if entry is None:
            exceptions[role].append(["not_in_roster", username])
            rows[role].append([username, "", password] + [""] * (len(BOOKS[role][1]) - 3))
            continue
        level = {"AMO": "zone", "TSO": "territory", "DMO": "division", "WM": "wing"}.get(role)
        place = []
        if level:
            code = entry["scope_codes"].split(";")[0].strip()
            place = geo[level].get(code)
            if place is None:
                exceptions[role].append(["scope_not_in_master", username])
                place = [code] + [""] * (len(BOOKS[role][1]) - 4)
        rows[role].append([username, entry["display_name"], password] + place)
    for username, entry in sorted(roster.items()):
        if entry["role"] in BOOKS and username not in creds:
            exceptions[entry["role"]].append(["no_credential_in_these_files", username])

    for role, (name, header) in BOOKS.items():
        wb = openpyxl.Workbook()
        ws = wb.active
        ws.title = "logins"
        text_sheet(ws, header, rows[role])
        text_sheet(wb.create_sheet("exceptions"), ["kind", "username"], exceptions[role])
        text_sheet(wb.create_sheet("read me"), ["first login"], [[line] for line in READ_ME])
        path = os.path.join(out_dir, name)
        fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o600)
        with os.fdopen(fd, "wb") as f:
            wb.save(f)
        print("%s: %d logins, %d exceptions" % (role, len(rows[role]), len(exceptions[role])), file=out)
    print("credentials of other roles (in no workbook): %d" % other, file=out)
    print("workbooks written: %d" % len(BOOKS), file=out)
    return 0


def parser():
    p = argparse.ArgumentParser(description="Write the six login workbooks. Prints counts only.")
    p.add_argument("--credentials-dir", required=True, help="the directory of credential CSVs of ONE first-password run")
    p.add_argument("--master-csv", required=True)
    p.add_argument("--roster-csv", required=True)
    p.add_argument("--out-dir", required=True, help="a new or empty directory outside every git working tree")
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
