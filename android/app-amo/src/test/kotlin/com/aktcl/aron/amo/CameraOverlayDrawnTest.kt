package com.aktcl.aron.amo

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * D-AMO-CAMERA-01: a STRUCTURAL guard (it reads the three `MainActivity.kt`). Every app that hands out a camera must draw `CameraCaptureOverlay`: without it
 * `CameraCaptureHost.takePicture` waits for a screen that never comes, and every photo step stays on "Please wait". The AMO app had never drawn it, and the
 * host tests could not tell because they use a fake camera. The overlay comes after the app's screens, so it covers them.
 */
class CameraOverlayDrawnTest {
    private val android = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "app-amo/src/main").isDirectory }

    /** The AMO app joins with branch lane/amo-camera: its camera waits for a decision on the app size limit. */
    @Test fun theSrAndTsoAppsDrawTheCameraOverTheirScreens() {
        for ((app, screens) in listOf("sr" to "SrApp(", "tso" to "TsoApp(")) {
            val code = File(android, "app-$app/src/main/kotlin/com/aktcl/aron/$app/MainActivity.kt").readLines()
                .filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") }.joinToString("\n")
            val overlay = code.indexOf("CameraCaptureOverlay(")
            assertTrue("$app never draws the camera", overlay >= 0)
            assertTrue("$app draws the camera under its screens", overlay > code.indexOf(screens).also { assertTrue("$app: $screens not found", it >= 0) })
        }
    }
}
