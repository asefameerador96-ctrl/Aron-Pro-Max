# Contract request: SR day flow (D-OWNER-FOLLOW-APSIS-01)

No contract change is needed for this lane's work: `VisitClosePayload` already has `call_photo_uuid`, `call_photo_skip_reason_code` and `zero_sale_reason_code`, and `outlet_change_request` already has the `cluster_create` type (contract 1.16.0).

Needed later (not requested yet): item 17 (reference figures in the quantity pop-up) needs the bundle to carry per-outlet SKU stats (`outlet_sku_stats`) on the phone's Bundle DTO.
