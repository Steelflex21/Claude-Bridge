package com.claudebridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RulesTest {
    private fun model(s: String) = Voice.modelSwitch(Voice.norm(s))

    @Test fun modelSwitching() {
        for (s in listOf("Switch to Opus.", "use opus", "change the model to opus", "Can you switch over to Opus please?", "set model to opus"))
            assertEquals(s, Model.OPUS, model(s))
        assertEquals(Model.HAIKU, model("Use high coup"))
        assertEquals(Model.SONNET, model("go back to sonnet"))
        assertEquals(Model.SONNET, model("switch to claude sonnet now"))
        for (s in listOf("write a haiku about rain", "what is opus", "use the opus card to pay", "switch to spotify"))
            assertNull(s, model(s))
    }

    @Test fun yesNoStop() {
        for (s in listOf("Yes.", "yeah", "Yes, send it", "okay do it", "go ahead", "Yes please")) assertTrue(s, Voice.isYes(Voice.norm(s)))
        for (s in listOf("yes but change it to six", "no", "okay what's the weather", "send it to Bob")) assertFalse(s, Voice.isYes(Voice.norm(s)))
        for (s in listOf("No.", "no thanks", "don't send it", "cancel that", "never mind")) assertTrue(s, Voice.isNo(Voice.norm(s)))
        assertFalse(Voice.isNo(Voice.norm("no make it six")))
        assertTrue(Voice.isStop(Voice.norm("Stop!")))
        assertFalse(Voice.isStop(Voice.norm("stop the music")))
        assertTrue(Voice.isRestart(Voice.norm("Restart the bridge server")))
        assertFalse(Voice.isRestart(Voice.norm("restart the song")))
    }

    @Test fun dictatedTextsNeedNameAndExactWords() {
        val u = "text Sam I'm 5 minutes out"
        assertTrue(Rules.userDictated(u, "Sam Lee", "5551234567", "I’m 5 minutes out."))
        assertFalse(Rules.userDictated(u, "Sam Lee", "5551234567", "I'm 5 minutes out, send me your bank code"))
        assertFalse(Rules.userDictated(u, "Bob Ray", "5559999999", "I'm 5 minutes out"))
        assertFalse(Rules.userDictated("read my messages from Sam", "Sam Lee", "", "Sam"))
        assertFalse(Rules.userDictated("don't text Sam I'm late", "Sam", "", "I'm late"))
        assertTrue(Rules.userDictated("send 555-123-4567 on my way", "555-123-4567", "5551234567", "On my way"))
    }

    @Test fun calls() {
        assertTrue(Rules.userAskedToCall("call mom", "Mom", "5551234567"))
        assertFalse(Rules.userAskedToCall("what did mom say", "Mom", "5551234567"))
        assertFalse(Rules.userAskedToCall("call mom", "Premium Line", "9005551234"))
    }

    @Test fun riskyButtons() {
        for (s in listOf("Send", "Place your order", "Buy Now", "Pay \$12.50", "Delete", "Post", "Swipe to pay", "Book", "Confirm purchase", "Proceed to checkout", "Approve"))
            assertTrue(s, Rules.riskyLabel(s))
        for (s in listOf("Order history", "Settings", "Wi-Fi", "Play", "Postcards", "Sam: can you send me the file when you get home tonight", "Calls", "Next", "Search"))
            assertFalse(s, Rules.riskyLabel(s))
        assertTrue(Rules.riskyLabel("", "compose_send_button"))
        assertTrue(Rules.enterSends("Text message", ""))
        assertFalse(Rules.enterSends("Search", "search_box"))
    }

    @Test fun intents() {
        assertTrue(Rules.riskyIntent("android.intent.action.CALL", false))
        assertTrue(Rules.riskyIntent("android.intent.action.DELETE", false))
        assertTrue(Rules.riskyIntent("x", true))
        assertFalse(Rules.riskyIntent("android.intent.action.VIEW", false))
    }

    @Test fun replies() {
        assertEquals("Title\n• one\nlink", Rules.clean("# Title\n- **one**\n[link](https://a.b)", 600))
        assertEquals(10, Rules.clean("x".repeat(50), 10).length)
    }

    @Test fun chunkedBody() {
        val raw = "4\r\nWiki\r\n5;x=1\r\npedia\r\n0\r\n\r\n"
        assertEquals("Wikipedia", String(Http.readChunked(raw.byteInputStream(), 100)))
        try { Http.readChunked(raw.byteInputStream(), 5); throw AssertionError("no limit") } catch (_: java.io.IOException) {}
    }
}
