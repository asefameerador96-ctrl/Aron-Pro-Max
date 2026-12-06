package com.aktcl.aron.feature.outlet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A capture's purpose string must always resolve to a contract fix purpose: "outlet_call" (a media purpose) once reached the fix manager unmapped and crashed the call photo. */
class CapturePurposeTest {
    @Test fun theCallPhotoTakesTheVisitsFixPurpose() = assertEquals("visit_open", fixPurposeFor("outlet_call")?.wire)

    @Test fun contractPurposesMapToThemselvesAndJunkToNull() {
        assertEquals("outlet_capture", fixPurposeFor("outlet_capture")?.wire)
        assertEquals("gift_photo", fixPurposeFor("gift_photo")?.wire)
        assertNull(fixPurposeFor("not_a_purpose"))
    }

    /** Walks every `newCapture("...")` purpose written in the SR and AMO apps (and TSO) through the same mapping the fix manager uses. */
    @Test fun everyCapturePurposeUsedInTheAppsHasAFixPurpose() {
        val re = Regex("""newCapture\(\s*"([a-z_]+)"""")
        val found = mutableSetOf<String>()
        for (app in listOf("app-sr", "app-amo", "app-tso")) {
            File("../$app/src/main/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
                re.findAll(f.readText()).forEach { found += it.groupValues[1] }
            }
        }
        assertTrue("no newCapture purpose found: the scan path is wrong", found.isNotEmpty())
        assertTrue("outlet_call must be among them", "outlet_call" in found)
        found.forEach { assertNotNull("capture purpose $it has no fix purpose", fixPurposeFor(it)) }
    }
}
