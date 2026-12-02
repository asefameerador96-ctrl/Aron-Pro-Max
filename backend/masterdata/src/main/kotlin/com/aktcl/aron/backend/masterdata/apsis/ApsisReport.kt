package com.aktcl.aron.backend.masterdata.apsis

import java.time.LocalDate

/** The unit of the vendor's `volume` column. The structure does not say; the owner decides (runbook) and the loader refuses to guess. */
enum class VolumeUnit { BASE, PACK }

enum class Phase { STAGE, CROSSWALK, HISTORY, ROLLUP, RECONCILE }

class ApsisOptions(
    val dumpDir: java.nio.file.Path,
    val dryRun: Boolean = false,
    /** Required by the HISTORY phase: BASE = `volume` is already in sticks, pieces and dozens; PACK = `volume` counts packs and is multiplied by our `base_per_pack`. */
    val volumeUnit: VolumeUnit? = null,
    /** Vendor dates outside this window are quarantined as `date_out_of_window` (a zero or impossible date is `bad_date`). */
    val minDate: LocalDate = LocalDate.of(2019, 1, 1),
    /** Null = the default, Dhaka tomorrow on the day of the first history run. The default is pinned in the history checkpoint and reused on a resume, so the window does not drift with the calendar. */
    maxDate: LocalDate? = null,
    /** Rows of another business unit are quarantined as `other_sbu`; required when the staged sales carry more than one `sbu_id`. */
    val sbuId: Long? = null,
    /** The zone the vendor's `sales_datetime` (a DATETIME without zone) was written in. An assumption until proved on real rows (runbook). */
    val datetimeZone: String = "Asia/Dhaka",
    val overridesFile: java.nio.file.Path? = null,
    val phases: Set<Phase> = Phase.entries.toSet(),
    val batchStatements: Int = 25,
    val batchRows: Int = 200_000,
    /** Empties apsis_hist and the history checkpoint (not the staging, not the crosswalk) so a changed unit, window, zone or business unit can be loaded again. */
    val resetHistory: Boolean = false,
    val reportFile: java.nio.file.Path? = null,
) {
    /** True when `--max-date` was given: then it is part of the signature. */
    val maxDateExplicit: Boolean = maxDate != null

    /** The window's upper end. When it is the default, the history phase replaces it with the value pinned by the first run (see [pinMaxDate]). */
    var maxDate: LocalDate = maxDate ?: LocalDate.now(java.time.ZoneId.of("Asia/Dhaka")).plusDays(1)
        private set

    /** Resume of a history that was started with the default window: use the date that run used. */
    fun pinMaxDate(d: LocalDate) { if (!maxDateExplicit) maxDate = d }

    init {
        require(batchStatements >= 1 && batchRows >= 1) { "batch sizes must be at least 1" }
        require(minDate <= this.maxDate) { "the date window is empty" }
        java.time.ZoneId.of(datetimeZone)
    }

    /** What changes the meaning of a loaded row: a different signature on a re-run needs --reset-history. */
    fun signature(): String = "unit=${volumeUnit}|min=$minDate|max=${if (maxDateExplicit) maxDate.toString() else "auto"}|sbu=$sbuId|tz=$datetimeZone"
}

/** Counts only. Never a name, a code, a coordinate, a price or an amount of money. */
class ApsisReport(val dryRun: Boolean, val env: String, val dbHost: String) {
    class TableLine(val name: String, val loaded: Boolean, val note: String, var parsedRows: Long = 0, var stagedRows: Long = 0, var statementsRead: Int = 0, var resumedFrom: Int = 0)
    class CrosswalkLine(val vendorTable: String, val vendorRows: Long, val matched: Long, val unmatched: Long, val byBasis: Map<String, Long>, val manyToOne: Long)

    val tables = ArrayList<TableLine>()
    val crosswalk = ArrayList<CrosswalkLine>()
    var overridesLoaded: Int? = null
    var stagedSales = 0L
    var loadedSales = 0L
    val quarantinedByReason = LinkedHashMap<String, Long>()
    var unresolvedOutlet = 0L
    var unresolvedRoute = 0L
    var unresolvedUser = 0L
    var priceMismatch = 0L
    var soldDateDiffers = 0L
    var negativeVolume = 0L
    var distinctSbu = 0L
    var rollupRows = 0L
    var reconDays = 0L
    var reconDaysOk = 0L
    var reconSummaryDiffers = 0L
    var reconTablesOk = 0
    var reconTables = 0
    val notes = ArrayList<String>()
    val quarantinedTotal: Long get() = quarantinedByReason.values.sum()

    val reconciled: Boolean get() = reconDays > 0 && reconDaysOk == reconDays && reconTablesOk == reconTables

    fun render(): String = buildString {
        appendLine("environment: $env  database host: $dbHost  mode: ${if (dryRun) "DRY RUN (nothing written)" else "load"}")
        appendLine("tables of the dump (26): ${tables.count { it.loaded }} loaded, ${tables.count { !it.loaded }} skipped")
        tables.filter { it.loaded }.forEach {
            appendLine("  loaded ${it.name}: parsed ${it.parsedRows} rows, staged ${it.stagedRows}${if (it.resumedFrom > 0) " (resumed after statement ${it.resumedFrom})" else ""}")
        }
        tables.filter { !it.loaded }.forEach { appendLine("  skipped ${it.name}") }
        overridesLoaded?.let { appendLine("operator overrides read: $it") }
        crosswalk.forEach {
            appendLine("crosswalk ${it.vendorTable}: vendor rows ${it.vendorRows}, matched ${it.matched}, unmatched ${it.unmatched}, several vendor rows on one of ours ${it.manyToOne}; by rule " +
                it.byBasis.entries.joinToString(", ") { e -> "${e.key} ${e.value}" })
        }
        if (stagedSales > 0 || loadedSales > 0 || quarantinedTotal > 0) {
            appendLine("sales history: staged $stagedSales, loaded $loadedSales, quarantined $quarantinedTotal")
            quarantinedByReason.forEach { (r, n) -> appendLine("  quarantined $r: $n") }
            appendLine("  loaded with an unresolved outlet $unresolvedOutlet, route $unresolvedRoute, field force $unresolvedUser")
            appendLine("  price mismatches (more than 1 milli-taka): $priceMismatch; sale time on another local date than the vendor date: $soldDateDiffers; negative volumes: $negativeVolume")
            appendLine("  business units in the staged sales: $distinctSbu")
        }
        if (rollupRows > 0) appendLine("daily aggregate rows (day x zone x route x SKU): $rollupRows")
        if (reconDays > 0) {
            appendLine("reconciliation: $reconDays dates, $reconDaysOk equal (rows, volume and money, staging against loaded plus quarantined), ${reconDays - reconDaysOk} differ")
            appendLine("  dates whose section-summary total differs from the staged sales: $reconSummaryDiffers (the vendor's own figure; informational)")
            appendLine("  tables: $reconTablesOk of $reconTables parsed counts equal the staged counts")
        }
        notes.forEach { appendLine("note: $it") }
        appendLine("opening dues and loyalty points: nothing is read or loaded (D-OWNER-DUES-POINTS-01)")
    }
}
