# Handover: lane amo-app, vendor follow (D-OWNER-FOLLOW-APSIS-01), reconcile rows 12, 13, 14, 27, 30, 38

Branch `lane/amo-app`, contract 1.48.0 (neighbouring versions belong to other lanes), migration V0265 only (config key). Decisions: `D-AMO-OVERRIDE-CAP-01`, `D-AMO-NEWSHOP-01`, `D-AMO-PREVSALE-400-01`, `D-AMO-ASTHA-01`, `D-AMO-CALLREPORT-01` at the end of `DECISIONS.md`.

| Row | Item | State | Proof |
| --- | --- | --- | --- |
| 12 | Manual Override daily limit | key `cfg.amo.manual_override_max_per_day` (default 10, MQ-14 open) | `AmoOverrideCapV0265Test`, `SchemaV1aTest` |
| 13 | SR Performance Assessment brand list | `cfg.rubric.distribution_brands` | `PerfAssessmentTest` |
| 14 | AMO New shop every field | required Sub-Channel and Geo Classification, `CodeItem.id` on the bundle sub_channel list | `AmoNewShopRulesTest`, `AmoZoneBundleTest` |
| 27 | AMO Call Report summary and AMO picker | `report_type`, `report_by`, `user_id` on `amo-call` | `AmoCallReportTest`, `amo-call-report-query.test.ts` |
| 30 | View previous sale any date | 400 days back, never the future | `AmoFoundationF2Test`, `PreviousSalesTest` |
| 38 | Astha tile on the AMO app (read only) | zone-wide programmes section from the token | `AmoAsthaTileTest`, `AsthaZoneFetcherTest` |

Not in this lane (HOLD): rows 54, 83, 84, 40.

Row 27 open question for the owner: one header row of the vendor Excel (no data rows) and the vendor meaning of an AMO "sales call"; the summary columns are ours until then.
