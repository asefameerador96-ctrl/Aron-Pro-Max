# Requests from lane field-parity-2 to the server lanes (contract, migrations, analytics)

From lane/field-parity-2 (2026-12-05). This lane was told to change Android, shared and docs files only (another lane owns the contract and the
migrations in parallel). Everything below needs a server change and was therefore NOT built; the Android side already reads the keys named here.

## 1. Three config keys (one migration, `app.cfg_key` rows as in V0265: area `field`, kind `policy`, value_type `bool`, scope global + zone, delivery `device`, `cfg.edit.field`)

| Key | Server default | What the phone does today when the key is absent | Effect |
|---|---|---|---|
| `cfg.tso.not_uploaded_includes_not_logged_in` | true | TRUE (D-P2-03) | TSO "Not Uploaded" tab lists every target route with no sales submit (joined on the phone from the two tabs) |
| `cfg.amo.new_shop_classification_required` | false (spec) | TRUE = required, as before | Sub-Channel and Geo Classification mandatory on the AMO's own New shop form. Note D-OWNER-FOLLOW-APSIS-01 item 14 made them mandatory because the approval refused without them: confirm with the owner before shipping `false` |
| `cfg.amo.verify_edit_shop_fields` | true | not read yet (G-14 is not built) | AMO may correct name / owner / mobile while verifying |

Add the keys to `SchemaV1aTest` `ruled`.

## 2. G-14: AMO corrects shop name, owner and mobile while verifying (NOT built)

Needs, as written in `lane-notes/specs/P-field-parity.md` s3.1 to s3.3: three nullable columns on `app.outlet_request_event`
(`corrected_name`, `corrected_owner_name`, `corrected_contact_number`), three optional members of the same names on
`OutletRequestVerificationPayload` (`additionalProperties: false` today, so the phone cannot send them), `proposed_original` on the
`OutletRequest` response, and the `OutletRequests.kt` handler changes. Once the contract carries the members, the Android work is: editable
`shopTextItems` in `AmoOutletVerifyHost.kt` (today `shopReadOnlyItems`), `VerifyError.Name/Owner/Mobile` in `OutletVerify.validate`, three
optional arguments on `AmoRecordWriter.decideRequest` and `AmoPayloads.outletRequestVerification`, behind the key above (absent = read-only).

## 3. M-19: AMO routes in the TSO Login and Bikroy Joma lists

The phone now joins the two tabs, and every row the server sends for a route (the SR and the AMO users of the route, `role`) is listed. Routes of
kind AMO are not target routes on the server (`NationalDashboard.kt`, login-submit and login-submit/users), so they are in neither tab and not in
`target_routes`. Including them is a server change (and changes the card's percentages): owner question 4 of the spec, default "no".

## 4. M-13: the AMO app's Sales Submit table

The SR app now fills the Server column from `digest.business_totals`. The AMO app shows the record-count table (it has no device-side business
figures yet); nothing is needed from the server for that, it is Android work left for a follow-up. One server question: the device column counts
every visit of the day as an outlet visited, the server leaves out abandoned and declined calls (contract note on `SubmitBusinessTotals`), so the
two numbers can differ by those calls. The row then shows the mismatch word; the submit is never blocked by it.

## 5. M-46: seed texts

`db/seed/01_geography_people.sql:41` and `tools/loadgen/generate.sql:94` say "Area Market Officer"; the company wording is "Assistant Marketing
Officer". Not edited here (server-side files).

## 6. Printed memo: the ladder's memo label

`docs/requests/android-printing-promo-label.md` item 1 (print the ladder's memo label instead of the fixed caption of the discounts table) is not
done: the caption is a template text of `core-printing`. Items 2 and 3 (the gift row prints the gift's name and pieces) are done on the phone
without a server change.
