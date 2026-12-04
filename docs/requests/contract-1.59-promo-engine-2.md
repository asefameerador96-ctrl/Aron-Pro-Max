# Contract 1.59.0: ladder promotions, `additive` stacking, offer groups (lane promo-engine-2)

Request for the oasdiff breaking-change gate (docs/30 s3), written by the lane for the lead to confirm. Same form as `contract-1.57-audience-rules.md`; the precedent
for accepting a response-enum widening is 1.7.0 (`UserScopeNode.node_type` gained `house`, D-CONTRACT-1-7-01) and 1.57.0 (`scope[].node_type` gained `audience`).
1.58.0 is left to the lane that holds it; this lane was given 1.59.0.

**What oasdiff is expected to report (not run on the lane machine; CI runs it):** `response-property-enum-value-added` for

- the value `ladder` of the inline enum `offer_type` of `Offer`, `OfferVersion` and `CampaignOfferRef`;
- the value `additive` of the inline enum `stacking` of `Offer` and `OfferVersion`;
- the value `named` of `CampaignSimulation.offers_considered[].source`;

on every response that carries them: `GET /v1/sync/bundle`, `GET /v1/sync/bundle/page` and the bundle delta (`Bundle.offers`), `listOffers`, `createOffer`, `getOffer`,
`updateOffer`, `listOfferVersions`, `setOfferStatus`, the campaign reads that embed an offer reference, and `simulateCampaign`. The same values on `OfferWrite` and
`OfferPatch` are request enums and not breaking. Everything else in 1.59.0 is additive: new optional request members, new always-nullable response members
(`Offer.rule`, `Offer.reissued_from_offer_id`, `OfferVersion.rule`, `tier_no` / `prize_no` / `gift_id` of a simulated row), five optional members of
`MemoDiscountPayload`, two new operations and seven new schemas.

**Why the widening is the chosen design (D-PROMO2-01):** a ladder is one more offer type on the existing offer, version, campaign, approval, bundle and re-check
path. A second resource beside `Offer` would duplicate scope, audience, status, approval and the bundle section, and the phone would need a second eligibility path
that could drift from the first.

**Why it is safe for the phones and the portal in the field:**

- The phone reads `offer_type` and `stacking` as free strings. Since contract 1.32.0 a phone build skips any offer that carries a non-empty `rule`
  (`PromoBundle.one`), so an older build never applies a ladder: it fails closed (gives less, never more).
- An older build treats an unknown `stacking` value as exclusive, so an `additive` offer of an older type competes instead of adding: again less, never more.
- Known cost: a memo from an older build at an outlet that qualifies carries no ladder benefit; the server accepts it and counts it `promo_not_applied`.
  Rollout rule: activate a ladder only after the SR fleet is on a build of this release. `cfg.promo.engine2_enabled` (default on) is the kill switch: off, no
  ladder is served to any phone and none is re-checked.
- No offer carries the new values until a Promotion Portal Owner saves a ladder and it is activated, so nothing changes for any client on the day the server ships.
- The web portal's generated types are regenerated in the same push (`web/src/contract/openapi.d.ts`) and the two label keys are added, so the portal lists a
  ladder by name. The ladder builder itself is PART 3 of the lane.

**Decision asked of the lead:** confirm the three response-enum widenings above for 1.59.0.
