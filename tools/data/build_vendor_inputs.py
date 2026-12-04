#!/usr/bin/env python3
"""Builds the input files of the final-account run (docs/runbooks/real-accounts-final.md) from the VENDOR TABLES, the
source of truth the owner named on 2026-12-04 (D-ACCOUNTS-VENDOR-02), instead of the older workbooks:

  master.csv      one row per outlet with an active section mapping on an active normal SR route: the 32 columns the
                  master loader reads (hierarchy, route, visit days, the route's SR, outlet, pin, cluster, channel)
  roster.csv      one AMO per active field-force row of type 42 (today's username), and the numbered position accounts
                  tso<territory code>, dmo<division code>, wm<wing code> with their hierarchy scope
  geo-radius.csv  scope_kind,scope_code,radius_m: the geofence distance of master_geo_config, one row per territory (its
                  most common value) and one row per outlet that differs from its territory
  passwords.csv   username,password of every active SR and AMO, ONLY with --with-passwords (owner, 2026-12-04: "Keep
                  current ones", D-ACCOUNTS-VENDOR-01); read by the ops command password-import, which hashes each value
                  before it reaches the database
  exceptions.csv  kind,code: what was held (codes of the hierarchy only)
  summary.txt     counts

The inputs are personal data and, with --with-passwords, clear-text passwords.  Rules of this tool:
  * it never prints a row or a value: the console and summary.txt get COUNTS only;
  * the columns web_password, nid, email, tin and the trade-licence columns are never read; `password` is read only by
    the function that writes passwords.csv, only with --with-passwords, and goes nowhere else;
  * the output directory must be new or empty and outside every git working tree; files are owner-only;
  * `purge --out-dir D` overwrites and deletes passwords.csv and then every other file of D.

Run (python -I):
  python -I tools/data/build_vendor_inputs.py --dump-dir <folder of the master_*.sql files> --out-dir <new directory> [--with-passwords]
  python -I tools/data/build_vendor_inputs.py purge --out-dir <that directory>
"""
import unicodedata
import argparse
import collections
import csv
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_account_inputs import (  # noqa: E402
    AMO_USERNAME, CODE, MASTER_HEADER, NAME_MAX, ROSTER_HEADER, USERNAME, Build, Refused, open_new, position_name, prepare_out_dir, sql_columns,
)

NEVER_READ = frozenset({"web_password", "nid", "email", "tin", "trade_license", "trade_license_no"})
SECRET = frozenset({"password"})

WING, DIVISION, HOUSE, TERRITORY = "18", "19", "20", "21"
SR_TYPE, AMO_TYPE = "41", "42"
CONFIG_AMO, CONFIG_BR, CONFIG_INSTITUTIONAL = "7", "10", "11"
SUB_CHANNEL, GEO_CLASS = "27", "26"
ZERO_WIDTH = re.compile("[​‌‍⁠﻿]")
SPACE = re.compile(r"\s+")
HASH_SHAPED = re.compile(r"^(\$2[aby]\$\d\d\$.{53}|\$argon2.*|[0-9a-fA-F]{32}|[0-9a-fA-F]{40}|[0-9a-fA-F]{64})$", re.S)
TOKEN = re.compile(r"'(?:[^'\\]|\\.|'')*'|[^,()']+|[(),]", re.S)
UNESCAPE = re.compile(r"\\(.)|''", re.S)
ESCAPES = {"n": "\n", "r": "\r", "t": "\t", "0": "\0", "Z": "\x1a"}


# ---------------------------------------------------------------- streaming SQL dump reader

def _text(token):
    body = token[1:-1]
    if "\\" not in body and "''" not in body:
        return body
    return UNESCAPE.sub(lambda m: "'" if m.group(1) is None else ESCAPES.get(m.group(1), m.group(1)), body)


