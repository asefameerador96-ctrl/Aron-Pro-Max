package com.aktcl.aron.sr

import com.aktcl.aron.core.common.orNullKeepingCancellation
import com.aktcl.aron.core.database.repo.ReferenceRepository

/**
 * The Home tiles of the programmes (SRM-B-61): `cfg.flag.astha_ui` and `cfg.flag.loyalty_ui` (registry default ON) show Astha and Loyalty
 * Point, `cfg.flag.superstar_ui` (registry default ON since D-OWNER-FOLLOW-APSIS-01: the vendor home has 15 tiles ending with Match Program) shows Match Program. With every key absent the SR sees all 15 tiles.
 * A stored value is a JSON boolean text: it is read like AMO reads its flags (trimmed, quotes stripped, case ignored); anything else is
 * the registry default, never a guess.
 */
internal object ProgrammeFlags {
    const val ASTHA = "cfg.flag.astha_ui"
    const val LOYALTY = "cfg.flag.loyalty_ui"
    const val SUPERSTAR = "cfg.flag.superstar_ui"

    /** The vendor Sale page has no skip control (a shop with no sale is a zero sale); ours is an extra, kept in code and OFF unless the server turns it on. */
    const val SKIP_SHOP = "cfg.sr.skip_shop_enabled"

    /** The vendor Sale flow has no separate "No sale" button: a call with nothing sold is a zero sale with the vendor's four reasons. Ours is an extra, OFF unless the server turns it on. */
    const val NO_SALE_BUTTON = "cfg.sr.no_sale_button_enabled"

    suspend fun noSaleButtonEnabled(reference: ReferenceRepository, nowIso: String): Boolean = on(orNullKeepingCancellation { reference.config(NO_SALE_BUTTON, nowIso) }, default = false)

    suspend fun skipShopEnabled(reference: ReferenceRepository, nowIso: String): Boolean = on(orNullKeepingCancellation { reference.config(SKIP_SHOP, nowIso) }, default = false)

    fun on(raw: String?, default: Boolean): Boolean = when (raw?.trim()?.trim('"')?.trim()?.lowercase()) { "true" -> true; "false" -> false; else -> default }

    /** The tile keys of [com.aktcl.aron.feature.home.HomeTile] to show, from the stored texts of the three flags (null = absent). */
    fun tiles(astha: String?, loyalty: String?, superstar: String?): Set<String> = setOfNotNull(
        "astha".takeIf { on(astha, true) }, "loyalty_point".takeIf { on(loyalty, true) }, "match_program".takeIf { on(superstar, true) },
    )

    suspend fun enabledTiles(reference: ReferenceRepository, nowIso: String): Set<String> = tiles(
        orNullKeepingCancellation { reference.config(ASTHA, nowIso) }, orNullKeepingCancellation { reference.config(LOYALTY, nowIso) },
        orNullKeepingCancellation { reference.config(SUPERSTAR, nowIso) },
    )
}
