# Lane packshot-ops: status (2026-12-05)

Built: ops command `packshot-load` (`PackshotLoader`, `OpsRunner`, `azureMediaStore`), shared `insertAdminAsset` and `checkSkuImage` with the admin API, wiring (`ops-run.yml`, `ops-run.sh`, `ops-landing.sh upload --as packshots.zip`, `image-smoke.sh`, `check_infra.py`), the job's write role on the `media` container only and its two storage variables (`infra/apps.bicep`), runbook section in `docs/runbooks/load-packshots.md`, D-PACKSHOT-OPS-01.

Tests: `PackshotLoaderTest` (dry run writes nothing, token, apply stores and binds and audits via job, second apply unchanged, replace, shared art and a lost blob, per-entry rejection codes, size cap exactly 300 KB, hostile zips refused whole, a bomb cut at the cap, failure before the commit leaves nothing), `OpsRunnerTest` (counts only, token, both modes, bad zip, idempotency), infra checks for the command list, the file name, the environment and the one storage grant.

Not proved: a run in the final account (the role grant needs the `final` deploy; the write from the job and the phones' read need an approved run).
