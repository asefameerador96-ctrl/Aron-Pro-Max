#!/usr/bin/env bash
# The ONLY way the hand-over place of the real-account run is created, filled and emptied (docs/runbooks/real-accounts-final.md;
# D-REAL-ACCOUNTS-15). Run by the OWNER on his laptop with his own `az login`: nobody else holds a role on it. It refuses, before
# anything is created, uploaded or downloaded, unless the signed-in Azure subscription is the FINAL one:
#   - --final-subscription-id <id>   typed by the person running it (never committed, never read from the signed-in context,
#                                    which would always match); must equal the signed-in subscription;
#   - --ack "<phrase>"               the exact phrase below;
#   - the TEST subscription is recognised by its resource group rg-aron-dev and refused outright;
#   - the final subscription must hold rg-aron-final (the pilot environment) or rg-aron-stage or rg-aron-prod.
# Every data call uses the owner's Entra sign-in (--auth-mode login): no account key and no SAS exist. It prints counts, file
# names of ours and SHA-256 values only, never a row of a file.
#
# Usage (G = --final-subscription-id <id> --ack "<phrase>"):
#   ops-landing.sh deploy G --region <region> --owner-ip <ipv4> [--env-group rg-aron-final] [--runner-principal-id <id>]
#                           [--pe-subnet-id <id> --dns-zone-id <id>] [--log-workspace-id <id>]
#       creates rg-aron-ops-landing and the account. The job's identity, snet-pe and the blob DNS zone are looked up in
#       --env-group when not given (deploy the environment with ARON_OPS_RUNNER=true first).
#   ops-landing.sh upload G --account <name> --file <path outside any git tree> --as bootstrap-admin.csv|master.csv|roster.csv|geo-radius.csv|products.csv|packshots.zip|passwords.csv
#   ops-landing.sh upload-test-history G --account <name> --from <folder outside any git tree>
#       the prepared test history (docs/runbooks/test-history-load.md): <set>/<days|visits|lines|attendance|calls|promos>-<date>.tsv.gz only, to ops-input/test-history/
#   ops-landing.sh list G --account <name> [--execution <name>]          counts per container (or of one execution)
#   ops-landing.sh download G --account <name> --execution <name> --to <new or empty folder outside any git tree>
#   ops-landing.sh purge G --account <name> --what output|input|all      deletes the blobs (soft delete keeps them one day)
#   ops-landing.sh add-owner-ip | remove-owner-ip G --account <name> --owner-ip <ipv4>
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"
ACK_PHRASE="real accounts are created in the final account only"
LANDING_RG="rg-aron-ops-landing"

cmd="${1:-}"; [ -n "$cmd" ] || die "usage: ops-landing.sh deploy|upload|list|download|purge|add-owner-ip|remove-owner-ip ... (see the header)"
shift
final_sub="" ack="" region="" owner_ip="" law="" pe_subnet="" dns_zone="" runner="" account="" file="" as="" execution="" to="" from="" what="" env_group="rg-aron-final"
while [ $# -gt 0 ]; do
  case "$1" in
    --final-subscription-id) final_sub="${2:-}"; shift 2 ;;
    --from) from="${2:-}"; shift 2 ;;
    --ack) ack="${2:-}"; shift 2 ;;
    --region) region="${2:-}"; shift 2 ;;
    --owner-ip) owner_ip="${2:-}"; shift 2 ;;
    --env-group) env_group="${2:-}"; shift 2 ;;
    --log-workspace-id) law="${2:-}"; shift 2 ;;
    --pe-subnet-id) pe_subnet="${2:-}"; shift 2 ;;
    --dns-zone-id) dns_zone="${2:-}"; shift 2 ;;
    --runner-principal-id) runner="${2:-}"; shift 2 ;;
    --account) account="${2:-}"; shift 2 ;;
    --file) file="${2:-}"; shift 2 ;;
    --as) as="${2:-}"; shift 2 ;;
    --execution) execution="${2:-}"; shift 2 ;;
    --to) to="${2:-}"; shift 2 ;;
    --what) what="${2:-}"; shift 2 ;;
    *) die "unknown argument $1" ;;
  esac
