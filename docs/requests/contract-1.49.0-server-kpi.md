# Contract 1.49.0 (lane server-kpi-dashboard, D-OWNER-FOLLOW-APSIS-01)

Additive. Versions 1.45.0 to 1.48.0 belong to other lanes; if one of them merges first, keep both change lines and only renumber the header.

- `GeoValidationSummary.visits` now counts completed calls (the vendor rule: abandoned and not-reached calls are not counted); `geo_valid_visits` is completed calls inside the fence.
- `GeoValidationSummary.outside_fence_calls` and `outside_fence_pct` (optional): completed calls outside the fence and their share.
- `KpiCategory.category_code` gains `bidi`: the BLM line counts bidi, match and lighter. An old phone treats any non-match category as lighter, so a bidi row shows as lighter until the Android follow-up lands.
- Migrations V0273 (route class function and `dw.v_route_day.is_target_route`), V0274 (completed-call pair on `dw.agg_daily_zone`, geo views) and V0275 (auto final submit default on). dw view contract 1.15 (meaning change only, columns unchanged).
- Android follow-ups: the phone's local geo-% strip may still count all visits; render a bidi BLM row with its own label.
