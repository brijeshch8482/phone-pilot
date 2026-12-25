package dev.phonepilot.core

sealed interface Decision {
    data object Allow : Decision
    data class Ask(val question: String, val kind: AskKind = AskKind.OTHER, val label: String = "") : Decision
    data class Deny(val reason: String) : Decision
}

/**
 * Safety rules. They run in the app, not in the prompt, so text on a screen
 * cannot talk the model out of them.
 */
class Policy(
    private val ownPackage: String,
    private val userBlocked: () -> Set<String> = { emptySet() },
    private val confirmEverything: () -> Boolean = { false },
) {
    fun isBlocked(pkg: String, name: String = "") = isAlwaysBlocked(pkg, name) || pkg.lowercase() in userBlocked()

    /** Blocked by the built-in rules, whatever the user's own list says. */
    fun isAlwaysBlocked(pkg: String, name: String = ""): Boolean {
        val p = pkg.lowercase()
        return p == ownPackage || p in blockedPackages || blockedNames.containsMatchIn(name) ||
            p.split('.', '_').any { part -> blockedParts.any { part.contains(it) } || part in blockedExactParts }
    }

    fun app(pkg: String, name: String = ""): Decision =
        if (isBlocked(pkg, name)) Decision.Deny("$pkg is blocked: Phone Pilot never reads or controls banking, payment, password, settings or terminal apps.")
        else Decision.Allow

    /** Checks the open app and, in a browser, the address of the open page. */
    fun screen(screen: Screen): Decision {
        val base = app(screen.packageName, screen.appName)
        if (base != Decision.Allow) return base
        val host = host(screen) ?: return Decision.Allow
        return if (moneySites.containsMatchIn(host)) {
            Decision.Deny("The page $host is blocked: Phone Pilot never reads or controls banking and payment pages.")
        } else Decision.Allow
    }

    private fun host(screen: Screen): String? {
        val address = screen.elements.firstOrNull { e -> addressFields.any { e.viewId.endsWith(it) } }?.label ?: return null
        val host = address.trim().substringAfter("://").substringBefore('/').substringBefore('?').lowercase()
        // Without a dot it is a search, not an address.
        return host.takeIf { '.' in it && ' ' !in it }
    }

    fun tap(screen: Screen, target: Element?): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        val where = screen.appName
        if (target == null) return Decision.Ask("$where: tap a spot with no known button?", AskKind.UNNAMED)
        val label = Redactor.redact(target.label).take(80)
        if (target.editable) return if (confirmEverything()) Decision.Ask("$where: tap \"$label\"?", AskKind.OTHER, label) else Decision.Allow
        val id = target.viewId.substringAfterLast('/')
        if (label.isBlank() && id.isBlank()) return Decision.Ask("$where: tap a button that has no name?", AskKind.UNNAMED)
        // Long text that is not a button is a video title, a link or a message, so its words say nothing about the tap.
        val content = target.label.length > MAX_BUTTON && !target.role.contains("Button")
        val names = if (content) emptyList() else listOf(target.label, id.replace('_', ' ').replace(camel, " "))
        val risky = names.any(::isRisky) || (names.any(agreeWords::containsMatchIn) && asksSomethingRisky(screen))
        return if (risky || confirmEverything()) Decision.Ask("$where: tap \"${label.ifBlank { id }}\"?", kind(names), label.ifBlank { id }) else Decision.Allow
    }

    /** Whether nothing on the screen can be read, as in most games. Then one yes covers the taps of a task. */
    fun isSurface(screen: Screen) = !confirmEverything() && screen.elements.none { (it.clickable || it.editable) && it.label.isNotBlank() }

    /** A swipe or a drawn line. Unlike a tap it presses no button, but it can move a "slide to pay". */
    fun move(screen: Screen, strokes: List<Stroke>): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        val ends = strokes.flatMap { listOf(it.points.first(), it.points.last()) }
        val touched = screen.elements.filter { e ->
            e.label.length <= MAX_BUTTON && e.bounds.area < screen.width.toLong() * screen.height / 4 && ends.any { e.bounds.contains(it.x.toInt(), it.y.toInt()) }
        }
        val slider = touched.firstOrNull { isRisky(it.label) || isRisky(it.viewId.substringAfterLast('/').replace('_', ' ')) }
            ?: screen.elements.firstOrNull { slideTo.containsMatchIn(it.label) }
        val label = slider?.let { Redactor.redact(it.label).take(80) }.orEmpty()
        return if (slider != null || confirmEverything()) Decision.Ask("${screen.appName}: slide or draw${if (label.isBlank()) "" else " at \"$label\""}?", AskKind.MOVE, label)
        else Decision.Allow
    }

    fun type(screen: Screen, target: Element?, text: String): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        if (target?.password == true) return Decision.Deny("Password fields must be filled in by the user.")
        return if (confirmEverything()) Decision.Ask("${screen.appName}: type \"${text.take(120)}\"?", AskKind.TYPE, text.take(120)) else Decision.Allow
    }

    fun search(where: String, query: String): Decision =
        if (confirmEverything()) Decision.Ask("Search $where for \"$query\"?", AskKind.TYPE, query) else Decision.Allow

    /** Enter submits a form or sends a message unless the field is clearly for searching. */
    fun enter(screen: Screen): Decision {
        val base = screen(screen)
        if (base != Decision.Allow) return base
        val field = screen.focusedField()
        val hint = "${field?.viewId?.substringAfterLast('/')} ${field?.role} ${field?.hint}".lowercase()
        val isSearch = field != null && (searchWords.any { it in hint } || host(screen)?.let(searchSites::containsMatchIn) == true)
        return if (isSearch && !confirmEverything()) Decision.Allow
        else Decision.Ask("${screen.appName}: press Enter? This may send or submit.", AskKind.ENTER)
    }

    private fun kind(names: List<String>) = kinds.entries.firstOrNull { (_, words) -> names.any(words::containsMatchIn) }?.key ?: AskKind.OTHER

    private fun isRisky(text: String) = riskyWords.containsMatchIn(text)

    /** "OK" or "Continue" is only as harmless as what else is on the screen. */
    private fun asksSomethingRisky(screen: Screen) = screen.elements.any { isRisky(it.label) }

    companion object {
        private const val MAX_BUTTON = 60
        private val camel = Regex("(?<=[a-z])(?=[A-Z])")

        private val blockedPackages = setOf(
            "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
            "com.google.android.apps.walletnfcrel",
            "net.one97.paytm",
            "com.phonepe.app",
            "in.org.npci.upiapp",
            "com.dreamplug.androidapp", // CRED
            "com.mobikwik_new",
            "com.naviapp",
            "com.fampay.in",
            "com.csam.icici.bank.imobile",
            "com.sbi.lotusintouch",
            "com.sbi.upi",
            "com.msf.kbank.mobile",
            "com.axis.mobile",
            "com.zerodha.kite3",
            "com.nextbillion.groww",
            "com.paypal.android.p2pmobile",
            "in.amazon.mshop.android.shopping", // Amazon Pay is part of the shopping app
            "com.amazon.mshop.android.shopping",
            "com.freecharge.android",
            "com.x8bit.bitwarden",
            "com.agilebits.onepassword",
            "com.onepassword.android",
            "com.google.android.apps.authenticator2",
            "com.azure.authenticator",
            "com.authy.authy",
            "com.android.settings",
            "com.android.vending", // Play Store: installs and purchases
            "com.termux",
            "com.android.shell",
        )
        private val blockedParts = listOf(
            "bank", "wallet", "paytm", "phonepe", "authenticator", "packageinstaller", "permissioncontroller",
            "password", "bitwarden", "lastpass", "keepass", "dashlane", "securitycenter", "termux", "netbanking",
        )
        private val blockedExactParts = setOf("upi", "bhim", "yono", "imobile", "hdfc", "icici", "sbi", "kotak", "axis", "pnb", "settings")

        /** Catches payment and bank apps whose package name says nothing. */
        private val blockedNames = Regex(
            "\\b(bank|banking|netbanking|upi|bhim|yono|wallet|paytm|phonepe|bharatpe|mobikwik|freecharge|cred|" +
                "loan|loans|credit card|trading|demat|mutual funds?|authenticator|password manager)\\b|pay\\b|\\bpayments?\\b|बैंक|भुगतान|पेमेंट",
            RegexOption.IGNORE_CASE,
        )

        private val addressFields = listOf(
            ":id/url_bar", // Chrome, Brave, Edge
            ":id/location_bar_edit_text", // Samsung Internet
            ":id/mozac_browser_toolbar_url_view", // Firefox
            ":id/url_field", // Opera
            ":id/omnibarTextInput", // DuckDuckGo
        )

        private val moneySites = Regex(
            "bank|paytm|phonepe|razorpay|billdesk|ccavenue|cashfree|payu|paypal|stripe|juspay|bhim|npci|mobikwik|freecharge|instamojo|" +
                "(^|[.-])(pay|payments?|checkout|upi|sbi|onlinesbi|hdfc|icici|axis|kotak|pnb|yono|wallet|cred|zerodha|groww)([.-]|\$)",
        )

        private val searchWords = listOf("search", "url", "query", "खोज", "सर्च")
        private val searchSites = Regex("^(www\\.)?(google\\.(com?\\.)?[a-z]{2,3}|bing\\.com|duckduckgo\\.com|search\\.brave\\.com|m\\.youtube\\.com|youtube\\.com)$")

        /** Things that reach other people, cost money, or can't be undone. Everyday taps are not listed. */
        private val riskyWords = Regex(
            "\\b(send|post|publish|share|reply|submit|comment|delete|remove|erase|clear(?! (search|text|query))|discard|uninstall|install|" +
                "pay|payment|buy|purchase|order|checkout|subscribe|donate|transfer|recharge|book|" +
                "call|dial|video call|voice call|allow|grant|confirm|authorize|" +
                "log ?out|sign ?out|log ?in|sign ?in|block|report|unfriend|leave|invite)\\b|" +
                "भेज|हटा|मिटा|डिलीट|डिलिट|खरीद|ख़रीद|पेमेंट|भुगतान|ऑर्डर|कॉल|अनुमति|सेंड|पोस्ट|शेयर|इंस्टॉल|सबमिट|लॉग",
            RegexOption.IGNORE_CASE,
        )
        /** Sliders that do something at the end, wherever the finger starts. */
        private val slideTo = Regex(
            "\\b(slide|swipe|drag)\\b.*\\bto (pay|confirm|buy|order|book|call|answer|accept|decline|send|delete|unlock|power|turn off|transfer|donate)|(स्लाइड|स्वाइप|खिसका)",
            RegexOption.IGNORE_CASE,
        )

        /** The first match counts. */
        private val kinds = mapOf(
            AskKind.BUY to Regex("\\b(pay|payment|buy|purchase|order|checkout|subscribe|donate|transfer|recharge|book)\\b|खरीद|ख़रीद|पेमेंट|भुगतान|ऑर्डर", RegexOption.IGNORE_CASE),
            AskKind.DELETE to Regex("\\b(delete|remove|erase|clear|discard|uninstall)\\b|हटा|मिटा|डिलीट|डिलिट", RegexOption.IGNORE_CASE),
            AskKind.CALL to Regex("\\b(call|dial)\\b|कॉल", RegexOption.IGNORE_CASE),
            AskKind.POST to Regex("\\b(post|publish|share|comment)\\b|पोस्ट|शेयर", RegexOption.IGNORE_CASE),
            AskKind.SEND to Regex("\\b(send|reply|submit)\\b|भेज|सेंड|सबमिट", RegexOption.IGNORE_CASE),
        )
        private val agreeWords = Regex("\\b(ok|okay|yes|continue|proceed|accept|agree|done|next)\\b|स्वीकार|ठीक है|जारी रखें|हाँ|हां", RegexOption.IGNORE_CASE)
    }
}
