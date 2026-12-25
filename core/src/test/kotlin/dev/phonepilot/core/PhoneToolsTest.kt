package dev.phonepilot.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URI

class PhoneToolsTest {
    private val phone = FakePhone()
    private val prompter = FakePrompter()
    private val session = Session(maxSteps = { 10 })
    private val tools = PhoneTools(phone, Policy("dev.phonepilot.app"), prompter, session)
    private fun call(name: String, args: String = "{}") = tools.call(name, Json.parseToJsonElement(args) as JsonObject)
    private fun begin() { session.submit("test"); session.take(0) }

    @Test fun nothingRunsWithoutATask() {
        assertTrue(call("open_app", """{"app":"YouTube"}""").isError)
        assertTrue(phone.done.isEmpty())
    }

    @Test fun searchFlowNeedsNoApproval() {
        begin()
        call("open_app", """{"app":"youtube"}""")
        call("type_text", """{"ref":1,"text":"Arijit"}""")
        val r = call("press_key", """{"key":"enter"}""")
        assertTrue(r.text, "Results for Arijit" in r.text)
        assertTrue(prompter.asked.isEmpty())
    }

    @Test fun declinedSendDoesNotHappen() {
        begin()
        call("open_app", """{"app":"WhatsApp"}""")
        assertTrue(call("tap", """{"ref":2}""").isError)
        assertTrue(call("tap", """{"x":900,"y":1850}""").isError)
        assertTrue(call("press_key", """{"key":"enter"}""").isError)
        assertEquals(3, prompter.asked.size)
        assertEquals(listOf("open com.whatsapp"), phone.done)
        prompter.approve = true
        assertFalse(call("tap", """{"ref":2}""").isError)
        assertTrue("tap Send" in phone.done)
    }

    @Test fun aTapWithoutEffectIsNotReportedAsDone() {
        begin()
        call("open_app", """{"app":"youtube"}""")
        val idle = call("tap", """{"ref":2}""")
        assertFalse(idle.isError)
        assertTrue(idle.text, idle.text.startsWith("Tap \"Settings menu\": no change"))
        assertTrue(idle.text, "[2] Button" in idle.text)
        assertFalse("Done" in idle.text)
        phone.onTap = { phone.pkg = "launcher" }
        assertTrue(call("tap", """{"ref":2}""").text.startsWith("Done: Tap"))
        phone.pkg = "com.google.android.youtube"
        phone.onTap = {}
        assertTrue("no change" in call("tap", """{"x":900,"y":50}""").text)
    }

    @Test fun swipesAndDraws() {
        begin()
        phone.pkg = "com.example.game"
        assertFalse(call("swipe", """{"x1":100,"y1":900,"x2":800,"y2":900,"hold":true}""").isError)
        val r = call("draw", """{"paths":["M300 900 A200 200 0 1 1 300 901 Z","M400 800 L400 850 M600 800 L600 850"]}""")
        assertFalse(r.text, r.isError)
        assertTrue(r.text, r.text.startsWith("Done: Draw 3 lines"))
        assertEquals("draw 3", phone.done.last())
        assertTrue(prompter.asked.isEmpty())
        val before = phone.done.size
        // Outside the screen, a tap in disguise, and nonsense.
        assertTrue(call("draw", """{"paths":["M300 900 L300 2500"]}""").isError)
        assertTrue(call("draw", """{"paths":["M300 900 L301 900"]}""").isError)
        assertTrue(call("draw", """{"paths":["a cat"]}""").isError)
        assertTrue(call("swipe", """{"x1":100,"y1":900,"x2":100,"y2":901}""").isError)
        assertEquals(before, phone.done.size)
    }

    @Test fun slidingToPayAsksFirst() {
        begin()
        phone.pkg = "com.example.shop"
        assertTrue(call("swipe", """{"x1":150,"y1":1750,"x2":880,"y2":1750}""").isError)
        assertTrue(call("draw", """{"paths":["M150 1750 H880"]}""").isError)
        assertEquals(2, prompter.approvals.size)
        assertEquals(AskKind.MOVE to "Slide to pay", prompter.approvals[0].let { it.kind to it.label })
        assertTrue(phone.done.isEmpty())
        phone.pkg = "com.phonepe.app"
        assertTrue(call("swipe", """{"x1":150,"y1":1750,"x2":880,"y2":1750}""").isError)
        assertTrue(phone.done.isEmpty())
    }

