#!/usr/bin/env bash
# Starts ONE execution of the ops-runner job (infra/apps.bicep; backend OpsRunner) and prints its outcome
# (D-REAL-ACCOUNTS-16; docs/runbooks/real-accounts-final.md). Called by .github/workflows/ops-run.yml after the owner approved
# the run in the azure-final environment; the job log of this repository is PUBLIC, so:
#   - every value is checked against a fixed pattern or a fixed list BEFORE Azure is touched (`ops-run.sh validate` is the
#     same check, run by the workflow before it signs in);
#   - the values reach the job only as environment variables of that one execution, JSON-encoded by Python, never as a
#     command or an argument. Only the run values ARON_OPS_* listed in RUN_KEYS below are set; the target the infrastructure
#     states (ARON_OPS_EXPECT_*), the container URLs, the image, the command and the identity are taken from the deployed job
#     and are never changed here;
#   - of the job's console log only lines of the runner's fixed shape (`ops: ...`) are printed, plus the NUMBER of other
#     lines. The runner itself guarantees that such a line carries only counts, hashes, dates and its own codes; this filter
#     is the second fence, not the privacy control;
#   - the job is started exactly ONCE. Nothing here retries: an apply that seems lost is read again with `read-log`, never
#     started again. The console log reaches Log Analytics minutes late, so the script waits for the final `ops: done` line
#     with a time limit and is RED without it;
#   - it reads no blob and holds no storage role (az storage is never called).
# Usage: AZURE_RESOURCE_GROUP=rg-aron-final OPS_COMMAND=... OPS_MODE=... [OPS_CONFIRM OPS_ROLES OPS_SPLIT OPS_TERRITORIES
#        OPS_SWITCHES OPS_BUSINESS_DATE OPS_RUN_ID OPS_EXECUTION] infra/scripts/ops-run.sh validate|run
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"

action="${1:-}"
case "$action" in validate|run) ;; *) die "usage: ops-run.sh validate|run (values come from OPS_* environment variables)" ;; esac

command="${OPS_COMMAND:-}" mode="${OPS_MODE:-}" confirm="${OPS_CONFIRM:-}" roles="${OPS_ROLES:-none}" split="${OPS_SPLIT:-role}"
territories="${OPS_TERRITORIES:-}" switches="${OPS_SWITCHES:-none}" business_date="${OPS_BUSINESS_DATE:-}" run_id="${OPS_RUN_ID:-}"
execution="${OPS_EXECUTION:-}"

# ------------------------------------------------------------------------------------------------ fixed lists and patterns
case "$command" in bootstrap-admin|bootstrap-superadmin|final-config|master-load|roster-load|geo-radius-load|product-load|packshot-load|password-import|first-passwords|read-log) ;;
  *) die "command must be bootstrap-admin, bootstrap-superadmin, final-config, master-load, roster-load, geo-radius-load, product-load, packshot-load, password-import, first-passwords or read-log" ;; esac
case "$mode" in dry-run|apply) ;; *) die "mode must be dry-run or apply" ;; esac
case "$roles" in none|SR|AMO|TSO|SR,AMO,TSO|DMO|WM|DMO,WM|NATIONAL|BRAND|ADMIN|ANALYST|SUPPORT|ADMIN,ANALYST,SUPPORT) ;; *) die "roles is not one of the fixed sets" ;; esac
case "$split" in role|territory|none) ;; *) die "split must be role, territory or none" ;; esac
case "$switches" in none|pilot-only|reissue-expired|pilot-only+reissue-expired|coordinates-confirmed|hold-no-visit-plan|coordinates-confirmed+hold-no-visit-plan|replace-unused) ;; *) die "switches is not one of the fixed sets" ;; esac
[ -z "$confirm" ] || [[ "$confirm" =~ ^[0-9a-f]{64}$ ]] || die "confirm must be the 64 lower-case hex characters the dry run printed"
# Length apart from the pattern: a repetition count above 255 is not portable across regex libraries.
if ! [[ "$territories" =~ ^[0-9A-Za-z_,-]*$ ]] || [ "${#territories}" -gt 400 ]; then die "territories may hold only letters, digits, _ - and commas (at most 400 characters)"; fi
[ -z "$business_date" ] || [[ "$business_date" =~ ^20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$ ]] || die "business_date must be like 2026-12-05"
[ -z "$run_id" ] || [[ "$run_id" =~ ^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$ ]] || die "run_id must be a lower-case UUID"
[ -z "$execution" ] || [[ "$execution" =~ ^caj-[a-z0-9-]{1,90}$ ]] || die "execution must be an execution name of the job (caj-...)"

