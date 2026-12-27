package com.aktcl.aron.backend.masterdata

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.time.LocalDate
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The workbook of the target grid, without a database. `target-grid.xlsx` is what [TargetGridXlsx] writes for `target-grid.json`; the portal's reader is tested
 * against the same file (web/tests/target-grid.test.ts), so the two layouts cannot drift. The test leaves the workbook it wrote in
 * `backend/masterdata/build/target-grid.xlsx`; after a wanted change of the layout copy that file over the fixture.
 */
class TargetGridXlsxTest {
    private val dir = File("src/test/resources").takeIf { it.isDirectory } ?: File("backend/masterdata/src/test/resources")

    private fun parts(bytes: ByteArray): Map<String, String> {
        val f = File.createTempFile("target-grid", ".xlsx")
        try {
            f.writeBytes(bytes)
            return ZipFile(f).use { z ->
                z.entries().asSequence().filter { it.name.startsWith("xl/") }.associate { e -> e.name to String(z.getInputStream(e).use { it.readBytes() }, Charsets.UTF_8) }
            }
        } finally {
            f.delete()
        }
    }

    /** The library keeps merged ranges in a hash set, so their order in the file changes from run to run; every range is still compared. */
    private fun ordered(xml: String): String = Regex("<mergeCells>(.*?)</mergeCells>").replace(xml) { m ->
        "<mergeCells>" + Regex("<mergeCell [^>]*/>").findAll(m.groupValues[1]).map { it.value }.sorted().joinToString("") + "</mergeCells>"
    }

    private fun write(): ByteArray {
        val grid = TargetGrid.Snapshot(1, "a".repeat(64), Json.parseToJsonElement(File(dir, "target-grid.json").readText()).jsonObject)
        return TargetGridXlsx.write(TerritoryTargets.Territory(334, "T-334", "Banani", "Dhaka North", "Dhaka Wing", setOf(7, 8)), LocalDate.of(2026, 12, 1), grid, mapOf((1L to 11L) to 700L, (3L to 13L) to 9L))
    }

    @Test
    fun theWorkbookIsTheOneThePortalReads() {
        val file = File(dir, "target-grid.xlsx")
        val now = write()
        File("build").takeIf { it.isDirectory }?.let { File(it, "target-grid.xlsx").writeBytes(now) }
        val (want, got) = parts(file.readBytes()) to parts(now)
        assertEquals(want.keys, got.keys)
        for ((name, xml) in want) assertEquals(ordered(xml), ordered(got.getValue(name)), name)
    }

    @Test
    fun zoneAndTerritoryRowsAddUpAndAZeroTotalNeverDivides() {
        val sheet = parts(write()).getValue("xl/worksheets/sheet1.xml")
        // R-1 and R-2 are rows 12 and 13, Zone A row 14, R-3 row 15, Zone B row 16, the territory row 17.
        assertTrue(sheet.contains("SUM(K12:K13)"), "Zone A"); assertTrue(sheet.contains("SUM(K14,K16)"), "the territory adds the zones, not the routes twice")
        assertTrue(sheet.contains("IF(N(\$N\$17)=0,0,N12/\$N\$17)"), "contribution of the first route against the territory average")
        assertEquals("AA", TargetGridXlsx.letter(26)); assertEquals("ZZ", TargetGridXlsx.letter(701)); assertEquals("AAA", TargetGridXlsx.letter(702))
    }
}
