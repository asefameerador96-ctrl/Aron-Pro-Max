# Lane national-reports (2026-12-05)

Records: D-NATIONAL-REPORTS-01..08 in DECISIONS.md. Contract 1.68.0, no migration (V0412 to V0416 unused). Menu map: `docs/portal-menu-map.md`.

## Built

Trend Setter, Maxim Trend Setter Campaign, Superstar Campaign Report, Outlet Reach Report, Campaign Gift Redemption, Match Box Lifting Star, Unique Memo Report, Superstar Reward, Tri-max Reward Report, Discount Report and Astha Report filters, Browse Retailer with Edit Retailer, Geo Fencing Report page and the Dashboard card link.

## Columns left null (no rule or no data in our model)

- Campaign pages and Superstar Reward: Is Sales Criteria Achieved. Superstar Reward also: Visit Day, 40% Eligible, Final Slab, Reward Eligible, Reward Amount, Is Delivered, Signature.
- Tri-max Reward: Total Reward Amount (Frequency Day carries the route visit kind).
- Match Box Lifting Star: Route_2 columns, Sr_Id, Sr_Name and every sales, target, ADS, status and incentive column.
- Browse Retailer: NID, TIN, Trade License (held encrypted).

## Not verified

- Kotlin and the database tests ran only in CI. Programme families, Outlet Reach derivations and the Discount file names for other combinations are derivations.
- Day Wise and Brand Wise Astha layouts, the Astha file name zone part, and the single-sheet title row of the Excel workbooks (the vendor files have none on some pages).