# ------------------------------------------------------------------------------------------------ what goes with what
only_for() { # value default name command...
  local value="$1" default="$2" name="$3"; shift 3
  [ "$value" = "$default" ] && return 0
  for c in "$@"; do [ "$command" = "$c" ] && return 0; done
  die "$name does not apply to $command"
}
only_for "$roles" none roles first-passwords
only_for "$territories" "" territories first-passwords
only_for "$business_date" "" business_date master-load product-load
only_for "$run_id" "" run_id master-load
only_for "$execution" "" execution read-log
case "$switches" in
  reissue-expired) only_for "$switches" none switches first-passwords bootstrap-admin bootstrap-superadmin ;;
  replace-unused) only_for "$switches" none switches password-import ;;
  pilot-only*) only_for "$switches" none switches first-passwords ;;
  coordinates-confirmed*|hold-no-visit-plan) only_for "$switches" none switches master-load ;;
esac
if [ "$command" = read-log ]; then
  [ -n "$execution" ] || die "read-log needs the execution name an earlier run printed"
  if [ "$mode" != dry-run ] || [ -n "$confirm" ]; then die "read-log starts nothing: leave mode at dry-run and confirm empty"; fi
else
  if [ "$mode" = apply ] && [ -z "$confirm" ]; then die "apply needs the confirm token the dry run printed"; fi
  if [ "$mode" = dry-run ] && [ -n "$confirm" ]; then die "a dry run takes no confirm token"; fi
fi
if [ "$command" = first-passwords ] && [ "$roles" = none ]; then die "first-passwords needs roles"; fi
if { [ "$command" = master-load ] || [ "$command" = product-load ]; } && [ "$mode" = apply ] && [ -z "$business_date" ]; then die "$command apply needs business_date (the one the dry run printed)"; fi
note "ops-run: values accepted (command ${command}, mode ${mode})"
[ "$action" = run ] || exit 0

# ---------------------------------------------------------------------------------------------------------------- Azure
need AZURE_RESOURCE_GROUP "the resource group of the final environment"
RG="$AZURE_RESOURCE_GROUP"
JOB="${OPS_JOB:-caj-aron-final-ops-runner}"
[[ "$JOB" =~ ^caj-[a-z0-9-]{1,50}-ops-runner$ ]] || die "the job name must be caj-...-ops-runner"
POLL="${OPS_POLL_SECONDS:-20}"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT

# The runner's lines of one execution, oldest first, from Log Analytics. KQL takes the execution name only after the
# pattern check above (start) or below (the name Azure returned).
ops_log() { # execution -> $tmp/log (raw lines)
  local ws q
  ws="$(az monitor log-analytics workspace list -g "$RG" --query "[0].customerId" -o tsv 2>/dev/null | tr -d '\r')" || return 1
  [ -n "$ws" ] || return 1
  q="union isfuzzy=true ContainerAppConsoleLogs_CL, ContainerAppConsoleLogs
     | extend exec = coalesce(column_ifexists('ContainerGroupName_s', ''), column_ifexists('ContainerGroupName', '')),
              line = coalesce(column_ifexists('Log_s', ''), column_ifexists('Log', ''))
     | where exec startswith '$1' | order by TimeGenerated asc | project line | take 2000"
  az monitor log-analytics query -w "$ws" --analytics-query "$q" --query "[].line" -o tsv 2>/dev/null | tr -d '\r' > "$tmp/log" || return 1
}
# Waits for the final line (the log arrives late and in pieces), then prints the lines of the fixed shape and the number of
# the others. Returns 0 only when `ops: done exit=0` is there.
print_outcome() { # execution
  local tries="${OPS_LOG_TRIES:-40}" shown withheld
  : > "$tmp/log"
  for _ in $(seq 1 "$tries"); do
    ops_log "$1" || true
    grep -qE '^ops: done exit=[0-9]+$' "$tmp/log" && break
    sleep "${OPS_LOG_POLL_SECONDS:-30}"
  done
  shown="$(grep -cE '^ops: [A-Za-z0-9 _.,:;=()|/+-]{0,300}$' "$tmp/log" || true)"
  withheld="$(grep -cvE '^ops: [A-Za-z0-9 _.,:;=()|/+-]{0,300}$' "$tmp/log" || true)"
  echo "---- outcome of $1 (${shown} line(s))"
  grep -E '^ops: [A-Za-z0-9 _.,:;=()|/+-]{0,300}$' "$tmp/log" || true
  echo "----"
  echo "ops-run: ${withheld} other line(s) withheld (not of the runner's fixed shape; never printed here)"
  if ! grep -qE '^ops: done exit=[0-9]+$' "$tmp/log"; then
    echo "::error::the final line \`ops: done\` of $1 did not arrive in the log within the wait. Do NOT start the command again: read it later with the command read-log and this execution name"
    return 1
  fi
  if ! grep -qxF 'ops: done exit=0' "$tmp/log"; then
    echo "::error::$1 did not end with exit 0: exit 2 = refused (nothing was changed; see the code above), exit 1 = failed"
    return 1
  fi
}

