package com.alaseelpro.medicalquality

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CallBridgeMessageTest {
    @Test fun duplicateStartAndEndEventsAreIdempotent() {
        val state = CallLifecycleState()
        assertTrue(state.begin()); assertFalse(state.begin()); assertTrue(state.isActive)
        assertTrue(state.end()); assertFalse(state.end()); assertFalse(state.isActive)
    }
    @Test fun acceptsCallStateOnlyWithBooleanActive() {
        assertEquals(BridgeMessage.CallState(true), BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":true}""")))
        assertEquals(BridgeMessage.CallState(false), BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":false}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":"true"}""")))
    }
    @Test fun rejectsUnknownFieldsAndTypes() {
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":true,"extra":1}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"untrustedCommand"}""")))
    }
    @Test fun acceptsOnlyKnownAudioRoutes() {
        assertEquals(BridgeMessage.AudioRoute(CallAudioController.Route.SPEAKER), BridgeMessage.parse(JSONObject("""{"type":"setAudioRoute","route":"speaker"}""")))
        assertEquals(BridgeMessage.AudioRoute(CallAudioController.Route.EARPIECE), BridgeMessage.parse(JSONObject("""{"type":"setAudioRoute","route":"earpiece"}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"setAudioRoute","route":"bluetooth"}""")))
    }
    @Test fun parsesFileShareAndPrintCommandsStrictly() {
        val save="""{"type":"saveDataFile","displayName":"report.pdf","mimeType":"application/pdf","base64":"YWJj"}"""
        assertEquals(BridgeMessage.SaveDataFile("report.pdf","application/pdf","YWJj"), BridgeMessage.parse(JSONObject(save)))
        val share="""{"type":"shareFile","displayName":"report.pdf","mimeType":"application/pdf","base64":"YWJj"}"""
        assertEquals(BridgeMessage.ShareFile("report.pdf","application/pdf","YWJj"), BridgeMessage.parse(JSONObject(share)))
        assertEquals(BridgeMessage.PrintPage, BridgeMessage.parse(JSONObject("""{"type":"printPage"}""")))
        assertNull(BridgeMessage.parse(JSONObject(save.replace("report.pdf","../report.pdf"))))
        assertNull(BridgeMessage.parse(JSONObject(save.replace("report.pdf",".."))))
        assertNull(BridgeMessage.parse(JSONObject(save.replace("report.pdf","."))))
        assertNull(BridgeMessage.parse(JSONObject(save.replace("YWJj",""))))
        assertNull(BridgeMessage.parse(JSONObject(save.dropLast(1)+""","extra":true}""")))
    }
    @Test fun parsesTextSharingAndRejectsInvalidPayloads() {
        assertEquals(BridgeMessage.ShareContent("عنوان","محتوى"), BridgeMessage.parse(JSONObject("""{"type":"shareContent","title":"عنوان","text":"محتوى"}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"shareContent","title":"","text":""}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"shareContent","title":"x","text":"ok","extra":1}""")))
    }
}
