#!/usr/bin/env python3
"""Offline acceptance checks for N-012 (Azure IaC) and N-013 (CI/CD). Standard library only.

Run by infra/validate.sh after `bicep build`, with ARON_COMPILED pointing at the folder holding main.json,
apps.json and the compiled parameter files (<name>.parameters.json). What these checks prove without a subscription:
the templates deploy into ONE resource group only, carry no hard-coded subscription, region or secret, contain every
resource the row asks for with the reliability settings the spec fixes, and the workflows deploy only from the
integration branch with OIDC and pinned actions. What they cannot prove (needs Azure) is listed in infra/README.md.
"""
import datetime
import hashlib
import json
import os
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
COMPILED = Path(os.environ.get("ARON_COMPILED", ROOT / "infra" / ".compiled"))
WORKFLOWS = ROOT / ".github" / "workflows"
INTEGRATION_BRANCH = "claude/wonderful-thompson-k6ejnf"
RG_SCHEMA = "https://schema.management.azure.com/schemas/2019-04-01/deploymentTemplate.json#"

# Built-in roles the templates may grant (all data-plane or registry roles; never Owner, Contributor or UAA).
ALLOWED_ROLES = {
    "7f951dda-4ed3-4680-a7ca-43fe172d538d",  # AcrPull
    "8311e382-0749-4cb8-b61a-304f252e45ec",  # AcrPush
    "4633458b-17de-408a-b874-0445c86b69e6",  # Key Vault Secrets User
    "b86a8fe4-44ce-4948-aee5-eccb2c155cd7",  # Key Vault Secrets Officer
    "ba92f5b4-2d11-453d-a403-e96b0029c9fe",  # Storage Blob Data Contributor
    "db58b8e5-c6ad-4a2a-8342-4190687cbf4a",  # Storage Blob Delegator
    "8a0f0c08-91a1-4084-bc3d-661d67233fed",  # Storage Queue Data Message Processor
    "c6a89b2d-59bc-44d0-9896-0f6e12d7b80a",  # Storage Queue Data Message Sender
}
APSIS_LANDING_ROLES = ALLOWED_ROLES | {"2a2b9908-6ea1-4ae2-8e65-a410df84e7d1"}  # + Storage Blob Data Reader: only infra/apsis-landing.bicep and infra/ops-landing.bicep (owner-deployed)


def load(name):
    return json.loads((COMPILED / name).read_text(encoding="utf-8"))


def walk_resources(template, path="root"):
    """Yields (resource, template_path) for every resource, descending into nested module deployments."""
    resources = template.get("resources", [])
    items = resources.values() if isinstance(resources, dict) else resources
    for r in items:
        if r.get("existing"):
            continue  # a reference to a resource of stage 1, not a resource this template deploys
        yield r, path
        if r.get("type") == "Microsoft.Resources/deployments":
            inner = r.get("properties", {}).get("template")
            if inner:
                yield from walk_resources(inner, f"{path}/{r.get('name')}")


def nested_templates(template):
    yield template
    for r, _ in walk_resources(template):
        if r.get("type") == "Microsoft.Resources/deployments" and r.get("properties", {}).get("template"):
            yield r["properties"]["template"]


def types_of(template):
    return [r.get("type") for r, _ in walk_resources(template)]


def module(template_name, deployment_name):
    """The compiled template of one module deployment (main.json -> 'postgres', 'frontdoor', ...)."""
    for r, _ in walk_resources(load(template_name)):
        if r.get("type") == "Microsoft.Resources/deployments" and r.get("name") == deployment_name:
            return r["properties"]["template"], r["properties"].get("parameters", {})
    raise AssertionError(f"module {deployment_name} not found in {template_name}")


def resources_of(template, type_):
    return [r for r, _ in walk_resources(template) if r.get("type") == type_]


def param_default(template_name, name):
    return load(template_name)["parameters"][name].get("defaultValue")


def params(name):
    return {k: v.get("value") for k, v in load(name)["parameters"].items()}


class ResourceGroupScopeOnly(unittest.TestCase):
    """Acceptance N-012: everything deploys into the one group; nothing needs subscription rights."""

    def test_every_template_targets_a_resource_group(self):
        for name in ("main.json", "apps.json"):
            for t in nested_templates(load(name)):
                self.assertEqual(t.get("$schema"), RG_SCHEMA, f"{name}: a template is not resource-group scoped")

    def test_no_module_leaves_the_group(self):
        for name in ("main.json", "apps.json"):
            for r, where in walk_resources(load(name)):
                if r.get("type") == "Microsoft.Resources/deployments":
                    self.assertNotIn("subscriptionId", r, f"{where}: module deploys to another subscription")
                    self.assertNotIn("resourceGroup", r, f"{where}: module deploys to another group")
                self.assertNotEqual(r.get("type"), "Microsoft.Resources/resourceGroups", f"{where}: creates a group")
                scope = json.dumps(r.get("scope", ""))
                self.assertNotIn("/subscriptions/", scope, f"{where}: {r.get('type')} scoped outside the group")

    def test_no_hard_coded_subscription_region_or_tenant(self):
        guid = re.compile(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        for src in list((ROOT / "infra").rglob("*.bicep")) + list((ROOT / "infra").rglob("*.bicepparam")):
            text = src.read_text(encoding="utf-8")
            for g in guid.findall(text):
                allowed = APSIS_LANDING_ROLES if src.name in ("apsis-landing.bicep", "ops-landing.bicep") else ALLOWED_ROLES
                self.assertIn(g, allowed, f"{src}: literal GUID {g} (subscription or tenant id?)")
            if src.suffix == ".bicep":
                self.assertNotRegex(text, r"location:\s*'(?!global')[a-z]+'", f"{src}: hard-coded region")

    def test_region_comes_from_a_parameter(self):
        for name in ("main.json", "apps.json"):
            for r, where in walk_resources(load(name)):
                loc = r.get("location")
                if loc is None:
                    continue
                self.assertTrue(loc == "global" or loc.startswith("["), f"{where}: {r.get('type')} location {loc}")

    def test_role_assignments_are_least_privilege(self):
        for r, where in walk_resources(load("main.json")):
            if r.get("type") == "Microsoft.Authorization/roleAssignments":
                rd = json.dumps(r["properties"]["roleDefinitionId"])
                ids = set(re.findall(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", rd))
                # Loops reference roles through the exported variable; resolve those in the source instead.
                if not ids:
                    continue
                self.assertTrue(ids <= ALLOWED_ROLES, f"{where}: grants a role outside the allowed set: {ids}")
        naming = (ROOT / "infra" / "lib" / "naming.bicep").read_text(encoding="utf-8")
        for g in re.findall(r"'([0-9a-f-]{36})'", naming):
            self.assertIn(g, ALLOWED_ROLES, f"naming.bicep lists a role outside the allowed set: {g}")


class StackIsComplete(unittest.TestCase):
    REQUIRED_MAIN = [
        "Microsoft.Cdn/profiles",
        "Microsoft.Cdn/profiles/afdEndpoints",
        "Microsoft.Cdn/profiles/securityPolicies",
        "Microsoft.Network/FrontDoorWebApplicationFirewallPolicies",
        "Microsoft.App/managedEnvironments",
        "Microsoft.ContainerRegistry/registries",
        "Microsoft.DBforPostgreSQL/flexibleServers",
        "Microsoft.DBforPostgreSQL/flexibleServers/databases",
        "Microsoft.DBforPostgreSQL/flexibleServers/configurations",
        "Microsoft.Storage/storageAccounts",
        "Microsoft.Storage/storageAccounts/blobServices/containers",
        "Microsoft.KeyVault/vaults",
        "Microsoft.KeyVault/vaults/secrets",
        "Microsoft.OperationalInsights/workspaces",
        "Microsoft.Insights/components",
        "Microsoft.Insights/actionGroups",
        "Microsoft.Insights/scheduledQueryRules",
        "Microsoft.Insights/metricAlerts",
        "Microsoft.Consumption/budgets",
        "Microsoft.ManagedIdentity/userAssignedIdentities",
        "Microsoft.Authorization/roleAssignments",
        "Microsoft.Network/virtualNetworks",
        "Microsoft.Network/privateDnsZones",
        "Microsoft.EventGrid/systemTopics/eventSubscriptions",
    ]
    REQUIRED_APPS = [
        "Microsoft.App/jobs",
        "Microsoft.App/containerApps",
        "Microsoft.Cdn/profiles/originGroups",
        "Microsoft.Cdn/profiles/originGroups/origins",
        "Microsoft.Cdn/profiles/afdEndpoints/routes",
    ]

    def test_main_has_every_component(self):
        present = set(types_of(load("main.json")))
        for t in self.REQUIRED_MAIN:
            self.assertIn(t, present, f"main.bicep lacks {t}")

    def test_apps_has_job_apps_and_routes(self):
        present = types_of(load("apps.json"))
        for t in self.REQUIRED_APPS:
            self.assertIn(t, present, f"apps.bicep lacks {t}")
        self.assertEqual(present.count("Microsoft.App/containerApps"), 3, "api, worker and web apps")

    def test_diagnostic_settings_cover_the_services(self):
        scoped = set()
        for r, where in walk_resources(load("main.json")):
            if r.get("type") == "Microsoft.Insights/diagnosticSettings":
                scoped.add(where.split("/")[-1])
        for module in ("keyvault", "registry", "postgres", "storage", "containerenv", "frontdoor"):
            self.assertIn(module, scoped, f"no diagnostic setting in module {module}")

    def test_secret_names_of_docs_24(self):
        text = json.dumps(load("apps.json")) + json.dumps(load("main.json"))
        for s in ("aron-jwt-signing-key", "aron-fcm-service-account", "aron-db-url", "aron-db-read-url"):
            self.assertIn(s, text, f"Key Vault secret {s} is not used")
        seed = (ROOT / "infra" / "scripts" / "seed-secrets.sh").read_text(encoding="utf-8") \
            + (ROOT / "infra" / "scripts" / "db-login-secrets.sh").read_text(encoding="utf-8")
        for s in ("aron-jwt-signing-key", "aron-jwt-kid", "aron-fcm-service-account", "aron-web-session-secret"):
            self.assertIn(s, seed, f"apps reference {s} but seed-secrets.sh never creates it")
        apps = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        naming = (ROOT / "infra" / "lib" / "naming.bicep").read_text(encoding="utf-8")
        for key in re.findall(r"secretNames\.(\w+)", apps):
            name = re.search(r"%s: '([\w-]+)'" % key, naming).group(1)
            created = name in seed or name in (ROOT / "infra" / "modules" / "keyvault.bicep").read_text(encoding="utf-8") \
                or re.search(r"secretNames\.%s\b" % key, (ROOT / "infra" / "modules" / "keyvault.bicep").read_text(encoding="utf-8"))
            self.assertTrue(created, f"apps.bicep references Key Vault secret {name}, which nothing creates")

    def test_play_integrity_secret_is_api_only_and_never_turns_the_gate_on(self):
        """docs/requests/backend-core-play-integrity-secret.md: the API gets its own optional decode account; the
        placeholder is one space (read as absent, the API then uses the FCM account); infra never sets the gate."""
        apps = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn("{ name: 'ARON_PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON', secretRef: 'play-integrity-service-account' }", apps)
        self.assertIn("concat(commonEnv, jwtSecretRefs, appSecretRefs, apiOnlySecretRefs, [", apps)
        self.assertEqual(apps.count("apiOnlySecretRefs"), 2, "the worker does not get the decode account")
        seed = (ROOT / "infra" / "scripts" / "seed-secrets.sh").read_text(encoding="utf-8")
        self.assertIn("printf ' ' > \"$tmp/pi.json\"", seed)
        self.assertIn("PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON: ${{ secrets.PLAY_INTEGRITY_SERVICE_ACCOUNT_JSON }}",
                      (ROOT / ".github" / "workflows" / "deploy.yml").read_text(encoding="utf-8"))
        for f in list((ROOT / "infra").rglob("*.sh")) + list((ROOT / "infra").rglob("*.bicep*")) + list((ROOT / "infra").rglob("*.sql")):
            text = f.read_text(encoding="utf-8")
            for key in ("require_integrity", "require_enrolled"):
                self.assertNotRegex(text, key + r"['\"]?\s*,\s*'true'", f"{f} turns {key} on (lead ruling: dev gates stay at their defaults)")

    def test_mfa_key_is_api_only_generated_once_and_never_printed(self):
        """docs/requests/backend-core-mfa-key.md: aron-mfa-key seals admins' TOTP secrets; independent of the JWT key."""
        apps = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn("mfaKey: 'aron-mfa-key'", (ROOT / "infra" / "lib" / "naming.bicep").read_text(encoding="utf-8"))
        self.assertIn("{ name: 'ARON_MFA_KEY', secretRef: 'mfa-key' }", apps[apps.index("var apiOnlySecretRefs"):])
        self.assertEqual(apps.count("kvSecret('mfa-key', secretNames.mfaKey, kvSecretUrl, idApi.id)"), 1, "api only")
        self.assertNotIn("idWorker.id)\n        kvSecret('mfa-key'", apps)
        self.assertNotRegex(apps, r"name: 'ARON_MFA_KEY_PREVIOUS'", "wired only during a rotation (a blank value stops the API)")
        seed = (ROOT / "infra" / "scripts" / "seed-secrets.sh").read_text(encoding="utf-8")
        block = seed[seed.index("aron-mfa-key --query id"):seed.index('note "aron-mfa-key created"')]
        self.assertIn('note "aron-mfa-key present (kept)"', block, "generate once, keep if present")
        self.assertIn('grep -q "SecretNotFound"', block, "only a definite not-found creates a new key")
        self.assertIn("die ", block, "any other read error stops the deploy instead of replacing the key")
        self.assertIn("openssl rand -base64 32 | tr -d '\\n' > \"$tmp/mfa\"", block, "32 random bytes to a temp file")
        self.assertNotRegex(block, r"echo[^\n]*\$tmp/mfa|cat \"\$tmp/mfa\"|--value", "the key is never printed or put on a command line")
        self.assertTrue((ROOT / "docs" / "runbooks" / "rotate-mfa-key.md").is_file(), "rotation runbook")

    def test_front_door_references_are_conditional(self):
        # An unconditional `existing` node is read at deployment time and fails in the TEST profile (no Front Door).
        res = load("apps.json")["resources"]
        for name in ("fd", "fdEndpoint"):
            self.assertEqual(res[name].get("condition"), "[parameters('frontDoorEnabled')]", f"{name} must be conditional")

    def test_one_image_three_roles(self):
        text = json.dumps(load("apps.json"))
        for role in ("migrate", "api", "worker"):
            found = re.search(r'"name": "ARON_ROLE", "value": "%s"|\'ARON_ROLE\', \'value\', \'%s\'' % (role, role), text)
            self.assertTrue(found, f"no container runs ARON_ROLE={role}")
        self.assertNotIn('"image": "mcr.microsoft.com', text, "an image is hard-coded in apps.bicep")


class SecurityDefaults(unittest.TestCase):
    def resources(self, type_):
        return [r for r, _ in walk_resources(load("main.json")) if r.get("type") == type_]

    def test_storage(self):
        accounts = self.resources("Microsoft.Storage/storageAccounts")
        self.assertEqual(len(accounts), 2, "the photo account and the data-lake account")
        for st in accounts:
            p = st["properties"]
            self.assertIs(p["allowBlobPublicAccess"], False)
            self.assertIs(p["allowSharedKeyAccess"], False, "SAS must be user-delegation only; the lake has no key at all")
            self.assertEqual(p["minimumTlsVersion"], "TLS1_2")
            self.assertIs(p["supportsHttpsTrafficOnly"], True)

    def test_key_vault(self):
        (kv,) = self.resources("Microsoft.KeyVault/vaults")
        self.assertIs(kv["properties"]["enableRbacAuthorization"], True)
        self.assertIs(kv["properties"]["enableSoftDelete"], True)

    def test_registry_has_no_admin_user(self):
        (acr,) = self.resources("Microsoft.ContainerRegistry/registries")
        self.assertIs(acr["properties"]["adminUserEnabled"], False)

    def test_postgres_network(self):
        servers = self.resources("Microsoft.DBforPostgreSQL/flexibleServers")
        self.assertEqual(len(servers), 2, "primary and the optional replica")
        for srv in servers:
            self.assertEqual(srv["properties"]["network"], "[variables('network')]")
        t, _ = module("main.json", "postgres")
        self.assertEqual(t["variables"]["network"],
                         "[if(parameters('privateNetworking'), createObject('delegatedSubnetResourceId', parameters('subnetId'), "
                         "'privateDnsZoneArmResourceId', resourceId('Microsoft.Network/privateDnsZones', parameters('dnsZoneName')), "
                         "'publicNetworkAccess', 'Disabled'), createObject('publicNetworkAccess', 'Enabled'))]")
        (fw,) = resources_of(t, "Microsoft.DBforPostgreSQL/flexibleServers/firewallRules")
        self.assertEqual(fw["condition"], "[not(parameters('privateNetworking'))]")
        self.assertEqual(fw["properties"], {"startIpAddress": "0.0.0.0", "endIpAddress": "0.0.0.0"},
                         "without a VNet only Azure services may connect, never the internet")
        self.assertIs(params("prod.parameters.json")["privateNetworking"], True, "FINAL profile is private")

    def test_no_secret_in_outputs(self):
        for name in ("main.json", "apps.json"):
            for t in nested_templates(load(name)):
                for k, o in t.get("outputs", {}).items():
                    self.assertNotRegex(k.lower(), "password|secret", f"{name}: output {k} looks like a secret")
                    self.assertNotIn("listKeys", json.dumps(o), f"{name}: output {k} leaks a key")


class ReliabilityProperties(unittest.TestCase):
    """The settings N-012 promises, asserted on the compiled resources (not only on the parameter files)."""

    def test_postgres_zones_follow_the_live_server_after_a_failover(self):
        # Deploy run 37608044223 failed: the forced-failover drill swapped primary (1 -> 2) and standby (2 -> 1), the
        # template still asked for standby zone 2 and the what-if guard refused. The zones must be parameters that
        # deploy.sh fills from the live server, with the creation defaults only when no server exists yet.
        _, bound = module("main.json", "postgres")
        self.assertEqual(bound["primaryZone"]["value"], "[parameters('postgresPrimaryZone')]")
        self.assertEqual(bound["standbyZone"]["value"], "[parameters('postgresStandbyZone')]")
        self.assertEqual(param_default("main.json", "postgresPrimaryZone"), "1")
        self.assertEqual(param_default("main.json", "postgresStandbyZone"), "2")
        for prof in ("dev", "dev-lite", "stage", "prod"):
            src = (ROOT / "infra" / "params" / f"{prof}.bicepparam").read_text(encoding="utf-8")
            self.assertIn("readEnvironmentVariable('ARON_PG_PRIMARY_ZONE', '')", src, prof)
            self.assertIn("readEnvironmentVariable('ARON_PG_STANDBY_ZONE', '')", src, prof)
            p = params(f"{prof}.parameters.json")
            self.assertEqual((p["postgresPrimaryZone"], p["postgresStandbyZone"]), ("1", "2"),
                             f"{prof}: without a live server the creation defaults apply")
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8").replace("\r\n", "\n")
        start, end = d.index("# >>> pg-live-zones"), d.index("# <<< pg-live-zones")
        # Exported before the parameter comparison (a swap re-runs the infra stage) and before the what-if.
        self.assertLess(end, d.index("params_unchanged() {"))
        self.assertLess(end, d.index("az deployment group what-if"))
        block = d[start:end]
        g = (ROOT / "infra" / "scripts" / "whatif-guard.py").read_text(encoding="utf-8")
        self.assertIn('"properties.highavailability"', g, "the guard itself stays strict")
        # The fake az below ignores --query, so the null guards that keep the tsv fields in place are checked here.
        self.assertIn("[].[name, availabilityZone || '-', highAvailability.mode || '-', "
                      "highAvailability.standbyAvailabilityZone || '-']", block)
        import subprocess
        harness = ("set -euo pipefail\n"
                   "die() { echo \"DIE: $*\"; exit 1; }\nnote() { :; }\n"
                   "az() { [ \"$FAKE_FAIL\" = 1 ] && return 1; printf '%b' \"$FAKE_OUT\"; }\n"
                   "RG=rg; ENV_NAME=dev\n" + block +
                   "echo \"P=${ARON_PG_PRIMARY_ZONE:-unset} S=${ARON_PG_STANDBY_ZONE:-unset}\"\n")
        srv = "psql-aron-dev-7i7g53"
        cases = [
            # (name, az tsv output, rollback, az fails, expected)
            ("after a failover swap (CRLF)", f"{srv}\\t2\\tZoneRedundant\\t1\\r\\n", "", "0", "P=2 S=1"),
            ("fresh server", f"{srv}\\t1\\tZoneRedundant\\t2\\n", "", "0", "P=1 S=2"),
            ("no server", "", "", "0", "P=unset S=unset"),
            ("HA disabled (dev-lite)", f"{srv}\\t1\\tDisabled\\t-\\n", "", "0", "P=1 S=unset"),
            ("SameZone", f"{srv}\\t2\\tSameZone\\t2\\n", "", "0", "P=2 S=unset"),
            ("no zone reported", f"{srv}\\t-\\tZoneRedundant\\t1\\n", "", "0", "P=unset S=unset"),
            ("standby zone missing: never equal to the primary", f"{srv}\\t2\\tZoneRedundant\\t-\\n", "", "0", "P=2 S=1"),
            ("PITR drill restore and replica are ignored",
             f"{srv}\\t2\\tZoneRedundant\\t1\\n{srv}-drill-10071200\\t1\\tDisabled\\t-\\n{srv}-r1\\t3\\tDisabled\\t-\\n",
             "", "0", "P=2 S=1"),
            ("rollback skips the lookup", f"{srv}\\t2\\tZoneRedundant\\t1\\n", "a" * 40, "1", "P=unset S=unset"),
            ("az failure stops the deploy", "", "", "1", "DIE: cannot list"),
            ("two servers of the profile stop the deploy",
             f"{srv}\\t2\\tZoneRedundant\\t1\\npsql-aron-dev-abc123\\t1\\tDisabled\\t-\\n", "", "0", "DIE: more than one"),
            ("standby reported in the primary zone is never asked for", f"{srv}\\t2\\tZoneRedundant\\t2\\n", "", "0", "P=2 S=1"),
            ("given suffix with a hyphen (ARON_NAME_SUFFIX=pilot-2): exact name only",
             f"psql-aron-dev-pilot-2\\t2\\tZoneRedundant\\t1\\n{srv}\\t1\\tDisabled\\t-\\n"
             f"psql-aron-dev-pilot-2-drill-1\\t1\\tDisabled\\t-\\n", "", "0", "P=2 S=1", "pilot-2"),
        ]
        for name, out, rollback, fail, want, *suffix in cases:
            env = dict(os.environ, FAKE_OUT=out, FAKE_FAIL=fail, ROLLBACK_SHA=rollback,
                       ARON_NAME_SUFFIX=(suffix or [""])[0])
            r = subprocess.run(["bash", "-c", harness], env=env, capture_output=True, text=True, cwd=ROOT)
            self.assertIn(want, r.stdout, f"{name}: {r.stdout!r} {r.stderr!r}")

    def test_psql_image_is_imported_by_digest_only(self):
        # Deploy run 37619397240: `az acr import` refused "postgres:16-alpine@sha256:..." (a tag AND a digest).
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        m = re.search(r'^PSQL_SOURCE="([^"]+)"', d, re.M)
        self.assertIsNotNone(m)
        self.assertRegex(m.group(1), r"^docker\.io/library/postgres@sha256:[0-9a-f]{64}$")

    def test_postgres_ha_backup_and_pooling_follow_the_parameters(self):
        t, bound = module("main.json", "postgres")
        primary = [r for r in resources_of(t, "Microsoft.DBforPostgreSQL/flexibleServers") if "createMode" not in r["properties"]]
        self.assertEqual(len(primary), 1)
        p = primary[0]["properties"]
        self.assertEqual(
            p["highAvailability"],
            "[if(equals(parameters('haMode'), 'Disabled'), createObject('mode', 'Disabled'), createObject('mode', "
            "parameters('haMode'), 'standbyAvailabilityZone', if(equals(parameters('haMode'), 'ZoneRedundant'), "
            "parameters('standbyZone'), parameters('primaryZone'))))]",
            "PostgreSQL HA no longer follows haMode with the standby in another zone")
        self.assertEqual(p["backup"]["geoRedundantBackup"], "[if(parameters('geoRedundantBackup'), 'Enabled', 'Disabled')]")
        self.assertIn("parameters('backupRetentionDays')", json.dumps(p["backup"]))
        self.assertEqual(bound["haMode"]["value"], "[parameters('postgresHaMode')]")
        self.assertEqual(bound["geoRedundantBackup"]["value"], "[parameters('postgresGeoRedundantBackup')]")
        self.assertEqual(param_default("main.json", "postgresHaMode"), "ZoneRedundant")
        self.assertIs(param_default("main.json", "postgresGeoRedundantBackup"), True)
        pgb = {x["name"]: x["value"] for x in t["variables"]["pgbouncerSettings"]}
        self.assertEqual(pgb.get("pgbouncer.enabled"), "true", "built-in PgBouncer must be on where the tier has it")
        self.assertEqual(t["variables"]["settings"],
                         "[concat(if(parameters('pgbouncerEnabled'), variables('pgbouncerSettings'), createArray()), "
                         "variables('baseSettings'), variables('queryStoreSettings'))]")
        self.assertEqual(bound["pgbouncerEnabled"]["value"], "[variables('pgbouncerEnabled')]")
        self.assertEqual(load("main.json")["variables"]["pgbouncerEnabled"], "[not(equals(parameters('postgresSkuTier'), 'Burstable'))]",
                         "PgBouncer must be on for every tier that has it (all but Burstable)")
        base = {x["name"]: x["value"] for x in t["variables"]["baseSettings"]}
        self.assertIn("BTREE_GIST", base["azure.extensions"], "docs/requests/db-azure-btree-gist.md")
        self.assertIn("PG_TRGM", base["azure.extensions"].split(","), "db AUD-PERF-07: pg_trgm allow-listed for the migration")
        self.assertEqual(t["variables"]["replicaSettings"],
                         "[if(parameters('pgbouncerEnabled'), variables('pgbouncerSettings'), createArray())]",
                         "the replica must get the PgBouncer settings of the primary")
        loops = {r["copy"]["name"]: r for r in resources_of(t, "Microsoft.DBforPostgreSQL/flexibleServers/configurations")}
        self.assertEqual(loops["config"]["copy"]["count"], "[length(variables('settings'))]")
        self.assertEqual(loops["replicaConfig"]["copy"]["count"], "[length(variables('replicaSettings'))]")
        self.assertIn("parameters('replicaName')", loops["replicaConfig"]["name"])

    def test_container_apps_environment_is_zone_redundant(self):
        t, bound = module("main.json", "containerenv")
        (env,) = resources_of(t, "Microsoft.App/managedEnvironments")
        self.assertEqual(env["properties"]["zoneRedundant"], "[parameters('zoneRedundant')]")
        self.assertEqual(bound["zoneRedundant"]["value"],
                         "[and(parameters('privateNetworking'), parameters('containerEnvZoneRedundant'))]")
        self.assertIs(param_default("main.json", "containerEnvZoneRedundant"), True)
        prod = params("prod.parameters.json")
        self.assertIs(prod["containerEnvZoneRedundant"], True)
        self.assertIs(prod["privateNetworking"], True, "zone redundancy needs the VNet")

    def test_budget_notifications_are_on(self):
        t, _ = module("main.json", "budget")
        (b,) = resources_of(t, "Microsoft.Consumption/budgets")
        notes = b["properties"]["notifications"]
        self.assertGreaterEqual(len(notes), 2)
        for k, n in notes.items():
            self.assertIs(n["enabled"], True, f"budget notification {k} disabled")
            self.assertEqual(n["contactEmails"], "[parameters('contactEmails')]")

    def test_budget_is_skipped_only_when_the_cost_policy_is_off(self):
        main = load("main.json")
        b = main["resources"]["budget"] if isinstance(main["resources"], dict) else next(
            r for r in main["resources"] if r.get("name") == "budget")
        self.assertEqual(b.get("condition"), "[parameters('deployBudget')]")
        self.assertIs(param_default("main.json", "deployBudget"), True)
        for env in ("dev", "dev-lite", "prod"):
            self.assertIs(params(f"{env}.parameters.json")["deployBudget"], True, f"{env}: budget on by default")
            src = (ROOT / "infra" / "params" / f"{env}.bicepparam").read_text(encoding="utf-8")
            self.assertIn("param deployBudget = envDeployBudget != 'false'", src)
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('elif grep -qi "cost policy is turned off" <<<"$budget_err"; then', d)
        self.assertIn('die "cannot read budgets in $RG"', d, "any other budget read failure must stop the deploy")
        self.assertIn("::warning::No budget", d)

    def test_waf_is_attached_and_follows_its_mode(self):
        t, bound = module("main.json", "frontdoor")
        (waf,) = resources_of(t, "Microsoft.Network/FrontDoorWebApplicationFirewallPolicies")
        self.assertEqual(waf["properties"]["policySettings"]["mode"], "[parameters('wafMode')]")
        self.assertEqual(waf["properties"]["policySettings"]["enabledState"], "Enabled")
        self.assertEqual(bound["wafMode"]["value"], "[parameters('wafMode')]")
        for env_name in ("dev", "prod"):
            self.assertEqual(params(f"{env_name}.parameters.json")["wafMode"], "Prevention", env_name)
        (sp,) = resources_of(t, "Microsoft.Cdn/profiles/securityPolicies")
        self.assertEqual(sp["properties"]["parameters"]["type"], "WebApplicationFirewall")


class SizingParameters(unittest.TestCase):
    def wf(self, name):
        return (WORKFLOWS / name).read_text(encoding="utf-8")

    def test_final_profile_is_zone_redundant_with_geo_backup(self):
        p = params("prod.parameters.json")
        self.assertEqual(p["postgresHaMode"], "ZoneRedundant")
        self.assertIs(p["postgresGeoRedundantBackup"], True, "geo backup can only be set at creation")
        self.assertEqual(p["postgresSkuTier"], "GeneralPurpose")
        self.assertIs(p["deployFrontDoor"], True)
        for env in ("dev", "prod"):
            q = params(f"{env}.parameters.json")
            self.assertRegex(q["budgetStartDate"], r"^\d{4}-\d{2}-01$", f"{env}: budget must start on the 1st")
            self.assertGreater(q["budgetAmount"], 0)
            self.assertTrue(q["alertEmails"], f"{env}: budget contact e-mail")

    def test_rehearsal_profile_matches_what_exists(self):
        # docs/28 "Exception approved": dev adopts exactly the resources created on 2026-10-06; no fleet additions.
        p = params("dev.parameters.json")
        expected = {
            "postgresSkuTier": "GeneralPurpose", "postgresSkuName": "Standard_D2ds_v5", "postgresStorageType": "PremiumV2_LRS",
            "postgresStorageSizeGb": 128, "postgresStorageIops": 3000, "postgresStorageThroughputMBps": 125,
            "postgresHaMode": "ZoneRedundant", "postgresGeoRedundantBackup": True, "postgresBackupRetentionDays": 7,
            "postgresReadReplica": False, "privateNetworking": True, "deployFrontDoor": True,
            "frontDoorSku": "Standard_AzureFrontDoor", "frontDoorPrivateLink": False, "storageSku": "Standard_ZRS",
            "registrySku": "Basic", "vnetAddressPrefix": "10.51.0.0/16", "acaSubnetPrefix": "10.51.0.0/24",
            "postgresSubnetPrefix": "10.51.2.0/28", "budgetAmount": 130,
        }
        for k, v in expected.items():
            self.assertEqual(p[k], v, f"dev must match the existing resources: {k}")
        a = params("dev.apps.parameters.json")
        self.assertIs(a["frontDoorEnabled"], True)
        self.assertLessEqual(a["apiMaxReplicas"], 2, "no fleet-sized additions")

    def test_reset_deletes_only_for_an_owner_approved_lite_profile(self):
        r = (WORKFLOWS / "reset.yml").read_text(encoding="utf-8")
        self.assertIn('if [ "${CONFIRM_TEXT}" = "owner approved reset" ] && [ "${PROFILE}" = "dev-lite" ]; then', r)
        self.assertNotRegex(r, r"(?m)^\s*(push|pull_request|schedule|workflow_call):", "manual dispatch only")
        script = (ROOT / "infra" / "scripts" / "reset-to-profile.sh").read_text(encoding="utf-8")
        self.assertIn('[ "${OWNER_APPROVED:-}" != yes ] || [ "${env_name%-lite}" = "$env_name" ]', script)
        # D-OWNER-FINAL-ONLY-01: the test account is retired, so a reset can only ever touch a THROWAWAY. The job is hard-wired to an
        # environment no Azure identity trusts, behind a guard job that needs an owner-set switch, and the group is a throwaway by name.
        self.assertEqual(re.findall(r"(?m)^    environment: (.+)$", r), ["azure-throwaway"], "a literal: no input can point the reset at a final environment")
        for name in ("azure-final", "azure-stage", "azure-prod", "azure-dev"):
            self.assertNotIn(f"environment: {name}", r)
        self.assertIn("options: [dev-lite]", r, "only the throwaway profile is offered")
        guard, reset = r[r.index("\n  guard:"):r.index("\n  reset:")], r[r.index("\n  reset:"):]
        self.assertNotRegex(guard, r"(?m)^    environment:", "the guard enters no GitHub environment")
        self.assertNotIn("azure/login@", guard)
        self.assertIn('if [ "${THROWAWAY}" != "true" ]; then', guard)
        self.assertIn("THROWAWAY: ${{ vars.ARON_THROWAWAY_ENVIRONMENT }}", guard)
        self.assertIn("    needs: guard\n", reset, "a refused guard skips the reset job, so its environment is never even created")
        self.assertNotRegex(reset, r"(?m)^    if:", "nothing may let the reset job run after a failed guard")
        self.assertIn('if ! [[ "${AZURE_RESOURCE_GROUP}" =~ ^rg-aron-throwaway(-[a-z0-9]+)?$ ]]; then', reset)
        self.assertLess(reset.index("rg-aron-throwaway(-[a-z0-9]+)?$"), reset.index("azure/login@"), "the name is checked before any Azure sign-in")
        self.assertNotIn("id-token: write", r[:r.index("\njobs:")], "only the reset job may ask for an Azure token")
        self.assertIn('if [ "${CONFIRM:-}" = "$rg" ] && ! [[ "$rg" =~ ^rg-aron-throwaway(-[a-z0-9]+)?$ ]]; then', script)
        self.assertLess(script.index("^rg-aron-throwaway(-[a-z0-9]+)?$ ]]; then"), script.index("note \"deleting ${#doomed[@]} resource(s)"),
                        "the script itself refuses to delete outside a throwaway group, before the first delete")

    def test_reset_guard_and_group_name_refuse_everything_that_is_not_a_throwaway(self):
        import subprocess
        r = (WORKFLOWS / "reset.yml").read_text(encoding="utf-8")

        def block(step_name):
            step = r[r.index(f"- name: {step_name}"):]
            body = step[step.index("run: |\n") + len("run: |\n"):]
            lines = []
            for ln in body.splitlines():
                if ln.strip() and not ln.startswith("          "):
                    break
                lines.append(ln[10:])
            return "\n".join(lines)
        guard, name = block("Refuse everything that is not a throwaway"), block("The resource group is a throwaway by name")
        base = {k: v for k, v in os.environ.items() if k not in ("REF", "PROFILE", "THROWAWAY", "AZURE_RESOURCE_GROUP")}
        integ = f"refs/heads/{INTEGRATION_BRANCH}"

        def run(script, **env):
            return subprocess.run(["bash", "-e", "-c", script], env={**base, "INTEGRATION_BRANCH": INTEGRATION_BRANCH, **env},
                                  capture_output=True, text=True, timeout=30).returncode
        self.assertEqual(run(guard, REF=integ, PROFILE="dev-lite", THROWAWAY="true"), 0)
        self.assertNotEqual(run(guard, REF=integ, PROFILE="dev-lite", THROWAWAY=""), 0, "today: no throwaway exists, every run stops here")
        self.assertNotEqual(run(guard, REF=integ, PROFILE="dev-lite", THROWAWAY="false"), 0)
        self.assertNotEqual(run(guard, REF="refs/heads/main", PROFILE="dev-lite", THROWAWAY="true"), 0)
        for prof in ("final", "stage", "stage-lite", "prod", "dev", ""):
            self.assertNotEqual(run(guard, REF=integ, PROFILE=prof, THROWAWAY="true"), 0, prof)
        for rg in ("rg-aron-throwaway", "rg-aron-throwaway-a1"):
            self.assertEqual(run(name, AZURE_RESOURCE_GROUP=rg), 0, rg)
        for rg in ("rg-aron-final", "rg-aron-stage", "rg-aron-prod", "rg-aron-dev", "", "rg-aron-throwaway-", "xrg-aron-throwaway", "rg-aron-throwaway-a b",
                   "rg-aron-final-throwaway", "rg-aron-throwaway-A"):
            self.assertNotEqual(run(name, AZURE_RESOURCE_GROUP=rg), 0, repr(rg))

    def test_deploy_runs_the_what_if_guard_before_main(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertLess(d.index("az deployment group what-if"), d.index("az deployment group create -g \"$RG\" -n aron-infra"))
        self.assertIn('infra/scripts/whatif-guard.py "$whatif_file" || die', d)

    def test_what_if_guard_decisions(self):
        import subprocess, tempfile
        srv = "/subscriptions/s/resourceGroups/rg/providers/Microsoft.DBforPostgreSQL/flexibleServers/psql"
        sub = "/subscriptions/s/resourceGroups/rg/providers/Microsoft.Network/virtualNetworks/v/subnets/snet-pg"

        def run(change, existing=srv):
            with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
                json.dump({"changes": [change]}, f)
            r = subprocess.run([sys.executable, str(ROOT / "infra" / "scripts" / "whatif-guard.py"), f.name],
                               env={**os.environ, "EXISTING_POSTGRES_IDS": existing}, capture_output=True, text=True)
            os.unlink(f.name)
            return r.returncode

        def modify(path, before, after):
            return {"resourceId": srv, "changeType": "Modify", "delta": [
                {"path": path, "propertyChangeType": "Modify", "before": before, "after": after}]}
        self.assertEqual(run(modify("properties.network.delegatedSubnetResourceId", sub, sub.upper())), 0,
                         "a case-only id difference is not a change")
        self.assertEqual(run(modify("properties.network.delegatedSubnetResourceId", sub, sub + "2")), 1)
        self.assertEqual(run(modify("sku.tier", "GeneralPurpose", "Burstable")), 1)
        self.assertEqual(run(modify("properties.administratorLoginPassword", "a", "b")), 0)
        self.assertEqual(run({"resourceId": srv, "changeType": "Delete"}), 1)
        self.assertEqual(run({"resourceId": srv + "2", "changeType": "Create"}), 1, "second server next to one")
        self.assertEqual(run({"resourceId": srv, "changeType": "Create"}, existing=""), 0, "first create")

    def test_network_ids_are_resolvable_by_what_if(self):
        # Module outputs are unknown at what-if time; an adopted server/environment would show a subnet "change".
        m = (ROOT / "infra" / "main.bicep").read_text(encoding="utf-8")
        self.assertNotRegex(m, r"network!?\.outputs\.(vnetId|postgresSubnetId|acaSubnetId)")
        self.assertIn("var pgSubnetId = resourceId('Microsoft.Network/virtualNetworks/subnets', n.vnet, 'snet-pg')", m)
        self.assertIn("var acaSubnetId = resourceId('Microsoft.Network/virtualNetworks/subnets', n.vnet, 'snet-aca')", m)

    def test_stage_profile_is_parameters_only_and_prod_shaped(self):
        # docs/30 s1: staging lives in the final account; here it is a parameter file nobody can deploy yet.
        st, pr = params("stage.parameters.json"), params("prod.parameters.json")
        self.assertEqual(st["environmentName"], "stage")
        for k in ("postgresSkuName", "postgresSkuTier", "postgresStorageType", "postgresHaMode", "privateNetworking",
                  "deployFrontDoor", "frontDoorSku", "containerEnvZoneRedundant", "postgresReadReplica"):
            self.assertEqual(st[k], pr[k], f"stage must be prod-shaped in {k}")
        self.assertNotEqual(st["vnetAddressPrefix"], pr["vnetAddressPrefix"])
        self.assertEqual(params("stage.apps.parameters.json")["environmentName"], "stage")
        # D-FINAL-INFRA-03: stage is deployable (final account only); prod is still never offered by hand.
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('case "$PROFILE" in dev|dev-lite|final|stage|stage-lite|prod) ;;', d)
        options = self.wf("deploy.yml").split("options:")[1].split("\n")[0]
        self.assertEqual(options.strip(), "[final, stage, stage-lite]", "dev and dev-lite are retired (D-OWNER-FINAL-ONLY-01)")
        self.assertNotIn("prod", options, "AUD-DG-08: no manual prod deploy (promote-prod only)")

    def test_promotion_workflows_are_inert_until_the_final_account(self):
        pp, ra = self.wf("promote-prod.yml"), self.wf("release-app.yml")
        for name, w in (("promote-prod", pp), ("release-app", ra)):
            self.assertIn("vars.ARON_FINAL_ACCOUNT", w, name)
            self.assertIn(f"title={name} is inert", w, name)
        self.assertIn("needs.guard.outputs.go == 'true'", pp)
        self.assertIn("uses: ./.github/workflows/deploy.yml", pp)
        self.assertIn("git merge-base --is-ancestor", pp, "promote only what is on main")
        self.assertIn('select(.name == "Deploy to stage" and .conclusion == "success")', pp, "soak = a real staging deploy")
        self.assertIn("environment: prod", pp)
        self.assertIn("needs.guard.outputs.go == 'true'", ra)
        for sname in ("ANDROID_SIGNING_KEYSTORE_BASE64", "ANDROID_SIGNING_KEYSTORE_PASSWORD",
                      "ANDROID_SIGNING_KEY_ALIAS", "ANDROID_SIGNING_KEY_PASSWORD"):
            self.assertIn(f"secrets.{sname}", ra)
        self.assertIn("--ks-pass env:KSP", ra, "passwords go to apksigner by environment, never on the command line")
        self.assertIn("SHA256SUMS", ra)

    def test_test_profile_matches_docs_28(self):
        p = params("dev-lite.parameters.json")
        self.assertEqual(p["postgresSkuTier"], "Burstable")
        self.assertRegex(p["postgresSkuName"], r"^Standard_B(1ms|2s)$")
        self.assertEqual(p["postgresStorageType"], "Premium_LRS", "Burstable cannot use SSD v2")
        self.assertLessEqual(p["postgresStorageSizeGb"], 32)
        self.assertEqual(p["postgresHaMode"], "Disabled")
        self.assertIs(p["postgresGeoRedundantBackup"], False)
        self.assertIs(p["postgresReadReplica"], False)
        self.assertEqual(p["postgresBackupRetentionDays"], 7)
        self.assertIs(p["deployFrontDoor"], False, "no Front Door/WAF in the TEST profile")
        self.assertIs(p["privateNetworking"], False)
        self.assertIs(p["enableLogAlerts"], False)
        self.assertEqual(p["storageSku"], "Standard_LRS")
        self.assertEqual(p["registrySku"], "Basic")
        self.assertLessEqual(float(p["logDailyQuotaGb"]), 0.5)
        self.assertLessEqual(p["budgetAmount"], 100, "the owner's whole budget is USD 100 a month")
        a = params("dev-lite.apps.parameters.json")
        self.assertIs(a["frontDoorEnabled"], False)
        self.assertEqual(a["apiMinReplicas"], 0, "api scales to zero")
        self.assertLessEqual(a["apiMaxReplicas"], 2)
        self.assertEqual((a["workerMinReplicas"], a["workerMaxReplicas"]), (1, 1))
        self.assertEqual(a["webMinReplicas"], 0)
        self.assertLessEqual(a["webMaxReplicas"], 1)
        self.assertEqual((a["workerCpu"], a["workerMemory"]), ("0.25", "0.5Gi"), "worker at the minimum size")
        # B1ms admits about 35 client connections (50 minus reserved).
        conns = a["apiMaxReplicas"] * (a["apiDbPoolMax"] + a["apiDbReadPoolMax"]) \
            + a["workerMaxReplicas"] * (a["workerDbPoolMax"] + a["workerDbReadPoolMax"]) + 2
        self.assertLessEqual(conns, 35, f"{conns} connections exceed what a Burstable B1ms admits")

    def test_prod_is_sized_for_the_fleet(self):
        p = params("prod.parameters.json")
        self.assertEqual(p["frontDoorSku"], "Premium_AzureFrontDoor", "managed WAF rules and Private Link")
        self.assertIs(p["frontDoorPrivateLink"], True)
        self.assertIs(p["postgresReadReplica"], True)
        self.assertIs(p["keyVaultPurgeProtection"], True)
        self.assertEqual(p["postgresBackupRetentionDays"], 35)
        self.assertEqual(p["postgresSkuName"], "Standard_D8ds_v5")
        a = params("prod.apps.parameters.json")
        self.assertGreaterEqual(a["apiMinReplicas"], 3, "at least one api replica per zone")
        self.assertGreaterEqual(a["apiMaxReplicas"], 30)

    def test_private_link_needs_premium(self):
        for env in ("dev", "prod"):
            p = params(f"{env}.parameters.json")
            if p["frontDoorPrivateLink"]:
                self.assertEqual(p["frontDoorSku"], "Premium_AzureFrontDoor", env)
            a = params(f"{env}.apps.parameters.json")
            self.assertEqual(a["frontDoorPrivateLink"], p["frontDoorPrivateLink"], f"{env}: infra and apps disagree")


class PowerShellScripts(unittest.TestCase):
    def test_no_jmespath_functions_in_az_queries(self):
        # az is a .cmd wrapper on Windows: cmd.exe re-parses the arguments and breaks on the parentheses of a JMESPath
        # function ("-o was unexpected at this time", docs/status/laptop.md). Filter in PowerShell instead.
        for ps1 in list((ROOT / "infra").glob("*.ps1")) + list((ROOT / "tools").glob("*.ps1")):
            for n, line in enumerate(ps1.read_text(encoding="utf-8").splitlines(), 1):
                if line.lstrip().startswith("#"):
                    continue
                for q in re.findall(r"--query\s+(\'[^\']*\'|\"[^\"]*\"|\S+)", line):
                    self.assertNotRegex(q, r"[()]", f"{ps1.name}:{n} uses a JMESPath function in --query: {q}")


class Bootstrap(unittest.TestCase):
    def test_trusts_both_github_subject_forms(self):
        b = (ROOT / "infra" / "bootstrap-azure.ps1").read_text(encoding="utf-8")
        self.assertIn('subject = "repo:${Repo}:environment:$Environment"', b)
        self.assertIn('"repo:$($repoInfo.owner.login)@$($repoInfo.owner.id)/$($repoInfo.name)@$($repoInfo.id):environment:$Environment"', b)
        self.assertNotIn(":pull_request", b.split("$creds = @(")[1].split(")")[0], "no pull-request credential")


class Workflows(unittest.TestCase):
    def text(self, name):
        return (WORKFLOWS / name).read_text(encoding="utf-8")

    def test_every_action_is_pinned_by_commit(self):
        for wf in WORKFLOWS.glob("*.yml"):
            for line in self.text(wf.name).splitlines():
                m = re.match(r"\s*(?:-\s*)?uses:\s*(\S+)", line)
                if not m or m.group(1).startswith("./"):
                    continue
                self.assertRegex(m.group(1), r"^[\w.-]+/[\w./-]+@[0-9a-f]{40}$", f"{wf.name}: {m.group(1)} not pinned")
                self.assertRegex(line, r"#\s*v\d+\.\d+\.\d+", f"{wf.name}: pin without its version comment")

    def test_deploy_signs_in_with_oidc_from_the_integration_branch(self):
        d = self.text("deploy.yml")
        self.assertIn("  id-token: write", d)
        self.assertIn("azure/login@", d)
        self.assertNotRegex(d, r"client-secret|creds:", "OIDC only, no client secret")
        for sname in ("AZURE_CLIENT_ID", "AZURE_TENANT_ID", "AZURE_SUBSCRIPTION_ID"):
            self.assertIn(f"secrets.{sname}", d)
        self.assertIn("    environment: ${{ (inputs.environment || 'final') == 'prod' && 'azure-prod' || (startsWith(inputs.environment || 'final', 'stage') && 'azure-stage' || 'azure-final') }}\n", d,
                      "no profile maps to the retired azure-dev; stage and prod have their own environments, the rest is azure-final")
        self.assertIn(f"INTEGRATION_BRANCH: {INTEGRATION_BRANCH}", d)
        # The exact guards (an inverted comparison would let every other branch deploy): only the four live profiles pass, each
        # with its own ref rule, and a profile without a rule fails closed.
        self.assertIn('          case "${ENV_NAME}" in\n            final|stage|stage-lite|prod) ;;\n            *) echo "::error::profile ${ENV_NAME} is not deployable', d)
        self.assertIn('[ "${REF}" = "refs/heads/${INTEGRATION_BRANCH}" ] || { echo "::error::final deploys only from ${INTEGRATION_BRANCH}, not ${REF}"; exit 1; }', d)
        self.assertIn('          else\n            # Unreachable after the case above; kept so that a profile added there without its own rule fails closed.\n'
                      '            echo "::error::no deploy rule for profile ${ENV_NAME}; nothing was deployed"\n            exit 1\n          fi\n', d)
        # prod: only a server-v* tag (promote-prod.yml); any other ref fails.
        self.assertIn('if [ "${ENV_NAME}" = prod ]; then\n', d)
        self.assertIn('            case "${REF}" in\n              refs/tags/server-v[0-9]*) echo', d)
        self.assertIn("title=Azure is not set up for this repository", d, "clear failure when secrets are absent")
        self.assertNotRegex(d, r"(?m)^\s*(push|pull_request|pull_request_target):", "deploy is called or dispatched only")
        # A GitHub concurrency group would cancel pending CI runs; deploy.sh serialises instead.
        self.assertIn("    concurrency:\n      group: deploy-${{ inputs.environment || 'final' }}${{ (github.event_name == 'workflow_dispatch' && inputs.rollback_sha != '') && '-rollback' || '' }}\n      cancel-in-progress: false", d,
                      "a deploy is never cancelled; a rollback has its own group, so a deploy never cancels a pending rollback")
        # CI audit s5 item 5: the group is on the job. A workflow-level group would be entered by every run.
        self.assertNotRegex(d, r"(?m)^concurrency:", "no workflow-level concurrency in deploy.yml")
        job = d[d.index("\n  deploy:"):]
        self.assertNotRegex(job, r"(?m)^    if:", "the deploy job is unconditional: there is no ci-triggered path left to filter (D-OWNER-FINAL-ONLY-01)")
        self.assertIn("RUN_MIGRATIONS: ${{ (github.event_name == 'workflow_dispatch' && inputs.run_migrations == false) && 'false' || 'true' }}", d)
        call = d[d.index("workflow_call:"):d.index("workflow_dispatch:")]
        self.assertIn("run_migrations:", call, "a called deploy (promote-prod) must see run_migrations = true, not null")
        self.assertIn('[ "${GITHUB_WORKFLOW}" = promote-prod ]', d, "prod only through promote-prod")
        self.assertIn('[ "${FINAL}" = "true" ]', d, "prod only in the final account")
        conditions = re.findall(r"(?m)^\s*if:\s*(.*)$", d)
        self.assertEqual(conditions, ["failure() && steps.login.outcome == 'failure'"],
                         "only the sign-in explanation may be conditional; no deploy step may be switched off")
        steps = ["Deploy only from the integration branch", "Check the Azure secrets", "azure/login@",
                 "scope-check.sh", "infra/deploy.sh"]
        body = d[d.index("\njobs:"):]
        pos = [body.index(x) for x in steps]
        self.assertEqual(pos, sorted(pos), "deploy workflow steps out of order")

    def test_deploy_script_order(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        d = d[d.index("# ---") :]  # the executable part, after the header comment
        order = ["merge-base --is-ancestor", "--template-file infra/main.bicep", "seed-secrets.sh", "backend.Dockerfile",
                 "ARON_DEPLOY_SERVICES=false", "containerapp job start", "ARON_DEPLOY_SERVICES=true",
                 "approve-private-link.sh", "smoke.sh", "die \"budget $BUDGET not found"]
        positions = [d.index(step) for step in order]
        self.assertEqual(positions, sorted(positions), "deploy steps out of order")
        self.assertIn('die "migrations $execution ended ${status}; the apps were NOT updated', d)
        self.assertIn("az containerapp job stop", d, "a timed-out migration is stopped before the lock is released")
        block = d[d.index('if [ "$RUN_MIGRATIONS" = true ]; then'):d.index("# ---", d.index('if [ "$RUN_MIGRATIONS" = true ]; then'))]
        self.assertIn('execution="$(az containerapp job start', block)
        # The only retry: a first execution that could not open a database connection, once.
        self.assertIn("for attempt in 1 2; do", block)
        self.assertIn('[ "$attempt" -eq 1 ] && [ "$status" = Failed ]', block)
        self.assertIn("FlywaySqlUnableToConnectToDbException|Connection is not available, request timed out", block)

    def test_held_row_is_one_table_row_of_at_most_400_characters(self):
        import subprocess, tempfile
        def row(text):
            with tempfile.TemporaryDirectory() as t:
                f = Path(t) / "migrations.hold"
                f.write_text(text)
                r = subprocess.run(["bash", "-c", f'source infra/scripts/lib.sh; held_row "{f}"'], cwd=ROOT, capture_output=True, text=True)
                self.assertEqual(r.returncode, 0, r.stderr)
                return r.stdout
        short = row("held until db 16\nlifts: lead\n")
        self.assertTrue(short.startswith("| Deploy | HELD ("), short)
        self.assertTrue(short.endswith("held until db 16 lifts: lead |\n"), short)
        long = row("x | y " * 500)
        self.assertLessEqual(len(long.rstrip("\n")), 400)
        self.assertTrue(long.rstrip("\n").endswith("... |"), "a cut reason ends in an ellipsis")
        self.assertEqual(long.count("|"), 3, "a pipe in the reason never splits the cell")
        self.assertEqual(long.count("\n"), 1, "one line")

    def test_successful_job_logs_are_printed_bounded(self):
        # D-OPS-DEPLOY-LOGS-01: the migrate and the dblogins job's console log also on SUCCESS, last 200 lines each.
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn("JOB_LOGS_TRIES=6 job_logs \"$1\" | tail -n 200", d)
        self.assertIn('{ note "migrations succeeded"; migrate_ok_exec="$execution"; break; }', d)
        self.assertLess(d.index("  resume_worker\n  # After the worker"), d.index('job_logs_ok "$migrate_ok_exec"'),
                        "the success log is read after the worker runs again")
        i = d.index('note "database logins succeeded"')
        self.assertIn('job_logs_ok "$execution"', d[i:i + 120])
        self.assertIn('seq 1 "${JOB_LOGS_TRIES:-24}"', d, "the failure path keeps its 12-minute wait by default")

    def test_deploy_hold_marker_stops_the_deploy_before_the_lock(self):
        # D-OPS-DEPLOY-HOLD-01: with infra/migrations.hold present nothing is deployed and no migration attempted; the
        # run ends green with a HELD summary row; a rollback ignores the hold. The check sits before the lock section.
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('if [ -f infra/migrations.hold ] && [ -z "$ROLLBACK_SHA" ]; then', d)
        self.assertIn('summary "$(held_row infra/migrations.hold)"', d)
        self.assertIn('summary "| Item | State |"', d, "the HELD row sits under a table header")
        self.assertLess(d.index("infra/migrations.hold"), d.index("# ---"), "the hold is checked before the lock is taken")
        self.assertLess(d.index("summary() {"), d.index("if [ -f infra/migrations.hold ]"), "summary() exists before the hold uses it")

    def test_ops_diagnose_is_read_only_and_integration_branch_only(self):
        # D-OPS-DIAGNOSE-01: the diagnostics workflow signs in as the deploy identity on the integration branch only and
        # its script never changes Azure (no update/start/stop/restart/delete/job start; the only "stop" text is a --help grep).
        w = (WORKFLOWS / "ops-diagnose.yml").read_text(encoding="utf-8")
        self.assertIn("workflow_dispatch:", w)
        self.assertNotIn("push:", w)
        # D-FINAL-INFRA-09: environment-aware, every profile through the guard script. D-OWNER-FINAL-ONLY-01: no azure-dev any more.
        self.assertIn("    environment: ${{ inputs.environment == 'stage' && 'azure-stage' || 'azure-final' }}\n", w)
        self.assertNotIn("azure-dev", w)
        # Superseded by the integration branch's default-deny (D-OPS-DIAGNOSE-API-06): no profile prints free text; names default from the profile.
        self.assertIn('JOB_PREFIX="${JOB_PREFIX:-caj-aron-${PROFILE}-migrate}"', w)
        self.assertIn('run: infra/scripts/final-account-guard.sh "${PROFILE}"', w)
        self.assertLess(w.index("final-account-guard.sh"), w.index("azure/login@"), "the guard runs before any Azure sign-in")
        self.assertIn("options: [final, stage]\n        default: final\n", w)
        guard = (ROOT / "infra" / "scripts" / "final-account-guard.sh").read_text(encoding="utf-8")
        self.assertIn('[ "$ref" = "refs/heads/claude/wonderful-thompson-k6ejnf" ]', guard)
        self.assertIn('[ "${ARON_FINAL_ACCOUNT:-}" = true ]', guard)
        self.assertIn('[ "$ref" = "refs/heads/main" ]', guard)
        self.assertIn('select(.type == "required_reviewers")', guard)
        self.assertIn("uses: azure/login@a641126d1b8aa4d1fa005f4f92df94a3a4c4c906", w)
        self.assertIn("uses: actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1", w)
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        sh = "\n".join(l for l in sh.splitlines() if not l.lstrip().startswith("#"))  # commands only, not comments
        for verb in ("containerapp update", "containerapp start ", "containerapp stop ", "containerapp restart", "job start",
                     "az deployment", "delete", "revision activate", "revision deactivate", "secret set", "keyvault secret"):
            self.assertNotIn(verb, sh, f"diagnose.sh must not run: {verb}")
        self.assertIn("grep -v -E 'DETAIL|parameters:'", sh, "server-log excerpts drop row values")
        self.assertIn("set -uo pipefail", sh)

    def test_diagnose_reads_the_worker_console_log_and_keeps_statements_out(self):
        # D-OPS-DIAGNOSE-WORKER-01, now under the default-deny shape (D-OPS-DIAGNOSE-API-06): the worker's console is read through the shared structured query (level, logger,
        # exception class, SQLSTATE, ms, a fixed label such as the job-run lines); the anchored statement exclusion stays on the PostgreSQL server-log query.
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        self.assertIn('console_section "$WORKER_APP" "$WORKER_APP"', sh)
        c = sh[sh.index("KQL_CONSOLE="):sh.index("console_section() {")]
        self.assertIn("ContainerAppConsoleLogs_CL", c)
        self.assertIn("parse_json(line)", c, "the JSON console line is parsed, not printed raw")
        self.assertIn("bundle|lapsed", c, "job-run lines (bundle pre-generation, outlet request lapse) get a fixed label")
        self.assertIn("gettype(j) == 'dictionary'", c, "a JSON line with no message never falls back to the raw JSON")
        self.assertNotIn("substring(", c, "the whole text is fetched, redacted and only then cut in the shell")
        cs = sh[sh.index("console_section() {"):sh.index('if [ -n "${ws:-}" ]; then\n  section "Log Analytics: console log of job executions')]
        self.assertIn("where app == '$app'", cs)
        pg = sh[sh.index("PostgreSQLLogs'"):sh.index('console_section "$WORKER_APP" "$WORKER_APP"')]
        self.assertIn("where not(msg matches regex @'-LOG:\\s+(execute|statement|parse|bind)')", pg,
                      "anchored: a statement record is dropped even when log_statement is turned on")

    def test_diagnose_reads_the_api_console_and_preflight_with_redaction(self):
        # D-OPS-DIAGNOSE-API-06 (round 5): DEFAULT-DENY for free text. Every query projects named structured columns only unless include_messages is true;
        # the message passes the redactor in strict mode; request lines stay out of the cap; redact before cut; every section redacted.
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        w = (WORKFLOWS / "ops-diagnose.yml").read_text(encoding="utf-8")
        self.assertIn('API_APP="${5:-ca-aron-dev-api}"', sh)
        self.assertIn('INCLUDE_MESSAGES=false; _args=()', sh)
        self.assertIn('"$JOB_PREFIX" "$WORKER_APP" "$API_APP" | tee', w)
        self.assertIn("API_APP: ${{ inputs.api_app }}", w)
        # Round 6 (lead ruling A): the workflow has NO message input at all; message mode is a flag of the script for a private terminal, refused under GITHUB_ACTIONS.
        for needle in ("include_messages", "include-messages", "INCLUDE_MESSAGES", "inputs.include"):
            self.assertNotIn(needle, w.split("name: ops-diagnose")[1], f"the workflow must not carry {needle}")
        self.assertIn('[ "$_x" = "--include-messages" ]', sh)
        self.assertIn('[ -n "${GITHUB_ACTIONS:-}" ]', sh)
        self.assertNotIn('INCLUDE_MESSAGES="${', sh, "message mode is not an argument or an environment value")
        self.assertIn('console_section "$API_APP" "$API_APP"', sh)
        cs = sh[sh.index("console_section() {"):sh.index('if [ -n "${ws:-}" ]; then\n  section "Log Analytics: console log of job executions')]
        self.assertIn("where not(lg startswith 'aron.request')", cs, "request lines cannot push start-up lines and errors out of the cap")
        self.assertIn("top 150 by TimeGenerated desc", cs)
        # The default branch projects the structured columns and never msg/line/st; the message column exists only in the include_messages branch.
        default_q = cs[cs.index("else\n    echo \"(columns:"):]
        self.assertIn("project TimeGenerated, lvl, lg, exc, cause, sqlstate, ms, what\"", default_q)
        for col in (", msg", ", line", ", st"):
            self.assertNotIn(col, default_q.split("qc=")[0], f"the default query must not project {col.strip(', ')}")
        msg_q = cs[:cs.index("else\n    echo \"(columns:")]
        self.assertIn("project TimeGenerated, lvl, lg, exc, cause, sqlstate, ms, what, msg", msg_q)
        self.assertIn("$KQL_HELD", msg_q); self.assertIn("| held_note", msg_q)
        self.assertIn("extend held = msg matches regex", sh)
        self.assertNotIn("where not(line matches regex", cs, "no exclusion on the raw JSON line")
        c = sh[sh.index("KQL_CONSOLE="):sh.index("KQL_HELD=")]
        self.assertIn("gettype(j) == 'dictionary'", c); self.assertIn("(no message)", c)
        self.assertIn("replace_regex(", c, "one row is one line")
        self.assertIn("waiting-item sweep enabled", c, "the sweep start-up line has a fixed label")
        self.assertIn("pre-flight: nothing to do", c)
        self.assertIn("exc = coalesce(tostring(j.throwable.className)", c, "the exception class comes from the structured throwable first")
        self.assertIn("cause = coalesce(tostring(j.throwable.cause.className)", c); self.assertIn("sqlstate = ", c)
        self.assertNotIn("nullif", c, "nullif is not a KQL function")
        # The other sections: system log, job console, PG log, pre-flight: structured by default, text only with include_messages.
        for needle in ("project TimeGenerated, who, typ, reason, exitcode | take 200", "project TimeGenerated, exec, lvl, what, sqlstate, script | take 400",
                       "project TimeGenerated, sev, head | take 300", "project TimeGenerated, exec, what\"", "project TimeGenerated, typ, reason, exitcode\""):
            self.assertIn(needle, sh, needle)
        pre = sh[sh.index('section "Log Analytics: migrate job pre-flight lines'):sh.index('section "worker app $WORKER_APP"')]
        self.assertIn("what startswith 'pre-flight'", pre)
        dflt = pre[pre.index("  else\n"):pre.index("  fi\n")]
        self.assertIn("project TimeGenerated, exec, what\"", dflt)
        self.assertNotIn("msg", dflt.replace("--analytics-query", ""), "the default pre-flight query prints the label, not the message")
        # Redact before cut: no query output is cut before it is redacted, and every query result goes through la()/show/showm.
        self.assertNotRegex(sh, r"\| cut -c1-\d+\s*\|\s*redact", "cut before redact")
        for line in sh.splitlines():
            if "az monitor log-analytics query" in line and not line.lstrip().startswith("#") and "-o tsv" in line:
                self.assertTrue("| showm " in line or "| show " in line or "| held_note" in line or "out=\"$(" in line or "LA_OUT=\"$(az monitor log-analytics query" in line, line)
        code = "\n".join(l for l in sh.splitlines() if not l.lstrip().startswith("#"))
        self.assertNotIn("substring(", code.replace("substring(sha256", ""), "no KQL substring before redaction")
        self.assertNotIn("cut -c", code, "cut works on bytes: cut by characters inside the filter (show N)")
        self.assertNotIn("substr($0", code, "no byte-based awk cut")
        self.assertIn("exec > >(redact)", sh, "everything printed, the older sections too, passes the net")
        for name in ("resource-group", "since", "until", "job-prefix", "worker-app", "api-app"):
            self.assertIn('valid ' + name + ' ', sh, name)
        self.assertLess(w.index("Validate the inputs"), w.index("azure/login@"), "inputs are validated before the Azure login")
        self.assertIn("set -o pipefail", w)
        self.assertIn("grep -q '^diagnose: done (read-only)$' diagnose.txt", w, "a dead filter or an early stop turns the step red")
        self.assertIn("free-text names", sh.lower().replace("FREE-TEXT", "free-text"), "the comment says honestly what is not caught")
        self.assertIn("messages are OFF by default in a public log", sh)

    def test_diagnose_runs_with_a_stub_az_in_both_modes(self):
        # Runs the whole script against a fake `az`: default mode never sends a message column to the query; message mode does, behind the strict filter, and still ends with the final line.
        import subprocess, tempfile, os, stat
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        with tempfile.TemporaryDirectory() as d:
            az = os.path.join(d, "az"); log = os.path.join(d, "q.log")
            open(az, "w").write(r"""#!/usr/bin/env bash
if [ "$1 $2 $3" = "monitor log-analytics workspace" ]; then echo ws-id; exit 0; fi
if [ "$1 $2" = "monitor log-analytics" ]; then
  q=""; cols=""; while [ $# -gt 0 ]; do case "$1" in --analytics-query) q="$2";; --query) cols="$2";; esac; shift; done
  printf '%s\n---\n' "$q" >> "$STUB_LOG"
  case "$cols" in "[0].[held, shown]") printf '2\t9\n';; "[0].[plain, total]") printf '3\t40\n';; "[0].dropped") printf '2\n';;
    *) printf 'T0\tERROR\tcom.x.Y\tjava.lang.IllegalStateException\t\t57014\t\tunhandled error\nT1\tINFO\taron.sync\tsession abc123def456 opened for 01712345678\n';; esac; exit 0; fi
exit 0
""")
            os.chmod(az, os.stat(az).st_mode | stat.S_IEXEC)
            for mode in ("false", "true"):
                open(log, "w").close()
                env = {"PATH": d + ":/usr/bin:/bin", "STUB_LOG": log, "AZURE_RESOURCE_GROUP": "rg-x"}
                flag = ["--include-messages"] if mode == "true" else []
                r = subprocess.run(["bash", script, *flag, "2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z", "caj-aron-dev-migrate", "ca-aron-dev-worker", "ca-aron-dev-api"], capture_output=True, text=True, env=env)
                self.assertEqual(0, r.returncode, r.stderr)
                self.assertTrue(r.stdout.rstrip().endswith("diagnose: done (read-only)"), r.stdout[-200:])
                self.assertIn(f"include_messages={mode}", r.stdout)
                self.assertNotIn("01712345678", r.stdout)
                queries = open(log).read()
                if mode == "false":
                    self.assertIn("(2 record(s) dropped: unknown log line prefix shape)", r.stdout, "the KQL path prints the count of records of an unknown prefix shape")
                    self.assertNotRegex(queries, r"project [^\n|]*\bmsg\b")
                    self.assertNotRegex(queries, r"project [^\n|]*\btxt\b")
                    self.assertNotRegex(queries, r"project [^\n|]*\bline\b")
                else:
                    self.assertRegex(queries, r"project TimeGenerated, lvl, lg, exc, cause, sqlstate, ms, what, msg")
                    self.assertIn("[redacted-line]", r.stdout, "strict mode replaced the line that still holds a key-like word and a mixed value")
                    self.assertIn("unhandled error", r.stdout)
            # Message mode is refused under GitHub Actions (a public job log), before any query: with GITHUB_ACTIONS set the flag exits 2 and nothing is sent to Azure.
            open(log, "w").close()
            env = {"PATH": d + ":/usr/bin:/bin", "STUB_LOG": log, "AZURE_RESOURCE_GROUP": "rg-x", "GITHUB_ACTIONS": "true"}
            r = subprocess.run(["bash", script, "--include-messages", "2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z"], capture_output=True, text=True, env=env)
            self.assertEqual(2, r.returncode, r.stdout + r.stderr)
            self.assertIn("refused under GitHub Actions", r.stderr)
            self.assertEqual("", open(log).read(), "no query was sent")
            self.assertEqual("", r.stdout.strip(), "nothing was printed")
            # Without the flag the same environment runs (the default mode is what the workflow uses).
            r = subprocess.run(["bash", script, "2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z"], capture_output=True, text=True, env=env)
            self.assertEqual(0, r.returncode, r.stderr)

    def test_diagnose_redaction_behaviour(self):
        # D-OPS-DIAGNOSE-API-01: pipe sample lines through the real net (diagnose.sh --redact) and assert nothing sensitive survives.
        import subprocess
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        def run_note(text):
            return subprocess.run(["bash", script, "--held-note"], input=text, capture_output=True, text=True, check=True, env={"PATH": "/usr/bin:/bin"}).stdout
        def run(text, width=None):
            cmd = ["bash", script, "--redact"] + ([str(width)] if width else [])
            return subprocess.run(cmd, input=text, capture_output=True, text=True, check=True, env={"PATH": "/usr/bin:/bin"}).stdout
        phones = ["01712345678", "017-1234-5678", "017 1234 5678", "+880 1712 345678", "+8801712345678", "880-1712-345678", "1712345678",
                  "tel01712345678x", "ph:01712345678", "\u09e6\u09e7\u09ed\u09e7\u09e8\u09e9\u09ea\u09eb\u09ec\u09ed\u09ee"]
        for ph in phones:
            out = run(f"outlet call from {ph} done\n")
            self.assertIn("[phone]", out, f"phone form not caught: {ph!r} -> {out!r}")
            self.assertFalse(any(c.isdigit() for c in out.replace("[phone]", "")), f"digits survive: {ph!r} -> {out!r}")
        cases = {
            "rahim.uddin@example.com": "@", "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sigvalue123": "eyJ", "Authorization: Bearer abcDEF123.xyz-789": "abcDEF123",
            "user_name=rahim99": "rahim99", '"full_name":"Abu Zafar"': "Abu", "password=hunter2xyz": "hunter2xyz", "otp=123456": "123456", "OTP is 654321": "654321",
            "pin: 4321": "4321", "Cookie: session=abcd1234efgh": "abcd1234", "Set-Cookie: sid=zzTop9988; Path=/": "zzTop9988",
            "jdbc:postgresql://db.host:5432/aron?user=app&password=pw0rd": "pw0rd", "Server=db;User Id=appuser;Password=s3cr3tpw": "s3cr3tpw",
            "AccountKey=QUJDREVGR0g=": "QUJDREVGR0g", "SharedAccessSignature=sv=2021&sig=abcdef": "abcdef",
            "client 203.0.113.77 and 2001:db8::1 and 2001:0db8:85a3:0000:0000:8a2e:0370:7334": "203.0.113.77",
            "device 123e4567-e89b-12d3-a456-426614174000": "123e4567",
        }
        for text, secret in cases.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text!r} -> {out!r}")
        self.assertIn("[ip]", run("2001:db8::1\n"))
        more = {
            "access_token=" "abc123def": "abc123def", "refreshToken: " "abc123def": "abc123def", "otp_code=" "123456": "123456", "client_secret=" "zzTopSecret": "zzTopSecret",
            "sessionid=" "abc123def": "abc123def", "pass=" "hunter22": "hunter22", "Instrumentation" "Key=" "abcabc111": "abcabc111", "sessionKey=" "abc123def": "abc123def",
            'password="a b c d"': "b c", "'secret': 'two words'": "two words", "the password is <hunter22>": "hunter22", "the password is &lt;hunter22&gt;": "hunter22",
            "otp sent, please enter 481516 now": "481516", "your pin 4821 was used": "4821", "SAS sig=abcdef123456": "abcdef123456",
            "call (017) 1234-5678": "1234", "call 017.1234.5678": "1234", "call 017_1234_5678": "1234", "call 017/1234/5678": "1234", "call [+880] 1712345678": "1712345678",
            "call 0 1 7 1 2 3 4 5 6 7 8": "7 8", "\u0660\u0661\u0667\u0661\u0662\u0663\u0664\u0665\u0666\u0667\u0668": "\u0667",
            "dev 123e4567e89b12d3a456426614174000": "123e4567e89b",
        }
        for text, secret in more.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text!r} -> {out!r}")
        # What the operator needs stays readable: a request id still matches across lines (a stable short hash), shas, versions, epoch seconds.
        a, b = run("req 123e4567-e89b-12d3-a456-426614174000 start\nreq 123e4567-e89b-12d3-a456-426614174000 end\nreq 123e4567-e89b-12d3-a456-426614174999 other\n").splitlines()[:3], None
        import re as _re
        ids = [_re.search(r"\[uuid:([0-9a-f]{8})\]", x).group(1) for x in a]
        self.assertEqual(ids[0], ids[1], "the same request id gives the same text")
        self.assertNotEqual(ids[0], ids[2])
        sha = "4a3b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d"
        for line in (f"build {sha} started", f"commit={sha}", f"health ok {sha}", "version 1.20.3.4 ready", "build 1.20.3.4", "exp=1731234567 iat=1731230000"):
            self.assertEqual(line + "\n", run(line + "\n"), line)
        self.assertNotIn(sha, run(f"token blob {sha}\n"), "a 40-hex run with no build/commit/sha context is still redacted")
        # B2: a Bangla line cut in the middle of a character, and bytes that are not UTF-8 at all, never kill the filter: every later line still appears.
        bangla = "\u09ac\u09be\u0982\u09b2\u09be " * 30
        text = bangla + "\nafter-1\n"
        out = run(text, 37)
        self.assertEqual(2, len(out.splitlines()), out)
        self.assertTrue(out.splitlines()[0].startswith("\u09ac"), out)
        self.assertEqual(37, len(out.splitlines()[0]), "the cut counts characters, not bytes")
        raw = b"ok-1\n" + "\u09ac\u09be".encode()[:4] + b"\xe0\xa6 broken\nok-3 01712345678\n\xff\xfe tail\nok-5\n"
        r = subprocess.run(["bash", script, "--redact", "20"], input=raw, capture_output=True, env={"PATH": "/usr/bin:/bin"})
        self.assertEqual(0, r.returncode, r.stderr)
        lines = r.stdout.decode("utf-8").splitlines()
        self.assertEqual(5, len(lines), lines)
        self.assertEqual("ok-1", lines[0]); self.assertEqual("ok-5", lines[4]); self.assertNotIn("1712", lines[2])
        # B1: the held-back count reads the two numbers whatever az prints (tab, newline, capitalised or not).
        for sample in ("3\t12\n", "3\n12\n", "3 12", "3,12"):
            self.assertEqual("(3 line(s) held back by the secret-word exclusion, 12 not held; the list above is capped at the newest 150)\n", run_note(sample), sample)
        self.assertEqual("(held-back count unavailable)\n", run_note("True\tFalse\n"))
        self.assertEqual("(held-back count unavailable)\n", run_note(""))
        # Ordinary diagnostics text survives: a timestamp, a level, a class name, a count.
        keep = "2026-11-18T09:54:57Z ERROR aron.sync waiting-item sweep failed: 3 rows, SQLState 57014 at 09:54:57"
        self.assertEqual(keep + "\n", run(keep + "\n"))
        # A line cut at the boundary: redact first, so a number that straddles the cut leaves no fragment behind.
        line = "x" * 190 + " 01712345678 trailing\n"
        out = run(line, 200)
        self.assertNotRegex(out, r"0171|1712|12345", out)
        # Bad inputs are refused before any az call (az is not on the PATH here).
        for bad in (["x'y", "2026-11-18T09:00:00Z"], ["2026-11-18T09:00:00Z", "2026-11-18T09:00:00Z'"], ["2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z", "a b"],
                    ["2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z", "ok", "UPPER"], ["2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z", "ok", "ok", "x;y"]):
            r = subprocess.run(["bash", script] + bad, capture_output=True, text=True, env={"PATH": "/usr/bin:/bin", "AZURE_RESOURCE_GROUP": "rg-aron-dev"})
            self.assertEqual(2, r.returncode, (bad, r.stdout, r.stderr))

    def test_diagnose_redaction_is_linear_and_reads_well(self):
        # Review of f16963bd: bounded patterns (no quadratic blow-up on an unbroken run), more key and value shapes, less over-redaction, a per-run salt, CRLF, the fail-closed notice.
        import subprocess, time, re as _re
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        env0 = {"PATH": "/usr/bin:/bin"}
        def run(text, extra=None, width=None):
            e = dict(env0); e.update(extra or {})
            cmd = ["bash", script, "--redact"] + ([str(width)] if width else [])
            return subprocess.run(cmd, input=text.encode(), capture_output=True, env=e, check=True).stdout.decode("utf-8")
        # (1) 100 KB unbroken runs finish in seconds (they took 30+ s per 16 KB before the prefixes were bounded).
        n = 100000
        for name, blob in {"letters": "a" * n, "hex": "0123456789abcdef" * (n // 16), "digits": "1" * n, "alnum then at": "a1" * (n // 2) + "@",
                           "dots": "a." * (n // 2), "key at the end": "x" * n + "tok" + "en", "camel": "aKey" * (n // 4), "spaces": " " * n, "digit space": "1 " * (n // 2),
                           "unclosed quote": 'pass' + 'word="' + "a" * n, "braces": "tok" + "en={" * (n // 8)}.items():
            t0 = time.time(); out = run(blob + "\nlast\n"); dt = time.time() - t0
            self.assertLess(dt, 20, f"{name}: {dt:.1f}s")
            self.assertTrue(out.endswith("last\n"), name)
        # (2) more shapes
        more = {"otpCode=" "481516": "481516", "pinCode: " "4821": "4821", "authCode=" "zz11aa": "zz11aa", "keyValue=" "hello22": "hello22",
                'raw json \\"pass' 'word\\":\\"two words\\" done': "two words", 'pass' 'word="never closed here': "never closed", "tok" 'en={"a":{"b":"nested22"},"c":1} after': "nested22",
                "pass" "word=ab;cd,ef gh": "cd", "pass" "word=ab;cd,ef gh x": "gh", "secret" ": [1,2,3]": "1,2,3"}
        for text, secret in more.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text!r} -> {out!r}")
        # (3) reading is not hurt: a number 13..19 before a date, durations on a verification line, 0.0.0.0, an image reference with a 40-hex tag
        sha = "4a3b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d"
        for line in ("call 17 2026-11-18 ok", "verification took 18400 ms and then 1500 retries", "listen 0.0.0.0:8080 and 127.0.0.1", f"image acr.azurecr.io/aron/api:{sha} ready",
                     "image acr.azurecr.io/aron/api@sha256:" + "ab12" * 16 + " pulled"):
            self.assertEqual(line + "\n", run(line + "\n"), line)
        self.assertNotIn("481516", run("verification code 481516 sent\n"))
        self.assertIn("[ip]", run("client 203.0.113.9\n"))
        # (5) the UUID tag: stable within a run (same salt), different across runs (random salt), different for another id
        u1, u2 = "123e4567-e89b-12d3-a456-426614174000", "123e4567-e89b-12d3-a456-426614174999"
        def tag(text, extra=None): return _re.findall(r"\[uuid:([0-9a-f]{8})\]", run(text, extra))
        t = tag(f"a {u1}\nb {u1}\nc {u2}\n", {"REDACT_SALT": "salt-one"})
        self.assertEqual(t[0], t[1]); self.assertNotEqual(t[0], t[2])
        self.assertEqual(t, tag(f"a {u1}\nb {u1}\nc {u2}\n", {"REDACT_SALT": "salt-one"}), "same salt, same tags")
        self.assertNotEqual(t[0], tag(f"a {u1}\n", {"REDACT_SALT": "salt-two"})[0], "another salt, another tag")
        self.assertNotEqual(tag(f"a {u1}\n")[0], tag(f"a {u1}\n")[0], "no salt given: every run draws its own")
        # (6) CRLF, an empty line, and the fail-closed notice (a line the scrubber cannot process is replaced, never printed raw; later lines still come)
        self.assertEqual("one\n\ntwo [phone]\n", run("one\r\n\r\ntwo 01712345678\r\n"))
        self.assertEqual("\n\n", run("\n\n"))
        self.assertEqual("", run(""))
        self.assertEqual("no newline at the end", run("no newline at the end"))
        out = run("before\nBOOM-MARKER pretend-secret\nafter 01712345678\n", {"REDACT_SELFTEST_DIE": "BOOM-MARKER"})
        self.assertEqual("before\n[line withheld: redaction filter error]\nafter [phone]\n", out)
        self.assertNotIn("pretend-secret", out)

    def test_diagnose_redaction_wide_gaps_and_bounds(self):
        # Third re-check of ops-diagnose: the bounded patterns must still catch wide gaps, long names, long local parts, wide separators and far-away OTP keywords.
        import subprocess, time
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        def run(text):
            return subprocess.run(["bash", script, "--redact"], input=text.encode(), capture_output=True, env={"PATH": "/usr/bin:/bin"}, check=True).stdout.decode("utf-8")
        # (1) up to 40 spaces or tabs around = and :
        gaps = {"api" "_key" + "\t" * 4 + "= valueone": "valueone", "api" "_key" + "\t" * 4 + ":\t\t" + "valueone": "valueone", "name" + " " * 5 + ":" + " " * 5 + "Rahimuddin": "Rahimuddin",
                "pass" "word" + " " * 30 + "=" + " " * 30 + "valueone": "valueone", "to" "ken" + " " * 40 + ":" + " " * 40 + "valueone": "valueone", 'sec' 'ret' + " " * 12 + "=" + " " * 12 + '"two words"': "two words",
                "otpCode" + " " * 20 + "=" + " " * 20 + "481516": "481516", "user_" "name" + "\t" * 6 + "=" + "\t" * 6 + "rahim": "rahim"}
        for text, secret in gaps.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text!r} -> {out!r}")
        # (2) a key name of up to 128 characters before or after the stem, up to 8 segments, a 128-character e-mail local part, phone separators of up to 6 characters
        long_keys = {"x" * 100 + "tok" "en=valueone": "valueone", "pass" "word" + "y" * 100 + "=valueone": "valueone", "a_b_c_d_e_f_g_pass" "word=valueone": "valueone",
                     "a_b_c_d_e_f_g_key=valueone": "valueone", "aa" * 60 + "_pin=valueone": "valueone", "key_a_b_c_d_e_f_g=valueone": "valueone",
                     "a" * 120 + "Key=valueone": "valueone", "pinCode" + "z" * 100 + "=valueone": "valueone"}
        for text, secret in long_keys.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text[:40]!r}... -> {out[:60]!r}")
        mail = "a" * 120 + "@example.org"
        self.assertEqual("mail [email] sent\n", run(f"mail {mail} sent\n"))
        for phone in ("017 ---- 1234 ---- 5678", "017  /  1234  /  5678", "+88 ( 017 ) 1234 - 5678", "0 1 7  -  1 2 3 4  -  5 6 7 8"):
            out = run(f"call {phone} done\n")
            self.assertEqual("call [phone] done\n", out, f"{phone!r} -> {out!r}")
        # (3) OTP digits up to 60 characters from the keyword; a duration or a count with a unit is never touched
        self.assertNotIn("481516", run("otp sent to the handset, please enter the code 481516 now\n"))
        self.assertNotIn("481516", run("your code " + "x" * 50 + " 481516 otp\n"))
        self.assertNotIn("481516", run("481516 " + "x" * 50 + " verification\n"))
        keep = "verification " + "x" * 30 + " took 18400 ms, 1500 retries and 20000 bytes"
        self.assertEqual(keep + "\n", run(keep + "\n"))
        # (4) a 40- or 64-hex is kept only after the WHOLE words image/digest/commit/build, or in an image reference on a fixed registry host (ACR, ghcr.io, docker.io, mcr.microsoft.com)
        h40, h64 = "4a3b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d", "ab12" * 16
        for line in (f"image acr1234.azurecr.io/aron/api:{h40} ready", f"pulled acr1234.azurecr.io:5000/aron/api@sha256:{h64}", f"ghcr.io/aron/api:{h40}", f"docker.io/a/b@sha256:{h64}",
                     f"mcr.microsoft.com/a/b:{h40}", f"digest {h64} ok", f"digest sha256:{h64}", f"commit {h40}", f"build {h40}", f"image {h40}"):
            self.assertEqual(line + "\n", run(line + "\n"), line)
        for line in (f"path a/b:{h40}", f"x/y/z:{h40}", f"value {h40}", f"cache a/b@{h64}", f"localhost/aron/api:{h40}", f"acr.example.io/aron/api:{h40}", f"evil.example.io/a/b:{h40}",
                     f"sha256:{h64}", f"x-signature: sha256={h64}", f"signature sha256={h64}", f"sha1 {h40}", f"revision {h40}", f"gitsha {h40}", f"builder {h40}", f"imagex {h40}"):
            out = run(line + "\n")
            self.assertNotIn(h40, out, line); self.assertNotIn(h64, out, line)
        # still linear with the wider bounds
        n = 100000
        for name, blob in {"letters": "a" * n, "segments": "a_" * (n // 2), "dots": "a." * (n // 2), "email": "a" * n + "@", "tabs after key": "api" "_key" + "\t" * n, "otp far": "otp " + "x" * n}.items():
            t0 = time.time(); out = run(blob + "\nlast\n"); dt = time.time() - t0
            self.assertLess(dt, 25, f"{name}: {dt:.1f}s")
            self.assertTrue(out.endswith("last\n"), name)

    def test_diagnose_round5_forms_and_strict_mode(self):
        # Round 5 of the review: OTP joined to a key name, Authorization with any scheme, command-line / tab / XML / URL-encoded / YAML forms, more stems, repeated-stem speed,
        # and the STRICT line check of message mode.
        import subprocess, time
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        def run(text, strict=False):
            env = {"PATH": "/usr/bin:/bin"}
            if strict: env["REDACT_STRICT"] = "1"
            return subprocess.run(["bash", script, "--redact"], input=text.encode(), capture_output=True, env=env, check=True).stdout.decode("utf-8")
        forms = {"sms_code=" "481516": "481516", "verificationCode=" "481516": "481516", "verifyCode: " "481516": "481516", "SmsCode: " "481516": "481516",
                 '{"verification_code":"' "481516" '"}': "481516", "code=" "481516": "481516", "login_code=" "481516": "481516", "confirmationCode=" "481516": "481516",
                 "Authorization: Token " "abcDEF123xyz": "abcDEF123xyz", "Authorization: ApiKey " "abcDEF123xyz": "abcDEF123xyz", "Authorization: Digest username=x, nonce=abc": "nonce=abc",
                 "authorization: SharedAccessSignature sr=x&sig=y": "sig=y", '"authorization":"Token two words"': "two words",
                 "curl --pass" "word hunter22": "hunter22", "run -p " "hunter22": "hunter22", "tool --token " "abcdef": "abcdef", "pass" "word" + "\t" + "hunter22": "hunter22",
                 "<pass" "word>hunter22</pass" "word>": "hunter22", '<apiToken what="x">hunter22</apiToken>': "hunter22",
                 "x?api_key" "%3D" "hunter22&y=1": "hunter22", "{%22pass" "word%22%3A%22hunter22%22}": "hunter22", "pass" "word" "%3D" "hunter22": "hunter22",
                 "hmac=" "abcd1234": "abcd1234", "signature=" "abcd1234": "abcd1234", "nonce=" "abcd1234": "abcd1234", "salt=" "abcd1234": "abcd1234"}
        for text, secret in forms.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text!r} -> {out!r}")
        # a YAML block value on the next line(s) after a secret key that ends its line; the line after the block is untouched
        yaml = "db:\n  pass" "word:\n    hunter22 more\n    lines\nnext: ok\n"
        out = run(yaml)
        self.assertNotIn("hunter22", out); self.assertNotIn("lines", out); self.assertIn("next: ok", out)
        self.assertEqual("[redacted-line]", run("secret: |\n  hunter22\n").splitlines()[1])
        # ordinary codes stay readable
        for keep in ("error code=17 status_code=500", "exit code: 1", "SQLState 57014 elapsed 1500 ms"):
            self.assertEqual(keep + "\n", run(keep + "\n"), keep)
        # STRICT mode (message mode): a key-like word followed by a 6+ character value with letters and digits replaces the whole line; timestamps, durations, versions stay
        for bad in ("session opened for user a1a1a1a1", "tok" "en issued x1x1x1x1", "handset=b1b1b1b1 pairing done", "client c1c1c1c1c1 accepted"):
            self.assertEqual("[redacted-line]\n", run(bad + "\n", strict=True), bad)
            self.assertNotEqual("[redacted-line]\n", run(bad + "\n"), "only message mode replaces whole lines: " + bad)
        for ok in ("2026-11-18T10:26:02Z ERROR aron.sync waiting-item sweep failed", "took 18400ms at 2026-11-18T10:26:02Z", "build 1.20.3.4 started", "pre-flight: nothing to do (checks: V0191-cluster-names=clean)",
                   "waiting-item sweep enabled (interval 60 s, batch 50)", "[uuid:ab12cd34] start", "unhandled error"):
            self.assertEqual(ok + "\n", run(ok + "\n", strict=True), ok)
        # repeated stems stay fast (the key patterns start at the stem, with no variable-length prefix)
        n = 100000
        for name, blob in {"password": "pass" "word" * (n // 8), "token": "tok" "en" * (n // 5), "secret": "secret" * (n // 6), "key=": "key=" * (n // 4), "camel": "aKey" * (n // 4),
                           "yaml": "pass" "word:\n" * (n // 10), "strict mix": "key a1b2c3 " * (n // 11)}.items():
            t0 = time.time(); out = run(blob + "\nlast\n", strict=(name == "strict mix")); dt = time.time() - t0
            self.assertLess(dt, 25, f"{name}: {dt:.1f}s")
            self.assertTrue(out.endswith("last\n"), name)

    def test_diagnose_flyway_labels_are_lossless_fixed_words_and_digits(self):
        # Round 6 (lead ruling B): the migration proof must survive the default mode. The KQL `what` case is evaluated here in Python on the VERBATIM Flyway and app lines
        # (quoted in docs/status/usage.md and the train 121 console); each label is fixed words plus extracted digits only, never the description or the schema name.
        import json, re as _re
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        block = sh[sh.index("| extend what = case("):sh.index("         '-')\n")]
        branches = []
        for line in block.splitlines()[1:]:
            line = line.strip()
            m = _re.match(r"^msg (?:startswith '([^']*)'|matches regex @'([^']*)'), (.*),$", line)
            self.assertTrue(m, f"unparsed branch: {line[:100]}")
            branches.append((m.group(1), m.group(2), m.group(3)))
        def label(msg):
            for starts, rx, val in branches:
                if (starts is not None and msg.startswith(starts)) or (rx is not None and _re.search(rx, msg)):
                    if val.startswith("'") and "strcat" not in val:
                        return val.strip("'")
                    out = ""
                    for t in _re.finditer(r"coalesce\(extract\(@'([^']*)', 1, msg\), '([^']*)'\)|tostring\(extract_all\(@'([^']*)', msg\)\)|'([^']*)'", val[len("strcat("):-1]):
                        if t.group(1) is not None:
                            mm = _re.search(t.group(1), msg); out += mm.group(1) if mm else t.group(2)
                        elif t.group(3) is not None:
                            out += json.dumps(_re.findall(t.group(3), msg), separators=(",", ":"))
                        else:
                            out += t.group(4)
                    return out
            return "-"
        cases = {
            'Current version of schema "public": 0204': "flyway current version 0204",
            'Migrating schema "public" to version "0205 - geo fix signals"': "flyway migrating to 0205",
            'Migrating schema "public" to version "0208 - device lab exemption api delete"': "flyway migrating to 0208",
            'Successfully applied 4 migrations to schema "public", now at version v0208 (execution time 00:01.234s)': "flyway applied 4 now at 0208",
            'Schema "public" is up to date. No migration necessary.': "flyway up to date",
            'Successfully validated 186 migrations (execution time 00:00.321s)': "flyway validated 186",
            'Creating Schema History table "public"."flyway_schema_history" ...': "flyway created schema history",
            'migrate: 4 migration(s) applied': "migrate: 4 applied",
            'pre-flight: nothing to do (checks: V0191-cluster-names=clean, V0199-titanium-tier=not pending)': 'pre-flight nothing to do ["V0191-cluster-names=clean","V0199-titanium-tier=not pending"]',
            'waiting-item sweep enabled (interval 60 s, batch 200)': "sweep enabled, interval 60 s, batch 200",
            'waiting-item sweep disabled by ARON_WAITING_SWEEP=off; it re-reads the switch at every pass': "sweep disabled by ARON_WAITING_SWEEP=off",
            "user rahim logged in from 01712345678": "-",
        }
        for msg, want in cases.items():
            self.assertEqual(want, label(msg), msg)
        for leaked in ("geo fix", "public", "device lab", "rahim", "execution time"):
            self.assertFalse(any(leaked in label(m) for m in cases), leaked)
        # Round 7: the failure label, the script and SQLSTATE read from the message PLUS the throwable text, \b around ms, case-sensitive SQLSTATE, identifier shape checks.
        ms_rx = _re.search(r"ms = coalesce\(extract\(@'([^']*)', 1, msg\)", sh).group(1)
        sql_rx = _re.search(r"sqlstate = coalesce\(extract\(@'([^']*)', 1, mst\)", sh).group(1)
        script_rx = _re.search(r"script = coalesce\(extract\(@'([^']*)', 1, mst\)", sh).group(1)
        fail = _re.search(r"iff\(mst matches regex @'([^']*)', strcat\('flyway FAILED at ', coalesce\(extract\(@'([^']*)', 1, mst\)", sh)
        shape = _re.search(r"lg matches regex @'([^']*)'", sh).group(1)
        lvl_shape = _re.search(r"lvl matches regex @'([^']*)'", sh).group(1)
        def ex(rx, t):
            m = _re.search(rx, t); return m.group(1) if m else ""
        self.assertEqual("", ex(ms_rx, "482913 msg")); self.assertEqual("18400", ex(ms_rx, "took 18400 ms")); self.assertEqual("5", ex(ms_rx, "waited 5ms."))
        self.assertEqual("23505", ex(sql_rx, "sqlstate=23505")); self.assertEqual("42P01", ex(sql_rx, "----- SQL State  : 42P01")); self.assertEqual("57014", ex(sql_rx, "SQLState 57014"))
        self.assertEqual("", ex(sql_rx, "sql state: 23505 and sqlstate=ab123"), "case-sensitive: lower-case words and a lower-case value do not match")
        msg1 = "migrate failed"; st1 = "org.flywaydb.core.api.FlywayException: Migration V0209__attendance_closed_by_comment.sql failed ----- SQL State  : 42P01"
        mst1 = msg1 + " " + st1
        self.assertTrue(_re.search(fail.group(1), mst1)); self.assertEqual("0209", _re.search(fail.group(2), mst1).group(1))
        self.assertEqual("V0209__attendance_closed_by_comment", ex(script_rx, mst1)); self.assertEqual("42P01", ex(sql_rx, mst1))
        self.assertTrue(_re.search(fail.group(1), "Migration V0205__geo_fix_signals.sql failed"))
        self.assertFalse(_re.search(fail.group(1), "Migration V0205__geo_fix_signals.sql applied"))
        for ok in ("aron.sync", "com.aktcl.aron.backend.sync.IngestService", "com.x.Y$Inner", "org.postgresql.util.PSQLException"):
            self.assertTrue(_re.match(shape, ok), ok)
        for bad in ("Rahim Uddin", "user 01712345678", "x" * 170, "a b", "name=abu"):
            self.assertFalse(_re.match(shape, bad), bad)
        self.assertTrue(_re.match(lvl_shape, "ERROR")); self.assertTrue(_re.match(lvl_shape, "(plain)")); self.assertFalse(_re.match(lvl_shape, "Rahim"))
        # Pre-flight ACTION lines (review of 531cf508): MigrationPreflight.report writes "preflight <id>: ..." and "preflight <id> (dev): ..." (no hyphen); only the nothing-to-do line has one. The strings are READ FROM
        # THE KOTLIN SOURCE so they cannot drift; every report string must get a label that starts with "pre-flight", and the failure text of PreflightFailed ("pre-flight <id> failed ...") is labelled FAILED.
        kt = (ROOT / "backend" / "platform" / "src" / "main" / "kotlin" / "com" / "aktcl" / "aron" / "backend" / "platform" / "MigrationPreflight.kt").read_text(encoding="utf-8")
        reports = _re.findall(r'report\("([^"]*)"\)', kt)
        self.assertGreaterEqual(len(reports), 4, reports)
        def fill(t):
            t = t.replace("${check.id}", "V0191-cluster-names")
            return _re.sub(r"\$\{[^}]*\}|\$[A-Za-z_]+", "x 3", t)
        for tpl in reports:
            msg = fill(tpl)
            lab = label(msg)
            self.assertTrue(lab.startswith("pre-flight line V0191-cluster-names"), f"{msg!r} -> {lab!r}")
            self.assertNotIn("x 3", lab)
        self.assertEqual("pre-flight line V0191-cluster-names", label("preflight V0191-cluster-names (dev): 2 clusters; repairing the test data"))
        self.assertTrue(label("pre-flight: nothing to do (checks: V0191-cluster-names=clean)").startswith("pre-flight nothing to do"))
        thrown = _re.findall(r'PreflightFailed\("(pre-flight \$\{check\.id\}[^"]*)"', kt)
        self.assertGreaterEqual(len(thrown), 2)
        pf_fail = _re.search(r"iff\(mst matches regex @'(pre-flight V[^']*)', strcat\('pre-flight FAILED ', coalesce\(extract\(@'([^']*)', 1, mst\)", sh)
        self.assertTrue(pf_fail)
        for tpl in thrown:
            t = fill(tpl) + " rest"
            self.assertTrue(_re.search(pf_fail.group(1), "migrate failed " + t), t)
            self.assertEqual("V0191-cluster-names", _re.search(pf_fail.group(2), "migrate failed " + t).group(1))
        # An INFO line with a label is never dropped by the row filter (what != '-' is one of the three conditions).
        self.assertIn("what != '-'", sh[sh.index("console_section() {"):sh.index("if [ -n \"${ws:-}\" ]; then\n  section \"Log Analytics: console log of job executions")])
        self.assertIn("where what != '-' or lvl in", sh)

    def test_diagnose_round6_message_mode_and_lows(self):
        import subprocess
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        def run(text):
            return subprocess.run(["bash", script, "--redact"], input=text.encode(), capture_output=True, env={"PATH": "/usr/bin:/bin"}, check=True).stdout.decode("utf-8")
        # the two cheap rules: URL user-info for any scheme, bare `code` + 4..8 digits, and the Bangla words for OTP / code / PIN
        for text, secret in {"redis://:" "s3cretpw@cache.example.net:6379/0": "s3cretpw", "https://bob:" "hunter22@host/x": "hunter22", "amqp://u:p%40ss@h": "p%40ss", "mongodb+srv://u:" "pw1x@c.example.net/d": "pw1x",
                             "your code is 481516 ok": "481516", "code 481516": "481516", "code: 481516": "481516",
                             "\u0986\u09aa\u09a8\u09be\u09b0 \u0993\u099f\u09bf\u09aa\u09bf \u0995\u09cb\u09a1 \u09ea\u09ee\u09e7\u09eb\u09e7\u09ec": "481516",
                             "\u0995\u09cb\u09a1: 481516": "481516", "\u09aa\u09bf\u09a8 4821 \u09ac\u09cd\u09af\u09ac\u09b9\u09be\u09b0": "4821"}.items():
            out = run(text + "\n")
            self.assertNotIn(secret, out, f"{text!r} -> {out!r}")
        for keep in ("error code 17 and exit code: 1 elapsed 1500 ms", "status code 500"):
            self.assertEqual(keep + "\n", run(keep + "\n"), keep)
        # a TAB is a column separator on a TSV row: a logger column ending in a key stem must not eat the next column; a config-style line with one tab still redacts
        self.assertEqual("T0\tapi_logger_key\t481516\tnext\tcol\n", run("T0\tapi_logger_key\t481516\tnext\tcol\n"))
        self.assertEqual("api" "_key\t\t\t\t= [redacted]\n", run("api" "_key\t\t\t\t= valueone\n"))
        self.assertIn("[redacted]", run("pass" "word\thunter22\n"))
        self.assertNotIn("hunter22", run("pass" "word\thunter22\n"))
        # structured exception class first, the exit code as a digit column, the PostgreSQL head, the diagnostic settings without resource ids
        self.assertIn("coalesce(tostring(j.throwable.className), tostring(j.exception.className)", sh)
        self.assertIn("exitcode = coalesce(extract(@'(?i)exit ?code:? ?(-?[0-9]{1,3})', 1, txt), '')", sh)
        self.assertIn("'[text]'", sh); self.assertIn("head = iff(isempty(sev), ''", sh)
        self.assertIn('--query "(value || @)[].logs[].[category || categoryGroup, enabled]" -o tsv', sh)
        self.assertNotIn("diagnostic-settings list --resource \"$sid\" -o json", sh)
        # the no-op assertion of the stub test is gone
        t = (ROOT / "infra" / "tests" / "check_infra.py").read_text(encoding="utf-8")
        self.assertNotIn("queries.split(" + chr(34) + "replace_regex(tostring", t, "the no-op assertion is gone")

    def test_diagnose_downloaded_postgres_log_prints_no_free_text(self):
        # Round 7: the DOWNLOADED server-log path (live because logfiles.download_enable is on) gets the same head logic as the KQL head: only LOG/ERROR/FATAL/PANIC records, a fixed phrase,
        # the letters before the first colon, else [text], and only the duration figure of a slow statement. A made-up file goes through a stub az (the path had no test at all).
        import subprocess, tempfile, os, stat
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        pglog = "\n".join([
            "2026-11-18 09:30:01.123 UTC-690b-ERROR:  could not deliver to outlet Abu Zafar Store at House 12 Road 5 Gulshan",
            "2026-11-18 09:30:02.000 UTC-690b-DETAIL:  Key (name)=(Abu Zafar) already exists.",
            "2026-11-18 09:31:00.000 UTC-690b-LOG:  checkpoint complete: wrote 10 buffers (0.1%); name Rahim",
            "2026-11-18 09:32:00.000 UTC-690b-FATAL:  terminating connection due to administrator command",
            "2026-11-18 09:33:00.000 UTC-690b-LOG:  duration: 123456.789 ms  statement: SELECT * FROM outlet WHERE name = 'Abu Zafar'",
            "2026-11-18 09:34:00.000 UTC-690b-WARNING:  could not open file for Rahim",
            "2026-11-18 09:35:00.000 UTC-690b-PANIC:  could not write to file: No space left",
            "2026-11-18 09:35:30.000 UTC-690b-ERROR:  Rahim Uddin of Gulshan: could not find outlet",
            "2026-11-18 09:35:40.000 UTC-690b-ERROR:  could not " + " " * 100000 + "x",
            "2026-11-18 08:00:00.000 UTC-690b-ERROR:  could not deliver to outlet Before The Window",
            "2026-11-18 09:36:00.000 UTC-690b-LOG:  database system is ready to accept connections",
            "2026-11-18 09:39:00.000 odd prefix shape: could not parse for Rahim",
            ""])
        with tempfile.TemporaryDirectory() as d:
            az = os.path.join(d, "az"); src = os.path.join(d, "src.log")
            open(src, "w").write(pglog)
            open(az, "w").write(r"""#!/usr/bin/env bash
case "$1 $2 $3 $4" in
  "postgres flexible-server list "*) echo psql-aron-test; exit 0;;
  "postgres flexible-server show "*) echo /subscriptions/s/resourceGroups/r/providers/x; exit 0;;
  "postgres flexible-server server-logs list") if [ "${STUB_PG_FAIL:-}" = list ]; then echo "PLATFORM-TEXT-LIST Rahim" >&2; exit 3; fi; echo pg.log; exit 0;;
  "postgres flexible-server server-logs download") if [ "${STUB_PG_FAIL:-}" = download ]; then echo "PLATFORM-TEXT-DOWNLOAD Rahim" >&2; exit 4; fi; cp "$STUB_PGLOG" ./pg.log; exit 0;;
  "containerapp revision list "*) printf 'ca-aron-dev-worker--rev1\t1\tRunning\n'; exit 0;;
  "containerapp show "*) printf '{"running": "Running"}\n'; exit 0;;
esac
exit 0
""")
            os.chmod(az, os.stat(az).st_mode | stat.S_IEXEC)
            env = {"PATH": d + ":/usr/bin:/bin", "STUB_PGLOG": src, "AZURE_RESOURCE_GROUP": "rg-x"}
            win = ["2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z"]
            import time as _time
            t0 = _time.time()
            r = subprocess.run(["bash", script, *win], capture_output=True, text=True, env=env)
            self.assertLess(_time.time() - t0, 20, "a 100 KB whitespace record stays within the linear-time bound")
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertIn("ca-aron-dev-worker--rev1", r.stdout, "the revision list of the worker app is printed")
            sect = r.stdout[r.stdout.index("== PostgreSQL server log files"):]
            sect = sect[:sect.index("\n== Log Analytics")]
            self.assertEqual(["2026-11-18 09:30:01.123 UTC ERROR [text]", "2026-11-18 09:31:00.000 UTC LOG checkpoint complete", "2026-11-18 09:32:00.000 UTC FATAL terminating connection due to administrator command",
                              "2026-11-18 09:33:00.000 UTC LOG duration 123456.789 ms", "2026-11-18 09:35:00.000 UTC PANIC could not write to file",
                              "2026-11-18 09:35:30.000 UTC ERROR [text]", "2026-11-18 09:35:40.000 UTC ERROR [text]", "2026-11-18 09:36:00.000 UTC LOG database system is ready to accept connections"],
                             [l for l in sect.splitlines() if l.startswith("2026-")], sect)
            self.assertIn("(1 record(s) dropped: unknown log line prefix shape)", sect, "a record of an unknown log_line_prefix shape is counted, not printed")
            self.assertNotIn("odd prefix", sect)
            for leaked in ("Abu", "Zafar", "Gulshan", "Rahim", "SELECT", "outlet", "House", "Before The Window", "WARNING", "DETAIL"):
                self.assertNotIn(leaked, sect, leaked)
            # The platform's error text is never printed on the failure paths: the exit code only.
            for mode, rc in (("list", 3), ("download", 4)):
                r = subprocess.run(["bash", script, *win], capture_output=True, text=True, env={**env, "STUB_PG_FAIL": mode})
                self.assertEqual(1, r.returncode, "a failed section turns the run red: " + r.stderr)
                self.assertNotIn("PLATFORM-TEXT", r.stdout + r.stderr); self.assertNotIn("Rahim", r.stdout)
                self.assertIn(f"exit code {rc}", r.stdout)
                self.assertIn("diagnose: 1 section(s) FAILED", r.stdout); self.assertTrue(r.stdout.rstrip().endswith("diagnose: done (read-only)"))
            # Private message mode: the text is printed behind the redactor, but SQL text after `statement:` or `execute <name>:` is dropped.
            open(src, "a").write("2026-11-18 09:37:00.000 UTC-690b-LOG:  execute S_1: SELECT secret_col FROM t WHERE note = 'could not pay Zed'\n")
            r = subprocess.run(["bash", script, "--include-messages", *win], capture_output=True, text=True, env=env)
            self.assertEqual(0, r.returncode, r.stderr)
            self.assertNotIn("SELECT", r.stdout); self.assertNotIn("secret_col", r.stdout); self.assertNotIn("Zed", r.stdout)
            self.assertIn("statement: [sql]", r.stdout); self.assertIn("execute S_1: [sql]", r.stdout)

    def test_diagnose_postgres_heads_are_an_allow_list_in_both_places(self):
        # Round 8 (lead ruling): no open "letters before the first colon" rule anywhere; the KQL head and pglog_head use the one PG_HEADS list, the KQL extract is anchored to the record's own severity
        # marker at the start, and the count of records of an unknown log_line_prefix shape is printed on both paths.
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        code = "\n".join(l for l in sh.splitlines() if not l.lstrip().startswith("#"))
        self.assertNotIn("[A-Za-z][A-Za-z ]{2,60}", code, "the open letters rule is gone")
        self.assertNotIn("(.*?)", code[code.index("pglog_head() {"):code.index("held_note() {")], "no lazy trailing-whitespace capture")
        self.assertIn("${PG_HEADS}", code); self.assertIn("$ENV{PG_HEADS}", code); self.assertIn("export PG_HEADS", code)
        self.assertIn("extract(@'^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9:.]{8,12} ?UTC[^ ]{0,40}?-(LOG|ERROR|FATAL|PANIC):', 1, msg)", code)
        self.assertIn("summarize dropped = countif(isempty(sev))", code)
        self.assertIn("record(s) dropped: unknown log line prefix shape", code)
        self.assertIn("substr($l, 0, 400)", code, "every record is cut before any matching")
        import re as _re
        heads = _re.search(r"^PG_HEADS='([^']*)'", sh, _re.M).group(1)
        rx = _re.compile("^(?:" + heads + ")")
        for ok in ("checkpoint starting: time", "checkpoint complete: wrote 3 buffers", "database system is ready to accept connections", "terminating connection due to administrator command",
                   "could not receive data from client: Connection reset by peer", "connection authorized: user=x", "disconnection: session time", "deadlock detected", "canceling statement due to statement timeout",
                   "out of memory", "could not extend file", "recovery restart point at 0/1", "duplicate key value violates unique constraint \"x_pkey\""):
            self.assertTrue(rx.match(ok), ok)
        for free in ("Rahim Uddin of Gulshan: could not find outlet", "outlet Abu Zafar not found", "could not deliver to outlet", "role rahim does not exist", "SELECT 1"):
            self.assertFalse(rx.match(free), free)
        self.assertNotIn("'", heads); self.assertNotIn('"', heads); self.assertNotIn("$", heads)

    def test_diagnose_pg_heads_are_literals_only(self):
        # Round 9 (lead ruling): every PG_HEADS alternative is a LITERAL phrase (no character class, no quantifier, no digit pattern; only the alternation bar and non-capturing groups of literals)
        # and the printed head equals the matched literal. Enforced mechanically here, plus the negative cases the lead named.
        import re as _re, subprocess
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        heads = _re.search(r"^PG_HEADS='([^']*)'", sh, _re.M).group(1)
        self.assertEqual(heads.count("(?:"), heads.count(")"), "balanced non-capturing groups")
        stripped = heads.replace("(?:", "").replace(")", "").replace("|", "")
        self.assertRegex(stripped, r"^[A-Za-z ,/\-]+$", "only literal text remains once the group tokens and bars are removed: no class, quantifier, digit or metacharacter")
        for bad in ("[", "]", "{", "}", "*", "+", "\\", "^", "$", ".", "?"):
            self.assertNotIn(bad, stripped)
        def expand(expr):  # alternation with non-capturing groups of literals -> the list of literals
            m = _re.search(r"\(\?:([^()]*)\)", expr)
            if not m: return expr.split("|") if "|" in expr else [expr]
            out = []
            for alt in m.group(1).split("|"):
                out += expand(expr[:m.start()] + alt + expr[m.end():])
            return out
        literals = []
        for top in _re.split(r"\|(?![^(]*\))", heads):
            literals += expand(top)
        self.assertGreater(len(literals), 50); self.assertEqual(len(literals), len(set(literals)), "no duplicate literal")
        pre = "2026-11-18 09:30:00.000 UTC-690b-LOG:  "
        def heads_of(msgs):
            text = "\n".join(pre + m for m in msgs) + "\n"
            sel = "sed -n \"/^PG_HEADS=/p;/^SIGNAL_LABEL=/p;/^export PG_HEADS/p\" " + script
            fn = "sed -n '/^pglog_head() {/,/^}/p' " + script
            out = subprocess.run(["bash", "-c", f'eval "$({sel})"; export PG_HEADS; eval "$({fn})"; pglog_head'], input=text.encode(), capture_output=True, env={"PATH": "/usr/bin:/bin"}, check=True)
            self.assertEqual(b"", out.stderr, out.stderr)
            return [l.split(" UTC LOG ", 1)[1] for l in out.stdout.decode().splitlines()]
        # the printed head equals the matched literal (a literal followed by free words prints the literal only)
        self.assertEqual(literals, heads_of([l + " rahim uddin of gulshan road twelve" for l in literals]))
        self.assertEqual(literals, heads_of([l for l in literals]))
        # negative cases: free words after "due to", digits after "server process", the real signal shape
        out = heads_of(["terminating connection due to rahim uddin of gulshan road twelve", "terminating autovacuum process due to rahim", "could not serialize access due to rahim uddin",
                        "server process 4242 foo", "server process (PID 1234) was terminated by signal 9: Killed", "redo done at 0/1A2B", "redo starts at 0/1A2B", "Rahim Uddin of Gulshan: could not find outlet"])
        self.assertEqual(["terminating connection", "terminating autovacuum process", "could not serialize access", "server process", "server process was terminated by signal", "redo done", "redo starts", "[text]"], out)
        for line in out:
            self.assertNotRegex(line, r"[0-9]|rahim|gulshan", line)
        # invalid UTF-8 bytes: no perl warning on stderr (heads_of asserts an empty stderr), the record still prints
        text = (pre + "checkpoint complete \xff\xfe bad").encode("latin-1") + b"\n"
        r = subprocess.run(["bash", "-c", 'eval "$(sed -n \'/^PG_HEADS=/p;/^SIGNAL_LABEL=/p;/^export PG_HEADS/p\' %s)"; export PG_HEADS; eval "$(sed -n \'/^pglog_head() {/,/^}/p\' %s)"; pglog_head' % (script, script)], input=text, capture_output=True, env={"PATH": "/usr/bin:/bin"})
        self.assertEqual(b"", r.stderr); self.assertIn(b"checkpoint complete", r.stdout)
        # the KQL path has the same list and the fixed signal label, and no digit pattern in the printed value
        self.assertIn("'${SIGNAL_LABEL}'", sh)

    def test_diagnose_failed_sections_are_red_and_print_no_query(self):
        # Live run 44341474466: four console queries failed (BadArgumentError, `kind` is reserved in KQL) and the job was green. A failed query is counted; only the section title, the error code and the parser
        # position are printed (never the query text or the platform's message); "diagnose: N section(s) FAILED" comes before the final line; the exit code is non-zero. Workspace and diagnostic settings lines.
        import subprocess, tempfile, os, stat
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        with tempfile.TemporaryDirectory() as d:
            az = os.path.join(d, "az"); log = os.path.join(d, "q.log")
            open(az, "w").write(r"""#!/usr/bin/env bash
case "$1 $2 $3" in
  "monitor log-analytics workspace") echo ws-id; exit 0;;
  "postgres flexible-server list") echo psql-aron-test; exit 0;;
  "postgres flexible-server show") echo /subscriptions/s/x; exit 0;;
  "monitor diagnostic-settings list") printf 'PostgreSQLLogs\tTrue\nallLogs\tFalse\n'; exit 0;;
esac
if [ "$1 $2" = "monitor log-analytics" ]; then
  q=""; while [ $# -gt 0 ]; do case "$1" in --analytics-query) q="$2";; esac; shift; done
  printf '%s\n---\n' "$q" >> "$STUB_LOG"
  case "$q" in
    *"where app == 'ca-aron-dev-api'"*) echo "(BadArgumentError) Query could not be parsed at 'kind' on line [17,15] SECRET-QUERY-DETAIL" >&2; exit 1;;
    *"where exec startswith 'caj-aron-dev-migrate'"*) echo "(SemanticError) A semantic error occurred" >&2; exit 1;;
  esac
  printf 'T0\tERROR\tcom.x.Y\n'; exit 0
fi
exit 0
""")
            os.chmod(az, os.stat(az).st_mode | stat.S_IEXEC)
            env = {"PATH": d + ":/usr/bin:/bin", "STUB_LOG": log, "AZURE_RESOURCE_GROUP": "rg-x"}
            r = subprocess.run(["bash", script, "2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z"], capture_output=True, text=True, env=env)
            self.assertEqual(1, r.returncode, r.stdout[-300:] + r.stderr)
            out = r.stdout
            self.assertIn("workspace: found", out)
            self.assertIn("PostgreSQLLogs\tTrue", out); self.assertNotIn("None", out)
            self.assertRegex(out, r"\(query failed: Log Analytics: console log of ca-aron-dev-api in the window[^\n]*, BadArgumentError, parser position \[17,15\], exit code 1\)")
            self.assertRegex(out, r"\(query failed: Log Analytics: console log of job executions[^\n]*, SemanticError, exit code 1\)")
            for leaked in ("SECRET-QUERY-DETAIL", "TimeGenerated", "--analytics-query", "extend", "ContainerAppConsoleLogs", "kind"):
                self.assertNotIn(leaked, out + r.stderr, leaked)
            self.assertNotIn("command failed: az", out)
            lines = out.rstrip().splitlines()
            self.assertEqual("diagnose: done (read-only)", lines[-1])
            self.assertRegex(lines[-2], r"^diagnose: [0-9]+ section\(s\) FAILED$")
            self.assertGreaterEqual(int(lines[-2].split()[1]), 3, "the API console, the job console and the pre-flight query failed")

    def _diagnose_queries(self):
        """Every KQL query the script sends (captured through a stub az; default and --include-messages mode)."""
        import subprocess, tempfile, os, stat
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        out = []
        with tempfile.TemporaryDirectory() as d:
            az = os.path.join(d, "az"); log = os.path.join(d, "q.log")
            open(az, "w").write(r"""#!/usr/bin/env bash
case "$1 $2 $3" in "monitor log-analytics workspace") echo ws-id; exit 0;; esac
if [ "$1 $2" = "monitor log-analytics" ]; then
  q=""; while [ $# -gt 0 ]; do case "$1" in --analytics-query) q="$2";; esac; shift; done
  printf '%s\n\x1e\n' "$q" >> "$STUB_LOG"; printf 'x\n'; exit 0
fi
exit 0
""")
            os.chmod(az, os.stat(az).st_mode | stat.S_IEXEC)
            for flag in ([], ["--include-messages"]):
                open(log, "w").close()
                subprocess.run(["bash", script, *flag, "2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z"], capture_output=True, text=True, env={"PATH": d + ":/usr/bin:/bin", "STUB_LOG": log, "AZURE_RESOURCE_GROUP": "rg-x"}, check=True)
                out += [q for q in open(log).read().split("\n\x1e\n") if q.strip()]
        self.assertGreaterEqual(len(out), 18)
        return out

    @staticmethod
    def _kql_lists():
        import re as _re
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        reserved = {w.strip().lower() for line in _re.findall(r"^# KQL_RESERVED: (.*)$", sh, _re.M) for w in line.split(",") if w.strip()}
        funcs = dict(_re.findall(r"^# KQL_FUNCTION (\S+)\s+(https://\S+)", sh, _re.M))
        return reserved, funcs

    @staticmethod
    def _kql_literals():
        import re as _re
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        return dict(_re.findall(r"^# KQL_LITERAL (\S+)\s+(https://\S+)", sh, _re.M))

    @staticmethod
    def _kql_strip(q):
        import re as _re
        return _re.sub(r"@'[^']*'|'[^']*'", "''", q)

    def test_diagnose_list_failures_are_failures_and_disabled_download_is_not(self):
        # Review of a17b9f7f: a failed workspace list or server list is a FAILED section (not "none"); server-logs list failing only because log download is disabled (logfiles.download_enable = off) is not red.
        import subprocess, tempfile, os, stat
        script = str(ROOT / "infra" / "scripts" / "diagnose.sh")
        with tempfile.TemporaryDirectory() as d:
            az = os.path.join(d, "az")
            open(az, "w").write(r"""#!/usr/bin/env bash
case "$1 $2 $3" in
  "monitor log-analytics workspace") if [ "${STUB_FAIL:-}" = ws ]; then echo "platform text" >&2; exit 5; fi; echo ws-id; exit 0;;
  "postgres flexible-server list") if [ "${STUB_FAIL:-}" = server ]; then echo "platform text" >&2; exit 6; fi; echo psql-aron-test; exit 0;;
  "postgres flexible-server server-logs") if [ "$4" = list ]; then echo "platform text" >&2; exit 7; fi; exit 0;;
  "postgres flexible-server parameter") if [ "${STUB_DL:-}" = off ]; then echo Off; else echo on; fi; exit 0;;
esac
exit 0
""")
            os.chmod(az, os.stat(az).st_mode | stat.S_IEXEC)
            base = {"PATH": d + ":/usr/bin:/bin", "AZURE_RESOURCE_GROUP": "rg-x"}
            win = ["2026-11-18T09:00:00Z", "2026-11-18T10:00:00Z"]
            def run(**kw): return subprocess.run(["bash", script, *win], capture_output=True, text=True, env={**base, **kw})
            r = run(STUB_FAIL="ws", STUB_DL="off")
            self.assertEqual(1, r.returncode); self.assertIn("workspace: LIST FAILED (exit code 5)", r.stdout); self.assertNotIn("platform text", r.stdout + r.stderr); self.assertIn("1 section(s) FAILED", r.stdout)
            r = run(STUB_FAIL="server", STUB_DL="off")
            self.assertEqual(1, r.returncode); self.assertIn("PostgreSQL server list FAILED, exit code 6", r.stdout); self.assertNotIn("no psql-aron", r.stdout)
            r = run(STUB_DL="off")   # log download disabled: the list fails with the documented reason, the run stays green
            self.assertEqual(0, r.returncode, r.stdout[-400:]); self.assertIn("logfiles.download_enable = off; not a failure", r.stdout); self.assertNotIn("FAILED", r.stdout)
            r = run(STUB_DL="on")    # the same failure with download enabled is a real failure
            self.assertEqual(1, r.returncode); self.assertIn("server-logs list failed, exit code 7", r.stdout)

    def test_diagnose_kql_uses_no_reserved_word_as_a_column(self):
        # Live run 44341474466: `kind` is a reserved word in KQL and cannot be an extend target ("Query could not be parsed at 'kind'"). The KQL cannot be executed in CI; this is a STATIC scan of every query the
        # script sends, not a parse proof. ONE list (the KQL_RESERVED comment lines in the script): no assignment target, project item or bare identifier may be on it, and an operator word (count, by, in, order,
        # top, take, ...) is only allowed in its operator position: after the contexts of the real operators are removed no such word may remain.
        import re as _re
        reserved, funcs = self._kql_lists()
        self.assertTrue({"kind", "type", "step", "policy", "externaldata", "count", "by", "in", "order", "top", "take", "true", "false", "null", "nulls", "mv", "ingestion_time", "query_parameters",
                         "tabular", "external_data", "getschema", "consume", "fork", "relaxed", "simple", "wildcard", "isfuzzy"} <= reserved)
        self.assertFalse([w for w in reserved if "-" in w], "hyphenated operators can never match the token regex: they are not in the list")
        allowed_ctx = [r"(?<=\s)(?:asc|desc)(?=\s*(?:\||$|\)))", r"\|\s*order\s+by\b", r"\|\s*top\s+[0-9]+\s+by\b", r"\|\s*take\s+[0-9]+\b", r"\|\s*(?:where|extend|project|summarize)\b", r"^\s*union\s+isfuzzy\s*=\s*true\b",
                       r"\bin\s*\(", r"\bbetween\s*\(", r"\bnot\s*\(", r"(?<=\s)(?:and|or)(?=\s)", r"\bmatches\s+regex\b", r"(?<=[\s!])(?:startswith|contains|has)(?=\s)",
                       r"\bcount\s*\(", r"\bcountif\s*\("]
        for q in self._diagnose_queries():
            bare = self._kql_strip(q)
            targets = _re.findall(r"(?:extend|summarize|,)\s*([A-Za-z_][A-Za-z0-9_]*)\s*=(?![=~])", bare)
            targets += [t.strip() for clause in _re.findall(r"project\s+([^|\n]*)", bare) for t in clause.split(",") if t.strip()]
            for t in [_re.split(r"\s*=", t)[0].strip() for t in targets]:
                self.assertNotIn(t.lower(), reserved, f"reserved word used as a column name: {t!r} in\n{q[:400]}")
            rest = bare
            for ctx in allowed_ctx:
                rest = _re.sub(ctx, " ", rest, flags=_re.M)
            for tok in _re.findall(r"(?<![\w.'])([A-Za-z_][A-Za-z0-9_]*)(?![\w(])", rest):
                if tok.lower() in reserved and tok.lower() not in ("isfuzzy",):
                    self.fail(f"reserved or operator word {tok!r} outside its operator position in\n{q[:400]}")

    def test_diagnose_kql_calls_only_listed_functions(self):
        # Review of a17b9f7f: `nullif()` is not a KQL function and every console query would have failed with a semantic error. ALLOW-LIST: any identifier followed by "(" in any query must be a function listed
        # in the script (KQL_FUNCTION lines, each with its Microsoft Learn page) or an operator written with parentheses (in, between, not-as-operator, and, or).
        import re as _re
        reserved, funcs = self._kql_lists()
        self.assertGreaterEqual(len(funcs), 15)
        literals = self._kql_literals()
        self.assertEqual({"datetime"}, set(literals), "datetime('...') is a literal of the datetime type, not a function")
        self.assertNotIn("datetime", funcs)
        for name, url in {**funcs, **literals}.items():
            self.assertRegex(url, r"^https://learn\.microsoft\.com/kusto/query/[a-z0-9\-]+(?:/[a-z0-9\-]+)?$", name)
        operators = {"in", "between", "and", "or", "not"}
        seen = set()
        for q in self._diagnose_queries():
            for fn in _re.findall(r"(?<![\w.])([A-Za-z_][A-Za-z0-9_]*)\s*\(", self._kql_strip(q)):
                seen.add(fn)
                self.assertTrue(fn in funcs or fn in operators or fn in literals, f"{fn}() is not a listed KQL function (allow-list in diagnose.sh) in\n{q[:300]}")
        self.assertTrue({"extract", "coalesce", "iff", "strcat", "tostring", "replace_regex"} <= seen)
        self.assertNotIn("nullif", seen)
        # Mutation check (the review's): a nullif in a query is caught by the same predicate.
        mutant = "x | extend fm = coalesce(nullif(tostring(j.message), ''), '(no message)')"
        bad = [fn for fn in _re.findall(r"(?<![\w.])([A-Za-z_][A-Za-z0-9_]*)\s*\(", self._kql_strip(mutant)) if fn not in funcs and fn not in operators]
        self.assertEqual(["nullif"], bad)
        # Mutation check of the reserved-word scan: `kind` as a column, a bare `count`, a stray `in` as a column.
        for mut, word in (("| extend kind = case(", "kind"), ("| project TimeGenerated, type", "type"), ("| where count != 0", "count"), ("| where order == 1", "order")):
            bare = self._kql_strip("x " + mut)
            rest = bare
            for ctx in (r"\|\s*(?:where|extend|project|summarize)\b", r"\bcount\s*\("):
                rest = _re.sub(ctx, " ", rest)
            self.assertIn(word, [t.lower() for t in _re.findall(r"(?<![\w.'])([A-Za-z_][A-Za-z0-9_]*)(?![\w(])", rest) if t.lower() in reserved], mut)

    def test_deploy_holds_one_lock_for_the_whole_deploy(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        body = d[d.index("# ---"):]
        self.assertLess(body.index('note "deploy lock held"'), body.index("merge-base --is-ancestor"),
                        "the ordering guard runs while the lock is held")
        # The EXIT trap starts the worker again (paused for the migrations, D-OPS-MIGRATE-PAUSE-01) and then releases the lock;
        # both helpers are defined before the trap, so an early die never calls an undefined function and the lock is always released.
        self.assertIn("trap 'rm -f \"$whatif_file\" \"$migrate_log\"; resume_worker; release_lock' EXIT", d)
        self.assertLess(d.index("resume_worker() {"), d.index("trap 'rm -f"), "resume_worker is defined before the EXIT trap")
        self.assertLess(d.index("pause_worker() {"), d.index("trap 'rm -f"), "pause_worker is defined before the EXIT trap")
        self.assertLess(body.index("\n  pause_worker\n"), body.index('execution="$(az containerapp job start'),
                        "the worker is stopped before the migrate job starts")
        self.assertLess(body.index('die "migrations $execution ended'), body.index("\n  resume_worker\n"),
                        "the success path starts the worker again right after the migrate loop")
        self.assertLess(body.index("\n  resume_worker\n"), body.index("ARON_DEPLOY_SERVICES=true"),
                        "the worker is started again before the apps are updated")
        # D-OPS-MIGRATE-PAUSE-02: az 2.91.0 has no `containerapp stop/start`; the pause is a revision of the same image with
        # ARON_WORKER_PAUSED=true, which the worker role honours before opening the database; the resume removes the variable.
        self.assertIn('az containerapp update -g "$RG" -n "$WORKER_APP" --set-env-vars ARON_WORKER_PAUSED=true -o none', d)
        self.assertIn('az containerapp update -g "$RG" -n "$WORKER_APP" --remove-env-vars ARON_WORKER_PAUSED -o none', d)
        self.assertIn("worker_previous_replicas", d, "the pause waits for the previous revision to drain")
        main_kt = (ROOT / "backend" / "app" / "src" / "main" / "kotlin" / "com" / "aktcl" / "aron" / "backend" / "app" / "Main.kt").read_text(encoding="utf-8")
        worker_branch = main_kt[main_kt.index("ServerRole.WORKER ->"):]
        self.assertLess(worker_branch.index("if (settings.workerPaused)"), worker_branch.index("Database.fromSettings(settings)"),
                        "a paused worker opens no database connection")
        settings_kt = (ROOT / "backend" / "platform" / "src" / "main" / "kotlin" / "com" / "aktcl" / "aron" / "backend" / "platform" / "Settings.kt").read_text(encoding="utf-8")
        self.assertIn('src.get("ARON_WORKER_PAUSED")', settings_kt)
        cmds = "\n".join(l for l in d.splitlines() if not l.lstrip().startswith("#"))  # commands only, not comments
        self.assertNotIn("az containerapp stop", cmds)
        self.assertNotIn("az containerapp start", cmds)
        self.assertIn('if got="$(read_lock)" && [ "$(lock_owner "$got")" = "$lock_me" ]; then break; fi', d, "write, settle, re-read")
        self.assertIn('if ! cur="$(read_lock)"; then', d, "a failed read counts as held")
        self.assertIn("|| return 1", d[d.index("read_lock() {"):d.index("lock_owner()")])
        self.assertIn("[[ \"$ts\" =~ ^[0-9]{9,11}$ ]] || { echo 999999; return; }", d, "a malformed value is stale, not fatal")
        self.assertIn("lock_ttl=900", d)
        self.assertIn("trap 'exit 130' INT TERM", d)
        self.assertIn("while sleep 60; do", d, "heartbeat")
        full = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('RUN_MIGRATIONS="${RUN_MIGRATIONS:-true}"', full)
        self.assertNotIn("grep -qs", full, "no source sniffing to decide what to deploy")

    def test_no_ci_run_and_no_push_starts_a_deploy(self):
        # D-OWNER-FINAL-ONLY-01 with D-FINAL-INFRA-15: the only cloud target holds (or will hold) real users, so a deploy is always
        # a person's act. The ci-triggered deploy of the retired test account is gone and must not come back in any workflow.
        c, d = self.text("ci.yml"), self.text("deploy.yml")
        self.assertNotIn("\n  deploy:", c, "the deploy is its own workflow, so a cancelled ci run never stops it")
        triggers = re.findall(r"(?m)^  ([a-z_]+):$", d[d.index("\non:\n"):d.index("\npermissions:")])
        self.assertEqual(triggers, ["workflow_call", "workflow_dispatch"], "deploy.yml is dispatched or called, nothing else")
        for wf in WORKFLOWS.glob("*.yml"):
            body = "\n".join(ln for ln in self.text(wf.name).splitlines() if not ln.lstrip().startswith("#"))
            self.assertNotIn("workflow_run", body.replace("workflow_runs", ""), f"{wf.name}: no workflow may follow another workflow's result")
            if wf.name not in ("promote-prod.yml", "deploy.yml"):
                self.assertNotIn("deploy.yml", body, f"{wf.name} must not call or dispatch the deploy")
        self.assertIn("          ref: ${{ github.sha }}\n", d, "the commit of the ref the guard step admitted")
        self.assertIn("GIT_SHA: ${{ steps.release.outputs.sha }}", d)
        self.assertNotIn("nosemgrep", d, "no suppressed finding is left in the deploy workflow")
        s = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn("Skipped: nothing deployable changed", s)

    def test_ci_skips_superseded_pending_runs_but_never_a_deploy(self):
        # Lead decision 2026-10-07: one ci run per ref (the integration branch is linear; the newer head contains every
        # older commit and compares with the last green head). The deploy is never cancelled mid-flight.
        # 2026-10-24 (repository private, docs/30 s3a): a lane push also cancels its branch's older running run; a push to
        # main or the integration branch and a manual dispatch never cancel.
        c = self.text("ci.yml")
        self.assertIn("group: ci-${{ github.workflow }}-${{ github.ref }}\n  cancel-in-progress: ${{ github.event_name == 'pull_request' || "
                      "(github.event_name == 'push' && github.ref != 'refs/heads/main' && github.ref != 'refs/heads/" + INTEGRATION_BRANCH + "') }}", c,
                      "a running push run on main or the integration branch always finishes; pull requests and lane pushes cancel their older run")
        self.assertIn("status=success&per_page=1", c, "the changes job compares with the last green head")
        d = self.text("deploy.yml")
        self.assertEqual(d.count("cancel-in-progress: false"), 1)
        self.assertNotIn("cancel-in-progress: true", d)
        q = self.text("codeql.yml")
        self.assertNotRegex(q, r"(?m)^  push:", "CodeQL only on pull requests to main and weekly")
        self.assertIn("branches: [main]", q)
        s = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn("deploy lock held", s)
        self.assertIn("merge-base --is-ancestor", s)

    def test_docs_only_pushes_start_no_ci_run(self):
        c = self.text("ci.yml")
        push = c[c.index("  push:"):c.index("  pull_request:")]
        for p in ('"!docs/**"', '"!**/*.md"', '"docs/24-build-spec.md"', '"docs/data-dictionary.md"'):
            self.assertIn(p, push)
        self.assertLess(push.index('"!docs/**"'), push.index('"docs/24-build-spec.md"'), "re-includes come after the excludes")

    def test_repository_gates_run_on_every_push(self):
        c = self.text("ci.yml")
        block = c[c.index("\n  gates:"):c.index("\n  jvm:")]
        self.assertNotIn("\n    if:", block, "the gates job runs on every push and pull request")
        for needle in ("tools/ci/install-tool.sh", "tools/ci/test_gates.py", "gitleaks git --no-banner --redact --exit-code 1",
                       "--gitleaks-ignore-path tools/ci/gitleaksignore", "--config tools/ci/gitleaks.toml", "tools/ci/migrations-check.sh",
                       'migrations-check.sh "${b}" squawk', 'tools/ci/migrations-base.sh', 'git merge-base "${BEFORE}" "${GITHUB_SHA}"',
                       "tools/ci/contract-breaking.sh", "fetch-depth: 0"):
            self.assertIn(needle, block)
        tools = (ROOT / "tools" / "ci" / "install-tool.sh").read_text(encoding="utf-8")
        self.assertEqual(len(re.findall(r'sha="[0-9a-f]{64}"', tools)), 6, "every gate binary is checksum-pinned")
        self.assertIn("sha256sum -c", tools)

    def test_release_apk_and_size_gate(self):
        c = self.text("ci.yml")
        block = c[c.index("\n  android-release:"):c.index("\n  web:")]
        for app in ("sr", "amo", "tso"):
            self.assertIn(f":android:app-{app}:assembleRelease", block)
        self.assertIn("--ks-pass env:KSP", block, "signing passwords by environment only")
        self.assertIn("if: github.event_name == 'push' && github.ref == 'refs/heads/claude/wonderful-thompson-k6ejnf'", block)
        # AUD-DG-03: every CI APK upgrades over the previous run's. D-OWNER-FINAL-ONLY-01: it talks to the final API origin when
        # the repository variable is set and to a name that never resolves otherwise; the dev Front Door host is gone.
        self.assertIn("  ARON_API_BASE_URL: ${{ vars.ARON_PROD_API_BASE_URL || 'https://api.aron-dev.invalid' }}\n", c)
        for app in ("sr", "amo", "tso"):
            gradle = (ROOT / "android" / f"app-{app}" / "build.gradle.kts").read_text(encoding="utf-8")
            self.assertIn('?: "https://api.aron-dev.invalid")', gradle, "the CI fallback is the Gradle default: an https origin the release build accepts")
        for flag in ('-Paron.apiBaseUrl="${ARON_API_BASE_URL}"', '-Paron.versionCode="${ARON_VERSION_CODE}"'):
            self.assertIn(flag, block)
            self.assertIn(flag, c[c.index("\n  android:"):c.index("\n  android-release:")])
        self.assertIn("ARON_VERSION_CODE: ${{ github.run_number }}", c)
        # N-064: the version name fits the contract pattern for every run number (set before any build step).
        name_step = 'echo "ARON_VERSION_NAME=0.$((GITHUB_RUN_NUMBER / 1000 + 1)).$((GITHUB_RUN_NUMBER % 1000))" >> "${GITHUB_ENV}"'
        for job in (block, c[c.index("\n  android:"):c.index("\n  android-release:")]):
            self.assertLess(job.index(name_step), job.index("-Paron.versionName="))
        self.assertNotIn("ARON_VERSION_NAME: ", c, "no workflow-level value that the step could fail to override")
        self.assertIn('release-manifest.py signed "${ARON_VERSION_NAME}" "${ARON_VERSION_CODE}" "${GITHUB_SHA}"', block)
        self.assertIn("python3 tools/ci/apk-size-gate.py", block)
        # PARITY-SPEC s2.6: the dev pack pictures ride only in the dev-origin release APKs, never in a production build.
        self.assertIn("-Paron.devPackshots=true", block)
        for wf in (ROOT / ".github" / "workflows").glob("*.yml"):
            if wf.name != "ci.yml":
                self.assertNotIn("devPackshots", wf.read_text(encoding="utf-8"), f"{wf.name} must not bundle the dev pack pictures")
        gate = (ROOT / "tools" / "ci" / "apk-size-gate.py").read_text(encoding="utf-8")
        self.assertIn("ABS_DOWNLOAD_MB, ABS_INSTALLED_MB = 30, 70", gate)
        self.assertIn("WARN_PCT, FAIL_PCT = 5, 15", gate)
        base = json.loads((ROOT / "tools" / "ci" / "apk-size-baseline.json").read_text(encoding="utf-8"))
        self.assertIn("arm64-v8a", base["sr-release"])

    def test_images_get_an_sbom(self):
        c = self.text("ci.yml")
        block = c[c.index("\n  images:"):c.index("\n  infra:")]
        self.assertIn('syft="$(tools/ci/install-tool.sh syft', block, "syft comes checksum-pinned, not from an install script")
        self.assertIn("for img in aron-backend aron-web; do", block)
        self.assertIn('-o "spdx-json=sbom-${img}.spdx.json"', block)
        self.assertNotIn("sbom-action", block)

    def test_contract_slices_and_web_types_cannot_go_stale(self):
        c = self.text("ci.yml")
        self.assertIn("python3 tools/slice-contract.py --check", c[c.index("\n  gates:"):c.index("\n  jvm:")])
        self.assertNotIn("\n  contract:", c, "contract lint is folded into the gates job (CI audit s5 item 8)")
        gov = (ROOT / "tools" / "github-governance.ps1").read_text(encoding="utf-8")
        for name in re.findall(r"(?m)^    name: (.+)$", c):
            name = name.strip()
            if "${{ matrix." in name:
                # A matrix job is never required directly (skipped, it reports under the unexpanded name only); its
                # aggregator job is: JvmSplit pins the one for jvm-analytics. D-LEAD-CI-ANALYTICS-SHARD-01.
                self.assertIn(name, ("Backend analytics tests (${{ matrix.shard }})", "Web e2e (shard ${{ matrix.shard }} of 5)"), "the only matrix jobs")
                continue
            if name == "Web (lint, types, tests, build)":
                # The web build job feeds the e2e shards; the required check is its aggregator "Web (lint, types, tests,
                # build, e2e)" (web-check, which fails when this job or a shard fails). D-CI-E2E-01.
                continue
            self.assertIn(f"'{name}'", gov, "every ci job is a required check on main")
        self.assertNotIn("'Contract lint'", gov, "no required check without a job")
        self.assertIn("tools/ci/last-green-int.sh", c, "every ci run shows the last green INT run and its age")
        self.assertIn("bash scripts/ci.sh generate", c, "web/src/contract/openapi.d.ts regenerate-and-diff")

    def test_web_e2e_is_sharded_and_the_required_check_is_the_aggregator(self):
        # D-CI-E2E-01: the e2e outgrew the 30-minute job limit; shards run in parallel, the limit is not widened.
        c = self.text("ci.yml")
        web = c[c.index("\n  web:"):c.index("\n  images:")]
        self.assertIn("shard: [1, 2, 3, 4, 5]", web)
        self.assertIn("PW_SHARD: ${{ matrix.shard }}/5", web)
        self.assertIn("fail-fast: false", web)
        self.assertNotIn("timeout-minutes: 3", web.replace("timeout-minutes: 30", ""), "no limit widened")
        self.assertNotRegex(web, r"timeout-minutes: (3[1-9]|[4-9]\d|\d{3})")
        self.assertIn("needs: [changes, web, web-e2e]", web)
        self.assertIn("name: Web (lint, types, tests, build, e2e)", web)
        self.assertIn("if: always()", web)
        self.assertIn("count-e2e", web, "the shards must add up to the full list")

    def test_data_dictionary_stays_a_required_check(self):
        c = self.text("ci.yml")
        jvm = c[c.index("\n  jvm:"):c.index("\n  android:")]
        self.assertIn(":db:build", jvm, "DataDictionaryTest runs inside :db:build")
        self.assertIn("tools/data-dictionary/render.sh", jvm)
        self.assertIn("name: data-dictionary-${{ github.sha }}", jvm)
        self.assertIn("docs/data-dictionary\\.md", c, "a dictionary-only change re-runs the JVM job")

    def test_codeql_covers_kotlin_and_typescript(self):
        q = self.text("codeql.yml")
        self.assertIn("language: java-kotlin", q)
        self.assertIn("language: javascript-typescript", q)
        self.assertIn("security-events: write", q)
        self.assertIn("--no-build-cache", q, "CodeQL must see a real Kotlin compile")
        for app in ("app-sr", "app-amo", "app-tso"):
            self.assertIn(f":android:{app}:compileDebugKotlin", q)

    def test_codeql_is_skipped_on_the_private_repository(self):
        # 2026-10-24 (docs/30 s3a): CodeQL needs GitHub Advanced Security on a private repository. The visibility comes
        # from the API because a scheduled run has no event payload; the schedule stays so it resumes once public.
        q = self.text("codeql.yml")
        self.assertIn('    - cron: "17 21 * * *"', q, "the nightly schedule is kept")
        jobs = q[q.index("\njobs:"):]
        self.assertEqual(re.findall(r"(?m)^  ([a-z][a-z0-9_-]*):$", jobs), ["visibility", "analyze"])
        vis = jobs[jobs.index("\n  visibility:"):jobs.index("\n  analyze:")]
        self.assertNotIn("\n    if:", vis, "the visibility check runs on every event")
        self.assertIn("gh api \"repos/${GITHUB_REPOSITORY}\" --jq '.private'", vis)
        self.assertIn("true|false) ;;", vis, "an unreadable visibility fails the run instead of skipping silently")
        self.assertIn("private: ${{ steps.repo.outputs.private }}", vis)
        analyze = jobs[jobs.index("\n  analyze:"):]
        self.assertIn("    needs: visibility\n", analyze)
        self.assertIn("    if: ${{ needs.visibility.outputs.private == 'false' }}\n", analyze)
        self.assertNotIn("github.event.repository.private", q, "empty on a scheduled run")

    def test_apks_are_uploaded_on_every_successful_android_run(self):
        c = self.text("ci.yml")
        i = c.index("name: Upload debug APKs")
        block = c[i:c.index("- name:", i + 10)]
        self.assertNotIn("if:", block)
        for app in ("app-sr", "app-amo", "app-tso"):
            self.assertIn(f"android/{app}/build/outputs/apk/debug/*.apk", block)
        self.assertIn("if-no-files-found: error", block)


class DeploySafety(unittest.TestCase):
    """AUD-DG-07, AUD-DG-06, AUD-REL-06, AUD-DG-04: ordering re-checked, deploy by digest, health gate, rollback."""

    def deploy(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        return d[d.index("# ---"):]

    def test_ordering_guard_runs_again_before_migrations_and_apps(self):
        d = self.deploy()
        order = ['guard_newer_live "start"', "publish aron-backend build_backend", 'guard_newer_live "before the migrations"',
                 "containerapp job start", 'guard_newer_live "before the apps"', "ARON_DEPLOY_SERVICES=true"]
        pos = [d.index(x) for x in order]
        self.assertEqual(pos, sorted(pos), "the ordering guard must re-read the live commit right before each stage")
        g = d[d.index("guard_newer_live() {"):d.index("deployed_sha=\"$(live_sha)\"")]
        self.assertIn('git merge-base --is-ancestor "$SHA" "$live"', g)
        self.assertIn("exit 0", g, "a newer live commit skips, it does not fail")
        self.assertIn("env[?name=='ARON_BUILD'].value", d, "the live commit is read from ARON_BUILD (digest deploys)")

    def test_images_are_deployed_by_digest_and_tags_locked(self):
        d = self.deploy()
        self.assertIn('IMAGE_REF="${REGISTRY}/${repo}@${d}"', d)
        self.assertIn('[[ "$d" =~ ^sha256:[0-9a-f]{64}$ ]] || die', d)
        self.assertIn("--write-enabled false --delete-enabled true", d)
        self.assertIn('ARON_BACKEND_IMAGE="$BACKEND_IMAGE" ARON_WEB_IMAGE="$WEB_IMAGE" ARON_BUILD_ID="$SHA"', d)
        self.assertNotRegex(d, r'BACKEND_IMAGE="\$\{REGISTRY\}/aron-backend:', "never deploy by tag")
        for f in ("dev", "dev-lite", "stage", "prod"):
            src = (ROOT / "infra" / "params" / f"{f}.apps.bicepparam").read_text(encoding="utf-8")
            self.assertIn("param buildId = readEnvironmentVariable('ARON_BUILD_ID', '')", src, f)
        text = json.dumps(load("apps.json"))
        self.assertIn("parameters('buildId')", text, "ARON_BUILD must come from the commit, not the digest")

    def test_revision_mode_multiple_only_in_the_final_profiles(self):
        res = load("apps.json")["resources"]
        modes = {k: res[k]["properties"]["configuration"]["activeRevisionsMode"] for k in ("api", "worker", "web")}
        self.assertEqual(modes, {"api": "[parameters('apiRevisionsMode')]", "worker": "Single", "web": "Single"})
        self.assertEqual(param_default("apps.json", "apiRevisionsMode"), "Single")
        for f in ("dev", "dev-lite"):
            self.assertNotIn("apiRevisionsMode", params(f"{f}.apps.parameters.json"), f"{f} must stay Single (docs/28)")
        for f in ("stage", "prod"):
            self.assertEqual(params(f"{f}.apps.parameters.json")["apiRevisionsMode"], "Multiple", f)
        d = self.deploy()
        self.assertIn('--revision-weight "${prev_revision}=100"', d, "a failed gate puts traffic back in Multiple mode")
        self.assertIn('if ! infra/scripts/smoke.sh "$API_HOST" "$SHA" "$WEB_HOST"; then', d)
        f = d[d.index('prev_revision=""'):d.index("ARON_DEPLOY_SERVICES=true")]
        self.assertIn('[ "$build" != "$SHA" ]', f, "the fallback runs another build (a re-run's own revision is never it)")
        self.assertIn("properties.trafficWeight > ", f, "the fallback serves traffic now")
        self.assertIn('then web_digest="$(digest_of aron-web "$SHA")"; fi', d, "a registry error stops a rollback")

    def test_maps_key_is_a_runtime_secret_never_a_build_arg(self):
        """D-NIGHT-MAPS-01: the key reaches the web app as a secret-backed env, never inlined into client JS."""
        d = self.deploy()
        self.assertNotIn("NEXT_PUBLIC_MAPS_WEB_KEY", d)
        self.assertIn('--secrets "maps-web-key=${MAPS_WEB_KEY}"', d)
        self.assertIn('--set-env-vars "MAPS_WEB_KEY=secretref:maps-web-key"', d)
        self.assertIn("MAPS_WEB_KEY absent", d)
        self.assertNotRegex(d, r"echo[^\n]*\$\{?MAPS_WEB_KEY")
        for f in ("infra/docker/web.Dockerfile", ".github/workflows/ci.yml", ".github/workflows/web-snapshots.yml"):
            self.assertNotIn("NEXT_PUBLIC_MAPS_WEB_KEY", (ROOT / f).read_text(encoding="utf-8"), f)

    def test_rollback_redeploys_an_existing_image_without_migrations(self):
        full = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        rb = full[full.index('if [ -n "$ROLLBACK_SHA" ]; then'):full.index("# Dhaka selling window")]
        self.assertIn('git merge-base --is-ancestor "$ROLLBACK_SHA" "$SHA"', rb, "only an earlier commit of the branch")
        self.assertIn("RUN_MIGRATIONS=false", rb)
        d = self.deploy()
        self.assertIn('[ -z "$ROLLBACK_SHA" ] || die "rollback: $repo:$SHA is no longer in the registry', d, "a rollback never builds")
        self.assertIn('[ -n "$ROLLBACK_SHA" ] && return 0', d, "a rollback bypasses the ordering guard")
        i = d.index('if [ -n "$ROLLBACK_SHA" ]; then\n  # A rollback changes images only')
        self.assertIn("skip_infra=true", d[i:i + 300])
        w = (WORKFLOWS / "deploy.yml").read_text(encoding="utf-8")
        self.assertIn("ROLLBACK_SHA: ${{ github.event_name == 'workflow_dispatch' && inputs.rollback_sha || '' }}", w)

    def test_pitr_point_and_freeze_window(self):
        d = self.deploy()
        self.assertLess(d.index("PITR restore point (before the migrations)"), d.index("containerapp job start"))
        full = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('if [ -z "${ARON_DEPLOY_FREEZE_DHAKA:-}" ] || [ -n "$ROLLBACK_SHA" ]; then return 0; fi', full)
        self.assertIn('check_freeze "at the start"', full)

    def run_smoke(self, build="b" * 40, ready=200, login=200, want="b" * 40, web="web.example", timeout="0"):
        import subprocess, tempfile
        builds = build if isinstance(build, list) else [build]
        with tempfile.TemporaryDirectory() as t:
            counter = Path(t) / "n"
            stub = Path(t) / "curl"
            stub.write_text(f"""#!/usr/bin/env python3
import sys
a = sys.argv[1:]
url = a[-1]
out = a[a.index('-o') + 1] if '-o' in a else None
hdr = a[a.index('-D') + 1] if '-D' in a else None
if url.endswith('/v1/health'):
    import os
    c = {str(counter)!r}
    n = int(open(c).read()) if os.path.exists(c) else 0
    if hdr: open(c, 'w').write(str(n + 1))
    builds = {builds!r}
    code, body = 200, '{{"status":"ok","build":"%s"}}' % builds[min(n, len(builds) - 1)]
    if hdr: open(hdr, 'w').write('HTTP/2 200\\r\\nx-aron-api: 1\\r\\n')
elif url.endswith('/v1/health/ready'):
    code, body = {ready}, 'database: down' if {ready} != 200 else 'ok'
elif url.endswith('/login'):
    code, body = {login}, '<html>login</html>'
else:
    code, body = 404, ''
if out and out != '/dev/null': open(out, 'w').write(body)
sys.stdout.write(str(code))
""")
            stub.chmod(0o755)
            (Path(t) / "sleep").write_text("#!/bin/sh\nexit 0\n")
            (Path(t) / "sleep").chmod(0o755)
            env = {**os.environ, "PATH": f"{t}:{os.environ['PATH']}", "SMOKE_TIMEOUT_S": timeout,
                   "SMOKE_WEB_TIMEOUT_S": "0"}
            r = subprocess.run(["bash", str(ROOT / "infra" / "scripts" / "smoke.sh"), "api.example", want, web],
                               env=env, capture_output=True, text=True, timeout=60)
            return r.returncode, r.stdout + r.stderr

    def test_health_gate_behaviour(self):
        self.assertEqual(self.run_smoke()[0], 0)
        rc, out = self.run_smoke(build="a" * 40)
        self.assertNotEqual(rc, 0, "an old build answering must fail the gate")
        self.assertIn("expected", out)
        rc, out = self.run_smoke(ready=503)
        self.assertNotEqual(rc, 0, "readiness 503 must fail the gate")
        self.assertIn("database: down", out, "the readiness response is shown")
        self.assertNotEqual(self.run_smoke(login=502)[0], 0, "a broken web login page must fail the gate")
        self.assertEqual(self.run_smoke(login=502, web="")[0], 0, "no web host, no web check")
        rc, out = self.run_smoke(build=["a" * 40, "a" * 40, "b" * 40], timeout="600")
        self.assertEqual(rc, 0, "the gate waits while the old revision still answers, then passes on the new build")
        self.assertIn("build " + "a" * 40, out)

    def run_purge(self, manifests, in_use, keep="10", dry=False):
        import subprocess, tempfile
        with tempfile.TemporaryDirectory() as t:
            log = Path(t) / "deleted"
            rows = "\n".join("\t".join(m) for m in manifests)
            stub = Path(t) / "az"
            stub.write_text(f"""#!/usr/bin/env python3
import sys
a = ' '.join(sys.argv[1:])
if a.startswith('acr list'): print('craronx')
elif a.startswith('acr show'): print('craronx.azurecr.io')
elif a.startswith('containerapp list'): print({in_use!r})
elif a.startswith('containerapp job list'): print('')
elif a.startswith('acr repository show'):
    sys.exit(0 if 'aron-backend' in a else 3)
elif a.startswith('acr manifest list-metadata'): print({rows!r})
elif a.startswith('acr repository update'):
    assert '--write-enabled true' in a, a
    open({str(log) + '.unlocked'!r}, 'a').write(sys.argv[sys.argv.index('--image') + 1] + '\\n')
elif a.startswith('acr repository delete'):
    # a registry whose tags deploy.sh locked refuses the delete until every tag of the image is unlocked
    img = sys.argv[sys.argv.index('--image') + 1]
    digest = img.split('@')[1]
    unlocked = open({str(log) + '.unlocked'!r}).read().split() if __import__('os').path.exists({str(log) + '.unlocked'!r}) else []
    for line in {rows!r}.split('\\n'):
        f = line.split('\\t')
        if f[0] == digest and any('aron-backend:' + t not in unlocked for t in f[1].split(',') if t):
            print('ERROR: operation is disallowed on this tag', file=sys.stderr); sys.exit(1)
    open({str(log)!r}, 'a').write(img + '\\n')
else: sys.exit('unexpected az ' + a)
""")
            stub.chmod(0o755)
            env = {**os.environ, "PATH": f"{t}:{os.environ['PATH']}", "DRY_RUN": "true" if dry else "false"}
            r = subprocess.run(["bash", str(ROOT / "infra" / "scripts" / "acr-purge.sh"), "rg", keep],
                               env=env, capture_output=True, text=True, timeout=60)
            deleted = log.read_text().split() if log.exists() else []
            unl = Path(str(log) + ".unlocked")
            self.last_unlocked = unl.read_text().split() if unl.exists() else []
            return r.returncode, deleted, r.stdout + r.stderr

    def test_registry_purge_unlocks_the_tags_deploy_locks(self):
        # deploy.sh write-locks every pushed tag; the purge must unlock each tag of a candidate before the delete,
        # and never touch the tags of the images it keeps (D-OPS-ACR-UNLOCK-01).
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        p = (ROOT / "infra" / "scripts" / "acr-purge.sh").read_text(encoding="utf-8")
        self.assertIn("--write-enabled false --delete-enabled true", d)
        self.assertIn("--write-enabled true", p)
        self.assertLess(p.index("--write-enabled true"), p.index("az acr repository delete"), "unlock before delete")
        old = "2020-01-01T00:00:00Z"
        ms = [(f"sha256:{i:064x}", f"c{i},latest{i}", old) for i in range(12)]
        rc, deleted, out = self.run_purge(ms, "", keep="10")
        self.assertEqual(rc, 0, out)
        self.assertEqual(deleted, ["aron-backend@sha256:%064x" % 10, "aron-backend@sha256:%064x" % 11])
        self.assertEqual(sorted(self.last_unlocked), sorted(f"aron-backend:{t}" for i in (10, 11) for t in (f"c{i}", f"latest{i}")),
                         "only the candidates' tags were unlocked")

    def test_registry_purge_keeps_newest_young_and_in_use(self):
        old = "2020-01-01T00:00:00Z"
        ms = [(f"sha256:{i:064x}", f"c{i}", old) for i in range(14)]          # newest first
        ms[13] = (ms[13][0], ms[13][1], "2999-01-01T00:00:00Z")  # young: kept although old by rank
        ms.insert(3, ("sha256:" + "f" * 64, "", old))  # untagged child of an index: never counted, never deleted
        in_use = "craronx.azurecr.io/aron-backend@sha256:%064x" % 12 + "\n" + "craronx.azurecr.io/aron-backend:c11"
        rc, deleted, out = self.run_purge(ms, in_use)
        self.assertEqual(rc, 0, out)
        self.assertEqual(deleted, ["aron-backend@sha256:%064x" % 10],
                         "keeps the 10 newest, the young one and the in-use images (by digest and by tag)")
        rc, deleted, out = self.run_purge(ms, in_use, dry=True)
        self.assertEqual((rc, deleted), (0, []), "a dry run deletes nothing")
        self.assertNotEqual(self.run_purge(ms, in_use, keep="3")[0], 0, "keep below 10 is refused")

    def test_freeze_window(self):
        import subprocess
        def inside(window, minute):
            r = subprocess.run(["bash", "-c", f'source infra/scripts/lib.sh; in_freeze_window "{window}" {minute}'],
                               cwd=ROOT, capture_output=True, text=True)
            return "error" if "::error::" in r.stderr else {0: True, 1: False}.get(r.returncode, "error")
        self.assertEqual([inside("07:00-19:00", m) for m in (419, 420, 1139, 1140)], [False, True, True, False])
        self.assertEqual([inside("22:00-06:00", m) for m in (1319, 1320, 0, 359, 360)], [False, True, True, True, False],
                         "a window past midnight wraps")
        for bad in ("24:00-06:00", "7:00-19:00", "07:00-29:00"):
            self.assertEqual(inside(bad, 0), "error", f"{bad} must be refused, never ignored")
        d = self.deploy()
        for stage in ('check_freeze "before the migrations"', 'check_freeze "before the apps"'):
            self.assertIn(stage, d)
        self.assertLess(d.index('check_freeze "before the apps"'), d.index("ARON_DEPLOY_SERVICES=true"))

    def test_rerun_of_the_live_commit_deploys_again(self):
        d = self.deploy()
        i = d.index('summary "Skipped: nothing deployable changed')
        self.assertIn('[ "$deployed_sha" != "$SHA" ]', d[i - 600:i], "a re-run after a failed gate must run the gate again")
        self.assertIn("--provenance=false --sbom=false", d, "no attestation manifests the purge could orphan")
        self.assertIn('ARON_MIGRATE_IMAGE="$(az containerapp job show', d, "a rollback keeps the migrate job on the newest image")
        self.assertIn("image: '[if(empty(parameters('migrateImage')), parameters('backendImage'), parameters('migrateImage'))]'".replace("image: '", "").rstrip("'"), json.dumps(load("apps.json")))

    def test_purge_workflow(self):
        w = (WORKFLOWS / "acr-purge.yml").read_text(encoding="utf-8")
        self.assertIn("DRY_RUN: ${{ (github.event_name == 'workflow_dispatch' && inputs.dry_run != false) && 'true' || 'false' }}", w)
        self.assertEqual(re.findall(r"(?m)^    environment: (.+)$", w), ["azure-final"], "the registry of the one live environment (D-OWNER-FINAL-ONLY-01)")
        self.assertNotRegex(w, r"(?m)^\s*(push|pull_request|pull_request_target):")


class SupplyChainGates(unittest.TestCase):
    """AUD-SEC-05 and the lead's scanning ask: OSV, Semgrep, npm audit, Trivy, dependency review, ignore-scripts."""

    def test_wired_into_ci(self):
        c = (WORKFLOWS / "ci.yml").read_text(encoding="utf-8")
        gates = c[c.index("\n  gates:"):c.index("\n  jvm:")]
        for needle in ("for t in gitleaks oasdiff squawk osv-scanner; do", "tools/ci/osv-gate.py", "tools/ci/osv-allow.txt",
                       'tools/ci/semgrep.sh "${base}"', 'base="$(git merge-base "origin/${INTEGRATION_BRANCH}" "${GITHUB_SHA}"', "tools/ci/install-scripts-check.py web/package-lock.json", '[ "${GITHUB_EVENT_NAME}" = push ] && [ "${GITHUB_REF}" != "refs/heads/main" ]',
                       "actions/dependency-review-action@", "fail-on-severity: high"):
            self.assertIn(needle, gates)
        self.assertIn("if: github.event_name == 'pull_request' && !github.event.repository.private", gates[gates.index("Dependency review"):],
                      "dependency review on pull requests; skipped on the private repository (needs GitHub Advanced Security)")
        web = c[c.index("\n  web:"):c.index("\n  images:")]
        self.assertIn("npm audit --omit=dev --audit-level=high", web)
        images = c[c.index("\n  images:"):c.index("\n  infra:")]
        self.assertIn("--severity CRITICAL --ignore-unfixed --exit-code 1", images)
        self.assertLess(images.index("image-smoke.sh"), images.index("trivy"))

    def test_pins(self):
        sg = (ROOT / "tools" / "ci" / "semgrep.sh").read_text(encoding="utf-8")
        self.assertRegex(sg, r'IMAGE="semgrep/semgrep:[\d.]+@sha256:[0-9a-f]{64}"', "semgrep image pinned by digest")
        self.assertIn('[ -n "$base" ] && args+=(--baseline-commit "$base" --error)', sg)
        tools = (ROOT / "tools" / "ci" / "install-tool.sh").read_text(encoding="utf-8")
        for t in ("osv-scanner)", "trivy)"):
            self.assertIn(t, tools)

    def test_web_installs_without_scripts(self):
        self.assertIn("ignore-scripts=true", (ROOT / "web" / ".npmrc").read_text(encoding="utf-8"))
        df = (ROOT / "infra" / "docker" / "web.Dockerfile").read_text(encoding="utf-8")
        self.assertIn("COPY package.json package-lock.json .npmrc ./", df, "the image build must use web/.npmrc")


class PerAppDatabaseLogins(unittest.TestCase):
    """docs/requests/db-runtime-roles.md: api and worker on least-privilege logins; migrate keeps the admin login."""

    def test_apps_use_their_own_logins(self):
        res = load("apps.json")["resources"]
        def secrets(app):  # compiled as __bicep.kvSecret('<name>', <secret expression>, ...) calls
            raw = res[app]["properties"]["configuration"]["secrets"]
            if isinstance(raw, str):  # concat(...) of a fixed list and a conditional one (the worker's lake URL)
                return dict(re.findall(r"__bicep\.kvSecret\('([\w-]+)', ([^,]+),", raw))
            return {re.match(r"\[__bicep\.kvSecret\('([\w-]+)'", x).group(1): x for x in raw}
        api_secrets, worker_secrets = secrets("api"), secrets("worker")
        text = json.dumps(load("apps.json"))
        for v in ("aron-db-api-url", "aron-db-api-read-url", "aron-db-jobs-direct-url", "aron-db-jobs-read-url"):
            self.assertIn(v, text)
        self.assertIn("apiDbUrlSecret", api_secrets["db-url"])
        self.assertIn("workerDbUrlSecret", worker_secrets["db-direct-url"])
        mig = secrets("migrate")
        self.assertIn("dbDirectUrl", mig["db-direct-url"], "the migrate job keeps the admin login")
        # On in dev since the grants gap closed (V0029), in dev-lite, the TEST profile (D-INFRA-LOGINS-LITE-01), and in
        # stage (D-FINAL-INFRA-02: staging is where the least-privilege logins meet the fleet-shaped drills); off in prod
        # until the stage failover and restore drills have passed on them.
        for f in ("dev", "dev-lite", "stage"):
            self.assertIs(params(f"{f}.apps.parameters.json")["dbPerAppLogins"], True, f)
        self.assertIs(params("prod.apps.parameters.json")["dbPerAppLogins"], False, "prod follows after the stage drills")
        self.assertIs(param_default("apps.json", "dbPerAppLogins"), False, "off unless a profile turns it on")

    def test_dblogins_job_runs_the_checked_in_sql(self):
        job = load("apps.json")["resources"]["dblogins"]
        self.assertEqual(job["condition"], "[not(empty(parameters('psqlImage'))))]".replace("))))", ")))"))
        c = job["properties"]["template"]["containers"][0]
        env = {e["name"]: e for e in c["env"]}
        sql = (ROOT / "infra" / "sql" / "runtime-logins.sql").read_text(encoding="utf-8")
        compiled = load("apps.json")
        # The SQL is a mounted file, never an env value: as a 7 KB env value the replica was never created
        # (deploy run 37659152959: probes A and B succeeded, the real job did not).
        self.assertNotIn("ARON_SQL", env)
        # The secrets compile to one concat(...) expression (the dev seed secret is conditional), so the SQL secret is
        # checked in the Bicep source (exactly the checked-in file) and its presence in the compiled template.
        src = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn("{ name: 'logins-sql', value: loadTextContent('sql/runtime-logins.sql') }", src,
                      "the job runs exactly infra/sql/runtime-logins.sql")
        secrets = job["properties"]["configuration"]["secrets"]
        m = re.search(r"'name', 'logins-sql', 'value', variables\('([^']+)'\)", secrets)
        self.assertTrue(m, secrets[:300])
        self.assertEqual(compiled["variables"][m.group(1)].strip(), sql.strip(), "the compiled job embeds exactly that file")
        (vol,) = job["properties"]["template"]["volumes"]
        self.assertEqual(vol["storageType"], "Secret")
        self.assertEqual(vol["secrets"], [{"secretRef": "logins-sql", "path": "runtime-logins.sql"}],
                         "only the SQL is projected; an empty list would mount every secret, the database URL included")
        self.assertEqual(c["volumeMounts"], [{"volumeName": vol["name"], "mountPath": "/sql"}])
        cmd = " ".join(c["command"])
        self.assertIn('exec psql "${ARON_DB_URL#jdbc:}" -X -q -f /sql/runtime-logins.sql', cmd, "shell expansion, not a Bicep one")
        smoke = (ROOT / "infra" / "scripts" / "image-smoke.sh").read_text(encoding="utf-8")
        self.assertIn("-f /sql/runtime-logins.sql", smoke, "CI runs the SQL from the same path")
        for k in ("ARON_PW_APP_API", "ARON_PW_APP_WORKER", "ARON_PW_APP_JOBS", "ARON_PW_APP_BI", "ARON_PW_LAKE_EXPORT",
                  "ARON_DB_URL"):
            self.assertIn("secretRef", env[k], f"{k} must come from Key Vault")
        for needle in ("GRANT %I TO %I WITH INHERIT %s, SET TRUE", "REVOKE %I FROM %I", "\\getenv pw_api ARON_PW_APP_API",
                       "('app_api', 'pii_reader', false)", "SELECT app.apply_login_limits()", "\\if :{?pw_jobs}",
                       "EXCEPTION WHEN others THEN", "\\gset"):
            self.assertIn(needle, sql)
        role_stmts = [l for l in sql.splitlines() if "ROLE %I LOGIN" in l]
        self.assertEqual(len(role_stmts), 2, "one CREATE and one ALTER")
        for l in role_stmts:
            self.assertRegex(l, r"LOGIN INHERIT NOCREATEDB NOCREATEROLE PASSWORD %L")

    def test_deploy_order(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        d = d[d.index("# ---"):]
        order = ["seed-secrets.sh", "db-login-secrets.sh", "az acr import", "ARON_DEPLOY_SERVICES=false",
                 'az containerapp job start -g "$RG" -n "$JOB"', 'az containerapp job start -g "$RG" -n "$DBLOGINS_JOB"',
                 "ARON_DEPLOY_SERVICES=true"]
        pos = [d.index(x) for x in order]
        self.assertEqual(pos, sorted(pos), "logins exist (after the migrations) before the apps switch to them")
        self.assertIn('die "database logins $execution ended', d)
        s = (ROOT / "infra" / "scripts" / "db-login-secrets.sh").read_text(encoding="utf-8")
        self.assertIn("die \"cannot read $1 from $kv (not generating a new one)", s, "a failed read never rotates a password")
        smoke = (ROOT / "infra" / "scripts" / "image-smoke.sh").read_text(encoding="utf-8")
        self.assertIn('"ARON_DB_URL=$PG_API"', smoke, "CI runs the api as app_api")
        self.assertIn('"ARON_DB_URL=$PG_JOBS"', smoke, "CI runs the worker as app_jobs")


class PlatformAlerts(unittest.TestCase):
    """AUD-REL-04: application-metric-free alerts, each naming an owner and a runbook."""

    def test_database_and_resource_health(self):
        t, _ = module("main.json", "alerts")
        text = json.dumps(t)
        for needle in ("is_db_alive", "pg-not-alive", "ResourceHealth", "Unavailable", "Degraded", "ServiceHealth"):
            self.assertIn(needle, text)
        (rh, rec, sh) = sorted(resources_of(t, "Microsoft.Insights/activityLogAlerts"), key=lambda r: r["name"])
        for a in (rh, rec):
            self.assertEqual(a["properties"]["scopes"], ["[resourceGroup().id]"])
            self.assertIn("Owner:", a["properties"]["description"])
        self.assertIn("recovered", rec["name"])
        self.assertEqual(sh.get("condition"), "[parameters('enableServiceHealthAlert')]", "off until subscription Reader exists")

    def test_app_alerts(self):
        apps = load("apps.json")
        text = json.dumps(apps["variables"]) + json.dumps(apps["resources"]["appMetricAlerts"])
        for needle in ("api-5xx", "statusCodeCategory", "5xx", "-restarts", "-no-replica", "RestartCount", "Replicas",
                       "Microsoft.App/containerApps"):
            self.assertIn(needle, text)
        self.assertEqual(apps["resources"]["appMetricAlerts"]["condition"], "[parameters('deployServices')]")
        src = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        block = src[src.index("var appAlerts"):src.index("resource appMetricAlerts")]
        self.assertEqual(block.count("description:"), block.count("Owner: infra lane"), "every alert names its owner")
        self.assertEqual(block.count("description:"), block.count("Runbook: RB-"), "every alert names its runbook")


class Drills(unittest.TestCase):
    """AUD-REL-05: the s5a drills are a workflow behind explicit approval phrases; the restore copy never outlives the run."""

    def test_drill_workflow_and_script(self):
        w = (WORKFLOWS / "drill.yml").read_text(encoding="utf-8")
        self.assertNotRegex(w, r"(?m)^\s*(push|pull_request|schedule|workflow_call):", "manual dispatch only")
        # D-OWNER-FINAL-ONLY-01: the drill now runs against the final environment, so only the restore into a temporary COPY is
        # left; a forced failover (an outage for the users) is refused by the workflow and by the script.
        self.assertNotIn('want="lead approved failover drill"', w, "no phrase can start a failover on final")
        self.assertIn('failover) echo "::error::the failover drill is refused on the final environment', w)
        self.assertIn('pitr) want="owner approved restore drill" ;;', w)
        self.assertLess(w.index("Approval phrase"), w.index("azure/login@"), "nothing touches Azure before the phrase")
        self.assertEqual(re.findall(r"(?m)^    environment: (.+)$", w), ["azure-final"])
        self.assertIn('infra/scripts/drill.sh "${AZURE_RESOURCE_GROUP}" pitr\n', w, "the mode is a literal: no input reaches the script")
        self.assertNotIn('drill.sh "${AZURE_RESOURCE_GROUP}" "${MODE}"', w)
        self.assertLess(w.index("final-account-guard.sh final"), w.index("azure/login@"))
        self.assertIn("param postgresHaMode = 'ZoneRedundant'", (ROOT / "infra" / "params" / "final.bicepparam").read_text(encoding="utf-8"),
                      "final has a standby since D-OWNER-FINAL-PROD-SIZE-01; the failover drill stays refused until the owner orders one (an outage)")
        self.assertIn("until the owner orders a failover drill", w, "the refusal names what lifts it")
        d = (ROOT / "infra" / "scripts" / "drill.sh").read_text(encoding="utf-8")
        self.assertIn("trap cleanup EXIT", d, "the restored server is deleted on every exit")
        refusal = 'if [ "$RG" = rg-aron-final ] && [ "$MODE" != pitr ]; then'
        self.assertIn(refusal, d)
        self.assertLess(d.index(refusal), d.index('lock="$(az group show'), "refused before the first Azure call")
        self.assertLess(d.index("trap cleanup EXIT"), d.index("az postgres flexible-server restore"))
        self.assertIn("--failover Forced", d)
        self.assertIn('die "a deploy holds the lock', d, "never during a deploy")
        self.assertNotIn("starts_with(name", d, "the profile server by exact name, never a drill restore or replica")
        self.assertIn("-n aron-infra --query properties.outputs.postgresServerName.value", d)

    def run_failover(self, codes, call_s=6, max_s="30"):
        """Stub az (the failover call takes call_s seconds) and curl (answers the codes in order, then the last one)."""
        import os, subprocess, tempfile
        with tempfile.TemporaryDirectory() as t:
            (Path(t) / "az").write_text(f"""#!/usr/bin/env python3
import sys, time
a = ' '.join(sys.argv[1:])
if 'postgresServerName' in a: print('psql-aron-dev-x')
elif 'deployment group show' in a: print('api.example')
elif 'group show' in a: print('')
elif 'flexible-server list' in a: print('psql-aron-dev-x')
elif 'highAvailability.mode' in a: print('ZoneRedundant')
elif 'availabilityZone' in a: print('2' if 'done' in open('{t}/state').read() else '1')
elif '--failover Forced' in a:
    time.sleep({call_s}); open('{t}/state', 'w').write('done')
""")
            (Path(t) / "state").write_text("")
            (Path(t) / "curl").write_text(f"""#!/usr/bin/env python3
import os, sys
c = '{t}/n'
n = int(open(c).read()) if os.path.exists(c) else 0
open(c, 'w').write(str(n + 1))
codes = {codes!r}
sys.stdout.write(str(codes[min(n, len(codes) - 1)]))
""")
            for f in ("az", "curl"):
                (Path(t) / f).chmod(0o755)
            env = {**os.environ, "PATH": f"{t}:{os.environ['PATH']}", "DRILL_PROBE_S": "0.5", "DRILL_MAX_S": max_s}
            env.pop("GITHUB_STEP_SUMMARY", None)
            r = subprocess.run(["bash", str(ROOT / "infra" / "scripts" / "drill.sh"), "rg-x", "failover"],
                               env=env, capture_output=True, text=True, timeout=120)
            return r.returncode, r.stdout + r.stderr

    def test_failover_outage_is_measured_from_before_the_call(self):
        import re
        rc, out = self.run_failover([200, 503, "000", "000", 200])
        self.assertEqual(rc, 0, out)
        self.assertIn("primary zone: 1 -> 2", out)
        self.assertIn("via api.example", out)
        self.assertIn("psql-aron-dev-x", out, "the server named by the aron-infra output")
        self.assertIn("this is NOT the outage", out)
        m = re.search(r"user-visible outage: about (\d+) s", out)
        self.assertTrue(m, out)
        call = int(re.search(r"call returned after (\d+) s", out).group(1))
        self.assertGreaterEqual(call, 5)
        self.assertLess(int(m.group(1)), call, "the outage is the failed-probe window, not the Azure call")
        rc, out = self.run_failover([200])
        self.assertEqual(rc, 0, out)
        self.assertIn("no failed probe", out)
        rc, out = self.run_failover([200, 503], call_s=1, max_s="4")
        self.assertNotEqual(rc, 0, "never ready again must fail the drill")
        self.assertIn("NOT ready", out)
        rc, out = self.run_failover([200, 503, 200], call_s=3, max_s="1")
        self.assertEqual(rc, 0, "a call longer than the wait limit is not a false failure: " + out)


class WorkerWithoutSigningKey(unittest.TestCase):
    """AUD-SEC-07 (docs/requests/infra-worker-no-signing-key.md): the token signing key reaches api replicas only."""

    def test_signing_key_only_in_the_api(self):
        src = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        worker = src[src.index("resource worker "):src.index("resource web ") if "resource web " in src else len(src)]
        api = src[src.index("resource api "):src.index("resource worker ")]
        for needle in ("jwt-signing-key", "jwtSecretRefs", "jwt-kid"):
            self.assertNotIn(needle, worker, needle)
        self.assertIn("kvSecret('jwt-signing-key'", api)
        self.assertIn("concat(commonEnv, jwtSecretRefs, appSecretRefs", api)


class DbLoginsGate(unittest.TestCase):
    """dblogins failed three deploys with no log anywhere while nothing used its logins (dbPerAppLogins off): it blocks
    the apps only when they use those logins, and a failure prints the platform's own execution record and log."""

    def test_blocks_only_when_the_apps_use_the_logins(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        block = d[d.index("# ------------------------------------------------------------------------------------------------- db logins"):d.index("# ------------------------------------------------------------------------------------------------------ apps")]
        self.assertIn("properties.outputs.dbPerAppLogins.value", block)
        self.assertIn('if [ "${per_app,,}" != false ]; then', block, "unknown counts as on: fail closed")
        self.assertIn('die "database logins $execution ended', block)
        self.assertIn("az containerapp job logs show", block)
        self.assertIn("az containerapp job execution show", block)
        self.assertIn('summary "| Database logins |', d)
        self.assertIn("infra/scripts/dblogins-probe.sh", block)
        p = (ROOT / "infra" / "scripts" / "dblogins-probe.sh").read_text(encoding="utf-8")
        self.assertIn("--yaml", p, "per-execution override; the job's own template is unchanged")
        self.assertNotIn('echo "$x"', p, "never prints a secret value")


class InfraStageSkip(unittest.TestCase):
    """2026-10-07: while dblogins failed, the live api commit never advanced, so every INT push re-applied main.bicep
    (and re-PUT Front Door). The skip now diffs against the commit main.bicep was last applied from."""

    def test_skip_base_is_the_last_applied_infra_commit(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('--tags "aron-infra-sha=${SHA}"', d, "a successful main.bicep apply records its commit")
        self.assertIn('tags."aron-infra-sha"', d)
        self.assertLess(d.index("-n aron-infra --template-file infra/main.bicep"), d.index('--tags "aron-infra-sha='))
        create = d[d.index("az deployment group create -g \"$RG\" -n aron-infra"):]
        create = create[:create.index(")\"")]
        self.assertNotIn("--tags", create, "az deployment group create has no --tags (run 37639072495)")
        self.assertIn('git diff --quiet "$infra_sha" "$SHA"', d)
        self.assertLess(d.index('infra_sha="$(az group show'), d.index('git diff --quiet "$infra_sha"'))
        self.assertIn('infra_sha="$deployed_sha"', d, "falls back to the live commit when untagged")

    def run_params_unchanged(self, now_params, last_params):
        """Runs deploy.sh's params_unchanged with a fake az; returns (exit code, stderr)."""
        import subprocess, tempfile
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        fn = d[d.index("params_unchanged() {"):]
        fn = fn[:fn.index("\n}\n") + 3]
        with tempfile.TemporaryDirectory() as t:
            t = Path(t)
            (t / "now.json").write_text(json.dumps({"parametersJson": json.dumps({"parameters": now_params})}))
            (t / "last.json").write_text(json.dumps(last_params))
            (t / "az").write_text(f"""#!/usr/bin/env bash
case "$*" in *build-params*) cat "{t}/now.json" ;; *"deployment group show"*) cat "{t}/last.json" ;; *) exit 9 ;; esac
""")
            (t / "az").chmod(0o755)
            env = dict(os.environ, PATH=f"{t}:{os.environ['PATH']}", PROFILE="dev", RG="rg-x")
            r = subprocess.run(["bash", "-c", fn + "\nparams_unchanged"], env=env, capture_output=True, text=True,
                               cwd=ROOT, timeout=60)
            return r.returncode, r.stderr

    def test_parameter_comparison_survives_large_parameters(self):
        """Deploy run 144: 'python3: Argument list too long' (attestation roots > 128 KiB in one argv string) made every
        deploy re-apply main.bicep. The comparison reads files now."""
        big = {"attestationRoots": {"value": "x" * 300_000}, "budgetAmount": {"value": 130}}
        rc, err = self.run_params_unchanged(big, big)
        self.assertEqual(rc, 0, err)
        self.assertNotIn("Argument list too long", err)
        rc, err = self.run_params_unchanged(big, {**big, "budgetAmount": {"value": 140}})
        self.assertEqual(rc, 1)
        self.assertIn("infra parameters changed: budgetAmount", err)
        rc, _ = self.run_params_unchanged(big, {**big, "postgresAdminPassword": {"value": "other"}})
        self.assertEqual(rc, 0, "the admin password is never compared")

    def test_recovered_alert_closes_resource_health(self):
        a = (ROOT / "infra" / "modules" / "alerts.bicep").read_text(encoding="utf-8")
        self.assertIn("-resource-health-recovered'", a)
        self.assertIn("'properties.previousHealthStatus', equals: 'Unavailable'", a)


class AgentDownload(unittest.TestCase):
    """CI run 361: BuildKit's single ADD request got other bytes from Maven Central (digest mismatch). Both image builds
    fetch the pinned agent with retries and a checksum, and pass it as the named build context replacing the ADD stage."""

    def test_both_builds_use_the_retrying_fetch(self):
        df = (ROOT / "infra" / "docker" / "backend.Dockerfile").read_text(encoding="utf-8")
        self.assertIn("FROM ${JRE_IMAGE} AS agent", df)
        self.assertRegex(df, r"(?m)^ARG AI_AGENT_VERSION=\S+$")
        self.assertRegex(df, r"(?m)^ARG AI_AGENT_SHA256=[0-9a-f]{64}$")
        f = (ROOT / "infra" / "scripts" / "fetch-ai-agent.sh").read_text(encoding="utf-8")
        self.assertIn("sha256sum -c", f)
        self.assertIn("--retry-all-errors", f)
        for script in ("infra/scripts/image-smoke.sh", "infra/deploy.sh"):
            t = (ROOT / script).read_text(encoding="utf-8")
            self.assertIn("infra/scripts/fetch-ai-agent.sh", t, script)
            self.assertIn('--build-context "agent=', t, script)
            self.assertLess(t.index("fetch-ai-agent.sh"), t.index("-f infra/docker/backend.Dockerfile"), script)


    def test_second_source_when_maven_central_refuses(self):
        """Deploy run 144: Maven Central answered 429 on every attempt. The GitHub release is tried next, same checksum."""
        import hashlib, subprocess, tempfile
        with tempfile.TemporaryDirectory() as d:
            d = Path(d)
            (d / "infra" / "scripts").mkdir(parents=True)
            (d / "infra" / "docker").mkdir(parents=True)
            (d / "bin").mkdir()
            jar = b"agent bytes"
            (d / "infra" / "docker" / "backend.Dockerfile").write_text(
                f"ARG AI_AGENT_VERSION=3.7.10\nARG AI_AGENT_SHA256={hashlib.sha256(jar).hexdigest()}\n")
            script = d / "infra" / "scripts" / "fetch-ai-agent.sh"
            script.write_text((ROOT / "infra" / "scripts" / "fetch-ai-agent.sh").read_text(encoding="utf-8"))
            (d / "bin" / "curl").write_text("""#!/usr/bin/env python3
import sys
a = sys.argv[1:]
open(sys.argv[0] + '.log', 'a').write(a[-1] + '\\n')
if 'repo1.maven.org' in a[-1]:
    sys.exit(22)
open(a[a.index('-o') + 1], 'wb').write(b'agent bytes')
""")
            (d / "bin" / "curl").chmod(0o755)
            env = dict(os.environ, PATH=f"{d / 'bin'}:{os.environ['PATH']}")
            r = subprocess.run(["bash", str(script), str(d / "out")], env=env, capture_output=True, text=True, timeout=60)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertEqual((d / "out" / "agent" / "applicationinsights-agent.jar").read_bytes(), jar)
            self.assertIn("sha256 ok from github.com (attempt 1)", r.stdout)
            calls = (d / "bin" / "curl.log").read_text().split()
            self.assertEqual(calls, [
                "https://repo1.maven.org/maven2/com/microsoft/azure/applicationinsights-agent/3.7.10/applicationinsights-agent-3.7.10.jar",
                "https://github.com/microsoft/ApplicationInsights-Java/releases/download/3.7.10/applicationinsights-agent-3.7.10.jar"])

class DeviceEnrolment(unittest.TestCase):
    """N-031 (lead #3): the api gets its public base URL and the Android key-attestation roots on every deploy."""

    def test_public_url_and_attestation_roots(self):
        src = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn("{ name: 'ARON_PUBLIC_API_URL', value: publicApiUrl }", src)
        self.assertIn("{ name: 'ARON_ATTESTATION_ROOTS', value: join(attestationRootsSha256, ',') }", src)
        roots = json.loads((ROOT / "infra" / "params" / "attestation-roots.json").read_text(encoding="utf-8"))
        self.assertTrue(roots["source"].startswith("https://developer.android.com/"))
        self.assertGreaterEqual(len(roots["sha256"]), 2)
        for h in roots["sha256"]:
            self.assertRegex(h, r"^[0-9a-f]{64}$", "the backend keeps only 64-char lower-case hex")
        for f in ("dev", "dev-lite", "stage", "prod"):
            p = (ROOT / "infra" / "params" / f"{f}.apps.bicepparam").read_text(encoding="utf-8")
            self.assertNotIn("attestationRootsSha256 = []", p, "no profile turns the roots off")


class BrowserUploads(unittest.TestCase):
    """docs/requests/web-admin-asset-upload-csp.md: CORS for the web origin only, PUT only; web knows the blob origin."""

    def test_cors_and_blob_origin(self):
        t, bound = module("main.json", "storage")
        (blobs,) = resources_of(t, "Microsoft.Storage/storageAccounts/blobServices")
        text = json.dumps(blobs["properties"]["cors"])
        for needle in ("PUT", "x-ms-blob-type", "content-type", "uploadOrigins"):
            self.assertIn(needle, text)
        for bad in ("'*'", '"*"', "GET", "DELETE"):
            self.assertNotIn(bad, text, "no wildcard origin, PUT only")
        self.assertIn("endpointHost", json.dumps(bound["uploadOrigins"]))
        web_env = json.dumps(load("apps.json")["resources"]["web"]["properties"]["template"]["containers"][0]["env"])
        self.assertIn("ARON_BLOB_ORIGIN", web_env)



class Observability(unittest.TestCase):
    """N-062: sync-health alerts on the Java agent's logs, the ops workbook, release markers from the deploy."""

    def test_sync_health_alerts(self):
        t, _ = module("main.json", "alerts")
        rules = t["variables"]["appRequests"]
        for key, logger in (("syncErrors", 'startswith "aron.sync"'), ("aggregationStuck", '== "aron.analytics.worker"')):
            a = rules[key]
            self.assertEqual(a["frequency"], "PT1M", "evaluated every minute: alert within about 5 minutes")
            self.assertIn("union traces, exceptions", a["query"], "errors logged with a throwable land in exceptions")
            self.assertIn(logger, a["query"])
            self.assertIn('(itemType == "exception" or severityLevel >= 3)', a["query"], "errors only, never warnings")
            self.assertIn("Owner:", a["description"])
            self.assertIn("Runbook: RB-", a["description"])
        self.assertIn("frequency", json.dumps(resources_of(t, "Microsoft.Insights/scheduledQueryRules")))

    def test_workbook(self):
        t, _ = module("main.json", "monitoring")
        (wb,) = resources_of(t, "Microsoft.Insights/workbooks")
        self.assertEqual(wb["kind"], "shared")
        text = json.dumps(t)
        for needle in ("Notebook/1.0", "/v1/sync/batch", "aron.analytics.worker"):
            self.assertIn(needle, text)
        src = (ROOT / "infra" / "modules" / "monitoring.bicep").read_text(encoding="utf-8")
        fn = src[src.index("func kql("):src.index("var workbookItems")]
        content = fn[fn.index("content: {"):]
        self.assertRegex(content, r"(?m)^    showAnnotations: true$", "a root flag of content, not inside chartSettings")
        self.assertNotIn("chartSettings", fn)

    def _marker(self, az_exit, kind=None):
        import subprocess
        import tempfile
        with tempfile.TemporaryDirectory() as d:
            log = Path(d) / "az.log"
            (Path(d) / "az").write_text(f'#!/usr/bin/env bash\nprintf "%s\\n" "$@" > "{log}"\nexit {az_exit}\n')
            (Path(d) / "az").chmod(0o755)
            env = dict(os.environ, PATH=f"{d}:{os.environ['PATH']}")
            r = subprocess.run(["bash", "infra/scripts/release-marker.sh", "/subscriptions/s/resourceGroups/rg-aron-dev",
                                "dev", "c992c9cf8f6f1c1ce3983606e54b091593896bd0", "https://x/runs/1", *([kind] if kind else [])],
                               env=env, capture_output=True, text=True, cwd=ROOT)
            return r, log.read_text().splitlines()

    def test_release_marker_request(self):
        r, args = self._marker(0)
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(args[:4], ["rest", "--method", "put", "--uri"])
        self.assertEqual(args[4], "/subscriptions/s/resourceGroups/rg-aron-dev/providers/Microsoft.Insights/components/"
                                  "appi-aron-dev/Annotations?api-version=2015-05-01")
        body = json.loads(args[args.index("--body") + 1])
        self.assertEqual(body["Category"], "Deployment", "other categories do not show in the portal (Learn)")
        self.assertEqual(body["AnnotationName"], "deploy c992c9c")
        self.assertRegex(body["EventTime"], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ$")
        self.assertEqual(json.loads(body["Properties"])["Commit"], "c992c9cf8f6f1c1ce3983606e54b091593896bd0")
        _, args = self._marker(0, "rollback")
        self.assertEqual(json.loads(args[args.index("--body") + 1])["AnnotationName"], "rollback c992c9c")

    def test_release_marker_records_the_server_tag_or_the_commit(self):
        # docs/30 s2a: a deploy is traceable to a tag. The marker stores Release = the server-vX.Y.Z tag, or the commit when there is none.
        import subprocess
        import tempfile
        sha = "c992c9cf8f6f1c1ce3983606e54b091593896bd0"

        def body(release):
            with tempfile.TemporaryDirectory() as d:
                log = Path(d) / "az.log"
                (Path(d) / "az").write_text(f'#!/usr/bin/env bash\nprintf "%s\\n" "$@" > "{log}"\n')
                (Path(d) / "az").chmod(0o755)
                env = dict(os.environ, PATH=d + os.pathsep + os.environ["PATH"])
                env.pop("ARON_RELEASE", None)
                if release is not None:
                    env["ARON_RELEASE"] = release
                r = subprocess.run(["bash", "infra/scripts/release-marker.sh", "/subscriptions/s/resourceGroups/rg-aron-final", "final", sha, "https://x/runs/1"],
                                   env=env, capture_output=True, text=True, cwd=ROOT)
                self.assertEqual(r.returncode, 0, r.stderr)
                args = log.read_text().splitlines()
                return json.loads(args[args.index("--body") + 1])
        tagged = body("server-v1.2.3")
        self.assertEqual(tagged["AnnotationName"], "deploy server-v1.2.3 (c992c9c)")
        self.assertEqual(json.loads(tagged["Properties"])["Release"], "server-v1.2.3")
        self.assertEqual(json.loads(tagged["Properties"])["Commit"], sha)
        for untagged in (None, "", sha, "app-v1.0.0", "server-v1.2", "server-v1.2.3; rm -rf /"):
            b = body(untagged)
            self.assertEqual(b["AnnotationName"], "deploy c992c9c", repr(untagged))
            self.assertEqual(json.loads(b["Properties"])["Release"], sha, "no tag: the commit is the release identity")
        d = (WORKFLOWS / "deploy.yml").read_text(encoding="utf-8")
        self.assertIn("ARON_RELEASE: ${{ steps.release.outputs.release }}", d)

    def test_release_marker_never_fails_the_deploy(self):
        r, _ = self._marker(1)
        self.assertEqual(r.returncode, 0)
        self.assertIn("::warning::release marker not written", r.stdout)
        src = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        call = src.index("infra/scripts/release-marker.sh")
        self.assertLess(src.index('infra/scripts/smoke.sh "$API_HOST"'), call, "only after the health gate passed")
        self.assertIn('|| echo "::warning::release marker step failed"', src[call:call + 400])


class SliceSmoke(unittest.TestCase):
    """Lead request 2026-10-07: the SR slice proof after a dev deploy (infra/scripts/slice-smoke.py), run here against a
    local stub of the API: it must pass on a correct server, fail on a server that doubles a re-uploaded sale, void
    its sale on the way out, and never print the password or the token."""

    PW, TOKEN = "seed-pw-Never-Printed-1", "tok-Never-Printed-2"

    def setUp(self):
        import subprocess, tempfile
        self.keydir = tempfile.TemporaryDirectory(); self.addCleanup(self.keydir.cleanup)
        self.key = os.path.join(self.keydir.name, "key.pem"); self.pub = os.path.join(self.keydir.name, "pub.pem")
        subprocess.run(["openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256", "-out", self.key], check=True, capture_output=True)
        subprocess.run(["openssl", "ec", "-in", self.key, "-pubout", "-out", self.pub], check=True, capture_output=True)

    def verify(self, proof, message):
        """Raw r||s base64url -> DER, then openssl verify with the public key (what the backend does with JCA)."""
        import base64, subprocess, tempfile
        try:
            raw = base64.urlsafe_b64decode(proof + "=" * (-len(proof) % 4))
        except ValueError:
            return False
        if len(raw) != 64:
            return False
        def der_int(b):
            b = b.lstrip(b"\0") or b"\0"
            if b[0] & 0x80:
                b = b"\0" + b
            return b"\x02" + bytes([len(b)]) + b
        body = der_int(raw[:32]) + der_int(raw[32:])
        with tempfile.NamedTemporaryFile() as sig, tempfile.NamedTemporaryFile() as msg:
            sig.write(b"\x30" + bytes([len(body)]) + body); sig.flush(); msg.write(message.encode()); msg.flush()
            r = subprocess.run(["openssl", "dgst", "-sha256", "-verify", self.pub, "-signature", sig.name, msg.name], capture_output=True)
        return r.returncode == 0

    def serve(self, doubles=False, memo_read=True, totals_off=0, selling_today=True, today_selling_day=True):
        import gzip as gz, http.server, threading
        from urllib.parse import urlparse, parse_qs
        state = {"records": {}, "batches": {}, "memos": {}, "voided": set(), "calls": []}
        test = self

        def totals(day):
            live = [m for m in state["memos"].values() if m["client_uuid"] not in state["voided"]]
            return {"business_date": day, "as_of": "x",
                    "by_type": {"memo": {"accepted": len(state["memos"]), "rejected": 0, "quarantined": 0}},
                    "money": {"active_memo_count": len(live), "gross_mtk": sum(m["payload"]["gross_mtk"] for m in live)}}

        class H(http.server.BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def reply(self, code, body):
                raw = json.dumps(body).encode()
                self.send_response(code); self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw))); self.end_headers(); self.wfile.write(raw)

            def authed(self):
                return self.headers.get("Authorization") == "Bearer " + test.TOKEN

            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                raw_gz = body
                if self.headers.get("Content-Encoding") == "gzip":
                    body = gz.decompress(body)
                b = json.loads(body)
                path = urlparse(self.path).path
                state["calls"].append(path)
                if path == "/v1/auth/login":
                    ok = b == {"username": "smoke1", "password": test.PW, "client": "app_sr",
                               "device_uuid": "00000000-0000-4000-8000-000000000001"}
                    return self.reply(200, {"status": "ok", "access_token": test.TOKEN, "device": {"device_id": 1, "bind_ordinal": 0, "memo_seq_block_size": 500}}) if ok else self.reply(401, {"code": "bad"})
                if path == "/v1/sync/batch" and self.authed():
                    # As SyncApi: a device with a key must sign the gzip bytes (raw r||s ES256, base64url).
                    proof = self.headers.get("X-Device-Proof")
                    if not proof or not test.verify(proof, "\n".join(["aron-proof-v1", "batch", b["device_uuid"],
                                                                        hashlib.sha256(raw_gz).hexdigest(), b["batch_uuid"],
                                                                        self.headers.get("X-Batch-Attempt", "1")])):
                        return self.reply(401, {"code": "ERR_DEVICE_PROOF_INVALID"})
                    envelope = {"type", "client_uuid", "family_uuid", "rank", "schema_version", "business_date", "captured_at",
                                "route_id", "bundle_version", "config_version", "payload"}
                    for r in b["records"]:
                        if not envelope <= r.keys() or (r["type"] == "memo" and not re.fullmatch(
                                r"[a-z][a-z0-9]{2,31}-\d{6}-\d{3,4}", r["payload"]["memo_no"])):
                            return self.reply(400, {"code": "ERR_VALIDATION"})
                    if b["batch_uuid"] in state["batches"]:
                        return self.reply(200, {**state["batches"][b["batch_uuid"]], "replayed": True})
                    acks = []
                    for r in b["records"]:
                        dup = r["client_uuid"] in state["records"] and not doubles
                        if not dup:
                            state["records"][r["client_uuid"] + ("x" if r["client_uuid"] in state["records"] else "")] = r
                            if r["type"] == "memo":
                                key = r["client_uuid"] + str(len(state["memos"]))
                                state["memos"][key] = r
                            if r["type"] == "memo_void":
                                state["voided"].add(r["payload"]["memo_client_uuid"])
                        acks.append({"client_uuid": r["client_uuid"], "type": r["type"], "status": "duplicate" if dup else "accepted"})
                    resp = {"batch_uuid": b["batch_uuid"], "replayed": False, "acks": acks,
                            "server_totals": [totals(b["records"][0]["business_date"])]}
                    state["batches"][b["batch_uuid"]] = resp
                    return self.reply(200, resp)
                return self.reply(401, {"code": "unauthorized"})

            def do_GET(self):
                u = urlparse(self.path); q = parse_qs(u.query)
                state["calls"].append(u.path)
                if not self.authed():
                    return self.reply(401, {"code": "unauthorized"})
                memos = [m for m in state["memos"].values() if m["client_uuid"] not in state["voided"]]
                if u.path == "/v1/sync/bundle":
                    # As BundleService: today, or a pre-fetch up to the next working day (here: tomorrow); never the past.
                    today = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=6))).date()
                    ahead = (datetime.date.fromisoformat(q["for"][0]) - today).days
                    if ahead < 0 or ahead > 1:
                        return self.reply(400, {"code": "ERR_VALIDATION"})
                    return self.reply(200, {
                        "meta": {"bundle_version": q["for"][0] + ":1", "config_version": 7},
                        # today's calendar entry decides whether it is a selling day (as DayPlan.isSellingDay)
                        "calendar": {"weekend_days": [5], "entries": [{"date": today.isoformat(), "selling_day": today_selling_day,
                                                                       "kind": "holiday", "scope_type": "global", "scope_id": 0}]},
                        "products": {"skus": [{"id": 5, "code": "GL-20", "status": "active", "base_unit": "stick"}]},
                        "prices": [{"sku_id": 5, "price_type": "outlet", "amount_mtk": 14500, "per_base_qty": 1, "valid_from": "2026-01-01"}],
                        "routes": [{"route_id": 3, "route": {"code": "GUL-SR-2"}, "planned_today": selling_today or ahead == 1, "sales_plan_sku_ids": [5],
                                    "outlets": [{"outlet_id": 8, "code": "MIR-D-001", "lat": 23.8, "lng": 90.3, "status": "active", "radius_m": 100, "max_accuracy_m": 100},
                                                {"outlet_id": 9, "code": "SMOKE-SR-001", "lat": 23.8, "lng": 90.3, "status": "active", "radius_m": 100, "max_accuracy_m": 100}]}]})
                if u.path == "/v1/app/home":
                    return self.reply(200, {"kpis": {"active_memo_count": len(memos), "gross_mtk": sum(m["payload"]["gross_mtk"] for m in memos)}})
                if u.path == "/v1/sync/totals":
                    t = totals(q["business_date"][0]); t["money"]["gross_mtk"] += totals_off
                    return self.reply(200, {"totals": t, "day_states": [], "supervisor_day": None})
                if u.path == "/v1/memos" and memo_read:
                    return self.reply(200, {"next_cursor": None, "items": [
                        {"memo_client_uuid": m["client_uuid"], "memo_no": m["payload"]["memo_no"], "status": "active",
                         "totals": {k: m["payload"][k] for k in ("gross_mtk", "net_mtk", "paid_mtk", "due_mtk")}}
                        for m in memos if m["payload"]["memo_no"] == q["memo_no"][0]]})
                return self.reply(404, {"code": "not_found"})

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), H)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        self.addCleanup(srv.shutdown)
        return srv, state

    def run_smoke(self, srv):
        import subprocess, tempfile
        with tempfile.NamedTemporaryFile("r", suffix=".md") as summary:
            env = dict(os.environ, SLICE_API_HOST=f"127.0.0.1:{srv.server_address[1]}", SLICE_SCHEME="http",
                       SLICE_PASSWORD=self.PW, SLICE_DEVICE_KEY=self.key, SLICE_TILE_WAIT_S="2", SLICE_TILE_POLL_S="0.2", GITHUB_STEP_SUMMARY=summary.name)
            r = subprocess.run([sys.executable, str(ROOT / "infra" / "scripts" / "slice-smoke.py")], env=env,
                               capture_output=True, text=True, timeout=60)
            out = r.stdout + r.stderr + summary.read()
        self.assertNotIn(self.PW, out, "the password is never printed")
        self.assertNotIn(self.TOKEN, out, "the token is never printed")
        return r.returncode, out

    def test_passes_on_a_correct_server_and_voids_its_sale(self):
        srv, state = self.serve()
        rc, out = self.run_smoke(srv)
        self.assertEqual(rc, 0, out)
        for line in ("PASS 4 sale uploaded", "PASS 5 re-upload acked duplicate", "PASS 6 batch replay",
                     "PASS 7 server count unchanged by the re-upload: (1, 1, 145000) -> (1, 1, 145000)",
                     "PASS 7b GET /v1/sync/totals agrees: (1, 1, 145000)", "PASS 8 memo read",
                     "PASS 9 dashboard tile shows the sale",
                     "PASS 10 cleanup: sale voided", "### SR slice smoke: PASSED"):
            self.assertIn(line, out)
        (memo,) = state["memos"].values()
        self.assertIn(memo["client_uuid"], state["voided"], "the smoke sale is voided")
        self.assertRegex(memo["payload"]["memo_no"], r"^smoke1-\d{6}-\d{4}$")
        self.assertTrue(5001 <= int(memo["payload"]["memo_no"].rsplit("-", 1)[1]) <= 5999, "s7.5 rule: the bound ordinal 0's overflow 5001..5999")
        self.assertEqual(memo["payload"]["outlet_id"], 9, "the smoke's own outlet, never a tester's")

    def test_a_non_selling_day_is_skipped_and_names_the_next_selling_days_route(self):
        srv, state = self.serve(selling_today=False, today_selling_day=False)
        rc, out = self.run_smoke(srv)
        self.assertEqual(rc, 3, out)
        self.assertRegex(out, r"SKIP 2b route, outlet, SKU: \d{4}-\d{2}-\d{2} is not a selling day \(bundle calendar\) and no route "
                              r"is planned; steps 3-10 not run; next selling day \d{4}-\d{2}-\d{2}: route GUL-SR-2 \(3\), "
                              r"outlet SMOKE-SR-001 \(9\), sku GL-20")
        self.assertIn("| 2b route, outlet, SKU | skip |", out)
        self.assertEqual(state["calls"].count("/v1/sync/bundle"), 2, "today, then the next selling day (pre-fetch only)")
        self.assertNotIn("/v1/sync/batch", state["calls"], "nothing is sold on a day without a selling route")
        self.assertIn("### SR slice smoke: SKIPPED", out)

    def test_a_selling_day_without_a_planned_route_still_fails(self):
        srv, state = self.serve(selling_today=False, today_selling_day=True)
        rc, out = self.run_smoke(srv)
        self.assertEqual(rc, 1, out)
        self.assertRegex(out, r"FAIL 2b route, outlet, SKU: no planned route with a smoke outlet .*; next selling day "
                              r"\d{4}-\d{2}-\d{2}: route GUL-SR-2")
        self.assertNotIn("/v1/sync/batch", state["calls"])
        self.assertIn("### SR slice smoke: FAILED", out)

    def test_fails_when_a_re_upload_doubles_the_sale(self):
        srv, state = self.serve(doubles=True)
        rc, out = self.run_smoke(srv)
        self.assertEqual(rc, 1, out)
        self.assertIn("FAIL 5 re-upload acked duplicate", out)
        self.assertIn("### SR slice smoke: FAILED", out)
        self.assertIn("PASS 10 cleanup: sale voided", out, "a failed later step still voids the smoke sale")
        self.assertTrue(state["voided"])

    def test_fails_when_the_totals_endpoint_disagrees_with_the_batch_answers(self):
        srv, state = self.serve(totals_off=1)
        rc, out = self.run_smoke(srv)
        self.assertEqual(rc, 1, out)
        self.assertIn("FAIL 7b GET /v1/sync/totals agrees: (1, 1, 145001)", out)
        self.assertIn("PASS 10 cleanup: sale voided", out)

    def test_fails_when_the_memo_read_is_not_served(self):
        srv, state = self.serve(memo_read=False)
        rc, out = self.run_smoke(srv)
        self.assertEqual(rc, 1, out)
        self.assertIn("FAIL 8 memo read: HTTP 404", out)
        self.assertIn("PASS 10 cleanup: sale voided", out)

    def test_print_jwk_gives_the_public_half_and_its_rfc7638_thumbprint(self):
        import base64, hashlib, subprocess
        r = subprocess.run([sys.executable, str(ROOT / "infra" / "scripts" / "slice-smoke.py"), "--print-jwk", self.key],
                           capture_output=True, text=True, check=True)
        out = json.loads(r.stdout)
        jwk = out["jwk"]
        self.assertEqual((jwk["kty"], jwk["crv"]), ("EC", "P-256"))
        self.assertNotIn("d", jwk, "never the private scalar")
        self.assertEqual(len(base64.urlsafe_b64decode(jwk["x"] + "=")), 32)
        canon = json.dumps({"crv": "P-256", "kty": "EC", "x": jwk["x"], "y": jwk["y"]}, separators=(",", ":"))
        self.assertEqual(out["thumbprint"], base64.urlsafe_b64encode(hashlib.sha256(canon.encode()).digest()).rstrip(b"=").decode())
        run = (ROOT / "infra" / "scripts" / "devseed-run.sh").read_text(encoding="utf-8")
        self.assertIn("AND public_key_thumbprint IN ('seed-dev-device-0001', :'tp')", run, "never replaces another real key")

    def test_wired_after_the_health_gate_for_dev_only(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertLess(d.index('infra/scripts/smoke.sh "$API_HOST"'), d.rindex("python3 infra/scripts/slice-smoke.py || slice_rc=$?"))
        smoke = d[d.rindex("python3 infra/scripts/slice-smoke.py || slice_rc=$?"):]
        self.assertLess(smoke.index('elif [ "$slice_rc" -eq 3 ]; then'), smoke.index('slice_result="SKIPPED (not a selling day'),
                        "exit 3 (not a selling day) is SKIPPED, never FAILED")
        tail = d[d.rindex('summary "| SR slice smoke | ${slice_result} |"'):]
        self.assertIn('if [[ "$slice_result" == FAILED* ]]; then', tail, "a FAILED smoke turns the job red, after the summary (lead P1 2026-10-24)")
        self.assertIn("exit 1", tail[tail.index('if [[ "$slice_result" == FAILED* ]]'):])
        self.assertLess(d.index('DBLOGINS_JOB="$(az deployment'), d.index("publish aron-devseed build_devseed"))
        self.assertLess(d.index("publish aron-devseed build_devseed"), d.index('guard_newer_live "before the apps"'))
        self.assertIn("grep -qx 'param devSeed = true' \"infra/params/${PROFILE}.apps.bicepparam\"", d, "a committed switch")
        self.assertIn('rm -f "$ctx"/04_*.sql', d, "the global dev relaxations stay off (lead)")
        self.assertIn("param devSeed = true\n", (ROOT / "infra/params/dev.apps.bicepparam").read_text(encoding="utf-8"))
        for f in ("dev-lite", "stage", "prod"):
            self.assertNotIn("param devSeed = true", (ROOT / f"infra/params/{f}.apps.bicepparam").read_text(encoding="utf-8"), f)
        self.assertNotIn("ARON_DEV_SEED", (WORKFLOWS / "deploy.yml").read_text(encoding="utf-8"), "no repository variable")
        sql = (ROOT / "infra/sql/devseed-smoke-outlet.sql").read_text(encoding="utf-8")
        self.assertIn("'SMOKE-SR-001'", sql)
        self.assertNotIn("cfg_value", sql)
        # Device day (lead): a published release per flavour so enrolment tokens can be minted, dev seed image only
        # (inside build_devseed, which runs only with devSeed = true; stage/prod have no devSeed), never a gate change.
        rel = (ROOT / "infra/sql/devseed-app-release.sql").read_text(encoding="utf-8")
        build = d[d.index("build_devseed() {"):d.index("publish aron-devseed build_devseed")]
        self.assertIn('cp infra/sql/devseed-app-release.sql "$ctx/09b_dev_app_release.sql"', build)
        self.assertEqual(d.count("devseed-app-release.sql"), 1, "loaded by the dev seed image only")
        self.assertIn("'published'", rel)
        self.assertIn("ON CONFLICT (flavour, version_code, abi) DO NOTHING", rel, "idempotent")
        self.assertEqual(sorted(re.findall(r"\('(sr|amo|tso)',\s+'[0-9a-f]{64}'\)", rel)), ["amo", "sr", "tso"])
        self.assertNotRegex(rel, r"require_enrolled|require_integrity|lockdown|cfg_value", "no gate or config change")
        check = rel[rel.index("DO $$"):]
        self.assertIn("ARRAY['sr', 'amo', 'tso']", check, "the seed fails unless every flavour has a published release")
        self.assertIn("RAISE EXCEPTION", check)
        self.assertIn("decode('468d9b4eccb776e9f40e20e20aaf0f14627e2316e901d53af3fc9aa4e393a4fb', 'hex')", check)
        # N-027 gate: the smoke device is recorded as enrolled (single-use dev token) only when it carries the real
        # Key Vault key; nothing else is touched.
        run = (ROOT / "infra/scripts/devseed-run.sh").read_text(encoding="utf-8")
        enrol = run[run.index("WITH dev AS ("):run.index("UPDATE app.device d SET enrolment_token_id")]
        self.assertIn("public_key_thumbprint = :'tp' AND enrolment_token_id IS NULL", enrol)
        self.assertIn("'dev', 1, 1,", enrol, "dev level, max one use, already used")
        self.assertNotRegex(run, r"require_enrolled|require_integrity|cfg_value", "no gate or config change")
        self.assertIn('echo "::add-mask::${slice_pw}"', d)
        self.assertIn('( publish aron-devseed build_devseed', d, "a failed seed image never stops the deploy")
        for f in ("stage", "prod"):
            self.assertIs(params(f"{f}.apps.parameters.json").get("devSeed", False), False, f)
        job = load("apps.json")["resources"]["dblogins"]
        self.assertIn("seed-pw", json.dumps(job["properties"]["configuration"]["secrets"]))
        self.assertIn("parameters('devSeed')", json.dumps(job["properties"]["configuration"]["secrets"]))
        run = (ROOT / "infra" / "scripts" / "devseed-run.sh").read_text(encoding="utf-8")
        self.assertIn('printf \'%s\' "$ARON_SEED_PASSWORD" | argon2', run, "the password reaches argon2 on stdin only")
        self.assertIn("\\getenv h ARON_SEED_HASH", run)
        self.assertIn("-id -t 2 -k 19456 -p 1", run, "the backend's Argon2id parameters")


class WorkerCheck(unittest.TestCase):
    """Lead 2026-10-07: the worker (no HTTP endpoint) is proven up after a deploy: this build's image, a replica Running
    with 0 restarts, still so after the hold (infra/scripts/worker-check.sh, with a fake az)."""

    IMG = "cr.example/aron-backend@sha256:" + "a" * 64

    def run_check(self, image, first, second):
        import subprocess, tempfile
        with tempfile.TemporaryDirectory() as t:
            t = Path(t)
            (t / "first.json").write_text(json.dumps(first)); (t / "second.json").write_text(json.dumps(second))
            (t / "az").write_text(f"""#!/usr/bin/env bash
case "$*" in
  *"containerapp show"*) echo rev-2 ;;
  *"revision show"*) echo {image} ;;
  *"replica list"*) if [ -f {t}/seen ]; then cat {t}/second.json; else touch {t}/seen; cat {t}/first.json; fi ;;
  *) exit 9 ;;
esac
""")
            (t / "az").chmod(0o755)
            env = dict(os.environ, PATH=f"{t}:{os.environ['PATH']}", WORKER_TIMEOUT_S="1", WORKER_HOLD_S="0", WORKER_POLL_S="0")
            r = subprocess.run(["bash", "infra/scripts/worker-check.sh", "rg", "ca-aron-dev-worker", self.IMG],
                               env=env, capture_output=True, text=True, cwd=ROOT, timeout=60)
            return r.returncode, r.stdout + r.stderr

    @staticmethod
    def replica(state="Running", cstate="Running", restarts=0):
        return [{"name": "rep-1", "properties": {"runningState": state,
                 "containers": [{"name": "worker", "runningState": cstate, "restartCount": restarts}]}}]

    def test_running_and_staying_up_passes(self):
        rc, out = self.run_check(self.IMG, self.replica(), self.replica())
        self.assertEqual(rc, 0, out)
        self.assertIn("still running", out)

    def test_old_image_crash_loop_or_restart_fails(self):
        self.assertEqual(self.run_check("cr.example/aron-backend@sha256:" + "b" * 64, self.replica(), self.replica())[0], 1,
                         "an older revision is not this deploy's worker")
        crash = self.replica(cstate="Waiting", restarts=3)
        rc, out = self.run_check(self.IMG, crash, crash)
        self.assertEqual(rc, 1, "a crash-looping replica never passes")
        self.assertIn("no replica of rev-2 running with 0 restarts", out)
        rc, out = self.run_check(self.IMG, self.replica(), self.replica(restarts=1))
        self.assertEqual(rc, 1, "a restart during the hold is a crash loop")
        self.assertIn("did not stay up", out)

    def test_wired_after_the_health_gate(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertLess(d.index('infra/scripts/smoke.sh "$API_HOST"'), d.index("infra/scripts/worker-check.sh"))
        self.assertIn('"ca-aron-${ENV_NAME}-worker" "$BACKEND_IMAGE"', d)
        self.assertIn('summary "| Worker | ${worker_result} |"', d)
        # Blocking since its first green run: a failed check ends the deploy (die), never a warning only.
        block = d[d.index("infra/scripts/worker-check.sh"):d.index("infra/scripts/release-marker.sh")]
        self.assertIn('die "worker check failed', block)
        self.assertNotIn("::warning::worker check failed", block)


class JvmSplit(unittest.TestCase):
    """Lead 2026-10-07: :backend:app:test (about 14.5 of 26 minutes) runs in its own parallel job; every test still runs
    exactly once, and the job names are required checks on main. D-LEAD-CI-ANALYTICS-SHARD-01 (2026-10-29): the
    analytics suite runs as two complementary shards (a = a class list, b = an exclude of the same list)."""

    def test_app_tests_run_once_in_their_own_job(self):
        c = (WORKFLOWS / "ci.yml").read_text(encoding="utf-8")
        jvm = c[c.index("\n  jvm:"):c.index("\n  jvm-app:")]
        app = c[c.index("\n  jvm-app:"):c.index("\n  jvm-analytics:")]
        analytics = c[c.index("\n  jvm-analytics:"):c.index("\n  jvm-analytics-check:")]
        check = c[c.index("\n  jvm-analytics-check:"):c.index("\n  android:")]
        self.assertIn(":backend:app:build -x :backend:app:test", jvm)
        self.assertIn("run: ./gradlew --console=plain :backend:app:test", app)
        self.assertIn("name: Backend app tests", app)
        self.assertIn("if: needs.changes.outputs.jvm == 'true'", app, "runs exactly when the jvm job runs")
        self.assertIn("ARON_TEST_PG_URL", app, "its own PostgreSQL service")
        # D-QA-CI-HANG-01: :backend:analytics:test (the long pole) runs once, in its own parallel job; the 45-minute step
        # limit and the 60-minute job limit make a hang fail fast.
        self.assertIn("-x :backend:app:test -x :backend:analytics:test", jvm)
        self.assertIn("run: ./gradlew --console=plain :backend:analytics:test", analytics)
        self.assertIn("name: Backend analytics tests (${{ matrix.shard }})", analytics)
        self.assertIn("if: needs.changes.outputs.jvm == 'true'", analytics, "runs exactly when the jvm job runs")
        self.assertIn("ARON_TEST_PG_URL", analytics, "its own PostgreSQL service")
        self.assertIn("timeout-minutes: 60", jvm)
        self.assertIn("timeout-minutes: 45\n        run: >-", jvm, "the test step fails before the job does")
        # D-LEAD-CI-ANALYTICS-SHARD-01: two shards on two runners, complementary by construction (b excludes exactly the
        # list a includes), one Gradle task with no other filter, both still under the 42-minute hang guard.
        self.assertIn("matrix:\n        shard: [a, b]", analytics)
        self.assertIn("fail-fast: false", analytics, "one red shard does not hide the other's result")
        self.assertIn("ARON_ANALYTICS_SHARD: ${{ matrix.shard }}", analytics)
        self.assertEqual(analytics.count("timeout-minutes: 42"), 1, "the step guard, once (the matrix copies it)")
        self.assertIn("name: jvm-analytics-test-reports-${{ matrix.shard }}", analytics, "one artifact name a shard")
        kts = (ROOT / "backend" / "analytics" / "build.gradle.kts").read_text(encoding="utf-8")
        self.assertIn('System.getenv("ARON_ANALYTICS_SHARD")', kts)
        self.assertIn('"a" -> shardA.forEach { includeTestsMatching(it) }', kts)
        self.assertIn('"b" -> shardA.forEach { excludeTestsMatching(it) }', kts, "b is the complement of a")
        self.assertIn("else -> throw GradleException", kts, "a wrong value never runs a wrong subset")
        # The required check is the aggregator job, never a shard: a matrix job skipped by the changes filter posts one
        # skipped check under its unexpanded name, so a protection requiring "(a)" or "(b)" would wait forever on a
        # docs-, web- or android-only pull request.
        self.assertIn("name: Backend analytics tests\n", check)
        self.assertIn("needs: [changes, jvm-analytics]", check)
        self.assertIn("if: always()", check, "runs whether the shards ran, failed or were skipped")
        self.assertIn("SHARDS_RESULT: ${{ needs.jvm-analytics.result }}", check)
        self.assertIn('if [ "${CHANGES_RESULT}" != "success" ]', check, "a failed changes job is never a pass")
        self.assertIn('skipped) if [ "${JVM_CHANGED}" = "true" ]', check, "skipped counts only when nothing JVM changed")
        self.assertNotIn("${{ matrix.", check, "the aggregator has no matrix")
        gov = (ROOT / "tools" / "github-governance.ps1").read_text(encoding="utf-8")
        for name in ("'Shared, db and backend (build and tests)'", "'Backend app tests'", "'Backend analytics tests'"):
            self.assertIn(name, gov)
        for name in ("'Backend analytics tests (a)'", "'Backend analytics tests (b)'", "matrix.shard"):
            self.assertNotIn(name, gov, "a shard is never a required check (it does not report when skipped)")

    def test_every_listed_shard_class_exists(self):
        """A name in the shard-a list that matches no class is silent (the class simply runs in shard b and the balance
        drifts), so the list is checked against the declared test classes here."""
        kts = (ROOT / "backend" / "analytics" / "build.gradle.kts").read_text(encoding="utf-8")
        block = kts[kts.index("val shardA = listOf("):kts.index(').map { "com.aktcl.aron.backend.analytics.$it" }')]
        listed = re.findall(r'"([A-Za-z0-9_.]+)"', block)
        self.assertEqual(len(listed), 23, listed)
        self.assertEqual(len(set(listed)), len(listed), "no duplicate")
        declared = set()
        for f in (ROOT / "backend" / "analytics" / "src" / "test").rglob("*.kt"):
            pkg = re.search(r"(?m)^package com\.aktcl\.aron\.backend\.analytics(\.[\w.]+)?", f.read_text(encoding="utf-8"))
            sub = (pkg.group(1)[1:] + ".") if pkg and pkg.group(1) else ""
            for m in re.finditer(r"(?m)^(?:internal |private )?class (\w+Test)\b", f.read_text(encoding="utf-8")):
                declared.add(sub + m.group(1))
        self.assertGreaterEqual(len(declared), 40, declared)
        missing = sorted(set(listed) - declared)
        self.assertEqual(missing, [], f"shard-a names with no declared class: {missing}")


class LakeAndBlobRetention(unittest.TestCase):
    """Data-architecture action row 7 (review 2026-10-25 s4, findings 11 and 12; D-INFRA-LAKE-01): the lake account at
    pilot size, the exports container with its delete rule and variable, photo retention, the read-only logins."""

    def lake(self):
        tpl, call = module("main.json", "lake")
        (st,) = resources_of(tpl, "Microsoft.Storage/storageAccounts")
        return tpl, call, st

    def test_lake_account_is_pilot_sized_hns_hot_and_keyless(self):
        tpl, call, st = self.lake()
        p = st["properties"]
        self.assertEqual(st["kind"], "StorageV2")
        self.assertIs(p["isHnsEnabled"], True, "hierarchical namespace (Data Lake Gen2)")
        self.assertEqual(p["accessTier"], "Hot")
        self.assertIs(p["allowSharedKeyAccess"], False)
        self.assertIs(p["defaultToOAuthAuthentication"], True)
        self.assertIs(p["allowBlobPublicAccess"], False)
        self.assertEqual(p["minimumTlsVersion"], "TLS1_2")
        self.assertIs(p["isSftpEnabled"], False)
        self.assertIs(p["isLocalUserEnabled"], False)
        self.assertIn("'component', 'lake'", st["tags"], "reset-to-profile.sh finds the lake by this tag")
        self.assertEqual(st["sku"]["name"], "[parameters('skuName')]")
        self.assertEqual(call["skuName"]["value"], "[parameters('lakeStorageSku')]")
        allowed = load("main.json")["parameters"]["lakeStorageSku"]["allowedValues"]
        self.assertEqual(sorted(allowed), ["Standard_LRS", "Standard_ZRS"], "no geo-redundant lake")
        self.assertEqual(param_default("main.json", "lakeStorageSku"), "Standard_LRS")
        for f in ("dev", "dev-lite"):  # TEST account (docs/28): LRS, even where the docs/28 ZRS exception applies
            self.assertEqual(params(f"{f}.parameters.json")["lakeStorageSku"], "Standard_LRS", f)
        (c,) = resources_of(tpl, "Microsoft.Storage/storageAccounts/blobServices/containers")
        self.assertEqual(call["lakeContainer"]["value"], "lake")
        self.assertEqual(c["properties"]["publicAccess"], "None")
        (bs,) = resources_of(tpl, "Microsoft.Storage/storageAccounts/blobServices")
        self.assertNotIn("isVersioningEnabled", bs["properties"], "versioning is not available with HNS")
        self.assertTrue(resources_of(tpl, "Microsoft.Insights/diagnosticSettings"), "lake blob logs go to Log Analytics")
        self.assertFalse(resources_of(tpl, "Microsoft.Storage/storageAccounts/managementPolicies"),
                         "no age-based delete in the lake (archived partitions live there in the final account)")

    def test_only_the_worker_writes_the_lake(self):
        tpl, _ = module("main.json", "identities")
        lake_grants = [r for r in resources_of(tpl, "Microsoft.Authorization/roleAssignments")
                       if "parameters('lakeStorageName')" in r.get("scope", "")]
        self.assertEqual(len(lake_grants), 1, "exactly one role assignment on the lake account")
        (g,) = lake_grants
        self.assertIn("storageBlobDataContributor", g["properties"]["roleDefinitionId"])
        self.assertIn("variables('worker')", g["properties"]["principalId"])
        src = (ROOT / "infra" / "modules" / "identities.bicep").read_text(encoding="utf-8")
        self.assertIn("resource workerLake 'Microsoft.Authorization/roleAssignments@2022-04-01' = {\n  name: guid(lake.id, names.idWorker", src)

    def test_exports_container_and_delete_rules(self):
        tpl, call = module("main.json", "storage")
        names_ = [c["name"] for c in resources_of(tpl, "Microsoft.Storage/storageAccounts/blobServices/containers")]
        self.assertTrue(any("exportsContainer" in n for n in names_), names_)
        self.assertEqual(call["exportsContainer"]["value"], "exports")
        (pol,) = resources_of(tpl, "Microsoft.Storage/storageAccounts/managementPolicies")
        rules = {r["name"]: r["definition"] for r in pol["properties"]["policy"]["rules"]}
        defaults = {k: v.get("defaultValue") for k, v in tpl["parameters"].items()}
        self.assertNotIn("exportsDeleteDays", call, "main.bicep keeps the 7-day default")
        self.assertNotIn("photoDeleteDays", call, "main.bicep keeps the docs' figure")
        exp = rules["exports-expiry"]
        self.assertEqual(exp["filters"]["prefixMatch"], ["[format('{0}/', parameters('exportsContainer'))]"])
        self.assertEqual(exp["actions"]["baseBlob"]["delete"]["daysAfterModificationGreaterThan"], "[parameters('exportsDeleteDays')]")
        self.assertEqual(defaults["exportsDeleteDays"], 7)
        ph = rules["photos-expiry"]
        self.assertEqual(ph["filters"]["prefixMatch"], ["[format('{0}/photos/', parameters('mediaContainer'))]"],
                         "only field photos: admin assets/ and support/ bundles in the same container are not photos")
        self.assertEqual(ph["actions"]["baseBlob"]["delete"]["daysAfterModificationGreaterThan"], "[parameters('photoDeleteDays')]")
        # The figure is the docs' cfg.retention.media_days (docs/21 s4.8, docs/16 s13.1), not one chosen here.
        doc21 = (ROOT / "docs" / "21-security-privacy.md").read_text(encoding="utf-8")
        figure = int(re.search(r"`cfg\.retention\.media_days` (\d+)", doc21).group(1))
        self.assertEqual(defaults["photoDeleteDays"], figure)
        self.assertEqual(figure, 730)
        # Every other delete rule stays where it was; nothing deletes the whole media container.
        for name, d in rules.items():
            if "delete" in d["actions"]["baseBlob"]:
                self.assertNotEqual(d["filters"]["prefixMatch"], ["[format('{0}/', parameters('mediaContainer'))]"], name)
        self.assertEqual(rules["bundles-expiry"]["actions"]["baseBlob"]["delete"]["daysAfterModificationGreaterThan"], 3)
        # photos/ tier Cool then Cold (docs/18 s2.8, D-INFRA-LAKE-02); support/ is covered by support-expiry below.
        tier = rules["media-tiering"]
        self.assertEqual(tier["filters"]["prefixMatch"], ["[format('{0}/photos/', parameters('mediaContainer'))]"])
        self.assertEqual(tier["actions"]["baseBlob"]["tierToCool"]["daysAfterModificationGreaterThan"], 30)
        self.assertEqual(tier["actions"]["baseBlob"]["tierToCold"]["daysAfterModificationGreaterThan"], 90)
        # support/ bundles are deleted at the docs/21 s4.8 retention (30 days; no registry key, the parameter is the
        # single source; D-INFRA-LAKE-04); assets/ have no rule at all, so they stay Hot.
        sup = rules["support-expiry"]
        self.assertEqual(sup["filters"]["prefixMatch"], ["[format('{0}/support/', parameters('mediaContainer'))]"])
        self.assertEqual(sup["actions"]["baseBlob"], {"delete": {"daysAfterModificationGreaterThan": "[parameters('supportDeleteDays')]"}})
        self.assertNotIn("supportDeleteDays", call, "main.bicep keeps the docs' figure")
        support_days = int(re.search(r"\| Support bundles \| (\d+) days", doc21).group(1))
        self.assertEqual(defaults["supportDeleteDays"], support_days)
        self.assertEqual(support_days, 30)
        # Every rule is on, for block blobs, with at least one prefix (an empty list would cover the whole account).
        for name, d in rules.items():
            self.assertIs(pol["properties"]["policy"]["rules"][list(rules).index(name)]["enabled"], True, name)
            self.assertEqual(d["filters"]["blobTypes"], ["blockBlob"], name)
            self.assertTrue(d["filters"].get("prefixMatch"), f"{name} has no prefix: it would act on the whole account")

        def media_rest(prefix):
            """The path inside the media container a prefix starts at ('' = the whole container), or None when the
            prefix is in another container. Handles format('{0}/...', mediaContainer), a bare container parameter and
            literal prefixes ('media/...', or a prefix of the name 'media' itself)."""
            m = re.fullmatch(r"\[format\('\{0\}/(.*)', parameters\('(\w+)'\)\)\]", prefix)
            if m:
                return m.group(1) if m.group(2) == "mediaContainer" else None
            m = re.fullmatch(r"\[parameters\('(\w+)'\)\]", prefix)
            if m:
                return "" if m.group(1) == "mediaContainer" else None
            self.assertNotIn("[", prefix, f"unrecognised prefix expression {prefix}")
            container, slash, rest = prefix.partition("/")
            if not slash:
                return "" if "media".startswith(container) else None
            return rest if container == "media" else None

        # A prefix covers a path when the path starts with it, so a shorter prefix (media/s, media/a) counts too.
        for name, d in rules.items():
            for p in d["filters"]["prefixMatch"]:
                rest = media_rest(p)
                if rest is None:
                    continue
                self.assertNotEqual(rest, "", f"{name} covers the whole media container")
                self.assertFalse("assets/x".startswith(rest), f"{name} ({rest!r}) touches admin assets")
                if "support/x".startswith(rest):
                    self.assertEqual(name, "support-expiry", f"{name} ({rest!r}) also acts on support bundles")
        backend = (ROOT / "backend" / "app" / "src" / "main" / "kotlin" / "com" / "aktcl" / "aron" / "backend" / "app"
                   / "ExportWiring.kt").read_text(encoding="utf-8")
        self.assertIn('containerVar = "ARON_BLOB_CONTAINER_EXPORTS", defaultContainer = "exports"', backend)
        media = (ROOT / "backend" / "media" / "src" / "main" / "kotlin" / "com" / "aktcl" / "aron" / "backend" / "media"
                 / "MediaModule.kt").read_text(encoding="utf-8")
        self.assertIn('val path = "photos/', media, "field photos live under photos/ (the delete rule's prefix)")

    def test_app_variables(self):
        apps = load("apps.json")
        env = {app: json.dumps(apps["resources"][app]["properties"]["template"]["containers"][0]["env"]) for app in ("api", "worker")}
        for app in ("api", "worker"):  # commonEnv, inlined by the compiler; same pattern as the media container
            self.assertIn("createObject('name', 'ARON_BLOB_CONTAINER_EXPORTS', 'value', 'exports')", env[app], app)
            self.assertIn("createObject('name', 'ARON_BLOB_CONTAINER_MEDIA', 'value', 'media')", env[app], app)
        self.assertIn("'ARON_LAKE_ACCOUNT', 'value', variables('n').lakeStorage", env["worker"])
        self.assertIn("'ARON_LAKE_CONTAINER', 'value', 'lake'", env["worker"])
        self.assertIn("variables('workerLakeDbEnv')", env["worker"])
        self.assertNotIn("LAKE", env["api"], "the api never touches the lake")
        self.assertEqual(apps["variables"]["workerLakeDbEnv"],
                         "[if(variables('perApp'), createArray(createObject('name', 'ARON_LAKE_DB_URL', 'secretRef', 'db-lake-url')), createArray())]",
                         "only as lake_export; without per-app logins the export has no URL (never the admin login)")
        secrets = apps["resources"]["worker"]["properties"]["configuration"]["secrets"]
        self.assertIn("if(variables('perApp'), createArray(__bicep.kvSecret('db-lake-url', variables('secretNames').dbLakeReadUrl", secrets)
        self.assertNotIn("db-lake-url", json.dumps(apps["resources"]["api"]["properties"]["configuration"]))

    def test_read_only_logins(self):
        sql = (ROOT / "infra" / "sql" / "runtime-logins.sql").read_text(encoding="utf-8")
        for needle in ("\\getenv pw_bi ARON_PW_APP_BI", "\\getenv pw_lake ARON_PW_LAKE_EXPORT", "\\if :{?pw_bi}",
                       "\\if :{?pw_lake}", "set_config('aron.pw_app_bi', :'pw_bi', false)",
                       "set_config('aron.pw_lake_export', :'pw_lake', false)",
                       "('app_bi', 'bi_reader', true)", "('lake_export', 'bi_reader', true)",
                       "read-only logins reach more than SELECT on dw.v_*", "read-only logins may create objects in",
                       "read-only logins cannot read any dw.v_* view",
                       "read-only logins may execute SECURITY DEFINER functions", "AND f.prosecdef AND has_function_privilege"):
            self.assertIn(needle, sql)
        # The pw setting name is built from the login name; a mismatch would stop the job with "no password".
        for login in re.findall(r"\('(\w+)', '\w+', (?:true|false)\)", sql):
            self.assertIn(f"set_config('aron.pw_{login}',", sql, login)
        self.assertIn("'app_bi', 'lake_export')\n GROUP BY", sql, "the evidence table lists the new logins")
        job = load("apps.json")["resources"]["dblogins"]
        env = {e["name"]: e for e in job["properties"]["template"]["containers"][0]["env"]}
        self.assertEqual(env["ARON_PW_APP_BI"], {"name": "ARON_PW_APP_BI", "secretRef": "pw-app-bi"})
        self.assertEqual(env["ARON_PW_LAKE_EXPORT"], {"name": "ARON_PW_LAKE_EXPORT", "secretRef": "pw-lake-export"})
        secrets = job["properties"]["configuration"]["secrets"]
        self.assertIn("__bicep.kvSecret('pw-app-bi', variables('secretNames').dbPwAppBi", secrets)
        self.assertIn("__bicep.kvSecret('pw-lake-export', variables('secretNames').dbPwLakeExport", secrets)
        sh = (ROOT / "infra" / "scripts" / "db-login-secrets.sh").read_text(encoding="utf-8")
        self.assertIn("for login in app-api app-worker app-jobs app-bi lake-export; do", sh)
        self.assertIn("url aron-db-bi-read-url aron-db-read-url app_bi", sh)
        self.assertIn("url aron-db-lake-read-url aron-db-read-url lake_export", sh)
        naming = (ROOT / "infra" / "lib" / "naming.bicep").read_text(encoding="utf-8")
        for k, v in (("dbPwAppBi", "aron-db-pw-app-bi"), ("dbPwLakeExport", "aron-db-pw-lake-export"),
                     ("dbBiReadUrl", "aron-db-bi-read-url"), ("dbLakeReadUrl", "aron-db-lake-read-url")):
            self.assertIn(f"{k}: '{v}'", naming)
            self.assertIn(v, sh, f"{v} is written by db-login-secrets.sh")
        smoke = (ROOT / "infra" / "scripts" / "image-smoke.sh").read_text(encoding="utf-8")
        self.assertIn('-e "ARON_PW_APP_BI=$(pw app_bi)" -e "ARON_PW_LAKE_EXPORT=$(pw lake_export)"', smoke,
                      "CI runs the same SQL with every variable it requires")
        probe = (ROOT / "infra" / "scripts" / "dblogins-probe.sh").read_text(encoding="utf-8")
        self.assertIn('("ARON_PW_LAKE_EXPORT", "pw-lake-export")', probe)

    def reset_plan(self, photo_sku, lake_sku_live, profile):
        """Runs the decision code of reset-to-profile.sh (its embedded Python) on a fake snapshot; returns the plan."""
        import subprocess, tempfile
        src = (ROOT / "infra" / "scripts" / "reset-to-profile.sh").read_text(encoding="utf-8")
        code = src.split("<<'PY' | tee \"$snap/inventory.txt\"\n", 1)[1].split("\nPY\n", 1)[0]
        rg = "/subscriptions/0/resourceGroups/rg-aron-dev/providers"
        photo = {"id": f"{rg}/Microsoft.Storage/storageAccounts/starondevabc123", "name": "starondevabc123",
                 "sku": {"name": photo_sku}, "tags": {"project": "aron"}}
        lake = {"id": f"{rg}/Microsoft.Storage/storageAccounts/starondevlakeabc123", "name": "starondevlakeabc123",
                "sku": {"name": lake_sku_live}, "tags": {"project": "aron", "component": "lake"}}
        topic = {"id": f"{rg}/Microsoft.EventGrid/systemTopics/evgt-aron-dev-storage", "name": "evgt-aron-dev-storage",
                 "type": "Microsoft.EventGrid/systemTopics"}
        res = [dict(x, type="Microsoft.Storage/storageAccounts") for x in (photo, lake)] + [topic]
        p = params(f"{profile}.parameters.json")
        with tempfile.TemporaryDirectory() as snap:
            files = {"resources.json": {"value": res}, "postgres.json": [], "envs.json": [], "apps.json": [], "jobs.json": [],
                     "storage.json": [photo, lake],
                     "params.json": {"parametersJson": json.dumps({"parameters": {k: {"value": v} for k, v in p.items()}})}}
            for name, body in files.items():
                Path(snap, name).write_text(json.dumps(body), encoding="utf-8")
            subprocess.run([sys.executable, "-", snap, "rg-aron-dev", profile], input=code, text=True, check=True,
                           capture_output=True)
            return [l.rsplit("/", 1)[-1] for l in Path(snap, "plan.txt").read_text(encoding="utf-8").split()]

    def test_deploy_summary_names_the_logins_and_the_vault_acls(self):
        import subprocess
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        m = re.search(r'    logins="\$\(python3 -c (\'.*?\') infra/sql/runtime-logins.sql\)"', d, re.S)
        self.assertTrue(m, "deploy.sh reads the login list from runtime-logins.sql")
        code = subprocess.run(["bash", "-c", f"python3 -c {m.group(1)} infra/sql/runtime-logins.sql"], cwd=ROOT,
                              capture_output=True, text=True, check=True).stdout.strip()
        self.assertEqual(code, "5 logins: app_api, app_worker, app_jobs, app_bi, lake_export")
        self.assertIn('dblogins_result="succeeded (${logins}; memberships verified by the job; api and worker use them: ${apps_use})"', d)
        # Whether the apps actually connect as these logins: read once, before the success and failure branches.
        self.assertLess(d.index('per_app="$(az deployment group show -g "$RG" -n aron-apps-migrate'), d.index('if [ "$status" != Succeeded ]; then\n    job_logs'))
        case_line = 'case "${per_app,,}" in false) apps_use=no ;; true) apps_use=yes ;; *) apps_use=unknown ;; esac'
        self.assertIn(case_line, d)
        for value, want in (("True", "yes"), ("true", "yes"), ("False", "no"), ("false", "no"), ("", "unknown"), ("unknown", "unknown")):
            out = subprocess.run(["bash", "-c", f'set -euo pipefail; per_app="$1"; {case_line}; printf %s "$apps_use"', "_", value],
                                 capture_output=True, text=True, check=True).stdout
            self.assertEqual(out, want, repr(value))
        # Login list: as deploy.sh runs it (set -euo pipefail), one line, never stops the deploy.
        login_line = re.search(r'^    (logins="\$\(python3 -c .*? \|\| logins="login list not read")$', d, re.S | re.M).group(1)
        for sql, want in (("infra/sql/runtime-logins.sql", code), ("no/such/file.sql", "login list not read")):
            r = subprocess.run(["bash", "-c", "set -euo pipefail\n" + login_line.replace("infra/sql/runtime-logins.sql", sql)
                                + '\nprintf %s "$logins"'], cwd=ROOT, capture_output=True, text=True)
            self.assertEqual((r.returncode, r.stdout), (0, want), r.stderr)

    def test_key_vault_rows_explain_themselves(self):
        """D-INFRA-LAKE-05/06: deploys #286 and #287 printed a bare "not read". The rows come from
        infra/scripts/kv-acl-row.sh, which prints one line naming the failing step and always exits 0."""
        import base64, stat, subprocess, tempfile
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('kv_acls="$( { infra/scripts/kv-acl-row.sh acls "$RG" "$KV" 2>/dev/null || true; } | sed -n 1p)"', d)
        self.assertIn('kv_roles="$( { infra/scripts/kv-acl-row.sh roles "$RG" "$KV" 2>/dev/null || true; } | sed -n 1p)"', d)
        self.assertIn('summary "| Key Vault network ACLs | ${kv_acls:-not read: helper printed nothing} |"', d)
        self.assertIn('summary "| Deploy identity roles on the vault | ${kv_roles:-not read: helper printed nothing} |"', d)
        script = ROOT / "infra" / "scripts" / "kv-acl-row.sh"
        src = script.read_text(encoding="utf-8")
        self.assertIn('az keyvault show -g "$rg" -n "$kv" --query properties.networkAcls -o json', src, "read-only, with the group")
        self.assertIn("--query \"[?principalId=='${oid}'].roleDefinitionName\" -o tsv", src, "role names of the deploy identity only")
        self.assertIn('command -v az >/dev/null 2>&1 || { echo "not read: az not found"; exit 0; }', src)
        guid = "-".join("0" * n for n in (8, 4, 4, 4, 12))  # an id-shaped placeholder, not a real id
        long_token = "x" * 40
        b64 = lambda o: base64.urlsafe_b64encode(json.dumps(o).encode()).decode().rstrip("=")
        fake_token = ".".join((b64({"alg": "none"}), b64({"oid": "11111111-1111-1111-1111-111111111111"}), "sig"))
        with tempfile.TemporaryDirectory() as bindir:
            fake = Path(bindir, "az")
            fake.write_text("""#!/usr/bin/env bash
case "$1 $2" in
  "account show") [ -z "${FAKE_NOT_SIGNED:-}" ] || { echo "ERROR: Please run 'az login' to setup account." >&2; exit 1; }
                  echo "$FAKE_SUB" ;;
  "account get-access-token") echo "$FAKE_TOKEN" ;;
  "keyvault show") printf '%s' "${FAKE_KV_OUT:-}"; [ -z "${FAKE_KV_ERR:-}" ] || echo "$FAKE_KV_ERR" >&2; exit "${FAKE_KV_RC:-0}" ;;
  "role assignment") printf '%s' "${FAKE_ROLES:-}"; [ -z "${FAKE_ROLES_ERR:-}" ] || echo "$FAKE_ROLES_ERR" >&2; exit "${FAKE_ROLES_RC:-0}" ;;
esac
""", encoding="utf-8")
            fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

            def row(mode, rg="rg-test", kv="kv-test", **env):
                e = {**os.environ, "PATH": f"{bindir}:{os.environ['PATH']}", "FAKE_SUB": guid, "FAKE_TOKEN": fake_token, **env}
                r = subprocess.run([str(script), mode, rg, kv], capture_output=True, text=True, env=e)
                self.assertEqual(r.returncode, 0, r.stderr)
                lines = r.stdout.splitlines()
                self.assertEqual(len(lines), 1, r.stdout)
                self.assertNotIn("|", lines[0])
                self.assertNotIn("<", lines[0], "angle brackets read as HTML in the step summary")
                return lines[0]

            acl = '{"defaultAction": "Allow", "bypass": "AzureServices", "ipRules": [], "virtualNetworkRules": []}'
            self.assertEqual(row("acls", FAKE_KV_OUT=acl), "default Allow, bypass AzureServices, 0 IP rules, 0 VNet rules")
            # az prints nothing for a null query result (the likely cause of the bare "not read" on #286 and #287).
            self.assertTrue(row("acls", FAKE_KV_OUT="").startswith("none returned (networkAcls likely null on the vault"))
            self.assertTrue(row("acls", FAKE_KV_OUT="null").startswith("none returned"))
            self.assertEqual(row("acls", FAKE_KV_OUT="{not json"),
                             "not read: parse failed: JSONDecodeError: Expecting property name enclosed in double quotes: line 1 column 2 (char 1)")
            err = (f"ERROR: (AuthorizationFailed) The client '{guid}' cannot perform action "
                   f"'Microsoft.KeyVault/vaults/read' over scope '/subscriptions/{guid}/x' at https://learn.microsoft.com/azure {long_token}")
            why = row("acls", FAKE_KV_ERR=err, FAKE_KV_RC="3")
            self.assertTrue(why.startswith("not read: az keyvault show exit 3: ERROR: (AuthorizationFailed) The client '[id]' "
                                           "cannot perform action 'Microsoft.KeyVault/vaults/read' over scope '[resource]' at "
                                           "https://learn.microsoft.com/azure [masked]"), why)
            self.assertEqual(row("acls", FAKE_KV_RC="1"), "not read: az keyvault show exit 1: no error text")
            self.assertEqual(row("acls", FAKE_NOT_SIGNED="1"),
                             "not read: not signed in (az account show exit 1): ERROR: Please run 'az login' to setup account.")
            self.assertEqual(row("acls", rg=""), "not read: resource group or vault name empty")
            self.assertEqual(row("roles", FAKE_ROLES="Key Vault Secrets Officer\nContributor\nContributor\n"),
                             "Contributor, Key Vault Secrets Officer")
            self.assertEqual(row("roles", FAKE_ROLES=""), "none")
            self.assertEqual(row("roles", FAKE_ROLES_ERR="ERROR: forbidden", FAKE_ROLES_RC="2"),
                             "not read: az role assignment list exit 2: ERROR: forbidden")
            self.assertEqual(row("bogus"), "not read: unknown mode 'bogus'")
            # The deploy identity cannot be read (a token without an oid, or not a JWT): the exception, not "Traceback".
            self.assertEqual(row("roles", FAKE_TOKEN=".".join((b64({"alg": "none"}), b64({"sub": "x"}), "sig"))),
                             "not read: deploy identity unknown (exit 1): KeyError: 'oid'")
            bad = row("roles", FAKE_TOKEN="not-a-jwt")
            self.assertTrue(bad.startswith("not read: deploy identity unknown (exit 1): "), bad)
            self.assertNotIn("Traceback", bad)
            # No az at all: a PATH with only the tools the script needs (a runner has a real az in /usr/bin).
            import shutil
            with tempfile.TemporaryDirectory() as tools:
                for t in ("bash", "env", "python3", "grep", "sed", "cut", "sort", "paste", "mktemp", "rm", "dirname", "cat", "tac"):
                    Path(tools, t).symlink_to(shutil.which(t))
                r = subprocess.run([str(script), "acls", "rg-test", "kv-test"], capture_output=True, text=True,
                                   env={"PATH": tools, "HOME": os.environ.get("HOME", "/tmp")})
                self.assertEqual((r.returncode, r.stdout), (0, "not read: az not found\n"), r.stderr)
            self.assertEqual(row("acls", TMPDIR="/nonexistent/aron", FAKE_KV_OUT=acl), "not read: no temp directory")

    def test_reset_compares_the_lake_with_its_own_sku(self):
        # dev (photo ZRS under the docs/28 exception, lake LRS): nothing to replace.
        self.assertEqual(self.reset_plan("Standard_ZRS", "Standard_LRS", "dev"), [])
        # dev-lite (photo LRS): the ZRS photo account and its topic go; the LRS lake stays.
        self.assertEqual(sorted(self.reset_plan("Standard_ZRS", "Standard_LRS", "dev-lite")),
                         ["evgt-aron-dev-storage", "starondevabc123"])
        # A lake created ZRS by mistake is replaced on its own, without touching the photo account's topic.
        self.assertEqual(self.reset_plan("Standard_ZRS", "Standard_ZRS", "dev"), ["starondevlakeabc123"])
        tpl, _ = module("main.json", "storage")
        (st,) = resources_of(tpl, "Microsoft.Storage/storageAccounts")
        self.assertNotIn("component", json.dumps(st.get("tags")), "the photo account is never tagged as the lake")



class DirectUrlConsumers(unittest.TestCase):
    """The direct database URL is read by pgjdbc AND by psql (the dblogins/seed job and the scripts strip 'jdbc:'), so its
    query string may carry only parameters both accept (D-INFRA-DIRECT-URL-KEEPALIVE-02; deploy #313 failed on tcpKeepAlive)."""

    LIBPQ_AND_PGJDBC = {"sslmode", "user", "password"}

    def _params(self, name):
        kv = (ROOT / "infra" / "modules" / "keyvault.bicep").read_text(encoding="utf-8")
        m = re.search(r"^var %s = '([^']*)'" % name, kv, re.M)
        self.assertIsNotNone(m, f"{name} is defined as a single-quoted Bicep string")
        return [p.split("=", 1)[0] for p in m.group(1).split("&") if p]

    def test_direct_url_parameters_are_accepted_by_both_pgjdbc_and_psql(self):
        keys = self._params("directParams")
        self.assertEqual(set(keys), self.LIBPQ_AND_PGJDBC, f"directParams keys {keys}: pgjdbc-only options break psql")
        self.assertEqual(len(keys), len(set(keys)), "no duplicate parameter")

    def test_psql_consumers_strip_the_jdbc_prefix_and_use_the_direct_url(self):
        apps = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn('exec psql "\\${ARON_DB_URL#jdbc:}"', apps, "the dblogins job hands the direct URL to psql")
        for script in ("infra/scripts/devseed-run.sh", "infra/scripts/drill.sh", "tools/data/devload_job.py"):
            self.assertIn("#jdbc:", (ROOT / script).read_text(encoding="utf-8"), f"{script} strips jdbc: for psql")
        # The pooled URL keeps prepareThreshold=0 (PgBouncer transaction mode) and is never handed to psql.
        self.assertIn("prepareThreshold", self._params("pooledParams"))


class FinalAccountStage(unittest.TestCase):
    """D-FINAL-INFRA-02..05: `stage` wired end to end, nothing deploys to stage or prod outside the final account, dev unchanged."""

    def deploy_sh(self):
        return (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8").replace("\r\n", "\n")

    def wf(self, name):
        return (WORKFLOWS / name).read_text(encoding="utf-8")

    def test_deploy_script_refuses_stage_and_prod_without_the_final_account_switch(self):
        d = self.deploy_sh()
        self.assertIn('stage|stage-lite|prod) [ "${ARON_FINAL_ACCOUNT:-}" = true ] || die', d)
        # before anything touches Azure (the first `az` call is the freeze check's group lookup)
        self.assertLess(d.index('stage|stage-lite|prod) [ "${ARON_FINAL_ACCOUNT:-}" = true ]'), d.index("az group show"))
        import subprocess
        for prof, final, want in (("stage-lite", "", 1), ("stage", "", 1), ("prod", "false", 1), ("stage", "true", None), ("bogus", "true", 1)):
            r = subprocess.run(["bash", str(ROOT / "infra" / "deploy.sh"), prof],
                               env={k: v for k, v in dict(os.environ, ARON_FINAL_ACCOUNT=final).items() if k not in ("AZURE_RESOURCE_GROUP",)},
                               capture_output=True, text=True, cwd=ROOT, timeout=60)
            out = r.stdout + r.stderr
            if want == 1:
                self.assertEqual(r.returncode, 1, f"{prof} final={final!r}: {out}")
                self.assertTrue("final Azure account" in out or "profile must be" in out, out)
            else:  # past the switch it stops at the next requirement (the resource group), proving the switch let it by
                self.assertIn("AZURE_RESOURCE_GROUP", out, out)

    def test_stage_names_follow_the_environment_not_the_profile_suffix(self):
        d = self.deploy_sh()
        self.assertIn('ENV_NAME="${PROFILE%-lite}"', d)
        self.assertIn('ARON_DEV_SEED="$([[ "$PROFILE" == dev* ]]', d, "the dev seed never reaches stage or prod")
        for f in ("stage", "prod"):
            self.assertNotIn("param devSeed = true", (ROOT / "infra" / "params" / f"{f}.apps.bicepparam").read_text(encoding="utf-8"))

    def test_the_backend_sees_only_dev_or_prod_as_its_environment(self):
        # Settings.kt allows dev and prod only; stage is prod-shaped, so it runs with prod semantics (B13.2 row 35).
        apps = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn("var serverEnv = environmentName == 'dev' ? 'dev' : 'prod'", apps)
        self.assertEqual(apps.count("{ name: 'ARON_ENV', value: serverEnv }"), 5, "api and worker (common), migrate, web, apsis loader, ops runner (D-REAL-ACCOUNTS-13)")
        self.assertNotIn("{ name: 'ARON_ENV', value: environmentName }", apps)
        text = json.dumps(load("apps.json"))
        self.assertIn("variables('serverEnv')", text)
        self.assertEqual(load("apps.json")["variables"]["serverEnv"], "[if(equals(parameters('environmentName'), 'dev'), 'dev', 'prod')]")
        for f in ("dev", "dev-lite", "stage", "prod"):
            self.assertEqual(params(f"{f}.apps.parameters.json")["environmentName"], "dev" if f.startswith("dev") else f)

    def test_deploy_workflow_guards_stage_and_prod_before_any_azure_sign_in(self):
        d = self.wf("deploy.yml")
        step = d[d.index("- name: Deploy only from the integration branch"):d.index("- name: Check the Azure secrets")]
        self.assertIn('if [[ "${ENV_NAME}" == stage* ]] || [ "${ENV_NAME}" = prod ]; then', step, "stage-lite is guarded like stage, never azure-dev")
        self.assertIn('elif [[ "${ENV_NAME}" == stage* ]]; then', step)
        self.assertIn("Deploy to ${{ inputs.environment == 'stage-lite' && 'stage' || inputs.environment || 'final' }}", d, "promote-prod finds the soak job")
        self.assertIn('[ "${FINAL}" = "true" ] ||', step.split('if [ "${ENV_NAME}" = prod ]; then')[0], "final account first")
        self.assertIn('gh_env="azure-${ENV_NAME%-lite}"', step)
        self.assertIn('select(.type == "required_reviewers")', step, "an environment without a required reviewer is refused")
        self.assertIn("refusing to deploy", step, "an unreadable environment is a refusal (fail closed)")
        self.assertIn('[ "${REF}" = "refs/heads/main" ]', step, "stage deploys what the daily gate merged into main")
        self.assertLess(d.index("- name: Deploy only from the integration branch"), d.index("azure/login@"))
        self.assertIn("  actions: read\n", d.split("\njobs:")[0], "the token may read the environment's protection rules")
        pp = self.wf("promote-prod.yml")
        self.assertIn("      actions: read\n", pp[pp.index("  deploy:"):], "a called workflow cannot exceed the caller's permissions")
        self.assertIn("ARON_FINAL_ACCOUNT: ${{ vars.ARON_FINAL_ACCOUNT }}", d, "deploy.sh refuses stage and prod itself")
        # nothing deploys stage on a push: deploy.yml has no push, schedule or workflow_run trigger at all (D-OWNER-FINAL-ONLY-01)
        self.assertNotRegex(d, r"(?m)^  (push|pull_request|pull_request_target|schedule|workflow_run):")

    def test_stage_lite_is_the_same_environment_with_a_smaller_size(self):
        lite, st = params("stage-lite.parameters.json"), params("stage.parameters.json")
        self.assertEqual(lite["environmentName"], "stage", "same names, group and GitHub environment as stage")
        self.assertEqual(params("stage-lite.apps.parameters.json")["environmentName"], "stage")
        self.assertEqual(lite["postgresSkuName"], "Standard_D2ds_v5")
        self.assertEqual(lite["postgresStorageSizeGb"], 128)
        self.assertIs(lite["postgresReadReplica"], False)
        for k in ("privateNetworking", "deployFrontDoor", "frontDoorSku", "postgresHaMode", "containerEnvZoneRedundant",
                  "vnetAddressPrefix", "privateEndpointSubnetPrefix", "frontDoorPrivateLink"):
            self.assertEqual(lite.get(k), st.get(k), f"stage-lite keeps the stage shape in {k}")
        self.assertLess(lite["budgetAmount"], st["budgetAmount"])
        self.assertEqual(params("stage-lite.apps.parameters.json")["apiMaxReplicas"], 3)
        self.assertNotIn("param devSeed = true", (ROOT / "infra" / "params" / "stage-lite.apps.bicepparam").read_text(encoding="utf-8"))

    def test_no_workflow_reaches_the_retired_test_account(self):
        # D-OWNER-FINAL-ONLY-01 (owner, 2026-12-04): the final account is the only cloud target. No workflow may name the retired
        # GitHub environment, the retired group, the dev Front Door host or its override variable, in code or in an expression.
        for wf in WORKFLOWS.glob("*.yml"):
            w = self.wf(wf.name)
            code = "\n".join(ln for ln in w.splitlines() if not ln.lstrip().startswith("#"))
            for needle in ("azure-dev", "rg-aron-dev", "azurefd.net", "ARON_DEV_API_BASE_URL", "fde-aron-dev"):
                self.assertNotIn(needle, code, f"{wf.name} still depends on the retired test account: {needle}")
            for env_name in re.findall(r"(?m)^\s+environment: (.+)$", code):
                if "${{" in env_name:
                    self.assertNotIn("dev", env_name, f"{wf.name}: {env_name}")
                    self.assertIn("'azure-final'", env_name, f"{wf.name}: the fall-through of an environment expression is azure-final")
                else:
                    self.assertIn(env_name.strip(), ("azure-final", "azure-throwaway", "app-release", "prod"), f"{wf.name}: {env_name}")
        # Every Azure sign-in sits in a job that names a GitHub environment, so it reads the ENVIRONMENT's AZURE_* values and never a
        # repository-level secret of the same name (those belonged to the test account and are deleted by the retirement runbook).
        for wf in WORKFLOWS.glob("*.yml"):
            w = self.wf(wf.name)
            jobs = w[w.index("\njobs:\n") + 1:]
            starts = [m.start() for m in re.finditer(r"(?m)^  [A-Za-z0-9_-]+:$", jobs)] + [len(jobs)]
            for a, b in zip(starts, starts[1:]):
                job = jobs[a:b]
                if "secrets.AZURE_" in job or "azure/login@" in job:
                    self.assertRegex(job, r"(?m)^    environment: \S", f"{wf.name} job {job.splitlines()[0].strip()} reads AZURE_* secrets without a GitHub environment")

    def test_scheduled_ops_run_against_final_behind_the_guard_and_never_wait_for_an_approval(self):
        # The cost report (read-only) and the registry purge moved to azure-final. Both pass the same guard as every final workflow
        # before the sign-in, and neither queues behind a required reviewer on a schedule (D-OWNER-FINAL-ONLY-02).
        for name in ("acr-purge.yml", "cost-report.yml"):
            w = self.wf(name)
            self.assertEqual(re.findall(r"(?m)^    environment: (.+)$", w), ["azure-final"], name)
            self.assertIn("    if: github.event_name != 'schedule' || (vars.ARON_FINAL_ACCOUNT == 'true' && vars.ARON_FINAL_REQUIRE_REVIEWER != 'true')\n", w, name)
            self.assertIn("        run: infra/scripts/final-account-guard.sh final\n", w, name)
            self.assertLess(w.index("final-account-guard.sh final"), w.index("azure/login@"), f"{name}: the guard runs before any Azure sign-in")
            self.assertIn("  actions: read\n", w.split("\njobs:")[0], f"{name}: the guard may read the environment's protection rules")
            for var in ("ARON_FINAL_ACCOUNT: ${{ vars.ARON_FINAL_ACCOUNT }}", "ARON_FINAL_REQUIRE_REVIEWER: ${{ vars.ARON_FINAL_REQUIRE_REVIEWER }}"):
                self.assertIn(var, w, name)

    def test_whatif_workflow_changes_nothing_and_is_guarded(self):
        w = self.wf("whatif.yml")
        self.assertIn("workflow_dispatch:", w)
        self.assertNotRegex(w, r"(?m)^\s*(push|pull_request|pull_request_target|workflow_run|schedule):")
        self.assertIn("az deployment group what-if", w)
        for verb in ("deployment group create", "az group create", "az tag", "containerapp", "keyvault", "secret set", "az acr", "az role", "az postgres flexible-server update", " delete"):
            self.assertNotIn(verb, w, f"whatif.yml must not run: {verb}")
        self.assertLess(w.index("final-account-guard.sh"), w.index("azure/login@"))
        self.assertNotRegex(w, r"run:\s*infra/scripts/scope-check\.sh", "scope-check's probe CREATES things; a what-if must not run it")
        self.assertIn("infra/scripts/whatif-guard.py", w)
        self.assertIn("Omits what deploy.sh prepares from live state", w)
        self.assertIn("  actions: read\n", w)
        self.assertIn("options: [final, stage, stage-lite]\n        default: final\n", w, "prod is not offered: azure-prod admits server-v* tags only; dev and dev-lite are retired")
        self.assertIn("    environment: ${{ startsWith(inputs.environment, 'stage') && 'azure-stage' || 'azure-final' }}\n", w)

    def test_guard_script_refuses_outside_the_final_account(self):
        import subprocess
        g = str(ROOT / "infra" / "scripts" / "final-account-guard.sh")
        base = {k: v for k, v in os.environ.items() if k not in ("ARON_FINAL_ACCOUNT", "GH_TOKEN", "GITHUB_TOKEN")}
        # dev and dev-lite are retired (D-OWNER-FINAL-ONLY-01): refused from every ref, with or without the switch.
        cases = [("dev", "refs/heads/claude/wonderful-thompson-k6ejnf", "", 1), ("dev", "refs/heads/lane/x", "", 1),
                 ("dev", "refs/heads/claude/wonderful-thompson-k6ejnf", "true", 1), ("dev-lite", "refs/heads/claude/wonderful-thompson-k6ejnf", "true", 1),
                 ("final", "refs/heads/claude/wonderful-thompson-k6ejnf", "", 1), ("final", "refs/heads/claude/wonderful-thompson-k6ejnf", "true", 0),
                 ("final", "refs/heads/main", "true", 1),
                 ("stage", "refs/heads/main", "", 1), ("stage-lite", "refs/heads/main", "false", 1),
                 ("prod", "refs/heads/main", "true", 1), ("app-release", "refs/tags/app-v1.0.0", "true", 1), ("bogus", "refs/heads/main", "true", 1),
                 ("stage", "refs/heads/main", "true", 1)]  # reaches the environment read, which cannot succeed here (no token): fail closed
        for prof, ref, final, want in cases:
            r = subprocess.run(["bash", g, prof], env={**base, "GITHUB_REF": ref, "GITHUB_REPOSITORY": "o/r", "ARON_FINAL_ACCOUNT": final},
                               capture_output=True, text=True, timeout=60)
            self.assertEqual(r.returncode, want, f"{prof} {ref} final={final!r}: {r.stdout}{r.stderr}")

    def test_release_app_uses_the_prod_environment_for_the_final_keys(self):
        ra = self.wf("release-app.yml")
        rel = ra[ra.index("  release:"):]
        self.assertIn("    environment: app-release\n", rel)
        self.assertNotIn("id-token", rel, "app-release has no Azure identity: the release job can never sign in to Azure")
        self.assertIn("secrets.MAPS_ANDROID_KEY", rel)
        gov = (ROOT / "tools" / "github-governance.ps1").read_text(encoding="utf-8")
        self.assertIn("name = 'app-v*'; type = 'tag'", gov, "app-release admits the app release tags")
        self.assertNotIn("azure-prod/deployment-branch-policies\" (@{ name = 'app-v*'", gov, "azure-prod admits server-v* tags only: its OIDC subject must not be reachable from an app tag")
        self.assertIn("main protection already exists: NOT touched", gov, "a re-run never replaces the live required checks")
        self.assertIn("name = 'server-v*'; type = 'tag'", gov)
        stage_body = gov[gov.index("$stageBody"):gov.index("Api PUT \"repos/$Repo/environments/azure-stage\"")]
        self.assertIn("reviewers = @(@{ type = 'User'; id = $OwnerId })", stage_body, "stage has a required reviewer too")

    def test_bootstrap_scopes_everything_to_the_github_environment(self):
        b = (ROOT / "infra" / "bootstrap-azure.ps1").read_text(encoding="utf-8")
        self.assertNotRegex(b, r"gh (secret|variable) set \w+\s+--body", "no repository-wide secret or variable")
        for name in ("AZURE_CLIENT_ID", "AZURE_TENANT_ID", "AZURE_SUBSCRIPTION_ID"):
            self.assertIn(f"gh secret set {name}", b)
        self.assertEqual(len(re.findall(r"gh (?:secret|variable) set \w+\s+--env \$Environment", b)), 6)
        self.assertIn("[ValidateSet('azure-final', 'azure-stage', 'azure-prod')]", b, "the retired test environment cannot be bootstrapped again")
        self.assertIn("[string]$Environment    = 'azure-final',", b)
        self.assertRegex(b, r"\[Parameter\(Mandatory = \$true\)\]\s*\n\s*\[ValidatePattern\([^\n]*\n\s*\[string\]\$SubscriptionId,")
        # Only the built-in Azure role definition ids (the commented list of the conditional RBAC grant) may appear.
        roles = {"7f951dda-4ed3-4680-a7ca-43fe172d538d", "8311e382-0749-4cb8-b61a-304f252e45ec", "4633458b-17de-408a-b874-0445c86b69e6",
                 "b86a8fe4-44ce-4948-aee5-eccb2c155cd7", "ba92f5b4-2d11-453d-a403-e96b0029c9fe", "db58b8e5-c6ad-4a2a-8342-4190687cbf4a",
                 "8a0f0c08-91a1-4084-bc3d-661d67233fed", "c6a89b2d-59bc-44d0-9896-0f6e12d7b80a", "f58310d9-a9f6-439a-9e8d-f62e7b41a168"}
        guids = set(re.findall(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", b, re.I))
        self.assertEqual(guids - roles, set(), "no subscription or tenant id in a public repository")
        # the final account's environments are made by the governance script (with their reviewer), never by the bootstrap
        self.assertIn("run tools/github-governance.ps1 first", b)
        self.assertIn("if ($Environment -in @('azure-dev', 'azure-final')) {", b)

    def test_read_replica_is_asked_for_only_after_the_first_backup(self):
        d = self.deploy_sh()
        start, end = d.index("# >>> pg-replica-gate"), d.index("# <<< pg-replica-gate")
        self.assertLess(end, d.index("params_unchanged() {"), "exported before the parameter comparison")
        self.assertLess(end, d.index("az deployment group what-if"))
        self.assertGreater(start, d.index("# <<< pg-live-zones"))
        block = d[start:end]
        import subprocess
        harness = ("set -euo pipefail\n"
                   "die() { echo \"DIE: $*\"; exit 1; }\nnote() { echo \"NOTE: $*\"; }\n"
                   "az() { [ \"$FAKE_BACKUP_FAIL\" = 1 ] && return 1; printf '%s' \"$FAKE_BACKUPS\"; }\n"
                   "RG=rg; pg_all=\"$(printf '%b' \"$FAKE_ALL\")\"; pg_live=\"$(printf '%b' \"$FAKE_LIVE\")\"\n" + block +
                   "echo \"R=${ARON_PG_READ_REPLICA:-unset}\"\n")
        srv = "psql-aron-prod-abc123"
        row = f"{srv}\\t1\\tZoneRedundant\\t2\\n"
        cases = [
            # (name, env, all, live, backups, backup az fails, rollback, expected)
            ("first deploy: no server yet", "prod", "", "", "", "0", "", "R=false"),
            ("server without a completed backup", "prod", row, row, "0", "0", "", "R=false"),
            ("backup list unreadable", "prod", row, row, "", "1", "", "R=false"),
            ("garbage answer", "prod", row, row, "None", "0", "", "R=false"),
            ("one completed backup", "stage", row, row, "1", "0", "", "R=true"),
            ("replica already exists: kept without asking", "prod", row + f"{srv}-r1\\t3\\tDisabled\\t-\\n", row, "", "1", "", "R=true"),
            ("a drill server is not the replica", "prod", row + f"{srv}-drill-1\\t1\\tDisabled\\t-\\n", row, "0", "0", "", "R=false"),
            ("final: first deploy after the pilot server was deleted", "final", "", "", "", "0", "", "R=false"),
            ("final: new server without a completed backup", "final", row, row, "0", "0", "", "R=false"),
            ("final: one completed backup", "final", row, row, "1", "0", "", "R=true"),
            ("final: rollback takes no part", "final", row, row, "1", "0", "b" * 40, "R=unset"),
            ("dev takes no part", "dev", row, row, "1", "0", "", "R=unset"),
            ("dev-lite takes no part", "dev", "", "", "", "0", "", "R=unset"),
            ("rollback takes no part", "prod", row, row, "1", "0", "a" * 40, "R=unset"),
        ]
        for name, env_name, all_, live, backups, fail, rollback, want in cases:
            env = dict(os.environ, FAKE_ALL=all_, FAKE_LIVE=live, FAKE_BACKUPS=backups, FAKE_BACKUP_FAIL=fail,
                       ROLLBACK_SHA=rollback, ENV_NAME=env_name)
            r = subprocess.run(["bash", "-c", harness], env=env, capture_output=True, text=True, cwd=ROOT)
            self.assertIn(want, r.stdout, f"{name}: {r.stdout!r} {r.stderr!r}")
        for f in ("final", "stage", "prod"):
            src = (ROOT / "infra" / "params" / f"{f}.bicepparam").read_text(encoding="utf-8")
            self.assertIn("param postgresReadReplica = empty(envReplica) ? true : bool(envReplica)", src, f)
            self.assertIn("var envReplica = readEnvironmentVariable('ARON_PG_READ_REPLICA', '')", src, f)

    def test_what_if_guard_allows_only_the_declared_replica_next_to_the_primary(self):
        import subprocess, tempfile
        base = "/subscriptions/s/resourceGroups/rg/providers/Microsoft.DBforPostgreSQL/flexibleServers/"
        primary = base + "psql-aron-prod-abc123"

        def run(rid, kind, existing, allow="true"):
            with tempfile.NamedTemporaryFile("w", suffix=".json", delete=False) as f:
                json.dump({"changes": [{"resourceId": rid, "changeType": kind}]}, f)
            r = subprocess.run([sys.executable, str(ROOT / "infra" / "scripts" / "whatif-guard.py"), f.name],
                               env={**os.environ, "EXISTING_POSTGRES_IDS": existing, "ARON_ALLOW_REPLICA": allow}, capture_output=True, text=True)
            os.unlink(f.name)
            return r.returncode
        self.assertEqual(run(primary + "-r1", "Create", primary), 0, "the declared replica may be created")
        self.assertEqual(run(primary + "-r1", "Create", primary.upper()), 0, "case-insensitive ids")
        self.assertEqual(run(primary + "-r1", "Create", primary, allow="false"), 1, "dev profiles have no replica: the exemption is final, stage and prod only")
        self.assertIn('ARON_ALLOW_REPLICA="$([[ "$ENV_NAME" == final || "$ENV_NAME" == stage || "$ENV_NAME" == prod ]]', (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8"))
        self.assertEqual(run(base + "psql-aron-prod-abc123-r2", "Create", primary), 1, "only -r1")
        self.assertEqual(run(base + "psql-aron-prod-other-r1", "Create", primary), 1, "only the replica OF the existing server")
        self.assertEqual(run(base + "psql-aron-prod-xyz789", "Create", primary), 1, "a stray second server is still refused")
        self.assertEqual(run(primary + "-r1", "Delete", primary + " " + primary + "-r1"), 1, "a replica is never deleted by a deploy")
        self.assertEqual(run(primary, "Delete", primary), 1)

    def test_lab_grant_key_is_per_environment_final_account_only_and_never_printed(self):
        apps = (ROOT / "infra" / "apps.bicep").read_text(encoding="utf-8")
        self.assertIn("{ name: 'ARON_LAB_GRANT_KEY', secretRef: 'lab-grant-key' }", apps)
        self.assertEqual(apps.count("kvSecret('lab-grant-key', secretNames.labGrantKey, kvSecretUrl, idApi.id)"), 1, "api only")
        self.assertIn("labGrantKey: 'aron-lab-grant-key'", (ROOT / "infra" / "lib" / "naming.bicep").read_text(encoding="utf-8"))
        self.assertIs(param_default("apps.json", "labGrantEnabled"), False, "off unless a profile turns it on")
        for f, want in (("dev", None), ("dev-lite", None), ("stage", True), ("prod", True)):
            self.assertEqual(params(f"{f}.apps.parameters.json").get("labGrantEnabled"), want, f)
        text = json.dumps(load("apps.json"))
        self.assertIn("ARON_LAB_GRANT_KEY", text)
        seed = (ROOT / "infra" / "scripts" / "seed-secrets.sh").read_text(encoding="utf-8")
        block = seed[seed.index('if [[ "${PROFILE:-}" == final || "${PROFILE:-}" == stage || "${PROFILE:-}" == stage-lite || "${PROFILE:-}" == prod ]]; then'):seed.index("# Dev seed accounts")]
        self.assertIn('note "aron-lab-grant-key present (kept)"', block, "generated once")
        self.assertIn('grep -q "SecretNotFound"', block, "only a definite not-found creates a new key")
        self.assertIn("die ", block)
        self.assertNotRegex(block, r"echo[^\n]*\$tmp/lab|cat \"\$tmp/lab|--value", "the key is never printed or put on a command line")
        self.assertIn("ec_paramgen_curve:P-256", block)


class ApsisLanding(unittest.TestCase):
    """D-FINAL-INFRA-06: the private landing place of the Apsis dump (infra/apsis-landing.bicep, final account only)."""

    def tpl(self):
        return load("apsis-landing.json")

    def test_template_is_resource_group_scoped_and_standalone(self):
        self.assertEqual(self.tpl().get("$schema"), RG_SCHEMA)
        for name in ("main.bicep", "apps.bicep"):
            self.assertNotIn("apsis-landing.bicep", (ROOT / "infra" / name).read_text(encoding="utf-8"),
                             "the dump account is never part of the pipeline's deployment or of rg-aron-<env>")
        self.assertFalse(list((ROOT / "infra" / "params").glob("apsis*")), "no parameter file: ids are given on the command line")
        reset = (ROOT / "infra" / "scripts" / "reset-to-profile.sh").read_text(encoding="utf-8")
        self.assertNotIn("apsis-landing", reset, "no exemption: a landing account found in an environment group (rg-aron-dev included) must be flagged, not skipped")

    def test_storage_account_is_private_keyless_and_entra_only(self):
        (st,) = resources_of(self.tpl(), "Microsoft.Storage/storageAccounts")
        p = st["properties"]
        self.assertEqual(st["kind"], "StorageV2")
        self.assertEqual(st["sku"]["name"], "Standard_LRS", "a transient copy: no zone or geo redundancy is paid for")
        self.assertIs(p["allowSharedKeyAccess"], False, "Entra only: no account key, no account SAS")
        self.assertIs(p["defaultToOAuthAuthentication"], True)
        self.assertIs(p["allowBlobPublicAccess"], False)
        self.assertEqual(p["minimumTlsVersion"], "TLS1_2")
        self.assertIs(p["supportsHttpsTrafficOnly"], True)
        self.assertIs(p["isSftpEnabled"], False)
        self.assertIs(p["isLocalUserEnabled"], False)
        self.assertIs(p["allowCrossTenantReplication"], False)
        self.assertEqual(p["allowedCopyScope"], "AAD")
        self.assertEqual(p["networkAcls"]["defaultAction"], "Deny", "nothing is reachable until an address is allowed")
        self.assertNotIn("isHnsEnabled", p)
        self.assertEqual(st["tags"], "[variables('allTags')]")
        self.assertIn("component", json.dumps(self.tpl()["variables"]["allTags"]))
        self.assertIn("apsis-landing", json.dumps(self.tpl()["variables"]["allTags"]))

    def test_two_private_containers_and_soft_delete(self):
        t = self.tpl()
        cs = {c["name"].split("'")[-2] if "'" in c["name"] else c["name"]: c for c in resources_of(t, "Microsoft.Storage/storageAccounts/blobServices/containers")}
        text = json.dumps(sorted(c["name"] for c in cs.values()))
        self.assertEqual(t["variables"]["dumpContainer"], "apsis-dump")
        self.assertEqual(t["variables"]["reportsContainer"], "apsis-reports")
        self.assertEqual(len(cs), 2, text)
        for c in cs.values():
            self.assertEqual(c["properties"]["publicAccess"], "None")
        (bs,) = resources_of(t, "Microsoft.Storage/storageAccounts/blobServices")
        self.assertEqual(bs["properties"]["deleteRetentionPolicy"], {"enabled": True, "days": 7})
        self.assertEqual(bs["properties"]["containerDeleteRetentionPolicy"], {"enabled": True, "days": 7})

    def test_lifecycle_deletes_only_the_dump_container(self):
        t = self.tpl()
        (pol,) = resources_of(t, "Microsoft.Storage/storageAccounts/managementPolicies")
        (rule,) = pol["properties"]["policy"]["rules"]
        self.assertEqual(rule["name"], "dump-expiry")
        self.assertEqual(rule["definition"]["filters"]["prefixMatch"], ["[format('{0}/', variables('dumpContainer'))]"])
        self.assertEqual(rule["definition"]["actions"]["baseBlob"]["delete"]["daysAfterModificationGreaterThan"], "[parameters('dumpDeleteAfterDays')]")
        self.assertEqual(t["parameters"]["dumpDeleteAfterDays"]["defaultValue"], 60)
        self.assertGreaterEqual(t["parameters"]["dumpDeleteAfterDays"]["minValue"], 7)

    def test_roles_are_container_scoped_least_privilege_and_never_on_the_account(self):
        t = self.tpl()
        ras = resources_of(t, "Microsoft.Authorization/roleAssignments")
        self.assertEqual(len(ras), 3, "owner on the dump; loader reads the dump and writes the reports")
        by_role = {}
        for r in ras:
            role = r["properties"]["roleDefinitionId"]
            self.assertIn("scope", r)
            self.assertNotRegex(r["scope"], r"storageAccounts'[^/]*\)\]$", "never at account scope")
            self.assertIn("containers", r["scope"], "container scope only")
            by_role.setdefault(role, []).append(r)
        text = json.dumps(ras) + json.dumps(t["variables"])
        self.assertEqual(t["variables"]["blobDataContributor"], "ba92f5b4-2d11-453d-a403-e96b0029c9fe")  # Storage Blob Data Contributor
        self.assertEqual(t["variables"]["blobDataReader"], "2a2b9908-6ea1-4ae2-8e65-a410df84e7d1")  # Storage Blob Data Reader
        for forbidden in ("8e3af657-a8ff-443c-a75c-2fe8c4bcb635",  # Owner
                          "b24988ac-6180-42a0-ab88-20f7382dd24c",  # Contributor
                          "18d7d88d-d35e-4fb5-a5c3-7773c20a72d9",  # User Access Administrator
                          "b7e6dc6d-f1e8-4753-8033-0f276bb0955b"):  # Storage Blob Data Owner
            self.assertNotIn(forbidden, text)
        uploaders = [r for r in ras if "uploaderPrincipalIds" in json.dumps(r)]
        self.assertEqual(len(uploaders), 1)
        self.assertEqual(uploaders[0]["properties"]["principalType"], "User")
        self.assertIn("variables('dumpContainer')", json.dumps(uploaders[0]), "the owner has no role on the reports container")

    def test_loader_reaches_the_account_through_a_blob_private_endpoint(self):
        t = self.tpl()
        (pe,) = resources_of(t, "Microsoft.Network/privateEndpoints")
        conn = pe["properties"]["privateLinkServiceConnections"][0]["properties"]
        self.assertEqual(conn["groupIds"], ["blob"])
        self.assertEqual(pe["condition"], "[not(empty(parameters('privateEndpointSubnetId')))]")
        self.assertTrue(resources_of(t, "Microsoft.Network/privateEndpoints/privateDnsZoneGroups"))
        (st,) = resources_of(t, "Microsoft.Storage/storageAccounts")
        self.assertNotIn("virtualNetworkRules", st["properties"]["networkAcls"], "no service endpoint path")
        self.assertNotIn("loaderSubnetIds", t["parameters"])

    def test_every_blob_request_is_logged_to_log_analytics(self):
        t = self.tpl()
        (d,) = resources_of(t, "Microsoft.Insights/diagnosticSettings")
        self.assertEqual(d["properties"]["logs"], [{"categoryGroup": "allLogs", "enabled": True}])
        self.assertTrue(d["properties"]["metrics"])
        (law,) = resources_of(t, "Microsoft.OperationalInsights/workspaces")
        self.assertEqual(law["properties"]["workspaceCapping"]["dailyQuotaGb"], 1)
        self.assertEqual(law["condition"], "[empty(parameters('logAnalyticsWorkspaceId'))]", "an existing workspace can be given instead")

    def test_no_identifier_or_secret_is_committed(self):
        src = (ROOT / "infra" / "apsis-landing.bicep").read_text(encoding="utf-8")
        guids = set(re.findall(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", src, re.I))
        self.assertEqual(guids, {"ba92f5b4-2d11-453d-a403-e96b0029c9fe", "2a2b9908-6ea1-4ae2-8e65-a410df84e7d1"}, "only built-in role ids")
        self.assertLessEqual(guids, APSIS_LANDING_ROLES)
        self.assertNotRegex(src, r"(?i)password|sig=|accountkey|connectionstring|sv=\d{4}")
        self.assertNotRegex(src, r"\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b", "no IP address in the template")
        doc = (ROOT / "docs" / "requests" / "apsis-dump-landing.md")
        if doc.exists():
            text = doc.read_text(encoding="utf-8")
            self.assertNotRegex(text, r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "placeholders only")
            self.assertNotRegex(text, r"sig=[A-Za-z0-9%]{20,}", "no SAS token")




class PrivateEndpointSubnet(unittest.TestCase):
    """D-FINAL-INFRA-08: snet-pe and the blob private DNS zone exist only where the profile gives a prefix (stage, prod)."""

    def test_only_the_final_profiles_get_the_subnet_and_zone(self):
        for f, want in (("dev", ""), ("dev-lite", ""), ("stage", "10.41.2.32/27"), ("prod", "10.40.2.32/27")):
            self.assertEqual(params(f"{f}.parameters.json").get("privateEndpointSubnetPrefix", ""), want, f)
        t, _ = module("main.json", "network")
        for r in resources_of(t, "Microsoft.Network/privateDnsZones") + resources_of(t, "Microsoft.Network/privateDnsZones/virtualNetworkLinks"):
            self.assertEqual(r["condition"], "[variables('peEnabled')]")
        src = (ROOT / "infra" / "modules" / "network.bicep").read_text(encoding="utf-8")
        self.assertIn("var peEnabled = !empty(privateEndpointSubnetPrefix)", src)
        self.assertIn("name: 'snet-pe'", src)
        self.assertLess(src.index("name: 'snet-pg'"), src.index("name: 'snet-pe'"), "appended: the existing subnet indexes do not move")
        import ipaddress
        for f, vnet in (("stage", "stage"), ("prod", "prod")):
            p = params(f"{f}.parameters.json")
            pe = ipaddress.ip_network(p["privateEndpointSubnetPrefix"])
            self.assertTrue(pe.subnet_of(ipaddress.ip_network(p["vnetAddressPrefix"])), f)
            for other in ("acaSubnetPrefix", "postgresSubnetPrefix"):
                self.assertFalse(pe.overlaps(ipaddress.ip_network(p[other])), f"{f}: snet-pe overlaps {other}")


class ApsisLoaderJob(unittest.TestCase):
    """D-FINAL-INFRA-10: the loader's Container Apps job exists only when an image is given; own identity, no stored secret."""

    def test_nothing_exists_without_an_image(self):
        res = load("apps.json")["resources"]
        for k in ("idApsis", "apsisAcrPull", "apsisKvRead", "apsisLoader"):
            self.assertEqual(res[k]["condition"], "[variables('apsisLoaderEnabled')]", k)
        self.assertEqual(load("apps.json")["variables"]["apsisLoaderEnabled"],
                         "[and(and(not(equals(parameters('environmentName'), 'dev')), not(empty(parameters('apsisLoaderImage')))), not(empty(parameters('apsisLoaderDbSecretName'))))]",
                         "never in dev, whatever the parameters say; needs an image AND its own login's secret")
        self.assertEqual(res["apsisKvRead"]["scope"], "[resourceId('Microsoft.KeyVault/vaults/secrets', variables('n').keyVault, variables('apsisSecretName'))]",
                         "Key Vault access scoped to the loader's one secret, not the vault")
        self.assertEqual(param_default("apps.json", "apsisLoaderImage"), "")
        self.assertEqual(param_default("apps.json", "apsisLoaderDbSecretName"), "", "never shipped on the admin database URL: needs its own login's secret")
        self.assertNotIn("dbDirectUrl", json.dumps(load("apps.json")["resources"]["apsisLoader"]))
        for f in ("dev", "dev-lite", "stage", "stage-lite", "prod"):
            self.assertEqual(params(f"{f}.apps.parameters.json").get("apsisLoaderImage", ""), "", f"no profile deploys a loader by default: {f}")

    def test_job_is_manual_bounded_and_secret_free(self):
        job = load("apps.json")["resources"]["apsisLoader"]
        cfg = job["properties"]["configuration"]
        self.assertEqual(cfg["triggerType"], "Manual")
        self.assertEqual(cfg["replicaRetryLimit"], 0)
        self.assertLessEqual(cfg["replicaTimeout"], 86400)
        self.assertEqual(len(cfg["secrets"]), 1, "only the Key Vault reference of the database URL")
        self.assertIn("kvSecret('db-direct-url'", json.dumps(cfg["secrets"][0]))
        env = {e["name"]: e for e in job["properties"]["template"]["containers"][0]["env"]}
        self.assertEqual(env["ARON_DB_URL"].get("secretRef"), "db-direct-url")
        for k, e in env.items():
            if k != "ARON_DB_URL":
                self.assertNotIn("secretRef", e, k)
        text = json.dumps(job)
        self.assertNotRegex(text, r"(?i)password|accountkey|sig=|--verbose|LOG_LEVEL")
        self.assertEqual(job["properties"]["workloadProfileName"], "Consumption")

    def test_own_identity_only_pulls_and_reads_its_secret(self):
        res = load("apps.json")["resources"]
        self.assertIn("idApsisLoader", json.dumps(res["idApsis"]["name"]) + json.dumps(res["idApsis"]))
        self.assertNotIn("idMigrate", json.dumps(res["apsisLoader"]), "not the migrate identity")
        roles_ = json.dumps([res["apsisAcrPull"]["properties"]["roleDefinitionId"], res["apsisKvRead"]["properties"]["roleDefinitionId"]])
        self.assertIn("acrPull", roles_)
        self.assertIn("keyVaultSecretsUser", roles_)
        out = load("apps.json")["outputs"]
        self.assertIn("apsisLoaderPrincipalId", out, "the owner needs it for loaderPrincipalIds of the landing template")


class AccountBoundary(unittest.TestCase):
    """D-FINAL-INFRA-11 (lead review of 2f13c5bc3): nothing crosses the test/final boundary by accident."""

    def test_every_powershell_script_the_owner_runs_is_structurally_valid(self):
        sys.path.insert(0, str(ROOT / "infra" / "tests"))
        import psbalance
        files = sorted(list((ROOT / "infra").glob("*.ps1")) + list((ROOT / "tools").glob("*.ps1")))
        self.assertGreaterEqual(len(files), 4)
        for f in files:
            self.assertIsNone(psbalance.check(f.read_text(encoding="utf-8")), f"{f.name} does not parse (brace/quote balance)")
        # the checker itself: the exact defect that shipped (a stray closing brace) and the other ways to break a script
        for bad in ("if ($x) {\n  1\n}\n}\n", "function f {\n  1\n", "$a = 'x\n", 'Write-Host "a $(1 + (2) "\n', "@(1,2\n", "<# open\n"):
            self.assertIsNotNone(psbalance.check(bad), bad)
        for good in ("# } in a comment\n$s = '}' + \"{\" + \"$(1)\"\n", "@'\n}}}\n'@\n$x = @{ a = 1 }\n", "$q = 'it''s {'\n", "<# { #>\n$a = @(1)\n"):
            self.assertIsNone(psbalance.check(good), good)

    def test_bootstrap_checks_the_reviewer_first_and_never_defaults_to_test_names(self):
        b = (ROOT / "infra" / "bootstrap-azure.ps1").read_text(encoding="utf-8")
        self.assertLess(b.index("has no required reviewer"), b.index("az account set"), "reviewer check before anything is created")
        self.assertLess(b.index("has no required reviewer"), b.index("az provider register"))
        self.assertIn("[string]$ResourceGroup  = '',", b)
        self.assertIn("[string]$AppName        = '',", b)
        self.assertIn('$ResourceGroup = "rg-aron-$short"', b)
        self.assertIn("must not use the test names", b)
        self.assertNotRegex(b, r'Write-Host "Tenant:|Using subscription \$', "no subscription or tenant id is printed")
        self.assertIn("$ErrorActionPreference = 'Continue'", b, "gh's 404 on stderr is not a terminating error in Windows PowerShell 5.1")

    def test_deploy_script_checks_the_signed_in_subscription_for_final_profiles(self):
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn('need AZURE_SUBSCRIPTION_ID', d)
        self.assertIn('[ "${signed_sub,,}" = "${AZURE_SUBSCRIPTION_ID,,}" ] || die', d)
        self.assertLess(d.index("signed_sub="), d.index("az group show"), "before anything is read or changed")
        self.assertIn("AZURE_SUBSCRIPTION_ID: ${{ secrets.AZURE_SUBSCRIPTION_ID }}", (WORKFLOWS / "deploy.yml").read_text(encoding="utf-8").split("- name: Deploy (infra/deploy.sh)")[1])

    def test_lab_grant_halves_are_written_public_first_and_published_in_the_deploy_summary(self):
        seed = (ROOT / "infra" / "scripts" / "seed-secrets.sh").read_text(encoding="utf-8")
        block = seed[seed.index('if [[ "${PROFILE:-}" == final || "${PROFILE:-}" == stage || "${PROFILE:-}" == stage-lite || "${PROFILE:-}" == prod ]]; then'):seed.index("# Dev seed accounts")]
        self.assertLess(block.index("put_file aron-lab-grant-public"), block.index("put_file aron-lab-grant-key"), "public half first")
        self.assertIn("re-derived from the private key", block, "a vault with only the private half is healed")
        self.assertNotRegex(block, r"echo[^\n]*lab-heal|cat[^\n]*lab-heal")
        d = (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8")
        self.assertIn("Lab grant public key (${ENV_NAME}; not a secret)", d)
        docs = (ROOT / "docs" / "setup" / "move-to-final-account.md").read_text(encoding="utf-8")
        self.assertNotIn("az keyvault secret show --vault-name <kv> --name aron-lab-grant-public", docs, "the owner has no data-plane right on the RBAC vault")

    def test_apsis_landing_wrapper_refuses_the_test_account_before_anything(self):
        import subprocess, tempfile, stat
        wrapper = str(ROOT / "infra" / "scripts" / "apsis-landing.sh")
        good = "11111111-2222-3333-4444-555555555555"
        other = "99999999-2222-3333-4444-555555555555"
        ack = "the dump goes to the final account only"
        with tempfile.TemporaryDirectory() as d:
            fake = Path(d) / "az"
            fake.write_text("#!/usr/bin/env bash\n"
                            "echo \"$*\" >> \"$FAKE_LOG\"\n"
                            "case \"$*\" in\n"
                            "  'account show'*) echo \"$FAKE_SUB\";;\n"
                            "  'group exists --name rg-aron-dev'*) echo \"$FAKE_HAS_DEV\";;\n"
                            "  'group exists --name rg-aron-prod'*) echo \"$FAKE_HAS_PROD\";;\n"
                            "  'group exists --name rg-aron-stage'*) echo false;;\n"
                            "  'group exists --name rg-aron-final'*) echo \"${FAKE_HAS_FINAL:-false}\";;\n"
                            "  'ad signed-in-user show'*) echo 00000000-0000-0000-0000-000000000001;;\n"
                            "esac\n")
            fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

            def run(args, sub=good, dev="false", prod="true", final="false"):
                log = Path(d) / "log"
                log.write_text("")
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "FAKE_SUB": sub, "FAKE_HAS_DEV": dev,
                       "FAKE_HAS_PROD": prod, "FAKE_HAS_FINAL": final, "FAKE_LOG": str(log)}
                r = subprocess.run(["bash", wrapper, *args], env=env, capture_output=True, text=True, timeout=60)
                return r, log.read_text()
            base = ["deploy", "--final-subscription-id", good, "--ack", ack, "--region", "r", "--owner-ip", "203.0.113.7"]
            cases = [
                ("no ack", ["deploy", "--final-subscription-id", good, "--region", "r", "--owner-ip", "203.0.113.7"], {}),
                ("wrong ack", base[:3] + ["--ack", "yes"] + base[5:], {}),
                ("no subscription id", ["deploy", "--ack", ack, "--region", "r", "--owner-ip", "203.0.113.7"], {}),
                ("signed in elsewhere", base, {"sub": other}),
                ("the TEST account (holds rg-aron-dev)", base, {"dev": "true"}),
                ("not bootstrapped (no rg-aron-final/prod/stage)", base, {"prod": "false"}),
            ]
            for name, args, kw in cases:
                r, log = run(args, **kw)
                self.assertNotEqual(r.returncode, 0, f"{name}: {r.stdout}{r.stderr}")
                for write in ("group create", "deployment group create", "storage"):
                    self.assertNotIn(write, log, f"{name}: nothing may be created or uploaded before the guard passes")
            r, log = run(base, prod="false", final="true")
            self.assertEqual(r.returncode, 0, "a subscription bootstrapped only for the pilot environment (rg-aron-final) is accepted: " + r.stdout + r.stderr)
            r, log = run(base)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn("group create --subscription " + good + " --name rg-aron-apsis-landing", log)
            self.assertIn(f"expectedSubscriptionId={good}", log)
            self.assertIn("lifecycle", r.stdout + r.stderr)
            up, ulog = run(["upload", "--final-subscription-id", good, "--ack", ack, "--account", "x", "--source", d, "--date", "20261118"], dev="true")
            self.assertNotEqual(up.returncode, 0)
            self.assertNotIn("azcopy", ulog)
        src = (ROOT / "infra" / "apsis-landing.bicep").read_text(encoding="utf-8")
        self.assertIn("param expectedSubscriptionId string\n", src)
        t = load("apsis-landing.json")
        self.assertNotIn("defaultValue", t["parameters"]["expectedSubscriptionId"], "required, no default")
        self.assertIn("subscription().subscriptionId", json.dumps(t["variables"]["subscriptionGuard"]).replace("[subscription()", "subscription()") if False else json.dumps(t["variables"]["subscriptionGuard"]))
        self.assertIn("variables('subscriptionGuard')", json.dumps(t["variables"]["storageName"]), "the guard is evaluated by the account name")
        doc = (ROOT / "docs" / "requests" / "apsis-dump-landing.md").read_text(encoding="utf-8")
        self.assertNotIn("--ftp-ssl", doc)
        self.assertIn("--ssl-reqd", doc)
        self.assertNotRegex(doc, r"(?m)^\s*\[[a-zA-Z]+=", "no bracketed optional parameter inside a copyable command")
        self.assertNotIn("azcopy copy '<local", doc, "the upload runs only through the wrapper")


class ReadOnlyOpsAndLoader(unittest.TestCase):
    """D-FINAL-INFRA-12 (lead delta review of 0804cf942)."""

    def test_every_profile_with_a_lab_grant_key_is_seeded(self):
        seed = (ROOT / "infra" / "scripts" / "seed-secrets.sh").read_text(encoding="utf-8")
        cond = re.search(r'if \[\[ (.*?) \]\]; then\n  if lab_err', seed, re.S).group(1)
        seeded = set(re.findall(r'PROFILE:-\}" == ([a-z-]+)', cond))
        for f in ("dev", "dev-lite", "stage", "stage-lite", "prod"):
            on = params(f"{f}.apps.parameters.json").get("labGrantEnabled") is True
            self.assertEqual(f in seeded, on, f"{f}: labGrantEnabled={on} but seeded={f in seeded} (a missing Key Vault secret fails the apps deploy)")

    def test_diagnose_prints_no_log_lines_for_stage(self):
        # The stage mode switch (D-FINAL-INFRA-12) was replaced by the stricter default-deny of D-OPS-DIAGNOSE-API-06 for EVERY profile.
        sh = (ROOT / "infra" / "scripts" / "diagnose.sh").read_text(encoding="utf-8")
        self.assertIn("--include-messages", sh)
        self.assertIn("GITHUB_ACTIONS", sh, "message mode refuses to run in GitHub Actions")
        self.assertIn("!ends_with(name,'-r1') && !contains(name,'-drill-')", sh, "the primary server, not [0]")
        self.assertNotIn("prod", (WORKFLOWS / "ops-diagnose.yml").read_text(encoding="utf-8").split("options:")[1].split("\n")[0])

    def test_release_app_checks_its_environment_has_a_reviewer(self):
        ra = (WORKFLOWS / "release-app.yml").read_text(encoding="utf-8")
        rel = ra[ra.index("  release:"):]
        self.assertLess(rel.index("final-account-guard.sh app-release"), rel.index("Point ANDROID_HOME"))
        self.assertIn("      actions: read\n", rel)

    def test_wrapper_fails_closed_on_az_errors_names_the_subscription_and_strips_cr(self):
        import subprocess, tempfile, stat
        wrapper = str(ROOT / "infra" / "scripts" / "apsis-landing.sh")
        good = "11111111-2222-3333-4444-555555555555"
        ack = "the dump goes to the final account only"
        src = Path(wrapper).read_text(encoding="utf-8")
        self.assertIn("tr -d '\\r'", src)
        for n, line in enumerate(src.splitlines(), 1):
            code = line.split("#")[0] if line.lstrip().startswith("#") else line
            if line.lstrip().startswith("#") or " die " in line or line.lstrip().startswith("die ") or 'echo "' in line:
                continue
            m = re.search(r"\baz ([a-z]+(?: [a-z-]+)*)", code)
            if m and not m.group(1).startswith(("account show", "ad signed-in-user show")) and 'az "$@"' not in code:
                self.assertIn("--subscription", code, f"apsis-landing.sh:{n} calls az without --subscription: {line.strip()}")
        with tempfile.TemporaryDirectory() as d:
            fake = Path(d) / "az"
            fake.write_text("#!/usr/bin/env bash\n"
                            "echo \"$*\" >> \"$FAKE_LOG\"\n"
                            "case \"$*\" in\n"
                            "  'account show'*) printf '%s\\r\\n' \"$FAKE_SUB\";;\n"
                            "  'group exists'*) [ \"$FAKE_EXISTS_FAIL\" = 1 ] && exit 1; printf '%s\\r\\n' \"$FAKE_EXISTS\";;\n"
                            "esac\n")
            fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

            def run(exists_fail="0", exists="false", args=None):
                log = Path(d) / "log"; log.write_text("")
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "FAKE_SUB": good, "FAKE_EXISTS_FAIL": exists_fail,
                       "FAKE_EXISTS": exists, "FAKE_LOG": str(log)}
                r = subprocess.run(["bash", wrapper, *(args or ["deploy", "--final-subscription-id", good, "--ack", ack, "--region", "r", "--owner-ip", "203.0.113.7"])],
                                   env=env, capture_output=True, text=True, timeout=60)
                return r, log.read_text()
            r, log = run(exists_fail="1")
            self.assertNotEqual(r.returncode, 0, "an az error on `group exists` is a refusal, not 'false'")
            self.assertNotIn("group create", log)
            # ONLY the rg-aron-dev probe fails (the others answer): `die` inside $(...) must still stop the script before anything is created
            fake.write_text(fake.read_text().replace("  'group exists'*) [ \"$FAKE_EXISTS_FAIL\" = 1 ] && exit 1;", "  'group exists --name rg-aron-dev'*) exit 1;;\n  'group exists'*) [ \"$FAKE_EXISTS_FAIL\" = 1 ] && exit 1;"))
            r, log = run(exists="true")
            self.assertNotEqual(r.returncode, 0, "a failing dev probe must not fall through to creation: " + r.stdout + r.stderr)
            self.assertNotIn("group create", log)
            self.assertNotIn("deployment group create", log)
            fake.write_text(fake.read_text().replace("  'group exists --name rg-aron-dev'*) exit 1;;\n", ""))
            r, log = run(exists="maybe")
            self.assertNotEqual(r.returncode, 0, "anything but exactly true/false is a refusal")
            r, log = run(exists="true")  # CRLF answers ("true\r") still compare exactly: it holds rg-aron-dev, so it is refused as the TEST account
            self.assertIn("TEST account", r.stderr + r.stdout)
            for line in log.splitlines():
                if line.startswith("group exists"):
                    self.assertIn(f"--subscription {good}", line)
            r, log = run(args=["remove-owner-ip", "--final-subscription-id", good, "--ack", ack, "--account", "x", "--owner-ip", "203.0.113.7"])
            self.assertNotEqual(r.returncode, 0)
            self.assertNotIn("network-rule remove", log, "the landing account must be proven first")
        self.assertIn("remove-owner-ip)", src)

    def test_bootstrap_refuses_the_test_subscription_for_a_final_environment(self):
        b = (ROOT / "infra" / "bootstrap-azure.ps1").read_text(encoding="utf-8")
        self.assertIn("az group exists --name rg-aron-dev --subscription $SubscriptionId", b)
        self.assertIn("it is the TEST account", b)
        self.assertLess(b.index("it is the TEST account"), b.index("az provider register"), "before anything is created")
        self.assertIn("-ne 'true' -and", b.replace("$hasDev -ne 'true' -and $hasDev -ne 'false'", "-ne 'true' -and"), "exactly true or false")

    def test_tag_protection_is_proposed_not_applied(self):
        st = (ROOT / "docs" / "status" / "infra-final.md").read_text(encoding="utf-8")
        self.assertIn("Owner decision proposed (not applied): tag protection", st)
        self.assertNotIn("rulesets", (ROOT / "tools" / "github-governance.ps1").read_text(encoding="utf-8").lower())


class DevApplicationsAreUntouchedByTheLoader(unittest.TestCase):
    """D-FINAL-INFRA-13: ARM validates the id of a conditional `existing` reference, so no dev resource may carry an empty name segment."""

    def test_compiled_dev_templates_have_no_empty_name_segment(self):
        res = load("apps.json")["resources"]
        self.assertEqual(load("apps.json")["variables"]["apsisSecretName"],
                         "[if(empty(parameters('apsisLoaderDbSecretName')), 'apsis-loader-unused', parameters('apsisLoaderDbSecretName'))]")
        for key, r in res.items():
            for field in ("name", "scope"):
                v = r.get(field, "")
                if isinstance(v, str):
                    self.assertNotIn("parameters('apsisLoaderDbSecretName')", v.replace("empty(parameters('apsisLoaderDbSecretName'))", ""),
                                     f"{key}.{field} uses the raw (possibly empty) secret name; use variables('apsisSecretName')")
                    self.assertNotRegex(v, r"'/'|, ''\)|/\s*'\s*'", f"{key}.{field}: empty segment")
        # the dev parameter files must evaluate to a non-empty name for every conditional reference
        for f in ("dev", "dev-lite"):
            p = params(f"{f}.apps.parameters.json")
            self.assertEqual(p.get("apsisLoaderDbSecretName", ""), "", f)
            self.assertEqual(p.get("apsisLoaderImage", ""), "", f)
        self.assertEqual(res["apsisSecret"]["name"], "[format('{0}/{1}', variables('n').keyVault, variables('apsisSecretName'))]")


class FinalPilotEnvironment(unittest.TestCase):
    """D-OWNER-FINAL-AZURE-02 / D-FINAL-INFRA-15..21: the ONE environment `final` of the final account; fleet-sized since
    D-OWNER-FINAL-PROD-SIZE-01 (2026-12-05, "Full size now"). The class keeps its name: the environment is the same one."""

    GUID = re.compile(r"[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}")

    def text(self, rel):
        return (ROOT / rel).read_text(encoding="utf-8").replace("\r\n", "\n")

    def test_final_profile_is_fleet_sized_with_geo_backup_and_capped_at_7000(self):
        p = params("final.parameters.json")
        self.assertEqual(p["environmentName"], "final")
        self.assertEqual(p["location"], "southeastasia")
        # Kept as they were (D-OWNER-FINAL-PROD-SIZE-01, "stays deferred"): Front Door Standard without WAF or Private Link, no zone-redundant
        # Container Apps environment, LRS storage and lake, Basic registry, no purge protection, no log-search alert rules.
        for k, v in (("privateNetworking", True), ("deployFrontDoor", True), ("frontDoorSku", "Standard_AzureFrontDoor"), ("wafEnabled", False),
                     ("frontDoorPrivateLink", False), ("containerEnvZoneRedundant", False), ("storageSku", "Standard_LRS"),
                     ("lakeStorageSku", "Standard_LRS"), ("registrySku", "Basic"), ("enableLogAlerts", False),
                     ("keyVaultPurgeProtection", False), ("deployBudget", True)):
            self.assertEqual(p[k], v, k)
        # The fleet database: the prod profile's values, key by key, plus the audit's PgBouncer pool.
        prod = params("prod.parameters.json")
        for k in ("postgresSkuTier", "postgresSkuName", "postgresStorageType", "postgresStorageSizeGb", "postgresStorageIops",
                  "postgresStorageThroughputMBps", "postgresHaMode", "postgresBackupRetentionDays", "postgresGeoRedundantBackup",
                  "postgresReadReplica", "budgetAmount", "logDailyQuotaGb"):
            self.assertEqual(p[k], prod[k], f"{k}: final carries the fleet, so it takes the prod value")
        for k, v in (("postgresSkuName", "Standard_D8ds_v5"), ("postgresStorageType", "PremiumV2_LRS"), ("postgresStorageSizeGb", 1024),
                     ("postgresStorageIops", 12000), ("postgresStorageThroughputMBps", 300), ("postgresHaMode", "ZoneRedundant"),
                     ("postgresBackupRetentionDays", 35), ("postgresPgbouncerPoolSize", 40), ("budgetAmount", 7000), ("logDailyQuotaGb", "8")):
            self.assertEqual(p[k], v, k)
        self.assertIs(p["postgresGeoRedundantBackup"], True, "geo backup can only be set at creation: the new server is created with it")
        self.assertIs(p["postgresReadReplica"], True, "the default; deploy.sh's gate turns it off until the first backup exists")
        self.assertTrue(p["privateEndpointSubnetPrefix"], "the Apsis landing endpoint needs its subnet")
        ap = params("final.apps.parameters.json")
        self.assertEqual(ap["environmentName"], "final")
        self.assertEqual(ap["frontDoorEnabled"], True)
        self.assertEqual(ap["labGrantEnabled"], True)
        self.assertTrue(ap["dbPerAppLogins"])
        self.assertEqual((ap["apiCpu"], ap["apiMemory"]), ("1.0", "2Gi"))
        self.assertEqual((ap["apiMinReplicas"], ap["apiPrescaleReplicas"], ap["apiMaxReplicas"]), (3, 8, 30))
        self.assertEqual(ap["apiConcurrentRequests"], 12, "one replica runs 9 requests at a time; scale out at 12, not 50")
        self.assertEqual((ap["workerCpu"], ap["workerMemory"]), ("1.0", "2Gi"))
        self.assertEqual((ap["workerMinReplicas"], ap["workerMaxReplicas"]), (3, 3), "no scale rule on the worker: min = max")
        self.assertEqual((ap["webMinReplicas"], ap["webMaxReplicas"]), (2, 6))
        self.assertNotIn("apiRevisionsMode", ap, "final stays Single")
        # The PgBouncer pool reaches the server (and, through the same list, the replica).
        self.assertEqual(module("main.json", "postgres")[1]["pgbouncerPoolSize"]["value"], "[parameters('postgresPgbouncerPoolSize')]")
        self.assertEqual(param_default("main.json", "postgresPgbouncerPoolSize"), 20, "every other profile keeps 20")
        src = self.text("infra/params/final.apps.bicepparam")
        self.assertNotIn("param devSeed = true", src, "no dev seed in the final account (deploy.sh reads exactly this line)")
        # The replica follows the prod rule: off on the deploy that creates the server, on once a backup exists (deploy.sh pg-replica-gate).
        d = self.text("infra/deploy.sh")
        self.assertIn('if [ -z "$ROLLBACK_SHA" ] && [[ "$ENV_NAME" == final || "$ENV_NAME" == stage || "$ENV_NAME" == prod ]]; then', d)
        # The api and the worker read ARON_DB_READ_URL from the vault's read URL, which follows the replica when it exists.
        self.assertIn("{ name: 'ARON_DB_READ_URL', secretRef: 'db-read-url' }", self.text("infra/apps.bicep"))
        self.assertIn("postgresReadHost: postgres.outputs.readHost", self.text("infra/main.bicep"))

    def test_waf_is_optional_and_every_other_profile_keeps_it(self):
        main = load("main.json")
        self.assertEqual(main["parameters"]["wafEnabled"]["defaultValue"], True)
        self.assertIn("final", main["parameters"]["environmentName"]["allowedValues"])
        self.assertIn("final", load("apps.json")["parameters"]["environmentName"]["allowedValues"])
        fd, bound = module("main.json", "frontdoor")
        self.assertEqual(bound["wafEnabled"]["value"], "[parameters('wafEnabled')]")
        (waf,) = resources_of(fd, "Microsoft.Network/FrontDoorWebApplicationFirewallPolicies")
        (sec,) = resources_of(fd, "Microsoft.Cdn/profiles/securityPolicies")
        self.assertEqual(waf["condition"], "[parameters('wafEnabled')]")
        self.assertEqual(sec["condition"], "[parameters('wafEnabled')]")
        for f in ("dev", "dev-lite", "stage", "stage-lite", "prod"):
            self.assertNotEqual(params(f"{f}.parameters.json").get("wafEnabled"), False, f"{f} keeps its WAF")

    def test_the_environment_name_travels_next_to_the_server_environment(self):
        apps = json.dumps(load("apps.json"))
        self.assertGreaterEqual(apps.count('"ARON_ENV_NAME"'), 3)
        self.assertEqual(self.text("infra/apps.bicep").count("name: 'ARON_ENV_NAME'"), 5, "api/web shared list, worker, migrate, the third job and the ops runner (D-REAL-ACCOUNTS-13)")
        self.assertIn("'dev' : 'prod'", self.text("infra/apps.bicep"), "final runs with prod semantics (the backend knows dev and prod only)")

    def test_no_real_identifier_in_anything_this_move_adds(self):
        for rel in ("infra/params/final.bicepparam", "infra/params/final.apps.bicepparam", "tools/final-move.ps1", "infra/bootstrap-azure.ps1",
                    "infra/scripts/print-api-host.sh", "docs/setup/move-to-final-account.md", ".github/workflows/deploy.yml"):
            body = self.text(rel)
            for m in self.GUID.finditer(body):
                # Only Azure built-in ROLE definition ids (public constants) may appear: those of lib/naming.bicep and the RBAC Administrator id on its own line.
                line = body[body.rfind("\n", 0, m.start()) + 1:body.find("\n", m.end())]
                known = m.group(0).lower() in self.text("infra/lib/naming.bicep").lower() or line.lstrip().lower().startswith("$rbacadmin =")
                self.assertTrue(known, f"{rel}: a GUID (subscription, tenant or object id) in a public repository: {line.strip()[:60]}")
            self.assertIsNone(re.search(r"[\w.+-]+@(?!aron\.invalid)[\w-]+\.[a-z]{2,}", body), f"{rel}: an e-mail address")

    def test_deploy_sh_final_is_guarded_three_ways(self):
        d = self.text("infra/deploy.sh")
        self.assertIn('final|stage|stage-lite|prod) [ "${ARON_FINAL_ACCOUNT:-}" = true ] || die', d)
        self.assertIn('[ "$RG" = rg-aron-final ] || die', d)
        self.assertIn("southeastasia) ;;", d)
        self.assertIn("the signed-in subscription is not the one of the", d)
        import subprocess
        base = {k: v for k, v in os.environ.items() if k not in ("AZURE_RESOURCE_GROUP", "AZURE_SUBSCRIPTION_ID", "ARON_FINAL_ACCOUNT")}
        r = subprocess.run(["bash", str(ROOT / "infra" / "deploy.sh"), "final"], env=dict(base, AZURE_RESOURCE_GROUP="rg-aron-final", ARON_ALERT_EMAILS="x@example.com"),
                           capture_output=True, text=True, cwd=ROOT, timeout=60)
        self.assertEqual(r.returncode, 1)
        self.assertIn("deployed only in the final Azure account", r.stdout + r.stderr, "switch off: refused before any Azure call")

    def test_deploy_workflow_final_is_manual_integration_branch_and_environment_scoped(self):
        w = self.text(".github/workflows/deploy.yml")
        self.assertIn("options: [final, stage, stage-lite]\n        default: final\n", w)
        self.assertIn("(startsWith(inputs.environment || 'final', 'stage') && 'azure-stage' || 'azure-final')", w)
        first = w[w.index("- name: Deploy only from the integration branch"):w.index("- name: Check the Azure secrets and variables exist")]
        self.assertIn('if [ "${ENV_NAME}" = final ]; then', first)
        self.assertIn('[ "${FINAL}" = "true" ]', first)
        self.assertIn('[ "${GITHUB_EVENT_NAME}" = workflow_dispatch ]', first)
        self.assertIn('[ "${REF}" = "refs/heads/${INTEGRATION_BRANCH}" ]', first)
        self.assertIn("REQUIRE_REVIEWER: ${{ vars.ARON_FINAL_REQUIRE_REVIEWER }}", first)
        self.assertLess(w.index('if [ "${ENV_NAME}" = final ]'), w.index("azure/login@"), "guard before any Azure sign-in")
        # there is no automatic deploy at all: the only triggers are a dispatch and promote-prod's call (which passes prod)
        self.assertIn("ENV_NAME: ${{ inputs.environment || 'final' }}", w)
        self.assertNotRegex(w, r"(?m)^  (push|pull_request|pull_request_target|schedule|workflow_run):")
        # the test account's repository-wide values are not touched: no workflow step writes secrets or variables
        for name in ("deploy.yml", "whatif.yml", "ops-diagnose.yml"):
            self.assertNotIn("gh secret set", self.text(f".github/workflows/{name}"))
            self.assertNotIn("gh variable set", self.text(f".github/workflows/{name}"))

    def test_guard_script_admits_final_only_from_the_integration_branch_with_the_switch(self):
        import subprocess, tempfile, stat
        guard = str(ROOT / "infra" / "scripts" / "final-account-guard.sh")
        integ = "refs/heads/claude/wonderful-thompson-k6ejnf"
        with tempfile.TemporaryDirectory() as d:
            gh = Path(d) / "gh"
            gh.write_text("#!/usr/bin/env bash\necho \"${FAKE_REVIEWERS:-0}\"\n")
            gh.chmod(gh.stat().st_mode | stat.S_IEXEC)

            def run(ref=integ, final="true", req="", reviewers="0"):
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "GITHUB_REF": ref, "GITHUB_REPOSITORY": "o/r",
                       "ARON_FINAL_ACCOUNT": final, "ARON_FINAL_REQUIRE_REVIEWER": req, "FAKE_REVIEWERS": reviewers}
                return subprocess.run(["bash", guard, "final"], env=env, capture_output=True, text=True, timeout=30).returncode
            self.assertEqual(run(), 0)
            self.assertNotEqual(run(final=""), 0, "switch off")
            self.assertNotEqual(run(ref="refs/heads/main"), 0, "only the integration branch")
            self.assertNotEqual(run(ref="refs/tags/server-v1.0.0"), 0)
            self.assertNotEqual(run(req="true", reviewers="0"), 0, "reviewer switch on, no reviewer: refused")
            self.assertEqual(run(req="true", reviewers="1"), 0)

    def test_bootstrap_writes_only_into_the_environment_and_refuses_the_test_names(self):
        b = self.text("infra/bootstrap-azure.ps1")
        self.assertIn("-ne 'rg-aron-final'", b)
        for line in b.splitlines():
            if line.startswith(("gh secret set", "gh variable set")):
                self.assertIn("--env $Environment", line, "repository-wide write: " + line)
        self.assertIn("[Parameter(Mandatory = $true)]", b)
        self.assertNotRegex(b, r"\[string\]\$SubscriptionId\s*=")
        self.assertIn("this subscription holds rg-aron-dev", b)
        self.assertIn("if ($Environment -in @('azure-dev', 'azure-final')) {", b, "the pilot environment is created like dev, without a reviewer")

    def test_final_move_script_is_one_idempotent_stop_on_first_failure_script(self):
        m = self.text("tools/final-move.ps1")
        self.assertIn("Read-Host 'Final Azure subscription id", m)
        self.assertIn("Read-Host 'Monitored e-mail address", m)
        self.assertNotRegex(m, r"\$sub\s*=\s*'")
        self.assertNotIn("Out-File", m)
        self.assertNotIn("Set-Content", m)
        order = ["Step 1 'Checks'", "Step 2 'Bootstrap", "Step 3 'Switch", "Step 4 'GitHub environment app-release", "Step 5 'Deploy",
                 "Step 6 'API host", "Step 7 'Release APK"]
        pos = [m.index(o) for o in order]
        self.assertEqual(pos, sorted(pos))
        self.assertIn("-Environment azure-final", m)
        self.assertIn("-AppReleaseOnly", m)
        self.assertIn("gh variable set ARON_FINAL_ACCOUNT --body true", m)
        self.assertIn("gh variable set ARON_PROD_API_BASE_URL", m)
        self.assertIn("-f environment=final", m)
        self.assertIn("gh run watch $runId --exit-status", m)
        self.assertIn("function Fail", m)
        self.assertNotIn("--env azure-dev", m)
        self.assertNotRegex(m, r"gh (secret|variable) set AZURE_")
        g = self.text("tools/github-governance.ps1")
        self.assertIn("[switch]$AppReleaseOnly", g)
        self.assertLess(g.index("if ($AppReleaseOnly)"), g.index("if ($MakePrivate)"), "app-release only runs before main, protection and stage/prod")

    def test_print_api_host_reads_the_apps_deployment_and_changes_nothing(self):
        import subprocess, tempfile, stat
        script = str(ROOT / "infra" / "scripts" / "print-api-host.sh")
        src = self.text("infra/scripts/print-api-host.sh")
        for w in (" create", " update", " delete", " set "):
            self.assertNotIn("az" + w, src)
        with tempfile.TemporaryDirectory() as d:
            az = Path(d) / "az"
            az.write_text("#!/usr/bin/env bash\necho \"$FAKE_HOST\"\n")
            az.chmod(az.stat().st_mode | stat.S_IEXEC)
            env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"]}
            ok = subprocess.run(["bash", script], env={**env, "FAKE_HOST": "fde-aron-final-abc123.z01.azurefd.net"}, capture_output=True, text=True, timeout=30)
            self.assertEqual(ok.returncode, 0, ok.stderr)
            self.assertEqual(ok.stdout.strip(), "https://fde-aron-final-abc123.z01.azurefd.net")
            bad = subprocess.run(["bash", script], env={**env, "FAKE_HOST": ""}, capture_output=True, text=True, timeout=30)
            self.assertNotEqual(bad.returncode, 0)

    def test_apsis_landing_is_private_entra_only_and_accepts_the_pilot_group(self):
        b = self.text("infra/apsis-landing.bicep")
        self.assertIn("allowBlobPublicAccess: false", b)
        self.assertIn("allowSharedKeyAccess: false", b)
        self.assertIn("defaultAction: 'Deny'", b)
        self.assertIn("rg-aron-final", self.text("infra/scripts/apsis-landing.sh"))

    def test_ops_diagnose_validate_step_accepts_empty_defaults_and_refuses_bad_names(self):
        import subprocess
        w = self.text(".github/workflows/ops-diagnose.yml")
        step = w[w.index("- name: Validate the inputs"):]
        run = step[step.index("run: |\n") + len("run: |\n"):]
        lines = []
        for ln in run.splitlines():
            if ln.startswith("          "):
                lines.append(ln[10:])
            else:
                break
        script = "\n".join(lines)
        base = {"SINCE": "", "UNTIL": "", "JOB_PREFIX": "", "WORKER_APP": "", "API_APP": ""}

        def go(**kw):
            return subprocess.run(["bash", "-e", "-c", script], env={**os.environ, **base, **kw}, capture_output=True, text=True, timeout=30).returncode
        self.assertEqual(go(), 0, "the workflow's own defaults are empty: a default run must pass")
        self.assertEqual(go(JOB_PREFIX="caj-aron-dev-migrate", WORKER_APP="ca-aron-dev-worker", API_APP="ca-aron-dev-api"), 0)
        self.assertNotEqual(go(API_APP="ca-aron-dev-api'; x"), 0)
        self.assertNotEqual(go(WORKER_APP="Bad_Name"), 0)
        self.assertNotEqual(go(SINCE="yesterday"), 0)

    def test_release_tag_default_matches_the_release_app_guard_and_is_checked_before_tagging(self):
        guard = re.search(r"\[\[ \"\$\{REF\}\" =~ (\^refs/tags/app-v\S+?\$) \]\]", self.text(".github/workflows/release-app.yml"))
        self.assertIsNotNone(guard, "the guard regex of release-app.yml was not found")
        rx = guard.group(1).replace("^refs/tags/", "^")
        m = self.text("tools/final-move.ps1")
        default = re.search(r"\[string\]\$ReleaseTag = '([^']+)'", m).group(1)
        self.assertRegex(default, rx, "the default release tag must be one release-app.yml builds")
        self.assertIn("-cnotmatch '" + rx + "'", m, "final-move checks exactly the pattern of the guard, case-sensitively like bash")
        self.assertLess(m.index("-cnotmatch '" + rx + "'"), m.index("Step 2 'Bootstrap"), "checked before anything is created")
        self.assertNotIn("pilot", default)
        self.assertNotIn("pilot.1", self.text("docs/setup/move-to-final-account.md"))

    def test_final_move_picks_the_deploy_run_by_id_not_by_clock_and_reads_the_host_with_az(self):
        m = self.text("tools/final-move.ps1")
        self.assertNotIn("[datetime]", m)
        self.assertNotIn("$since", m)
        self.assertIn("Select-NewRunId -Before $before -Json $nowJson", m)
        self.assertIn(". (Join-Path $PSScriptRoot 'ps-json.ps1')", m)
        self.assertLess(m.index("$before = @(Get-RunIds $listJson)"), m.index("gh workflow run deploy.yml"), "existing runs are remembered BEFORE the dispatch")
        self.assertLess(m.index("could not list the existing deploy runs; nothing was dispatched"), m.index("gh workflow run deploy.yml"), "a failed pre-dispatch list stops the script before the dispatch")
        lib = self.text("tools/ps-json.ps1")
        self.assertIn("$Before -notcontains $id", lib)
        self.assertNotIn("[datetime]", lib)
        s6 = m[m.index("Step 6 'API host"):m.index("Step 7 'Release APK")]
        self.assertNotRegex(s6, r"(?m)^[^#\n]*\bbash\b", "step 6 uses az, not bash")
        self.assertIn("az deployment group show -g rg-aron-final -n aron-apps", s6)

    def test_bootstrap_keeps_reviewers_on_rerun_and_leaves_no_file_in_the_repository(self):
        b = self.text("infra/bootstrap-azure.ps1")
        self.assertLess(b.index('gh api "repos/$Repo/environments/$Environment" 2>$null'), b.index('gh api --method PUT "repos/$Repo/environments/$Environment"'))
        self.assertIn("$keep['reviewers'] = $rev", b)
        self.assertIn('Join-Path $env:TEMP "aron-quota-$Location.txt"', b)
        self.assertNotIn('"quota-$Location.txt"', b)

    def test_ci_parses_every_own_powershell_script_and_runs_the_analyzer_at_error_severity(self):
        ci = self.text(".github/workflows/ci.yml")
        self.assertIn("-RequiredVersion 1.22.0", ci)
        self.assertIn("./tools/ci/ps-check.ps1", ci)
        self.assertIn("tools/[^/]*\\.ps1$", ci, "a change to a tools/*.ps1 script runs the infra job")
        ps = self.text("tools/ci/ps-check.ps1")
        self.assertIn("[System.Management.Automation.Language.Parser]::ParseFile", ps)
        self.assertIn("Invoke-ScriptAnalyzer -Path $f -Severity Error", ps)
        self.assertIn("-notlike '.claude/skills/*'", ps)
        self.assertIn("exit 1", ps)

    def test_no_json_array_is_piped_straight_from_convertfrom_json_in_our_laptop_scripts(self):
        # Windows PowerShell 5.1 hands `... | ConvertFrom-Json | <cmdlet>` a JSON ARRAY as ONE object; the scripts use ConvertFrom-JsonList (tools/ps-json.ps1).
        for rel in ("infra/bootstrap-azure.ps1", "tools/final-move.ps1"):
            for n, line in enumerate(self.text(rel).splitlines(), 1):
                if line.lstrip().startswith("#"):
                    continue
                self.assertNotRegex(line, r"ConvertFrom-Json\s*\|\s*(Where-Object|ForEach-Object|Select-Object)", f"{rel}:{n}")
                self.assertNotRegex(line, r"@\([^)]*\|\s*ConvertFrom-Json\s*\)\.Count", f"{rel}:{n}")
        b = self.text("infra/bootstrap-azure.ps1")
        self.assertIn("'prevent_self_review'", b, "a re-run keeps the owner's self-review setting")
        self.assertIn("tools') 'ps-json.ps1'", b)

    def test_ci_runs_the_json_self_test_under_pwsh_7_and_windows_powershell_5_1(self):
        ci = self.text(".github/workflows/ci.yml")
        self.assertIn("./tools/ci/test-ps-json.ps1", ci)
        job = ci[ci.index("  powershell51:"):]
        self.assertIn("runs-on: windows-2022", job)
        self.assertIn("shell: powershell", job)
        self.assertIn("needs.changes.outputs.ps == 'true'", job, "only when a .ps1 changed")
        self.assertIn("./tools/ci/ps-check.ps1 -ParseOnly", job)
        self.assertIn("./tools/ci/test-ps-json.ps1", job)
        self.assertIn("ps: ${{ steps.filter.outputs.ps }}", ci)
        self.assertIn("ps=true", ci, "a run of everything includes it")
        st = self.text("tools/ci/test-ps-json.ps1")
        for case in ("'0 old + 1 new'", "'1 old + 1 new'", "'3 old + 1 new'", "the 5.1 trap"):
            self.assertIn(case, st)

    def test_runbook_says_plainly_that_final_uses_the_test_secrets_until_set(self):
        r = self.text("docs/setup/move-to-final-account.md")
        self.assertIn("runs on the TEST account's Maps, Firebase (push) and Play Integrity", r)

    def test_runbook_has_no_device_owner_steps_and_names_three_owner_actions(self):
        r = self.text("docs/setup/move-to-final-account.md")
        self.assertIn("## The owner does three things", r)
        self.assertIn("no device owner, no provisioning QR, no factory reset", r)
        self.assertIn("USD 5,000", r)
        self.assertIn("ARON_FINAL_REQUIRE_REVIEWER", r)


class RetiredTestAccountAndVersionControl(unittest.TestCase):
    """D-OWNER-FINAL-ONLY-01..04 (owner, 2026-12-04): the final account is the only cloud target, and every server deploy and
    every APK is traceable to a tag (docs/30 s1a, s2a)."""

    def text(self, rel):
        return (ROOT / rel).read_text(encoding="utf-8").replace("\r\n", "\n")

    def step(self, workflow, name):
        """The shell of one `run: |` step, unindented."""
        w = self.text(f".github/workflows/{workflow}")
        step = w[w.index(f"- name: {name}"):]
        body = step[step.index("run: |\n") + len("run: |\n"):]
        lines = []
        for ln in body.splitlines():
            if ln.strip() and not ln.startswith("          "):
                break
            lines.append(ln[10:])
        return "\n".join(lines)

    def test_deploy_scripts_refuse_the_retired_profiles(self):
        import subprocess
        base = {k: v for k, v in os.environ.items() if k not in ("AZURE_RESOURCE_GROUP", "AZURE_SUBSCRIPTION_ID", "ARON_FINAL_ACCOUNT")}
        for prof in ("dev", "dev-lite"):
            r = subprocess.run(["bash", str(ROOT / "infra" / "deploy.sh"), prof],
                               env=dict(base, AZURE_RESOURCE_GROUP="rg-aron-dev", ARON_ALERT_EMAILS="x@example.com", ARON_FINAL_ACCOUNT="true"),
                               capture_output=True, text=True, cwd=ROOT, timeout=60)
            self.assertEqual(r.returncode, 1, prof)
            self.assertIn(f"profile {prof} is retired", r.stdout + r.stderr, "refused before any Azure call")
        d = self.text("infra/deploy.sh")
        self.assertIn('PROFILE="${1:-final}"', d, "no argument no longer means the test account")
        self.assertLess(d.index("is retired: the test account"), d.index("need AZURE_RESOURCE_GROUP"))
        for name in ("dev.bicepparam", "dev-lite.bicepparam", "dev.apps.bicepparam", "dev-lite.apps.bicepparam"):
            self.assertTrue(self.text(f"infra/params/{name}").startswith("// RETIRED 2026-12-04 (owner, D-OWNER-FINAL-ONLY-01)"), name)

    def test_deploy_first_step_refuses_retired_and_unknown_profiles_and_bad_release_tags(self):
        import subprocess
        import tempfile
        import stat
        script = self.step("deploy.yml", "Deploy only from the integration branch")
        integ = f"refs/heads/{INTEGRATION_BRANCH}"
        with tempfile.TemporaryDirectory() as d:
            gh = Path(d) / "gh"
            gh.write_text("#!/usr/bin/env bash\necho \"${FAKE_REVIEWERS:-0}\"\n")
            gh.chmod(gh.stat().st_mode | stat.S_IEXEC)

            def run(env_name, ref=integ, event="workflow_dispatch", final="true", tag="", rollback="", req="", reviewers="0", workflow="deploy"):
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "ENV_NAME": env_name, "REF": ref, "FINAL": final,
                       "GITHUB_EVENT_NAME": event, "GITHUB_REPOSITORY": "o/r", "GITHUB_WORKFLOW": workflow, "INTEGRATION_BRANCH": INTEGRATION_BRANCH,
                       "RELEASE_TAG": tag, "ROLLBACK_SHA": rollback, "REQUIRE_REVIEWER": req, "FAKE_REVIEWERS": reviewers}
                return subprocess.run(["bash", "-e", "-c", script], env=env, capture_output=True, text=True, timeout=30)
            self.assertEqual(run("final").returncode, 0)
            for prof in ("dev", "dev-lite", "", "bogus", "final2"):
                r = run(prof)
                self.assertNotEqual(r.returncode, 0, repr(prof))
                self.assertIn("is not deployable", r.stdout, repr(prof))
            self.assertNotEqual(run("final", ref="refs/heads/main").returncode, 0)
            self.assertNotEqual(run("final", ref="refs/heads/lane/x").returncode, 0)
            self.assertNotEqual(run("final", ref="refs/tags/server-v1.0.0").returncode, 0, "final is dispatched from the integration branch; the tag is an input")
            self.assertNotEqual(run("final", final="").returncode, 0, "switch off")
            self.assertNotEqual(run("final", event="workflow_call").returncode, 0)
            self.assertNotEqual(run("final", event="schedule").returncode, 0)
            self.assertNotEqual(run("final", req="true", reviewers="0").returncode, 0, "reviewer switch on, no reviewer")
            self.assertEqual(run("final", req="true", reviewers="1").returncode, 0)
            self.assertEqual(run("final", tag="server-v1.2.3").returncode, 0)
            for bad in ("v1.2.3", "server-v1.2", "app-v1.2.3", "server-v1.2.3-rc1", "main", "server-v1.2.3 x", "refs/tags/server-v1.2.3"):
                self.assertNotEqual(run("final", tag=bad).returncode, 0, bad)
            self.assertNotEqual(run("final", tag="server-v1.2.3", rollback="c992c9cf8f6f1c1ce3983606e54b091593896bd0").returncode, 0)
            self.assertNotEqual(run("stage", ref="refs/heads/main", reviewers="1", tag="server-v1.2.3").returncode, 0, "release_tag is for final only")
            self.assertEqual(run("stage", ref="refs/heads/main", reviewers="1").returncode, 0)
            self.assertNotEqual(run("stage", ref="refs/heads/main", reviewers="0").returncode, 0)
            self.assertNotEqual(run("stage", ref=integ, reviewers="1").returncode, 0)
            self.assertNotEqual(run("prod", ref="refs/tags/server-v1.0.0", reviewers="1").returncode, 0, "prod only through promote-prod")
            self.assertEqual(run("prod", ref="refs/tags/server-v1.0.0", reviewers="1", workflow="promote-prod", event="workflow_call").returncode, 0)

    def test_release_identity_is_the_tag_on_main_or_the_commit(self):
        """The step runs in a real repository: an integration branch, a main that holds the first commits, tags."""
        import subprocess
        import tempfile
        d = self.text(".github/workflows/deploy.yml")
        self.assertLess(d.index("- name: Release identity"), d.index("azure/login@"), "decided before any Azure sign-in")
        self.assertLess(d.index("fetch-depth: 0"), d.index("- name: Release identity"), "full history and tags are there")
        self.assertIn("RELEASE_TAG: ${{ github.event_name == 'workflow_dispatch' && inputs.release_tag || '' }}", d)
        script = self.step("deploy.yml", "Release identity")
        with tempfile.TemporaryDirectory() as t:
            origin, work = Path(t) / "origin.git", Path(t) / "work"
            genv = {**os.environ, "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.com", "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@example.com",
                    "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_SYSTEM": os.devnull}

            def git(*args, cwd=work):
                return subprocess.run(["git", *args], cwd=cwd, env=genv, capture_output=True, text=True, check=True).stdout.strip()
            subprocess.run(["git", "init", "-q", "--bare", str(origin)], env=genv, check=True)
            work.mkdir()
            git("init", "-q", "-b", "int")
            git("remote", "add", "origin", str(origin))
            shas = []
            for i in range(4):
                (work / "f").write_text(str(i))
                git("add", "f")
                git("commit", "-q", "-m", f"c{i}")
                shas.append(git("rev-parse", "HEAD"))
            git("tag", "server-v1.0.0", shas[1])       # on main and on int: a release
            git("tag", "server-v1.1.0", shas[3])       # on int only: not merged by the gate yet
            git("tag", "app-v1.0.0", shas[2])          # an app tag is never a server release
            git("push", "-q", "origin", "int", "--tags")

            def run(head, tag="", with_main=True, rollback=""):
                if with_main:
                    git("push", "-q", "-f", "origin", f"{shas[2]}:refs/heads/main")
                else:
                    subprocess.run(["git", "push", "-q", "origin", ":refs/heads/main"], cwd=work, env=genv, capture_output=True)
                git("checkout", "-q", "--detach", head)
                out, summ = Path(t) / "out", Path(t) / "summary"
                out.write_text("")
                summ.write_text("")
                env = {**genv, "GITHUB_SHA": head, "GITHUB_REF": "refs/heads/int", "RELEASE_TAG": tag, "ROLLBACK_SHA": rollback, "ENV_NAME": "final",
                       "GITHUB_OUTPUT": str(out), "GITHUB_STEP_SUMMARY": str(summ)}
                r = subprocess.run(["bash", "-e", "-c", script], cwd=work, env=env, capture_output=True, text=True, timeout=60)
                summary.append(summ.read_text())
                return r, dict(ln.split("=", 1) for ln in out.read_text().splitlines()), git("rev-parse", "HEAD")
            summary = []
            # no tag asked for: the head is deployed; its tag is recorded only when the commit is on main
            r, o, head = run(shas[1])
            self.assertEqual((r.returncode, o), (0, {"sha": shas[1], "release": "server-v1.0.0"}), r.stdout + r.stderr)
            r, o, head = run(shas[3])
            self.assertEqual((r.returncode, o, head), (0, {"sha": shas[3], "release": shas[3]}, shas[3]), r.stdout + r.stderr)
            self.assertIn("not on main", r.stdout)
            r, o, head = run(shas[2])
            self.assertEqual((r.returncode, o), (0, {"sha": shas[2], "release": shas[2]}), "an app tag is not a server release")
            # a release deploy: the tagged commit is checked out and deployed
            r, o, head = run(shas[3], tag="server-v1.0.0")
            self.assertEqual((r.returncode, o, head), (0, {"sha": shas[1], "release": "server-v1.0.0"}, shas[1]), r.stdout + r.stderr)
            self.assertIn(f"Deploying server-v1.0.0 on final (commit {shas[1]})", summary[-1])
            # a rollback is named after the commit it goes back to, never after the head it was started from; sha stays the
            # head (deploy.sh proves the rollback commit is an earlier commit of it) and nothing else is checked out
            git("tag", "server-v1.0.1", shas[2])       # the head of this run: tagged and on main
            r, o, head = run(shas[2], rollback=shas[0])
            self.assertEqual((r.returncode, o, head), (0, {"sha": shas[2], "release": shas[0]}, shas[2]), r.stdout + r.stderr)
            self.assertIn(f"Rolling back to {shas[0]} on final (commit {shas[0]})", summary[-1])
            self.assertNotIn("server-v1.0.1", summary[-1], "the tag of the head is not the name of a rollback")
            r, o, head = run(shas[2], rollback=shas[1])
            self.assertEqual((r.returncode, o), (0, {"sha": shas[2], "release": "server-v1.0.0"}), "back to a released commit: its own tag")
            self.assertIn(f"Rolling back to server-v1.0.0 on final (commit {shas[1]})", summary[-1])
            r, o, head = run(shas[2])
            self.assertEqual((r.returncode, o), (0, {"sha": shas[2], "release": "server-v1.0.1"}), "without a rollback the head keeps its tag")
            for bad in (shas[3], shas[0][:12], "server-v1.0.0"):   # ahead of the head, a short id, not a commit id
                r, o, head = run(shas[2], rollback=bad)
                self.assertNotEqual(r.returncode, 0, bad)
                self.assertEqual((o, head), ({}, shas[2]), "a refused rollback emits nothing")
            git("tag", "-d", "server-v1.0.1")
            # refused: a tag that is not on main, a tag that does not exist, a tag ahead of the run's branch, and no main at all
            for head_i, tag in ((3, "server-v1.1.0"), (3, "server-v9.9.9"), (0, "server-v1.0.0")):
                r, o, head = run(shas[head_i], tag=tag)
                self.assertNotEqual(r.returncode, 0, tag)
                self.assertEqual((o, head), ({}, shas[head_i]), "nothing is emitted and nothing is checked out on a refusal")
            r, o, head = run(shas[3], tag="server-v1.0.0", with_main=False)
            self.assertNotEqual(r.returncode, 0, "no main: a release cannot be proven, so it is refused")
            r, o, head = run(shas[1], with_main=False)
            self.assertEqual((r.returncode, o), (0, {"sha": shas[1], "release": shas[1]}), "no main: a plain deploy still works and records the commit")

    def test_app_release_version_code_is_above_every_ci_build_and_every_release(self):
        import subprocess
        import tempfile
        import stat
        ra = self.text(".github/workflows/release-app.yml")
        self.assertIn("The FIRST release\n# tag is therefore app-v1.0.0", ra)
        script = self.step("release-app.yml", "Version from the tag")
        with tempfile.TemporaryDirectory() as d:
            gh = Path(d) / "gh"
            # a stand-in for `gh api ... --jq ...`: the run number for the workflow-runs call, the tag list for the releases call
            gh.write_text("#!/usr/bin/env bash\ncase \"$*\" in\n  *workflows/ci.yml/runs*) [ \"$FAKE_CI\" = fail ] && exit 1; echo \"$FAKE_CI\";;\n"
                          "  *releases*) [ \"$FAKE_TAGS\" = fail ] && exit 1; printf '%s\\n' $FAKE_TAGS;;\n  *) exit 2;;\nesac\n")
            gh.chmod(gh.stat().st_mode | stat.S_IEXEC)

            def run(tag, ci="2802", tags=""):
                envf = Path(d) / "env"
                envf.write_text("")
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "GITHUB_REF_NAME": tag, "GITHUB_REPOSITORY": "o/r",
                       "GITHUB_ENV": str(envf), "FAKE_CI": ci, "FAKE_TAGS": tags}
                r = subprocess.run(["bash", "-e", "-o", "pipefail", "-c", script], env=env, capture_output=True, text=True, timeout=30)
                return r.returncode, dict(ln.split("=", 1) for ln in envf.read_text().splitlines()), r.stdout + r.stderr
            self.assertEqual(run("app-v1.0.0")[:2], (0, {"VERSION_NAME": "1.0.0", "VERSION_CODE": "10000"}), "the first release")
            self.assertEqual(run("app-v2.13.7")[1], {"VERSION_NAME": "2.13.7", "VERSION_CODE": "21307"})
            self.assertEqual(run("app-v1.08.09")[1], {"VERSION_NAME": "1.8.9", "VERSION_CODE": "10809"}, "a leading zero is decimal, not octal")
            for tag in ("app-v0.1.0", "app-v0.28.2", "app-v0.99.99"):
                rc, env, out = run(tag)
                self.assertNotEqual(rc, 0, f"{tag}: 0.x.y is the name range of the CI builds, and most of it is below CI build 2802")
                self.assertEqual(env, {})
                self.assertIn("major version 0", out)
            rc, env, out = run("app-v1.0.0", ci="10000")
            self.assertNotEqual(rc, 0, "equal is refused too")
            self.assertEqual(env, {})
            self.assertIn("not above the newest CI build", out)
            self.assertEqual(run("app-v1.0.1", ci="10000")[0], 0)
            self.assertNotEqual(run("app-v1.0.0", ci="fail")[0], 0, "an unreadable run number is a refusal")
            self.assertNotEqual(run("app-v1.0.0", ci="")[0], 0)
            self.assertNotEqual(run("app-v1.0.0", tags="fail")[0], 0, "an unreadable release list is a refusal")
            self.assertNotEqual(run("app-v1.100.0")[0], 0, "minor above 99 would collide with the next major")
            self.assertNotEqual(run("app-v1.0.100")[0], 0)
            self.assertEqual(run("app-v1.1.0", tags="app-v1.0.0 app-v1.0.9 server-v9.9.9 baseline-2026-10-06")[0], 0, "only app releases count")
            self.assertNotEqual(run("app-v1.0.9", tags="app-v1.0.0 app-v1.0.9")[0], 0, "never the same code twice")
            self.assertNotEqual(run("app-v1.0.5", tags="app-v1.1.0")[0], 0, "never below a published release")
        # the scheme the three apps are built with, and the CI scheme it must stay above
        self.assertIn('-Paron.versionName="${VERSION_NAME}" -Paron.versionCode="${VERSION_CODE}"', ra)
        self.assertIn("ARON_VERSION_CODE: ${{ github.run_number }}", self.text(".github/workflows/ci.yml"))

    def test_release_notes_and_changelog_exist_in_the_shape_the_release_needs(self):
        ra = self.text(".github/workflows/release-app.yml")
        self.assertIn('notes="docs/releases/${GITHUB_REF_NAME}.md"', ra)
        first = self.text("docs/releases/app-v1.0.0.md")
        template = self.text("docs/releases/TEMPLATE.md")
        for body, name in ((first, "app-v1.0.0.md"), (template, "TEMPLATE.md")):
            self.assertIn("## English", body, name)
            self.assertIn("## বাংলা", body, f"{name}: the notes are in Bangla and English (docs/30 s3)")
        self.assertNotIn("<", first.replace("<=", ""), "the first entry has no unfilled placeholder")
        self.assertIn("versionCode 10000", first)
        log = self.text("CHANGELOG.md")
        self.assertIn("https://keepachangelog.com/en/1.1.0/", log)
        self.assertRegex(log, r"(?m)^## \[Unreleased\]$")
        for section in ("### Added", "### Changed", "### Removed"):
            self.assertIn(section, log)
        for needle in ("audience", "D-OWNER-FINAL-ONLY-01", "server-vX.Y.Z", "app-vX.Y.Z"):
            self.assertIn(needle, log)
        self.assertNotRegex(log + first + template, "\u2014", "no em dash (repository writing style)")

    def test_governance_required_checks_are_the_real_job_names_and_final_reviewer_is_idempotent(self):
        g = self.text("tools/github-governance.ps1")
        ci = self.text(".github/workflows/ci.yml")
        block = g[g.index("    contexts = @("):g.index("  enforce_admins")]
        contexts = re.findall(r"(?m)^      '([^']+)',?$", block)
        names = {n.strip() for n in re.findall(r"(?m)^    name: (.+)$", ci)}
        self.assertEqual(len(names), len(re.findall(r"(?m)^  [a-z0-9-]+:$", ci[ci.index("\njobs:\n"):])), "every ci job has its own name")
        self.assertEqual(len(contexts), len(set(contexts)))
        for c in contexts:
            self.assertIn(c, names, f"required check '{c}' is not the name of a ci.yml job: it would never report")
        # required = every job GitHub always reports under one fixed name; a matrix job and the web build job are covered by aggregators
        fixed = {n for n in names if "${{" not in n} - {"Web (lint, types, tests, build)"}
        self.assertEqual(set(contexts), fixed)
        self.assertIn("Detect changed areas", contexts, "a failed changes job skips every other job, and a skipped required check passes")
        for agg, nxt, needs, name in (("jvm-analytics-check", "android", "needs: [changes, jvm-analytics]", "Backend analytics tests"),
                                      ("web-check", "images", "needs: [changes, web, web-e2e]", "Web (lint, types, tests, build, e2e)")):
            job = ci[ci.index(f"\n  {agg}:"):ci.index(f"\n  {nxt}:")]
            self.assertIn(f"    {needs}\n", job)
            self.assertIn("    if: always()\n", job, "the aggregator reports whether its parts ran, failed or were skipped")
            self.assertIn(f"    name: {name}\n", job)
            self.assertIn(name, contexts)
        for shard in ('"Backend analytics tests (a)"', '"Backend analytics tests (b)"', '"Web e2e (shard 1 of 5)"', '"Web e2e (shard 5 of 5)"'):
            self.assertIn(shard, g.replace("\n    # ", " "), "the shard names are written down as GitHub reports them, as NOT required")
            self.assertNotIn(shard.strip('"'), block, "a shard is never a required check")
        # -FinalReviewer
        self.assertIn("[switch]$FinalReviewer", g)
        fr = g[g.index("if ($FinalReviewer) {"):g.index("if ($AppReleaseOnly) {")]
        self.assertLess(g.index("if ($FinalReviewer) {"), g.index("if ($AppReleaseOnly) {"), "-FinalReviewer -AppReleaseOnly does both and nothing else")
        self.assertIn("reviewers = @(@{ type = 'User'; id = $OwnerId })", fr)
        self.assertIn('Api PUT "repos/$Repo/environments/azure-final" $finalBody', fr)
        self.assertLess(fr.index('gh api "repos/$Repo/environments/azure-final" 2>$null'), fr.index("Api PUT"), "never creates the environment: it must exist with its Azure identity")
        self.assertIn("$policies -notcontains $Int", fr, "the branch policy is added only when missing")
        self.assertLess(fr.index("Api PUT"), fr.index("ARON_FINAL_REQUIRE_REVIEWER'; value = 'true'"), "the reviewer first, the switch second (fail closed in between)")
        self.assertIn("ARON_FINAL_REQUIRE_REVIEWER was NOT changed", fr)
        self.assertIn('Api PATCH "repos/$Repo/actions/variables/ARON_FINAL_REQUIRE_REVIEWER"', fr)
        self.assertIn('Api POST "repos/$Repo/actions/variables"', fr)
        self.assertNotRegex(g, r"(?i)--method\s+DELETE|Api DELETE|gh (secret|variable|api -X) (delete|remove)", "the governance script never deletes")
        self.assertNotIn("azure-dev/", g, "the retired environment is not touched")

    def test_retirement_runbook_is_scoped_to_the_two_groups_and_changes_nothing_by_itself(self):
        r = self.text("docs/runbooks/retire-dev-account.md")
        sub = "fdd05880-48dd-46bd-be4c-36f7039e71d7"
        commands = [ln.strip() for ln in r.splitlines() if re.match(r"\s*(az|gh) ", ln)]
        self.assertGreaterEqual(len(commands), 12)
        for c in commands:
            if c.startswith("az ") and not c.startswith(("az account show", "az ad ", "az login")):
                self.assertTrue(f"--subscription {sub}" in c or f"/subscriptions/{sub}" in c, f"an az command without the pinned subscription: {c}")
        deleted_groups = re.findall(r"az group delete --name (\S+)", r)
        self.assertEqual(sorted(set(deleted_groups)), ["rg-aron-dev", "rg-aron-scope-probe"], "only these two groups; every other group in that subscription is unrelated")
        self.assertNotRegex(r, r"az group delete[^\n]*(final|stage|prod)")
        for needle in ("az keyvault purge", "sp-aron-github-dev", "az ad app delete",
                       "gh secret delete AZURE_CLIENT_ID", "gh secret delete AZURE_TENANT_ID", "gh secret delete AZURE_SUBSCRIPTION_ID",
                       "gh variable delete AZURE_RESOURCE_GROUP", "environments/azure-dev", "Do not run any of this without the owner"):
            self.assertIn(needle, r)
        for c in commands:
            if c.startswith("gh secret delete") or c.startswith("gh variable delete"):
                self.assertNotIn("--env", c, "the repository-level values are deleted, never those of azure-final")
        self.assertNotIn("\u2014", r)
        # the environment table of the design
        d30 = self.text("docs/30-environments-git-release.md")
        table = d30[d30.index("### 1a."):d30.index("## 2.")]
        for word in ("| local |", "| dev |", "| qa |", "| pre-prod |", "| prod |"):
            self.assertIn(word, table)
        self.assertIn("one Container Apps environment per region", table)
        self.assertIn("AZURE_LOCATION", table)
        self.assertIn("D-OWNER-FINAL-ONLY-01", self.text("DECISIONS.md"))
        self.assertTrue((ROOT / "docs" / "status" / "retire-dev.md").exists())


OPS_COMMAND = ["java", "-Djava.io.tmpdir=/tmp/aron-ops/tmp", "-cp", "/opt/aron/app/lib/*", "com.aktcl.aron.backend.app.OpsRunnerKt"]
OPS_LINE = r"^ops: [A-Za-z0-9 _.,:;=()|/+-]{0,300}$"


class OpsRunnerJob(unittest.TestCase):
    """D-REAL-ACCOUNTS-13: the in-VNet job of the real-account run. Off by default, final only, own identity, inert as deployed."""

    def res(self):
        return load("apps.json")["resources"]

    def container(self):
        (c,) = self.res()["opsRunner"]["properties"]["template"]["containers"]
        return c

    def test_exists_only_in_final_and_only_when_switched_on(self):
        res = self.res()
        for k in ("pg", "idOps", "opsAcrPull", "opsSecret", "opsKvRead", "opsRunner"):
            self.assertEqual(res[k]["condition"], "[variables('opsRunnerOn')]", k)
        self.assertEqual(load("apps.json")["variables"]["opsRunnerOn"],
                         "[and(equals(parameters('environmentName'), 'final'), parameters('opsRunnerEnabled'))]",
                         "never in dev, stage or prod, whatever the parameters say")
        self.assertIs(param_default("apps.json", "opsRunnerEnabled"), False)
        for f in ("dev", "dev-lite", "stage", "stage-lite", "prod", "final"):
            p = params(f"{f}.apps.parameters.json")
            self.assertIs(p.get("opsRunnerEnabled", False), False, f"no profile enables the ops runner by default: {f}")
            self.assertEqual(p.get("opsInputContainerUrl", ""), "", f)
            self.assertEqual(p.get("opsOutputContainerUrl", ""), "", f)
        final = (ROOT / "infra" / "params" / "final.apps.bicepparam").read_text(encoding="utf-8")
        self.assertIn("param opsRunnerEnabled = readEnvironmentVariable('ARON_OPS_RUNNER', '') == 'true'", final, "exactly `true`, nothing else")
        for f in ("dev", "dev-lite", "stage", "stage-lite", "prod"):
            self.assertNotIn("opsRunner", (ROOT / "infra" / "params" / f"{f}.apps.bicepparam").read_text(encoding="utf-8"), f)
        d = (WORKFLOWS / "deploy.yml").read_text(encoding="utf-8")
        for v in ("ARON_OPS_RUNNER", "ARON_OPS_DB_SECRET", "ARON_OPS_INPUT_URL", "ARON_OPS_OUTPUT_URL"):
            self.assertIn(f"      {v}: ${{{{ vars.{v} }}}}\n", d, "the switch and the locators are repository variables, never inputs")
        v = (ROOT / "infra" / "validate.sh").read_text(encoding="utf-8")
        self.assertIn("ARON_OPS_RUNNER= ARON_OPS_DB_SECRET= ARON_OPS_INPUT_URL= ARON_OPS_OUTPUT_URL=", v, "an unset variable arrives empty and must compile")

    def test_job_is_manual_bounded_never_retried_and_holds_one_secret(self):
        job = self.res()["opsRunner"]
        cfg = job["properties"]["configuration"]
        self.assertEqual(cfg["triggerType"], "Manual")
        self.assertEqual(cfg["replicaTimeout"], 7200)
        self.assertEqual(cfg["replicaRetryLimit"], 0, "an apply is never run twice by the platform")
        self.assertEqual(cfg["manualTriggerConfig"], {"parallelism": 1, "replicaCompletionCount": 1})
        self.assertEqual(len(cfg["secrets"]), 1, "exactly one Key Vault reference: the database URL")
        self.assertIn("kvSecret('db-direct-url', variables('opsSecretName')", cfg["secrets"][0])
        self.assertIn("idOpsRunner", cfg["secrets"][0], "read with the job's own identity")
        self.assertEqual(job["properties"]["workloadProfileName"], "Consumption")
        self.assertNotIn("volumes", job["properties"]["template"], "an execution override would drop a mount: the runner works on the container's own disk")
        text = json.dumps(job)
        self.assertNotRegex(text, r"(?i)password|accountkey|sig=|--verbose|LOG_LEVEL")

    def test_command_is_fixed_and_the_same_in_the_smoke_and_the_start_script(self):
        c = self.container()
        self.assertEqual(c["command"], "[variables('opsRunnerCommand')]")
        self.assertEqual(load("apps.json")["variables"]["opsRunnerCommand"], OPS_COMMAND)
        self.assertNotIn("args", c)
        self.assertEqual(c["image"], "[parameters('backendImage')]", "the one backend image, no second image to trust")
        run = (ROOT / "infra" / "scripts" / "ops-run.sh").read_text(encoding="utf-8")
        self.assertIn("COMMAND = " + json.dumps(OPS_COMMAND), run, "ops-run.sh refuses a job with another command")
        smoke = (ROOT / "infra" / "scripts" / "image-smoke.sh").read_text(encoding="utf-8")
        flat = re.sub(r"\\\r?\n\s*", "", smoke)
        self.assertIn("--entrypoint java \"aron-backend:$TAG\" -Djava.io.tmpdir=/tmp/aron-ops/tmp -cp '/opt/aron/app/lib/*' com.aktcl.aron.backend.app.OpsRunnerKt --self-check", flat,
                      "the image smoke runs the job's exact command")
        self.assertIn("-e 'JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError'", flat, "and the job's JVM options")
        self.assertIn("-e ARON_OPS_WORK_DIR=/tmp/aron-ops", flat)
        self.assertNotIn("--user", flat[flat.index("ops runner self-check"):flat.index("per-app database logins")], "as the image's own user 10001")
        self.assertIn("'ops: self-check commands=8 work_dir=writable'", smoke)
        self.assertIn("'ops: done exit=0'", smoke)

    def test_environment_is_inert_states_the_target_and_sends_no_telemetry(self):
        env = {e["name"]: e for e in self.container()["env"]}
        self.assertEqual(set(env), {"JAVA_TOOL_OPTIONS", "ARON_ROLE", "ARON_ENV", "ARON_ENV_NAME", "ARON_BUILD", "ARON_DB_URL", "ARON_OPS_EXPECT_ENV",
                                    "ARON_OPS_EXPECT_DB_HOST", "ARON_OPS_INPUT_URL", "ARON_OPS_OUTPUT_URL", "ARON_OPS_WORK_DIR", "ARON_OPS_COMMAND",
                                    "ARON_OPS_MODE", "AZURE_CLIENT_ID"})
        self.assertEqual(env["ARON_OPS_COMMAND"]["value"], "none", "as deployed the runner exits 2")
        self.assertEqual(env["ARON_OPS_MODE"]["value"], "dry-run")
        self.assertNotIn("ARON_OPS_ALLOW_PROD", env, "only an approved run says it")
        self.assertNotIn("APPLICATIONINSIGHTS_CONNECTION_STRING", env)
        self.assertNotIn("javaagent", env["JAVA_TOOL_OPTIONS"]["value"], "the image's default attaches the Application Insights agent: restated without it")
        dockerfile = (ROOT / "infra" / "docker" / "backend.Dockerfile").read_text(encoding="utf-8")
        self.assertIn('ENV JAVA_TOOL_OPTIONS="-javaagent:', dockerfile, "if the image stops attaching the agent this override can go")
        self.assertEqual(env["ARON_ROLE"]["value"], "migrate", "never api: that role demands the token signing key")
        self.assertEqual(env["ARON_DB_URL"], {"name": "ARON_DB_URL", "secretRef": "db-direct-url"})
        for k, e in env.items():
            if k != "ARON_DB_URL":
                self.assertNotIn("secretRef", e, k)
        # Not self-confirming: the expected host comes from the server resource, the real one from the Key Vault URL.
        self.assertEqual(env["ARON_OPS_EXPECT_DB_HOST"]["value"], "[reference('pg').fullyQualifiedDomainName]")
        self.assertEqual(self.res()["pg"]["type"], "Microsoft.DBforPostgreSQL/flexibleServers")
        self.assertIs(self.res()["pg"]["existing"], True)
        self.assertEqual(env["ARON_OPS_EXPECT_ENV"]["value"], "[variables('serverEnv')]")
        self.assertEqual(env["ARON_OPS_WORK_DIR"]["value"], "/tmp/aron-ops")
        self.assertEqual(env["AZURE_CLIENT_ID"]["value"], "[reference('idOps').clientId]")

    def test_own_identity_pulls_the_image_and_reads_one_secret_only(self):
        res = self.res()
        job = json.dumps(res["opsRunner"])
        for other in ("idMigrate", "idApi", "idWorker", "idWeb", "idApsisLoader"):
            self.assertNotIn(other, job, f"not the {other} identity")
        self.assertEqual(res["idOps"]["name"], "[variables('n').idOpsRunner]")
        self.assertEqual(res["opsKvRead"]["scope"], "[resourceId('Microsoft.KeyVault/vaults/secrets', variables('n').keyVault, variables('opsSecretName'))]",
                         "Key Vault access scoped to the one secret, not the vault")
        self.assertIn("keyVaultSecretsUser", res["opsKvRead"]["properties"]["roleDefinitionId"])
        self.assertIn("acrPull", res["opsAcrPull"]["properties"]["roleDefinitionId"])
        granted = [k for k, r in res.items() if r.get("type") == "Microsoft.Authorization/roleAssignments" and "idOps" in json.dumps(r["properties"]["principalId"])]
        self.assertEqual(sorted(granted), ["opsAcrPull", "opsKvRead"], "no storage role in the environment's group: the two containers are granted by the owner")
        out = load("apps.json")["outputs"]
        self.assertIn("opsRunnerPrincipalId", out, "the owner needs it for runnerPrincipalIds of the landing template")
        self.assertIn("opsRunnerJobName", out)
        naming = (ROOT / "infra" / "lib" / "naming.bicep").read_text(encoding="utf-8")
        self.assertIn("opsRunnerJob: 'caj-${prefix}-${env}-ops-runner'", naming)
        self.assertIn("idOpsRunner: 'id-${prefix}-${env}-ops-runner'", naming)


class OpsLanding(unittest.TestCase):
    """D-REAL-ACCOUNTS-15: the owner-deployed hand-over account of the real-account run (infra/ops-landing.bicep)."""

    def tpl(self):
        return load("ops-landing.json")

    def test_template_is_standalone_and_never_part_of_the_pipeline(self):
        self.assertEqual(self.tpl().get("$schema"), RG_SCHEMA)
        for name in ("main.bicep", "apps.bicep"):
            self.assertNotRegex((ROOT / "infra" / name).read_text(encoding="utf-8"), r"module\s+\w+\s+'[^']*ops-landing", f"{name}: the account is deployed by the owner only")
        self.assertNotIn("ops-landing", (ROOT / "infra" / "deploy.sh").read_text(encoding="utf-8"), "the pipeline never deploys or touches the landing account")
        for wf in WORKFLOWS.glob("*.yml"):
            text = "\n".join(l for l in wf.read_text(encoding="utf-8").splitlines() if not l.lstrip().startswith("#"))
            self.assertNotIn("ops-landing", text, f"{wf.name}: no workflow deploys or reads the landing account")
        self.assertFalse(list((ROOT / "infra" / "params").glob("ops-landing*")), "no parameter file: ids are given on the command line")

    def test_storage_account_is_private_keyless_and_entra_only(self):
        (st,) = resources_of(self.tpl(), "Microsoft.Storage/storageAccounts")
        p = st["properties"]
        self.assertEqual(st["kind"], "StorageV2")
        self.assertEqual(st["sku"]["name"], "Standard_LRS")
        self.assertIs(p["allowSharedKeyAccess"], False, "Entra only: no account key, no SAS")
        self.assertIs(p["defaultToOAuthAuthentication"], True)
        self.assertIs(p["allowBlobPublicAccess"], False)
        self.assertEqual(p["minimumTlsVersion"], "TLS1_2")
        self.assertIs(p["supportsHttpsTrafficOnly"], True)
        self.assertIs(p["isSftpEnabled"], False)
        self.assertIs(p["isLocalUserEnabled"], False)
        self.assertIs(p["allowCrossTenantReplication"], False)
        self.assertEqual(p["allowedCopyScope"], "AAD")
        self.assertEqual(p["networkAcls"]["defaultAction"], "Deny", "nothing is reachable until an address is allowed")
        # Intended change (review of 2026-12-04): with bypass None the firewall can block the lifecycle rules, so the 2-day
        # delete of the credential files would silently not run. Trusted services are excepted, as in apsis-landing.bicep;
        # they get no data role (shared key off, roles at container scope for the owner and the job only).
        self.assertEqual(p["networkAcls"]["bypass"], "AzureServices", "the lifecycle rules must be able to run behind the firewall")
        self.assertNotIn("virtualNetworkRules", p["networkAcls"])
        self.assertEqual(self.tpl()["parameters"]["ownerIpAddresses"]["defaultValue"], [])
        self.assertIn("ops-landing", json.dumps(self.tpl()["variables"]["allTags"]))

    def test_two_private_containers_one_day_soft_delete_and_no_second_copy(self):
        t = self.tpl()
        self.assertEqual(t["variables"]["inputContainer"], "ops-input")
        self.assertEqual(t["variables"]["outputContainer"], "ops-output")
        cs = resources_of(t, "Microsoft.Storage/storageAccounts/blobServices/containers")
        self.assertEqual(len(cs), 2)
        for c in cs:
            self.assertEqual(c["properties"]["publicAccess"], "None")
        (bs,) = resources_of(t, "Microsoft.Storage/storageAccounts/blobServices")
        self.assertEqual(bs["properties"]["deleteRetentionPolicy"], {"enabled": True, "days": 1}, "a deleted credential file is gone a day later")
        self.assertEqual(bs["properties"]["containerDeleteRetentionPolicy"], {"enabled": True, "days": 1})
        self.assertIs(bs["properties"]["isVersioningEnabled"], False)
        self.assertEqual(bs["properties"]["changeFeed"], {"enabled": False})

    def test_lifecycle_deletes_inputs_within_30_days_and_credentials_within_2(self):
        t = self.tpl()
        (pol,) = resources_of(t, "Microsoft.Storage/storageAccounts/managementPolicies")
        rules = {r["name"]: r for r in pol["properties"]["policy"]["rules"]}
        self.assertEqual(set(rules), {"input-expiry", "output-expiry"})
        for name, container, param in (("input-expiry", "inputContainer", "inputDeleteAfterDays"), ("output-expiry", "outputContainer", "outputDeleteAfterDays")):
            r = rules[name]
            self.assertIs(r["enabled"], True)
            self.assertEqual(r["definition"]["filters"]["prefixMatch"], [f"[format('{{0}}/', variables('{container}'))]"])
            self.assertEqual(r["definition"]["actions"]["baseBlob"]["delete"]["daysAfterModificationGreaterThan"], f"[parameters('{param}')]")
        self.assertEqual(t["parameters"]["inputDeleteAfterDays"]["defaultValue"], 30)
        self.assertLessEqual(t["parameters"]["inputDeleteAfterDays"]["maxValue"], 30)
        self.assertLessEqual(t["parameters"]["outputDeleteAfterDays"]["defaultValue"], 2)
        self.assertLessEqual(t["parameters"]["outputDeleteAfterDays"]["maxValue"], 2, "credential files never stay longer than two days")

    def test_roles_are_container_scoped_and_only_for_the_owner_and_the_job(self):
        t = self.tpl()
        ras = resources_of(t, "Microsoft.Authorization/roleAssignments")
        self.assertEqual(len(ras), 4, "owner on both containers; the job reads the input and writes the output")
        seen = set()
        for r in ras:
            self.assertIn("containers", r["scope"], "container scope only")
            self.assertNotRegex(r["scope"], r"storageAccounts'[^/]*\)\]$", "never at account scope")
            who = "owner" if "ownerPrincipalIds" in json.dumps(r) else ("runner" if "runnerPrincipalIds" in json.dumps(r) else "other")
            self.assertNotEqual(who, "other", "a principal that is neither the owner nor the job")
            role = "reader" if "blobDataReader" in r["properties"]["roleDefinitionId"] else "contributor"
            self.assertIn("blobData", r["properties"]["roleDefinitionId"])
            container = "input" if "variables('inputContainer')" in r["scope"] else "output"
            self.assertIn(f"variables('{container}Container')", r["scope"])
            self.assertEqual(r["properties"]["principalType"], "User" if who == "owner" else "ServicePrincipal")
            seen.add((who, container, role))
        self.assertEqual(seen, {("owner", "input", "contributor"), ("owner", "output", "contributor"),
                                ("runner", "input", "reader"), ("runner", "output", "contributor")})
        self.assertEqual(t["variables"]["blobDataContributor"], "ba92f5b4-2d11-453d-a403-e96b0029c9fe")
        self.assertEqual(t["variables"]["blobDataReader"], "2a2b9908-6ea1-4ae2-8e65-a410df84e7d1")
        text = json.dumps(t)
        for forbidden in ("8e3af657-a8ff-443c-a75c-2fe8c4bcb635",  # Owner
                          "b24988ac-6180-42a0-ab88-20f7382dd24c",  # Contributor
                          "18d7d88d-d35e-4fb5-a5c3-7773c20a72d9",  # User Access Administrator
                          "b7e6dc6d-f1e8-4753-8033-0f276bb0955b"):  # Storage Blob Data Owner
            self.assertNotIn(forbidden, text)
        # The deploy identity and the api, worker, web and migrate identities get nothing: the template knows no principal but its two parameters,
        # and the wrapper passes only the signed-in owner and the ops-runner identity.
        src = (ROOT / "infra" / "ops-landing.bicep").read_text(encoding="utf-8")
        code = "\n".join(l for l in src.splitlines() if not l.lstrip().startswith("//"))
        self.assertEqual(sorted(set(re.findall(r"for p in (\w+):", code))), ["ownerPrincipalIds", "runnerPrincipalIds"])
        self.assertNotRegex(code, r"(?i)idApi|idWorker|idMigrate|idWeb|deployPrincipal|' existing =")
        sh = (ROOT / "infra" / "scripts" / "ops-landing.sh").read_text(encoding="utf-8")
        self.assertIn('"ownerPrincipalIds=[\\"$owner_oid\\"]"', sh)
        self.assertIn('"runnerPrincipalIds=[\\"$runner\\"]"', sh)
        self.assertIn('-n "id-aron-${env_name}-ops-runner"', sh, "the only identity it looks up")
        self.assertEqual(len(re.findall(r"PrincipalIds=", sh)), 2)

    def test_job_reaches_the_account_through_a_private_endpoint_and_every_request_is_logged(self):
        t = self.tpl()
        (pe,) = resources_of(t, "Microsoft.Network/privateEndpoints")
        self.assertEqual(pe["properties"]["privateLinkServiceConnections"][0]["properties"]["groupIds"], ["blob"])
        self.assertEqual(pe["condition"], "[not(empty(parameters('privateEndpointSubnetId')))]")
        self.assertTrue(resources_of(t, "Microsoft.Network/privateEndpoints/privateDnsZoneGroups"))
        (d,) = resources_of(t, "Microsoft.Insights/diagnosticSettings")
        self.assertEqual(d["properties"]["logs"], [{"categoryGroup": "allLogs", "enabled": True}], "every read, write and delete")
        sh = (ROOT / "infra" / "scripts" / "ops-landing.sh").read_text(encoding="utf-8")
        self.assertIn("without them the job cannot reach the account; nothing was created", sh, "the wrapper never deploys without the endpoint")

    def test_no_identifier_secret_or_address_is_committed(self):
        src = (ROOT / "infra" / "ops-landing.bicep").read_text(encoding="utf-8")
        guids = set(re.findall(r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", src, re.I))
        self.assertEqual(guids, {"ba92f5b4-2d11-453d-a403-e96b0029c9fe", "2a2b9908-6ea1-4ae2-8e65-a410df84e7d1"}, "only built-in role ids")
        self.assertNotRegex(src, r"(?i)sig=|accountkey|connectionstring|sv=\d{4}")
        self.assertNotRegex(src, r"\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b", "no IP address in the template")
        for doc in ("docs/runbooks/real-accounts-final.md", "docs/status/real-accounts.md"):
            text = (ROOT / doc).read_text(encoding="utf-8")
            self.assertNotRegex(text, r"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", f"{doc}: placeholders only")
            self.assertNotRegex(text, r"\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b", f"{doc}: no IP address")

    def test_wrapper_refuses_the_test_account_names_the_subscription_and_uses_no_key(self):
        import subprocess, tempfile, stat
        wrapper = str(ROOT / "infra" / "scripts" / "ops-landing.sh")
        src = Path(wrapper).read_text(encoding="utf-8")
        self.assertIn("tr -d '\\r'", src)
        self.assertNotRegex(src, r"--account-key|--sas-token|--connection-string|generate-sas|keys list|--auth-mode key")
        for n, line in enumerate(src.splitlines(), 1):
            if line.lstrip().startswith("#") or " die " in line or line.lstrip().startswith("die ") or 'echo "' in line:
                continue
            m = re.search(r"\baz ([a-z]+(?: [a-z-]+)*)", line)
            if m and not m.group(1).startswith(("account show", "ad signed-in-user show")) and 'az "$@"' not in line:
                self.assertIn("--subscription", line, f"ops-landing.sh:{n} calls az without --subscription: {line.strip()}")
            if re.search(r"\baz storage blob ", line):
                self.assertIn("--auth-mode login", line, f"ops-landing.sh:{n}: blob calls use the owner's Entra sign-in")
        good = "11111111-2222-3333-4444-555555555555"
        ack = "real accounts are created in the final account only"
        with tempfile.TemporaryDirectory() as d:
            fake = Path(d) / "az"
            fake.write_text("#!/usr/bin/env bash\n"
                            "echo \"$*\" >> \"$FAKE_LOG\"\n"
                            "case \"$*\" in\n"
                            "  'account show'*) echo \"$FAKE_SUB\";;\n"
                            "  'group exists --name rg-aron-dev'*) echo \"$FAKE_HAS_DEV\";;\n"
                            "  'group exists --name rg-aron-final'*) echo \"$FAKE_HAS_FINAL\";;\n"
                            "  'group exists'*) echo false;;\n"
                            "  'ad signed-in-user show'*) echo 00000000-0000-0000-0000-000000000001;;\n"
                            "  'identity show'*) echo \"$FAKE_RUNNER\";;\n"
                            "  'network vnet subnet show'*) echo /fake/subnet/snet-pe;;\n"
                            "  'network private-dns zone show'*) echo /fake/zone/blob;;\n"
                            "  'storage account show'*) echo ops-landing;;\n"
                            "esac\n", newline="\n")
            fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

            def run(args, sub=good, dev="false", final="true", runner="00000000-0000-0000-0000-000000000002"):
                log = Path(d) / "log"
                log.write_text("")
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "FAKE_SUB": sub, "FAKE_HAS_DEV": dev,
                       "FAKE_HAS_FINAL": final, "FAKE_RUNNER": runner, "FAKE_LOG": log.as_posix()}
                r = subprocess.run(["bash", wrapper, *args], env=env, capture_output=True, text=True, timeout=60)
                return r, log.read_text()
            guard = ["--final-subscription-id", good, "--ack", ack]
            base = ["deploy", *guard, "--region", "r", "--owner-ip", "203.0.113.7"]
            cases = [
                ("no ack", ["deploy", "--final-subscription-id", good, "--region", "r", "--owner-ip", "203.0.113.7"], {}),
                ("the apsis phrase", ["deploy", "--final-subscription-id", good, "--ack", "the dump goes to the final account only", "--region", "r", "--owner-ip", "203.0.113.7"], {}),
                ("no subscription id", ["deploy", "--ack", ack, "--region", "r", "--owner-ip", "203.0.113.7"], {}),
                ("signed in elsewhere", base, {"sub": "99999999-2222-3333-4444-555555555555"}),
                ("the TEST account (holds rg-aron-dev)", base, {"dev": "true"}),
                ("not bootstrapped", base, {"final": "false"}),
                ("no job identity yet", base, {"runner": ""}),
                ("upload in the test account", ["upload", *guard, "--account", "stx", "--file", str(fake), "--as", "roster.csv"], {"dev": "true"}),
                ("upload under a name that is not one of the three", ["upload", *guard, "--account", "stx", "--file", str(fake), "--as", "other.csv"], {}),
                ("upload of a file inside the repository", ["upload", *guard, "--account", "stx", "--file", str(ROOT / "README.md"), "--as", "roster.csv"], {}),
                ("download into the repository", ["download", *guard, "--account", "stx", "--execution", "caj-x-1", "--to", str(ROOT / "infra" / "dl")], {}),
                ("download with a path as the execution", ["download", *guard, "--account", "stx", "--execution", "../x", "--to", str(Path(d) / "dl")], {}),
                ("purge without saying what", ["purge", *guard, "--account", "stx"], {}),
            ]
            for name, args, kw in cases:
                r, log = run(args, **kw)
                self.assertNotEqual(r.returncode, 0, f"{name}: {r.stdout}{r.stderr}")
                for write in ("group create", "deployment group create", "storage blob", "network-rule"):
                    self.assertNotIn(write, log, f"{name}: nothing may be created, uploaded, downloaded or deleted")
            self.assertFalse((ROOT / "infra" / "dl").exists())
            r, log = run(base)
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn("group create --subscription " + good + " --name rg-aron-ops-landing", log)
            self.assertIn(f"expectedSubscriptionId={good}", log)
            self.assertIn('runnerPrincipalIds=["00000000-0000-0000-0000-000000000002"]', log)
            self.assertIn("privateEndpointSubnetId=/fake/subnet/snet-pe", log)
            self.assertIn("blobPrivateDnsZoneId=/fake/zone/blob", log)
            self.assertIn("ARON_OPS_INPUT_URL", r.stdout + r.stderr)
            r, log = run(["remove-owner-ip", *guard, "--account", "stx", "--owner-ip", "203.0.113.7"])
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            self.assertIn("storage account network-rule remove --subscription " + good, log)


class OpsRunWorkflow(unittest.TestCase):
    """D-REAL-ACCOUNTS-16: the one way a real-account run is started. Manual, final only, owner-approved, fixed lists, counts only."""

    def wf(self):
        return (WORKFLOWS / "ops-run.yml").read_text(encoding="utf-8")

    def code(self):
        return "\n".join(l for l in self.wf().splitlines() if not l.lstrip().startswith("#"))

    def inputs(self):
        block = self.wf().split("    inputs:\n", 1)[1].split("\npermissions:", 1)[0]
        out = {}
        for m in re.finditer(r"^      (\w+):\n((?:        .*\n?)+)", block, re.M):
            out[m.group(1)] = dict(re.findall(r"^        (\w+): (.*)$", m.group(2), re.M))
        return out

    def test_manual_only_and_bound_to_the_final_environment(self):
        w = self.code()
        on = w[w.index("\non:\n"):w.index("\npermissions:")]
        self.assertIn("  workflow_dispatch:\n", on)
        for trigger in ("push:", "pull_request", "schedule:", "workflow_run:", "workflow_call:", "repository_dispatch"):
            self.assertNotIn(trigger, w, f"never started by {trigger}")
        self.assertEqual(re.findall(r"^    environment: (.*)$", w, re.M), ["azure-final"], "the owner approves every run; no expression picks another environment")
        self.assertEqual(len(re.findall(r"^  [a-z_-]+:\n    name:", w, re.M)), 1, "one job: nothing runs outside the approved environment")
        self.assertIn("concurrency:\n  group: ops-run\n  cancel-in-progress: false\n", w)
        self.assertIn("permissions:\n  contents: read\n  id-token: write\n  actions: read\n", w)
        self.assertNotIn("write-all", w)
        self.assertNotRegex(w, r"contents: write|secrets: inherit|pull_request_target")

    def test_guard_and_unconditional_reviewer_run_before_the_sign_in(self):
        w = self.code()
        self.assertIn("run: infra/scripts/final-account-guard.sh final\n", w)
        guard_step = w[w.index("- name: Final account, integration branch"):w.index("- name: Validate the inputs")]
        self.assertIn('ARON_FINAL_REQUIRE_REVIEWER: "true"\n', guard_step, "the literal, so the reviewer check cannot be switched off by a repository variable")
        self.assertNotIn("vars.ARON_FINAL_REQUIRE_REVIEWER", w)
        self.assertIn("ARON_FINAL_ACCOUNT: ${{ vars.ARON_FINAL_ACCOUNT }}", guard_step)
        self.assertLess(w.index("final-account-guard.sh final"), w.index("ops-run.sh validate"))
        self.assertLess(w.index("ops-run.sh validate"), w.index("azure/login@"), "nothing is signed in before the guard and the validation passed")
        self.assertLess(w.index("azure/login@"), w.index("ops-run.sh run"))
        guard = (ROOT / "infra" / "scripts" / "final-account-guard.sh").read_text(encoding="utf-8")
        final = guard[guard.index("  final)"):guard.index("  stage|stage-lite)")]
        self.assertIn('if [ "${ARON_FINAL_REQUIRE_REVIEWER:-}" = true ]; then', final)
        self.assertIn("environments/azure-final", final)
        self.assertIn("|| die \"cannot read the GitHub environment azure-final; refusing final\"", final, "fails closed when the environment cannot be read")
        self.assertIn('[ "$reviewers" -lt 1 ]', final)
        self.assertIn('[ "$ref" = "refs/heads/claude/wonderful-thompson-k6ejnf" ]', final)

    def test_guard_refuses_final_without_a_reviewer(self):
        import subprocess, tempfile, stat
        guard = str(ROOT / "infra" / "scripts" / "final-account-guard.sh")
        with tempfile.TemporaryDirectory() as d:
            fake = Path(d) / "gh"
            fake.write_text("#!/usr/bin/env bash\n[ \"$FAKE_GH_FAIL\" = 1 ] && exit 1\necho \"$FAKE_REVIEWERS\"\n", newline="\n")
            fake.chmod(fake.stat().st_mode | stat.S_IEXEC)

            def run(reviewers, fail="0", ref="refs/heads/" + INTEGRATION_BRANCH, final="true"):
                env = {**os.environ, "PATH": d + os.pathsep + os.environ["PATH"], "FAKE_REVIEWERS": reviewers, "FAKE_GH_FAIL": fail, "GITHUB_REF": ref,
                       "GITHUB_REPOSITORY": "o/r", "GH_TOKEN": "x", "ARON_FINAL_ACCOUNT": final, "ARON_FINAL_REQUIRE_REVIEWER": "true"}
                return subprocess.run(["bash", guard, "final"], env=env, capture_output=True, text=True, timeout=60).returncode
            self.assertEqual(run("1"), 0)
            self.assertNotEqual(run("0"), 0, "an unprotected azure-final is refused")
            self.assertNotEqual(run(""), 0)
            self.assertNotEqual(run("1", fail="1"), 0, "an unreadable environment is refused")
            self.assertNotEqual(run("1", ref="refs/heads/lane/x"), 0, "only from the integration branch")
            self.assertNotEqual(run("1", final="false"), 0)

    def test_inputs_are_fixed_lists_or_pattern_checked_strings(self):
        i = self.inputs()
        self.assertEqual(list(i), ["command", "mode", "confirm", "roles", "split", "territories", "switches", "business_date", "run_id", "execution"])
        self.assertLessEqual(len(i), 10)
        self.assertEqual(i["command"]["type"], "choice")
        self.assertEqual(i["command"]["options"], "[bootstrap-admin, bootstrap-superadmin, final-config, master-load, roster-load, geo-radius-load, password-import, first-passwords, read-log]",
                         "the command allow-list (lane accounts-vendor added four commands on purpose, D-ACCOUNTS-VENDOR-01 to -07)")
        self.assertEqual(i["mode"]["type"], "choice")
        self.assertEqual(i["mode"]["options"], "[dry-run, apply]")
        self.assertEqual(i["mode"]["default"], "dry-run")
        for k in ("roles", "split", "switches"):
            self.assertEqual(i[k]["type"], "choice", k)
        self.assertNotIn("SUPERADMIN", i["roles"]["options"])
        self.assertNotIn("TOP", i["roles"]["options"])
        self.assertNotIn("input_blob", i, "no file name is typed: the command fixes its input (stricter than a choice)")
        w = self.code()
        validate = w[w.index("- name: Validate the inputs"):w.index("- name: Sign in to Azure")]
        strings = [k for k, v in i.items() if v["type"] == "string"]
        self.assertEqual(strings, ["confirm", "territories", "business_date", "run_id", "execution"])
        for k in strings:
            self.assertRegex(validate, r'\[\[ "\$OPS_' + k.upper() + r'" =~ \$ok_\w+ \]\]', f"{k} has no pattern check before the sign-in")
        for k, v in i.items():
            self.assertNotIn(v["type"], ("boolean", "number", "environment"), k)
        self.assertIn("ok_confirm='^[0-9a-f]{64}$'", validate)
        self.assertIn("ok_territories='^[0-9A-Za-z_,-]*$'", validate)
        self.assertIn('[ "${#OPS_TERRITORIES}" -le 400 ]', validate)
        self.assertIn("ok_uuid='^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'", validate)

    def test_inputs_reach_the_shell_only_as_environment_variables(self):
        w = self.code()
        uses = [l for l in w.splitlines() if "${{" in l]
        for l in uses:
            if "inputs." in l:
                self.assertRegex(l, r"^      OPS_[A-Z_]+: \$\{\{ inputs\.[a-z_]+ \}\}$", f"an input outside the job's env block: {l.strip()}")
        self.assertEqual(len([l for l in uses if "inputs." in l]), 10, "every input is mapped once")
        in_run = False
        for l in w.splitlines():
            if re.match(r"^\s+run: \|", l):
                in_run, indent = True, len(l) - len(l.lstrip())
                continue
            if in_run and l.strip() and len(l) - len(l.lstrip()) <= indent:
                in_run = False
            if in_run or re.match(r"^\s+run: ", l):
                self.assertNotIn("${{", l, f"an expression inside a shell line: {l.strip()}")
        self.assertNotIn("github.event.inputs", w)

    def test_only_fixed_shape_lines_are_printed_and_no_blob_is_read(self):
        w = self.code()
        sh = (ROOT / "infra" / "scripts" / "ops-run.sh").read_text(encoding="utf-8")
        code = "\n".join(l for l in sh.splitlines() if not l.lstrip().startswith("#"))
        self.assertGreaterEqual(code.count("'" + OPS_LINE + "'"), 3, "the log filter")
        self.assertIn("ops: [A-Za-z0-9 _.,:;=()|/+-]{0,300}", w, "the summary takes the same shape only")
        self.assertIn("other line(s) withheld", code)
        self.assertNotRegex(code, r"\bcat \"\$tmp/log\"|echo \"\$out\"", "the raw log is never printed")
        for text, name in ((w, "ops-run.yml"), (code, "ops-run.sh")):
            self.assertNotRegex(text, r"az storage|azcopy|--account-key|--sas-token|download-batch", f"{name} reads no blob")
            self.assertNotRegex(text, r"keyvault secret (show|list|download)", f"{name} reads no secret")
        self.assertEqual(code.count("az containerapp job start"), 1, "started in exactly one place")
        self.assertNotRegex(code, r"(?i)retry|until .*job start|while .*job start")
        self.assertNotRegex(code, r"containerapp job (update|create|delete|secret)|containerapp (update|secret)|az deployment", "it changes nothing but the one execution")
        self.assertIn("grep -q '^== ops-run: done$' ops-run.txt", w, "red when the script stopped early")
        self.assertIn("Do NOT start the command again", code)


class OpsRunScript(unittest.TestCase):
    """infra/scripts/ops-run.sh against a fake az: what it refuses, what it sets on the execution, what it prints."""

    script = str(ROOT / "infra" / "scripts" / "ops-run.sh")
    execution = "caj-aron-final-ops-runner-ab12cd3"
    token = "ab" * 32

    def job(self, command=None, extra_env=(), drop=()):
        env = [{"name": "JAVA_TOOL_OPTIONS", "value": "-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"}, {"name": "ARON_ENV", "value": "prod"},
               {"name": "ARON_DB_URL", "secretRef": "db-direct-url"}, {"name": "ARON_OPS_EXPECT_ENV", "value": "prod"},
               {"name": "ARON_OPS_EXPECT_DB_HOST", "value": "psql-x.postgres.database.azure.com"},
               {"name": "ARON_OPS_INPUT_URL", "value": "https://stx.blob.core.windows.net/ops-input"},
               {"name": "ARON_OPS_OUTPUT_URL", "value": "https://stx.blob.core.windows.net/ops-output"},
               {"name": "ARON_OPS_WORK_DIR", "value": "/tmp/aron-ops"}, {"name": "ARON_OPS_COMMAND", "value": "none"},
               {"name": "ARON_OPS_MODE", "value": "dry-run"}, {"name": "AZURE_CLIENT_ID", "value": "client"}]
        env = [e for e in env if e["name"] not in drop] + list(extra_env)
        return {"properties": {"template": {"containers": [{"name": "ops-runner", "image": "cr.example/aron-backend@sha256:" + "0" * 64,
                                                             "command": command or OPS_COMMAND, "env": env,
                                                             "resources": {"cpu": 2.0, "memory": "4Gi", "ephemeralStorage": "8Gi"}}]}}}

    def run_script(self, action, values, job=None, lines=(), status="Succeeded"):
        import subprocess, tempfile, stat
        with tempfile.TemporaryDirectory() as d:
            fake = Path(d) / "az"
            fake.write_text("#!/usr/bin/env bash\n"
                            "echo \"$*\" >> \"$FAKE_LOG\"\n"
                            "case \"$*\" in\n"
                            "  'containerapp job show'*) cat \"$FAKE_JOB\";;\n"
                            "  'containerapp job start'*)\n"
                            "    while [ $# -gt 0 ]; do if [ \"$1\" = --yaml ]; then cp \"$2\" \"$FAKE_OVERRIDE\"; fi; shift; done\n"
                            "    printf '%s\\r\\n' \"$FAKE_EXEC\";;\n"
                            "  'containerapp job execution show'*) echo \"$FAKE_STATUS\";;\n"
                            "  'monitor log-analytics workspace list'*) echo ws-1;;\n"
                            "  'monitor log-analytics query'*) cat \"$FAKE_LINES\";;\n"
                            "esac\n", newline="\n")
            py = Path(d) / "python3"
            py.write_text("#!/usr/bin/env bash\nexec \"" + sys.executable.replace("\\", "/") + "\" \"$@\"\n", newline="\n")
            for f in (fake, py):
                f.chmod(f.stat().st_mode | stat.S_IEXEC)
            log, override, jobf, linesf = (Path(d) / n for n in ("log", "override", "job.json", "lines"))
            log.write_text("")
            jobf.write_text(json.dumps(job or self.job()))
            linesf.write_text("".join(l + "\n" for l in lines), newline="\n")
            keep = {k: v for k, v in os.environ.items() if not k.startswith(("OPS_", "GITHUB_"))}
            env = {**keep, "PATH": d + os.pathsep + os.environ["PATH"], "FAKE_LOG": log.as_posix(), "FAKE_OVERRIDE": override.as_posix(), "FAKE_JOB": jobf.as_posix(),
                   "FAKE_LINES": linesf.as_posix(), "FAKE_EXEC": self.execution, "FAKE_STATUS": status, "AZURE_RESOURCE_GROUP": "rg-aron-final",
                   "OPS_POLL_SECONDS": "0", "OPS_LOG_POLL_SECONDS": "0", "OPS_LOG_TRIES": "2", "OPS_STATUS_TRIES": "2", **values}
            r = subprocess.run(["bash", self.script, action], env=env, capture_output=True, text=True, timeout=120)
            over = json.loads(override.read_text()) if override.exists() else None
            return r, log.read_text(), over

    def test_values_outside_the_lists_and_patterns_are_refused_before_azure(self):
        ok = {"OPS_COMMAND": "first-passwords", "OPS_MODE": "dry-run", "OPS_ROLES": "SR"}
        bad = [
            ("an unknown command", {"OPS_COMMAND": "drop-all", "OPS_MODE": "dry-run"}),
            ("no command", {"OPS_MODE": "dry-run"}),
            ("an unknown mode", {**ok, "OPS_MODE": "force"}),
            ("apply without the token", {**ok, "OPS_MODE": "apply"}),
            ("a token that is not 64 hex", {**ok, "OPS_MODE": "apply", "OPS_CONFIRM": "yes"}),
            ("a token with a dry run", {**ok, "OPS_CONFIRM": self.token}),
            ("roles outside the sets", {**ok, "OPS_ROLES": "SUPERADMIN"}),
            ("first-passwords without roles", {**ok, "OPS_ROLES": "none"}),
            ("a split outside the list", {**ok, "OPS_SPLIT": "zone"}),
            ("territories with a shell character", {**ok, "OPS_TERRITORIES": "1001;rm -rf"}),
            ("territories with a substitution", {**ok, "OPS_TERRITORIES": "$(id)"}),
            ("territories with a path", {**ok, "OPS_TERRITORIES": "../x"}),
            ("switches outside the list", {**ok, "OPS_SWITCHES": "allow-everything"}),
            ("a master-load switch on first-passwords", {**ok, "OPS_SWITCHES": "coordinates-confirmed"}),
            ("pilot-only on bootstrap-admin", {"OPS_COMMAND": "bootstrap-admin", "OPS_MODE": "dry-run", "OPS_SWITCHES": "pilot-only"}),
            ("pilot-only with reissue on bootstrap-admin", {"OPS_COMMAND": "bootstrap-admin", "OPS_MODE": "dry-run", "OPS_SWITCHES": "pilot-only+reissue-expired"}),
            ("reissue-expired on roster-load", {"OPS_COMMAND": "roster-load", "OPS_MODE": "dry-run", "OPS_SWITCHES": "reissue-expired"}),
            ("reissue-expired on master-load", {"OPS_COMMAND": "master-load", "OPS_MODE": "dry-run", "OPS_SWITCHES": "reissue-expired"}),
            ("roles on master-load", {"OPS_COMMAND": "master-load", "OPS_MODE": "dry-run", "OPS_ROLES": "SR"}),
            ("a business date on roster-load", {"OPS_COMMAND": "roster-load", "OPS_MODE": "dry-run", "OPS_BUSINESS_DATE": "2026-12-05"}),
            ("a business date that is not a date", {"OPS_COMMAND": "master-load", "OPS_MODE": "dry-run", "OPS_BUSINESS_DATE": "tomorrow"}),
            ("master-load apply without a business date", {"OPS_COMMAND": "master-load", "OPS_MODE": "apply", "OPS_CONFIRM": self.token}),
            ("a run id that is not a UUID", {"OPS_COMMAND": "master-load", "OPS_MODE": "dry-run", "OPS_RUN_ID": "1"}),
            ("read-log without an execution", {"OPS_COMMAND": "read-log", "OPS_MODE": "dry-run"}),
            ("read-log with apply", {"OPS_COMMAND": "read-log", "OPS_MODE": "apply", "OPS_EXECUTION": self.execution, "OPS_CONFIRM": self.token}),
            ("an execution that is a query fragment", {"OPS_COMMAND": "read-log", "OPS_MODE": "dry-run", "OPS_EXECUTION": "x' or '1'=='1"}),
            ("an execution on another command", {**ok, "OPS_EXECUTION": self.execution}),
        ]
        for name, values in bad:
            for action in ("validate", "run"):
                r, log, over = self.run_script(action, values)
                self.assertNotEqual(r.returncode, 0, f"{name} ({action}): {r.stdout}{r.stderr}")
                self.assertEqual(log, "", f"{name} ({action}): az was called")
        r, log, _ = self.run_script("validate", ok)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual(log, "", "validate never calls az")

    def test_a_run_sets_only_the_run_values_and_prints_only_fixed_shape_lines(self):
        lines = ["Picked up JAVA_TOOL_OPTIONS: -XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError",
                 "ops: start command=first-passwords mode=apply", "ops: role name=SR total=12 with_password=0 disabled=1 eligible=11",
                 "ops: note person=Marker Person <marker@example.org>", "MARKERPLAIN 01700000000 secret-password",
                 "ops: issued count=11 skipped=0 files=3", "ops: done exit=0"]
        values = {"OPS_COMMAND": "first-passwords", "OPS_MODE": "apply", "OPS_CONFIRM": self.token, "OPS_ROLES": "SR,AMO,TSO", "OPS_SPLIT": "territory",
                  "OPS_TERRITORIES": "1001,1002", "OPS_SWITCHES": "pilot-only"}
        r, log, over = self.run_script("run", values, lines=lines)
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertEqual(log.count("containerapp job start"), 1, "started once")
        self.assertIn(f"execution {self.execution} started", out)
        for marker in ("MARKERPLAIN", "Marker Person", "marker@example.org", "01700000000", "secret-password", "Picked up"):
            self.assertNotIn(marker, out, "a line that is not of the fixed shape was printed")
        self.assertIn("ops: issued count=11 skipped=0 files=3", out)
        self.assertIn("3 other line(s) withheld", out)
        self.assertIn("== ops-run: done", out)
        self.assertNotIn(self.token, log.replace(str(Path(log.split("--yaml ")[1].split(" ")[0])), "") if "--yaml " in log else log,
                         "the token is in the override file, never on the command line")
        for v in ("1001,1002", "SR,AMO,TSO"):
            self.assertNotIn(v, log, "run values never reach a command line")
        (c,) = over["containers"]
        self.assertEqual(c["command"], OPS_COMMAND)
        self.assertEqual(c["image"], self.job()["properties"]["template"]["containers"][0]["image"], "the deployed image, by digest")
        self.assertEqual(c["resources"], {"cpu": 2.0, "memory": "4Gi"})
        env = {e["name"]: e for e in c["env"]}
        self.assertEqual({k: v["value"] for k, v in env.items() if k.startswith("ARON_OPS_") and k not in
                          ("ARON_OPS_EXPECT_ENV", "ARON_OPS_EXPECT_DB_HOST", "ARON_OPS_INPUT_URL", "ARON_OPS_OUTPUT_URL", "ARON_OPS_WORK_DIR")},
                         {"ARON_OPS_COMMAND": "first-passwords", "ARON_OPS_MODE": "apply", "ARON_OPS_CONFIRM": self.token, "ARON_OPS_ROLES": "SR,AMO,TSO",
                          "ARON_OPS_SPLIT": "territory", "ARON_OPS_TERRITORIES": "1001,1002", "ARON_OPS_PILOT_ONLY": "true", "ARON_OPS_ALLOW_PROD": "true"})
        self.assertEqual(env["ARON_OPS_EXPECT_DB_HOST"]["value"], "psql-x.postgres.database.azure.com", "the stated target is the deployed one, untouched")
        self.assertEqual(env["ARON_OPS_EXPECT_ENV"]["value"], "prod")
        self.assertEqual(env["ARON_OPS_OUTPUT_URL"]["value"], "https://stx.blob.core.windows.net/ops-output")
        self.assertEqual(env["ARON_DB_URL"], {"name": "ARON_DB_URL", "secretRef": "db-direct-url"})
        self.assertNotIn("ARON_OPS_SYNTHETIC_REHEARSAL", env)
        self.assertEqual(len(env), len(c["env"]), "no variable twice")

    def test_each_command_gets_its_one_input_file(self):
        for command, blob, extra in (("bootstrap-admin", "bootstrap-admin.csv", {}), ("roster-load", "roster.csv", {}),
                                     ("master-load", "master.csv", {"OPS_SWITCHES": "coordinates-confirmed+hold-no-visit-plan"})):
            r, log, over = self.run_script("run", {"OPS_COMMAND": command, "OPS_MODE": "dry-run", **extra}, lines=["ops: done exit=0"])
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            env = {e["name"]: e.get("value") for e in over["containers"][0]["env"]}
            self.assertEqual(env["ARON_OPS_INPUT_BLOB"], blob)
            self.assertNotIn("ARON_OPS_CONFIRM", env)
            self.assertNotIn("ARON_OPS_ROLES", env)
            if extra:
                self.assertEqual((env["ARON_OPS_COORDINATES_CONFIRMED"], env["ARON_OPS_HOLD_NO_VISIT_PLAN"]), ("true", "true"))

    def test_the_commands_of_lane_accounts_vendor_get_their_file_or_none_and_their_switch(self):
        # D-ACCOUNTS-VENDOR-01 to -07: two commands read one fixed file each, two read none; replace-unused reaches password-import only.
        for command, blob in (("geo-radius-load", "geo-radius.csv"), ("password-import", "passwords.csv"), ("final-config", None), ("bootstrap-superadmin", None)):
            r, log, over = self.run_script("run", {"OPS_COMMAND": command, "OPS_MODE": "dry-run"}, lines=["ops: done exit=0"])
            self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
            env = {e["name"]: e.get("value") for e in over["containers"][0]["env"]}
            self.assertEqual(env["ARON_OPS_COMMAND"], command)
            self.assertEqual(env.get("ARON_OPS_INPUT_BLOB"), blob, command)
            self.assertNotIn("ARON_OPS_REPLACE_UNUSED", env)
        r, log, over = self.run_script("run", {"OPS_COMMAND": "password-import", "OPS_MODE": "dry-run", "OPS_SWITCHES": "replace-unused"}, lines=["ops: done exit=0"])
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
        self.assertEqual({e["name"]: e.get("value") for e in over["containers"][0]["env"]}.get("ARON_OPS_REPLACE_UNUSED"), "true")
        r, log, over = self.run_script("run", {"OPS_COMMAND": "bootstrap-superadmin", "OPS_MODE": "dry-run", "OPS_SWITCHES": "reissue-expired"}, lines=["ops: done exit=0"])
        self.assertEqual({e["name"]: e.get("value") for e in over["containers"][0]["env"]}.get("ARON_OPS_REISSUE_EXPIRED"), "true")
        for command in ("master-load", "roster-load", "first-passwords", "final-config", "geo-radius-load", "bootstrap-admin"):
            extra = {"OPS_ROLES": "SR"} if command == "first-passwords" else {}
            r, log, over = self.run_script("validate", {"OPS_COMMAND": command, "OPS_MODE": "dry-run", "OPS_SWITCHES": "replace-unused", **extra})
            self.assertNotEqual(r.returncode, 0, f"replace-unused on {command}")

    def test_the_reissue_switch_reaches_bootstrap_admin_and_first_passwords_only_when_chosen(self):
        # The first SUPERADMIN whose temporary password expired unused gets a new one through the same audited run (D-REAL-ACCOUNTS-20).
        for command, extra in (("bootstrap-admin", {}), ("first-passwords", {"OPS_ROLES": "SR"})):
            for switches, expect in (("reissue-expired", "true"), ("none", None)):
                r, log, over = self.run_script("run", {"OPS_COMMAND": command, "OPS_MODE": "dry-run", "OPS_SWITCHES": switches, **extra}, lines=["ops: done exit=0"])
                self.assertEqual(r.returncode, 0, r.stdout + r.stderr)
                env = {e["name"]: e.get("value") for e in over["containers"][0]["env"]}
                self.assertEqual(env.get("ARON_OPS_REISSUE_EXPIRED"), expect, f"{command} with {switches}")

    def test_red_when_refused_failed_or_the_final_line_is_missing_and_never_started_twice(self):
        values = {"OPS_COMMAND": "roster-load", "OPS_MODE": "dry-run"}
        cases = [
            ("refused by the runner", ["ops: refused code=confirm_mismatch", "ops: done exit=2"], "Failed", "ops: refused code=confirm_mismatch"),
            ("failed", ["ops: failed class=SQLException", "ops: done exit=1"], "Failed", "ops: failed class=SQLException"),
            ("the log never showed the final line", ["ops: start command=roster-load mode=dry-run"], "Succeeded", "Do NOT start the command again"),
            ("no log at all", [], "Succeeded", "Do NOT start the command again"),
            ("the platform says failed although the log ends well", ["ops: done exit=0"], "Failed", "not Succeeded"),
            ("still running at the end of the wait", ["ops: done exit=0"], "Running", "not Succeeded"),
        ]
        for name, lines, status, expect in cases:
            r, log, _ = self.run_script("run", values, lines=lines, status=status)
            out = r.stdout + r.stderr
            self.assertNotEqual(r.returncode, 0, f"{name}: {out}")
            self.assertIn(expect, out, name)
            self.assertNotIn("== ops-run: done", out, name)
            self.assertEqual(log.count("containerapp job start"), 1, f"{name}: started once, never again")

    def test_a_job_that_is_not_the_deployed_ops_runner_is_never_started(self):
        values = {"OPS_COMMAND": "roster-load", "OPS_MODE": "dry-run"}
        jobs = [
            ("another command", self.job(command=["/bin/sh", "-c", "env"])),
            ("an Application Insights connection string", self.job(extra_env=[{"name": "APPLICATIONINSIGHTS_CONNECTION_STRING", "value": "InstrumentationKey=x"}])),
            ("the image's JVM options (agent attached)", self.job(drop=("JAVA_TOOL_OPTIONS",))),
            ("no stated database host", self.job(drop=("ARON_OPS_EXPECT_DB_HOST",))),
            ("no output container", self.job(drop=("ARON_OPS_OUTPUT_URL",))),
            ("a plain database URL", self.job(drop=("ARON_DB_URL",), extra_env=[{"name": "ARON_DB_URL", "value": "jdbc:postgresql://h/db"}])),
        ]
        for name, job in jobs:
            r, log, over = self.run_script("run", values, job=job, lines=["ops: done exit=0"])
            self.assertNotEqual(r.returncode, 0, f"{name}: {r.stdout}{r.stderr}")
            self.assertNotIn("containerapp job start", log, f"{name}: started")
            self.assertIsNone(over)

    def test_read_log_starts_nothing(self):
        values = {"OPS_COMMAND": "read-log", "OPS_MODE": "dry-run", "OPS_EXECUTION": self.execution}
        r, log, over = self.run_script("run", values, lines=["ops: issued count=5 skipped=0 files=1", "ops: done exit=0", "MARKERPLAIN"])
        out = r.stdout + r.stderr
        self.assertEqual(r.returncode, 0, out)
        self.assertNotIn("containerapp job start", log)
        self.assertNotIn("containerapp job show", log)
        self.assertIn("ops: issued count=5 skipped=0 files=1", out)
        self.assertNotIn("MARKERPLAIN", out)
        self.assertIn(f"where exec startswith '{self.execution}'", log)


if __name__ == "__main__":
    if not (COMPILED / "main.json").exists():
        sys.exit(f"compiled templates not found in {COMPILED}; run infra/validate.sh")
    unittest.main(verbosity=2)