if [ "$command" = read-log ]; then
  status="$(az containerapp job execution show -g "$RG" -n "$JOB" --job-execution-name "$execution" --query properties.status -o tsv 2>/dev/null | tr -d '\r' || true)"
  note "ops-run: execution ${execution} is ${status:-unknown} (nothing was started)"
  print_outcome "$execution" || exit 1
  [ "${status:-}" = Succeeded ] || die "execution ${execution} is ${status:-unknown}, not Succeeded"
  note "ops-run: done"
  exit 0
fi

# The execution's container = the deployed one with the run values replaced. Refuses a job that is not the one
# infra/apps.bicep describes (another command, an Application Insights connection string, a missing target statement).
az containerapp job show -g "$RG" -n "$JOB" -o json > "$tmp/job.json" 2>/dev/null \
  || die "the job $JOB does not exist in $RG: deploy final with the repository variable ARON_OPS_RUNNER=true first"
OPS_COMMAND="$command" OPS_MODE="$mode" OPS_CONFIRM="$confirm" OPS_ROLES="$roles" OPS_SPLIT="$split" OPS_TERRITORIES="$territories" \
OPS_SWITCHES="$switches" OPS_BUSINESS_DATE="$business_date" OPS_RUN_ID="$run_id" python3 - "$tmp/job.json" > "$tmp/override.yaml" <<'PY' || die "the deployed job is not the ops runner this script starts (see the line above); nothing was started"
import json, os, sys

COMMAND = ["java", "-Djava.io.tmpdir=/tmp/aron-ops/tmp", "-cp", "/opt/aron/app/lib/*", "com.aktcl.aron.backend.app.OpsRunnerKt"]
# The ONLY variables a run sets. Everything else of the container is the deployed value.
RUN_KEYS = ["ARON_OPS_COMMAND", "ARON_OPS_MODE", "ARON_OPS_INPUT_BLOB", "ARON_OPS_CONFIRM", "ARON_OPS_ROLES", "ARON_OPS_SPLIT",
            "ARON_OPS_TERRITORIES", "ARON_OPS_PILOT_ONLY", "ARON_OPS_REISSUE_EXPIRED", "ARON_OPS_COORDINATES_CONFIRMED",
            "ARON_OPS_HOLD_NO_VISIT_PLAN", "ARON_OPS_BUSINESS_DATE", "ARON_OPS_RUN_ID", "ARON_OPS_ALLOW_PROD", "ARON_OPS_REPLACE_UNUSED"]
INPUT_OF = {"bootstrap-admin": "bootstrap-admin.csv", "master-load": "master.csv", "roster-load": "roster.csv",
            "geo-radius-load": "geo-radius.csv", "product-load": "products.csv", "packshot-load": "packshots.zip", "password-import": "passwords.csv"}


def refuse(why):
    print(f"::error::{why}", file=sys.stderr)
    sys.exit(1)


job = json.load(open(sys.argv[1], encoding="utf-8"))
containers = job["properties"]["template"]["containers"]
if len(containers) != 1:
    refuse("the job has more than one container")
c = containers[0]
if c.get("command") != COMMAND or c.get("args"):
    refuse("the job's command is not the ops runner's fixed command")
env = {e["name"]: e for e in c.get("env", [])}
if "APPLICATIONINSIGHTS_CONNECTION_STRING" in env or "-javaagent" in env.get("JAVA_TOOL_OPTIONS", {}).get("value", "-javaagent"):
    refuse("the job would send telemetry (Application Insights agent or connection string)")
