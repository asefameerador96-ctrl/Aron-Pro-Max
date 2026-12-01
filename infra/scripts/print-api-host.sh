#!/usr/bin/env bash
# Prints the API origin the phones must be built for, read from the last successful apps deployment of the pilot environment
# (output apiHost of `aron-apps`: the Front Door host, stable from the first deploy). READ-ONLY: it changes nothing in Azure.
#   AZURE_RESOURCE_GROUP=rg-aron-final infra/scripts/print-api-host.sh        (after `az login` on the laptop)
# Prints exactly one line, https://<host>, on stdout; everything else goes to stderr. The repository variable that release-app.yml reads is
# then set with:   gh variable set ARON_PROD_API_BASE_URL --body "$(infra/scripts/print-api-host.sh)"
# shellcheck source=lib.sh
source "$(dirname "$0")/lib.sh"
RG="${AZURE_RESOURCE_GROUP:-rg-aron-final}"
host="$(az deployment group show -g "$RG" -n aron-apps --query 'properties.outputs.apiHost.value' -o tsv 2>/dev/null | tr -d '\r')" \
  || die "cannot read the apps deployment of $RG (is az signed in to the final subscription? has the deploy finished?)"
[[ "$host" =~ ^[A-Za-z0-9.-]+\.[A-Za-z]{2,}$ ]] || die "the apps deployment of $RG has no api host yet (deploy first)"
printf 'https://%s\n' "$host"
