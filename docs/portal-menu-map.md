# Portal menu map (lane portal-familiarity)

Written by `web/tests/nav-tree.test.ts` from `web/src/lib/menu/nav-tree.ts`; do not edit by hand.
Each line is a menu entry of the current portal, by its name there, and the page of ours it opens. A user sees an entry only when
his role (and, for an ADMIN, his module grants) allows it; the server decides the data on every page again.

## TSO menu

| Entry of the current portal | Our page |
|---|---|
| Dashboard | `/` |
| Retailer > Browse Retailer | `/reports/browse-retailer` |
| Retailer > Propose outlet change | `/admin/outlet-change` |
| QC > QC Entry | `/entry/qc` |
| QC > QC Report (Market & Warehouse) | `/reports/qc` |
| QC > Warehouse QC Entry | `/entry/warehouse-qc` |
| QC > Route wise QC Report | `/reports/route-qc` |
| Sales Plan | `/admin/sales-plan` |
| Products > Browse Category | `/products/category` |
| Products > Browse Segment | `/products/segment` |
| Products > Browse Brands | `/products/brand` |
| Products > Browse Variant | `/products/variant` |
| Products > Browse SKUs | `/reports/skus` |
| Products > Browse Product Tree | `/products/tree` |
| Route Planning > Browse Routes | `/routes` |
| Data Entry > Web Entry | `/entry/web` |
| Data Entry > Final Submit | `/final-submit/submit` |
| Reports > STD Memo Report | `/reports/std-memo-by-route` |
| Reports > SR Efficiency Report | `/reports/sr-air-summary` |
| Reports > DSS Report | `/reports/dss-by-route` |
| Reports > DS-RRS Report | `/reports/ds-rrs` |
| Reports > Route wise STD Report | `/reports/route-std` |
| Reports > Data Entry Log | `/reports/download-upload-log` |
| Reports > Final Submit Log Report | `/reports/final-submit-zone-log` |
| Reports > Route wise Memo Report | `/reports/route-memo` |
| Reports > Route wise BSR & CPR Report | `/reports/cpr-bsr-by-route` |
| Reports > By Outlet Report | `/reports/by-outlet-product` |
| Reports > Astha Report | `/reports/astha-outlet` |
| Reports > GIGO Report | `/reports/gigo` |
| Reports > KPI Report | `/admin/kpi-payout` |
| Target > Set Target | `/admin/territory-targets/set` |
| Target > Target Allocation Report | `/admin/territory-targets` |
| Target > Target Approve List | `/admin/territory-targets/approve` |
| Supervisory Module > AMO Call Report | `/reports/amo-call` |
| Outlet > SR Outlets Reports | `/reports/outlet-requests` |
| Outlet > Outlet Approval Panel | `/admin/outlet-requests` |
| Retailer Wholesale Outlet | `/admin/wholesale-marking` |
| Credentials | `/credentials` |
| SR Device OTP | `/device-otp` |
| Astha Gift Panel > Astha Gift Choice Report | `/reports/astha-gift-choice` |

## Head-office menu (National, Wing Manager, DMO, Brand, Admin)

| Entry of the current portal | Our page |
|---|---|
| Dashboard | `/` |
| Retailer > Browse Retailer | `/reports/browse-retailer` |
| Retailer > Propose outlet change | `/admin/outlet-change` |
| Products > Browse Category | `/products/category` |
| Products > Browse Segment | `/products/segment` |
| Products > Browse Brands | `/products/brand` |
| Products > Browse Variant | `/products/variant` |
| Products > Browse SKUs | `/reports/skus` |
| Products > Browse Product Tree | `/products/tree` |
| Route Planning > Browse Routes | `/routes` |
| Data Entry > Web Entry | `/entry/web` |
| Data Entry > Final Submit | `/final-submit/submit` |
| Data Entry > QC Entry | `/entry/qc` |
| Data Entry > Warehouse QC Entry | `/entry/warehouse-qc` |
| Reports > By Route Geo Capture | `/reports/by-route-geo-capture` |
| Reports > Task Planner | `/reports/task-planner` |
| Reports > STD Memo Report | `/reports/std-memo-by-route` |
| Reports > SR Efficiency Report | `/reports/sr-air-summary` |
| Reports > Route wise STD Report | `/reports/route-std` |
| Reports > Data Entry Log | `/reports/download-upload-log` |
| Reports > Final Submit Log Report | `/reports/final-submit-zone-log` |
| Reports > CPR & BSR Report | `/reports/cpr-bsr-by-route` |
| Reports > By Outlet Report | `/reports/by-outlet-product` |
| Reports > Astha Report | `/reports/astha-outlet` |
| Reports > Trend Setter | `/reports/trend-setter` |
| Reports > GIGO Report | `/reports/gigo` |
| Reports > Campaign Gift Redemption | `/reports/campaign-gift-redemption` |
| Reports > Discount Report | `/reports/promotion` |
| Reports > By Outlet By Day Report | `/reports/by-outlet-by-day` |
| Reports > KPI Report | `/admin/kpi-payout` |
| Reports > Online Offline Sales | `/reports/online-offline-sales` |
| Reports > Free Sample Report | `/reports/free-sample` |
| Reports > TSO Top Sheet Performance Report | `/reports/tso-top-sheet` |
| Reports > TSO Daily Tracking Report Dashboard | `/reports/tso-sr-daily` |
| Reports > Match Box Lifting Star | `/reports/match-box-lifting-star` |
| Reports > Maxim Trend Setter Campaign | `/reports/maxim-trend-setter` |
| Reports > Unique Memo Report | `/reports/unique-memo` |
| Reports > Outlet Reach Report | `/reports/outlet-reach` |
| Target > Set Target | `/admin/territory-targets/set` |
| Target > Target Allocation Report | `/admin/territory-targets` |
| Target > Target Approve List | `/admin/territory-targets/approve` |
| Target > Target Revise List | `/admin/territory-targets/revise` |
| Outlet > SR Outlets Reports | `/reports/outlet-requests` |
| Outlet > Outlet Approval Panel | `/admin/outlet-requests` |
| Outlet > Outlet Approval Panel | `/reports/outlet-approval` |
| Credentials | `/credentials` |
| Astha Gift Panel > Astha Gift Choice Report | `/reports/astha-gift-choice` |
| Tutorial | `/tutorial` |
| Performance Leaderboard | `/leaderboard` |
| Superstar Program > Superstar Reward | `/reports/superstar-reward` |
| Superstar Program > Superstar Campaign Report | `/reports/superstar-campaign` |
| Daily Tracking Dashboard | `/daily-tracking` |
| Tri-max Report > Reward Report (october) | `/reports/tri-max-reward` |

## Entries of the current portal that have no page yet (not shown in the menu)

| Entry of the current portal | Why |
|---|---|
| Data Entry > Astha Web Entry | the API (`getAsthaWebEntry`, `saveAsthaWebEntry`) is in the contract but not served by the backend yet |
| Astha Gift Panel > Astha Gift Choice Panel | the write (`putGiftChoices`) is in the contract but not served by the backend yet; the Astha Gift Choice Report is there |
| Reports > Loyalty Program - Diamond League Report | not built: the owner left this report out of the national reports lane |

## Ours, not in the current portal

Pages the current portal does not have are listed after its entries: other report layouts under "More reports", other pages under
"More", and the admin tools under "Administration" (with Sync health, Exceptions, Flagged memos and Calls for ADMIN, SUPERADMIN,
SUPPORT and NATIONAL).
