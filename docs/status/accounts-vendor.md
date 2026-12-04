# accounts-vendor status (lane/accounts-vendor)

Brief: owner decisions of 2026-12-04. The real users of the current (vendor) system come into the final account and sign in
as today. Decisions: D-ACCOUNTS-VENDOR-01 to 07 in `DECISIONS.md`. Runbook: `docs/runbooks/real-accounts-final.md`, steps V1 to
V10. Migrations: none (V0359 to V0364 are unused). Contract: no change.

## What is built

| Piece | Where | State |
|---|---|---|
| Laptop tool: vendor tables to `master.csv`, `roster.csv`, `geo-radius.csv`, and `passwords.csv` only with `--with-passwords`; `purge` | `tools/data/build_vendor_inputs.py`, tests in `tools/data/tests/test_build_vendor_inputs.py` | built; 8 synthetic tests pass locally (CI does not run tool tests, D-REAL-ACCOUNTS-12); run once on the real dump on the owner's laptop, counts only, output purged |
| Password import (Argon2id before the database, counts only, dry run, token, chunks, audit) | `backend/auth/.../PasswordImport.kt` | built; `PasswordImportTest` |
| Bind without a code when `cfg.auth.bind_otp_required` is false | `backend/auth/.../DeviceBinding.kt` (`bindDirect`), `LoginService.kt` | built; `VendorAccountsLoginTest` |
| Config write by an owner-approved ops run | `backend/config/.../ConfigService.kt` (`applyByOps`) | built; `OpsRunnerTest` |
| Ops commands `bootstrap-superadmin`, `final-config`, `geo-radius-load`, `password-import` | `backend/app/.../OpsRunner.kt` | built; `OpsRunnerTest` with a fake blob store |
| Workflow and scripts | `.github/workflows/ops-run.yml`, `infra/scripts/ops-run.sh`, `infra/scripts/ops-landing.sh`, `infra/scripts/image-smoke.sh` | extended; `infra/tests/check_infra.py` (fake `az`) |
| Portal: the server decides who needs a second factor | `web/src/lib/auth/complete-login.ts` | changed; `web/tests/bff.test.ts` changed on purpose (D-ACCOUNTS-VENDOR-03) |

## The three cross-check items for this lane

| Item | State |
|---|---|
| 1 lockout against shared passwords | tested: `VendorAccountsLoginTest` (ten wrong passwords lock one username on one phone and nobody else; the 31st attempt from one phone in 15 minutes is refused although the password is right). No code change was needed. Limit of the proof: one API replica, in-process rate limiter; the per-phone cap is per replica |
| 2 G-12 step | done: `final-config` sets `cfg.day.late_sync_after_final_policy` = `reject` (D-ACCOUNTS-VENDOR-06) |
| 3 product and price master load | NOT done in this lane. No tool or command loads SKUs or prices from the vendor tables |

## Tests changed on purpose

* `web/tests/bff.test.ts`: "a server that skips MFA for an MFA role is not trusted: no session is created" became "an admin
  role the server asks no second factor of signs in with username and password" (D-ACCOUNTS-VENDOR-03).
* `OpsRunnerTest`, `infra/scripts/image-smoke.sh`, `infra/tests/check_infra.py`: the self-check line says `commands=8` (was 4)
  and the workflow's command allow-list has the four new commands.

## CI

The checker is GitHub CI on the pushed branch `lane/accounts-vendor`; Kotlin, database and web tests run only there. The run
of the branch head is the proof; its id is in the lane's hand-back report.

## What is NOT verified, and what is not built

* Nothing has run in the final account: no command of the runbook, no upload, no deploy. The first real run is the owner's.
* The laptop tool was run on the dump that is on the owner's disk (a half-year extract). A fresher extract is needed before
  go-live; a password changed in the vendor system after the extract will not work.
* A new install of the app still needs an enrolment token (`cfg.device.require_enrolled` stays true): "sign in exactly as
  today" holds for username and password, not yet for an unenrolled phone. Open enrolment is not built.
* Not loaded by the tool: BR, Institutional and AMO routes, SRs without a route (they get no account from the master load),
  outlets on inactive routes, cluster-type labels (not in the dump; the loader's default applies).
* No Android change, no portal screen for position accounts, no head-office presets.
* No product or price master load (cross-check item 3).
* `passwords.csv`: the job's identity cannot delete from the input container, so the deletion is the owner's step V9; the
  landing account keeps a removed blob recoverable for one day.
* Imported passwords are not checked against the password policy; some are shorter than its minimum.
* With the second factor off, an administrator account is protected by its password and the lockout only.
