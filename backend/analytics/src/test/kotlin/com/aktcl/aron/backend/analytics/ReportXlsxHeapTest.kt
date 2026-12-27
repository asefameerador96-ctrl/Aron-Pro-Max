package com.aktcl.aron.backend.analytics

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

/** A national file (739,000 outlets) is written by a worker with 0.5 GB: the text of its cells goes to disk with the rows and is never kept for the end of the workbook. */
class ReportXlsxHeapTest {
    @Test
    fun theTextOfAHugeSheetIsWrittenWithItsRowsAndNotKeptInTheHeap() {
        val rows = 120_000
        val cols = (1..12).map { ReportColumn("c$it", "Column $it", type = "string") }
        val def = ReportDefinition("by-outlet", "Heap", null, "sales", "outlet", listOf("xlsx"), cols, emptyList())
        val file = Files.createTempFile("heap", ".xlsx")
        try {
            var used = 0L
            Files.newOutputStream(file).buffered().use { out ->
                ReportOutputs.XlsxWriter(out, def, cols, "w").use { w ->
                    for (n in 1..rows) w.row(cols.associate { c -> c.key to JsonPrimitive("outlet $n of ${c.key} with its own text") as JsonElement })
                    System.gc(); val rt = Runtime.getRuntime(); used = rt.totalMemory() - rt.freeMemory()
                }
            }
            println("rows=$rows heap after the last row=${used / 1_048_576} MB, file=${Files.size(file) / 1_048_576} MB")
            java.util.zip.ZipFile(file.toFile()).use { z ->
                val shared = z.getEntry("xl/sharedStrings.xml")?.let { z.getInputStream(it).readBytes().decodeToString() }.orEmpty()
                assertTrue(!shared.contains("with its own text"), "no cell text is a shared string")
                var seen = 0
                z.getInputStream(z.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().use { r ->
                    val buf = CharArray(1 shl 16); var tail = ""
                    while (true) { val k = r.read(buf); if (k < 0) break; val s = tail + String(buf, 0, k); seen += Regex("<row ").findAll(s).count(); tail = s.takeLast(4).let { if (it == "<row") it else s.takeLast(4) } }
                }
                assertEquals(rows + 1, seen, "every row and the heading are in the sheet")
            }
        } finally { Files.deleteIfExists(file) }
    }
}
