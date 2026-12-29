# 12 SR Call Details (Zero Memo Reasoning and No Internet Memo)

Source: `12 SR Call Details - Logic.docx` (updated with business answers) and the header rows of the two sample workbooks. One report in Aron with a report filter that gives two layouts.

## Purpose

The route-level reports say how many calls ended without a sale and how many were offline. This report gives the outlet and the day behind each of those numbers, for the TSO and AMO.

- Zero Memo Reasoning: which outlets are visited but do not buy, how often and why; used to plan follow-up visits or trade offers.
- No Internet Memo: which outlets are in no-network areas; used to check memos made offline (synced later and harder to verify).

## Filters / parameters

- Location: Wing, Division, Territory, Distribution House, Zone (multi-select).
- Date range: one column block per day in the range.
- Report filter: "Zero Memo Reasoning" or "No Internet Memo".

Only outlets with at least one such call in the period are listed.

## Grain

One row per outlet (with its route and SR). One block of columns per date: 2 columns per day in Zero Memo Reasoning, 4 per day in No Internet Memo.

## Columns

First-tier headers as read from the workbooks; the per-day sub-columns are from the document (the second header row was not read).

### Common columns

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Wing, Division, Territory_Code, Territory, Zone, Route_Code, Route | Geography and route | master | - |
| Sr_Id | The SR who made the call(s) | call record | - |
| Outlet_Code, Outlet_Name | The outlet | master | - |
| Owner_Name | Outlet owner (personal data) | master | - |

The order of Sr_Id and Outlet_Code differs between the two layouts; the new system should use one order.

### Zero Memo Reasoning: per day

| Sub-column | Meaning | Values |
|---|---|---|
| Sales_Status | Status of the outlet's final call that day | `new_sale` = a regular sale call (here, closed with no memo); `repeat_sale` = the memo was edited to increase the sale; `edited_sale` = the memo was edited, down or up (here, edited down to zero); `--` if no zero-memo call that day |
| Reason | The reason the SR selected when closing the call without a sale | Stock Available; Outlet Closed during visit; Absence of owner; Insufficient Cash |

### No Internet Memo: per day

| Sub-column | Meaning | Values |
|---|---|---|
| Sale_Status | As above | new_sale, repeat_sale, edited_sale |
| Internet_Speed | Internet speed measured by the device at the moment of the call, when mobile data was on. Always 0 in the sample: Aron does not record the real value | number |
| Data_Connection | Whether mobile data was switched on at the moment of the call. Always "No" in the sample | Yes / No |
| Zero_Sale | "Yes" if the offline call ended without a sale, "No" if a memo was made | Yes / No |

## Business rules and edge cases

- Zero memo call: a completed call where no memo was made, or the memo was edited down to zero. The SR must select one of the **four fixed reasons** before the call can be closed.
- The reason is not verified; only the call itself is geo-fence checked. "Stock Available" (the outlet still has stock) is the most used reason by far; a high share on an SR or route can hide calls where the SR did not really try to sell, and should be watched.
- No-internet call: a completed call, with or without a memo, created while the device had no internet (same flag as report 11).
- At every call the device should store whether mobile data was on and, if on, the measured speed. That separates "no coverage" (data on, speed 0 or very low) from "data switched off by the SR", which need different follow-up.
- Cell value: only the outlet's **final call of the day** is shown. If an outlet had a zero call and later a sale, it does not appear in Zero Memo Reasoning that day.
- Friday is excluded from both layouts. No outlet is served on Friday; a Friday call is a data error.
- A `repeat_sale` should not end with zero (it is an edit that increases the sale); such rows need checking.
- Links to other reports, per route: No Internet Memo calls = Offline_Call (report 11) = Memo_With_No_Internet (report 04). Zero memo calls + Successful Call (report 07) = Total_Call (report 11). Every offline call with Zero_Sale = Yes also appears in Zero Memo Reasoning with a reason.

## Source tables in Apsis terms

Illustrative only: call record (route, outlet, SR, device, call date and start / end time, completed flag, zero-sale flag, zero reason id, sale status new / repeat / edited, version and latest-version flag, created-offline flag, data connection on / off at the call, internet speed measured at the call, GPS and within-fence flag, synced at); zero reason master (the fixed list of four); outlet master and route assignment.

## Sample workbook profile

| Workbook | Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|---|
| 12a Zero Memo Reasoning | By Outlet Zero Memo Reasoning | row 2: report title with the date range | 5 | 254,842 (includes the sub-header row; the document says 254,841 outlets) |
| 12b No Internet Memo | By Outlet No Internet Memo | same | 5 | 37,124 (includes the sub-header row) |

12a header: 11 leading columns, then 27 date blocks of two columns (the sample wrongly includes one Friday and leaves out the other three). 12b header: 11 leading columns, then 26 date blocks of four columns (no Fridays).

The source document carries the split of zero-memo calls by reason and by wing; not copied here.

## Status in our rebuild

**Built** (lane reports-geo, 2026-12-02, contract 1.42.0, V0236). Two report keys under one spec: `by-outlet-zero-memo-reasoning` (portal `/reports/zero-memo-reasoning`) and `by-outlet-no-internet-memo` (portal `/reports/no-internet-memo`), both read through `dw.v_sr_call`.

Built: the 11 common columns in one order (Wing, Division, Territory_Code, Territory, Zone, Route_Code, Route, Sr_Id, Outlet_Code, Outlet_Name, Owner_Name; Owner_Name is a personal column, masked without the claim) and a block per non-Friday day (a period is at most 62 days). Zero Memo Reasoning: Sales_Status and Reason of the outlet's final completed call of the day when it is a zero-memo call (completed, no active sale memo), `--` otherwise; Reason is the label of the `zero_sale_reason` code. No Internet Memo: Sale_Status, Internet_Speed, Data_Connection, Zero_Sale of the outlet's last completed offline call of the day. Outlets with no such call in the period are not listed. Streamed export through the shared export job. Every portal level except BRAND, scope from the token.

Missing, said plainly: **Internet_Speed is not measured** (no speed test, `docs/04` budgets, D-GEOCALL-03): the column is 0 on every call listed, as in the previous system. Data_Connection is an approximation from the call's connection facts (cellular = Yes; wifi, ethernet, other, none = No; n/a when an older phone sent none), not the real mobile-data switch (a new permission). `repeat_sale` follows the phone's Sales Journey rule and appears only while `cfg.sale.journey_repeat_sale_enabled` is on. Not verified against any real data.

## Open questions

- None open in the source.
- For us: measuring internet speed at every call costs data and battery (budgets in `docs/04`). A cheap proxy (network type and whether the last sync attempt succeeded) may be enough; needs the owner's decision.