def stream_rows(path, table, keep, secret_ok=False):
    """The rows of every `INSERT INTO table VALUES (...),(...)` line as dicts of the columns in `keep`, one line of the
    dump in memory at a time.

    A column that is not kept is matched and stepped over: its characters are never copied into a string.  A column of
    NEVER_READ is never kept; a column of SECRET only when `secret_ok` is set.
    """
    marker = "INSERT INTO `%s` VALUES " % table
    head = []
    cols = None
    flags = None
    try:
        with open(path, encoding="utf-8") as f:
            for line in f:
                if not line.startswith(marker):
                    if cols is None:
                        head.append(line)
                    continue
                if cols is None:
                    cols = sql_columns("".join(head), table)
                    head = None
                    flags = [c in keep and c not in NEVER_READ and (secret_ok or c not in SECRET) for c in cols]
                    n = len(cols)
                row = None
                col = 0
                for m in TOKEN.finditer(line, len(marker)):
                    first = line[m.start()]
                    if row is None:
                        if first == "(":
                            row = {}
                            col = 0
                        continue
                    if first == ",":
                        col += 1
                    elif first == ")":
                        if col + 1 != n:
                            raise Refused("a row of %s has another number of values than the table has columns" % table)
                        yield row
                        row = None
                    elif first == "(":
                        raise Refused("the SQL file of %s has a row inside a row" % table)
                    elif col < n and flags[col]:
                        if first == "'":
                            row[cols[col]] = _text(m.group())
                        else:
                            tok = m.group().strip()
                            row[cols[col]] = None if tok == "NULL" else tok
                if row is not None:
                    raise Refused("the SQL file of %s ends inside a row" % table)
    except (OSError, UnicodeDecodeError):
        raise Refused("cannot read the SQL file of " + table) from None
    if cols is None:
        raise Refused("the SQL file of %s has no rows" % table)


def clean(v, limit=None):
    t = SPACE.sub(" ", ZERO_WIDTH.sub("", v or "")).strip()
    return t[:limit] if limit else t


# ---------------------------------------------------------------- the model

