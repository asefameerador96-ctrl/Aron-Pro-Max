# 09 Promotion Report (cashback and free items by route and date)

Source: `09 Promotion - Logic.docx` (updated with business answers) and the header rows of the four sample workbooks (one per category).

## Purpose

For each date, route and promotion: the cashback given (taka) or the free items given (quantity). Users: trade marketing (offer cost and reach), Finance (cashback cost), TSO and AMO (offer execution). Decision: what each offer cost and where it was used.

## Filters / parameters

Category (one download per category: Cigarette, Bidi, Lighter, Match), location (Wing to Zone), date range.

## Grain

One row per date, route, promotion and discount type. Rows exist only where the offer was given (no zero rows).

## Columns

Header as read from the workbooks (identical in all four).

| Column title | Meaning | Derivation | Unit |
|---|---|---|---|
| Date | Sales date | memo date | date |
| Wing_Code, Wing, Division_Code, Division, Territory_Code, Territory, House_Code, House, Zone_Code, Zone, Route_Code, Route | Geography down to the route | master | - |
| Brand | In fact the **promotion name** (sometimes only a brand name). The same brand can have several offers at once | promotion master | - |
| Discount_Type | Absolute Cash, Card, Gift, or Product Discount | promotion master | - |
| Volume | Number of free items given. Filled only for Gift and Product Discount; 0 otherwise | SUM(free quantity) on the memos of that route, date and promotion | items |
| Value | Taka given back. Filled only for Absolute Cash and Card; 0 otherwise | SUM(cashback amount) on the memos of that route, date and promotion | taka |

Derived, not shown: rate = Value or Volume divided by the quantity of the offer's products sold.

## Business rules and edge cases

### The four discount types (mechanics)

| Discount_Type | Mechanic | Effect on the memo |
|---|---|---|
| Absolute Cash (cashback / price incentive) | Taka off per unit bought, for example a fixed amount per stick of a brand. Also a slab form: buy N sticks, get a fixed taka amount, only on qualifying memos | Deducted on the memo; the memo value is **net** |
| Card (prize card, "Magic Box") | The device shows 3 digital bubbles. When the retailer buys a set amount, a bubble bursts and shows a prize in taka (5, 10, 15, 30, 50 or another amount) | The prize is deducted from the memo |
| Gift | Buying a set quantity earns a free item. The item can be the same product in another unit (matches: buy dozens, get free pieces), or a non-product item (a plate with lighters; a branded T-shirt or a small table fan in a cigarette launch offer) | Free item added to the memo |
| Product Discount | A free product of **another kind** (cross-SKU), for example a match product given with lighters | Free product added to the memo |

### Offer rules found in the sample month

These were derived by the document's author by matching each offer to the same route-day sales of its brand; they are observations, not the rule book. The business will supply the real rules during development.

| Offer (as named in the source) | Type | Rate observed |
|---|---|---|
| Price incentive on a value cigarette brand family (two variants) and one other brand | Cash | 1.00 taka per stick (1.30 on some days) |
| Price incentive on a second brand | Cash | 1.20 taka per stick (up to 1.50) |
| Price incentive on two variants of a premium family | Cash | 0.92 taka per stick |
| Price incentive on another brand, last five days of the month only | Cash | 0.30 taka per stick |
| Two small "Offer" promotions | Cash | about 0.30 taka per stick |
| "Buy 20 sticks, get 1 taka" on one brand | Cash, slab | 1 taka per 20 sticks, on qualifying memos only |
| Family-wide offer, Magic Box | Card | random bubble prize (5, 10, 15, 30, 50 taka); about 0.37 taka per stick on average |
| Family-wide "Offer" and "Price Incentive" (apply to **all SKUs of the family**) | Cash | about 0.29 to 0.38; about 1.20 taka per stick |
| Launch offer in six phases | Gift | branded T-shirt or small table fan, about 1 gift per 100 sticks |
| Second launch offer | Gift | about 1 gift per 60 sticks |
| Two bidi offers | Cash | 0.02 and about 0.013 taka per stick |
| Lighter "Rate Card", "Offer", "Wholesale" | Cash | 0.10; 0.40 to 0.80; up to 1.00 taka per lighter |
| Lighter with a plate | Gift | 1 plate per 50 lighters |
| Lighter with a match product | Product Discount | about 1 box per 30 lighters |
| Match, free pieces | Gift | about 1 free piece per dozen sold (6 dozen = 6 pieces) |
| Two match cash offers | Cash | 0.62 and 1.00 taka per dozen |

### Other rules

- The SR applies offers on the device when selling; the device checks the active offers for the products, outlet and date and applies them on the memo. This must work offline (our constraint 1).
- Rates, slabs, products, dates and eligible outlets must be held in a promotion master, not hard-coded.
- "Brand" is really the promotion: the new system needs a promotion id and name, with brand as a separate field.
- Several offers can run on the same brand at once (for example a price incentive and several launch-offer phases).
- Short offers exist (a few days, even one day), so the master must hold exact start and end dates.
- Family-wide offers apply to every SKU of a brand family.
- Latest memo version only.
- Price incentives explain why the value per stick in the Astha report (report 08) is below the list price: value is taken net from the device.
- A few rows fall on Fridays in the sample (data error).
- Every offer row falls on a route-day with sales of its brand.

## Source tables in Apsis terms

Illustrative only: promotion master (id, name, category, brand, products, discount type, rule: rate per unit or slab "buy X get Y", gift item and unit, start and end date, eligible areas, channels and outlets, budget); memo promotion lines (memo, promotion, qualifying quantity, cashback amount, free item and quantity); memo header and lines; gift item master (free match pieces, plate, a match product, branded T-shirt, small table fan, with units); Magic Box results (memo, bubble number, prize amount, threshold reached).

