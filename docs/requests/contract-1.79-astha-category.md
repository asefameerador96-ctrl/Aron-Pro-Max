# Contract 1.79.0 request: the Astha category in the Astha list (lane portal-parity)

No migration. Decision: D-ASTHA-LIST-02 in `DECISIONS.md`. Additive; no enum widens, no phone-facing schema changes.

- A row of `AsthaTargetWrite` may carry `tier`: the Astha category of the shop (Platinum, Diamond, Gold, ...), by code or name. The commit sets the shop's channel to Astha and its sub-channel to the category.
- `AsthaTargetPreview` and `TargetBatchResult` gain the optional `shops_changed`.
- Why: `docs/reports/08-astha-outlet.md` asks that the upload keeps the target and the shop's category in step. The upload stored targets only, so a listed shop kept its old channel and was missing from every report that counts Astha shops by channel.
