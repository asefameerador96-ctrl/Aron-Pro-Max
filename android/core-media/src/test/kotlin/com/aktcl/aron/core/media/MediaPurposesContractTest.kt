package com.aktcl.aron.core.media

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone must accept every media purpose the contract names: a purpose missing here makes [PhotoCapturer.attach] refuse the photo
 * (the call photo's Continue button did nothing while `outlet_call` was absent).
 */
class MediaPurposesContractTest {
    @Test fun theCallPhotoPurposeIsAccepted() = assertTrue("outlet_call" in PhotoCapturer.MEDIA_PURPOSES)

    @Test fun thePhoneAcceptsExactlyTheContractPurposes() {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        var slice: File? = null
        while (dir != null && slice == null) {
            File(dir, "contract/slices/schemas/MediaPurpose.yaml").takeIf { it.isFile }?.let { slice = it }
            dir = dir.parentFile
        }
        val file = requireNotNull(slice) { "contract/slices/schemas/MediaPurpose.yaml not found above ${System.getProperty("user.dir")}" }
        val contract = file.readLines().map { it.trim() }.filter { it.startsWith("- ") }.map { it.removePrefix("- ").trim() }.toSet()
        assertEquals(contract, PhotoCapturer.MEDIA_PURPOSES)
    }
}
