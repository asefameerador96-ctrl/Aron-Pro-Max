# 13 Web Portal Dashboard

Source: `13 Web Portal Dashboard - Logic.docx` (updated with business answers). There is no sample workbook; the document is built on screenshots of the landing page, which are already described in `docs/ui-reference/web/dashboard-brief.md`. This file records the card definitions so they sit next to the report specs.

## Purpose

A live view of one selected day for management, wing and division heads, TSO and MIS: sales against the daily target by category, CPR, successful calls and STD by channel, memo or STD by brand, final submit, login and Bikroy Joma status, geo-fencing and a map of field force positions. Each user sees only the area they have access to.

## Filters / parameters

- Location: Wing, Division, Territory, House, Zone, each multi-select; default is everything the user may see.
- Product: Category, Segment, Brand, Variant; default All. Changes the product-based cards only.
- Date: one day; default today.
- The cards refresh only on Apply Filter.
- The house list must show each active house once (the current filter shows duplicates and deactivated houses).

## Grain

One figure set per card for the selected location, product and day. For today every figure is "till time" (everything synced up to the moment of load); for a past date, the day's final figures. Targets stay the full-day target, so achievement % rises through the day.

## Columns (cards and their formulas)

| Card | Figure | Formula | Unit |
|---|---|---|---|
| Sales (Cigarette), Sales (Bidi), Sales (Lighter in Pcs), Sales (Match in Dozen) | Total Sales | SUM(quantity) of the category's memo lines for the date, location and products; shown in Lakh / Crore | sticks, sticks, pieces, dozens |
| same | Percentage (ring) | Total Sales / Daily Target x 100 | % |
| same, "i" button | Daily Target | monthly target / working days in the month (Fridays and holidays excluded), summed over the routes in the filter. Wanted in the pop-up: Daily Target, Sales so far, Remaining (Target minus Sales, or 0) | category unit |
| Live CPR | Target Outlet | outlets on the routes scheduled for the day; manual routes and BR / Institutional Sales routes excluded | outlets |
| Live CPR | Successful Calls | outlets with at least one memo today on those routes | calls |
| Live CPR | CPR % | Successful Calls / Target Outlet x 100 | % |
| By Channel Successful Call | per channel count and share | COUNT(DISTINCT outlet with a memo today) by the outlet's channel (GT, DCC, Astha, RCC, MT, HoReCa); share = channel / sum of channels. No "Other" group | calls, % |
| Final Submit Status | Total Zone | zones in the filter | zones |
| Final Submit Status | Total Service Zone | zones that need a final submit today (zones with SR routes working that day) | zones |
| Final Submit Status | Total Final Submit, Remaining, ring % | service zones final-submitted (second submits ignored); Remaining = Service Zone minus Final Submit; % = Final Submit / Service Zone | zones, % |
| Login Status | Target Route | SR routes scheduled today | routes |
| Login Status | Successful Login, % | routes whose SR has checked in **and** downloaded today; % = Successful Login / Target Route | routes, % |
| Submit Status | Login successfully, Submitted successfully, % | routes that logged in; routes that have done Bikroy Joma today; % = Submitted / Logged in | routes, % |
| By Channel STD | per channel quantity and share | SUM(quantity) of today's memo lines by the outlet's channel. **Always cigarette only.** The channels add up to the Sales (Cigarette) card | sticks, % |
| Breakdown - STD / Memo | one bar per item | STD = SUM(quantity) by item; Memo = COUNT(DISTINCT memo) with the item, recounted at that level. Six settings, one active: By STD or By Memo, each by Segment, Brand or Variant | category unit or memos |
| Geo Fencing | Total Calls | all completed calls today, zero calls included | calls |
| Geo Fencing | Geo Validation, % | calls completed inside the outlet's radius; % = Geo Validation / Total Calls; the rest are Force Sales | calls, % |
| FF Geo Location (map) | one pin per route at the SR's latest position | pin colour = route geo-fencing % today: Red below 70%, Amber 70 to 90%, Green above 90%; filter by colour; clusters when zoomed out | - |
| FF Geo Location, route pop-up | SR name, contact, territory id and name, zone, route, date and time of the latest position, Miss Percentage | Miss % = share of today's calls outside the geo-fence = 100% minus geo-fencing % | % |

