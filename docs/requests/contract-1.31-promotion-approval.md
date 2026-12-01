# Contract 1.31.0: maker is not checker on offer activation (lane S-PROMO-APPROVAL, D-PROMO-APPROVAL-01)

Additive only; no migration (the authors are already stored: `app.offer.created_by` and `app.offer_version.created_by`, and every status move and refusal is in `app.audit_log`).

- `setOfferStatus` to `active`: refused `403` `ERR_FORBIDDEN`, field error `body.to_status` / `maker_is_checker` (Bangla plus English `message`), when the caller created the offer or authored any of its versions (an edit). The check runs on the server after the replay, role and state checks. The refusal is written to the audit log as `activate_refused` (actor, offer, the makers) and nothing else changes. A successful activation's audit `after` carries `checker` and `makers`.
- New response member `Offer.made_by_you` (boolean, always sent): true when the caller is such a maker, so the portal shows the state and disables the button before the click. It says nothing about any other user.
- `getPromotionReport`: with `offer_id`, `flag_counts` narrow to the effective memos that carry that offer.
- Ending an active offer is not an activation and is unchanged.
- Tests: `AdminOffersTest` (same-user refusal, different-user success, edit makes the editor a maker, scope and role, replay), `PromotionReportApiTest` (flag narrowing, negative roles), `ContractConformanceTest` (the SUPERADMIN activation targets a draft made by admin1001).