class Vendor:
    """What the small tables say: the tree of each zone, the routes and who serves them, the accounts."""

    def __init__(self, b, d):
        self.b = b
        t = lambda name: os.path.join(d, name + ".sql")  # noqa: E731
        self.dir = d
        loc = {r["id"]: r for r in stream_rows(t("master_locations"), "master_locations", {"id", "code", "slug", "location_type"})}
        deps = {r["id"]: r for r in stream_rows(t("master_dep"), "master_dep", {"id", "code", "name", "status"})}
        chain = collections.defaultdict(dict)
        for r in stream_rows(t("master_dep_location_mapping"), "master_dep_location_mapping", {"dep_id", "location_type", "location_id", "status"}):
            if r.get("status") == "1" and r.get("location_id") in loc:
                chain[r.get("dep_id")][r.get("location_type")] = loc[r["location_id"]]
        b.count("zones in master_dep", len(deps))
        # zone (dep id) -> the ten leading cells of a master.csv row
        self.zone = {}
        self.zone_code = {}
        self.geo = {"wing": {}, "division": {}, "territory": {}, "zone": {}}
        self.territory_of_zone = {}
        for dep_id, dep in deps.items():
            code = clean(dep.get("code"))
            c = chain.get(dep_id, {})
            levels = [c.get(k) for k in (WING, DIVISION, TERRITORY, HOUSE)]
            if dep.get("status") != "1" or not CODE.match(code) or any(x is None or not CODE.match(clean(x.get("code"))) for x in levels):
                b.exception("zone_without_full_chain", code if CODE.match(code) else "")
                continue
            cells = []
            for x in levels:
                cells += [clean(x["code"]), clean(x.get("slug"), NAME_MAX)]
            cells += [code, clean(dep.get("name"), NAME_MAX)]
            self.zone[dep_id] = cells
            self.zone_code[dep_id] = code
            self.territory_of_zone[dep_id] = cells[4]
            for level, i in (("wing", 0), ("division", 2), ("territory", 4)):
                self.geo[level].setdefault(cells[i], cells[i + 1])
            self.geo["zone"][code] = cells[9]
        b.count("zones with a full chain", len(self.zone))
        for level in ("wing", "division", "territory"):
            b.count(level + "s reached by the chain", len(self.geo[level]))

        config = {r["id"]: clean(r.get("slug")) for r in stream_rows(t("master_section_configuration"), "master_section_configuration", {"id", "slug"})}
        routes = {r["id"]: r for r in stream_rows(t("master_routes"), "master_routes", {"id", "code", "slug", "dep_id", "type", "status"})}
        # section id -> (route cells, zone dep id, route id) for the sections of ACTIVE NORMAL SR routes only
        self.section = {}
        self.section_other = {}
        kinds = collections.Counter()
        self.normal_routes = set()
        self.amo_routes = set()
        for s in stream_rows(t("master_sections"), "master_sections", {"id", "route_id", "section_config_id", "status"}):
            r = routes.get(s.get("route_id"))
            if r is None:
                b.count("sections without a route")
                continue
            cfg = s.get("section_config_id")
            if r.get("type") == AMO_TYPE:
                kind = "amo"
            elif cfg == CONFIG_BR:
                kind = "br"
            elif cfg == CONFIG_INSTITUTIONAL:
                kind = "institutional"
            else:
                kind = "normal"
            active = r.get("status") == "1" and s.get("status") == "1"
            kinds[(kind, active)] += 1
            if kind == "amo" and active:
                self.amo_routes.add(r["id"])
            if kind != "normal" or not active or r.get("dep_id") not in self.zone or not CODE.match(clean(r.get("code"))):
                self.section_other[s["id"]] = kind if active else "inactive"
                continue
            self.normal_routes.add(r["id"])
            self.section[s["id"]] = ([clean(r["code"]), clean(r.get("slug"), NAME_MAX), "", config.get(cfg, "")], r["dep_id"], r["id"])
        for (kind, active), n in sorted(kinds.items()):
            b.count("routes %s %s" % (kind, "active" if active else "inactive"), n)
        b.count("active normal routes in a zone with a chain", len(self.normal_routes))

        # accounts
        self.sr = {}
        self.amo = {}
        for ff in stream_rows(t("master_field_forces"), "master_field_forces", {"id", "dep_id", "fullname", "username", "contact_no", "user_type", "status", "deleted_at"}):
            kind = ff.get("user_type")
            if kind not in (SR_TYPE, AMO_TYPE):
                continue
            label = "SR" if kind == SR_TYPE else "AMO"
            b.count("field-force rows " + label)
            if ff.get("status") != "1" or ff.get("deleted_at") is not None:
                b.count("field-force rows %s not active (left out)" % label)
                continue
            username = clean(ff.get("username")).lower()
            if not AMO_USERNAME.match(username):
                b.exception(label.lower() + "_username_rule", "")
                continue
            ff["username"] = username
            (self.sr if kind == SR_TYPE else self.amo)[ff["id"]] = ff
        b.count("active SR accounts", len(self.sr))
        b.count("active AMO accounts", len(self.amo))

        # route id -> the one active SR that serves it
        self.rep_of_route = {}
        twice = set()
        for m in stream_rows(t("master_ff_route_mapping"), "master_ff_route_mapping", {"field_force_id", "route_id", "status"}):
            if m.get("status") != "1":
                continue
            route, ff = m.get("route_id"), m.get("field_force_id")
            if route in self.normal_routes and ff in self.sr:
                if self.rep_of_route.setdefault(route, ff) != ff:
                    twice.add(route)
        for route in twice:
            del self.rep_of_route[route]
            b.exception("route_with_two_srs", clean(routes[route].get("code")))
        b.count("active normal routes with one SR", len(self.rep_of_route))
        b.count("active normal routes without an SR", len(self.normal_routes) - len(self.rep_of_route))
        with_route = set(self.rep_of_route.values())
        b.count("active SR accounts without a route (no account is made: the master load creates an SR from its route)", len(self.sr) - len(with_route))
        self.sr_with_route = with_route


# ---------------------------------------------------------------- master.csv and geo-radius.csv

def digits(v):
    return re.sub(r"\D", "", v or "")


