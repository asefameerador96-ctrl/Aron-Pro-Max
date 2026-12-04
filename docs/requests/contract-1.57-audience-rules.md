# Contract 1.57.0: outlet audiences, the offer scope node type `audience` (lane audience-rules)

Request for the oasdiff breaking-change gate (docs/30 s3), written by the lane for the lead to confirm. Same form as `contract-1.56-level-targets.md`; the precedent for
accepting a response-enum widening is 1.7.0 (`UserScopeNode.node_type` gained `house`, D-CONTRACT-1-7-01).

**What oasdiff is expected to report (not run on the lane machine; CI runs it):** `response-property-enum-value-added` for the value `audience` of the inline enum
`scope[].node_type` of the schemas `Offer` and `OfferVersion`, on every response that carries them: `GET /v1/sync/bundle` and `GET /v1/sync/bundle/page` (`Bundle.offers`,
`BundlePage.rows`), the bundle delta, `listOffers`, `createOffer`, `getOffer`, `updateOffer`, `listOfferVersions`, `setOfferStatus` and the campaign reads that embed an offer.
The same value is added to the request enums of `OfferWrite` and `OfferPatch`, which is not breaking. `LoyaltyScopeNode` and `CampaignScopeNode` are not touched.

**Why the widening is the chosen design (D-AUDIENCE-01):** an offer names its audience as one more scope node, `{node_type: audience, node_id: <audience_version_id>}`.
The shared rule `Promotions.eligible` already groups scope nodes by type, ANDs the groups and ORs the nodes inside one, so the shared rules module and its `promo-*.json`
vectors stay byte-identical, and the phone and the server re-check agree by construction. A separate optional `Offer` member would be additive on paper but would FAIL OPEN:
a phone that ignores the unknown member would apply the offer at every outlet.

**Why it is safe for the phones and the portal in the field:**
- The phone reads `scope[].node_type` as a free string (`ScopeRef(type, id)`), never as a closed enum, so an old build parses the offer without error.
- An old build never puts an `audience` node into an outlet's node set, so the `audience` group of such an offer can never match: the offer is simply not applied. It fails closed.
- No offer carries the value until an administrator publishes an audience and attaches it to a new offer, so nothing changes for any client on the day the server ships.
- Known cost, stated in the lane's risks: at an outlet that IS a member, a memo from an old build does not carry the discount and the server flags it `promo_not_applied`.
  Rollout rule: activate an audience offer only after the SR fleet is on a build of this release. The portal shows this as a notice on the audience and offer pages.
- The portal (web) is deployed with the server and reads the regenerated types.

**Everything else is additive:**
- New operations `listAudienceMeasures` (`GET /v1/admin/audience-measures`), `listAudiences` (`GET /v1/admin/audiences`), `previewAudience` (`POST /v1/admin/audiences/preview`),
  `getAudience` and `putAudience` (`GET`, `PUT /v1/admin/audiences/{key}`) and `listAudienceMembers` (`GET /v1/admin/audiences/{key}/versions/{version}/members`).
- New schemas `AudienceKey`, `AudienceMeasure`, `AudienceMeasureCatalogue`, `AudienceLeaf`, `AudienceTree`, `AudienceEvidence`, `AudienceRun`, `AudienceOfferRef`, `AudienceVersion`,
  `AudienceListItem`, `AudiencePage`, `AudienceDetail`, `AudiencePreviewRequest`, `AudiencePreview`, `AudienceMember`, `AudienceMemberPage`, `AudienceWrite`, `AudienceWriteResult`
  and `BundleAudience`.
- Optional `Bundle.audiences` (array of `BundleAudience`, at most 50). The key is absent whenever no served offer names an audience, so every bundle of today keeps its
  `bundle_version`; an old phone stores an unknown top-level section raw and never reads it.
- Description-only: `ApprovalSubjectType` names the new subject `audience_publish` (the type is a pattern string, not an enum); `CampaignSimulation.warnings` names the new
  string `audience_offer_needs_outlet` (free strings). No `ProblemCode`, `AdminModule` or `BundleSectionName` value is added; the new refusals are field-error code strings
  (`audience_not_ready`, `one_audience_only`, `mixed_units`, `preview_timeout`, `too_many_members`) under the existing `ERR_VALIDATION`.

A caller that sends no `audience` node and calls none of the new operations gets exactly the answers it got before.

**Version:** the contract moves from 1.56.0 to 1.57.0.