done

# ---------------------------------------------------------------------------------------------------- the guard
[[ "$final_sub" =~ ^[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}$ ]] || die "--final-subscription-id <the FINAL subscription id> is required"
[ "$ack" = "$ACK_PHRASE" ] || die "--ack \"$ACK_PHRASE\" is required"
# Every az call below names the subscription (--subscription), never the shell's default. Output is stripped of CR (Git Bash).
azs() { az "$@" --subscription "$final_sub" 2>/dev/null | tr -d '\r'; }
signed="$(az account show --query id -o tsv 2>/dev/null | tr -d '\r')" || die "az is not signed in"
[ "${signed,,}" = "${final_sub,,}" ] || die "the signed-in subscription is not the one you named as FINAL; nothing was created, uploaded or downloaded (az account set --subscription <final id>)"
# `az group exists` must answer exactly true or false; an az error or anything else is a refusal (fail closed), never "false".
group_exists() {
  local out
  out="$(az group exists --name "$1" --subscription "$final_sub" 2>/dev/null | tr -d '\r')" || die "cannot tell whether $1 exists (az failed); nothing was done"
  case "$out" in true|false) printf '%s' "$out" ;; *) die "cannot tell whether $1 exists (az answered '${out:0:40}'); nothing was done" ;; esac
}
# `die` inside $(...) only leaves the subshell, so each probe is assigned first and a failed probe ends the script here.
dev_state="$(group_exists rg-aron-dev)" || exit 1
prod_state="$(group_exists rg-aron-prod)" || exit 1
stage_state="$(group_exists rg-aron-stage)" || exit 1
final_state="$(group_exists rg-aron-final)" || exit 1
if [ "$dev_state" = true ]; then
  die "this subscription holds rg-aron-dev: it is the TEST account. Real accounts are created in the final account only; nothing was done"
fi
if [ "$prod_state" != true ] && [ "$stage_state" != true ] && [ "$final_state" != true ]; then
  die "none of rg-aron-final, rg-aron-prod, rg-aron-stage exists here: this is not a bootstrapped final subscription; nothing was done"
fi
note "subscription confirmed as the final one"

