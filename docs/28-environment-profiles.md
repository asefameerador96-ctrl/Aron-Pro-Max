# 28 — Environment profiles: TEST account now, FINAL account later (binding, 2026-10-06)

> **Update 2026-12-04 (owner, D-OWNER-FINAL-ONLY-01): the test account is retired; the final account is the home.** The owner:
> "as long as it's the final product we are building in final azure, i don't think we need the aron pro max live on my other azure
> account" and "do everything in the final azure account, i don't want to keep shifting again and again". Consequences:
> the only cloud environment is `final` (`rg-aron-final`, GitHub environment `azure-final`; fleet size since 2026-12-05, sections at the end of this page);
> nothing deploys to, reads from or depends on `rg-aron-dev`, the GitHub environment `azure-dev` or the repository-level `AZURE_*`
> values; the profiles `dev` and `dev-lite` are no longer deploy targets (their parameter files stay for the template tests, marked
> retired); the "hold it" exception below is closed; the deletion of the old resources is the owner's step in
> `docs/runbooks/retire-dev-account.md`. The TEST column and the exception section below are history. The rules that still hold are the
> ones about size: pilot size until the owner orders fleet sizing (ordered 2026-12-05, D-OWNER-FINAL-PROD-SIZE-01), and a zone-redundant, geo-redundant or Premium choice needs the
> sponsor's written yes. How local, dev, qa, pre-prod and prod map to this: `docs/30` section 1a.

**Sponsor decision (stated more than once).** The Azure subscription and the Google account we use now are **temporary test accounts**. We build a full-featured system, but we run it at **pilot size: 5 to 10 users**. The sponsor will later give a **final** Azure account (and Google project) and we **move** everything there and size it for 8,500 users. Nothing fleet-sized is created in the test account.

## Two profiles, one set of templates

| | **TEST profile (now, `dev*`)** | **FINAL profile (later, `prod*`)** |
|---|---|---|
| Users | 5 to 10 | 8,500 SRs, about 9,850 app users |
| PostgreSQL | Burstable B2s (or B1ms), single zone, **no HA, no replica, no geo-redundant backup**, 32 GiB, 7-day backup | General Purpose D8ds_v5 or larger, zone-redundant HA, read replica, SSD v2, geo backup |
| Container Apps | api 0 to 2 replicas, worker 1 at minimum size, web 0 to 1; scale to zero allowed | the fleet sizing in docs/18 |
| Front Door / WAF | **not created** (use the Container Apps address) | Premium + WAF + Private Link |
| Storage / registry | LRS, Basic | ZRS / GRS, Premium where needed |
| Logs | Log Analytics daily cap 0.5 GB, short retention | per docs/21 |
| Load test | small smoke test only (tens of virtual users) | the 1.5x fleet test, burst, failover and restore drills |
| Quota requests | **none** | request in the final account (docs/setup/azure-quota-request.md) |
| Budget | alerts at 50/90/100 percent of the monthly test budget | set per the final account |

Rules:
1. The Bicep templates stay the same; only the parameter files differ. Every size, SKU, replica count and feature switch is a parameter, so the move is "new subscription + `prod` parameters + data restore".
2. Never put a fleet-sized value in a `dev*` file. A zone-redundant, geo-redundant or Premium choice needs the sponsor's written yes.
3. The 8,500-user proof (load test, failover and restore drills) can only run in the final account. Until then the system is *designed* for it (stateless api, idempotent sync, pooled connections, partitioned tables) and tested at small scale. The plan must keep time at the end for the move and those drills; the sponsor must hand over the final account early enough.
4. Google Maps follows the same split: one restricted key with a small daily cap and budget alert now; new keys in the final project later. The apps read keys from build secrets, never from code.
5. Keep a `docs/setup/move-to-final-account.md` runbook current (infra lane).

## Exception approved by the sponsor, 2026-10-06 ("hold it")

The first deploy created the full-size dev resources by mistake (zone-redundant PostgreSQL D2ds_v5 with geo backup, Front Door + WAF, VNet-injected Container Apps environment, ZRS storage; about USD 15.5 a day). The sponsor decided to **keep them** for up to one week so the real final topology is rehearsed (failover, restore, WAF, private networking) before the move to the final account.

Rules for this exception:
1. It covers only the resources already in `rg-aron-dev`. Everything else stays at the TEST profile.
2. **No quota requests and no fleet-sized additions** (no read replica, no bigger SKUs, no Load Testing resource). A quota request costs nothing by itself but is pointless here.
3. Budget alert raised to about USD 130 for the week. **Review date: 2026-10-10.** On that date, or the day the final account arrives, the infra lane reports the spend and the owner decides: keep, shrink, or delete.
4. The deploy scripts must support both profiles: `dev` (what exists now, kept) and `dev-lite` (the cheap TEST profile, used if the sponsor orders the reset).
5. The 8,500-user proof still waits for the final account.

## Deferred to the final account (infra lane, list kept current)

