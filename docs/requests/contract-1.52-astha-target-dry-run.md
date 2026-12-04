# Contract 1.52.0: putAsthaTargets dry-run preview (lane target-portal, merged in train 157)

Request for the oasdiff breaking-change gate (docs/30 s3), written by the train integrator for the lead to confirm.

**What oasdiff reports:** `PUT /v1/programmes/astha/targets` 200 response became a `oneOf` of `TargetBatchResult` and `AsthaTargetPreview`
(rule `response-body-wrapped-in-one-of`).

**Why it is safe for the phones and portal in the field:** the `oneOf` is selected by the new optional query parameter `dry_run`
(default `false`). A caller that does not send `dry_run`, which is every shipped client, still receives exactly the old
`TargetBatchResult` body. Only a caller that sends `dry_run=true` (the target portal upload preview, new in 1.52.0) receives `AsthaTargetPreview`,
and nothing is stored in that case. No field of `TargetBatchResult` was removed or narrowed.

**Version:** the contract moves to 1.55.0 in train 157 (1.52.0 target-portal, 1.53.0 promo-portal, 1.54.0 kpi-registry, 1.55.0 programme-rules).
