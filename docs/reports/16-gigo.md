# 16. GIGO Report

Source: the page of the current portal and the headings, parameters and flag counts of one exported month. No outlet, person or figure of that file is repeated here.

## Page

Wing, Division, Territory, House, Zone; a month; one button, Get Excel. Nothing is drawn on the page. File name: `GIGO_Summary_Report_<from>_to_<to>.xlsx`.

## Sheets

| Sheet | Content |
|---|---|
| Summary | Territory, Division, Wing and Date; per division the average score, its rating, the number of outlets and the share of outlets per flag; the rating table |
| Sales Spike >150% | outlets whose month's sales are more than 150 per cent above the average month |
| Memo Spike >150% | the same for the memo frequency |
| Overstock >50% SKU Spike | outlets where more than half of the products sold spike |
| Visit Sequence Change >10 | outlets with more than 10 out-of-sequence days |
| Visit Time 90 Min Deviation | outlets visited more than 90 minutes away from their usual time |
| SKU Spike | outlets with at least one product above 150 per cent |
| Raw Data | the scores, then every active outlet |

Columns of the outlet sheets: Date, SR Name, Outlet Code, Outlet Name, Avg Monthly Sales (3M), Current MTD Sales, Sales Δ %, Avg Order Memo Frequency (3M), Current Memo Frequency,
Visit Seq (Avg), Abnormal Visit Sequence Count, Last 3M Time Avg, Current Month Time Avg, Visit Time Deviation, SKU Spike, Anomaly Score.

## Score

Sales spike 2, high order frequency 2, SKU-level spike 2, overstock 2, visit sequence deviation 1, visit time deviation 1. In the exported month the score equals the sum of the
flags for every outlet; the sequence point is given from one out-of-sequence day, while its sheet starts above ten. Rating: A less than 5, B 5-6, C 7-8, D 9-10.

## Our definitions (not visible in the source)

- Average: the three calendar months before the chosen one, their total divided by three. Sales are net sales in taka.
- Memo frequency: memos per day on which the outlet bought.
- Visit order: the outlet's place among the outlets the route visited that day, by opening time. A day is out of sequence more than 10 places away from the three-month average place.
- Visit time: the average clock time (Asia/Dhaka) of the outlet's first SR call of a day.
- **An outlet without the earlier months is never flagged.** The exported month had no earlier months in the current portal; there every visited outlet compares with zero and is flagged.
- The Summary percentages are the real shares. In the exported month they were all 0.00% while the sheets listed hundreds of outlets.
- The SR name is personal data: empty until the user shows personal data.
