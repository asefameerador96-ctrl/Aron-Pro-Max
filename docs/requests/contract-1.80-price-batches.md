# Contract 1.80.0 request: the price batches that wait for approval (lane portal-parity)

No migration. Decision: D-PRICE-APPROVAL-01 in `DECISIONS.md`. Additive.

- `GET /v1/admin/prices/batches` (`listPriceBatches`): the price batches in a state (`pending_approval` by default), with who submitted them, the reason, the largest change and each price next to the one in force.
- Why: a price change above `cfg.price.max_change_pct` is stored and waits for a second person. The decision operation existed, but nothing listed the waiting batches, so the portal could not offer it and such a change could never be approved from the front end.
