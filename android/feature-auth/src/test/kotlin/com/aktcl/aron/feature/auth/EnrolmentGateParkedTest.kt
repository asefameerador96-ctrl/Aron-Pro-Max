package com.aktcl.aron.feature.auth

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.session.EnrolmentOutcome
import com.aktcl.aron.core.ui.AronTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Enrolment and device management PARKED (owner instruction 2026-12-05, docs/parked-enrolment-device-management.md): the logged-out
 * entry of the three field apps ([EnrolmentGate]) in both states of the server switch. Parked (`device_management` false, or not
 * known yet) a phone that was never enrolled opens on the login; switched on it opens on the enrolment screen as before. The
 * enrolment screen itself stays: the login keeps its way to it for the day the server answers "this phone is not enrolled".
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], qualifiers = "w360dp-h800dp")
class EnrolmentGateParkedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val submitted = mutableListOf<String?>()
    private var enrolOffered: Boolean? = null

    private fun gate(status: EnrolStatus) {
        compose.setContent {
            AronTheme(AppLanguage.EN) {
                EnrolmentGate(
                    status = { status },
                    submit = { token -> submitted += token; EnrolmentOutcome.Enrolled },
                    appTitle = "Aron",
                    onLanguageSelect = {},
                ) { onEnrol ->
                    enrolOffered = onEnrol != null
                    Text("login-form", Modifier.testTag("login_form"))
                    if (onEnrol != null) androidx.compose.material3.TextButton(onEnrol, Modifier.testTag("server_asked_to_enrol")) { Text("enrol") }
                }
            }
        }
        // the status is read on the IO dispatcher
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("login_form").fetchSemanticsNodes().isNotEmpty() || compose.onAllNodesWithTag(EnrolTags.INPUT).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun theRuleOpensOnEnrolmentOnlyForAPhoneNotEnrolledOnAServerThatRunsDeviceManagement() {
        assertFalse(opensOnEnrolment(EnrolStatus(enrolled = false, pending = false, refusedCode = null)))               // the default is parked
        assertFalse(opensOnEnrolment(EnrolStatus(enrolled = false, pending = false, refusedCode = null, deviceManagement = false)))
        assertFalse(opensOnEnrolment(EnrolStatus(enrolled = false, pending = true, refusedCode = "ERR_ENROLMENT_TOKEN_EXPIRED", deviceManagement = false))) // a token typed before parking does not bring the screen back
        assertTrue(opensOnEnrolment(EnrolStatus(enrolled = false, pending = false, refusedCode = null, deviceManagement = true)))
        assertFalse(opensOnEnrolment(EnrolStatus(enrolled = true, pending = false, refusedCode = null, deviceManagement = true)))
        assertFalse(opensOnEnrolment(EnrolStatus(enrolled = true, pending = false, refusedCode = null, deviceManagement = false)))
    }

    @Test fun parkedANewInstallOpensOnTheLoginWithNoEnrolmentScreen() {
        gate(EnrolStatus(enrolled = false, pending = false, refusedCode = null, deviceManagement = false))
        compose.onNodeWithTag("login_form").assertExists()
        compose.onNodeWithTag(EnrolTags.INPUT).assertDoesNotExist()
        compose.onNodeWithTag(EnrolTags.SUBMIT).assertDoesNotExist()
        compose.onNodeWithTag(EnrolTags.SKIP).assertDoesNotExist()
        assertTrue("nothing was sent to the server", submitted.isEmpty())
    }

    @Test fun parkedTheEnrolmentScreenIsStillThereForAServerThatAsksForIt() {
        gate(EnrolStatus(enrolled = false, pending = false, refusedCode = null, deviceManagement = false))
        assertEquals(true, enrolOffered) // the login shows this only with the server's "not enrolled" refusal (LoginScreen)
        compose.onNodeWithTag("server_asked_to_enrol").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(EnrolTags.INPUT).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(EnrolTags.SKIP).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("login_form").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun switchedOnANewInstallOpensOnTheEnrolmentScreenAsBefore() {
        gate(EnrolStatus(enrolled = false, pending = false, refusedCode = null, deviceManagement = true))
        compose.onNodeWithTag(EnrolTags.INPUT).assertExists()
        compose.onNodeWithTag("login_form").assertDoesNotExist()
        compose.onNodeWithTag(EnrolTags.SKIP).performScrollTo().performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("login_form").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(true, enrolOffered)
    }

    @Test fun anEnrolledPhoneOpensOnTheLoginInBothStatesAndIsOfferedNoEnrolment() {
        gate(EnrolStatus(enrolled = true, pending = false, refusedCode = null, deviceManagement = true))
        compose.onNodeWithTag("login_form").assertExists()
        compose.onNodeWithTag(EnrolTags.INPUT).assertDoesNotExist()
        assertEquals(false, enrolOffered)
    }
}
