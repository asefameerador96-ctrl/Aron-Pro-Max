package com.aktcl.aron.feature.programmes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CampaignPhotoModelTest {
    // the server's shape (BundleProgrammes.kt pending list; ids and counts are numbers)
    private val prog = """{"programmes":[],"loyalty":[],"gifts":[],"astha_targets":[],"astha_as_of":"2026-11-18T05:00:00Z","astha_truncated":false,"truncated_sections":[],"gift_assignments":[],
      "pending_gift_verifications":[{"redemption_client_uuid":"r1","outlet_id":10,"gift_id":4,"qty":3,"photos_captured":1},{"redemption_client_uuid":"bad","outlet_id":10,"gift_id":4,"qty":0,"photos_captured":0}]}"""

    @Test fun theServerListIsReadAndAnImpossibleQuantityIsDropped() {
        assertEquals(listOf(ServerPendingGift("r1", 10, 4, 3, 1)), CampaignPhotoModel.serverPending(prog))
        assertEquals(emptyList<ServerPendingGift>(), CampaignPhotoModel.serverPending(null))
    }

    // D-OWNER-FOLLOW-APSIS-01 (supersedes one photo per redeemed unit): ONE Capture Photo per redeemed gift line, unit 1, whatever its quantity
    @Test fun aGiftOfThreeNeedsOnePhotoAndAnyPhotoOfItMakesItDone() {
        val server = CampaignPhotoModel.serverPending(prog.replace("\"photos_captured\":1", "\"photos_captured\":0"))
        val open = CampaignPhotoModel.groups(server, emptyList(), emptyList()).single()
        assertEquals(listOf(1), open.openUnits); assertEquals(1, open.slots); assertEquals(3, open.qty)
        // the server already holds a photo of this gift (any unit, e.g. from an older phone): done, off the list
        assertEquals(emptyList<CampaignGroup>(), CampaignPhotoModel.groups(CampaignPhotoModel.serverPending(prog), emptyList(), emptyList()))
        // this phone took it (not sent yet), unit 1 or a unit an older build used: done
        val here = LocalGiftPhoto("campaign", 10, null, "r1", 1, "pending", giftId = 4)
        assertEquals(emptyList<CampaignGroup>(), CampaignPhotoModel.groups(server, emptyList(), listOf(here)))
        assertEquals(emptyList<CampaignGroup>(), CampaignPhotoModel.groups(server, emptyList(), listOf(here.copy(unitNo = 2))))
        // a photo the server refused leaves the slot open again
        assertEquals(listOf(1), CampaignPhotoModel.groups(server, emptyList(), listOf(here.copy(state = "rejected"))).single().openUnits)
    }

    @Test fun aRedemptionOnlyThisPhoneHoldsNeedsOnePhotoAndAPhotographedOneLeavesTheList() {
        val local = listOf(LocalCampaignGift("r9", 11, 4, 2, "pending"), LocalCampaignGift("r8", 11, 4, 1, "rejected"))
        val g = CampaignPhotoModel.groups(emptyList(), local, emptyList()).single() // the refused redemption needs nothing
        assertEquals("r9", g.redemptionUuid); assertEquals(listOf(1), g.openUnits)
        val one = listOf(LocalGiftPhoto("campaign", 11, null, "r9", 1, "pending", 4))
        assertEquals(emptyList<CampaignGroup>(), CampaignPhotoModel.groups(emptyList(), local, one))
        assertEquals(listOf(1), CampaignPhotoModel.groups(emptyList(), local, listOf(one[0].copy(state = "rejected"))).single().openUnits)
    }

    @Test fun aServerListedRedemptionIsNotAlsoTakenFromThePhone() {
        val groups = CampaignPhotoModel.groups(CampaignPhotoModel.serverPending(prog.replace("\"photos_captured\":1", "\"photos_captured\":0")), listOf(LocalCampaignGift("r1", 10, 4, 3, "acked")), emptyList())
        assertEquals(1, groups.size)
    }

    @Test fun theUnitRecordIsACampaignPhotoOfItsRedemptionAndUnit() {
        val g = CampaignGroup("r1", 10, 4, 3, emptySet())
        val fix = kotlinx.serialization.json.buildJsonObject { put("lat", kotlinx.serialization.json.JsonPrimitive(23.79)) }
        val p = CampaignPhotoModel.planUnit(g, 1, "ph", fix, "u1")
        assertEquals("gift_photo", p.type); assertEquals("u1", p.clientUuid); assertEquals(0, p.rank)
        assertNull(com.aktcl.aron.core.database.record.ProgrammePayloads.problem("gift_photo", p.payload))
        assertEquals("1", p.payload["unit_no"].toString()) // a gift of quantity 3 sends unit_no 1 (the server accepts 1..qty); assertEquals("\"r1\"", p.payload["redemption_client_uuid"].toString())
    }
}
