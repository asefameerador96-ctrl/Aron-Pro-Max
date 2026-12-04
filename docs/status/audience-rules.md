# Audience-rules lane status

## STATE (2026-12-04)
**Built:** the outlet-eligibility rule engine (D-AUDIENCE-01..06): `app.audience_def`, `audience_def_version`, `audience_run`, `audience_member` (V0337 to V0340); admin API `listAudienceMeasures`, `listAudiences`, `previewAudience`, `getAudience`, `putAudience`, `listAudienceMembers` (contract 1.57.0); the worker job `AudienceMaterializeJob`; the offer scope kind `audience` checked at order time (`PromoOffers`) and on the device (`PromoBundle.audienceIds`); the bundle section `audiences`; the portal pages `/admin/audiences` and the audience picker on the offer form.
**CI:** run 47355096374 green on shared, db, backend, backend app and analytics tests. The e2e fixes (`web/e2e/audiences.spec.ts`, mock job endpoint) are verified by the run of this push.
**Not verified from this lane (say so, do not claim):** a device walk with a real bundle; materialisation time on real history (no real data loaded yet); the Android jobs ran on the first push only.
**Open, later lanes:** audience-refresh (monthly re-roll), audience-measures-2 (value, memo count, k-of-n, win-back), audience-lists (include and exclude), audience-delta, campaign-level audience and release gate.
**Ranges:** V0341 to V0352 reserved and unused; V0333 to V0336 are never filled.
