package com.aktcl.aron.feature.amo

/**
 * The AMO's New shop form asks for every field (D-OWNER-FOLLOW-APSIS-01, item 14; vendor AMO manual: fill every field including
 * Sub-Channel and Geo Classification, then GEO and photo). The other fields are checked by the shared request validation; these two were
 * optional on the phone and the server then refused to approve the request, so the AMO is now stopped at the button, offline, before anything is queued.
 */
object AmoNewShopRules {
    /** The classification fields still missing: a Sub-Channel and a known Geo Classification are both required. */
    fun missing(subChannelId: Long?, geoClass: String?, required: Boolean = true): Set<AmoFormError> = buildSet {
        // M-17: `cfg.amo.new_shop_classification_required` false = shown and optional (the web approver still sets Sub-Channel)
        if (!required) return@buildSet
        if (subChannelId == null) add(AmoFormError.SUB_CHANNEL)
        if (geoClass == null || geoClass !in OutletVerify.GEO_CLASSES) add(AmoFormError.GEO_CLASS)
    }
}
