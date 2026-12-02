# Contract 1.48.0 request: lane amo-app (D-OWNER-FOLLOW-APSIS-01)

Reserved version 1.48.0; the neighbouring versions belong to other lanes. Additive only. Migration V0265 (config key only).

## 1. `getOutletSalesByDate` window (reconcile row 30)

`GET /v1/outlets/{outlet_id}/sales-by-date`: `business_date` may be up to 400 days before today (1.11.0 said 90), never the future (400 `ERR_VALIDATION`). One outlet and one date per request; the outlet must be in
the reach of the token (403 `ERR_FORBIDDEN` otherwise). The description of the operation is updated. `/v1/team/journey` keeps its 90 days. Supersedes the 90-day part of D-AMO-CALLS-04 and D-AMO-FND-13.
Note: no effect before go-live + 90 days (nothing older exists, rule 3).

## 2. `CodeItem.id` on the `sub_channel` list (reconcile row 14)

The schema already had the read-only `id` (docs/24 s14a R20), but the bundle builder never filled it, so the AMO's New shop form had an empty Sub-Channel list. The bundle now sends `id` on `sub_channel` items
that stand for an active `app.sub_channel` row (matched by the item's `attrs.value` to `sub_channel.code`). No other list gets an id; the member is left out, never null. No schema change.

## 3. AMO Astha (reconcile row 38)

The bundle `programmes.astha_targets` (and `astha_truncated`, `astha_truncated_months`) for the AMO role now covers every route of the AMO's zone(s), derived from the token's reach on the server (BundleProgrammes.asthaTargets unchanged,
cap MAX_ASTHA_ROWS = 1000). `GET /v1/programmes/astha/targets?quarter=` already served the AMO role; the AMO phone sends the quarter only and never a route id.

## 4. Config key (reconcile row 12)

V0265 registers `cfg.amo.manual_override_max_per_day` (int, default 10, 0 to 100, scopes global, territory, zone, delivery device, edit permission `cfg.edit.field`). The number 10 stays an owner question (MQ-14).