def build_master(b, v, out_dir):
    d = v.dir
    t = lambda name: os.path.join(d, name + ".sql")  # noqa: E731
    section_of = {}
    twice = set()
    for m in stream_rows(t("master_outlet_section_mapping"), "master_outlet_section_mapping", {"outlet_id", "section_id", "status"}):
        if m.get("status") != "1":
            continue
        o = m.get("outlet_id")
        if o in section_of:
            twice.add(o)
        section_of[o] = m.get("section_id")
    b.count("outlets with an active section mapping", len(section_of))
    b.count("outlets with two active mappings (held)", len(twice))
    for o in twice:
        del section_of[o]
    wanted = {o for o, s in section_of.items() if s in v.section}
    other = collections.Counter(v.section_other.get(s, "section_unknown") for o, s in section_of.items() if s not in v.section)
    for k, n in sorted(other.items()):
        b.count("outlets left out: route %s" % k, n)

    category = {r["id"]: r for r in stream_rows(t("master_category"), "master_category", {"id", "parent", "type", "display_label", "slug"})}

    def label(cid):
        c = category.get(cid)
        return clean((c.get("display_label") or c.get("slug")) if c else "", NAME_MAX)

    cluster = {r["id"]: (clean(r.get("display_label") or r.get("slug"), NAME_MAX), r.get("cluster_type_id"))
               for r in stream_rows(t("master_clusters"), "master_clusters", {"id", "cluster_type_id", "display_label", "slug"})}
    geo = {}
    for g in stream_rows(t("master_geo_config"), "master_geo_config", {"outlet_id", "latitude", "longitude", "allowable_distance", "status"}):
        o = g.get("outlet_id")
        if o in wanted and (g.get("status") == "1" or o not in geo):
            geo[o] = (g.get("latitude") or "", g.get("longitude") or "", g.get("allowable_distance") or "")
    sub, geo_class = {}, {}
    for c in stream_rows(t("master_outlet_classifications"), "master_outlet_classifications", {"outlet_id", "category_type", "category_id", "status"}):
        if c.get("status") != "1" or c.get("outlet_id") not in wanted:
            continue
        if c.get("category_type") == SUB_CHANNEL:
            sub[c["outlet_id"]] = c.get("category_id")
        elif c.get("category_type") == GEO_CLASS:
            geo_class[c["outlet_id"]] = c.get("category_id")

    radius = collections.defaultdict(collections.Counter)  # territory code -> radius -> outlets
    outlet_radius = []
    codes = collections.Counter()
    reps = set()
    with open_new(os.path.join(out_dir, "master.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(MASTER_HEADER)
        cluster_spelling = {}
        for o in stream_rows(t("master_outlets"), "master_outlets", {"id", "name", "owner_name", "contact_number", "address", "outlet_code", "cluster_type", "cluster_id", "status", "created_at", "updated_at"}):
            oid = o["id"]
            if oid not in wanted:
                continue
            if o.get("status") != "1":
                b.count("outlets left out: own status not active")
                continue
            code = clean(o.get("outlet_code"))
            if not code:
                b.count("outlets left out: no code")
                continue
            route_cells, zone, route = v.section[section_of[oid]]
            rep = v.sr.get(v.rep_of_route.get(route))
            rep_cells = [rep["username"], clean(rep.get("fullname"), NAME_MAX) or rep["username"], digits(rep.get("contact_no"))] if rep else ["", "", ""]
            if rep:
                reps.add(rep["username"])
            else:
                b.count("master rows without a rep (the loader archives the outlet)")
            cl = cluster.get(o.get("cluster_id"), ("", None))
            if not cl[0]:
                b.count("master rows without a cluster")
            else:
                # The database holds ONE cluster per zone and normalised name (app.norm_cluster_name: NFC, spaces collapsed, lower
                # case; V0191). Vendor labels that differ only by case, spacing or composition take the first spelling seen.
                key = (zone, " ".join(unicodedata.normalize("NFC", cl[0]).split()).lower())
                first = cluster_spelling.setdefault(key, cl[0])
                if first != cl[0]:
                    b.count("master rows whose cluster label was aligned to the zone's first spelling")
                    cl = (first, cl[1])
            g = geo.get(oid, ("", "", ""))
            lat, lng = (g[0], g[1]) if g[0] not in ("", "0") and g[1] not in ("", "0") else ("", "")
            if not lat:
                b.count("master rows without a pin")
            sc = category.get(sub.get(oid))
            channel = label(sc.get("parent")) if sc else ""
            sub_label = label(sub.get(oid))
            if sc and re.sub(r"[^a-z0-9]", "", sub_label.lower()) in (re.sub(r"[^a-z0-9]", "", channel.lower()), re.sub(r"[^a-z0-9]", "", channel.lower()).replace("channel", "")):
                sub_label = "--"
            if not sc:
                b.count("master rows without a channel")
            w.writerow(v.zone[zone] + route_cells + rep_cells + [
                code, clean(o.get("name")), clean(o.get("owner_name")), digits(o.get("contact_number")), clean(o.get("address")), cl[0],
                label(cl[1]) or label(o.get("cluster_type")), "Active", lat, lng, label(geo_class.get(oid)), channel, sub_label,
                clean(o.get("created_at")), clean(o.get("updated_at")),
            ])
            b.count("master rows")
            codes[code] += 1
            try:
                r = int(round(float(g[2])))
            except ValueError:
                r = 0
            if r > 0:
                radius[v.territory_of_zone[zone]][r] += 1
                outlet_radius.append((v.territory_of_zone[zone], code, r))
            else:
                b.count("master rows without a geofence distance (they take the territory's)")
    b.count("outlet codes that appear twice in master.csv (the loader holds them)", sum(1 for n in codes.values() if n > 1))
    b.count("SR accounts in master.csv", len(reps))

    majority = {t_: max(sorted(c.items()), key=lambda kv: kv[1])[0] for t_, c in radius.items()}
    spread = collections.Counter(majority.values())
    for r in sorted(spread):
        b.count("territories at %d m" % r, spread[r])
    with open_new(os.path.join(out_dir, "geo-radius.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["scope_kind", "scope_code", "radius_m"])
        for t_ in sorted(majority):
            w.writerow(["territory", t_, majority[t_]])
        n = 0
        for t_, code, r in outlet_radius:
            if r != majority[t_] and codes[code] == 1:
                w.writerow(["outlet", code, r])
                n += 1
    b.count("geo-radius territory rows", len(majority))
    b.count("geo-radius outlet rows", n)
    return reps


# ---------------------------------------------------------------- roster.csv

def build_roster(b, v, sr_usernames, national):
    rows = []
    taken = set(sr_usernames)

    def add(role, username, name, kind, code, phone=""):
        if not (AMO_USERNAME if role == "AMO" else USERNAME).match(username):
            b.exception(role.lower() + "_username_rule", code)
            return False
        if username in taken:
            b.exception(role.lower() + "_username_taken", code)
            return False
        taken.add(username)
        rows.append([role, username, "", name, kind, code, "", "active", phone, "", "bn" if role in ("AMO", "TSO") else ""])
        b.count("roster " + role)
        return True

    zones_with_amo = collections.Counter()
    for ff in v.amo.values():
        zone = v.zone_code.get(ff.get("dep_id"))
        if zone is None:
            b.exception("amo_zone_held", "")
            continue
        full = clean(ff.get("fullname"), NAME_MAX)
        name = full if full and full.lower() != ff["username"] else ("AMO-" + v.geo["zone"][zone])[:NAME_MAX]
        if add("AMO", ff["username"], name, "zone", zone):
            zones_with_amo[zone] += 1
    for zone in sorted(v.geo["zone"]):
        if zones_with_amo[zone] == 0:
            b.exception("zone_without_amo", zone)
        elif zones_with_amo[zone] > 1:
            b.exception("zone_with_two_amos", zone)
    for role, level, prefix in (("TSO", "territory", "tso"), ("DMO", "division", "dmo"), ("WM", "wing", "wm")):
        for code in sorted(v.geo[level]):
            add(role, prefix + code.lower(), position_name(role if role != "WM" else "Wing Manager", v.geo[level][code], code), level, code)
    for i in range(1, national + 1):
        add("NATIONAL", "national%02d" % i, "National User %02d" % i, "national", "")
    return rows


# ---------------------------------------------------------------- passwords.csv

def build_passwords(b, v, out_dir):
    """The ONLY reader of the `password` column.  Values go to passwords.csv and nowhere else; only counts leave this function."""
    known = {ff["id"]: ff["username"] for ff in list(v.sr.values()) + list(v.amo.values())}
    distinct = set()
    with open_new(os.path.join(out_dir, "passwords.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["username", "password"])
        for ff in stream_rows(os.path.join(v.dir, "master_field_forces.sql"), "master_field_forces", {"id", "password"}, secret_ok=True):
            username = known.get(ff.get("id"))
            if username is None:
                continue
            value = ff.get("password")
            if not value:
                b.count("passwords empty (not written)")
            elif HASH_SHAPED.match(value):
                b.count("passwords hash-shaped (not written)")
            elif any(ord(ch) < 32 or ord(ch) == 127 for ch in value):
                b.count("passwords with a control character (not written)")
            else:
                w.writerow([username, value])
                b.count("passwords written")
                if len(value) < 8:
                    b.count("passwords shorter than 8 characters")
                distinct.add(value)
    b.count("distinct password values", len(distinct))
    distinct.clear()


# ---------------------------------------------------------------- entry

def purge(out_dir):
    if not out_dir or not os.path.isdir(out_dir):
        raise Refused("purge needs the --out-dir of an earlier run")
    names = sorted(os.listdir(out_dir))
    allowed = {"master.csv", "roster.csv", "geo-radius.csv", "passwords.csv", "exceptions.csv", "summary.txt"}
    if any(n not in allowed for n in names):
        raise Refused("the directory holds files this tool did not write: nothing was deleted")
    for n in names:
        p = os.path.join(out_dir, n)
        if n == "passwords.csv":
            size = os.path.getsize(p)
            with open(p, "r+b") as f:
                f.write(b"\0" * size)
                f.flush()
                os.fsync(f.fileno())
        os.remove(p)
    os.rmdir(out_dir)
    return len(names)


def run(args, out=sys.stdout):
    b = Build()
    if args.national < 0 or args.national > 99:
        raise Refused("--national must be between 0 and 99")
    if not args.dump_dir or not os.path.isdir(args.dump_dir):
        raise Refused("--dump-dir must be the folder of the master_*.sql files")
    out_dir = prepare_out_dir(args.out_dir)
    v = Vendor(b, args.dump_dir)
    reps = build_master(b, v, out_dir)
    roster = build_roster(b, v, reps, args.national)
    with open_new(os.path.join(out_dir, "roster.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(ROSTER_HEADER)
        w.writerows(roster)
    b.count("roster rows", len(roster))
    files = ["master.csv", "roster.csv", "geo-radius.csv", "exceptions.csv", "summary.txt"]
    if args.with_passwords:
        build_passwords(b, v, out_dir)
        files.insert(3, "passwords.csv")
    with open_new(os.path.join(out_dir, "exceptions.csv")) as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["kind", "code"])
        w.writerows(b.exceptions)
    lines = ["%s: %d" % kv for kv in b.counts.items()]
    with open_new(os.path.join(out_dir, "summary.txt")) as f:
        f.write("\n".join(lines) + "\n")
    for line in lines:
        print(line, file=out)
    print("files written: " + ", ".join(files), file=out)
    return 0


def parser():
    p = argparse.ArgumentParser(description="Build the final-account input files from the vendor tables. Prints counts only.")
    p.add_argument("--dump-dir", required=True, help="the folder of the vendor dump (master_field_forces.sql, master_dep.sql, ...)")
    p.add_argument("--out-dir", required=True, help="a new or empty directory outside every git working tree")
    p.add_argument("--with-passwords", action="store_true", help="also write passwords.csv (clear text: upload it, run password-import, then purge)")
    p.add_argument("--national", type=int, default=0, help="the number of numbered national users (default 0: the super admin creates head-office users)")
    return p


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    try:
        if argv[:1] == ["purge"]:
            p = argparse.ArgumentParser(prog="build_vendor_inputs.py purge")
            p.add_argument("--out-dir", required=True)
            print("files deleted: %d" % purge(p.parse_args(argv[1:]).out_dir))
            return 0
        return run(parser().parse_args(argv))
    except Refused as e:
        print("refused: %s" % e, file=sys.stderr)
        return 2
    except Exception as e:  # never a traceback with a row in it
        print("failed: %s" % type(e).__name__, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