### Route details page (click a route pin)

| Element | Definition |
|---|---|
| Sale Start Position (flag) | Where the SR started selling (first call of the day) |
| Outlet Base Position (black) | Outlet of the route not called yet |
| Geo Validation (green) | Outlet called from inside its geo-fence |
| Photo Validation (red) | Outlet called from outside its geo-fence (Force Sale); the SR must capture a photo |
| SR Last Position | Latest GPS position; a line joins the call positions in order |
| Outlet pop-up | Outlet name, contact, code, cluster name, call time, category-wise sales of the call in their own units |
| Target vs Achievement | Per category: route sales today / route daily target; Last Sale Position (place name of the last outlet) |
| CPR card | Target Outlet (route outlets scheduled today), Successful Call, Geo Validation; % = Successful Call / Target Outlet |
| Time card | First Sale Time, Last Sale Time; Total Sale Time = last minus first; Average Sale Time = Total Sale Time / Successful Call; Distance Covered = length of the SR's path through the day's positions |

### Outlet details page (Sale Position, hit / miss)

Zone, route, outlet code, date, and the distance between base position and sale position in the header. Base Position = the outlet's approved base location. One marker per memo position: New Sale, Repeat Sale Position, Edited Sale Position; a line joins base and sale position. Pop-up: sale status, outlet code, distance, and the force-sale photo with a view button when the call was outside the fence. A call is a hit if straight-line distance <= the outlet's radius (20, 50 or 100 m), otherwise a miss (Force Sale).

## Business rules and edge cases

- Every figure is for the selected location and date, and for the selected products where the card is product-based. Sales are the route totals by any user or device, latest memo version only.
- Offline memos appear only after sync.
- Channel must be mandatory in the outlet master so the channel cards always add up to Successful Calls (in the sample they do not, because some outlets have no channel).
- In Breakdown STD mode, sticks, pieces and dozens would share one axis if all categories are shown; limit the STD view to one category or show the unit per bar.
- Memos must not be added across brands (one memo can hold several brands).
- Unsubmitted zones are auto-submitted at midnight.
- Performance: the page should read from summary tables updated as each memo, call, login, Bikroy Joma and final submit syncs (event-driven or within a few minutes), not from raw memo tables on each load, and should show a "last updated" time.
- The dashboard shows quantities, not money. No KPI on it is defined in taka.

## Source tables in Apsis terms

Illustrative only: memo header and lines (latest version); route daily target from the monthly upload; route schedule and outlet-route assignment; outlet master (channel, sub-channel); call record (completed, within fence, GPS, distance, photo); download / upload log; final submit log; user location log; outlet location history (base position); location master (house active flag).

## Sample workbook profile

None. The document embeds screenshots; they were not extracted.

## Status in our rebuild

**Built** in the sense of this check: an endpoint exists for every card and there are pages for the dashboard, the route map and the sale position. The look against the screenshots was not re-checked here.

