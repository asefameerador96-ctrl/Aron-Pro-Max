# Changelog

All notable changes to Aron are recorded in this file. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and the versions follow [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

There are two release lines, each with its own tag (docs/30 s2a):

- **server** (backend, worker, web portal, database migrations, infrastructure): tag `server-vX.Y.Z` on a commit that is on `main`.
- **app** (the SR, AMO and TSO Android apps): tag `app-vX.Y.Z`; the notes of each app release are also in `docs/releases/app-vX.Y.Z.md`
  in Bangla and English, because the release workflow publishes that file.

How to use this file: every lane adds one line under **Unreleased** in the same commit as the change, in the section that fits
(Added, Changed, Deprecated, Removed, Fixed, Security), naming the decision id when there is one. When a tag is cut, the lead moves the
Unreleased lines under a new heading `## [server-vX.Y.Z] - YYYY-MM-DD` or `## [app-vX.Y.Z] - YYYY-MM-DD`. Lines are written for the
person who runs or uses the system, not for the person who wrote the code. Earlier history (2026-10-04 to 2026-12-03) is in
`DECISIONS.md` and `docs/status/`; this file starts on 2026-12-04 and no release tag exists yet.

## [Unreleased]

### Added

- Outlet-eligibility ("audience") rule engine: an offer can be limited to the outlets that sold at least a set quantity of a brand
  or SKU in each of, or across, the last 1 to 6 months. Audiences are versioned and published through approval, the member list of a
  version is frozen, and membership reaches the phones in the day bundle. Admin pages `/admin/audiences` and an audience picker on the
  offer form. Contract 1.57.0, migrations V0337 to V0340 (D-AUDIENCE-01 to D-AUDIENCE-06).
- Version control for releases: a final deploy records the server tag it deployed, or the commit id when the commit has no tag, in the
  run summary and in the Application Insights release marker. The deploy workflow takes an optional `release_tag` and then deploys
  exactly that tagged commit, only when it is on `main` (D-OWNER-FINAL-ONLY-03).
- The app release workflow refuses a tag whose version code is not above every CI build and every published release, so no phone
  refuses the update. The first app release is `app-v1.0.0` (D-OWNER-FINAL-ONLY-03).
- `tools/github-governance.ps1 -FinalReviewer`: makes the owner the required reviewer of the final environment and switches the
  reviewer check on (D-OWNER-FINAL-ONLY-04).
- This changelog, the release notes folder `docs/releases/` with a template and the first entry, and the runbook
  `docs/runbooks/retire-dev-account.md`.

### Changed

- Field app sign-in is username and password only. Enrolment, device approval, device codes (OTP), the Devices, Enrolment, Device OTP
  and MDM pages of the portal and the TSO app's Device OTP screen are parked behind one server switch, `ARON_DEVICE_MGMT_ENABLED`
  (off by default in every environment). Nothing is deleted; `docs/parked-enrolment-device-management.md` says how to bring it back.
  A user who changes phone just signs in. Contract 1.70.0, no migration (D-OWNER-PARK-DEVICES-01).
- The final Azure account is the only cloud target (D-OWNER-FINAL-ONLY-01). The cost report, the registry purge, the diagnostics, the
  what-if and the restore drill now run against the final environment, each behind the same guard as a final deploy.
- A deploy is always started by a person. A green CI run no longer deploys anything.
- CI APKs point at the final API host when the repository variable `ARON_PROD_API_BASE_URL` is set, and at a name that never resolves
  when it is not. They no longer point at the old dev host.
- The scheduled cost report and registry purge stop on their own once the final environment has a required reviewer, and are then run
  by hand (D-OWNER-FINAL-ONLY-02).
- Required checks on `main`: "Detect changed areas" is now required too, so a failed first job can no longer pass as skipped checks.

### Removed

- The automatic deploy to the test account after a green CI run, and the profiles `dev` and `dev-lite` as deploy targets. Their
  parameter files stay for the template tests and are marked retired.
- The forced-failover drill on the live environment (the final profile has no standby, and a failover is an outage). The restore drill
  into a temporary copy stays.
- The reset workflow can no longer reach any real environment: it only accepts a throwaway group, and none exists.
