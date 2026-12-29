# Contract 1.78.0 request: the shop list of a campaign, by outlet code (lane portal-parity)

No migration. Decision: D-CAMPAIGN-SHOPS-01 in `DECISIONS.md`. Additive; no enum widens, no phone-facing schema changes.

- New `putProgrammeShops` (`PUT /v1/admin/programmes/{id}/shops`): one row per outlet code with slab, base target and the stick and memo target of a month. `dry_run` first, then the commit; `skip_errors` leaves the bad rows out.
- `ProgrammeEnrolment` gains the read-only `outlet_code` and `outlet_name`, so a list shows the shop and not an internal id.
- A row of `AsthaTargetWrite` names its shop by `outlet_id` or `outlet_code` and its brand by `brand_id` or `brand_code`. `outlet_id` is therefore no longer in `required`; a row with neither is still `400`.
- Why: the business keeps these lists by outlet code. The portal could enrol one shop at a time by an internal number, and a campaign's stick and memo targets could only be loaded for kind `campaign` through the route target file.
