package com.aktcl.aron.feature.dayclose

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aktcl.aron.core.common.AppLanguage
import com.aktcl.aron.core.ui.AronTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [36])
class SalesSubmitScreenTest {
    @get:Rule val compose = createComposeRule()
    private val clean = OutboxStates(0, 0, 40, 0, 0)

    @Test fun enabledAfterSyncWarnsOnDuesAndSubmitsOnce() {
        var submitted = 0
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(2, 125_000), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, { submitted++ }) } }
        compose.onNodeWithText("Online").assertExists()
        compose.onNodeWithText("2 retailers still owe 125.00 ৳. You can still submit.").assertExists()
        // the tap opens the hold step (screens-sr s11); only the press-and-hold commits
        compose.onNodeWithText("Submit sales").assertIsEnabled().performScrollTo().performClick()
        compose.waitForIdle()
        // SS4: with dues the manual asks first in a Yes / No dialog; No leaves the day open, Yes opens the hold step
        compose.onNodeWithText("2 retailers still owe you. Do you want to submit your sales?").assertExists()
        compose.onNodeWithText("No").performClick(); compose.waitForIdle()
        compose.onNodeWithTag(SalesSubmitTags.HOLD).assertDoesNotExist()
        compose.onNodeWithText("Submit sales").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("Yes").performClick(); compose.waitForIdle()
        assertEquals(0, submitted)
        compose.onNodeWithTag(SalesSubmitTags.HOLD).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertEquals(1, submitted)
        compose.onNodeWithTag(SalesSubmitTags.HOLD).assertDoesNotExist()
    }

    // row 66 (AMO): the vendor's two modals; the due question has Yes / No and no title, the success has one OK and the table stays behind it
    @Test fun vendorDialogsAskAboutDuesThenConfirmTheSubmit() {
        var submitted = 0
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(1, 125_000), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, { submitted++ }, vendorDialogs = true) } }
        compose.onNodeWithText("Submit sales").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("You still have due with 1 retailer(s). Do you want to submit your sales?").assertExists()
        compose.onNodeWithText("Are you sure?").assertDoesNotExist()
        compose.onNodeWithText("No").performClick(); compose.waitForIdle()
        compose.onNodeWithTag(SalesSubmitTags.HOLD).assertDoesNotExist()
        assertEquals(0, submitted)
        compose.onNodeWithText("Submit sales").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("Yes").performClick(); compose.waitForIdle()
        compose.onNodeWithTag(SalesSubmitTags.HOLD).assertExists()
    }

    // lead gate finding 4: the AMO also sets vendorDialogs; it keeps its inline dues box, which is where it shows the AMOUNT owed
    @Test fun theAmoKeepsItsInlineDuesBoxWithTheAmountEvenWithVendorDialogs() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(1, 125_000), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, vendorDialogs = true) } }
        compose.onNodeWithText("1 retailers still owe 125.00", substring = true).assertExists()
    }

    // Apsis 40 (owner 2026-12-07): the SR dialog names the count of retailers only; the amount owed is no longer in the question
    @Test fun theSrDuesDialogStatesTheCountOfRetailers() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(1, 125_000), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, vendorDialogs = true, srDuesInDialog = true) } }
        compose.onNodeWithText("1 retailers still owe", substring = true).assertDoesNotExist() // no inline box in the SR
        compose.onNodeWithText("Submit sales").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("You still have due with 1 retailer(s). Do you want to submit your sales?").assertExists()
    }

    // D-SRSUBMIT-SEEN-01: the refusal dialog names the days it is about, and OK marks what it stood for as seen (never a record the phone gave up on)
    @Test fun theSrRefusalDialogNamesTheDaysAndOkMarksThemSeen() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        val rows = listOf(
            RejectedRow("a", "memo", "2026-12-08", "day_final_submitted", RejectedOutcome.DROPPED),
            RejectedRow("b", "visit_close", "2026-12-31", "day_final_submitted", RejectedOutcome.DROPPED),
            RejectedRow("c", "memo", "2026-12-31", "retry_exhausted", RejectedOutcome.PHONE_GAVE_UP),
        )
        var seen = emptyList<String>()
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, vendorDialogs = true, srDuesInDialog = true, rejected = rows, onMarkAllSeen = { seen = it }) } }
        compose.onNodeWithText("2026-12-31, 2026-12-08", substring = true).assertExists()
        compose.onNodeWithText("OK").performClick(); compose.waitForIdle()
        assertEquals(listOf("a", "b"), seen)
        compose.onNodeWithText("2026-12-31, 2026-12-08", substring = true).assertDoesNotExist()
    }

    // SR parity D68 (manual 40): Submit is grey until Sync data completed in this visit, even when every count already matches
    @Test fun theSrSubmitStaysGreyUntilSyncDataRanInThisVisit() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        var synced by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, vendorDialogs = true, srDuesInDialog = true, requireSyncFirst = true, syncedThisVisit = synced) } }
        compose.onNodeWithText("Submit sales").performScrollTo().assertIsNotEnabled()
        synced = true; compose.waitForIdle()
        compose.onNodeWithText("Submit sales").performScrollTo().assertIsEnabled()
    }

    // manual 40: the SR's screen is ONE table (Item, Device, Server) and no "Records: ..." line, also before the server's figures have arrived
    @Test fun theSrSeesOneThreeColumnTableAndNoSendStateLineBeforeTheServerAnswers() {
        val counts = listOf(CountRow("memo", 6, null))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        val device = BusinessTotals(1, emptyList(), emptyList(), emptyList(), 0)
        compose.setContent {
            AronTheme(AppLanguage.EN) {
                SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, vendorDialogs = true, srDuesInDialog = true, business = device, serverBusiness = null, outbox = OutboxStates(0, 0, 16, 0, 0))
            }
        }
        compose.onNodeWithText("Server").assertExists()
        compose.onAllNodesWithText("Item").assertCountEquals(1)
        compose.onNodeWithText("Records: 16 sent, 0 waiting, 0 not accepted.").assertDoesNotExist()
    }

    // owner 2026-12-06 (vendor manual 40): for the SR, Yes on the dues question submits at once, no press-and-hold step
    @Test fun theSrYesSubmitsAtOnceWithoutThePressAndHoldStep() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(1, 125_000), false)
        var submitted = 0
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, { submitted++ }, vendorDialogs = true, srDuesInDialog = true) } }
        compose.onNodeWithText("Submit sales").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithText("Yes").performClick(); compose.waitForIdle()
        assertEquals(1, submitted)
        compose.onNodeWithText("Press and hold").assertDoesNotExist()
    }

    @Test fun vendorSuccessIsADialogOverTheTableWithOneOkAndOnlyForASubmitMadeHere() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), true)
        var progress by androidx.compose.runtime.mutableStateOf(SubmitProgress.Idle)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, progress, { it }, {}, {}, vendorDialogs = true) } }
        compose.onNodeWithText("Sales submitted successfully").assertDoesNotExist()
        progress = SubmitProgress.Settled; compose.waitForIdle()
        compose.onNodeWithText("Sales submitted successfully").assertExists()
        compose.onNodeWithText("6 records are on the server.").assertDoesNotExist()
        compose.onNodeWithText("OK").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Sales submitted successfully").assertDoesNotExist()
    }

    // SRM-B-29: with the SR's checkoutHint the table stays behind the modal and the check-out reminder stays under it after OK
    @Test fun settledSrKeepsTheTableAndTheCheckoutHintAfterOk() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), true)
        var progress by androidx.compose.runtime.mutableStateOf(SubmitProgress.Idle)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, progress, { it }, {}, {}, vendorDialogs = true, checkoutHint = true) } }
        compose.onNodeWithText("Check out", substring = true).assertDoesNotExist()
        progress = SubmitProgress.Settled; compose.waitForIdle()
        compose.onNodeWithText("OK").performClick(); compose.waitForIdle()
        compose.onNodeWithText("Check out", substring = true).assertExists()
    }

    // SRM-B-25 (shot 40): business figures replace the record counts; the server column is blank until the digest carries them, then compared per category
    @Test fun businessTableShowsFiguresDeviceVsServerAndBlankUntilTheDigestHasThem() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        val device = BusinessTotals(39, listOf(CategoryQty("cigarette", 300, 30, "packet")), listOf(CategoryQty("cigarette", 1000, 100, "packet")), emptyList(), 1_234_500)
        var server by androidx.compose.runtime.mutableStateOf<BusinessTotals?>(null)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, business = device, serverBusiness = server, categoryLabel = { it.replaceFirstChar { c -> c.uppercase() } }) } }
        compose.onNodeWithText("39", substring = true).assertExists()
        compose.onNodeWithText("Cigarette 30 packets", substring = true).assertExists()
        compose.onNodeWithText("1,234.50", substring = true).assertExists()
        // D-AGATE-04: before the server has figures the comparison column is HIDDEN (it said "Waiting" even for accepted records)
        compose.onAllNodesWithText("Waiting", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("memo").assertCountEquals(2) // the business table's sale row (no longer joined with "Waiting") and the record-count check, which stays until the server has figures
        server = BusinessTotals(39, listOf(CategoryQty("cigarette", 200, 20, "packet")), listOf(CategoryQty("cigarette", 1000, 100, "packet")), emptyList(), 1_234_500)
        compose.waitForIdle()
        compose.onAllNodesWithText("Waiting", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("memo").assertCountEquals(0)
        compose.onAllNodesWithText("Not matching", substring = true).assertCountEquals(1) // only the sale row: 200 < 300
    }

    // L4: reopening the screen on an already settled day shows no success modal again
    @Test fun aSettledDayReopenedShowsNoSuccessModal() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), true)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Settled, { it }, {}, {}, vendorDialogs = true) } }
        compose.onNodeWithText("Sales submitted successfully").assertDoesNotExist()
    }

    // owner walk of build 1860: the table showed the raw key "device_status"; no wire name reaches the screen, whatever the host labels
    @Test fun noRawRecordKeyReachesTheTable() {
        val keys = listOf("device_status", "media_meta", "geo_breadcrumb", "app_error", "activity_log", "content_view", "config_ack", "consent_accept", "print_event")
        val counts = keys.map { CountRow(it, 2, 2) }
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}, legacyFiveRows = false) } }
        keys.forEach { k -> compose.onAllNodesWithText(k, substring = true).assertCountEquals(0) }
        compose.onAllNodesWithText("Device status").assertCountEquals(2) // the status row and the record row
    }

    @Test fun blankServerColumnBlocksAndNamesTheMismatch() {
        val counts = listOf(CountRow("memo", 6, null))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, {}, {}) } }
        compose.onNodeWithText("Submit sales").assertIsNotEnabled()
        compose.onNodeWithText("memo: device 6, server —.").assertExists()
    }

    @Test fun settledShowsTheSuccessStateInsteadOfTheTable() {
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), true)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Settled, { it }, {}, {}) } }
        compose.onNodeWithText("Your sales for today are submitted.").assertExists()
        compose.onNodeWithText("6 records are on the server.").assertExists()
        compose.onNodeWithText("Matched").assertDoesNotExist() // the table gives way to the success state
        compose.onNodeWithText("Submit sales").assertIsNotEnabled()
    }

    @Test fun mismatchBannerOffersSyncAgain() {
        var synced = 0
        val counts = listOf(CountRow("memo", 6, 5))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { it }, { synced++ }, {}) } }
        compose.onNodeWithText("Sync again").performScrollTo().performClick()
        assertEquals(1, synced)
    }

    @Test fun offlineTheEnabledPrimarySaysTheSubmitGoesWhenConnected() {
        // screens-sr s11: the submit is queued as the last event of the day, so the label says it will wait for the network
        val counts = listOf(CountRow("memo", 6, 6))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(false, counts, gate, SubmitProgress.Idle, { it }, {}, {}) } }
        compose.onNodeWithText("Submit sales (sends when connected)").assertIsEnabled()
    }

    @Test fun countsStackUnderTheItemAtLargeFontScale() {
        // screens-sr s0: numbers never wrap or clip; from fontScale.vertical the table reflows to caption-over-value cells
        val counts = listOf(CountRow("memo", 1234, 1234))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { "Memos of the day" }, {}, {}) } }
        }
        val item = compose.onNodeWithText("Memos of the day").getBoundsInRoot()
        val device = compose.onNodeWithText("Device").getBoundsInRoot()
        compose.onNodeWithText("Device").assertIsDisplayed()
        assertTrue("the counts sit under the item, not clipped in a fixed column", device.top >= item.bottom)
    }

    @Test fun syncNeedsConnectionAndSuccessShowsOnlyWhenSettled() {
        val gate = SalesSubmitRules.gate(clean, emptyList(), DuesAtSubmit(0, 0), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(false, emptyList(), gate, SubmitProgress.Queued, { it }, {}, {}) } }
        compose.onNodeWithText("Sync data").assertIsNotEnabled()
        compose.onNodeWithText("Submit is saved and will be sent when you are online.").assertExists()
        compose.onNodeWithText("Your sales for today are submitted.").assertDoesNotExist()
        compose.onNodeWithText("Submit sales").assertIsNotEnabled()
    }

    @Test fun groupedRowsShowTheManualsNineAndTheSubmitStillGoesOutOnce() {
        var submitted = 0
        val counts = listOf(CountRow("memo", 6, 6), CountRow("distribution_check", 3, 3), CountRow("distribution_check_line", 9, 9))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        val groups = listOf(listOf("memo"), listOf("distribution_check", "distribution_check_line"))
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { "<" + it + ">" }, {}, { submitted++ }, rowGroups = groups) } }
        compose.onNodeWithText("<memo>").assertExists()
        compose.onNodeWithText("<distribution_check>").assertExists()
        compose.onNodeWithText("<distribution_check_line>").assertDoesNotExist() // folded into its group row
        compose.onAllNodesWithText("12").assertCountEquals(2) // 3 + 9 in the device column and in the server column
        compose.onNodeWithText("Submit sales").assertIsEnabled().performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SalesSubmitTags.HOLD).performSemanticsAction(SemanticsActions.OnLongClick)
        compose.waitForIdle()
        assertEquals(1, submitted)
    }

    @Test fun withoutGroupsTheTableIsOneRowPerTypeAsBefore() {
        val counts = listOf(CountRow("distribution_check", 3, 3), CountRow("distribution_check_line", 9, 9))
        val gate = SalesSubmitRules.gate(clean, counts, DuesAtSubmit(0, 0), false)
        compose.setContent { AronTheme(AppLanguage.EN) { SalesSubmitScreen(true, counts, gate, SubmitProgress.Idle, { "<" + it + ">" }, {}, {}) } }
        compose.onNodeWithText("<distribution_check>").assertExists()
        compose.onNodeWithText("<distribution_check_line>").assertExists()
    }

    /** The stronger proof: the SAME view model drives the composed screen without and then with the nine groups; what reaches the writer is identical. */
    @Test fun theGroupedAndTheUngroupedScreenSubmitTheSamePerTypeRowsAndGate() {
        class Day : DaySource {
            override suspend fun outboxStates(businessDate: String) = OutboxStates(0, 0, 10, 0, 0)
            override suspend fun deviceCounts(businessDate: String) = mapOf("memo" to 6, "distribution_check" to 3, "distribution_check_line" to 9)
            override suspend fun dues(businessDate: String) = DuesAtSubmit(0, 0)
            override suspend fun alreadySubmitted(businessDate: String) = false
            override suspend fun submitSettled(businessDate: String) = false
        }
        val sched = object : com.aktcl.aron.core.sync.SyncScheduler { override fun requestSync(userId: Long, trigger: com.aktcl.aron.contract.SyncTrigger) {} }
        val server = mapOf("memo" to 6, "distribution_check" to 3, "distribution_check_line" to 9)
        val sent = ArrayList<Pair<SubmitGate, List<CountRow>>>()
        fun newVm() = SalesSubmitViewModel(1, { "2026-10-05" }, Day(), { server }, { _, g, c -> sent += g to c }, sched, { true })
        val ungrouped = newVm().also { it.refresh() }
        val grouped = newVm().also { it.refresh() }
        val groups = listOf(listOf("memo"), listOf("distribution_check", "distribution_check_line"))
        var useGrouped by androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            AronTheme(AppLanguage.EN) {
                val vm = if (useGrouped) grouped else ungrouped
                val st by vm.state.collectAsState()
                SalesSubmitScreen(true, st.counts, st.gate, st.progress, { it }, {}, vm::submit, rowGroups = if (useGrouped) groups else null, legacyFiveRows = false)
            }
        }
        fun holdSubmit() {
            compose.onNodeWithText("Submit sales").assertIsEnabled().performScrollTo().performClick(); compose.waitForIdle()
            compose.onNodeWithTag(SalesSubmitTags.HOLD).performSemanticsAction(SemanticsActions.OnLongClick); compose.waitForIdle()
        }
        compose.onNodeWithText("distribution_check_line").assertExists()
        holdSubmit()
        useGrouped = true; compose.waitForIdle()
        compose.onNodeWithText("distribution_check_line").assertDoesNotExist() // the grouped view really is on screen
        holdSubmit()
        assertEquals(2, sent.size)
        assertEquals(sent[0].first, sent[1].first) // the gate
        assertEquals(sent[0].second, sent[1].second) // the per-type rows, device and server, in the same order
        assertEquals(listOf("distribution_check", "distribution_check_line", "memo"), sent[1].second.map { it.recordType })
    }
}