- API (`contract/openapi.yaml`): `/v1/dashboards/national/sales` (total, daily target, sales so far, remaining, achievement, working days), `/national/cpr`, `/national/brand-cpr`, `/national/channel-calls`, `/national/final-submit` (total zones, service zones, final submitted, remaining), `/national/login-submit` and `/national/login-submit/users`, `/national/channel-std`, `/national/segment-share`, `/national/breakdown`, `/national/geo-fencing`, `/national/ff-geo/pins`, `/national/ff-geo/routes/{route_id}`, `/v1/dashboards/route-map/{route_id}`, `/v1/dashboards/sale-position/{outlet_id}`, `/national/filter-options`, `/national/freshness`.
- Backend: `backend/analytics/src/main/kotlin/com/aktcl/aron/backend/analytics/NationalDashboard.kt`, `NationalMaps.kt` (pin colour: red below 70, amber 70 to 90 inclusive, green above 90; outlet states not called / geo validated / photo validation; first and last sale time, average sale time, `distance_covered_m`), `NationalDto.kt`, `DashboardSummaries.kt` (summary tables, `db/migrations/V0099__dashboard_summaries.sql`), house de-duplication `/v1/admin/geo/house/duplicates`.
- Web: `web/src/app/(dashboards)/page.tsx`, `web/src/app/(dashboards)/dashboard/route-map/[routeId]/page.tsx`, `web/src/app/(dashboards)/dashboard/sale-position/[outletId]/page.tsx`, `web/src/components/national/`.
- Not verified in this check: each formula line by line (for example that Successful Login requires both check-in and download, that By Channel STD is forced to cigarette, that manual and dummy routes are excluded from Target Outlet); the brand card's denominator is a setting (`cfg.kpi.brand_cpr_denominator.tso`).

## Open questions

- Route map "Distance Covered": is the unit metres or kilometres, and is it measured along the SR's GPS track or between calls. (Our field is in metres; the source leaves the unit open.)

### Card-by-card check against the code (lane reports-master, 2026-12-02; nothing was built from it)

Read from `NationalDashboard.kt`, `NationalMaps.kt` and `DashboardSummaries.kt`. Cards not listed agree with the definition above. Formulas were read, not run against data.

| Card | Where our definition differs from the spec above |
|---|---|
| Live CPR | With a **product filter** the code narrows Successful Calls to the outlets that sold one of the filtered products (the denominator, Target Outlet, stays unfiltered), so CPR % falls when a brand is picked. The spec says the product filter changes the product-based cards only. Without a product filter the card agrees (target outlets of the scheduled normal SR routes; distinct outlets with an active memo). |
| By Channel Successful Call | The share is channel / (all channels **plus outlets with no channel or a channel outside the six**), and those outlets are returned as a separate `other` count. The spec: share = channel / sum of the six channels, no Other group. The two agree only when every outlet has a channel. |
| By Channel STD | Same denominator difference (quantity of outlets with no channel is in the total the shares divide by). Cigarette only and not limited to scheduled routes, as the spec says, so the six channels add up to the Sales (Cigarette) card only when no outlet lacks a channel. |
| Breakdown - STD / Memo | A **By Memo** view combined with a narrower product filter (a brand or variant filter on By Segment, a variant filter on By Brand) is refused with 400 `unsupported_combination`; the spec expects the count recounted at that level. STD shows one category per answer (the spec's own suggestion). |
| Geo Fencing | Total Calls and Geo Validation count the completed calls of the **scheduled normal SR routes** (planned, not excused, not AMO, manual or dummy; D-TSO-MAN-09). The spec says "all completed calls today, zero calls included"; calls on unscheduled routes or by AMOs are not in our figure. |
| FF Geo Location, route pop-up | The SR **contact** is always null (a personal column, shown only after the step-up read); the spec lists the contact. Miss % = 100 % minus geo-fencing %, as specified. |
| Route details, outlet pop-up | The outlet **contact** is null for the same reason. Not-called, geo-validated and photo-validation states, the call time and the category-wise sales agree. |
| Route details, Target vs Achievement | **Last Sale Position** is the *cluster name* of the outlet of the last active memo; the spec wants the place name of the last outlet. |

Agreeing, by reading: Sales cards (total, daily target = monthly target / working days at the scope node with Fridays and holidays out, remaining, ring; the ring is exact A x W / T, which differs from "sales / rounded daily target" only in the third decimal of the target), Final Submit Status, Login Status (login and download and check-in), Submit Status, the FF Geo pin colours (red below 70, amber 70 to 90, green above 90, no call = green), the route CPR card, the Time card (first and last sale, total, average = total / successful calls, distance along the track in metres), the outlet details page (hit when the distance is within the outlet's radius; new, repeat and edited markers).

Not checked here: the web side (Apply Filter, the house list showing each active house once, Lakh / Crore display), and every figure against data.
