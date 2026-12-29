# Campaign reports: Maxim Trend Setter, Superstar Campaign and Superstar Reward

The rules were derived from the vendor's Superstar Reward file of September (712,910 shops, national) and the sales of the same month, and checked row by row.
Nothing of the file is in this repository. Decision: D-CAMPAIGN-RULES-01. Tests: `NationalReportsTest`.

## Settings of a campaign (`app.programme.rules`, edited on the campaign page)

| Key | Meaning | Super Star |
|---|---|---|
| `criteria_memo_qty` | sticks of the campaign's products in one memo that meet the sales criteria | 100 |
| `criteria_memo_qty_high` | the smaller memo that also meets it when the low products are left out | 60 |
| `criteria_low_sku_ids` | the low products, comma separated ids | the low-price brand |
| `checkpoint_day`, `checkpoint_pct` | share of the target that must be sold up to and including that day of the campaign | 16, 40 |
| `reward_<slab code>` | amount in taka of the slab | 500 / 750 / 1,250 / 2,000 / 2,500 |

The slabs and their thresholds are the campaign's tiers; the campaign's products are its qualifying products. A shop with targets per SKU uses those SKUs instead.

## Columns

- **Is Sales Criteria Achieved**: Yes when one memo is large enough. A campaign without the settings shows Yes for every shop, as the vendor's Maxim sheet does. (98.9 per cent of the rows.)
- **Std / Memo Achievement**: sticks and memos of the campaign's products in the period. (99.9 per cent.)
- **40 % Eligible**: the share of the target reached by the checkpoint day. (99.7 per cent.)
- **Reward Eligible**: 40 % Eligible, and the stick target, and the memo target. (All but 6 rows.)
- **Final slab**: the highest slab whose threshold is reached; "Not Eligible" without a reward. **Reward amount**: that slab's amount, else 0.
- **Is Delivered**: Yes when a redemption of the campaign is recorded for the shop. **Signature** stays empty for the pen.
- **Visit Day**: "Daily" or the days of the route in brackets.

The workbook of Maxim Trend Setter has the vendor's sheet name, title and file name; the headings are on row 6 from column B.
