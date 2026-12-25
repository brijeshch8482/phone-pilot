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