    @Test fun oneYesCoversTheTapsOfAGame() {
        begin()
        phone.pkg = "com.example.game"
        assertTrue(call("tap", """{"x":500,"y":900}""").isError)
        prompter.approve = true
        repeat(3) { assertFalse(call("tap", """{"x":500,"y":900}""").isError) }
        assertEquals(listOf(AskKind.SURFACE, AskKind.SURFACE), prompter.approvals.map { it.kind })
        phone.pkg = "com.example.other"
        call("tap", """{"x":500,"y":900}""")
        assertEquals(3, prompter.asked.size)
        session.stop()
        begin() // The next task asks again.
        phone.pkg = "com.example.game"
        call("tap", """{"x":500,"y":900}""")
        assertEquals(4, prompter.asked.size)
    }

    @Test fun screenshotsSayHowToScale() {
        begin()
        phone.picture = Picture(byteArrayOf(1), 500)
        assertTrue("by 2.000 " in call("take_screenshot").text)
    }

    @Test fun readsSvgPaths() {
        fun ends(d: String) = SvgPath.parse(d).map { s -> s.points.first() to s.points.last() }
        assertEquals(listOf(Point(10f, 10f) to Point(10f, 10f)), ends("M10,10h50v50H10z"))
        assertEquals(listOf(Point(0f, 0f) to Point(30f, 0f), Point(5f, 5f) to Point(9f, 9f)), ends("M0 0Q5 10 10 0T20 0t10 0M5 5L9 9"))
        val circle = SvgPath.parse("M100 200A100 100 0 0 1 300 200A100 100 0 0 1 100 200").single()
        assertTrue(circle.points.all { Math.abs(Math.hypot(it.x - 200.0, it.y - 200.0) - 100) < 0.5 })
        assertEquals(628f, circle.length, 3f)
        assertEquals(100f, circle.points.minOf { it.y }, 1f)
    }

    @Test fun stopDuringApprovalCancelsTheAction() {
        begin()
        call("open_app", """{"app":"WhatsApp"}""")
        prompter.approve = true
        prompter.onAsk = { session.stop() }
        assertTrue(call("tap", """{"ref":2}""").isError)
        assertFalse("tap Send" in phone.done)
    }

    @Test fun appSwitchDuringApprovalCancelsTheAction() {
        begin()
        call("open_app", """{"app":"WhatsApp"}""")
        prompter.approve = true
        prompter.onAsk = { phone.pkg = "com.google.android.youtube" }
        assertTrue(call("tap", """{"ref":2}""").isError)
        assertFalse("tap Send" in phone.done)
    }

    @Test fun secretsNeverReachTheModel() {
        begin()
        val text = call("open_app", """{"app":"WhatsApp"}""").text
        assertFalse(text, "482913" in text || "hunter2" in text)
        assertTrue(call("type_text", """{"ref":4,"text":"x"}""").isError)
    }

    @Test fun blockedAppsCannotBeOpenedOrRead() {
        begin()
        assertTrue(call("open_app", """{"app":"PhonePe"}""").isError)
        assertFalse("PhonePe" in call("list_apps").text)
        phone.pkg = "com.phonepe.app"
        assertTrue(call("get_screen").isError)
        assertTrue(call("take_screenshot").isError)
        assertFalse(call("press_key", """{"key":"home"}""").isError)
    }

    @Test fun stepLimitStopsTheTask() {
        begin()
        repeat(10) { assertFalse(call("get_screen").isError) }
        assertTrue(call("get_screen").isError)
    }

    @Test fun serverRejectsMissingTokenAndBrowsers() {
        val server = PilotServer(0, { "secret" }, tools).apply { start() }
        fun status(vararg headers: Pair<String, String>): Int {
            val c = URI("http://127.0.0.1:${server.boundPort}/mcp").toURL().openConnection() as HttpURLConnection
            headers.forEach { c.setRequestProperty(it.first, it.second) }
            return c.responseCode
        }
        try {
            assertEquals(401, status())
            assertEquals(401, status("Authorization" to "Bearer wrong"))
            assertEquals(405, status("Authorization" to "Bearer secret"))
        } finally { server.close() }
    }

    @Test fun aQuestionSaysWhatIsSent() {
        session.submit("t"); session.take(0)
        phone.pkg = "com.whatsapp"
        phone.typed = "मैं लेट आऊँगा"
        fun json(vararg p: Pair<String, Any>) = kotlinx.serialization.json.JsonObject(p.associate { (k, v) ->
            k to if (v is Int) kotlinx.serialization.json.JsonPrimitive(v) else kotlinx.serialization.json.JsonPrimitive(v.toString())
        })
        tools.call("get_screen", json())
        tools.call("tap", json("ref" to 2))
        val asked = prompter.approvals.single()
        assertEquals(AskKind.SEND, asked.kind)
        assertEquals("मैं लेट आऊँगा", asked.message)
    }
}
