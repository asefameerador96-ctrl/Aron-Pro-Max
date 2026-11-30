# Handover: the lead moves from the cloud session to a LOCAL session (owner's order, 2026-11-30)

The owner wants the lead and its lanes to run on the owner's laptop, not in cloud sessions. This file is what a local lead session needs to take over. Written by the cloud lead (session_01MbUQSxrP7AB9tbyANjUTPS).

## Read in this order
1. `CLAUDE.md` (root): the brief and the owner's standing rules.
2. `docs/status/lead-state.md` on branch `lane/lead-docs-1022`: the running log; the LAST sections are the current state. The gate procedure, pacing rule and standing rules are in it.
3. `DECISIONS.md` (end of file) on the same branch: D-OWNER-FINAL-AZURE-02, D-OWNER-PROMO-01, D-OWNER-APSIS-DUMP-02, D-OWNER-ECC-01 are the newest owner decisions.
4. `docs/status/lane-sessions.md` and each lane's own status file (`docs/status/<lane>.md` on the lane's branch): every lane writes a handover at the top.
5. `docs/reviews/`: every review the lead ran, by lane and date.

## Branches
- Integration branch: `claude/wonderful-thompson-k6ejnf`. Only pushed by fast-forward to a train branch `lane/lead-trainN` that the lead built and whose CI is green. One push per CI + deploy cycle.
- Lead's documents: `lane/lead-docs-1022` (merge the integration branch into it, never the other way except through a train).
- Lanes push only `lane/<name>`. Never force-push. No pull request until the owner approves the release flow. Branch deletion only with the owner's word.

## State at hand-over (2026-11-30 about 23:15 UTC)
- Live on the TEST Azure account: train 140, build 85abe78170. Health: `https://fde-aron-dev-7i7g53-gpgaa3fpgrhmdgaz.z03.azurefd.net/v1/health`.
- Train 141 (Android gates round + programmes comment): GO given, integration branch moved to 2bb9085fbb; the landing report was not yet verified by the lead. Verify: integration CI green on that head, deploy skipped by design, health build unchanged.
- `lane/portal-loyalty-api-c` 6d87be9ac9 (loyalty points adjustment, merged with the integration branch, no contract or migration change): lane CI green on a second attempt; T1 review PASS recorded in docs/reviews/loyalty-adjustment-2026-11-18.md; the lead's own confirming read of the diff is still owed before it lands (pair lock shared by AdminLoyalty and LoyaltyLedgerJob; AsthaQuarter dates).
- `lane/infra-final` (final Azure, one pilot-size environment named `final`): proposal accepted with rulings (see lead-state 23:20 and the lane's status file); the lane was building. Nothing has run against Azure.
- Idle lanes with handovers: targets server (`lane/sr-targets-server`), SR programmes (`lane/android-sr-programmes`), gates (`lane/android-gates-3`), APK size, Apsis migration (`lane/apsis-migration`, phase 1: preserve and profile).

## What the owner asked for on 2026-11-30 (not done yet)
1. Look at the Apsis dump's STRUCTURE first (the folder "Aron Docs and Screens" on the laptop) and list what the vendor's Aron has that ours lacks or does differently; decide changes after that. No row of the dump enters the repository, a log or a cloud session; structure (names, types, counts) may be used. Tool: `tools/apsis-migration/` on `lane/apsis-migration` (`apsis-migration.py profile`, writes outside any git work tree).
2. Move to the final Azure account: owner signs in on the laptop (MFA), one script does the rest (being built on `lane/infra-final`). Region Southeast Asia, one pilot-size environment, budget USD 5,000 a month. Alert e-mail address: asked, not answered.
3. Build the target, KPI and promotion portal; a promotion changes the price on the memo (money path: T1 review).
4. ECC (github.com/affaan-m/ecc) may be used to save tokens: review first; nothing of it that adds hooks or agents is committed to this PUBLIC repository or touches CI without a review.
5. MySQL to PostgreSQL conversion: preserve, profile, load raw to staging, transform (masters first), reconcile against the vendor's counts, owner sign-off. Design in `docs/status/apsis-migration.md` on the lane branch.

## Rules that must not be lost
- Never print or store a secret; the repository is public; no personal data, no raw master workbook, no dump rows anywhere in it.
- Never skip, disable or loosen a test, widen a timeout or relax a gate.
- T1 code (money, sync, security, geofence, migrations, infra, Bangla, print) lands only after an independent review and the lead's own confirming read of the final diff.
- Fetch a lane branch and pin its full sha BEFORE reviewing it (the cloud lead once reviewed a stale head).
- Reviewers read only (git show / diff / grep); experiments are the lead's own, from a scratch script.
- Honest reporting: say what was not run, not walked on a device, not seen in a live response.
- Model routing: lanes on Sonnet, Opus only for T1 checkers, Haiku for mechanical work.

## The cloud side after the takeover
The cloud lead gives no new GO once the local lead has written "LOCAL LEAD ACTIVE" with a date at the end of `docs/status/lead-state.md`. Cloud lanes finish their current round, push, write their handover and stop. The two-hourly cloud check (a scheduled task named "Lane check every 2 hours") is then switched off by the cloud lead or the owner.