for k in ("ARON_OPS_EXPECT_ENV", "ARON_OPS_EXPECT_DB_HOST", "ARON_OPS_INPUT_URL", "ARON_OPS_OUTPUT_URL", "ARON_OPS_WORK_DIR"):
    if not env.get(k, {}).get("value"):
        refuse(f"the job has no value for {k} (run ops-landing.sh deploy, set the two URL variables, deploy final again)")
if env.get("ARON_DB_URL", {}).get("secretRef") is None:
    refuse("the job's database URL is not a Key Vault reference")

g = os.environ
command, switches = g["OPS_COMMAND"], set(g["OPS_SWITCHES"].split("+")) - {"none"}
run = {"ARON_OPS_COMMAND": command, "ARON_OPS_MODE": g["OPS_MODE"], "ARON_OPS_CONFIRM": g["OPS_CONFIRM"],
       "ARON_OPS_INPUT_BLOB": INPUT_OF.get(command, ""), "ARON_OPS_ALLOW_PROD": "true"}
if command == "first-passwords":
    run.update({"ARON_OPS_ROLES": g["OPS_ROLES"], "ARON_OPS_SPLIT": g["OPS_SPLIT"], "ARON_OPS_TERRITORIES": g["OPS_TERRITORIES"],
                "ARON_OPS_PILOT_ONLY": "true" if "pilot-only" in switches else "",
                "ARON_OPS_REISSUE_EXPIRED": "true" if "reissue-expired" in switches else ""})
if command in ("bootstrap-admin", "bootstrap-superadmin"):
    run.update({"ARON_OPS_REISSUE_EXPIRED": "true" if "reissue-expired" in switches else ""})
if command == "password-import":
    run.update({"ARON_OPS_REPLACE_UNUSED": "true" if "replace-unused" in switches else ""})
if command == "product-load":
    run.update({"ARON_OPS_BUSINESS_DATE": g["OPS_BUSINESS_DATE"]})
if command == "master-load":
    run.update({"ARON_OPS_BUSINESS_DATE": g["OPS_BUSINESS_DATE"], "ARON_OPS_RUN_ID": g["OPS_RUN_ID"],
                "ARON_OPS_COORDINATES_CONFIRMED": "true" if "coordinates-confirmed" in switches else "",
                "ARON_OPS_HOLD_NO_VISIT_PLAN": "true" if "hold-no-visit-plan" in switches else ""})
assert set(run) <= set(RUN_KEYS)
kept = [e for e in c.get("env", []) if e["name"] not in RUN_KEYS]
new_env = kept + [{"name": k, "value": v} for k, v in run.items() if v]
res = c.get("resources", {})
out = {"name": c["name"], "image": c["image"], "command": COMMAND, "env": new_env,
       "resources": {"cpu": res.get("cpu"), "memory": res.get("memory")}}
if c.get("volumeMounts"):
    refuse("the job mounts a volume; an execution override would drop it (the runner works in /tmp/aron-ops)")
# JSON is YAML: every value is a JSON string, so nothing a person typed can become structure.
print(json.dumps({"containers": [out]}))
PY

started="$(az containerapp job start -g "$RG" -n "$JOB" --yaml "$tmp/override.yaml" --query name -o tsv | tr -d '\r')" \
  || die "the job could not be started; nothing ran"
[[ "$started" =~ ^caj-[a-z0-9-]{1,90}$ ]] || die "Azure returned no execution name; check the job's executions before starting anything again"
echo "ops-run: execution ${started} started (${command}, ${mode}); the owner needs this name for the download"

status=unknown
for _ in $(seq 1 "${OPS_STATUS_TRIES:-400}"); do
  status="$(az containerapp job execution show -g "$RG" -n "$JOB" --job-execution-name "$started" --query properties.status -o tsv 2>/dev/null | tr -d '\r' || echo unknown)"
  case "$status" in Succeeded|Failed|Stopped|Degraded) break ;; esac
  sleep "$POLL"
done
echo "ops-run: execution ${started} ended ${status}"
rc=0
print_outcome "$started" || rc=1
if [ "$status" != Succeeded ]; then
  echo "::error::execution ${started} ended ${status}, not Succeeded. Nothing here starts it again; a new run is a new approval"
  rc=1
fi
[ "$rc" -eq 0 ] || exit 1
note "ops-run: done"
