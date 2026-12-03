# Contract request (lane money-offers-programmes): `gift_status` for the Astha Gift Choice Report, contract 1.51.0

Lead-approved by the lane brief (row 94, the Astha Gift Choice Report, WEB-S-46). The change is additive for every older client:

1. `ReportQuery.gift_status` (all, yes, no; default all) is a new optional request property. An older client never sends it and gets `all`.
2. `ReportDefinition.filters` gains the enum member `gift_status`. It appears only in the definition of the `astha-gift-choice` report, which an older client does not list
   (the report key already existed in `ReportKey` and had no handler before this lane). The oasdiff tool reports an added response enum value as breaking in the general case; here no older
   client can receive it, because no report they know carries that filter.
3. `info.version` goes 1.44.0 to 1.51.0 (the neighbouring versions belong to other lanes).

Nothing is removed or renamed.
