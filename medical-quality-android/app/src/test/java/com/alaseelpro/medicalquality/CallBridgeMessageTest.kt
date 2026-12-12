package com.alaseelpro.medicalquality

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CallBridgeMessageTest {
    @Test fun duplicateStartAndEndEventsAreIdempotent() {
        val state = CallLifecycleState()
        assertTrue(state.begin())
        assertFalse(state.begin())
        assertTrue(state.isActive)
        assertTrue(state.end())
        assertFalse(state.end())
        assertFalse(state.isActive)
    }

    @Test fun acceptsCallStartAndEndOnlyWithBooleanActive() {
        assertEquals(BridgeMessage.CallState(true), BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":true}""")))
        assertEquals(BridgeMessage.CallState(false), BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":false}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":"true"}""")))
    }

    @Test fun rejectsUnknownFieldsAndUnknownMessageTypes() {
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"onCallStateChanged","active":true,"command":"anything"}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"unknown","active":true}""")))
    }

    @Test fun acceptsOnlyKnownAudioRoutes() {
        assertEquals(BridgeMessage.AudioRoute(CallAudioController.Route.SPEAKER),
            BridgeMessage.parse(JSONObject("""{"type":"setAudioRoute","route":"speaker"}""")))
        assertEquals(BridgeMessage.AudioRoute(CallAudioController.Route.EARPIECE),
            BridgeMessage.parse(JSONObject("""{"type":"setAudioRoute","route":"earpiece"}""")))
        assertNull(BridgeMessage.parse(JSONObject("""{"type":"setAudioRoute","route":"bluetooth"}""")))
    }
}
