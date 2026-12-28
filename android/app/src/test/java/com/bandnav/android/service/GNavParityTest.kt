package com.bandnav.android.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GNavParityTest {

    @Test
    fun callNotificationParserDetectsCallsAndIgnoresMessages() {
        val callCat = CallNotificationParser.parsePosted(
            packageName = "com.example.voip",
            category = "call",
            title = "Budi",
            text = "Calling"
        )
        assertNotNull(callCat)
        assertEquals("ringing", callCat?.state)
        assertEquals("Budi", callCat?.caller)

        val waCall = CallNotificationParser.parsePosted(
            packageName = "com.whatsapp",
            category = null,
            title = "Andi",
            text = "Incoming voice call"
        )
        assertEquals("WhatsApp", waCall?.app)
        assertEquals("Andi", waCall?.caller)

        val idCall = CallNotificationParser.parsePosted(
            packageName = "org.telegram.messenger",
            category = null,
            title = "Sari",
            text = "Panggilan masuk"
        )
        assertEquals("Telegram", idCall?.app)

        val chatMsg = CallNotificationParser.parsePosted(
            packageName = "com.whatsapp",
            category = "msg",
            title = "Andi",
            text = "Hey, on my way!"
        )
        assertNull(chatMsg)

        val dialerLabel = CallNotificationParser.appLabel("com.google.android.dialer")
        assertEquals("Phone", dialerLabel)
    }

    @Test
    fun streamerVectorJsonIncludesParityTelemetry() {
        val json = MiBandNavStreamer.buildVectorJson(
            speedKmh = 42,
            distance = "120 m",
            street = "Jl. Asia Afrika",
            maneuver = "ROUNDABOUT",
            roundaboutExit = 2,
            nextManeuver = "TURN_RIGHT",
            nextDistance = "300 m",
            ttsMuted = true,
            phoneBat = 84,
            gpsOk = true
        )
        assertEquals("vec", json.getString("type"))
        assertEquals("ROUNDABOUT", json.getString("maneuver"))
        assertEquals(2, json.getInt("roundaboutExit"))
        assertEquals("TURN_RIGHT", json.getString("nextManeuver"))
        assertEquals("300 m", json.getString("nextDistance"))
        assertTrue(json.getBoolean("ttsMuted"))
        assertEquals(84, json.getInt("phoneBat"))
        assertTrue(json.getBoolean("gpsOk"))

        val minimal = MiBandNavStreamer.buildVectorJson(
            speedKmh = 0,
            distance = "50 m",
            street = "Main St",
            maneuver = "STRAIGHT",
            roundaboutExit = 0,
            phoneBat = 150,
            gpsOk = false
        )
        assertFalse(minimal.has("roundaboutExit"))
        assertFalse(minimal.has("nextManeuver"))
        assertFalse(minimal.has("nextDistance"))
        assertEquals(-1, minimal.getInt("phoneBat"))
        assertFalse(minimal.getBoolean("gpsOk"))
    }

    @Test
    fun streamerIdleAndCallAlertJsonMatchContract() {
        val idle = MiBandNavStreamer.buildIdleJson(phoneBat = 67, gpsOk = true)
        assertEquals("idle", idle.getString("type"))
        assertEquals(67, idle.getInt("phoneBat"))
        assertTrue(idle.getBoolean("gpsOk"))

        val call = MiBandNavStreamer.buildCallAlertJson("ringing", "Budi", "WhatsApp")
        assertEquals("call", call.getString("type"))
        assertEquals("ringing", call.getString("state"))
        assertEquals("Budi", call.getString("caller"))
        assertEquals("WhatsApp", call.getString("app"))
    }

    @Test
    fun extractsNewBandCommandActions() {
        assertEquals("stop_nav", MiBandSppClient.extractBandCommandAction("""{"type":"cmd","action":"stop_nav"}""".toByteArray()))
        assertEquals("toggle_tts_mute", MiBandSppClient.extractBandCommandAction("""{"type":"cmd","action":"toggle_tts_mute"}""".toByteArray()))
        assertEquals("skip_waypoint", MiBandSppClient.extractBandCommandAction("""{"type":"cmd","action":"skip_waypoint"}""".toByteArray()))
    }
}
