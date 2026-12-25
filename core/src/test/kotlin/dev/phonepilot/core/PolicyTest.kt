package dev.phonepilot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyTest {
    private val policy = Policy("dev.phonepilot.app")
    private fun el(label: String, id: String = "") = Element(1, "Button", label, Rect(0, 0, 10, 10), viewId = id, clickable = true)
    private fun screen(vararg e: Element, pkg: String = "com.whatsapp") = Screen(pkg, "App", 100, 100, e.toList())

    @Test fun blocksSensitiveApps() {
        listOf("com.phonepe.app", "net.one97.paytm", "com.sbi.lotusintouch", "com.snapwork.hdfc", "com.android.settings",
            "com.termux", "dev.phonepilot.app", "com.google.android.packageinstaller", "com.google.android.permissioncontroller",
            "com.bankofbaroda.mconnect", "com.samsung.android.settings").forEach { assertTrue(it, policy.isBlocked(it)) }
    }

    @Test fun blocksCommonIndianPaymentApps() {
        val open = listOf(
            "net.one97.paytm", "com.google.android.apps.nbu.paisa.user", "com.android.vending", // Paytm, Google Pay, Play Store
            "com.sbi.lotusintouch", "com.sbi.SBIFreedomPlus", "com.sbi.upi", // YONO SBI, YONO Lite, BHIM SBI Pay
            "in.amazon.mShop.android.shopping", "com.amazon.mShop.android.shopping", // Amazon Pay is inside the shopping app
            "com.phonepe.app", "in.org.npci.upiapp",
        ).filterNot(policy::isBlocked)
        assertEquals(emptyList<String>(), open)
    }

    @Test fun blocksAppsTheUserAdds() =
        assertTrue(Policy("me", { setOf("in.amazon.mshop.android.shopping") }).isBlocked("in.amazon.mShop.android.shopping"))

    @Test fun blocksMoneyAppsByName() {
        listOf("Slice UPI", "Samsung Pay", "BharatPe", "Union Bank", "KreditBee Loan", "GPay").forEach {
            assertTrue(it, policy.isBlocked("x.y.z", it))
        }
        listOf("Google Play Music", "Display", "WhatsApp", "Clock", "Spotify", "YouTube", "Credits").forEach {
            assertFalse(it, policy.isBlocked("x.y.z", it))
        }
    }

    @Test fun blocksMoneyPagesInBrowsers() {
        fun page(address: String) = policy.screen(
            Screen("com.brave.browser", "Brave", 9, 9, listOf(el(address, "com.brave.browser:id/url_bar"))),
        )
        listOf("retail.onlinesbi.sbi", "https://netbanking.hdfcbank.com/x", "paytm.com", "api.razorpay.com/v1", "pay.google.com").forEach {
            assertTrue(it, page(it) is Decision.Deny)
        }
        listOf("youtube.com/watch?v=bank", "en.wikipedia.org/wiki/Bank", "sbi interest rate", "github.com", "display.com").forEach {
            assertEquals(it, Decision.Allow, page(it))
        }
    }

    @Test fun allowsEverydayApps() {
        listOf("com.whatsapp", "com.google.android.youtube", "com.android.chrome", "com.spotify.music", "com.google.android.apps.maps",
            "com.sec.android.app.launcher", "com.android.systemui").forEach { assertFalse(it, policy.isBlocked(it)) }
    }

    @Test fun asksBeforeRiskyTaps() {
        listOf("Send", "Delete chat", "Buy now", "Voice call", "भेजें", "हटाएं", "Install").forEach {
            assertTrue(it, policy.tap(screen(), el(it)) is Decision.Ask)
        }
        assertTrue(policy.tap(screen(), el("", "app:id/btnSend")) is Decision.Ask)
        assertTrue(policy.tap(screen(), el("")) is Decision.Ask)
        assertTrue(policy.tap(screen(), null) is Decision.Ask)
    }

    @Test fun allowsPlainTaps() {
        listOf("Search", "Arijit Singh songs", "Home", "Sender info").forEach { assertEquals(it, Decision.Allow, policy.tap(screen(), el(it))) }
    }

    @Test fun everydayTapsDoNotAsk() {
        listOf("Download", "Save", "Follow", "Add to playlist", "Clear search", "Next", "OK", "Accept all", "ठीक है").forEach {
            assertEquals(it, Decision.Allow, policy.tap(screen(), el(it)))
        }
        val title = "How to buy, book and send anything online - 12 minutes - Some Channel - play video"
        assertEquals(Decision.Allow, policy.tap(screen(), el(title).copy(role = "ViewGroup")))
        assertTrue(policy.tap(screen(), el(title)) is Decision.Ask) // A real button is always checked.
    }

    @Test fun okAsksInARiskyDialog() {
        assertTrue(policy.tap(screen(el("Delete this chat?")), el("OK")) is Decision.Ask)
        assertTrue(policy.tap(screen(el("Place your order")), el("Continue")) is Decision.Ask)
    }

    @Test fun webSearchDoesNotAsk() {
        val field = Element(2, "EditText", "weather", Rect(0, 0, 1, 1), viewId = "APjFqb", editable = true, focused = true)
        fun page(host: String) = Screen("com.android.chrome", "Chrome", 9, 9, listOf(el(host, "com.android.chrome:id/url_bar"), field))
        assertEquals(Decision.Allow, policy.enter(page("google.com")))
        assertEquals(Decision.Allow, policy.enter(page("https://www.google.co.in/search")))
        assertTrue(policy.enter(page("example.com")) is Decision.Ask)
        assertTrue(policy.enter(page("google.evil.com/x")) is Decision.Ask)
        assertEquals(Decision.Allow, policy.enter(screen(field.copy(hint = "Search songs"))))
    }

    @Test fun onlyTheExactPhraseEndsVoiceMode() {
        assertTrue(VoiceWords.endsVoiceMode("Stop listening."))
        assertTrue(VoiceWords.endsVoiceMode("वॉइस मोड बंद करो"))
        assertFalse(VoiceWords.endsVoiceMode("stop listening to this song"))
        assertFalse(VoiceWords.endsVoiceMode("टॉर्च बंद करो"))
    }

    @Test fun understandsYesAndNo() {
        listOf("हाँ", "हां भेज दो", "भेज दो ना", "yes", "haan bhej do", "ओके", "जी हाँ कर दो", "Yes, send it.", "भाई भेज दो", "भाई सेंड कर दो", "send kar do bhai", "कर दो").forEach { assertEquals(it, true, VoiceWords.yesOrNo(it)) }
        listOf("नहीं", "हाँ नहीं रुको", "मत भेजो", "no", "nahi", "ना", "अभी नहीं", "don't send").forEach { assertEquals(it, false, VoiceWords.yesOrNo(it)) }
        listOf("", "किसको भेज रहे हो", "क्या भेजो", "बदल के भेजो", "ok but change it", "कौन है", "मैं काम कर रहा हूँ", "आज मौसम कैसा है", "हाँ तो मैं कह रहा था कि कल हम लोग बाजार जाएंगे").forEach { assertEquals(it, null, VoiceWords.yesOrNo(it)) }
    }

    @Test fun knowsItsName() {
        assertEquals("YouTube खोलो", VoiceWords.afterName("पायलट YouTube खोलो"))
        assertEquals("open the clock", VoiceWords.afterName("Hey Pilot, open the clock"))
        assertEquals("", VoiceWords.afterName("ओके पायलट"))
        listOf("YouTube खोलो", "pilots are flying", "वो पायलट है").forEach { assertEquals(it, null, VoiceWords.afterName(it)) }
    }

    @Test fun enterAsksUnlessSearching() {
        val field = Element(1, "EditText", "hi", Rect(0, 0, 1, 1), viewId = "a:id/entry", editable = true, focused = true)
        assertTrue(policy.enter(screen(field)) is Decision.Ask)
        assertEquals(Decision.Allow, policy.enter(screen(field.copy(viewId = "a:id/search_src_text"))))
    }

    @Test fun passwordsAreNeverTyped() =
        assertTrue(policy.type(screen(), el("").copy(password = true, editable = true), "x") is Decision.Deny)

    @Test fun redactsCodesAndCards() {
        assertEquals("Your OTP is [hidden code]", Redactor.redact("Your OTP is 482913"))
        assertEquals("482 913 है आपका ओटीपी".replace("482 913", "[hidden code]"), Redactor.redact("482 913 है आपका ओटीपी"))
        assertEquals("[hidden number]", Redactor.redact("4111 1111 1111 1111"))
        assertEquals("Meet at 10:30, 250 people", Redactor.redact("Meet at 10:30, 250 people"))
        // The code and the word "OTP" can be in separate elements.
        val out = ScreenFormatter.format(screen(el("Your OTP"), el("482913")))
        assertFalse(out.contains("482913"))
    }

    @Test fun tellsHindiFromEnglish() {
        listOf(
            "YouTube खोलो", "YouTube kholo", "youtube open karo", "व्हाट्सएप पे राहुल को लिख दो कि मैं लेट आऊँगा", "घड़ी में कौन से अलार्म लगे हैं", "अरिजीत सिंह",
            "Rahul ko message bhej do", "aaj mausam kaisa hai", "ओपन करो यूट्यूब", "गाना बजाओ", "WhatsApp पर “I am late” भेजो", "अलार्म सुबह छह बजे", "search karo Arijit",
            "भाई ओपन यूट्यूब करो", "और फिर अलार्म सेट कर दो", "भाई ये क्या है", "अभी कौन सा गाना है", "mera next alarm kab hai", "इन गानों में से पहला",
        ).forEach { assertTrue(it, Language.isHindi(it)) }
        listOf(
            "Open YouTube", "ओपन यूट्यूब", "What alarms are set?", "play Kya Hua Tera Wada", "Send Rahul a message that I'll be late", "व्हाट इज द टाइम", "प्ले अरिजीत सिंह सॉन्ग्स",
            "Tell Rahul “मैं लेट आऊँगा”", "songs by Arijit", "do it", "YouTube", "turn on the torch",
            "एंड देन ओपन द क्लॉक", "नाउ सेट एन अलार्म फॉर सिक्स", "ब्रो आई वांट टू ओपन यूट्यूब", "आफ्टर दैट सेंड राहुल अ मैसेज", "Bro, now open YouTube", "and then set an alarm for the morning",
        ).forEach { assertFalse(it, Language.isHindi(it)) }
    }
}