# True when the path (or, if it does not exist yet, its nearest existing parent) lies inside a git working tree: the repository
# is public, so no input and no credential file may live there.
inside_git_tree() {
  local d; d="$1"
  while [ ! -d "$d" ]; do d="$(dirname "$d")"; done
  d="$(cd "$d" && pwd -P)" || return 0
  while :; do
    [ -e "$d/.git" ] && return 0
    if [ "$d" = / ] || [ "$(dirname "$d")" = "$d" ]; then return 1; fi
    d="$(dirname "$d")"
  done
}
require_landing_account() {
  [[ "$account" =~ ^[a-z0-9]{3,24}$ ]] || die "--account <storage account name> is required"
  [ "$(azs storage account show -g "$LANDING_RG" -n "$account" --query 'tags.component' -o tsv)" = ops-landing ] \
    || die "$account is not the landing account of $LANDING_RG in this subscription"
}
require_ip() { [[ "$owner_ip" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || die "--owner-ip <ipv4> is required"; }
require_execution() { [[ "$execution" =~ ^[A-Za-z0-9-]{1,100}$ ]] || die "--execution <the execution name the run printed> is required"; }
count_blobs() { # container [prefix]
  local prefix=()
  [ -z "${2:-}" ] || prefix=(--prefix "$2")
  az storage blob list --subscription "$final_sub" --auth-mode login --account-name "$account" --container-name "$1" \
    "${prefix[@]}" --num-results 5000 --query 'length(@)' -o tsv 2>/dev/null | tr -d '\r'
}

case "$cmd" in
  deploy)
    [ -n "$region" ] || die "--region is required"
    require_ip
    [[ "$env_group" =~ ^rg-aron-(final|stage|prod)$ ]] || die "--env-group must be rg-aron-final, rg-aron-stage or rg-aron-prod"
    env_name="${env_group#rg-aron-}"
    owner_oid="$(az ad signed-in-user show --query id -o tsv | tr -d '\r')" || die "cannot read the signed-in user's object id"
    [ -n "$runner" ] || runner="$(azs identity show -g "$env_group" -n "id-aron-${env_name}-ops-runner" --query principalId -o tsv)"
    [ -n "$runner" ] || die "the job identity id-aron-${env_name}-ops-runner does not exist in $env_group: deploy the environment with the repository variable ARON_OPS_RUNNER=true first; nothing was created"
    [ -n "$pe_subnet" ] || pe_subnet="$(azs network vnet subnet show -g "$env_group" --vnet-name "vnet-aron-${env_name}" -n snet-pe --query id -o tsv)"
    [ -n "$dns_zone" ] || dns_zone="$(azs network private-dns zone show -g "$env_group" -n privatelink.blob.core.windows.net --query id -o tsv)"
    if [ -z "$pe_subnet" ] || [ -z "$dns_zone" ]; then die "snet-pe or the blob private DNS zone was not found in $env_group: without them the job cannot reach the account; nothing was created"; fi
    az group create --subscription "$final_sub" --name "$LANDING_RG" --location "$region" \
      --tags project=aron component=ops-landing data-class=confidential lifecycle=delete-after-accounts-handover --only-show-errors -o none
    args=(--resource-group "$LANDING_RG" --template-file "$(dirname "$0")/../ops-landing.bicep"
          --parameters "expectedSubscriptionId=$final_sub" "ownerPrincipalIds=[\"$owner_oid\"]" "ownerIpAddresses=[\"$owner_ip\"]"
          "runnerPrincipalIds=[\"$runner\"]" "privateEndpointSubnetId=$pe_subnet" "blobPrivateDnsZoneId=$dns_zone")
    [ -z "$law" ] || args+=("logAnalyticsWorkspaceId=$law")
    az deployment group create "${args[@]}" --subscription "$final_sub" --query properties.outputs -o json
    echo "::warning::set the repository variables ARON_OPS_INPUT_URL and ARON_OPS_OUTPUT_URL to the two URLs above, then run the deploy workflow for final once more (the job learns where its containers are)"
    echo "::warning::lifecycle: output blobs (credential files) are DELETED 2 days after they are written: download them the day they are made"
    echo "::warning::when the hand-over is done run: ops-landing.sh purge ... --what all, then ops-landing.sh remove-owner-ip ... (a later deploy re-run sets the owner address back)"
    if [ -n "$law" ]; then echo "::warning::blob access logs go to the shared workspace and outlive the group's deletion for that workspace's retention"; fi ;;
  add-owner-ip)
    require_landing_account; require_ip
    az storage account network-rule add --subscription "$final_sub" -g "$LANDING_RG" --account-name "$account" --ip-address "$owner_ip" -o none
    note "owner address added to $account (a network rule can take a minute to apply)" ;;
  remove-owner-ip)
    require_landing_account; require_ip
    az storage account network-rule remove --subscription "$final_sub" -g "$LANDING_RG" --account-name "$account" --ip-address "$owner_ip" -o none
    note "owner address removed from $account" ;;
  upload)
    require_landing_account
    case "$as" in bootstrap-admin.csv|master.csv|roster.csv|geo-radius.csv|products.csv|packshots.zip|passwords.csv) ;; *) die "--as must be bootstrap-admin.csv, master.csv, roster.csv, geo-radius.csv, products.csv, packshots.zip or passwords.csv" ;; esac
    [ -f "$file" ] || die "--file <path> is required"
    if inside_git_tree "$file"; then die "$as must not lie inside a git working tree (the repository is public); nothing was uploaded"; fi
    az storage blob upload --subscription "$final_sub" --auth-mode login --account-name "$account" --container-name ops-input \
      --name "$as" --file "$file" --overwrite true --only-show-errors -o none
    # The same value the run prints as `ops: input sha256=...`; for bootstrap-admin and roster-load it is also the confirm token.
    # Nothing derived from the passwords file is printed (D-ACCOUNTS-VENDOR-01): no hash, no size.
    if [ "$as" = passwords.csv ]; then note "uploaded $as (no hash and no size are printed for this file; delete it with purge --what input right after the import)"
    else note "uploaded $as: sha256 $(sha256sum "$file" | cut -d' ' -f1), $(wc -c < "$file" | tr -d ' ') bytes"; fi ;;
  upload-test-history)
    require_landing_account
    [ -d "$from" ] || die "--from <folder> is required"
    if inside_git_tree "$from"; then die "the test history must not lie inside a git working tree (the repository is public); nothing was uploaded"; fi
    # Only the loader's own file names go up: one other file in the folder stops the upload.
    other="$(find "$from" -type f -printf '%P\n' | grep -cvE '^[a-z0-9]{1,20}/(days|visits|lines|attendance|calls|promos)-[0-9]{4}-[0-9]{2}-[0-9]{2}\.tsv\.gz$' || true)"
    [ "$other" = 0 ] || die "$other file(s) in the folder are not test-history files; nothing was uploaded"
    n="$(find "$from" -type f | wc -l | tr -d ' ')"
    [ "$n" -gt 0 ] || die "the folder holds no file; nothing was uploaded"
    az storage blob upload-batch --subscription "$final_sub" --auth-mode login --account-name "$account" --destination ops-input \
      --destination-path test-history --source "$from" --overwrite true --only-show-errors -o none
    note "uploaded $n test-history file(s)" ;;
  list)
    require_landing_account
    if [ -n "$execution" ]; then
      require_execution
      note "ops-output/$execution: $(count_blobs ops-output "$execution/") blob(s)"
    else
      note "ops-input: $(count_blobs ops-input) blob(s); ops-output: $(count_blobs ops-output) blob(s)"
    fi ;;
  download)
    require_landing_account; require_execution
    [ -n "$to" ] || die "--to <folder> is required"
    if inside_git_tree "$to"; then die "the download folder must not lie inside a git working tree (the repository is public); nothing was downloaded"; fi
    mkdir -p "$to"
    [ -z "$(ls -A "$to")" ] || die "the download folder must be empty; nothing was downloaded"
    az storage blob download-batch --subscription "$final_sub" --auth-mode login --account-name "$account" --source ops-output \
      --destination "$to" --pattern "$execution/*" --only-show-errors -o none
    got="$(find "$to" -type f | wc -l | tr -d ' ')"
    [ "$got" -gt 0 ] || die "no file of $execution was found in ops-output (already deleted by the 2-day lifecycle, or a dry run that wrote none)"
    note "downloaded $got file(s) of $execution" ;;
  purge)
    require_landing_account
    case "$what" in output) cs=(ops-output) ;; input) cs=(ops-input) ;; all) cs=(ops-input ops-output) ;; *) die "--what must be output, input or all" ;; esac
    for c in "${cs[@]}"; do
      az storage blob delete-batch --subscription "$final_sub" --auth-mode login --account-name "$account" --source "$c" --only-show-errors -o none
      left="$(count_blobs "$c")"
      [ "$left" = 0 ] || die "$c still holds ${left:-an unknown number of} blob(s) after the delete"
      note "$c is empty (soft delete keeps the removed blobs for one day, then they are gone)"
    done ;;
  *) die "unknown command $cmd" ;;
esac
