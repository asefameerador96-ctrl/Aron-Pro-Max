# Lane field-parity-2: status

Date: 2026-12-05. Branch `lane/field-parity-2` (from integration head ed98de656). Android, docs and request files only: no migration, no
contract change, no backend file (D-P2-01). Decisions D-P2-01 to D-P2-09 in `DECISIONS.md`. Spec: `lane-notes/specs/P-field-parity.md`.

## What is built

| Item | What | Where |
|---|---|---|
| M-13 | SR Sales Submit table: the Server column is filled from `digest.business_totals` (display only, never a gate) | `core-sync/.../SubmitDigest.kt`, `feature-dayclose/.../DigestServerBusiness.kt`, `app-sr/.../RoomSaleReads.kt` (`categoryRows`), `SrSaleKit.kt` |
| M-15 | AMO sales-till-now: a complete report prints 0 memos, "Memo: pending" only when the report cannot say | `feature-amo/.../TeamReportModels.kt`, `app-amo/.../AmoReportHub.kt` |
| M-17 | AMO own New shop: Sub-Channel and Geo Classification optional when `cfg.amo.new_shop_classification_required` is served `false` (absent = required, as before) | `AmoNewShopRules.kt`, `AmoDay.kt`, `AmoOutletOwnForms.kt` |
| M-19 | TSO Not Uploaded = every target route with no submit (the two server tabs joined on the phone; SR first, then the AMO users of the route) | `feature-tso/.../TsoDashboard.kt` (`mergedWith`), `TsoDashboardScreens.kt` (`mergedNotUploaded`), `app-tso/.../TsoDashboardHost.kt`, `TsoReadModels.kt` |
| M-21 | TSO Final Submit: OK closes the dialog, the routes stay, Submit stays off; Back goes to the pickers | `feature-tso/.../finalsubmit/FinalSubmit.kt`, `FinalSubmitScreen.kt` |
| M-11 | Already built (previous day, ADS, SDLW from `outlet_sku_stats`); stale comment and test message corrected | `SrSaleHosts.kt`, `SrCallStartHostTest.kt` |
| M-46 | "Assistant Marketing Officer"; the AMO sells when covering a route | `docs/01-overview.md`, `docs/07-amo-app.md`, D-P2-08 |
| LOW | SR Settings language tile "en"; AMO login footer "AMO App / (version - x.y)" | `core-ui` strings, `feature-home/.../SettingsScreen.kt`, `feature-amo` `strings_shell.xml`, `app-amo/.../MainActivity.kt` |
| Print | The printed memo's promotion gift row shows the gift's name and pieces | `feature-memo/.../PrintMapping.kt`, `MemoModels.kt`, `RoomMemoAdapters.kt`, `app-sr` `giftNamesOf` |

Tests added or extended: `SubmitDigestTest`, `DigestServerBusinessTest`, `TeamMemoPendingTest`, `AmoNewShopRulesTest`, `LoginSubmitUsersMergeTest`,
`TsoApiTest`, `FinalSubmitTest`, `PrintMappingTest`, `GiftNamesTest`.

## Not built (and why)

- **G-14** (AMO corrects shop name, owner, mobile on verify): needs a migration, a contract change and the server handler. Request: `docs/requests/field-parity-2-server.md` s2.
- **The three config keys** are not registered (a migration). The phone reads two of them already; absent, M-19 is ON and M-17 stays "required" (D-P2-03, D-P2-04).
- **AMO-kind routes** as target routes in the TSO lists: a server change (request s3).
- **M-13 in the AMO app**: the AMO Sales Submit keeps the record-count table (no device-side business figures there yet).
- **SR L1** (outlet target % with two decimals): about 25 goldens and a narrow column; needs a look on a device (D-P2-09).
- **AMO L8**, the seed texts of M-46, the ladder's memo label on the printed memo.
- No screenshot golden was changed or added: no existing screenshot test renders a changed state. New goldens for the "routes stay" state of Final Submit and for a filled Server column fed by the digest were not recorded.

## CI

See the last run of the branch (`gh run list --repo asefameerador96-ctrl/Aron-Pro-Max --branch lane/field-parity-2 --limit 1`); the run and the result of each job are in the lane's final report.

## NOT verified (no device, no emulator, no local Kotlin build here)

Nothing was run on a phone. A device walk is most needed for:

1. **M-13**: the Sales Submit table with the Server column against a real server day: that outlets visited agree when a call was declined or abandoned (the phone counts every visit, the server does not: a mismatch word would show), with a ladder gift, free packets and lighter pieces on the day.
2. **Printed memo with a gift**: the gift row's name in Bangla on the thermal paper, its width, and the word for pieces.
3. **M-19**: Not Uploaded on a weak link (two reads), the order of the rows, the count against the Dashboard card.
4. **M-21**: OK then Back on the Final Submit, and a kill and relaunch after the dialog.
5. **AMO login footer** on two lines, and the SR language tile.