| Item | Why it waits | Where it is ready |
|---|---|---|
| Service Health alert (AUD-REL-04) | subscription-scoped; the test-account deploy identity stays least-privilege on its group (lead ruling 2026-10-07) | `infra/modules/alerts.bicep`, `enableServiceHealthAlert` |
| Weighted canary and the Multiple-revision fallback (AUD-REL-06) | needs the prod-shaped stage and prod | `infra/params/stage*.apps.bicepparam`, `prod.apps.bicepparam` |
| Build once and promote the CI-scanned image (AUD-DG-06) | staging and prod make it matter | `infra/README.md`, "Not in this version" |
| 8,500-user load proof, geo-restore (RB-52) | only the final account has the size | `docs/setup/move-to-final-account.md` |
| Data-lake storage SKU: `Standard_ZRS` in `infra/params/stage.bicepparam` and `prod.bicepparam` (test account: `Standard_LRS`, D-INFRA-LAKE-01, 2026-10-28) | zone redundancy needs the sponsor's written yes before the first final-account deploy; the sponsor question is open | `infra/modules/lake.bicep`, `docs/status/infra.md` |

## Sizing note: points adjustment and the shared lock table (lane portal-loyalty-api, D-LOY-API-38, -40)

A points-adjustment file takes one advisory pair lock per DEBIT row (credits take none) and a file may carry at most 2,000 debit rows. Advisory locks live in PostgreSQL's shared lock table, sized `max_locks_per_transaction` (64 by default) x (`max_connections` + prepared transactions); on a small test server (about 50 connections) that is roughly 3,000 to 4,000 slots, so two concurrent 2,000-debit applies, or one beside a heavy sync, can still reach SQLSTATE 53200. The API answers that with a clean 503 and writes nothing. RE-CHECK at final-account size: read the real `max_connections` and `max_locks_per_transaction` of the final server and keep the per-file cap (2,000, one constant `MAX_DEBIT_ROWS` with the web and mock twins) comfortably below the slots left after the sync and ledger-job load.

## Sizing note: KPI dashboard read (lane portal-target-kpi, contract 1.29.0)

`GET /v1/dashboards/kpi` sums the SR app's KPI (`SrKpi.load`) over every route of the requested node and adds the JSON in the JVM. At the pilot (5 to 10 users, a few routes) that is cheap; a national read at 8,500 routes is the heaviest dashboard query in the system. Before the final account is sized for the fleet, move it to SQL-side aggregation (sum the target tables and the memo lines by brand per node in one pass) or put a cache in front keyed by node, month and last closed day. Measure the national read at the pilot first and record the numbers here.

## The final account starts as ONE pilot-size environment (owner, 2026-11-30, D-OWNER-FINAL-AZURE-02)

Profile `final` (`infra/params/final*.bicepparam`, group `rg-aron-final`, GitHub environment `azure-final`): the shape of dev (VNet, private PostgreSQL,
Front Door Standard) minus every redundancy and fleet-size item: no zone or geo redundancy, no replica, no Premium, no WAF, 5 to 10 users, budget cap
USD 5,000 a month. Stage and prod stay as parameter files and are not deployed until the owner asks for fleet sizing. The move is `tools/final-move.ps1`;
see `docs/setup/move-to-final-account.md`. **Superseded for size on 2026-12-05 by the next section; the environment, its names and its pipeline are the same.**

## `final` is fleet-sized (owner, 2026-12-05, D-OWNER-FINAL-PROD-SIZE-01)

The owner: "go to production sizing now"; geo backup "Yes"; and, told it costs roughly USD 3,000 to 4,500 a month, "Full size now". The SAME environment
(profile `final`, `rg-aron-final`, Southeast Asia, same resource names, same Front Door address, same `deploy.yml` -> `infra/deploy.sh final`) carries the
fleet: 7,000+ SRs, 1,050 AMOs, 291 TSOs. No separate `prod` environment is created; the `stage` and `prod` parameter files stay dormant.

| Part | Pilot (until 2026-12-05) | Now |
|---|---|---|
| PostgreSQL | D2ds_v5, SSD v2 128 GiB (3,000 IOPS, 125 MB/s), no HA, 14-day restore, no geo backup, no replica, PgBouncer pool 20 | D8ds_v5, SSD v2 1,024 GiB (12,000 IOPS, 300 MB/s), zone-redundant HA, 35-day restore, geo-redundant backup, in-region read replica (second deploy), PgBouncer pool 40 |
| api | 0.5 vCPU / 1 GiB, 1 to 2 replicas, no pre-scale, a replica added at 50 concurrent requests | 1 vCPU / 2 GiB, 3 to 30 replicas, 8 pre-scaled 06:15 to 10:00 and 16:45 to 20:00 Dhaka, a replica added at 12 concurrent requests |
| worker | 0.25 vCPU / 0.5 GiB, 1 replica | 1 vCPU / 2 GiB, 3 replicas |
| web | 0 to 1 replica | 2 to 6 replicas (size per replica unchanged) |
| Log Analytics daily cap | 1 GB | 8 GB |
| Budget (alerts only) | USD 5,000 | USD 7,000 |

**Unchanged, each a later owner decision:** Front Door Standard (no Premium, no WAF, no Private Link); the Container Apps environment is not zone
redundant (creation-only: it would have to be rebuilt); Basic registry; LRS storage and lake; no Key Vault purge protection; no log-search alert rules;
the real-accounts ops-runner job; per-app database logins. `cfg.api.inflight_batches_per_replica` (16 at this size) is a database config key, set by the
lead, not by the deploy. Geo backup is creation-only, so the pilot server is deleted and created anew: the ordered steps are in
`docs/status/infra-final.md` section 9.
