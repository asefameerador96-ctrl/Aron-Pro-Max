# Contract 1.77.0 request: the options of the Sub Channel filter (lane portal-parity)

No migration. Decision: D-PORTAL-PARITY-17 in `DECISIONS.md`. Request side only; no response schema or enum changes, no phone-facing schema changes.

- `ReportQuery.pick_list` gains `sub_channel`: `report-pick-list` returns every row of `app.sub_channel` as `id` and `label`, the retired one included, because outlets of earlier periods still carry it.
- Why: the page read `GET /v1/admin/code-lists`, which does not return `sub_channel` and is closed to most report roles, so By Outlet and By Outlet By Day showed no Sub Channel filter. The ids of a code list are also not the ids that `ReportQuery.sub_channels` compares.
