# Contract 1.56.0: level targets served, previews carry a content hash (lane target-portal-2)

Request for the oasdiff breaking-change gate (docs/30 s3), written by the lane for the lead to confirm. Same form as `contract-1.52-astha-target-dry-run.md`.

**What oasdiff reports (one warning, no error):** `GET /v1/admin/targets` response items lost the `allOf` branch `TargetRow, subschema #2`
(`response-property-all-of-removed`). The `Target` and `TargetPage` schemas were replaced by `LevelTarget` and `LevelTargetPage`, because the level targets
(wing, division, territory, zone) need the new enum `TargetLevelScopeType` and `TargetScopeType` must stay `[route, zone]` for the phone bundle.

**Why it is safe for the phones and the portal in the field:** `GET /v1/admin/targets` had no handler before 1.56.0 (the operation existed in the contract only), so no
client has ever received a body from it. `TargetScopeType`, `TargetRow` and `AchievementRow`, which `GET /v1/sync/bundle` returns, are untouched; the first draft of this
change widened `TargetScopeType` and oasdiff flagged the bundle (`response-property-enum-value-added`), so the separate enum was introduced instead.

**Everything else is additive:** optional `dry_run` and `preview_sha256` request members, optional `content_sha256`, `dry_run`, `rows`, `errors`, `warnings` response members of
`TargetBatchResult`, optional `approval_request_id` and `change_reason` on `TargetRevision`, `change_reason` no longer required on `TargetBatchWrite` and `SupervisorTargetWrite`
(a commit without it is still `400`; a preview needs none), new schemas `ContentHash`, `TargetRowIssue`, `LevelTarget`, `LevelTargetPage`, `TargetLevelScopeType`.
A caller that sends none of the new members gets exactly the answers it got before (the supervisor replay answers the counts of the first result instead of zeros).

**Version:** the contract moves from 1.55.0 to 1.56.0.