## Sample workbook profile

| Workbook | Sheet | Title rows | Header row | Rows under header |
|---|---|---|---|---|
| 09a Cigarette | Promotion report | row 2: report title with the date range | 6 | 560,989 |
| 09b Bidi | Promotion report | same | 6 | 4,160 |
| 09c Lighter | Promotion report | same | 6 | 102,102 |
| 09d Match | Promotion report | same | 6 | 77,978 |

The source document carries totals of cashback and free items by category and type for the sample month; not copied here.

## Status in our rebuild

**Partly.**

- Have: promotion report API `/v1/dashboards/promotions` (`getPromotionReport`, `backend/analytics/src/main/kotlin/com/aktcl/aron/backend/analytics/PromotionReport.kt`) grouped by offer, by day **or** by route, with memo count, applied rows, discount value, free goods quantity and value, and promotion flags; web page `web/src/app/(dashboards)/promotions/page.tsx`; stable view `dw.v_memo_promotion` (`db/migrations/V0214__dw_memo_promotion.sql`); offer admin `/v1/admin/offers` and `web/src/app/admin/discounts/`; the `discount` report (one row per memo discount line, `ReportHandlersB.kt`).
- Offer types in the contract (`Offer.offer_type`): `pct_discount`, `amount_per_unit`, `free_qty` (with a reward SKU, so cross-SKU free goods are possible), `drp_slide`; quantity tiers (slabs) from contract 1.32.0; scope by geography and channel; exclusive or stackable.
- Missing: the date x route x promotion x discount type grain in one export (ours groups by one key at a time); a per-category download; the **Card / Magic Box** mechanic (no match for it in the code); **non-product gift items** (T-shirt, fan, plate) with a gift item master; a memo-level slab of the form "buy N, get a fixed taka amount" (our `amount_per_unit` is per unit; tiers change the per-unit rate; not verified whether that covers it); the mapping of our offer types to the four Discount_Type labels.

## Open questions

- The real rule book (rates, slabs, products, periods, eligible outlets) is still to be supplied by the business.
- Magic Box: the threshold that bursts a bubble, the prize distribution and whether the prize is drawn on the device offline are not stated.
- Whether gifts that are not products are stock-controlled.

### Update (lane reports-master, 2026-12-02, contract 1.44.0)

**Built:** report key `promotion` (`ReportHandlersE.kt`, shared rules in `PromotionSpecSql.kt`): one row per date, route, promotion and discount type in the spec's column order (Date, Wing_Code to Route, Brand = the promotion name, Discount_Type, Volume, Value) plus a trailing `Category` (so an all-category view never merges two categories; the per-category download is the `category` filter); `getPromotionReport` gains `category` and `group_by=discount_type` and its page a category select and a link to the export. Discount type: an offer row is Absolute Cash; free goods of a cross-SKU offer (`cross_sku`) are Product Discount; any other free goods are Gift. Category: the category of the BOUGHT line (a lighter bought with a free match box is a Lighter promotion, the box is its Volume); an entire-memo row takes the category with the larger gross on the memo. A stacked pair is two rows (both real cost); only active (latest-version, not voided, not data-voided) rows count. BRAND reads its own brands, read live from `app.user_brand_scope`.

**Still missing:** the Card (Magic Box) discount type (no mechanic in the code); non-product gift items (T-shirt, fan, plate: no gift item master); Volume in the spec is "items" (free pieces for matches) while we hold base units of the reward SKU (dozens for matches); one file is bounded by `cfg.ops.report_export_max_rows` (200,000 by default) and the cigarette workbook of the spec has 560,989 rows a month, so a month is exported per category and per zone range or the limit is raised by the owner.

## Ladder promotions and the vendor layout (lane promo-engine-2, contract 1.59.0, D-PROMO2-07)

- **Discount type.** A row a prize draw gave is `Card`; a gift row (a gift item, no SKU) is `Gift`; a free SKU of a ladder tier is `Product Discount`; ladder cash is
  `Absolute Cash`. The older rules above are unchanged. The ladder members are read through the stable view `dw.v_memo_promotion_tier`.
- **Brand.** The display name of the offer's group (`app.offer_group`, named on the Promotion Portal with `putOfferGroup`) when the group has one; else the offer title.
- **Promotion filter.** `promotion` keeps one offer (single select).
- **Vendor layout.** With `location` = wing, division, territory, house or route (Location Type) the report is grouped like the vendor's Promotion Report:
  `Date | <Location>_Code | <Location> | Brand | Discount_Type | Volume | Value | Sales_Volume`, one row per day with `date_grouping` `day` (By Date), no Date
  column with `total`. Sales_Volume is the bought quantity the offers were measured on, taken once per memo, offer and line (a row group of two discount types of
  one offer shows it on both rows). An offer that is not a ladder stores no measured quantity: the bought line's quantity is used; an entire-memo offer names no line
  and shows 0. Without `location` the report keeps its route-level columns.
- **Export.** The xlsx of the vendor layout has the sheet "Promotion report", the title "Promotion Report ( <from> to <to> )" merged over B2:F3, the header on row 6
  from column B, and the file name `Promotion-report-by-<Category>-by-<location type>-by-date-(<from>-to-<to>).xlsx` (`All` when not exactly one category is chosen,
  `by-total` instead of `by-date` for the Total grouping; dates are ISO). A queued export job (above the sync row limit) has the same sheet but keeps the job's
  stored file name.
